---
name: headswap-lint
description: Диагностика Android lint и проверка регрессий в Headswap по правилам, файлам и строкам.
---
Исходная сводка в docs/QWEN-LITE.md, раздел L0.1. Используй android_reports как подсказку, проверь свежесть отчёта. Воспроизведи через (cd android && bash gradlew --no-watch-fs :app:lintDebug).
Сравни идентификатор правила, путь, символ или ресурс и сообщение с базой. Одинаковое количество ошибок может скрывать новую ошибку.
Для NewApi проверь все точки входа на API 29. Для MissingTranslation проверь placeholders и локали. Для TEMPLATE_RENDERER прочитай ADR 0022. Сохрани Bidi-проверку для RTL.
Не скрывай падения с помощью baseline.xml, lintOptions, suppress или continue-on-error. Сообщи новые, оставшиеся и устранённые проблемы отдельно.
