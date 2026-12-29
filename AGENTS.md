# MinePilot AI — Agent Operating Guide (AGENTS.md)

This file teaches any coding agent (OpenAI Codex, Antigravity, Cursor, Windsurf, OpenCode) how to play Minecraft smartly via the **MinePilot MCP Server**.

## Golden Rules
1. **Event-driven loop (never busy-poll):**
   - Start by calling `get_bot_status` to read current position, inventory, `last_chat_seq`, and `last_event_seq`.
   - Start long-running survival work with ONE `run_task` call (`CHOP_WOOD`, `MINE_ORE`, `QUARRY`, `HUNT`, `CRAFT`, `DEPOSIT`, `SMELT`, `SLEEP`, etc.).
   - Immediately call `wait_for_events(since_chat_seq=..., since_event_seq=..., timeout_seconds=120)` to sleep until a player chats or the task finishes.
2. **Never run Baritone `mine` on modded servers:**
   - Calling `baritone_command("mine ...")` on modded servers (e.g. Create) can freeze the Minecraft render thread while scanning thousands of modded blockstates.
   - Always use `run_task(type="MINE_ORE", ore="iron_ore", count=20)` or `run_task(type="CHOP_WOOD", wood="all", count=32)` instead.
3. **Never spam in-game chat:**
   - Reply concisely (under 200 characters) when a player addresses you, asks a question, or when reporting task completion or a real blocker (out of food/pickaxes).
   - Match the players' language naturally.
4. **Respect player builds and beds:**
   - Run `bot_command(action="set_base", ...)` or `bot_command(action="set_bed", ...)` once the bot claims its own bed at base so `SLEEP` never occupies another player's bed and `MINE_ORE` respects the 20-block no-dig buffer.
   - If stuck in bed, call `bot_command(action="wake")`.
5. **100% legit survival:**
   - Never use cheat commands (`/give`, `/tp`, `/gamemode`). Gather resources, craft tools, smelt ores, and fight fairly.
