# Локальный Qwen4 для Headswap Lite

Модель работает в Splash на хосте. Qwen Code и DeepSeek Harness запускаются из корня проекта в одном окружении с Git, Gradle и Python. Каждый клиент подключается к одному и тому же локальному OpenAI-совместимому API. Для начала используйте один клиент.

## Запуск

В текущем контейнере зависимости уже установлены. На новой машине нужны Bash, Git, Python 3.12 с venv, npm, OpenSSL 3, ffmpeg и ripgrep. Для Android дополнительно нужны JDK 17 и SDK из [плана](QWEN-LITE.md). В новой копии выполните один раз `bash dev/ai/run.sh install`. Установка требует доступа к npm и PyPI. Последний шаг проверяет доступность Splash.

| Задача | Команда |
|---|---|
| Проверить окружение и синтетический вызов инструмента | `bash dev/ai/run.sh doctor --bench` |
| Интерактивная работа | `bash dev/ai/run.sh qwen` |
| DeepSeek Harness в браузере | `bash dev/ai/run.sh web` |
| Разовая задача в режиме чтения | `bash dev/ai/run.sh headless --permission-mode read-only 'Найди через symbol_files все вызовы UsbDetachPolicy'` |
| Сложный разбор | `HEADSWAP_EFFORT=high bash dev/ai/run.sh qwen` |
| Полное окно при необходимости | `HEADSWAP_CONTEXT=163840 HEADSWAP_EFFORT=high bash dev/ai/run.sh web` |

Web слушает 127.0.0.1 на порту 3080. Используйте ссылку входа, которую печатает DSH. Она даёт доступ к сессии, не публикуйте её. В VS Code для контейнера пробросьте порт 3080 локально при необходимости. Остановка через Ctrl+C.

На хосте без контейнера добавляйте `SPLASH_HOST=127.0.0.1` перед командой. В контейнере используется `host.internal`, порт 8000, его можно изменить через SPLASH_PORT. При необходимости на Linux добавьте в параметры Docker `--add-host=host.internal:host-gateway`. Для сети с другим именем проверьте настройки Host в Splash.

## Splash

Текущий сервер уже отвечает. Для работы только на хосте достаточно привязки к loopback.

```bash
splash serve --host 127.0.0.1 --port 8000 \
  --model unsloth/Qwen4-35B-A3B-GGUF:UD-Q4_K_M \
  --max-memory 28G --max-context 160K --kv-format int8
```

Для доступа из контейнера сохраните вашу рабочую привязку только в доверенной сети с ограничением входящих соединений. По [документации Splash](https://github.com/incoai/splash/blob/main/docs/server.md) --allowed-host проверяет заголовок Host. Привязка 0.0.0.0 открывает прослушивание на всех IPv4-интерфейсах. Ограничьте доступ на хосте. Локальный адаптер использует заглушку для API без авторизации. Не подставляйте облачные ключи.

## Настройка нагрузки

- По умолчанию клиент планирует 65 536 токенов контекста и до 8192 токенов ответа, reasoning effort low. Для анализа жизненного цикла сессии и межмодульных изменений попробуйте high. Допустимы low, high, xhigh и окно от 16 384 до 163 840. Смена профиля создаёт отдельную историю.
- Клиентское ограничение помогает раньше сокращать историю. Оно не меняет резерв памяти сервера. При memory_pressure=warning сравните с меньшим серверным окном на следующем запуске. Для одного пользователя можно проверить --max-concurrent-requests 1. Не меняйте одновременно несколько параметров.
- Сравнивайте одинаковую задачу с одной и той же исходной ревизией. Запишите холодное и повторное время, cached_tokens, корректность вызовов и результат тестов. Для измерения скорости разработки используйте правку с известным тестом. Короткий doctor измеряет только вызов функции.
- Держите одну задачу на сессию. Из длинных логов передавайте краткую сводку. Не запускайте одновременно два редактирующих агента в одном дереве. Внешние MCP для файлов, shell, GitHub и веб-поиска не требуются для локальной сборки.

## Навыки и плагины

Общий источник навыков — .agents/skills. [DSH](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/subsystems/skills.md) читает каталог проекта, [Qwen Code](https://qwenlm.github.io/qwen-code-docs/en/users/features/skills/) получает ссылку из изолированного профиля.

| Навык | Когда применять |
|---|---|
| headswap-context | Найти точки входа и подготовить передачу состояния |
| headswap-verify | Выбрать проверки и разобрать падения |
| headswap-lint | Сравнить находки с исходными 141 ошибкой |
| splash-local | Проверить API, кэш и MCP |
| baseline, prune, security, carlife-testing | Зафиксировать базу, убирать функции поэтапно, проверить разрешения и транспорт |

Для первого задания в Qwen Code введите `/headswap-context`, затем попросите проанализировать L0.1 из docs/QWEN-LITE.md без изменения файлов.

DSH использует встроенные плагины llm-pi-ai, agent-default-model, skill-filesystem, tool-skill, tool-fs, tool-fs-search, tool-bash и mcp-client. [Модель DSH](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/user/guide/providers.md) задаётся через временно подключаемый Cordis patch. Для Qwen заданы [modelProviders](https://qwenlm.github.io/qwen-code-docs/en/users/configuration/model-providers/) и [mcpServers](https://qwenlm.github.io/qwen-code-docs/en/users/features/mcp/).

Один stdio-сервер dev/mcp/server.py предоставляет project_status, symbol_files и android_reports. Он не запускает сборку, не принимает команду shell и не открывает сетевой порт. android_reports читает локальные XML, которые могут устареть. .qwenignore сокращает файловый поиск. Штатные инструменты клиента имеют отдельные права, поэтому проверяйте запросы на исполнение команд и не включайте безусловное подтверждение.

Профили находятся в ~/.local/state/headswap под идентификатором пути проекта. Генерируемые settings.json и splash.patch.yml обновляются при запуске. Постоянные изменения вносите в dev/ai/configure.py. Глобальные настройки Qwen и DSH не перезаписываются. Версии для установки закреплены в dev/ai/run.sh. Данные .local, состояния сессий, токены и секреты в Git не добавляйте.
