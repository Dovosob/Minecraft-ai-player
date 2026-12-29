# MinePilot AI

**Plug any AI coding agent or LLM directly into Minecraft as an autonomous, cheat-free survival teammate.**

Works out of the box with **Claude Code**, **OpenAI Codex CLI**, **DeepSeek**, **Gemini**, **Cursor**, **Windsurf**, **Antigravity**, **OpenRouter**, and **local Ollama** — on **both vanilla and heavily modded NeoForge 1.21.1 servers** (including **Create**, Valkyrien Skies / Aeronautics, Radmin VPN LAN worlds, and SMPs).

> [Читать на русском (README.ru.md)](README.ru.md)

---

## Why MinePilot AI instead of Mineflayer?

Traditional Node.js bots (like Mineflayer) emulate network packets and break on modded servers (NeoForge, Create, custom blocks, physics engines, custom chat/auth plugins).

**MinePilot AI runs inside a real Minecraft 1.21.1 NeoForge client** using a **Split-Brain Architecture**:

```mermaid
flowchart LR
    subgraph LLM["Any AI Agent / LLM (High-Level Commander)"]
        CC["Claude Code / Codex / Cursor / Antigravity"]
        DS["DeepSeek / OpenAI / Gemini / Ollama"]
    end

    subgraph Bridge["Zero-Dependency Python Bridge"]
        MCP["mcp-server/minepilot_mcp.py (MCP stdio)"]
        AGT["agent/minepilot_agent.py (LLM Runner)"]
        CLI["cli/minepilot.py (CLI)"]
    end

    subgraph MC["Real Minecraft 1.21.1 NeoForge Client"]
        HTTP["HttpBridgeServer (127.0.0.1:25590)"]
        REF["ReflexEngine (20 TPS: anti-drown, auto-eat, creeper evade, combat, night retreat)"]
        FSM["TaskEngine (16 autonomous FSM tasks over Baritone)"]
    end

    CC -->|MCP JSON-RPC| MCP
    DS -->|OpenAI / Anthropic API| AGT
    MCP -->|HTTP JSON| HTTP
    AGT -->|HTTP JSON| HTTP
    CLI -->|HTTP JSON| HTTP
    HTTP --> REF
    HTTP --> FSM
```

- **Zero wasted tokens:** 20-TPS survival reflexes and multi-minute tasks (`CHOP_WOOD`, `MINE_ORE`, `QUARRY`, `CRAFT`, `DEPOSIT`, `SMELT`, `HUNT`, `SLEEP`, `GUARD`, `PVP`) execute natively in Java. Your LLM sleeps until a player writes in chat or a task completes!
- **Modded-server ready:** Works on Create, Mekanism, AE2, Perfect Blocks, Radmin IPv6 LAN servers, and protects modded machinery from ever being broken.
- **Zero Python dependencies:** Both the MCP server and the standalone LLM runner use only Python 3.10+ stdlib (`json`, `urllib`, `socket`). No `pip install` required.
- **100% legit survival:** Uses real Minecraft GUI clicks (chests, furnaces, 2x2 & 3x3 crafting tables), real combat timing (strafe + jump-crits + shield), and real movement (Baritone + sprint-jumping).

---

## Quick Start (3 Minutes)

### Step 1 — Install the Mod in Minecraft 1.21.1 (NeoForge)

Create a separate Minecraft client profile (e.g. in **PrismLauncher**, NeoForge `21.1.x` for MC `1.21.1`) for your AI account, and place two `.jar` files into its `mods/` folder:
1. **`minepilot-1.0.0.jar`** (from [`dist/minepilot-1.0.0.jar`](dist/minepilot-1.0.0.jar), or build from `mod/`)
2. **`baritone-api-neoforge-1.11.3.jar`** (from [Baritone Releases](https://github.com/cabaletta/baritone/releases))

Launch the game and join your server (or LAN world). Verify the bridge is live:

```bash
python cli/minepilot.py doctor
```

---

### Step 2 — Connect Your AI Agent

#### Option A: Claude Code (MCP)
```bash
claude mcp add minepilot -- python /ABSOLUTE/PATH/TO/minepilot-ai/mcp-server/minepilot_mcp.py
```
Or open this repository directly in Claude Code — [`.mcp.json`](.mcp.json) and [`CLAUDE.md`](CLAUDE.md) are already configured!

#### Option B: OpenAI Codex CLI (MCP)
Add to `~/.codex/config.toml` (see [`examples/codex.config.toml`](examples/codex.config.toml)):
```toml
[mcp_servers.minepilot]
command = "python"
args = ["/ABSOLUTE/PATH/TO/minepilot-ai/mcp-server/minepilot_mcp.py"]
```
Then run `codex` and tell it: *"Connect to Minecraft via MinePilot, check status, and help players in chat."*

#### Option C: DeepSeek / OpenAI / Gemini / Anthropic / Ollama (Standalone Runner)
Run a fully autonomous AI teammate straight from your terminal (zero pip installs!):

```bash
# DeepSeek
export DEEPSEEK_API_KEY="sk-..."
python agent/minepilot_agent.py --provider deepseek --bot-name Neon --trigger "neon,неон"

# OpenAI
export OPENAI_API_KEY="sk-..."
python agent/minepilot_agent.py --provider openai --model gpt-4o-mini

# Anthropic Claude
export ANTHROPIC_API_KEY="sk-ant-..."
python agent/minepilot_agent.py --provider anthropic

# Google Gemini
export GEMINI_API_KEY="..."
python agent/minepilot_agent.py --provider gemini

# 100% Free Local Ollama (no API key!)
python agent/minepilot_agent.py --provider ollama --model qwen2.5:14b
```

#### Option D: Cursor / Windsurf / Antigravity / Cline
Add the snippet from [`examples/claude-code.mcp.json`](examples/claude-code.mcp.json) to your IDE's MCP configuration.

---

## Autonomous Survival Capabilities

### 20-TPS Native Java Reflexes (`ReflexEngine.java`)
- **Anti-Drowning:** Forces jump-surfacing when underwater air drops below 60%.
- **Creeper Evade:** Instant escape sprint when a Creeper comes within 6.5 blocks, seamlessly resuming Baritone afterwards.
- **Smart Auto-Eat & Auto-Heal:** Pauses task, equips best safe food (skips rotten flesh / spider eyes / raw chicken), eats to full, and resumes seamlessly.
- **Combat Reflexes:** Strafing, sprint-spacing, jump-crits on full attack cooldown, offhand shield blocking against Skeletons.
- **Night Self-Preservation:** Retreats to base and sleeps when unarmored outdoors at night.
- **Human Habits:** Auto-equips best armor & offhand shield, keeps hotbar organized (weapon/pick/axe/shovel/food), closes base wooden doors behind itself, sprint-jumps on clear flat ground, and prevents Baritone water-pillar deadlocks.
- **0ms Chat Kill-Switch:** Instantly halts all activity if any player says a configured stop word (`stop`, `halt`, `стоп`, `стой`, `остановись`, etc.).

### 16 High-Level FSM Tasks (`TaskEngine.java`)
| Task | Parameters | What It Does |
|---|---|---|
| `CHOP_WOOD` | `wood`, `count` | Leaf-verified wild tree felling (never chops log houses!), auto-crafts axe, replants saplings, picks up drops (10m), returns home |
| `MINE_ORE` | `ore`, `count` | Freeze-free ore scanner, tracks real drop items (`raw_iron`, `coal`, `diamond`, etc.), avoids liquids on 5 faces, respects base no-dig buffer, picks up drops |
| `QUARRY` | `size`, `cx`, `cz`, `topY`, `botY` | Serpentine row-by-row shaft excavator, plugs lava, places torches, auto-crafts pickaxes & deposits when full |
| `CRAFT` | `item`, `count` | Full 2x2 & 3x3 crafting (planks, sticks, torches, crafting table, tools, swords, armor, shield, chest, furnace) |
| `DEPOSIT` | `item` | Walks to base chests and quick-moves items via real Chest GUI (keeps tools & food) |
| `SMELT` | `item` | Loads raw ores + fuel into nearby furnace via real Furnace GUI |
| `LOOT_FURNACE` | — | Collects smelted outputs from all nearby furnaces |
| `HUNT` | `count` | Hunts wild cows/pigs/sheep/chickens outside base radius and collects raw meat |
| `SLEEP` | — | Walks to own bed (`ownBedPos`) and sleeps until morning |
| `GUARD` | `player` | Escorts a teammate and intercepts nearby hostile mobs |
| `PVP` | `player` | 1v1 sparring with strafing, jump-crits, and anti-pillar block breaking |
| `GOTO` | `x`, `y`, `z`, `place` | Baritone surface/cave navigation |
| `FOLLOW` | `player` | Follows a player |
| `DROP` | `item`, `player` | Looks at a teammate and throws requested items cleanly |
| `RETURN_BASE` | — | Returns to saved `basePos` |
| `IDLE` | — | Cancels active task & closes open GUIs |

---

## Configuration (`config/minepilot.properties`)

Generated automatically on first launch in `<minecraft>/config/minepilot.properties`:

```properties
host=127.0.0.1
port=25590
auth_token=
base_no_dig_radius=20
chat_max_length=240
enable_sprint_jump=true
enable_night_retreat=true
stop_words=stop,halt,freeze,стоп,стой,остановись,хватит,не ломай,не трогай
protected_namespaces=create,perfectblocks,mekanism,ae2,appliedenergistics2,thermal,immersiveengineering,farmersdelight,botania,refinedstorage
```

Override anytime via environment variables (`MINEPILOT_PORT`, `MINEPILOT_HOST`, `MINEPILOT_TOKEN`) or JVM args (`-Dminepilot.port=25591`). This lets you even run **multiple AI bots simultaneously** on different ports!

---

## Building From Source

### Option 1: Standard Gradle Build
Drop `baritone-api-neoforge-1.11.3.jar` into `mod/libs/` and run:
```bash
cd mod
./gradlew build
```

### Option 2: Fast Zero-Gradle Local Build (PrismLauncher)
If you already have a NeoForge 1.21.1 instance in PrismLauncher:
```bash
python scripts/build_jar.py
```
This compiles all Java sources directly into `dist/minepilot-1.0.0.jar` in ~5 seconds.

---

## Running Tests

```bash
python -m unittest discover -s tests -v
```

---

## License

MIT — see [LICENSE](LICENSE). Built for the Minecraft & AI developer community.
