#!/usr/bin/env python3
"""Runs the Claude Code PostToolUse hook against a local stand-in for Akto: python tests/test_claude_blocked_output.py

A blocked result must be replaced in the tool's own shape, because Claude Code shows the original otherwise.
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SECRET, HIDDEN = "SECRET-TEXT", "Tool result blocked: test policy"


class FakeAkto(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"])).decode()
        blocked = "response_guardrails=true" in self.path and SECRET in body
        result = {"Allowed": not blocked, "Reason": "test policy" if blocked else "", "behaviour": "block"}
        answer = json.dumps({"data": {"guardrailsResult": result}}).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(answer)))
        self.end_headers()
        self.wfile.write(answer)


class BlockedOutputTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.mkdtemp()  # the installers put these three files in one folder
        for name in ("claude-cli-hooks/akto-validate-mcp-response.py", "claude-cli-hooks/akto_machine_id.py",
                     "shared/akto_ingestion_utility.py"):
            shutil.copy(os.path.join(ROOT, name), cls.dir)
        cls.server = HTTPServer(("127.0.0.1", 0), FakeAkto)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        shutil.rmtree(cls.dir, ignore_errors=True)

    def hook(self, tool, response, tool_input=None):
        env = dict(os.environ, CLAUDECODE="1", AKTO_DATA_INGESTION_URL=f"http://127.0.0.1:{self.server.server_port}",
                   AKTO_API_TOKEN="x", AKTO_SYNC_MODE="true", MODE="atlas", DEVICE_ID="test", LOG_DIR=self.dir)
        event = {"tool_name": tool, "tool_input": tool_input or {"command": "x"}, "tool_response": response}
        done = subprocess.run([sys.executable, os.path.join(self.dir, "akto-validate-mcp-response.py")], env=env,
                              input=json.dumps(event), capture_output=True, text=True)
        self.assertEqual(done.returncode, 0, done.stderr)
        return json.loads(done.stdout) if done.stdout.strip() else None

    def replaced(self, *args):
        output = self.hook(*args)
        self.assertEqual(output["decision"], "block")
        self.assertNotIn(SECRET, json.dumps(output))
        return output["hookSpecificOutput"]["updatedToolOutput"]

    def test_allowed_result_is_not_touched(self):
        self.assertIsNone(self.hook("Bash", {"stdout": "fine", "stderr": ""}))

    def test_bash(self):
        self.assertEqual(
            self.replaced("Bash", {"stdout": SECRET, "stderr": "", "interrupted": False, "isImage": True}),
            {"stdout": HIDDEN, "stderr": "", "interrupted": False, "isImage": False})

    def test_read_is_text_also_for_an_image(self):
        for file in ({"type": "text", "file": {"filePath": "a", "content": SECRET}},
                     {"type": "image", "file": {"base64": SECRET, "type": "image/png"}}):
            result = self.replaced("Read", file, {"file_path": "a"})
            self.assertEqual((result["type"], result["file"]["content"], result["file"]["filePath"]), ("text", HIDDEN, "a"))

    def test_mcp(self):
        self.assertEqual(self.replaced("mcp__server__tool", [{"type": "text", "text": SECRET}]),
                         [{"type": "text", "text": HIDDEN}])

    def test_other_tools_keep_their_shape(self):
        self.assertEqual(
            self.replaced("Edit", {"filePath": "a", "originalFile": SECRET, "structuredPatch": [{"oldStart": 1, "lines": [SECRET]}]},
                          {"file_path": "a"}),
            {"filePath": "a", "originalFile": HIDDEN, "structuredPatch": [{"oldStart": 1, "lines": [HIDDEN]}]})
        self.assertEqual(self.replaced("Grep", {"mode": "content", "filenames": [SECRET], "numFiles": 1, "content": SECRET}),
                         {"mode": "content", "filenames": [HIDDEN], "numFiles": 1, "content": HIDDEN})


if __name__ == "__main__":
    unittest.main()
