#!/usr/bin/env python3
"""
MinePilot AI — Zero-Dependency CLI for testing, controlling, and diagnosing the bot.

Examples:
  python cli/minepilot.py doctor
  python cli/minepilot.py status
  python cli/minepilot.py say "Hello from MinePilot!"
  python cli/minepilot.py task type=CHOP_WOOD wood=birch_log count=32
  python cli/minepilot.py task type=MINE_ORE ore=iron_ore count=20
  python cli/minepilot.py discover-lan
  python cli/minepilot.py connect fdfd::1ae6:1ed7 52188
  python cli/minepilot.py watch
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.parse
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "mcp-server"))
import minepilot_mcp as bridge  # noqa: E402


def cmd_doctor(_args: argparse.Namespace) -> int:
    print(f"MinePilot Bridge URL: {bridge.BASE_URL}")
    print(f"Python Version:       {sys.version.split()[0]}")
    try:
        health = bridge.http_get("/health", timeout=3.0)
        print(f"Bridge Health:        OK ({health})")
        st = bridge.http_get("/status", timeout=3.0)
        print(f"In-Game:              {st.get('inGame')} (screen={st.get('screen')!r})")
        if st.get("inGame"):
            print(f"Player:               {st.get('name')} @ {st.get('pos')} HP={st.get('health')} Food={st.get('food')}")
            print(f"Active Task:          {st.get('task')}")
        return 0
    except Exception as exc:
        print(f"Bridge Health:        UNREACHABLE ({exc})")
        print("Hint: Launch Minecraft 1.21.1 (NeoForge) with minepilot-1.0.0.jar and Baritone in mods/.")
        return 1


def main() -> int:
    ap = argparse.ArgumentParser(description="MinePilot AI CLI")
    ap.add_argument("--url", help="Override MinePilot bridge URL (default: http://127.0.0.1:25590)")
    ap.add_argument("--token", help="Override MinePilot bearer token")
    sub = ap.add_subparsers(dest="command", required=True)

    sub.add_parser("doctor", help="Check bridge connectivity and bot health")
    sub.add_parser("status", help="Print full JSON status snapshot")

    p_say = sub.add_parser("say", help="Send a chat message or slash command")
    p_say.add_argument("message", nargs="+")

    p_task = sub.add_parser("task", help="Start an FSM task using key=value args")
    p_task.add_argument("kv", nargs="+", help="e.g. type=CHOP_WOOD wood=all count=32")

    p_cmd = sub.add_parser("cmd", help="Run a /cmd action using key=value args")
    p_cmd.add_argument("kv", nargs="+", help="e.g. action=set_base x=0 y=70 z=0")

    p_blocks = sub.add_parser("blocks", help="Scan nearby blocks")
    p_blocks.add_argument("--radius", "-r", type=int, default=16)
    p_blocks.add_argument("--filter", "-f", default="")
    p_blocks.add_argument("--limit", type=int, default=80)

    p_bar = sub.add_parser("baritone", help="Run a Baritone command")
    p_bar.add_argument("cmd_text", nargs="+")

    p_lan = sub.add_parser("discover-lan", help="Discover Minecraft LAN/Radmin servers via multicast")
    p_lan.add_argument("--timeout", type=float, default=3.5)

    p_conn = sub.add_parser("connect", help="Connect Minecraft client to host port")
    p_conn.add_argument("host")
    p_conn.add_argument("port", type=int, nargs="?", default=25565)

    p_watch = sub.add_parser("watch", help="Wait for next chat message or FSM event")
    p_watch.add_argument("--since-chat", type=int, default=0)
    p_watch.add_argument("--since-event", type=int, default=0)
    p_watch.add_argument("--timeout", type=float, default=120.0)

    args = ap.parse_args()
    if args.url:
        bridge.BASE_URL = args.url.rstrip("/")
    if args.token:
        bridge.AUTH_TOKEN = args.token.strip()

    if args.command == "doctor":
        return cmd_doctor(args)
    if args.command == "status":
        print(json.dumps(bridge.http_get("/status"), ensure_ascii=False, indent=2))
        return 0
    if args.command == "say":
        print(json.dumps(bridge.http_post("/chat", " ".join(args.message)), ensure_ascii=False))
        return 0
    if args.command == "task":
        params = dict(kv.split("=", 1) for kv in args.kv if "=" in kv)
        qs = urllib.parse.urlencode(params)
        print(json.dumps(bridge.http_post(f"/task?{qs}"), ensure_ascii=False))
        return 0
    if args.command == "cmd":
        params = dict(kv.split("=", 1) for kv in args.kv if "=" in kv)
        qs = urllib.parse.urlencode(params)
        print(json.dumps(bridge.http_post(f"/cmd?{qs}"), ensure_ascii=False))
        return 0
    if args.command == "blocks":
        qs = urllib.parse.urlencode({"r": args.radius, "filter": args.filter, "limit": args.limit})
        print(json.dumps(bridge.http_get(f"/blocks?{qs}", timeout=8.0), ensure_ascii=False, indent=2))
        return 0
    if args.command == "baritone":
        print(json.dumps(bridge.http_post("/baritone", " ".join(args.cmd_text)), ensure_ascii=False))
        return 0
    if args.command == "discover-lan":
        servers = bridge.discover_lan_servers(args.timeout)
        print(json.dumps({"servers": servers}, ensure_ascii=False, indent=2))
        return 0
    if args.command == "connect":
        qs = urllib.parse.urlencode({"host": args.host, "port": args.port})
        print(json.dumps(bridge.http_post(f"/connect?{qs}"), ensure_ascii=False))
        return 0
    if args.command == "watch":
        res = bridge.wait_for_events(args.since_chat, args.since_event, args.timeout)
        print(json.dumps(res, ensure_ascii=False, indent=2))
        return 0
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
