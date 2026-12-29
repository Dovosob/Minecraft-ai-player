#!/usr/bin/env python3
"""
MinePilot AI — Zero-Dependency MCP (Model Context Protocol) Server.

Connects Claude Code, OpenAI Codex CLI, Cursor, Windsurf, Cline, Antigravity,
or any MCP-compatible AI coding agent directly to a running Minecraft client
with the MinePilot NeoForge mod installed.

Requires only Python 3.10+ standard library (no pip install needed).

Environment variables:
  MINEPILOT_URL    Base URL of the MinePilot mod HTTP bridge (default: http://127.0.0.1:25590)
  MINEPILOT_TOKEN  Optional bearer token matching config/minepilot.properties
"""

from __future__ import annotations

import json
import os
import re
import socket
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from typing import Any

PROTOCOL_VERSION = "2024-11-05"
SERVER_INFO = {"name": "minepilot-ai", "version": "1.0.0"}

BASE_URL = os.environ.get("MINEPILOT_URL", "http://127.0.0.1:25590").rstrip("/")
AUTH_TOKEN = os.environ.get("MINEPILOT_TOKEN", "").strip()

CHAT_LINE_RE = re.compile(r"^<([^>]+)>\s*(.*)$")


def _headers(extra: dict[str, str] | None = None) -> dict[str, str]:
    h = {"Accept": "application/json"}
    if AUTH_TOKEN:
        h["Authorization"] = f"Bearer {AUTH_TOKEN}"
    if extra:
        h.update(extra)
    return h


def http_get(path: str, timeout: float = 5.0) -> dict[str, Any]:
    req = urllib.request.Request(f"{BASE_URL}{path}", headers=_headers(), method="GET")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def http_post(path: str, body: str = "", timeout: float = 5.0) -> dict[str, Any]:
    req = urllib.request.Request(
        f"{BASE_URL}{path}",
        data=body.encode("utf-8"),
        headers=_headers({"Content-Type": "text/plain; charset=utf-8"}),
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def discover_lan_servers(timeout_seconds: float = 3.0) -> list[dict[str, Any]]:
    """Listen for Minecraft LAN server multicast announcements on IPv4 and IPv6 (Radmin VPN)."""
    found: dict[str, dict[str, Any]] = {}
    deadline = time.monotonic() + max(0.5, min(timeout_seconds, 10.0))

    sockets: list[socket.socket] = []
    # IPv4 multicast 224.0.2.60:4445
    try:
        s4 = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        s4.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s4.bind(("", 4445))
        mreq = struct.pack("4sl", socket.inet_aton("224.0.2.60"), socket.INADDR_ANY)
        s4.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
        s4.setblocking(False)
        sockets.append(s4)
    except OSError:
        pass

    # IPv6 multicast ff75:230::60:4445 (used by Radmin VPN & IPv6 LAN)
    try:
        s6 = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        s6.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s6.bind(("::", 4445))
        mreq6 = socket.inet_pton(socket.AF_INET6, "ff75:230::60") + struct.pack("@I", 0)
        s6.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_JOIN_GROUP, mreq6)
        s6.setblocking(False)
        sockets.append(s6)
    except OSError:
        pass

    try:
        while time.monotonic() < deadline and sockets:
            for s in sockets:
                try:
                    data, addr = s.recvfrom(2048)
                    text = data.decode("utf-8", errors="replace")
                    motd_m = re.search(r"\[MOTD\](.*?)\[/MOTD\]", text)
                    port_m = re.search(r"\[AD\](\d+)\[/AD\]", text)
                    if port_m:
                        host = addr[0]
                        port = int(port_m.group(1))
                        key = f"{host}:{port}"
                        found[key] = {
                            "host": host,
                            "port": port,
                            "motd": motd_m.group(1) if motd_m else "",
                        }
                except BlockingIOError:
                    pass
                except OSError:
                    pass
            time.sleep(0.1)
    finally:
        for s in sockets:
            try:
                s.close()
            except OSError:
                pass

    return list(found.values())


def wait_for_events(
    since_chat_seq: int = 0,
    since_event_seq: int = 0,
    timeout_seconds: float = 120.0,
    poll_interval: float = 0.5,
) -> dict[str, Any]:
    """Sleep until player chat, FSM task event, low HP warning, or disconnect occurs."""
    deadline = time.monotonic() + max(1.0, min(timeout_seconds, 600.0))
    last_seq = since_chat_seq
    last_evt = since_event_seq

    while time.monotonic() < deadline:
        try:
            st = http_get("/status", timeout=4.0)
        except Exception as exc:
            return {"event": "bridge_unreachable", "error": str(exc)}

        if not st.get("inGame"):
            return {"event": "disconnected", "screen": st.get("screen", ""), "status": st}

        bot_name = st.get("name", "")
        chat = st.get("chat", [])
        new_msgs = []
        for entry in chat:
            seq = int(entry.get("seq", 0))
            if seq > last_seq:
                last_seq = seq
                raw = entry.get("text", "")
                m = CHAT_LINE_RE.match(raw)
                if m:
                    sender, body = m.group(1), m.group(2)
                    if sender != bot_name:
                        new_msgs.append({"seq": seq, "sender": sender, "body": body, "raw": raw})

        evt = st.get("event", {})
        evt_seq = int(evt.get("seq", 0))
        evt_name = evt.get("name", "")

        if new_msgs:
            return {
                "event": "chat",
                "last_chat_seq": last_seq,
                "last_event_seq": evt_seq,
                "messages": new_msgs,
                "status": _compact_status(st),
            }

        if evt_seq > last_evt and evt_name:
            return {
                "event": "fsm_event",
                "fsm_event": evt_name,
                "last_chat_seq": last_seq,
                "last_event_seq": evt_seq,
                "status": _compact_status(st),
            }

        if float(st.get("health", 20.0)) <= 6.0:
            return {
                "event": "critical_health",
                "last_chat_seq": last_seq,
                "last_event_seq": evt_seq,
                "status": _compact_status(st),
            }

        time.sleep(max(0.2, poll_interval))

    try:
        st = http_get("/status", timeout=4.0)
        return {
            "event": "timeout",
            "last_chat_seq": last_seq,
            "last_event_seq": int(st.get("event", {}).get("seq", last_evt)),
            "status": _compact_status(st),
        }
    except Exception:
        return {"event": "timeout", "last_chat_seq": last_seq, "last_event_seq": last_evt}


def _compact_status(st: dict[str, Any]) -> dict[str, Any]:
    return {
        "inGame": st.get("inGame"),
        "name": st.get("name"),
        "pos": st.get("pos"),
        "health": st.get("health"),
        "food": st.get("food"),
        "armor": st.get("armor"),
        "isNight": st.get("isNight"),
        "inWater": st.get("inWater"),
        "sleeping": st.get("sleeping"),
        "base": st.get("base"),
        "bed": st.get("bed"),
        "reflex": st.get("reflex"),
        "task": st.get("task"),
        "players": st.get("players", []),
        "inventory": st.get("inventory", []),
    }


TOOLS: list[dict[str, Any]] = [
    {
        "name": "get_bot_status",
        "description": (
            "Read the Minecraft bot's live state: coordinates, health, hunger, armor, "
            "day/night, base & bed coordinates, active task, reflex status, nearby players, "
            "full inventory, and recent chat messages with sequence numbers."
        ),
        "inputSchema": {"type": "object", "properties": {}, "additionalProperties": False},
    },
    {
        "name": "send_chat",
        "description": "Send a chat message (or slash command starting with '/') in Minecraft. Automatically capped to <= 240 chars.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "message": {"type": "string", "description": "Chat message or slash command to send."}
            },
            "required": ["message"],
            "additionalProperties": False,
        },
    },
    {
        "name": "run_task",
        "description": (
            "Launch an autonomous survival Finite State Machine task in the Java mod (20-TPS reflexes stay active). "
            "Tasks: CHOP_WOOD (wood, count), MINE_ORE (ore, count), QUARRY (size, cx, cz, x1, x2, z1, z2, topY, botY), "
            "HUNT (count), CRAFT (item, count), DEPOSIT (item), SMELT (item), LOOT_FURNACE, SLEEP, "
            "GUARD (player), PVP (player), GOTO (x, y, z, place), FOLLOW (player), DROP (item, player), RETURN_BASE, IDLE."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "type": {
                    "type": "string",
                    "enum": [
                        "CHOP_WOOD", "MINE_ORE", "QUARRY", "HUNT", "CRAFT",
                        "DEPOSIT", "SMELT", "LOOT_FURNACE", "SLEEP", "GUARD",
                        "PVP", "GOTO", "FOLLOW", "DROP", "RETURN_BASE", "IDLE",
                    ],
                },
                "wood": {"type": "string", "description": "Wood filter for CHOP_WOOD (all, oak_log, birch_log, spruce_log, etc.)."},
                "ore": {"type": "string", "description": "Ore block keyword for MINE_ORE (iron_ore, coal_ore, copper_ore, gold_ore, diamond_ore, zinc_ore)."},
                "item": {"type": "string", "description": "Item name for CRAFT, DEPOSIT, SMELT, or DROP (e.g. stone_pickaxe, raw_iron, all)."},
                "count": {"type": "integer", "description": "Target item count for CHOP_WOOD, MINE_ORE, HUNT, CRAFT."},
                "player": {"type": "string", "description": "Player username for FOLLOW, GUARD, PVP, DROP."},
                "x": {"type": "integer", "description": "Target X coordinate for GOTO."},
                "y": {"type": "integer", "description": "Target Y coordinate for GOTO."},
                "z": {"type": "integer", "description": "Target Z coordinate for GOTO."},
                "place": {"type": "boolean", "description": "Allow placing blocks during GOTO (auto-disabled if in water)."},
                "size": {"type": "integer", "description": "Square shaft width for QUARRY (default 5)."},
                "cx": {"type": "integer", "description": "Center X for QUARRY."},
                "cz": {"type": "integer", "description": "Center Z for QUARRY."},
                "x1": {"type": "integer"},
                "x2": {"type": "integer"},
                "z1": {"type": "integer"},
                "z2": {"type": "integer"},
                "topY": {"type": "integer", "description": "Top Y layer for QUARRY."},
                "botY": {"type": "integer", "description": "Bottom Y layer for QUARRY (default -54)."},
            },
            "required": ["type"],
            "additionalProperties": False,
        },
    },
    {
        "name": "wait_for_events",
        "description": (
            "Event-driven sleep: waits until a player writes in Minecraft chat, an autonomous FSM task finishes/fails, "
            "the bot is attacked or hits critical health, or timeout expires. Pass last_chat_seq and last_event_seq "
            "from previous status/event calls so you never miss messages or burn tokens polling."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "since_chat_seq": {"type": "integer", "default": 0},
                "since_event_seq": {"type": "integer", "default": 0},
                "timeout_seconds": {"type": "number", "default": 120},
            },
            "additionalProperties": False,
        },
    },
    {
        "name": "scan_blocks",
        "description": "Scan nearby non-air blocks around the bot (radius 1..32, optional substring filter like 'iron_ore', 'chest', '_bed', 'water').",
        "inputSchema": {
            "type": "object",
            "properties": {
                "radius": {"type": "integer", "default": 16, "minimum": 1, "maximum": 32},
                "filter": {"type": "string", "default": ""},
                "limit": {"type": "integer", "default": 80, "minimum": 10, "maximum": 200},
            },
            "additionalProperties": False,
        },
    },
    {
        "name": "bot_command",
        "description": "Run a direct bot control command: set_base, set_bed, interact (right-click block at x,y,z), sleep, wake (leave bed), respawn, or stop.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "action": {
                    "type": "string",
                    "enum": ["set_base", "set_bed", "interact", "sleep", "wake", "respawn", "stop"],
                },
                "x": {"type": "integer"},
                "y": {"type": "integer"},
                "z": {"type": "integer"},
            },
            "required": ["action"],
            "additionalProperties": False,
        },
    },
    {
        "name": "baritone_command",
        "description": (
            "Execute a raw Baritone command (e.g. 'goto 10 70 -20', 'set allowBreak false', 'cancel'). "
            "WARNING: Never run Baritone 'mine <block>' on modded servers (e.g. Create) — it freezes the client; use run_task MINE_ORE or CHOP_WOOD instead."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {"command": {"type": "string"}},
            "required": ["command"],
            "additionalProperties": False,
        },
    },
    {
        "name": "discover_lan_servers",
        "description": "Listen on IPv4 & IPv6 Minecraft LAN multicast (works with local LAN & Radmin VPN) to discover active friend servers.",
        "inputSchema": {
            "type": "object",
            "properties": {"timeout_seconds": {"type": "number", "default": 3.0}},
            "additionalProperties": False,
        },
    },
    {
        "name": "connect_server",
        "description": "Tell the running Minecraft client to join a multiplayer/LAN server (supports IPv4, IPv6, and hostnames).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "host": {"type": "string"},
                "port": {"type": "integer", "default": 25565},
            },
            "required": ["host"],
            "additionalProperties": False,
        },
    },
]


def call_tool(name: str, args: dict[str, Any]) -> dict[str, Any]:
    if name == "get_bot_status":
        st = http_get("/status")
        chat = st.get("chat", [])
        st["last_chat_seq"] = chat[-1]["seq"] if chat else 0
        st["last_event_seq"] = st.get("event", {}).get("seq", 0)
        return st

    if name == "send_chat":
        return http_post("/chat", str(args["message"]))

    if name == "run_task":
        params: dict[str, str] = {}
        for k, v in args.items():
            if v is not None:
                params[k] = str(v).lower() if isinstance(v, bool) else str(v)
        qs = urllib.parse.urlencode(params)
        return http_post(f"/task?{qs}")

    if name == "wait_for_events":
        return wait_for_events(
            since_chat_seq=int(args.get("since_chat_seq", 0)),
            since_event_seq=int(args.get("since_event_seq", 0)),
            timeout_seconds=float(args.get("timeout_seconds", 120.0)),
        )

    if name == "scan_blocks":
        qs = urllib.parse.urlencode({
            "r": int(args.get("radius", 16)),
            "filter": str(args.get("filter", "")),
            "limit": int(args.get("limit", 80)),
        })
        return http_get(f"/blocks?{qs}", timeout=8.0)

    if name == "bot_command":
        params = {k: str(v) for k, v in args.items() if v is not None}
        qs = urllib.parse.urlencode(params)
        return http_post(f"/cmd?{qs}")

    if name == "baritone_command":
        return http_post("/baritone", str(args["command"]))

    if name == "discover_lan_servers":
        return {"servers": discover_lan_servers(float(args.get("timeout_seconds", 3.0)))}

    if name == "connect_server":
        qs = urllib.parse.urlencode({"host": str(args["host"]), "port": int(args.get("port", 25565))})
        return http_post(f"/connect?{qs}")

    raise ValueError(f"Unknown tool: {name}")


def handle_rpc(msg: dict[str, Any]) -> dict[str, Any] | None:
    method = msg.get("method")
    req_id = msg.get("id")
    params = msg.get("params") or {}

    # Notifications have no id and expect no response
    if req_id is None and method in ("notifications/initialized", "notifications/cancelled"):
        return None

    try:
        if method == "initialize":
            client_proto = params.get("protocolVersion") or PROTOCOL_VERSION
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "protocolVersion": client_proto,
                    "capabilities": {"tools": {}},
                    "serverInfo": SERVER_INFO,
                },
            }

        if method == "ping":
            return {"jsonrpc": "2.0", "id": req_id, "result": {}}

        if method == "tools/list":
            return {"jsonrpc": "2.0", "id": req_id, "result": {"tools": TOOLS}}

        if method == "tools/call":
            tool_name = params.get("name", "")
            tool_args = params.get("arguments") or {}
            try:
                data = call_tool(tool_name, tool_args)
                return {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}],
                        "isError": False,
                    },
                }
            except urllib.error.URLError as exc:
                err_msg = (
                    f"Cannot reach MinePilot mod bridge at {BASE_URL}: {exc}. "
                    "Make sure Minecraft is running with minepilot-*.jar installed."
                )
                return {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "content": [{"type": "text", "text": err_msg}],
                        "isError": True,
                    },
                }
            except Exception as exc:
                return {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "content": [{"type": "text", "text": f"Tool error ({tool_name}): {exc}"}],
                        "isError": True,
                    },
                }

        return {
            "jsonrpc": "2.0",
            "id": req_id,
            "error": {"code": -32601, "message": f"Method not found: {method}"},
        }
    except Exception as exc:
        return {
            "jsonrpc": "2.0",
            "id": req_id,
            "error": {"code": -32603, "message": str(exc)},
        }


def _read_message(stream) -> tuple[dict[str, Any] | None, bool]:
    """Read either newline-delimited JSON-RPC or Content-Length framed JSON-RPC."""
    while True:
        line = stream.readline()
        if not line:
            return None, False
        stripped = line.strip()
        if not stripped:
            continue
        if stripped.lower().startswith(b"content-length:"):
            length = int(stripped.split(b":", 1)[1].strip())
            # Consume remaining headers until blank line
            while True:
                hdr = stream.readline()
                if not hdr or hdr in (b"\r\n", b"\n"):
                    break
            body = stream.read(length)
            return json.loads(body.decode("utf-8")), True
        return json.loads(stripped.decode("utf-8")), False


def _write_message(stream, payload: dict[str, Any], framed: bool) -> None:
    raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    if framed:
        stream.write(f"Content-Length: {len(raw)}\r\n\r\n".encode("ascii") + raw)
    else:
        stream.write(raw + b"\n")
    stream.flush()


def main() -> None:
    stdin = sys.stdin.buffer
    stdout = sys.stdout.buffer
    while True:
        msg, framed = _read_message(stdin)
        if msg is None:
            break
        resp = handle_rpc(msg)
        if resp is not None:
            _write_message(stdout, resp, framed)


if __name__ == "__main__":
    main()
