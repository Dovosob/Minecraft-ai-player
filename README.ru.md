# MinePilot AI (Русская документация)

**Универсальный open-source мост, позволяющий подключить ЛЮБОГО ИИ-агента (Claude Code, OpenAI Codex, DeepSeek, Gemini, Cursor, Antigravity, локальную Ollama) в Minecraft как полноценного автономного игрока-тиммейта.**

В отличие от JS-ботов вроде Mineflayer, которые ломаются на модовых сборках, **MinePilot AI работает внутри настоящего клиента Minecraft 1.21.1 (NeoForge + Baritone)** — поэтому без проблем заходит на любые ванильные и модовые серверы (**Create**, Create Aeronautics, Radmin VPN LAN-миры и обычные SMP) и играет на 100% честно без читов.

---

## Как это устроено (Split-Brain архитектура)

1. **Java-мод (`mod/`, NeoForge 1.21.1)** — 20 раз в секунду держит автономные рефлексы выживания (анти-утопление, бегство от криперов, авто-еда с продолжением задачи, авто-броня/щит, ночное отступление, закрытие дверей, спринт-прыжки, 0ms стоп-слова в чате) и 16 высокоуровневых задач (`CHOP_WOOD`, `MINE_ORE`, `QUARRY`, `CRAFT`, `DEPOSIT`, `SMELT`, `LOOT_FURNACE`, `HUNT`, `SLEEP`, `GUARD`, `PVP`, `GOTO`, `FOLLOW`, `DROP`, `RETURN_BASE`, `IDLE`).
2. **Локальный HTTP JSON мост (`127.0.0.1:25590`)** — отдаёт живой снапшот мира (координаты, ХП, еда, инвентарь, чат, игроки рядом) и принимает команды.
3. **MCP-сервер (`mcp-server/minepilot_mcp.py`)** и **автономный LLM-раннер (`agent/minepilot_agent.py`)** — **ноль внешних Python-зависимостей** (только стандартная библиотека Python 3.10+, без `pip install`). LLM не тратит токены на каждый шаг: спит на `wait_for_events` и просыпается только при сообщении в чате, завершении задачи или опасности.

---

## Быстрый старт за 3 минуты

### 1. Установка мода в Minecraft 1.21.1 (NeoForge)
Создайте отдельный профиль клиента (удобнее всего в **PrismLauncher** с оффлайн-ником для бота, NeoForge `21.1.x` на Minecraft `1.21.1`) и положите в папку `mods/`:
1. `dist/minepilot-1.0.0.jar`
2. `baritone-api-neoforge-1.11.3.jar`

Запустите клиент и зайдите на сервер. Проверьте связь:
```bash
python cli/minepilot.py doctor
```

### 2. Подключение вашего ИИ-агента

#### Claude Code
```bash
claude mcp add minepilot -- python /ПОЛНЫЙ/ПУТЬ/К/minepilot-ai/mcp-server/minepilot_mcp.py
```
Или просто откройте папку `minepilot-ai` в Claude Code — `.mcp.json` и `CLAUDE.md` уже настроены.

#### OpenAI Codex CLI
Добавьте в `~/.codex/config.toml`:
```toml
[mcp_servers.minepilot]
command = "python"
args = ["/ПОЛНЫЙ/ПУТЬ/К/minepilot-ai/mcp-server/minepilot_mcp.py"]
```

#### DeepSeek (одной командой!)
```bash
set DEEPSEEK_API_KEY=sk-...
python agent/minepilot_agent.py --provider deepseek --bot-name Неон --trigger "неон,neon"
```

#### Локальная Ollama (бесплатно, без API-ключей!)
```bash
python agent/minepilot_agent.py --provider ollama --model qwen2.5:14b --bot-name Неон --trigger "неон"
```

#### Поиск LAN / Radmin-серверов друзей
```bash
python cli/minepilot.py discover-lan
python cli/minepilot.py connect <host> <port>
```

---

## Настройка (`config/minepilot.properties`)

При первом запуске мод создаёт файл `config/minepilot.properties` в папке клиента. Там можно поменять порт (`port=25590`), включить токен (`auth_token=...`), радиус защиты дома от копания (`base_no_dig_radius=20`), список стоп-слов (`stop_words`) и защищённые моды (`protected_namespaces`). Если запустить два клиента на разных портах (`-Dminepilot.port=25591`), можно поселить на сервер сразу целую команду ИИ-ботов!

---

## Сборка из исходников

Быстрая сборка без Gradle (если есть PrismLauncher с NeoForge 1.21.1):
```bash
python scripts/build_jar.py
```
Или стандартная сборка через Gradle (`mod/build.gradle`) + прогон автотестов:
```bash
python -m unittest discover -s tests -v
```
