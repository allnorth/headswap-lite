package com.yegorkapomidorka.headswap

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.yegorkapomidorka.headswap.aa.AaBridgeCore
import com.yegorkapomidorka.headswap.aa.AaConnector
import com.yegorkapomidorka.headswap.aa.AaCertsMissingException
import com.yegorkapomidorka.headswap.aa.AaCreds
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.aa.AaState
import com.yegorkapomidorka.headswap.aa.AapOptions
import com.yegorkapomidorka.headswap.aa.BridgeHost
import com.yegorkapomidorka.headswap.aa.CallStateSource
import com.yegorkapomidorka.headswap.aa.CarPreset
import com.yegorkapomidorka.headswap.aa.EqLive
import com.yegorkapomidorka.headswap.aa.MetaRelay
import com.yegorkapomidorka.headswap.aa.MicMode
import com.yegorkapomidorka.headswap.aa.PhoneCall
import com.yegorkapomidorka.headswap.aa.PhoneMicCapture
import com.yegorkapomidorka.headswap.aa.RefDecoder
import com.yegorkapomidorka.headswap.aa.VideoGeometry
import com.yegorkapomidorka.headswap.aa.VideoRangePrefs
import com.yegorkapomidorka.headswap.link.UsbDetachPolicy
import com.yegorkapomidorka.headswap.link.CarTransport
import com.yegorkapomidorka.headswap.link.DongleListener
import com.yegorkapomidorka.headswap.link.LinkSetupException
import com.yegorkapomidorka.headswap.link.StreamTransport
import com.yegorkapomidorka.headswap.link.Tcp6Listener
import com.yegorkapomidorka.headswap.link.TransportCaps
import com.yegorkapomidorka.headswap.link.bt.CarBtState
import com.yegorkapomidorka.headswap.link.bt.CarlifeBtProbe
import com.yegorkapomidorka.headswap.link.box.BoxNoLinkException
import com.yegorkapomidorka.headswap.link.car.AutoOffDebounce
import com.yegorkapomidorka.headswap.link.car.BT_HINT_MS
import com.yegorkapomidorka.headswap.link.car.BtReconnectHint
import com.yegorkapomidorka.headswap.link.car.CAR_NET_DELAY_MS
import com.yegorkapomidorka.headswap.link.car.CAR_NET_TIMEOUT_MS
import com.yegorkapomidorka.headswap.link.car.CarConnMode
import com.yegorkapomidorka.headswap.link.car.CarMac
import com.yegorkapomidorka.headswap.link.car.CarNetEvent
import com.yegorkapomidorka.headswap.link.car.CarNetPolicy
import com.yegorkapomidorka.headswap.link.car.CarNetState
import com.yegorkapomidorka.headswap.link.car.CarNetwork
import com.yegorkapomidorka.headswap.link.car.CarProfile
import com.yegorkapomidorka.headswap.link.car.CarWifi
import com.yegorkapomidorka.headswap.link.car.WlMode
import com.yegorkapomidorka.headswap.link.car.WlModePrefs
import com.yegorkapomidorka.headswap.link.car.WlPolicy
import com.yegorkapomidorka.headswap.link.car.WlStage
import com.yegorkapomidorka.headswap.link.diag.NetProbe
import com.yegorkapomidorka.headswap.link.diag.WLog
import com.yegorkapomidorka.headswap.link.wifi.HotspotBeacon
import com.yegorkapomidorka.headswap.link.wifi.LanIface
import com.yegorkapomidorka.headswap.ui.HeadswapNotification
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/**
 * Foreground-сервис (connectedDevice): держит транспорт (USB-аксессуар или debug-TCP) и сессию с ГУ.
 * AA-сторона моста (BridgeHost) живёт на время сервиса, а не одной USB-сессии: обрыв USB закрывает
 * CarLife-сессию, AA остаётся живой BridgeHost.GRACE_MS и подхватывается следующей USB-сессией.
 * Всё состояние сервиса (session, host, stopRequested) трогает только главная нить.
 */
class BridgeService : Service() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocale.wrap(base))
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: CarLifeSession? = null
    private var host: BridgeHost? = null
    private var stopRequested = false

    /** debug tcp6: слушатель ждёт 6/6 (нить debug-tcp6); Стоп его отменяет. */
    @Volatile private var pendingTcp6: Tcp6Listener? = null
    /** Идёт подъём tcp6/беспровода (от старта до 6/6 или отказа); сервис в это время не гасим. Только главная нить. */
    private var linkWaiting = false
    /** Режим «свисток»: слушаем :7250, пока не Стоп; живёт и между сессиями, сервис в это время не гасим. Только главная нить. */
    private var dongle: DongleListener? = null
    /** Режим бокса: телефон играет беспроводной AA, коннектится к боксу (BT-рукопожатие + Wi-Fi + :6733). Есть, пока идёт подключение или его сессия. */
    private var box: com.yegorkapomidorka.headswap.link.box.BoxConnector? = null
    /**
     * Бокс включён (ACTION_BOX или ACL бокса): в режиме BOX после обрыва и неудачи переподключаемся сами. Стоп и
     * [BOX_MAX_FAILS] неудач подряд снимают до следующего ACL_CONNECTED или ACTION_BOX. Только главная нить.
     */
    private var boxWanted = false
    /** Неудачи подключения к боксу подряд; обнуляется стартом сессии, ACTION_BOX и ACTION_BOX_AUTO. Только главная нить. */
    private var boxFails = 0
    private val boxRearmTick = Runnable { rearmBox() }
    /** Бокс держит сервис живым, как [dongle]. */
    private val boxOn: Boolean get() = box != null || boxWanted
    /** Беспровод (бета, ветка B) включён пользователем: после обрыва снова ждём машину. Пишет главная нить, читает и коннектор. */
    @Volatile private var wifiBMode = false
    /**
     * Авторежим: выбранная машина рядом по Bluetooth (ACL_CONNECTED), ожидание по Wi-Fi держим, пока она рядом.
     * Пишет главная нить, читают колбэки статуса. Зеркало в CarLifeState.carAuto для отчёта.
     */
    @Volatile private var autoMode = false
        set(v) {
            field = v
            CarLifeState.carAuto = v
        }
    /** Ожидание запущено/принято авторежимом: после ухода машины его не возобновляем. Только главная нить. */
    private var autoStarted = false
    /** USB-сессия кончилась при машине рядом: через [USB_TO_AIR_MS] начнём ждать по воздуху. Только главная нить. */
    private var usbToAirPending = false
    private val usbToAirTick = Runnable { usbToAir() }
    private val autoOff = AutoOffDebounce(AUTO_OFF_DEBOUNCE_MS) { SystemClock.elapsedRealtime() }
    private val autoOffTick = Runnable { if (autoOff.fire()) applyAutoOff() }
    /** Подсказка «подключи телефон к Wi-Fi машины» уже показана (один раз на заход авторежима). */
    private var hintShown = false
    private val hintTick = Runnable { showWifiHint() }
    /** Вход в Wi-Fi машины (WifiNetworkSpecifier); создаётся при первом запросе: без сети машины (и на USB) его нет вовсе. */
    private var carNetImpl: CarNetwork? = null
    private val carNet: CarNetwork
        get() = carNetImpl ?: CarNetwork(this) { CarLifeState.carNet = it.label }.also { carNetImpl = it }
    private val carNetBusy: Boolean
        get() = carNetImpl?.state.let { it == CarNetState.REQUESTING || it == CarNetState.AVAILABLE }
    /** Начало ожидания по Wi-Fi (авто или ручного): от него считается [CAR_NET_DELAY_MS]. Только главная нить. */
    private var waitSince = 0L
    /** Когда машина последний раз была на связи (сессия USB/воздух, сеть машины); 0 = не была. Только главная нить. */
    private var carSeenAt = 0L
    /** В этом ожидании выбранная машина оказалась подключена по Bluetooth. Только главная нить. */
    private var carBtNear = false
    /** 6/6 получены, сессия вот-вот стартует: запрос сети машины уже не нужен. Только главная нить. */
    private var sixReady = false
    /** Ожидание сознательно прерывается ради нового маяка в сети машины: ветка отказа в startTcp6 это не сдача. Только главная нить. */
    private var restartingForCarNet = false
    private val carNetTick = Runnable { requestCarNet() }
    /** Отказы «сети машины нет» подряд в этом ожидании: пауза повтора по [CarNetPolicy.retryMs]. */
    private var carNetFails = 0
    /** В этом ожидании ГУ прислала TARGET_INFO по Bluetooth: Wi-Fi Direct, сеть машины не нужна. Только главная нить. */
    private var p2pThisWait = false
    /** Wi-Fi Direct-машина (TARGET_INFO в этом ожидании или в профиле): сеть машины не запрашиваем, wifi-подсказку не показываем. */
    private val wifiDirectCar: Boolean
        get() = p2pThisWait || CarProfile(this).connMode == CarConnMode.BT_CARLIFE
    /** `car-skip` уже записан в этом ожидании. Только главная нить. */
    private var carSkipLogged = false
    /** Подключений ГУ к RFCOMM `carlife` в этом ожидании и показана ли подсказка «переподключи Bluetooth». Только главная нить. */
    private var btAcceptsThisWait = 0
    private var btHintShown = false
    /** Висит уведомление «включите Wi-Fi» (Wi-Fi Direct упёрся в выключенный Wi-Fi). Только главная нить. */
    private var wifiOffShown = false
    private val btHintTick = Runnable { checkBtHint() }
    private var wakeLock: PowerManager.WakeLock? = null
    private val audioDiag = AudioDiag()
    /** Ветка A, диагностика: RFCOMM `carlife` слушаем, пока ждём машину по Wi-Fi. Колбэки с bt-нити перекидываем на главную. */
    private val btProbe by lazy {
        CarlifeBtProbe(
            this,
            onAccept = { main.post { onBtAccept() } },
            onTargetInfo = { mac -> main.post { onBtTargetInfo(mac) } },
            onP2pBusy = { main.post { onP2pBusy() } },
            onWifi = { on -> main.post { onP2pWifi(on) } },
            onJoined = { main.post { if (wifiBMode && session == null && !stopRequested) CarLifeState.wlStage = WlStage.LINK } },
        )
    }
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "bridge-grace").also { it.isDaemon = true } }

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED) {
                AppLog.i("USB_ACCESSORY_DETACHED")
                val usb = session?.takeIf { it.transportKind == TransportCaps.USB_AOA.kind } ?: return
                fun checkDetach(retry: Boolean) {
                    if (session !== usb) return
                    val present = runCatching {
                        getSystemService(UsbManager::class.java).accessoryList.orEmpty().isNotEmpty()
                    }.getOrNull()
                    if (UsbDetachPolicy.confirmedDetached(session === usb, present)) {
                        usb.close("аксессуар отключён (broadcast)")
                    } else if (retry) {
                        main.postDelayed({ checkDetach(false) }, 500L)
                    }
                }
                checkDetach(true)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        alive = true
        AppLog.init(this)
        AaPrefs(this).migrateTo30()        // приложение могло запуститься от USB, не открывшись (то же в MainActivity.onCreate)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel_bridge), NotificationManager.IMPORTANCE_LOW))
        registerReceiver(detachReceiver, IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED), Context.RECEIVER_EXPORTED)
        // звук не через Headswap: музыка на паузе, пока говорит помощник / навигатор в режиме VR (ADR 0077)
        audioDiag.onSpeech = { on, nav -> host?.core?.onPhoneSpeech(on, nav) }
        audioDiag.start(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = HeadswapNotification.build(this, CHANNEL, NOTIF_ID)
        if (intent == null) {
            // процесс убит системой (LMK посреди сессии по воздуху, h610), Android поднял сервис по START_STICKY
            try {
                startForegroundTyped(n)
            } catch (e: Exception) {
                AppLog.e("сервис: перезапуск системой, foreground не дали", e)
                WLog.ev(WLog.TRIGGER, "sticky-fail", "err" to e.javaClass.simpleName)
                stopSelf()
                return START_NOT_STICKY
            }
            onStickyRestart()
            return stickiness()
        }
        startForegroundTyped(n)
        command(intent)
        return stickiness()
    }

    /**
     * Беспровод или авторежим включён: после убийства процесса Android перезапустит сервис ([onStickyRestart]).
     * Сам ACL_CONNECTED не придёт - Bluetooth машины не рвался, и без этого воздух не поднимался до следующей поездки (h610).
     */
    private fun stickiness() =
        if ((wifiBMode || autoMode || (boxWanted && WlModePrefs(this).mode == WlMode.BOX)) && !stopRequested) START_STICKY else START_NOT_STICKY

    /**
     * Перезапуск после убийства процесса: состояние потеряно; выбранная машина рядом по Bluetooth - ждём её, как по
     * ACL_CONNECTED. Режим BOX: бокс на связи по Bluetooth - подключаемся к нему (по CarBtState).
     */
    private fun onStickyRestart() {
        AppLog.i("сервис: перезапущен системой после убийства процесса")
        val mac = CarProfile(this).btMac
        if (!BuildConfig.WIRELESS_BETA || mac == null) {
            WLog.ev(WLog.TRIGGER, "sticky-restart", "resume" to false, "why" to "no-car")
            finish()
            return
        }
        CarBtState.check(this, mac) { near ->
            WLog.ev(WLog.TRIGGER, "sticky-restart", "near" to near)
            if (session != null || wifiBMode || stopRequested || boxOn) return@check      // пока проверяли, пришла команда (ACL, кабель, Стоп)
            if (near && WlModePrefs(this).mode == WlMode.BOX) {
                boxWanted = true
                boxFails = 0
                startBox()
            } else if (near) onCarAuto() else if (host == null && !linkWaiting) finish()
        }
    }

    private fun command(intent: Intent?) {
        if (intent?.action == ACTION_STOP) {
            AppLog.i("сервис: стоп по команде")
            stopRequested = true
            wifiBMode = false
            autoMode = false      // до следующего ACL_CONNECTED
            autoStarted = false
            cancelAutoOff()
            cancelHint()
            stopCarNet(CarNetEvent.STOP, "stop")
            CarLifeState.wireless = null
            CarLifeState.wlStage = WlStage.OFF
            btProbe.stop("стоп")
            pendingTcp6?.abort()
            stopDongle("стоп")
            boxWanted = false      // до следующего ACL_CONNECTED бокса или ACTION_BOX
            main.removeCallbacks(boxRearmTick)
            stopBox("стоп")
            val wl = WlModePrefs(this)
            if (wl.mode == WlMode.BOX) {
                // «Стоп» держится до следующей поездки; сам Стоп тоже считаем ACL-событием, иначе после долгой сессии (бокс рвёт BT) глушить нечем
                wl.boxMuted = true
                wl.boxSeenMs = System.currentTimeMillis()
            } else wl.carMuted = true      // иначе каждый onResume с машиной на BT снова поднял бы ожидание (CarAutoStart.onOpen)
            val s = session
            if (s != null) {
                s.close("остановлено пользователем")        // onSessionClosed увидит stopRequested: AA закрывается сразу
            } else {
                val h = host
                if (h != null) h.shutdown("стоп пользователем") else finish()
            }
            return
        }
        // автостарт по Bluetooth машины: обрабатываем до проверки session, при идущей сессии нужен только флаг
        if (intent?.action == ACTION_WIFI_B_AUTO) {
            onCarAuto()
            return
        }
        if (intent?.action == ACTION_WIFI_B_AUTO_OFF) {
            onCarAutoOff()
            return
        }
        if (intent?.action == ACTION_BOX_AUTO) {
            onBoxAuto()
            return
        }
        if (session != null) {
            AppLog.i("сервис: сессия уже идёт, повторный старт игнорирую")
            return
        }

        // только debug-сборка: вместо USB-аксессуара TCP к эмулятору ГУ на ПК (adb reverse), в release port() всегда null
        val dbgPort = DebugTransport.port(intent)
        if (dbgPort != null) {
            AppLog.i("сервис: debug-транспорт, подключаюсь к 127.0.0.1:$dbgPort")
            Thread({
                val pfd = DebugTransport.connect(dbgPort)
                main.post {
                    if (pfd == null) {
                        CarLifeState.status = "debug TCP: нет соединения"
                        failStart()
                    } else if (session != null) {
                        pfd.close()
                    } else {
                        startSession(StreamTransport.fromPfd(pfd, TransportCaps.TCP_DEBUG, "TCP 127.0.0.1:$dbgPort"))
                    }
                }
            }, "debug-tcp").start()
            return
        }

        // только debug-сборка: беспроводной формат, 6 TCP-сокетов на 127.0.0.1 (adb forward), ГУ подключается сама
        if (DebugTransport.tcp6(intent)) {
            startTcp6Debug(DebugTransport.tcp6Bind(intent))
            return
        }
        // беспровод, ветка B (хотспот телефона + маяк): кнопка в настройках бета-сборки или debug-вход
        if (intent?.action == ACTION_WIFI_B || DebugTransport.wifiB(intent)) {
            if (!BuildConfig.WIRELESS_BETA && !DebugTransport.wifiB(intent)) {
                AppLog.i("сервис: беспровод в этой сборке выключен")
                failStart()
                return
            }
            if (wifiBMode && linkWaiting && !stopRequested) {
                // повторное нажатие, ожидание уже идёт: счётчики accept/TARGET_INFO не сбрасываем (иначе ложный bt-hint, h126)
                autoStarted = false
                WLog.ev(WLog.TRIGGER, "manual-mark", "why" to "waiting")
                return
            }
            wifiBMode = true
            autoStarted = false      // ручной запуск: уход машины по Bluetooth его не гасит
            stopRequested = false
            WlModePrefs(this).carMuted = false
            beginWait()
            startWifiB()
            btProbe.start()      // после WLog.begin в startWifiB: t= в строках WL bt от начала попытки
            return
        }
        // свисток: стик в USB ГУ подключается к телефону по Wi-Fi и несёт поток аксессуара одним TCP-сокетом
        if (intent?.action == ACTION_DONGLE) {
            startDongle()
            return
        }
        // режим бокса: телефон сам идёт к боксу (BT-рукопожатие AA → Wi-Fi бокса → :6733)
        if (intent?.action == ACTION_BOX) {
            boxWanted = true      // явный старт снимает «остановлено человеком»
            boxFails = 0
            WlModePrefs(this).boxMuted = false
            startBox()
            return
        }

        val usb = getSystemService(UsbManager::class.java)
        val acc = usb.accessoryList?.firstOrNull()
        if (acc == null) {
            AppLog.i("сервис: аксессуара нет, останавливаюсь")
            CarLifeState.status = "аксессуара нет"
            failStart()
            return
        }
        if (!usb.hasPermission(acc)) {
            AppLog.i("сервис: нет разрешения на аксессуар, останавливаюсь")
            CarLifeState.status = "нет разрешения на аксессуар"
            failStart()
            return
        }
        val pfd = try {
            usb.openAccessory(acc)
        } catch (e: Exception) {
            AppLog.e("openAccessory", e)
            null
        }
        if (pfd == null) {
            AppLog.i("сервис: openAccessory вернул null")
            CarLifeState.status = "openAccessory: ошибка"
            failStart()
            return
        }
        AppLog.i("сервис: аксессуар открыт: ${MainActivity.describe(acc)}")
        if (wifiBMode || pendingTcp6 != null) {
            // кабель побеждает воздух: ожидание машины по Wi-Fi отменяем; после USB-сессии возобновим, только если
            // машина рядом по Bluetooth и кабеля нет (usbToAir)
            AppLog.i("сервис: кабель подключён, ожидание по Wi-Fi отменяю (USB побеждает)")
            WLog.ev(WLog.LINK, "usb-wins")
            wifiBMode = false
            autoStarted = false
            cancelHint()
            stopCarNet(CarNetEvent.USB_WINS, "usb")
            CarLifeState.wireless = null
            CarLifeState.wlStage = WlStage.OFF
            btProbe.stop("кабель")
            pendingTcp6?.abort()
        }
        startSession(StreamTransport.fromPfd(pfd, TransportCaps.USB_AOA, MainActivity.describe(acc)))
    }

    /**
     * Свисток: слушаем :7250 на всех интерфейсах (точку доступа раздаёт телефон, стик подключается к её шлюзу).
     * Слушатель живёт до Стопа и переживает сессии: после обрыва стик подключается заново.
     */
    private fun startDongle() {
        if (dongle != null) {
            AppLog.i("сервис: свисток: уже жду, повторный старт игнорирую")
            return
        }
        stopRequested = false
        val l = try {
            lateinit var self: DongleListener
            self = DongleListener { sock -> main.post { onDongleSocket(self, sock) } }
            self.open()
        } catch (e: Exception) {
            AppLog.e("свисток: порт ${DongleListener.PORT} не открылся", e)
            CarLifeState.status = getString(R.string.dongle_state_bind_failed, DongleListener.PORT)
            CarLifeState.wireless = CarLifeState.status
            failStart()
            return
        }
        dongle = l
        CarLifeState.dongle = true
        CarLifeState.wireless = getString(R.string.dongle_state_waiting, DongleListener.PORT)
        CarLifeState.status = CarLifeState.wireless!!
        WLog.begin(TransportCaps.USB_TCP.kind, "port" to DongleListener.PORT, "ACCESS_LOCAL_NETWORK" to NetProbe.localNetworkGranted(this))
        AppLog.i("сервис: свисток, слушаю :${DongleListener.PORT}")
    }

    /** Режим свистка выключен (Стоп, сервис гасится). Принятый сокет остаётся сессии. Только главная нить. */
    private fun stopDongle(why: String) {
        val l = dongle ?: return
        dongle = null
        l.close()
        CarLifeState.dongle = false
        if (session == null) CarLifeState.wireless = null
        WLog.ev(WLog.TCP, "dongle-stop", "why" to why)
    }

    /** Режим бокса: на фоновой нити делаем BT-рукопожатие и Wi-Fi, затем сокет :6733 отдаём в сессию. */
    private fun startBox() {
        if (box != null) {
            AppLog.i("сервис: режим бокса: уже иду, повторный старт игнорирую")
            return
        }
        main.removeCallbacks(boxRearmTick)
        stopRequested = false
        // MAC из профиля - бокс только в режиме BOX; иначе там машина, ищем бокс по имени, как раньше
        val mode = WlModePrefs(this).mode
        val c = com.yegorkapomidorka.headswap.link.box.BoxConnector(this, mac = if (mode == WlMode.BOX) CarProfile(this).btMac else null)
        box = c
        // NO_LINK держим через повторы, пока звено не появится: экран не мигает «жду» каждые 10 с
        if (CarLifeState.wlStage != WlStage.NO_LINK) CarLifeState.wlStage = WlStage.WAIT
        CarLifeState.wireless = getString(R.string.box_connecting)
        CarLifeState.status = CarLifeState.wireless!!
        WLog.begin(TransportCaps.USB_TCP.kind, "mode" to "box", "wl" to mode.name)
        AppLog.i("сервис: режим бокса — рукопожатие с боксом")
        Thread({
            try {
                val sock = c.connect()
                main.post { onBoxSocket(c, sock) }
            } catch (e: Exception) {
                AppLog.i("режим бокса: не вышло: ${e.message}")
                main.post {
                    if (box !== c) return@post      // остановлен (Стоп, finish): статус не перетираем
                    box = null
                    c.release()
                    boxFails++
                    // NO_LINK - рукопожатие дало адрес, а связи нет; сорвавшееся рукопожатие - снова ждём
                    CarLifeState.wlStage = if (e is BoxNoLinkException) WlStage.NO_LINK else WlStage.WAIT
                    CarLifeState.wireless = getString(R.string.box_failed, e.message ?: "?")
                    CarLifeState.status = CarLifeState.wireless!!
                    if (session == null) scheduleBoxRearm(afterSession = false)
                }
            }
        }, "box-connect").start()
    }

    /** ACL_CONNECTED бокса (режим BOX): подключаемся сразу. Идущую сессию не трогаем, после неё переподключимся сами. */
    private fun onBoxAuto() {
        cancelAutoOff()
        boxWanted = true
        boxFails = 0
        if (session != null || box != null) {
            WLog.ev(WLog.TRIGGER, "box-auto-mark", "why" to if (session != null) "session" else "connecting")
            return
        }
        WLog.ev(WLog.TRIGGER, "box-auto-start")
        startBox()
    }

    /**
     * После конца сессии бокса или неудачи подключения: режим BOX и бокс не остановлен человеком - переподключаемся
     * через паузу ([WlPolicy.boxRearmMs]), Bluetooth не смотрим. После [BOX_MAX_FAILS] неудач подряд бокс выключен до
     * следующего ACL_CONNECTED или ручного старта, сервис гасим, если больше ничего нет.
     */
    private fun scheduleBoxRearm(afterSession: Boolean) {
        main.removeCallbacks(boxRearmTick)
        val ms = if (stopRequested) null else WlPolicy.boxRearmMs(WlModePrefs(this).mode, boxWanted, afterSession, boxFails)
        WLog.ev(WLog.TRIGGER, "box-rearm", "ms" to ms, "fails" to boxFails, "after" to if (afterSession) "session" else "fail")
        if (ms != null) {
            if (CarLifeState.wlStage != WlStage.NO_LINK) CarLifeState.wlStage = WlStage.WAIT
            main.postDelayed(boxRearmTick, ms)
            return
        }
        boxWanted = false
        val noLink = CarLifeState.wlStage == WlStage.NO_LINK      // последняя неудача на Wi-Fi: карточку «нет Wi-Fi бокса» оставляем
        failStart()      // finish() сбрасывает этап в OFF
        CarLifeState.wlStage = if (noLink) WlStage.NO_LINK else WlStage.OFF
    }

    private fun rearmBox() {
        if (stopRequested || session != null || box != null) return
        if (!boxWanted || WlModePrefs(this).mode != WlMode.BOX) {      // режим сменили, пока ждали паузу
            boxWanted = false
            failStart()
            return
        }
        startBox()
    }

    /** Сокет к серверу данных бокса готов (нить main). Занято/выключено — закрываем. */
    private fun onBoxSocket(from: com.yegorkapomidorka.headswap.link.box.BoxConnector, sock: java.net.Socket) {
        if (box !== from || stopRequested || session != null) {
            try { sock.close() } catch (_: Exception) {}
            from.release()
            if (box === from) box = null
            return
        }
        val peer = sock.inetAddress?.hostAddress ?: "бокс"
        val transport = try {
            StreamTransport(sock.getInputStream(), sock.getOutputStream(), TransportCaps.USB_TCP, "Бокс $peer", closeFd = { sock.close() })
        } catch (e: java.io.IOException) {
            AppLog.i("режим бокса: сокет отвалился до старта: ${e.message}")
            try { sock.close() } catch (_: Exception) {}
            box = null; from.release()
            boxFails++
            scheduleBoxRearm(afterSession = false)
            return
        }
        CarLifeState.wireless = getString(R.string.box_connected, peer)
        CarLifeState.wlStage = WlStage.LINK      // UP - когда ГУ заговорит (CarLifeSession, HU_PROTOCOL_VERSION)
        boxFails = 0
        startSession(transport)
        if (session == null) {
            stopBox("нет сессии")
            boxWanted = false
            CarLifeState.wlStage = WlStage.OFF
            failStart()
        }
    }

    /** Подключение или сессия бокса кончились (Стоп, конец сессии, уничтожение). Отпускаем сеть бокса; [boxWanted] не трогаем. */
    private fun stopBox(why: String) {
        val c = box ?: return
        box = null
        c.cancel()
        c.release()
        WLog.ev(WLog.TCP, "box-stop", "why" to why)
    }

    /** Стик подключился (нить main). Занято или режим уже выключен: сокет закрываем. */
    private fun onDongleSocket(from: DongleListener, sock: java.net.Socket, attempt: Int = 0) {
        val peer = sock.inetAddress?.hostAddress ?: "?"
        // Слушатель только что закрыл старый сокет свистка: даём старой сессии до 3 с закрыться
        if (session != null && dongle === from && !stopRequested && attempt < DONGLE_REPLACE_TRIES) {
            main.postDelayed({ onDongleSocket(from, sock, attempt + 1) }, DONGLE_REPLACE_STEP_MS)
            return
        }
        if (dongle !== from || stopRequested || session != null) {
            AppLog.i("сервис: свисток $peer отклонён (сессия ${if (session != null) "идёт" else "не нужна"}, режим ${if (dongle === from) "включён" else "выключен"})")
            WLog.ev(WLog.TCP, "dongle-reject", "peer" to peer, "why" to if (session != null) "session" else "off")
            try {
                sock.close()
            } catch (_: Exception) {
            }
            return
        }
        val transport = try {
            StreamTransport(sock.getInputStream(), sock.getOutputStream(), TransportCaps.USB_TCP, "Свисток $peer", closeFd = { sock.close() })
        } catch (e: java.io.IOException) {      // стик успел отвалиться между accept и этим местом
            AppLog.i("сервис: свисток $peer отвалился до старта сессии: ${e.message}")
            sock.close()
            return
        }
        CarLifeState.wireless = getString(R.string.dongle_state_connected, peer)
        startSession(transport)
    }

    /** debug tcp6: слушать 6 портов на loopback, ждать ГУ (pc-headunit --transport tcp6), затем обычная сессия. */
    private fun startTcp6Debug(bind: String) = startTcp6("tcp6", bind, TCP6_WAIT_MS, beacon = null)

    /**
     * Ветка B (хотспот телефона): маяк «CarlifeHost» на 7999 и ответчик 8999, 6 портов на 0.0.0.0, пускаем только
     * адреса из подсетей, куда идёт маяк. Хотспот включает человек. Пока только debug-вход (`--ez debug_wifi_b true`).
     */
    private fun startWifiB() {
        CarLifeState.wireless = waitingText("…")
        // телефон уже в сети машины (WifiNetworkSpecifier): маяк и ответчик только в ней, сокеты привязаны к этой сети
        val carIface = carNetImpl?.ifaceName
        val carNetwork = if (carIface != null) carNetImpl?.current else null
        CarLifeState.wlStage = if (carNetwork != null) WlStage.LINK else WlStage.WAIT
        val beacon = HotspotBeacon(
            ifaces = { LanIface.scan().let { all -> if (carNetwork != null) all.filter { it.name == carIface } else all } },
            bindNetwork = carNetwork,
            onIfaces = { list ->
                // Wi-Fi Direct-машине хотспот не нужен, а включённый он занимает Wi-Fi Direct (h214): не просим его включить
                CarLifeState.wireless = if (list.isEmpty()) {
                    if (wifiDirectCar) waitingText("Wi-Fi Direct") else getString(R.string.wl_state_no_hotspot)
                }
                else waitingText(list.joinToString(", ") { it.name })
            },
        )
        startTcp6("wifi-b", "0.0.0.0", WIFI_B_WAIT_MS, beacon)
        if (linkWaiting) WLog.ev(WLog.LINK, "car-wifi", "carWifi" to if (CarWifi(this).isSet) "set" else "unset", "bound" to (carNetwork != null))
        if (autoMode && !hintShown && linkWaiting) {
            main.removeCallbacks(hintTick)
            main.postDelayed(hintTick, AUTO_HINT_MS)
        }
        if (linkWaiting) scheduleCarNet()
    }

    /** Новое ожидание по Wi-Fi (авто или ручное): сброс счётчиков и таймер подсказки про Bluetooth. */
    private fun beginWait() {
        waitSince = SystemClock.elapsedRealtime()
        carNetFails = 0
        carBtNear = false
        p2pThisWait = false
        carSkipLogged = false
        btAcceptsThisWait = 0
        btHintShown = false
        main.removeCallbacks(btHintTick)
        main.postDelayed(btHintTick, BT_HINT_MS)
    }

    private fun markCarSeen() {
        carSeenAt = SystemClock.elapsedRealtime()
    }

    private fun sinceCarMs(): Long? = if (carSeenAt == 0L) null else SystemClock.elapsedRealtime() - carSeenAt

    /**
     * Запрос сети машины: через [CAR_NET_DELAY_MS] от начала ожидания (если сеть задана), а если машина только что была
     * на связи - сразу ([CarNetPolicy.delayMs]). Wi-Fi Direct-машине не нужен.
     */
    private fun scheduleCarNet() {
        main.removeCallbacks(carNetTick)
        if (!carWifiInMode()) return
        if (wifiDirectCar) {
            logCarSkip()
            return
        }
        val since = sinceCarMs()
        val proven = CarWifi(this).proven
        val delay = CarNetPolicy.delayMs(since, carBtNear, proven)
        if (delay == 0L) WLog.ev(WLog.LINK, "car-net-now", "sinceCarMs" to since, "carBt" to carBtNear, "proven" to proven)
        main.postDelayed(carNetTick, (delay - (SystemClock.elapsedRealtime() - waitSince)).coerceAtLeast(0))
        if (delay > 0L) checkCarBtNear()
    }

    /** Выбранная машина подключена по Bluetooth: она рядом, сеть машины просим сразу. Без выбранной машины не смотрим (наушники). */
    private fun checkCarBtNear() {
        val mac = CarProfile(this).btMac ?: return
        CarBtState.check(this, mac) { near ->
            if (!near || carBtNear || !wifiBMode || stopRequested || !linkWaiting || session != null) return@check
            carBtNear = true
            scheduleCarNet()
        }
    }

    /** Сеть машины задана и выбранный режим её допускает ([WlPolicy.useCarWifi]): в P2P/хотспоте/боксе её не просим. */
    private fun carWifiInMode(): Boolean = CarWifi(this).isSet && WlPolicy.useCarWifi(WlModePrefs(this).mode)

    private fun requestCarNet() {
        val w = CarWifi(this)
        val ssid = w.ssid ?: return
        val ok = CarNetPolicy.shouldRequest(
            carWifiSet = carWifiInMode(),
            autoOrManualWaiting = wifiBMode && linkWaiting && !stopRequested,
            sessionActive = session != null,
            usbActive = session?.transportKind == TransportCaps.USB_AOA.kind,
            alreadyRequesting = carNetBusy,
            waitedMs = SystemClock.elapsedRealtime() - waitSince,
            sixOfSixReady = sixReady,
            wifiDirectCar = wifiDirectCar,
            delayMs = CarNetPolicy.delayMs(sinceCarMs(), carBtNear, w.proven),
        )
        if (!ok) return
        carNet.request(ssid, w.pass, CAR_NET_TIMEOUT_MS, ::onCarNetAvailable, ::onCarNetUnavailable, ::onCarNetLost)
    }

    /** Остановка ожидания (или смерть сервиса): снять отложенный запрос и, по [CarNetPolicy], сам запрос сети. */
    private fun stopCarNet(event: CarNetEvent, why: String) {
        main.removeCallbacks(carNetTick)
        restartingForCarNet = false
        if (CarNetPolicy.shouldRelease(event)) carNetImpl?.release(why)
    }

    private fun logCarSkip() {
        if (carSkipLogged) return
        carSkipLogged = true
        WLog.ev(WLog.LINK, "car-skip", "why" to "wifi-direct")
    }

    /** ГУ прислала TARGET_INFO (Wi-Fi Direct): сеть машины не нужна, wifi-подсказка тоже. */
    private fun onBtTargetInfo(mac: String?) {
        if (!wifiBMode || stopRequested) return
        val profile = CarProfile(this)
        // машина выбрана и это она: запоминаем навсегда; не выбрана или чужая - только на это ожидание
        if (CarMac.same(profile.btMac, mac)) profile.connMode = CarConnMode.BT_CARLIFE
        p2pThisWait = true
        main.removeCallbacks(carNetTick)
        if (carNetBusy) carNetImpl?.release("p2p")      // колбэки снимаются без вызовов: onUnavailable/onLost не придут
        if (CarWifi(this).isSet) logCarSkip()
        cancelHint()
    }

    /** discoverPeers вернул BUSY: на Samsung это включённая точка доступа, просим её выключить. */
    private fun onP2pBusy() {
        if (!wifiBMode || stopRequested || !linkWaiting) return
        CarLifeState.wireless = getString(R.string.wl_state_p2p_busy)
    }

    private fun onBtAccept() {
        if (!wifiBMode || stopRequested) return
        btAcceptsThisWait++
        cancelBtHint()
    }

    private fun onCarNetAvailable(@Suppress("UNUSED_PARAMETER") network: Network) {
        markCarSeen()
        carNetFails = 0      // после потери сети повтор снова с 5 с, не с 20
        if (wifiBMode && session == null && !stopRequested) CarLifeState.wlStage = WlStage.LINK      // телефон в сети машины
        restartForCarNet()
    }

    /** Сеть машины появилась или пропала, пока ждём: ожидание заново, чтобы маяк шёл (или перестал идти) через неё. Сессию не трогаем. */
    private fun restartForCarNet() {
        if (!wifiBMode || stopRequested || session != null || sixReady || !linkWaiting || wifiDirectCar) return
        val l = pendingTcp6
        if (l == null) {      // слушатель ещё открывается (или уже отдал результат): повторим, пока ждём
            main.postDelayed({ restartForCarNet() }, 300)
            return
        }
        restartingForCarNet = true
        WLog.ev(WLog.LINK, "rearm", "after" to "car-net")
        l.abort()
    }

    private fun onCarNetUnavailable(reason: String) {
        if (wifiDirectCar) return
        if (autoMode && !hintShown) showWifiHint()      // сети машины не будет: пусть человек подключит Wi-Fi сам
        if (!wifiBMode || stopRequested || !linkWaiting || session != null) return
        val ms = CarNetPolicy.retryMs(reason, CarWifi(this).proven, carNetFails) ?: return
        carNetFails++
        WLog.ev(WLog.LINK, "car-net-retry", "ms" to ms, "n" to carNetFails)
        main.removeCallbacks(carNetTick)
        main.postDelayed(carNetTick, ms)
    }

    private fun onCarNetLost() {
        markCarSeen()
        if (!wifiBMode || stopRequested || session != null) return
        restartForCarNet()
        scheduleCarNet()
    }

    /** Статус ожидания; в авторежиме с пометкой, что машина рядом по Bluetooth. */
    private fun waitingText(ifaces: String) = getString(if (autoMode) R.string.wl_state_auto else R.string.wl_state_waiting, ifaces)

    /** ACL_CONNECTED выбранной машины: ждать по Wi-Fi, пока она рядом. Идущую сессию (USB или воздух) не трогаем. */
    private fun onCarAuto() {
        if (!BuildConfig.WIRELESS_BETA) {
            AppLog.i("сервис: беспровод в этой сборке выключен")
            failStart()
            return
        }
        cancelAutoOff()
        autoMode = true
        autoStarted = true
        if (session != null) {
            WLog.ev(WLog.TRIGGER, "auto-mark", "why" to "session", "kind" to session?.transportKind)
            return
        }
        if (wifiBMode && linkWaiting) {
            // всплеск ACL: ожидание уже идёт. Без RFCOMM и группы перезапускаем пробник - ГУ открывает SPP на свежих слушателях (h211)
            val restart = btProbe.idle()
            WLog.ev(WLog.TRIGGER, "auto-mark", "why" to "waiting", "btRestart" to restart)
            if (restart) btProbe.restart("ACL вернулся")
            return
        }
        hintShown = false
        wifiBMode = true
        stopRequested = false
        beginWait()
        startWifiB()
        btProbe.start()
        WLog.ev(WLog.TRIGGER, "auto-start")
    }

    /** ACL_DISCONNECTED выбранной машины: гасим не сразу (всплески ACL у ГУ), а через [AUTO_OFF_DEBOUNCE_MS]. */
    private fun onCarAutoOff() {
        if (session == null && host == null && !linkWaiting && !wifiBMode && dongle == null && !boxOn) {
            // сервис поднят с нуля только ради отбоя (процесс убит, ресивер дошёл до пустого сервиса): гасить нечего
            autoMode = false
            finish()
            return
        }
        autoOff.arm()
        main.removeCallbacks(autoOffTick)
        main.postDelayed(autoOffTick, AUTO_OFF_DEBOUNCE_MS)
        WLog.ev(WLog.TRIGGER, "auto-off-armed", "ms" to AUTO_OFF_DEBOUNCE_MS)
    }

    private fun cancelAutoOff() {
        autoOff.cancel()
        main.removeCallbacks(autoOffTick)
    }

    /** Машина ушла по Bluetooth и новый ACL_CONNECTED не пришёл: авторежим выключаем. USB-сессию не трогаем никогда. */
    private fun applyAutoOff() {
        autoMode = false
        cancelHint()
        if (session != null) {
            // сессия идёт (воздух: ГУ может держать Wi-Fi дольше Bluetooth; кабель - не наше дело); после её конца ожидание не возобновим
            WLog.ev(WLog.TRIGGER, "auto-off", "session" to true)
            return
        }
        if (wifiBMode && autoStarted) {
            // порядок важен: режим выключен до abort, ветка отказа в startTcp6 увидит wifiBMode=false
            wifiBMode = false
            autoStarted = false
            CarLifeState.wireless = null
            CarLifeState.wlStage = WlStage.OFF
            btProbe.stop("машина ушла")
            stopCarNet(CarNetEvent.AUTO_OFF, "auto-off")
            pendingTcp6?.abort()
            WLog.ev(WLog.TRIGGER, "auto-off", "stopped" to true)
            failStart()
        } else {
            WLog.ev(WLog.TRIGGER, "auto-off", "stopped" to false)
        }
    }

    /**
     * Через [USB_TO_AIR_MS] после конца USB-сессии: кабеля нет (на G6S EIO часто тут же переподключает аксессуар),
     * машина рядом по Bluetooth - уведомление «пробую по воздуху» и ожидание, как по ACL_CONNECTED.
     */
    private fun usbToAir() {
        usbToAirPending = false
        if (session != null || wifiBMode || !autoMode || stopRequested) {
            if (session == null && host == null && !linkWaiting && !wifiBMode && dongle == null && !boxOn) finish()
            return
        }
        if (getSystemService(UsbManager::class.java).accessoryList?.isNotEmpty() == true) {
            WLog.ev(WLog.LINK, "usb-to-air", "skip" to "кабель на месте")
            if (session == null && host == null && dongle == null && !boxOn) finish()
            return
        }
        WLog.ev(WLog.LINK, "usb-to-air")
        AppLog.i("сервис: кабель отключён, машина рядом по Bluetooth - жду её по воздуху")
        hintNotif(USB_TO_AIR_NOTIF_ID, 5, Intent(this, MainActivity::class.java), R.string.wl_usb_to_air_title, R.string.wl_usb_to_air_text, timeoutMs = USB_TO_AIR_NOTIF_MS)
        onCarAuto()
    }

    /** Подсказка в шторке: нажатие открывает [intent]; [request] - код PendingIntent, у каждой подсказки свой. */
    private fun hintNotif(id: Int, request: Int, intent: Intent, title: Int, text: Int, big: Boolean = false, timeoutMs: Long = 0) {
        val open = PendingIntent.getActivity(this, request, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val body = getString(text)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_headswap)
            .setContentTitle(getString(title))
            .setContentText(body)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (big) b.setStyle(Notification.BigTextStyle().bigText(body))
        if (timeoutMs > 0) b.setTimeoutAfter(timeoutMs)
        getSystemService(NotificationManager::class.java).notify(id, b.build())
    }

    /** Снять обе подсказки ожидания (про Wi-Fi и про Bluetooth) и их таймеры. */
    private fun cancelHint() {
        main.removeCallbacks(hintTick)
        getSystemService(NotificationManager::class.java).cancel(HINT_NOTIF_ID)
        cancelBtHint()
    }

    private fun cancelBtHint() {
        main.removeCallbacks(btHintTick)
        getSystemService(NotificationManager::class.java).cancel(BT_HINT_NOTIF_ID)
        cancelWifiOff()
    }

    private fun cancelWifiOff() {
        if (!wifiOffShown) return
        wifiOffShown = false
        getSystemService(NotificationManager::class.java).cancel(WIFI_OFF_NOTIF_ID)
    }

    /**
     * Вход в группу ГУ упёрся в выключенный Wi-Fi (Android держит P2P выключенным, discover отвечает BUSY): просим включить
     * Wi-Fi и выключить точку доступа. Wi-Fi включили - снимаем просьбу, P2pJoin входит сам. Нажатие открывает панель Wi-Fi.
     */
    private fun onP2pWifi(on: Boolean) {
        if (on) {
            if (CarLifeState.wireless == getString(R.string.wl_state_wifi_off)) CarLifeState.wireless = waitingText("…")
            cancelWifiOff()
            return
        }
        if (!wifiBMode || stopRequested || session != null) return
        wifiOffShown = true
        CarLifeState.wireless = getString(R.string.wl_state_wifi_off)
        hintNotif(WIFI_OFF_NOTIF_ID, 4, Intent(Settings.Panel.ACTION_WIFI), R.string.wl_wifi_off_title, R.string.wl_wifi_off_text, big = true)
        WLog.ev(WLog.TRIGGER, "wifi-off-hint")
    }

    /** 30 с ожидания в авторежиме, а 6/6 нет: ГУ, возможно, не в сети телефона. Нажатие открывает панель Wi-Fi. */
    private fun showWifiHint() {
        if (!autoMode || !wifiBMode || !linkWaiting || session != null || hintShown) return
        if (wifiDirectCar) return      // Wi-Fi Direct: телефон сам входит в группу ГУ, Wi-Fi подключать не нужно
        // сеть машины запрашивается или уже получена: человеку подключать Wi-Fi не нужно, подсказка придёт по onUnavailable
        if (carNetBusy) return
        hintShown = true
        hintNotif(HINT_NOTIF_ID, 2, Intent(Settings.Panel.ACTION_WIFI), R.string.wl_hint_title, R.string.wl_hint_text)
        WLog.ev(WLog.TRIGGER, "wifi-hint")
    }

    /** 15 с ожидания, а ГУ к RFCOMM `carlife` не подключалась: если телефон с машиной по Bluetooth, просим переподключить его. */
    private fun checkBtHint() {
        if (!wifiBMode || stopRequested || session != null || btHintShown || btAcceptsThisWait > 0 || p2pThisWait) return
        CarBtState.check(this, CarProfile(this).btMac) { carBt ->
            val mode = CarProfile(this).connMode
            val show = BtReconnectHint.shouldShow(
                waiting = wifiBMode && linkWaiting && !stopRequested,
                sessionActive = session != null,
                waitedMs = SystemClock.elapsedRealtime() - waitSince,
                acceptsThisWait = btAcceptsThisWait,
                targetInfoThisWait = p2pThisWait,
                carBtConnected = carBt,
                mode = mode,
                alreadyShown = btHintShown,
            )
            if (show) showBtHint(carBt, mode)
        }
    }

    /** Нажатие открывает настройки Bluetooth. */
    private fun showBtHint(carBt: Boolean, mode: CarConnMode) {
        btHintShown = true
        hintNotif(BT_HINT_NOTIF_ID, 3, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), R.string.wl_bt_hint_title, R.string.wl_bt_hint_text)
        CarLifeState.btProbe = "машина подключена по Bluetooth, но carlife не открыла: переподключите Bluetooth"
        WLog.ev(WLog.TRIGGER, "bt-hint", "carBt" to carBt, "mode" to mode.name)
    }

    private fun startTcp6(kind: String, bind: String, waitMs: Long, beacon: HotspotBeacon?) {
        if (linkWaiting) {
            AppLog.i("сервис: $kind: уже жду ГУ, повторный старт игнорирую")
            return
        }
        linkWaiting = true
        sixReady = false
        WLog.begin(kind, "bind" to bind, "ACCESS_LOCAL_NETWORK" to NetProbe.localNetworkGranted(this))
        AppLog.i("сервис: $kind, слушаю 6 портов на $bind, жду ГУ ${waitMs / 1000} с")
        CarLifeState.status = "$kind: жду ГУ"
        val waitStart = SystemClock.elapsedRealtime()
        Thread({
            var hotspotPeer = false      // 6/6 собрала не P2P-группа ГУ, а подсеть маяка
            val result: Any = try {
                val peerOk: (java.net.InetAddress) -> Boolean =
                    if (beacon == null) { _ -> true } else { a -> beacon.current.any { it.contains(a) } || btProbe.ownsPeer(a) }
                val l = Tcp6Listener(java.net.InetAddress.getByName(bind), peerOk = peerOk).open()
                pendingTcp6 = l
                beacon?.start()
                l.await(waitMs, "$kind $bind").also { hotspotPeer = beacon != null && l.peerAddress?.let { !btProbe.ownsPeer(it) } == true }
            } catch (e: Exception) {
                e
            } finally {
                pendingTcp6 = null
            }
            beacon?.stop(if (result is CarTransport) "6/6" else "нет ГУ")
            main.post {
                linkWaiting = false
                val restarting = restartingForCarNet
                restartingForCarNet = false
                when {
                    result is CarTransport && session != null -> result.close()
                    result is CarTransport -> {
                        sixReady = true
                        // подключение без Wi-Fi Direct: этой машине P2P не нужен (если в этом ожидании TARGET_INFO был, режим не трогаем)
                        if (hotspotPeer && !p2pThisWait) CarProfile(this).connMode = CarConnMode.HOTSPOT
                        // 6/6 пришли из сети машины (маяк ходил только в ней): дальше просим её сразу, без CAR_NET_DELAY_MS
                        if (hotspotPeer && carNetImpl?.current != null) CarWifi(this).let { w ->
                            if (w.isSet && !w.proven) {
                                w.markProven()
                                WLog.ev(WLog.LINK, "car-net-proven")
                            }
                        }
                        if (beacon != null) {
                            cancelHint()      // 6/6: подсказка про Wi-Fi больше не нужна
                            CarLifeState.wireless = getString(R.string.wl_state_connected)
                        }
                        startSession(result)
                    }
                    // abort ради нового маяка в сети машины: не сдача, режим и статус не трогаем, через паузу ждём заново
                    restarting && beacon != null && wifiBMode && !stopRequested && session == null -> {
                        main.postDelayed({
                            if (wifiBMode && !stopRequested && session == null && !linkWaiting) startWifiB()
                        }, WIFI_B_REARM_MS)
                    }
                    else -> {
                        val msg = (result as Exception).message
                        if (result !is LinkSetupException) AppLog.e(kind, result)
                        AppLog.i("сервис: $msg")
                        // авторежим: машина рядом по Bluetooth, таймаут не сдача, а новый круг ожидания. Отказ раньше срока
                        // (порт занят и т.п.) сюда не попадает: иначе цикл раз в 1,5 с
                        val timedOut = SystemClock.elapsedRealtime() - waitStart >= waitMs
                        if (beacon != null && wifiBMode && autoMode && !stopRequested && session == null && timedOut) {
                            WLog.ev(WLog.LINK, "rearm", "after" to "timeout-auto")
                            main.postDelayed({
                                if (wifiBMode && autoMode && !stopRequested && session == null && !linkWaiting) startWifiB()
                            }, WIFI_B_REARM_MS)
                            return@post
                        }
                        if (beacon != null && wifiBMode) {
                            wifiBMode = false
                            autoStarted = false
                            cancelHint()
                            stopCarNet(CarNetEvent.AUTO_OFF, "gave-up")      // ожидание закончилось: сеть машины больше не нужна
                            btProbe.stop("не дождались")
                            CarLifeState.wireless = getString(R.string.wl_state_gave_up, (WIFI_B_WAIT_MS / 60_000).toInt())
                            CarLifeState.wlStage = WlStage.OFF
                        }
                        // отмена ожидания кабелем: статус уже USB-сессии, не перетираем
                        if (session == null) CarLifeState.status = msg ?: "$kind: ошибка"
                        failStart()
                    }
                }
            }
        }, "link-$kind").start()
    }

    private fun startSession(transport: CarTransport) {
        main.removeCallbacks(usbToAirTick)
        usbToAirPending = false
        getSystemService(NotificationManager::class.java).cancel(USB_TO_AIR_NOTIF_ID)
        main.removeCallbacks(carNetTick)      // сессия идёт: новых запросов сети машины нет (сам запрос держим, CarNetEvent.SESSION_START)
        cancelBtHint()
        CarLifeState.accessory = transport.label
        CarLifeState.wirelessSession = transport.caps.kind == TransportCaps.TCP6.kind
        if (CarLifeState.wirelessSession) CarLifeState.wlStage = WlStage.UP      // 6/6: ГУ уже подключилась (бокс - см. onBoxSocket)
        if (transport.caps.kind != TransportCaps.TCP6.kind) WLog.begin(transport.caps.kind)
        val dropStale = AaPrefs(this).dropStaleMedia
        transport.setDropsStaleMedia(dropStale)
        if (dropStale) AppLog.i("== звук: дроп опоздавшей музыки включён в «Для разработчиков» (h1737)")
        runCatching { SettingsDump.log(this) }.onFailure { AppLog.i("НАСТРОЙКИ: не прочитаны: $it", ui = false) }

        val aaPrefs = AaPrefs(this)
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        val cfg = SessionConfig(
            screenOn, aaPrefs.micVrStatus, aaPrefs.fpsSetting,
            metaMusic = aaPrefs.metaMusic, metaArt16k = aaPrefs.metaArt16k, metaNavi = aaPrefs.metaNavi, naviField6 = aaPrefs.naviField6,
        )
        MetaRelay.PROGRESS_UNIT = if (aaPrefs.progressSeconds) 1 else 1000
        applyVideoTime(aaPrefs)

        // AA-сессия к серверу ГУ на 127.0.0.1:5277 живёт на уровне сервиса (BridgeHost), а не этой USB-сессии
        var h = host
        // режим фиксируется на подключение (SDR уже ушёл). Сервер ГУ одноразовый, а перезапустить его теперь некому
        // (службы спецвозможностей нет), поэтому живую AA с другой геометрией или DPI не закрываем: работаем со старым режимом
        val chosenGeometry = aaPrefs.videoGeometry
        val wantMode = chosenGeometry.effective(aaPrefs.transcode)
        val wantDensity = aaPrefs.aaDensity
        if (h != null && !h.isDead && h.core.videoMode != wantMode) {
            AppLog.i("BRIDGE: видео-режим/DPI сменился (${h.core.videoMode.label} -> ${wantMode.label}), применится после перезапуска сервера ГУ")
        } else if (h != null && !h.isDead && h.core.densityOverride != wantDensity) {
            AppLog.i("BRIDGE: видео-режим/DPI сменился (DPI ${h.core.densityOverride} -> $wantDensity, 0 = авто), применится после перезапуска сервера ГУ")
        }
        if (h == null || h.isDead) {
            h = createHost(aaPrefs, chosenGeometry, wantMode, wantDensity, previous = h)
            host = h
            if (h == null) {
                // нет сертификата head unit или мост не собрался: причина уже в AaState.setupError, USB-сессию не открываем
                transport.close()
                CarLifeState.status = AaState.setupError ?: "мост не стартовал"
                failStart()
                return
            }
        } else {
            AppLog.i("BRIDGE: AA-хост уже есть, переиспользую (grace=${h.isInGrace})")
        }
        // перекодирование - по настройке; прямой проброс по воздуху тоже разрешён: битрейт AA не регулируется, ГУ восстанавливается
        // нашим IDR. Режим хоста не трогаем (без перекодирования он уже R720, его можно перекодировать), хост не пересоздаём:
        // сервер AA одноразовый. Старый режим живого хоста с кропом (WIDE*, R1024) в passthrough живёт только с SPS-кропом (h529):
        // если область масштабируется (WIDE_976, своё с растяжением) - перекодирование.
        val hostMode = h.core.videoMode
        val transcode = aaPrefs.transcode || (hostMode.needsTranscode && !hostMode.spsCropable)
        if (h.core.transcodeEnabled != transcode) {
            AppLog.i("BRIDGE видео: ${if (transcode) "перекодирование включаю принудительно (режим хоста ${h.core.videoMode.label})" else "возвращаю passthrough по настройке"}")
            h.core.transcodeEnabled = transcode
        }
        if (!transcode && transport.caps == TransportCaps.TCP6) AppLog.i("BRIDGE видео: воздух, прямой проброс${if (aaPrefs.ownIdr) " со своим IDR" else ""} (битрейт не регулируется)")
        // свой IDR только в passthrough: при перекодировании его нет; выключается галкой для разработчиков
        val spliceMs = if (transcode || !aaPrefs.ownIdr) 0L else IDR_SPLICE_MS
        if (h.core.spliceMs != spliceMs) {
            AppLog.i("BRIDGE свой IDR в passthrough: ${if (spliceMs > 0) "раз в $spliceMs мс" else if (transcode) "выключен (перекодирование)" else "выключен в настройках для разработчиков"}")
            h.core.spliceMs = spliceMs
        }
        h.core.carVwId = aaPrefs.carPreset == CarPreset.VW_ID_UNYX
        h.core.videoLimitedRange = VideoRangePrefs(this).effectiveLimitedRange(aaPrefs.carPreset)
        acquireSessionWakeLocks()
        CarLifeState.running = true
        stopRequested = false

        val sref = arrayOfNulls<CarLifeSession>(1)
        val s = CarLifeSession(transport, cfg, h.core, PhoneThermal(this), PhoneCalls(this, aaPrefs.callsToHu), onHuSize = { w, hh -> aaPrefs.saveHuSize(w, hh) }) { reason -> main.post { onSessionClosed(sref[0]!!, reason) } }
        sref[0] = s
        session = s
        s.start()
        h.onUsbSessionStarted()
    }

    /** Единицы поля time видеопакета на это подключение (раздел для разработчиков) + строка в лог, чтобы по логу было видно режим. */
    private fun applyVideoTime(aaPrefs: AaPrefs) {
        CarLifeSession.VIDEO_TIME_MS = aaPrefs.videoTimeMs
        AppLog.i("видео: time пакета в ${if (CarLifeSession.VIDEO_TIME_MS) "мс" else "секундах"}")
    }

    private fun createHost(aaPrefs: AaPrefs, chosen: VideoGeometry, mode: VideoGeometry, densityOverride: Int, previous: BridgeHost?): BridgeHost? {
        return try {
            val loaded = AaCreds.load(this, aaPrefs.certSet)
            AaState.setupError = null
            AaState.reset()
            AaState.cert = loaded.creds.certSet + if (loaded.error != null) " (ОТКАТ с ${loaded.requested})" else ""
            AaState.status = "мост: старт"
            val log = { line: String, ui: Boolean -> AppLog.i(line, ui) }
            val core = AaBridgeCore(
                log,
                clockUs = { SystemClock.elapsedRealtimeNanos() / 1_000 },
                connectingText = getString(R.string.aa_ph_connecting),
                waitingText = getString(R.string.aa_ph_wait_frame),
                disconnectedText = getString(R.string.aa_ph_lost),
                startServerText = getString(R.string.aa_ph_start_server),
            )
            core.micModeProvider = { aaPrefs.micMode }
            val audio = getSystemService(AudioManager::class.java)
            core.phoneCallProvider = {
                when (audio?.mode) {
                    AudioManager.MODE_RINGTONE -> PhoneCall.RINGING
                    AudioManager.MODE_IN_CALL -> PhoneCall.ACTIVE
                    else -> PhoneCall.IDLE                  // IN_COMMUNICATION не берём: так же выглядит голос ассистента
                }
            }
            core.musicRateProvider = { aaPrefs.musicRate }
            core.mediaChunkProvider = { aaPrefs.mediaChunk }
            core.voiceChunkProvider = { aaPrefs.voiceChunk }
            core.ttsPrerollProvider = { aaPrefs.ttsPreroll }
            core.navChannelProvider = { aaPrefs.navChannel }
            core.touchDecimationProvider = { aaPrefs.touchDecimation }
            core.dupDownFilterProvider = { aaPrefs.dupDownFilter }
            core.pauseHeartbeatProvider = { aaPrefs.pauseHeartbeat }
            core.frameLimit15kProvider = { aaPrefs.frameLimit15k }
            core.phoneMic = PhoneMicCapture(applicationContext)
            core.usbAudioEnabled = aaPrefs.usbAudio
            EqLive.settings = aaPrefs.eq
            core.transcodeEnabled = aaPrefs.transcode
            core.refDecoderFactory = { sink -> RefDecoder(sink) { AppLog.i(it, false) } }
            core.videoMode = mode
            core.densityOverride = densityOverride
            // h529: поля справа/снизу только для SPS-кропа в прямом проброске; транскодер режет центр
            val bottom = !aaPrefs.transcode && mode.spsCropable
            core.marginsAtBottom = bottom
            if (bottom) AppLog.i("BRIDGE SPS-кроп: поля ${mode.marginW} px справа и ${mode.marginH} px снизу (ui_config.margins), интерфейс в левом верхнем углу")
            core.expectFeatureConfig = true
            if (chosen != mode) AppLog.i("BRIDGE видео-режим ${chosen.label} недоступен без перекодирования, использую ${mode.label}")
            // аудио-синки (MEDIA/SPEECH) объявляются в момент запроса телефона, когда уже известно решение по звуку
            val conn = AaConnector(
                core, loaded.creds, log,
                options = { AapOptions(sdProvider = { mode.sdOptions(fullAudio = core.audioViaUsb, densityOverride = densityOverride, carMake = aaPrefs.carMake, marginsAtBottom = bottom) }) },
            )
            AppLog.i("BRIDGE звук по USB: ${if (aaPrefs.usbAudio) "включён (решение по FEATURE_CONFIG ГУ)" else "выключен в UI"}")
            AppLog.i("BRIDGE: AA cert=${loaded.creds.certSet}, grace=${BridgeHost.GRACE_MS} мс")
            val ref = arrayOfNulls<BridgeHost>(1)
            val h = BridgeHost(core, conn, scheduler, log, previous = previous, onTornDown = {
                main.post {
                    core.dispose()      // режим AA ядро не переиспользует: новый хост = новое ядро
                    if (host === ref[0]) host = null
                    AppLog.i("BRIDGE: AA закрыта полностью")
                    if (session == null && host == null && !linkWaiting && !wifiBMode && !usbToAirPending && dongle == null && !boxOn) finish()
                }
            })
            ref[0] = h
            h
        } catch (e: AaCertsMissingException) {
            AppLog.e("BRIDGE не стартовал: нет сертификата head unit", e)
            AaState.setupError = e.message
            AaState.status = "ошибка: нет сертификата"
            null
        } catch (e: Throwable) {
            AppLog.e("BRIDGE не стартовал (сертификаты AA)", e)
            AaState.setupError = getString(R.string.svc_bridge_failed, "${e.javaClass.simpleName}: ${e.message}")
            AaState.status = "ошибка: мост не стартовал"
            null
        }
    }

    /**
     * Foreground-тип connectedDevice; microphone добавляем, только если есть RECORD_AUDIO и микрофон телефона
     * вообще может понадобиться (режим не «машина»): иначе SecurityException. Из фона Android 14+ тип microphone
     * не даёт (while-in-use) - тогда остаёмся на connectedDevice.
     */
    private fun startForegroundTyped(n: Notification) {
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val micWanted = AaPrefs(this).micMode != MicMode.CAR &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micWanted) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            startForeground(NOTIF_ID, n, type)
            if (micWanted) AppLog.i("сервис: foreground-тип connectedDevice|microphone")
        } catch (e: Exception) {      // SecurityException или ForegroundServiceStartNotAllowedException
            AppLog.e("сервис: foreground-тип с microphone не дали, остаюсь на connectedDevice", e)
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
    }

    /** Старт не удался: если жив AA-хост (идёт grace), сервис не гасим, иначе finish. */
    private fun failStart() {
        if (linkWaiting || dongle != null || boxOn) return      // идёт ожидание машины по воздуху, свистка или бокса: сервис нужен
        val h = host
        if (h != null && !h.isDead) return
        if (h == null) finish()
    }

    private fun onSessionClosed(s: CarLifeSession, reason: String) {
        AppLog.i("сервис: сессия завершена ($reason)")
        if (session !== s) return
        session = null
        markCarSeen()
        CarLifeState.wirelessSession = false
        if (dongle != null && !stopRequested) {
            // свисток: ServerSocket живёт дальше, стик подключится заново; сервис не гасим
            CarLifeState.wireless = getString(R.string.dongle_state_waiting, DongleListener.PORT)
            CarLifeState.status = CarLifeState.wireless!!
            WLog.ev(WLog.TCP, "dongle-rearm", "after" to reason)
        }
        if (wifiBMode && autoStarted && !autoMode && !stopRequested) {
            // машина ушла по Bluetooth, пока шла беспроводная сессия (ГУ держала Wi-Fi): ожидание заново не начинаем
            wifiBMode = false
            autoStarted = false
            CarLifeState.wireless = null
            CarLifeState.wlStage = WlStage.OFF
            btProbe.stop("машина ушла")
            stopCarNet(CarNetEvent.AUTO_OFF, "auto-off")
            WLog.ev(WLog.TRIGGER, "auto-off", "after" to "session")
        }
        if (!wifiBMode && autoMode && !stopRequested && BuildConfig.WIRELESS_BETA && s.transportKind == TransportCaps.USB_AOA.kind) {
            // кабель выдернули, а машина рядом по Bluetooth: новый ACL не придёт, ждать по воздуху начнём сами (h214)
            usbToAirPending = true
            main.removeCallbacks(usbToAirTick)
            main.postDelayed(usbToAirTick, USB_TO_AIR_MS)
            WLog.ev(WLog.LINK, "usb-to-air-armed", "ms" to USB_TO_AIR_MS)
        }
        // бокс: коннектор сессии отпускаем (раньше поле жило до finish, и следующий startBox отвечал «уже иду»);
        // в режиме BOX переподключаемся сами
        val wasBox = box != null
        stopBox("сессия закрыта")
        if (boxWanted && !stopRequested) scheduleBoxRearm(afterSession = true)
        else if (wasBox) CarLifeState.wlStage = WlStage.OFF
        val h = host
        if (h == null) {
            if ((!wifiBMode && !usbToAirPending && dongle == null && !boxOn) || stopRequested) finish()
        } else {
            // обрыв USB: CarLife закрыт, AA держим graceMs (или закрываем сразу, если Стоп)
            h.onUsbSessionClosed(immediate = stopRequested)
        }
        if (wifiBMode && !stopRequested) {
            // беспровод: ГУ ушла (обрыв Wi-Fi, выключили машину) - снова маяк и ожидание, AA пока тёплая (grace)
            CarLifeState.wireless = getString(R.string.wl_state_lost)
            CarLifeState.wlStage = WlStage.WAIT
            WLog.ev(WLog.LINK, "rearm", "after" to reason)
            main.postDelayed({
                if (wifiBMode && !stopRequested && session == null && !linkWaiting) startWifiB()
            }, WIFI_B_REARM_MS)
        }
    }

    /** Partial wake lock: keep the bridge and the encoders running while the session is live. */
    private fun acquireSessionWakeLocks() {
        // таймаут 4 ч снимает lock сам, но объект остаётся: проверяем isHeld, не null
        val wl = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "headswap:session")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (!wl.isHeld) wl.acquire(4 * 60 * 60 * 1000L)
    }

    private fun releaseSessionWakeLocks() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun finish() {
        stopDongle("finish")
        boxWanted = false
        main.removeCallbacks(boxRearmTick)
        stopBox("finish")
        CarLifeState.wlStage = WlStage.OFF
        stopCarNet(CarNetEvent.STOP, "finish")
        CarLifeState.running = false
        releaseSessionWakeLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(detachReceiver)
        } catch (_: Exception) {
        }
        stopRequested = true
        alive = false
        autoMode = false
        cancelAutoOff()
        cancelHint()
        stopCarNet(CarNetEvent.DESTROY, "destroy")
        boxWanted = false
        main.removeCallbacks(boxRearmTick)
        CarLifeState.wlStage = WlStage.OFF
        pendingTcp6?.abort()
        stopDongle("сервис уничтожен")
        stopBox("сервис уничтожен")
        btProbe.stop("сервис уничтожен")
        audioDiag.stop()
        audioDiag.onSpeech = null
        session?.close("сервис уничтожен")
        host?.shutdown("сервис уничтожен")
        scheduler.shutdownNow()      // после stopRequested BridgeHost закрывается сразу (immediate), grace больше не планируется
        releaseSessionWakeLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.yegorkapomidorka.headswap.STOP"
        /** Беспровод (бета): ждать машину по Wi-Fi, ветка B (хотспот телефона + маяк). */
        const val ACTION_WIFI_B = "com.yegorkapomidorka.headswap.WIFI_B"
        /** Свисток: слушать :7250, стик в USB ГУ подключается по Wi-Fi и несёт поток аксессуара. Выключается общим [ACTION_STOP]. */
        const val ACTION_DONGLE = "com.yegorkapomidorka.headswap.DONGLE"
        /** Режим бокса: телефон идёт к боксу smartBox (BT-рукопожатие AA → Wi-Fi бокса → :6733). Выключается [ACTION_STOP]. */
        const val ACTION_BOX = "com.yegorkapomidorka.headswap.BOX"
        /** Режим BOX: Bluetooth бокса подключился (ACL_CONNECTED) - подключаться к нему, после обрыва переподключаться. */
        const val ACTION_BOX_AUTO = "com.yegorkapomidorka.headswap.BOX_AUTO"
        /** Новый сокет свистка ждёт закрытия старой сессии: 15 × 200 мс. */
        private const val DONGLE_REPLACE_TRIES = 15
        private const val DONGLE_REPLACE_STEP_MS = 200L
        /** Выбранная машина подключилась по Bluetooth (ACL_CONNECTED): ждать по Wi-Fi, пока она рядом. */
        const val ACTION_WIFI_B_AUTO = "com.yegorkapomidorka.headswap.WIFI_B_AUTO"
        /** Машина отключилась по Bluetooth (ACL_DISCONNECTED): через debounce снять ожидание. */
        const val ACTION_WIFI_B_AUTO_OFF = "com.yegorkapomidorka.headswap.WIFI_B_AUTO_OFF"
        private const val CHANNEL = "bridge"
        private const val IDR_SPLICE_MS = 2000L             // период своего IDR в passthrough
        private const val NOTIF_ID = 1
        private const val HINT_NOTIF_ID = 2
        private const val USB_TO_AIR_NOTIF_ID = 5
        /** Пауза после конца USB-сессии перед ожиданием по воздуху: успеть увидеть переподключение аксессуара. */
        private const val USB_TO_AIR_MS = 3_000L
        private const val USB_TO_AIR_NOTIF_MS = 60_000L
        private const val BT_HINT_NOTIF_ID = 3
        private const val WIFI_OFF_NOTIF_ID = 4
        /** Сервис создан и не уничтожен (один процесс): ресиверу ACL незачем будить пустой сервис ради отбоя. */
        @Volatile var alive = false
            private set
        /** debug tcp6: сколько ждать все 6 сокетов ГУ. */
        private const val TCP6_WAIT_MS = 60_000L
        /** Ветка B: сколько маячить и ждать ГУ (человек включает хотспот и открывает CarLife на ГУ). */
        private const val WIFI_B_WAIT_MS = 10 * 60_000L
        /** Пауза перед новым ожиданием после обрыва беспроводной сессии. */
        private const val WIFI_B_REARM_MS = 1_500L
        /** Авторежим: сколько ждать нового ACL_CONNECTED после ACL_DISCONNECTED, прежде чем гасить ожидание. */
        private const val AUTO_OFF_DEBOUNCE_MS = 10_000L
        /** Авторежим: через сколько ожидания без 6/6 показать подсказку про Wi-Fi. */
        private const val AUTO_HINT_MS = 30_000L
    }
}
