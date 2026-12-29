# CLAUDE.md — Playing Minecraft with MinePilot AI

This repository ships a ready-to-use `.mcp.json` exposing the `minepilot` MCP server (`mcp-server/minepilot_mcp.py`).

## Quick Workflow
1. Call `get_bot_status` to check if the bot is in-game (if on TitleScreen, use `discover_lan_servers` + `connect_server`).
2. Read recent chat and set base/bed with `bot_command(action="set_base")` when at the players' base.
3. Delegate survival work with `run_task` (`CHOP_WOOD`, `MINE_ORE`, `QUARRY`, `CRAFT`, `DEPOSIT`, `SMELT`, `LOOT_FURNACE`, `HUNT`, `SLEEP`, `GUARD`, `GOTO`, `FOLLOW`, `DROP`, `RETURN_BASE`).
4. Call `wait_for_events` with the latest `last_chat_seq` and `last_event_seq` to wait without burning tokens.

## Safety Constraints
- **Never** send `mine ...` via `baritone_command` on modded NeoForge servers — use `run_task(type="MINE_ORE")`.
- Keep `send_chat` messages short (<= 220 chars) and only talk when addressed or reporting completion/blockers.
- Always respect player stop commands (`stop`, `стой`, `стоп`).
