---
name: headswap-verify
description: Выбор и запуск локальных тестов Headswap, проверка JVM, Python, debug, smoke и соответствия GitHub Actions.
---
Для Python и эмулятора запускай bash dev/scripts/check.sh protocol. Для APK и JVM запускай bash dev/scripts/check.sh build. Полная проверка bash dev/scripts/check.sh включает lint.
Скрипт создаёт временные TLS-ресурсы только для тестов. При прямом запуске Gradle в чистом дереве тесты AA могут падать из-за отсутствующих сертификатов.
Сохраняй объёмный вывод в локальный файл, проверяй exit code, затем прочитай сводку и первую причину каждой ошибки. Используй android_reports для сокращения вывода. Старые XML не подтверждают свежий прогон.
Отдельно сообщи пропуски Windows OCR и ALICE_DUMP_DIR. Установка APK и команды устройства требуют отдельного согласия.
