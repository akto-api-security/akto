"""Run: python3 -m unittest test_vscode_model (from this folder)"""
import io
import importlib.util
import json
import logging
import os
import sqlite3
import sys
import tempfile
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
os.environ["LOG_DIR"] = tempfile.mkdtemp()
os.environ["AKTO_DATA_INGESTION_URL"] = "http://akto.invalid"
os.environ["MODE"] = "atlas"
os.environ["DEVICE_ID"] = "test-device"
sys.path[:0] = [HERE, os.path.join(HERE, "..", "shared")]

import akto_copilot_common as common  # noqa: E402

LOG = logging.getLogger("test")


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), os.path.join(HERE, f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class VSCodeModelTest(unittest.TestCase):
    count = 0

    def setUp(self):
        self.user = tempfile.mkdtemp()
        os.makedirs(os.path.join(self.user, "globalStorage", "emptyWindowChatSessions"))
        VSCodeModelTest.count += 1
        self.chat = f"chat-{self.count}"
        patch = mock.patch.object(common, "_vscode_user_dir", lambda: self.user)
        patch.start()
        self.addCleanup(patch.stop)

    def pick(self, value):
        db = sqlite3.connect(os.path.join(self.user, "globalStorage", "state.vscdb"))
        db.execute("CREATE TABLE IF NOT EXISTS ItemTable (key TEXT UNIQUE ON CONFLICT REPLACE, value BLOB)")
        db.execute("INSERT INTO ItemTable VALUES ('chat.currentLanguageModel.panel', ?)", (value,))
        db.commit()
        db.close()

    def start(self, model, chat=None):
        common.save_session_state(chat or self.chat, {"model": model}, LOG)

    def prompt(self, chat=None):
        return common.vscode_model(chat or self.chat, LOG, new_prompt=True)

    def answered(self, *models):
        path = os.path.join(self.user, "globalStorage", "emptyWindowChatSessions", self.chat + ".jsonl")
        with open(path, "w", encoding="utf-8") as f:
            f.writelines(json.dumps({"metadata": {"resolvedModel": m}}, separators=(",", ":")) + "\n" for m in models)

    def test_named_model_then_switch(self):
        self.pick("copilot/claude-haiku-4.5")
        self.start("claude-haiku-4.5")
        self.assertEqual(self.prompt(), "claude-haiku-4.5")
        self.pick("ollama/My group/gpt-6-luna")
        self.assertEqual(self.prompt(), "gpt-6-luna")
        self.assertEqual(self.prompt(), "gpt-6-luna")  # hooks installed twice: the second run agrees
        self.assertEqual(common.vscode_model(self.chat, LOG), "gpt-6-luna")  # tool hooks

    def test_new_chat_elsewhere_does_not_change_this_one(self):
        self.pick("copilot/gpt-6-luna")  # picked in another window
        self.start("gpt-6.2-sol")
        self.assertEqual(self.prompt(), "gpt-6.2-sol")
        self.assertEqual(self.prompt(), "gpt-6.2-sol")

    def test_auto_uses_the_last_answer(self):
        self.pick("copilot/auto")
        self.start("auto")
        self.assertEqual(self.prompt(), "")
        self.answered("gpt-6.2-sol", "mai-code-2-flash")
        self.assertEqual(self.prompt(), "mai-code-2-flash")

    def test_missing_or_broken_settings_keep_the_start_model(self):
        self.start("claude-haiku-4.5")
        self.assertEqual(self.prompt(), "claude-haiku-4.5")
        with open(os.path.join(self.user, "globalStorage", "state.vscdb"), "w") as f:
            f.write("not a database")
        self.assertEqual(self.prompt(), "claude-haiku-4.5")
        self.assertEqual(self.prompt("unknown-chat"), "")

    def test_locked_settings_keep_the_start_model(self):
        self.pick("copilot/gpt-6-luna")
        self.start("gpt-6.2-sol")
        db = sqlite3.connect(os.path.join(self.user, "globalStorage", "state.vscdb"), isolation_level=None)
        db.execute("BEGIN EXCLUSIVE")
        try:
            self.assertEqual(self.prompt(), "gpt-6.2-sol")
        finally:
            db.close()

    def run_prompt_hook(self, event, shared=True):
        hook = load("akto-validate-prompt")
        if not shared:
            hook.vscode_model = None
        sent = []

        def post(url, payload, logger):
            sent.append(json.loads(payload["requestHeaders"]))
            return {}

        with mock.patch.object(hook, "post_to_akto", post), mock.patch.object(hook, "send_heartbeat"), \
                mock.patch.object(sys, "stdin", io.StringIO(json.dumps(event))), \
                mock.patch.dict(os.environ, {"COPILOT_HOME": tempfile.mkdtemp()}):
            with self.assertRaises(SystemExit):
                hook.main()
        return sent

    def test_prompt_hook_sends_the_model(self):
        self.pick("copilot/claude-haiku-4.5")
        self.start("claude-haiku-4.5")
        event = {"hook_event_name": "UserPromptSubmit", "session_id": self.chat, "prompt": "hi"}
        sent = self.run_prompt_hook(event)
        self.assertEqual([h.get("x-akto-installer-model") for h in sent], ["claude-haiku-4.5"] * 2)
        self.assertFalse(any("picker" in k for h in sent for k in h))
        self.assertEqual(len(self.run_prompt_hook(event, shared=False)), 2)

    def test_block_is_json_with_exit_code_0(self):
        """VS Code on Windows runs hooks through powershell -Command, which turns exit code 2 into 1: not a block."""
        denied = {"data": {"guardrailsResult": {"Allowed": False, "Reason": "no", "Metadata": {}}}}
        for name, event in (("akto-validate-prompt", {"hook_event_name": "UserPromptSubmit", "prompt": "hi"}),
                            ("akto-validate-pre-tool", {"hook_event_name": "PreToolUse", "tool_name": "read_file",
                                                        "tool_input": {"filePath": "a"}})):
            hook = load(name)
            out = io.StringIO()
            with mock.patch.object(hook, "post_to_akto", return_value=denied), \
                    mock.patch.object(hook, "send_heartbeat"), mock.patch.object(sys, "stdout", out), \
                    mock.patch.object(sys, "stdin", io.StringIO(json.dumps({**event, "session_id": self.chat}))), \
                    mock.patch.dict(os.environ, {"COPILOT_HOME": tempfile.mkdtemp()}):
                with self.assertRaises(SystemExit) as done:
                    hook.main()
            self.assertEqual(done.exception.code, 0, name)
            output = json.loads(out.getvalue())
            if name == "akto-validate-prompt":
                self.assertIs(output["continue"], False)
                self.assertIn("no", output["stopReason"])
            else:
                self.assertEqual(output["hookSpecificOutput"]["permissionDecision"], "deny")

    def test_copilot_cli_ignores_the_vscode_setting(self):
        self.pick("copilot/claude-haiku-4.5")
        sent = self.run_prompt_hook({"sessionId": self.chat, "prompt": "hi"})
        self.assertEqual([h.get("x-akto-installer-model") for h in sent], [None, None])


if __name__ == "__main__":
    unittest.main()
