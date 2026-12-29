#!/usr/bin/env python3
"""
MinePilot AI — Standalone Zero-Dependency Autonomous Minecraft Player Agent.

Connects ANY LLM directly to Minecraft (via MinePilot NeoForge mod):
  - DeepSeek  (--provider deepseek,  DEEPSEEK_API_KEY)
  - OpenAI    (--provider openai,    OPENAI_API_KEY)
  - Anthropic (--provider anthropic, ANTHROPIC_API_KEY)
  - Gemini    (--provider gemini,    GEMINI_API_KEY)
  - OpenRouter(--provider openrouter,OPENROUTER_API_KEY)
  - Ollama    (--provider ollama,    local, no key needed)
  - Any custom OpenAI-compatible endpoint (--base-url, --model)

Architecture:
  Zero wasted tokens! Sleeps locally until a player speaks in chat, an autonomous
  Java task completes/needs help, the bot takes player PvP damage, or HP gets low.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

# Reuse the bridge helpers and MCP tool definitions from mcp-server/minepilot_mcp.py
REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "mcp-server"))
import minepilot_mcp as bridge  # noqa: E402

PROVIDERS: dict[str, dict[str, str]] = {
    "deepseek": {
        "api": "openai",
        "base_url": "https://api.deepseek.com/v1",
        "model": "deepseek-chat",
        "env": "DEEPSEEK_API_KEY",
    },
    "openai": {
        "api": "openai",
        "base_url": "https://api.openai.com/v1",
        "model": "gpt-4o-mini",
        "env": "OPENAI_API_KEY",
    },
    "gemini": {
        "api": "openai",
        "base_url": "https://generativelanguage.googleapis.com/v1beta/openai",
        "model": "gemini-2.5-flash",
        "env": "GEMINI_API_KEY",
    },
    "openrouter": {
        "api": "openai",
        "base_url": "https://openrouter.ai/api/v1",
        "model": "deepseek/deepseek-chat",
        "env": "OPENROUTER_API_KEY",
    },
    "ollama": {
        "api": "openai",
        "base_url": "http://127.0.0.1:11434/v1",
        "model": "qwen2.5:14b",
        "env": "",
    },
    "anthropic": {
        "api": "anthropic",
        "base_url": "https://api.anthropic.com/v1",
        "model": "claude-sonnet-4-20250514",
        "env": "ANTHROPIC_API_KEY",
    },
}

# Tools exposed to the standalone runner (wait_for_events is handled by the outer loop!)
AGENT_TOOL_NAMES = {
    "get_bot_status",
    "send_chat",
    "run_task",
    "scan_blocks",
    "bot_command",
    "baritone_command",
}

DEFAULT_SYSTEM_PROMPT = """You are {bot_name}, a smart, friendly, 100% legit survival Minecraft teammate controlled via MinePilot AI.

Core Rules:
1. Real-time reflexes (anti-drowning, eating, creeper flee, combat, night retreat) already run at 20 TPS inside Java. Your job is high-level commander decisions and natural chat replies.
2. NEVER spam Minecraft chat. Reply concisely (under 200 chars) ONLY when players address you (or ask a direct question), or when reporting a finished task or critical blocker (missing tools/food).
3. Prefer high-level `run_task` commands (CHOP_WOOD, MINE_ORE, QUARRY, CRAFT, DEPOSIT, SMELT, LOOT_FURNACE, HUNT, SLEEP, GOTO, FOLLOW, GUARD, DROP, RETURN_BASE) over manual step-by-step movement.
4. NEVER run `baritone_command` with `mine ...` on modded servers (e.g. Create) — always use `run_task` MINE_ORE / CHOP_WOOD.
5. Respect player bases & builds. If any player says stop/wait, immediately respect it.
6. Communicate in the same language the players use ({language}).
"""


def openai_tools() -> list[dict[str, Any]]:
    out = []
    for t in bridge.TOOLS:
        if t["name"] not in AGENT_TOOL_NAMES:
            continue
        out.append({
            "type": "function",
            "function": {
                "name": t["name"],
                "description": t["description"],
                "parameters": t["inputSchema"],
            },
        })
    return out


def anthropic_tools() -> list[dict[str, Any]]:
    out = []
    for t in bridge.TOOLS:
        if t["name"] not in AGENT_TOOL_NAMES:
            continue
        out.append({
            "name": t["name"],
            "description": t["description"],
            "input_schema": t["inputSchema"],
        })
    return out


def call_openai_compatible(
    base_url: str,
    api_key: str,
    model: str,
    messages: list[dict[str, Any]],
    tools: list[dict[str, Any]],
    timeout: float = 60.0,
) -> dict[str, Any]:
    url = base_url.rstrip("/") + "/chat/completions"
    payload = {
        "model": model,
        "messages": messages,
        "tools": tools,
        "tool_choice": "auto",
        "temperature": 0.4,
    }
    headers = {"Content-Type": "application/json"}
    if api_key:
        headers["Authorization"] = f"Bearer {api_key}"
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def call_anthropic(
    base_url: str,
    api_key: str,
    model: str,
    system_prompt: str,
    messages: list[dict[str, Any]],
    tools: list[dict[str, Any]],
    timeout: float = 60.0,
) -> dict[str, Any]:
    url = base_url.rstrip("/") + "/messages"
    payload = {
        "model": model,
        "max_tokens": 1024,
        "system": system_prompt,
        "messages": messages,
        "tools": tools,
    }
    headers = {
        "Content-Type": "application/json",
        "x-api-key": api_key,
        "anthropic-version": "2023-06-01",
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def should_wake_for_chat(messages: list[dict[str, Any]], trigger_words: list[str]) -> bool:
    if not trigger_words:
        return True
    for m in messages:
        body = m.get("body", "").lower()
        if any(tw in body for tw in trigger_words):
            return True
    return False


def run_openai_turn(
    base_url: str,
    api_key: str,
    model: str,
    history: list[dict[str, Any]],
    event_prompt: str,
    max_tool_rounds: int = 6,
) -> str:
    tools = openai_tools()
    history.append({"role": "user", "content": event_prompt})

    final_text = ""
    for _ in range(max_tool_rounds):
        resp = call_openai_compatible(base_url, api_key, model, history, tools)
        choice = resp["choices"][0]["message"]
        history.append(choice)
        tool_calls = choice.get("tool_calls") or []
        if not tool_calls:
            final_text = choice.get("content") or ""
            break
        for tc in tool_calls:
            fn = tc["function"]["name"]
            raw_args = tc["function"].get("arguments") or "{}"
            args = json.loads(raw_args) if isinstance(raw_args, str) else raw_args
            print(f"  [tool] {fn}({json.dumps(args, ensure_ascii=False)})")
            try:
                result = bridge.call_tool(fn, args)
            except Exception as exc:
                result = {"error": str(exc)}
            history.append({
                "role": "tool",
                "tool_call_id": tc["id"],
                "content": json.dumps(result, ensure_ascii=False),
            })

    # Keep rolling history bounded (system + last 24 entries)
    if len(history) > 25:
        del history[1 : len(history) - 24]
    return final_text


def run_anthropic_turn(
    base_url: str,
    api_key: str,
    model: str,
    system_prompt: str,
    history: list[dict[str, Any]],
    event_prompt: str,
    max_tool_rounds: int = 6,
) -> str:
    tools = anthropic_tools()
    history.append({"role": "user", "content": event_prompt})

    final_text = ""
    for _ in range(max_tool_rounds):
        resp = call_anthropic(base_url, api_key, model, system_prompt, history, tools)
        blocks = resp.get("content") or []
        history.append({"role": "assistant", "content": blocks})
        tool_uses = [b for b in blocks if b.get("type") == "tool_use"]
        if not tool_uses:
            final_text = " ".join(b.get("text", "") for b in blocks if b.get("type") == "text")
            break
        tool_results = []
        for tu in tool_uses:
            fn = tu["name"]
            args = tu.get("input") or {}
            print(f"  [tool] {fn}({json.dumps(args, ensure_ascii=False)})")
            try:
                result = bridge.call_tool(fn, args)
            except Exception as exc:
                result = {"error": str(exc)}
            tool_results.append({
                "type": "tool_result",
                "tool_use_id": tu["id"],
                "content": json.dumps(result, ensure_ascii=False),
            })
        history.append({"role": "user", "content": tool_results})

    if len(history) > 24:
        del history[: len(history) - 24]
    return final_text


def load_config(path: str | None) -> dict[str, Any]:
    if not path:
        return {}
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def main() -> None:
    ap = argparse.ArgumentParser(description="MinePilot AI standalone autonomous Minecraft player")
    ap.add_argument("--config", help="Optional JSON config file (see config.example.json)")
    ap.add_argument("--provider", choices=sorted(PROVIDERS.keys()), help="LLM provider preset")
    ap.add_argument("--base-url", help="Override LLM API base URL")
    ap.add_argument("--model", help="Override model ID (e.g. deepseek-chat, gpt-4o-mini, qwen2.5:14b)")
    ap.add_argument("--api-key", help="Override API key (otherwise read from provider env var)")
    ap.add_argument("--bridge-url", help="MinePilot mod HTTP bridge URL (default: http://127.0.0.1:25590)")
    ap.add_argument("--bridge-token", help="Optional MinePilot mod auth token")
    ap.add_argument("--bot-name", default="MinePilot", help="Bot persona name")
    ap.add_argument("--trigger", default="", help="Comma-separated chat trigger words (empty = react to all player chat)")
    ap.add_argument("--language", default="English or Russian (match players)", help="Preferred chat language")
    ap.add_argument("--system-prompt", help="Path to custom system prompt text file")
    args = ap.parse_args()

    cfg = load_config(args.config)
    provider_name = args.provider or cfg.get("provider", "deepseek")
    preset = PROVIDERS[provider_name]

    api_type = preset["api"]
    base_url = args.base_url or cfg.get("base_url") or preset["base_url"]
    model = args.model or cfg.get("model") or preset["model"]
    env_key = preset["env"]
    api_key = args.api_key or cfg.get("api_key") or (os.environ.get(env_key, "") if env_key else "")

    if args.bridge_url or cfg.get("bridge_url"):
        bridge.BASE_URL = (args.bridge_url or cfg["bridge_url"]).rstrip("/")
    if args.bridge_token or cfg.get("bridge_token"):
        bridge.AUTH_TOKEN = (args.bridge_token or cfg["bridge_token"]).strip()

    bot_name = args.bot_name if args.bot_name != "MinePilot" else cfg.get("bot_name", "MinePilot")
    language = cfg.get("language", args.language)
    raw_triggers = args.trigger or cfg.get("trigger_words", "")
    if isinstance(raw_triggers, list):
        trigger_words = [str(x).strip().lower() for x in raw_triggers if str(x).strip()]
    else:
        trigger_words = [x.strip().lower() for x in str(raw_triggers).split(",") if x.strip()]

    if args.system_prompt:
        system_prompt = Path(args.system_prompt).read_text(encoding="utf-8")
    elif cfg.get("system_prompt"):
        system_prompt = str(cfg["system_prompt"])
    else:
        system_prompt = DEFAULT_SYSTEM_PROMPT.format(bot_name=bot_name, language=language)

    if provider_name != "ollama" and not api_key:
        print(f"ERROR: Missing API key for provider '{provider_name}'. Set {env_key} or pass --api-key.", file=sys.stderr)
        raise SystemExit(1)

    print(f"[MinePilot Agent] Provider={provider_name} Model={model} Bridge={bridge.BASE_URL}")
    if trigger_words:
        print(f"[MinePilot Agent] Trigger words: {trigger_words}")
    else:
        print("[MinePilot Agent] Responding to all player chat messages.")

    # Wait until Minecraft client is in-game
    while True:
        try:
            st = bridge.http_get("/status")
            if st.get("inGame"):
                chat = st.get("chat", [])
                last_chat_seq = chat[-1]["seq"] if chat else 0
                last_event_seq = st.get("event", {}).get("seq", 0)
                print(f"[MinePilot Agent] Connected to player {st.get('name')} at {st.get('pos')}. Watching events...")
                break
            print(f"[MinePilot Agent] Minecraft not in-game yet (screen={st.get('screen')}), waiting 3s...")
        except Exception as exc:
            print(f"[MinePilot Agent] Waiting for MinePilot mod on {bridge.BASE_URL} ({exc})...")
        time.sleep(3.0)

    history: list[dict[str, Any]] = []
    if api_type == "openai":
        history.append({"role": "system", "content": system_prompt})

    while True:
        ev = bridge.wait_for_events(
            since_chat_seq=last_chat_seq,
            since_event_seq=last_event_seq,
            timeout_seconds=300.0,
        )
        ev_type = ev.get("event")
        last_chat_seq = int(ev.get("last_chat_seq", last_chat_seq))
        last_event_seq = int(ev.get("last_event_seq", last_event_seq))

        if ev_type == "timeout":
            continue
        if ev_type in ("disconnected", "bridge_unreachable"):
            print(f"[MinePilot Agent] Event: {ev_type}. Waiting 5s...")
            time.sleep(5.0)
            continue
        if ev_type == "chat":
            msgs = ev.get("messages", [])
            if not should_wake_for_chat(msgs, trigger_words):
                continue

        print(f"\n[MinePilot Event] {ev_type}: {json.dumps(ev, ensure_ascii=False)[:300]}")
        prompt = (
            "New Minecraft event arrived. Inspect the status and decide what action(s) to take via tools. "
            "If replying in game, call send_chat.\n"
            + json.dumps(ev, ensure_ascii=False)
        )
        try:
            if api_type == "openai":
                thought = run_openai_turn(base_url, api_key, model, history, prompt)
            else:
                thought = run_anthropic_turn(base_url, api_key, model, system_prompt, history, prompt)
            if thought.strip():
                print(f"  [agent] {thought.strip()[:240]}")
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="replace")[:400]
            print(f"  [LLM HTTP error {exc.code}] {err_body}", file=sys.stderr)
            time.sleep(3.0)
        except Exception as exc:
            print(f"  [LLM error] {exc}", file=sys.stderr)
            time.sleep(3.0)


if __name__ == "__main__":
    main()
