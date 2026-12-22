# Headswap Lite · задания для локального Qwen
> Ветка lite/bridge уже прошла этапы удаления. Перед работой смотрите [текущий статус](LITE-STATUS.md) и [аудит](LITE-PERMISSIONS.md). Пути и номера строк ниже относятся к исходной версии. Повторно удалять компоненты не нужно.

Цель — оставить Android Auto через CarLife с USB AOA и Wi-Fi, видео, звуком, микрофоном, тачем, кнопками, профилями ГУ, восстановлением связи и ПК-эмулятором. Ветка подготовки содержит проверки. Удаление функций начнётся с отдельной ветки после проверки исходной версии.

## Старт

С Linux x86_64 нужны Git, Bash, ripgrep, JDK 17, Android SDK command-line tools в PATH, ANDROID_HOME, Python 3.12 с venv и FFmpeg с ffprobe, OpenSSL 3. На чистой Ubuntu выполните один раз

```bash
sudo apt-get install -y ffmpeg fonts-dejavu-core tesseract-ocr tesseract-ocr-{eng,rus,fra,ara,chi-sim}
git clone --branch lite/bridge https://github.com/allnorth/headswap-lite.git
cd headswap-lite
git remote add upstream https://github.com/YegorkaPomidorka/headswap.git
git remote set-url --push upstream DISABLED
git config remote.pushDefault origin
bash dev/scripts/bootstrap.sh
sdkmanager "platforms;android-37.0" "build-tools;36.0.0" "platform-tools"
bash dev/scripts/check.sh
```

В готовой рабочей копии пропустите клонирование и настройку существующих remotes. Согласие с лицензиями даёт владелец. Gradle запускайте через wrapper из android. В репозитории есть модули app и dongle. Для Lite сборка и тесты ограничены app. При изменениях общих зависимостей добавьте проверку dongle. Для запуска Qwen достаточно доступа к файлам проекта и терминалу. Не передавайте модели переменные авторизации, содержимое ключей и личные логи.

## Текст задания на одну сессию

> Ты работаешь локально в Headswap Lite. Выполни один указанный ниже этап, начни с L0, если нет отчёта. Прочитай AGENTS.md, CLAUDE.md, docs/ARCHITECTURE.md, docs/aa-headunit.md, docs/carlife-protocol.md, docs/carlife-v2-handshake.md и ADR по затронутой теме. Сначала покажи SHA, статус дерева, точки входа, общие зависимости и тесты. Не перезаписывай чужие изменения. Если нужно удаление, сначала добавь проверку сохраняемого поведения. Не меняй константы протокола, applicationId, версию или подпись. Оставь внешний ADB и debug/smoke. Не скачивай ключи. Без отдельного разрешения запрещены команды на устройстве, установка APK и публикация. Выполни проверки из этого документа. При ошибке воспроизведи её на базе, укажи причину и останови дальнейшее удаление. Отчитайся по шаблону в конце. Один этап — отдельный коммит с явными путями.

## L0. Зафиксировать исходное состояние

```bash
git status --short --branch
git rev-parse HEAD
git remote -v
bash dev/scripts/check.sh protocol
bash dev/scripts/check.sh android
bash dev/scripts/audit.sh
(cd android && bash gradlew :app:dependencies --configuration releaseRuntimeClasspath)
git diff --check
```

Для каждого запуска check.sh создаёт две временные самоподписанные пары для loopback-тестов AA. Только тестовые загрузчики читают HEADSWAP_TEST_CERTS. Каталог удаляется при выходе. Эти сертификаты не попадают в APK и не проверяют совместимость с настоящими сертификатами ГУ. Прямой вызов Gradle без check.sh не создаёт тестовые пары.

Проверяйте код возврата каждой команды. Аудит выводит совпадения для ручного разбора. Изучите также AIDL, ресурсы, assets, тесты, интенты, рефлексию, сетевые клиенты, экспорт компонентов и вывод личных данных. При чистой базе создайте ветку от проверенного SHA, например `git switch -c lite/l1`. При локальных правках используйте отдельный чистый клон. До первого удаления согласуйте отчёт о базе, включая пропуски и доступность стенда.

## Порядок изменений

Пути Kotlin ниже указаны от android/app/src/main/java/com/yegorkapomidorka/headswap. Для каждого этапа обязательны проверки L0 и сравнение с предыдущим SHA. Если удаляемая функция имела общие классы, перенесите их вместе с тестами до удаления. Обновляйте docs/ARCHITECTURE.md в том же коммите.

| Этап | Что проверить и изменить | Когда можно продолжать |
|---|---|---|
| L1. Защитить мост | Проследить MainActivity → BridgeService → CarLifeSession → aa/AaBridge. Покрыть старые настройки режима, отключение USB, повторный вход, выбор профиля и флаги ГУ. Проверить ProtocolHandshakeTest, ProtocolTest, aa/TouchPacerTest, link/TransportTest, link/car и link/wifi. | Есть тесты отключения USB при наличии, отсутствии и неизвестном состоянии аксессуара. Для кнопок, звука, тача и reconnect записан результат стенда или явный пробел проверки. |
| L2. Встроенный ADB | Сначала отделить активацию с телефона от Desktop. Найти dex/PhoneAdb, AdbDiscovery, AdbResolveQueue, PhoneActivationService, запросы сопряжения и кнопки в UI. Удалить встроенный клиент и Kadb. Проверить JitPack в android/settings.gradle.kts, настройки упаковки, корутины и версии плагинов по оставшимся потребителям. | В runtimeClasspath нет Kadb. Нет фонового обнаружения adbd и сопряжения. Временно сохраняется независимая активация Desktop с ПК. Внешний adb для стенда работает. |
| L3. Desktop | Убрать выбор режима и ветвление в aa/BridgeMode, ui/ModeCards, HeadswapApp, MainActivity и BridgeService. Старое значение desktop должно открывать AA. Затем разобрать dex, launcher, desktop, embed, carapp, notify, AIDL, VdmHostProvider и сервисы в манифесте. Удалять только подтверждённые зависимости. | Сохранён dex/UsbDetachPolicy или его эквивалент и тесты. BridgeService.kt:229 использует эту логику вне Desktop. Сохранены link/car/CarProfile, настройки ГУ, USB, Wi-Fi, управление и звук. Нет запуска виртуального дисплея. |
| L4. Обновления | Запланировано отдельным изменением. Проследить update/Updater, UpdateLogic, InstallReceiver, вызовы в MainActivity, настройки, загрузку и установку APK. Отделить общую диагностику и экспорт логов. | Нет запросов за обновлением, загрузки APK и запуска установщика. Проверены старые настройки и холодный старт без сети. |
| L5. Разрешения | Для каждого uses-permission составить таблицу «API, вызов, сценарий, поведение при отказе». Сверить запросы UI и итоговые манифесты. Удалять только лишнее после L2–L4. | Проверены запуск с отказом, звонок во время музыки, восстановление звука, микрофон, уведомление сервиса, Wi-Fi и привязка ГУ. |
| L6. Приёмка | Повторить матрицу ниже. Проверить зависимости, debug, smoke, release, документацию и лицензии. | В release отсутствуют отладочные входы, установщик, Desktop и встроенный ADB. Для каждого непроверенного сценария указан риск. |

В L5 кандидаты READ_CONTACTS и READ_CALL_LOG объявлены в AndroidManifest.xml:53–54. Их использует launcher/PhoneController.kt:60–61,121–179, запрос есть в ui/SettingsScreen.kt:1380. PhoneCalls.kt:15 и CarLifeSession.kt:237 описывают работу с состоянием без номера. Разберите READ_PHONE_STATE отдельно, проверьте CALL_PHONE и ANSWER_PHONE_CALLS. REQUEST_INSTALL_PACKAGES на строке 61 снимается после удаления установщика. Не удаляйте сетевые разрешения по совпадению с именами ADB. Проверьте Wi-Fi Direct, Bluetooth, CompanionDeviceManager и доступ к локальной сети для разных API.

## Матрица приёмки

1. **Без телефона.** Запустить оба режима check.sh. Сверить JUnit XML в android/app/build/test-results/testDebugUnitTest и отчёт lint в android/app/build/reports. Отдельно записать skipped. Не скрывать падения повторным запуском.
2. **После разрешения на тестовый телефон.** Прочитать pc-headunit/README.md и .claude/skills/stand/SKILL.md. Использовать пакет с суффиксом .smoke. Stream — ПК слушает 7240, телефон подключается через adb reverse. В tcp6 телефон слушает шесть портов, ПК подключается через adb forward. Для модели ГУ использовать --hu honda и --hu mazda. Проверить handshake, первый IDR, отсутствие зависания видео, MEDIA/TTS, голос, тач по краям, кнопки, паузу и возобновление.
3. **Сбои связи.** В tcp6 проверить --kill-chan VIDEO --kill-after 10, затем TOUCH. Записать закрытие остальных каналов и успех новой сессии. Повторить три цикла. Не проверять 5277 пустым connect/close. Отдельно проверить реальную Wi-Fi сеть и повторное подключение по docs/wireless-e2b-home.md.
4. **Стоящий автомобиль.** Отдельно проверить настоящий USB AOA, отсоединение и возврат кабеля, Wi-Fi, кнопки руля, микрофон, звонок и восстановление звука. Записать модель ГУ, профиль и версии Android/AA без личных данных.
5. **Release локально.** Только с уже разрешёнными локальными ресурсами. Сравнить merged manifests debug/smoke/release в app/build/intermediates после задач :app:processDebugMainManifest, :app:processSmokeMainManifest и :app:processReleaseMainManifest. В release BridgeService не экспортирован, src/release/.../DebugTransport.kt игнорирует debug_tcp, debug_tcp6 и debug_wifi_b. Проверить реальный код открытия сокетов и releaseRuntimeClasspath. Не обходить syncAaCerts. Сохранить GPL-3.0, атрибуцию и исключение AGPL для pc-headunit/proto.

## Отчёт Qwen

Укажите этап, исходный и итоговый SHA, изменённые пути и причины, результаты команд с количеством тестов и пропусков, изменения разрешений и зависимостей, непроверенные сценарии и следующий допустимый шаг. Для отката собственного опубликованного коммита используйте отдельный git revert после согласования. Не переписывайте историю и не объединяйте ветку с main автоматически.

## Зафиксированная база подготовки

- 20 декабря 2026 года. В исходной папке отсутствовал .git. Оба main на GitHub указывали на `945027f9f28faf27c03461f850c59f811e18fa6d` (4.4.2, code 86). После привязки дерева Git показал отличия в .gitignore, android/gradle.properties и режиме исполнения gradlew, а также локальные файлы devkit. Локальные настройки Gradle не входят в опубликованную ветку.
- До настройки SDK команда check.sh упала на лицензиях и отсутствии Android SDK Platform 37.0 и Build Tools 36.0.0. Установлены оба компонента, Gradle дополнительно установил Platform-Tools. Проверка :app:tasks --all показала assembleSmoke и testDebugUnitTest. Проект использует Gradle 9.8.0, AGP 9.4.1, JDK 17, minSdk 29 и targetSdk 37.
- Первый запуск pc-headunit дал 46 успешных, 10 пропущенных, 1 упавший тест test_tcp6_kill_chan_bridge_does_not_close_others. Повтор с NumPy и OpenCV дал 57 успешных и 10 пропущенных. Отдельно tools дал 8 успешных тестов и 13 подпроверок.
- Новый тест test_local_shutdown_after_kill_is_not_a_peer_disconnect воспроизвёл ошибку до исправления. В 4cd1b51 добавлен выход из peer_gone при уже остановленной сессии. После этого все 12 тестов TCP6 прошли. Общая команда protocol на e6d8275 дала 66 успешных, 10 пропущенных и 13 успешных подпроверок. Девять пропусков относятся к сертификатам PC-эмулятора, один к OCR прежнего стенда.
- В [первом запуске CI](https://github.com/allnorth/headswap-lite/actions/runs/50612114084) сборка использует чистое дерево без AA-ключей. Такая сборка проверяет компиляцию и упаковку. Для полноценной AA-сессии нужны разрешённые локальные ресурсы. Телефон, настоящий USB AOA, Wi-Fi в машине и выпуск APK в эту проверку не входят.
- На чистом дереве e6d8275 обе задачи assemble прошли, а из 1455 JVM-тестов два упали (AaServerCheckTest.realProbeAgainstFakePhoneClosesWithByeBye и realProbeOnClosedPortIsRefusedWithDetail), 25 пропущены. AaSessionProbe перехватывал исключение о недоступных сертификатах. С временными сертификатами результат Python — 75 пройденных, 13 успешных подпроверок и один пропуск OCR прежнего стенда.
- После подключения временных сертификатов JUnit XML показывает 1454 успешных теста из 1455 и один пропуск AliceAudioTest.live_dumps_from_phone (нет ALICE_DUMP_DIR). Проверены итоговые манифесты — BridgeService экспортирован в debug/smoke и закрыт в release. В releaseRuntimeClasspath присутствуют Kadb 2.1.5, spake2-java 1.1.1 и Bouncy Castle 1.86. В debug/smoke APK из чистого дерева нет PEM.

## L0.1. Разобрать исходные ошибки lint до удаления функций

На чистом дереве e6d8275 Android lint 9.4.1 сообщил о 141 ошибке, 268 предупреждениях и 4 подсказках. Android-код приложения и ресурсы при подготовке ветки не менялись. В 90259c7 на GitHub шаг сборки и JVM-тестов уже прошёл. В дальнейшем workflow показывает три отдельных результата — protocol, android и lint. Для проверки только сборки и JVM используйте `bash dev/scripts/check.sh build`, для полного результата оставьте `bash dev/scripts/check.sh`. Ошибки lint приводят к ненулевому коду возврата.

| Правило | Ошибок | Где начать |
|---|---:|---|
| MissingTranslation | 110 | strings_settings.xml (101), strings_dev.xml (6), strings_wl_state.xml (3). Проверить локали и параметры форматирования. |
| NewApi | 19 | VdmHostMain.kt (11), DesktopMusicPlayback.kt (4), ShellHostLink.kt (4). Проверить достижимость вызовов API 31/33 на minSdk 29. |
| RestrictedApi | 6 | CarUiMapper.kt:237,252 и CarAppSession.kt:378. Проверить использование IconCompat.getBitmap. |
| BidiSpoofing | 5 | DesktopHomeState.kt:113,118, HeadswapState.kt:133,145, SettingsScreen.kt:1942. Проверить управляющие символы и RTL-отображение. |
| ReservedSystemPermission | 1 | AndroidManifest.xml:67, TEMPLATE_RENDERER. Прочитать ADR 0022 и проверить совместную установку smoke и release до изменения. |

Сначала проверьте каждую группу на исходном SHA. Для сохраняемых функций заведите отдельные исправления. Для удаляемых фиксируйте, какие ошибки ушли с кодом, после каждого этапа. Не отключайте lint и не перезаписывайте исходную статистику. Если lint пока красный, продолжать удаление можно только после разбора и согласования исходных ошибок. К приёмке нужен успешный полный прогон.
