# Разрешения Headswap Lite

Поддержка начинается с API 29, targetSdk 37. Таблица отражает обращения из кода. Последний столбец задаёт проверки на телефоне. Для обычных разрешений без системного диалога проверяют наличие в манифесте и работу функции.

| Разрешение | API и место запроса | Сценарий | Что проверить при отказе или сбое |
|---|---|---|---|
| READ_PHONE_STATE | С 31 при включении в SettingsScreen, PhoneCalls | Передача состояния звонка без номера в TELE_STATE и MODULE_STATUS | Без разрешения флаг выключен. Проверить паузу и возврат звука AA |
| NEARBY_WIFI_DEVICES | С 33, SettingsScreen и P2pJoin | Подключение Wi-Fi Direct и сети машины | Ручной повтор запроса, доступность USB |
| ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION | До 32 включительно, совместный запрос в SettingsScreen | Совместимость с запросами Wi-Fi предыдущих версий | Проверить отказ и выдачу только приблизительного местоположения |
| ACCESS_LOCAL_NETWORK | С 37, SettingsScreen и NetProbe | Входящие TCP и UDP-маяки CarLife | Проверить сообщение о недоступности сети и запуск AA через USB |
| BLUETOOTH_CONNECT, BLUETOOTH | Первое с 31 по запросу, второе до 30 при установке | CarPairing, CarBtState, RFCOMM в CarlifeBtProbe и BoxConnector | Нет привязки и автостарта. Проверить ручной запуск |
| RECORD_AUDIO | OnboardingScreen и SettingsScreen | Запасной микрофон телефона | Проверить режим микрофона ГУ без выдачи доступа |
| POST_NOTIFICATIONS | С 33 в OnboardingScreen | Уведомление работающего моста | Проверить запуск и остановку через приложение |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | Системные настройки из Readiness | Работа в фоне | Заблокировать телефон, проверить восстановление связи после сна |
| REQUEST_COMPANION_RUN_IN_BACKGROUND, REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND | При привязке в CarPairing, второй с 31 | CompanionDeviceManager и фоновый запуск по событию Bluetooth | Отменить привязку, проверить ручное подключение |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_CONNECTED_DEVICE, FOREGROUND_SERVICE_MICROPHONE | BridgeService, отдельные разрешения типов с 34 | Длительная сессия и условное добавление типа microphone | Проверить тип сервиса при запрете RECORD_AUDIO |
| INTERNET, WAKE_LOCK | При установке, AapSession и BridgeService | Loopback AA, сеть CarLife, активная сессия при выключенном экране | Проверить разрыв TCP и переподключение без зависания |
| CHANGE_NETWORK_STATE, ACCESS_NETWORK_STATE | При установке, CarNetwork и BoxConnector | Запрос сети и контроль доступности | Проверить тайм-аут и повторный выбор сети |
| ACCESS_WIFI_STATE, CHANGE_WIFI_STATE | При установке, BoxConnector и P2pJoin | Wi-Fi, удержание соединения, Wi-Fi Direct | Проверить отключение радио и восстановление |

## Что удалено

Контакты, история и управление телефонной картой относились к удалённому launcher/PhoneController. Убраны READ_CONTACTS, READ_CALL_LOG, CALL_PHONE и ANSWER_PHONE_CALLS. Для AA PhoneCalls использует только состояние звонка. Удалённый установщик был единственным потребителем REQUEST_INSTALL_PACKAGES. Собственного поиска Bluetooth и управления сопряжением через BluetoothAdapter нет, выбор выполняет системный CompanionDeviceManager. Поэтому убран BLUETOOTH_ADMIN на API 29–30. Совместимость со старыми устройствами требует стенда. Удалено объявление TEMPLATE_RENDERER для хоста Car App.

## Повторная проверка

Запуск из корня с локальными ресурсами AA, необходимыми Gradle для release.

```bash
(cd android && bash gradlew :app:processDebugMainManifest :app:processSmokeMainManifest :app:processReleaseMainManifest :app:dependencies --configuration releaseRuntimeClasspath)
python3 tools/test_lite.py android/app/build/intermediates/merged_manifest/{debug/processDebugMainManifest,smoke/processSmokeMainManifest,release/processReleaseMainManifest}/AndroidManifest.xml
```
