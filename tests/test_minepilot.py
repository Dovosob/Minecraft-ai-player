"""End-to-end test suite for MinePilot AI (MCP server, Agent runner, CLI, and compiled JAR)."""

from __future__ import annotations

import json
import os
import subprocess
import sys
import threading
import unittest
import urllib.parse
import zipfile
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "mcp-server"))
sys.path.insert(0, str(REPO_ROOT / "agent"))

import minepilot_agent as agent  # noqa: E402
import minepilot_mcp as mcp  # noqa: E402


class MockBridgeState:
    def __init__(self) -> None:
        self.token = ""
        self.sent_chats: list[str] = []
        self.started_tasks: list[dict[str, str]] = []
        self.commands: list[dict[str, str]] = []
        self.baritone_cmds: list[str] = []
        self.status: dict[str, Any] = {
            "inGame": True,
            "version": "1.0.0",
            "screen": "",
            "reflex": "",
            "event": {"seq": 1, "name": "LOGS_COLLECTED:32"},
            "task": {"mode": "IDLE", "target": "", "goal": 0, "status": "ready", "baritone": "idle:none"},
            "name": "MinePilotBot",
            "pos": [10.5, 70.0, -5.2],
            "health": 20.0,
            "food": 20,
            "air": 300,
            "armor": 6,
            "inWater": False,
            "sleeping": False,
            "isNight": False,
            "base": [0, 70, 0],
            "bed": [0, 70, 2],
            "inventory": [{"slot": 0, "id": "minecraft:iron_pickaxe", "count": 1, "dmg": 5, "maxDmg": 250}],
            "players": [{"name": "Alice", "pos": [12.0, 70.0, -4.0], "dist": 1.9}],
            "chat": [
                {"seq": 1, "text": "<MinePilotBot> Hello!"},
                {"seq": 2, "text": "<Alice> MinePilot, mine 20 iron please"},
            ],
        }


def make_handler(mock: MockBridgeState):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt: str, *args: Any) -> None:
            return

        def _send(self, code: int, data: dict[str, Any]) -> None:
            raw = json.dumps(data, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def _auth_ok(self) -> bool:
            if not mock.token:
                return True
            if self.headers.get("Authorization") == f"Bearer {mock.token}":
                return True
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)
            if qs.get("token", [""])[0] == mock.token:
                return True
            self._send(401, {"error": "unauthorized"})
            return False

        def do_GET(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            if parsed.path == "/health":
                self._send(200, {"ok": True, "mod": "minepilot", "version": "1.0.0"})
                return
            if not self._auth_ok():
                return
            if parsed.path == "/status":
                self._send(200, mock.status)
                return
            if parsed.path == "/blocks":
                self._send(200, {"blocks": [{"pos": [12, 68, -6], "id": "minecraft:iron_ore", "d": 2.6}]})
                return
            self._send(404, {"error": "not found"})

        def do_POST(self) -> None:
            if not self._auth_ok():
                return
            parsed = urllib.parse.urlsplit(self.path)
            length = int(self.headers.get("Content-Length", "0"))
            body = self.rfile.read(length).decode("utf-8") if length > 0 else ""
            params = {k: v[0] for k, v in urllib.parse.parse_qs(parsed.query).items()}
            if parsed.path == "/chat":
                mock.sent_chats.append(body)
                self._send(200, {"sent": body})
                return
            if parsed.path == "/task":
                mock.started_tasks.append(params)
                self._send(200, {"ok": True, "task": params.get("type", "IDLE")})
                return
            if parsed.path == "/cmd":
                mock.commands.append(params)
                self._send(200, {"ok": True, "action": params.get("action", "")})
                return
            if parsed.path == "/baritone":
                mock.baritone_cmds.append(body)
                self._send(200, {"ok": True, "cmd": body})
                return
            if parsed.path == "/connect":
                self._send(200, {"connecting": f"{params.get('host')}:{params.get('port')}"})
                return
            self._send(404, {"error": "not found"})

    return Handler


class MinePilotTestSuite(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.mock = MockBridgeState()
        cls.httpd = HTTPServer(("127.0.0.1", 0), make_handler(cls.mock))
        cls.port = cls.httpd.server_address[1]
        cls.base_url = f"http://127.0.0.1:{cls.port}"
        cls.thread = threading.Thread(target=cls.httpd.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.httpd.shutdown()
        cls.httpd.server_close()

    def setUp(self) -> None:
        self.mock.token = ""
        self.mock.sent_chats.clear()
        self.mock.started_tasks.clear()
        self.mock.commands.clear()
        self.mock.baritone_cmds.clear()
        mcp.BASE_URL = self.base_url
        mcp.AUTH_TOKEN = ""

    def test_mcp_initialize_and_tools_list(self) -> None:
        init_resp = mcp.handle_rpc({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2024-11-05"}})
        self.assertIsNotNone(init_resp)
        self.assertEqual(init_resp["result"]["serverInfo"]["name"], "minepilot-ai")

        list_resp = mcp.handle_rpc({"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}})
        names = {t["name"] for t in list_resp["result"]["tools"]}
        self.assertIn("get_bot_status", names)
        self.assertIn("run_task", names)
        self.assertIn("wait_for_events", names)
        self.assertIn("discover_lan_servers", names)

    def test_mcp_tool_calls_against_mock_bridge(self) -> None:
        st_resp = mcp.handle_rpc({"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "get_bot_status", "arguments": {}}})
        payload = json.loads(st_resp["result"]["content"][0]["text"])
        self.assertEqual(payload["name"], "MinePilotBot")
        self.assertEqual(payload["last_chat_seq"], 2)
        self.assertEqual(payload["last_event_seq"], 1)

        task_resp = mcp.handle_rpc({
            "jsonrpc": "2.0",
            "id": 4,
            "method": "tools/call",
            "params": {"name": "run_task", "arguments": {"type": "MINE_ORE", "ore": "iron_ore", "count": 20}},
        })
        self.assertFalse(task_resp["result"]["isError"])
        self.assertEqual(self.mock.started_tasks[-1], {"type": "MINE_ORE", "ore": "iron_ore", "count": "20"})

        chat_resp = mcp.handle_rpc({
            "jsonrpc": "2.0",
            "id": 5,
            "method": "tools/call",
            "params": {"name": "send_chat", "arguments": {"message": "On my way for iron!"}},
        })
        self.assertFalse(chat_resp["result"]["isError"])
        self.assertEqual(self.mock.sent_chats[-1], "On my way for iron!")

    def test_wait_for_events_wakes_on_player_chat_and_ignores_self(self) -> None:
        ev = mcp.wait_for_events(since_chat_seq=0, since_event_seq=1, timeout_seconds=2.0)
        self.assertEqual(ev["event"], "chat")
        self.assertEqual(len(ev["messages"]), 1)
        self.assertEqual(ev["messages"][0]["sender"], "Alice")

    def test_wait_for_events_wakes_on_fsm_event(self) -> None:
        ev = mcp.wait_for_events(since_chat_seq=2, since_event_seq=0, timeout_seconds=2.0)
        self.assertEqual(ev["event"], "fsm_event")
        self.assertEqual(ev["fsm_event"], "LOGS_COLLECTED:32")

    def test_mcp_stdio_subprocess_both_framings(self) -> None:
        env = os.environ.copy()
        env["MINEPILOT_URL"] = self.base_url
        proc = subprocess.Popen(
            [sys.executable, str(REPO_ROOT / "mcp-server" / "minepilot_mcp.py")],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
        )
        try:
            # 1) Newline-delimited JSON-RPC
            req1 = json.dumps({"jsonrpc": "2.0", "id": 10, "method": "ping"}) + "\n"
            assert proc.stdin and proc.stdout
            proc.stdin.write(req1.encode("utf-8"))
            proc.stdin.flush()
            line = proc.stdout.readline().decode("utf-8")
            self.assertEqual(json.loads(line)["id"], 10)

            # 2) Content-Length framed JSON-RPC
            body = json.dumps({"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "scan_blocks", "arguments": {"radius": 8, "filter": "iron_ore"}}}).encode("utf-8")
            proc.stdin.write(f"Content-Length: {len(body)}\r\n\r\n".encode("ascii") + body)
            proc.stdin.flush()
            hdr = proc.stdout.readline().decode("ascii")
            self.assertTrue(hdr.lower().startswith("content-length:"))
            resp_len = int(hdr.split(":", 1)[1].strip())
            proc.stdout.readline()  # blank line
            resp_json = json.loads(proc.stdout.read(resp_len).decode("utf-8"))
            blocks = json.loads(resp_json["result"]["content"][0]["text"])["blocks"]
            self.assertEqual(blocks[0]["id"], "minecraft:iron_ore")
        finally:
            if proc.stdin:
                proc.stdin.close()
            if proc.stdout:
                proc.stdout.close()
            if proc.stderr:
                proc.stderr.close()
            proc.terminate()
            proc.wait(timeout=5)

    def test_bearer_token_auth(self) -> None:
        self.mock.token = "secret-xyz"
        mcp.AUTH_TOKEN = "secret-xyz"
        st = mcp.http_get("/status")
        self.assertEqual(st["name"], "MinePilotBot")

    def test_cli_doctor_and_status(self) -> None:
        res = subprocess.run(
            [sys.executable, str(REPO_ROOT / "cli" / "minepilot.py"), "--url", self.base_url, "doctor"],
            capture_output=True,
            text=True,
            timeout=10,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("Bridge Health:        OK", res.stdout)

    def test_agent_tool_schemas_and_triggers(self) -> None:
        oa_tools = agent.openai_tools()
        an_tools = agent.anthropic_tools()
        self.assertEqual(len(oa_tools), len(an_tools))
        self.assertGreaterEqual(len(oa_tools), 6)
        self.assertTrue(agent.should_wake_for_chat([{"body": "Неон, иди копай железо"}], ["неон", "neon"]))
        self.assertFalse(agent.should_wake_for_chat([{"body": "hello world"}], ["неон", "neon"]))
        self.assertTrue(agent.should_wake_for_chat([{"body": "anything"}], []))

    def test_compiled_jar_if_present(self) -> None:
        jar_path = REPO_ROOT / "dist" / "minepilot-1.0.0.jar"
        if not jar_path.exists():
            self.skipTest("dist/minepilot-1.0.0.jar not built in CI without NeoForge libs")
        with zipfile.ZipFile(jar_path, "r") as zf:
            names = set(zf.namelist())
            self.assertIn("META-INF/neoforge.mods.toml", names)
            self.assertIn("io/minepilot/mod/MinePilotMod.class", names)
            self.assertIn("io/minepilot/mod/ReflexEngine.class", names)
            self.assertIn("io/minepilot/mod/TaskEngine.class", names)
            self.assertIn("io/minepilot/mod/HttpBridgeServer.class", names)
            toml = zf.read("META-INF/neoforge.mods.toml").decode("utf-8")
            self.assertNotIn("${mod_version}", toml)
            self.assertIn('modId="minepilot"', toml)


if __name__ == "__main__":
    unittest.main()
