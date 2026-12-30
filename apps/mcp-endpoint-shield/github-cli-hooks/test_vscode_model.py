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
import akto_ingestion_utility as ingestion  # noqa: E402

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


class VSCodeAgentChatModelTest(unittest.TestCase):
    """VS Code's agent chats send the Copilot CLI payload and save their picker under a key of their own."""
    count = 0

    def setUp(self):
        self.user = tempfile.mkdtemp()
        self.home = tempfile.mkdtemp()
        os.makedirs(os.path.join(self.user, "globalStorage"))
        for patch in (mock.patch.object(common, "_vscode_user_dir", lambda: self.user),
                      mock.patch.dict(os.environ, {"COPILOT_HOME": self.home})):
            patch.start()
            self.addCleanup(patch.stop)
        if os.path.exists(ingestion.SESSION_STATE_PATH):  # the picker row is shared by every chat
            with open(ingestion.SESSION_STATE_PATH, encoding="utf-8") as f:
                state = json.load(f)
            state.pop("vscode_agent_picker", None)
            with open(ingestion.SESSION_STATE_PATH, "w", encoding="utf-8") as f:
                json.dump(state, f)
        VSCodeAgentChatModelTest.count += 1
        self.chat = self.session(f"agent-chat-{self.count}")

    def session(self, session_id, client="vscode-agent-host", model_change=None):
        folder = os.path.join(self.home, "session-state", session_id)
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(folder, "workspace.yaml"), "w", encoding="utf-8") as f:
            f.write(f"id: {session_id}\nclient_name: {client}\nlast_client_name: {client}\n")
        events = [{"type": "session.start", "data": {"selectedModel": "ollama/Ollama/claude-haiku-4.5:latest"}}]
        if model_change:
            events.append({"type": "session.model_change", "data": {"newModel": model_change}})
        with open(os.path.join(folder, "events.jsonl"), "w", encoding="utf-8") as f:
            f.writelines(json.dumps(e) + "\n" for e in events)
        return session_id

    def pick(self, model):
        db = sqlite3.connect(os.path.join(self.user, "globalStorage", "state.vscdb"))
        db.execute("CREATE TABLE IF NOT EXISTS ItemTable (key TEXT UNIQUE ON CONFLICT REPLACE, value BLOB)")
        db.execute("INSERT INTO ItemTable VALUES (?, ?)", (common.AGENT_HOST_PICKER_KEY, "agent-host-copilotcli:" + model))
        db.commit()
        db.close()

    def model(self, prompt_id, chat=None):
        return common.vscode_agent_chat_model(chat or self.chat, prompt_id, LOG)

    def test_switch_missing_from_the_transcript(self):
        """Picked qwen, sent at once: the transcript still names Haiku."""
        self.pick("ollama/Ollama/claude-haiku-4.5:latest")
        self.assertEqual(self.model("1"), "ollama/Ollama/claude-haiku-4.5:latest")
        self.pick("ollama/Ollama/qwen2.5:0.5b")
        self.assertEqual(self.model("2"), "ollama/Ollama/qwen2.5:0.5b")
        self.assertEqual(self.model("2"), "ollama/Ollama/qwen2.5:0.5b")  # hooks installed twice: the second run agrees
        self.assertEqual(self.model("3"), "")  # the next prompt: the transcript has the switch by then

    def test_pick_counts_for_one_chat_only(self):
        other = self.session(f"other-{self.count}")
        self.pick("ollama/Ollama/qwen2.5:0.5b")
        self.assertEqual(self.model("1"), "ollama/Ollama/qwen2.5:0.5b")
        self.assertEqual(self.model("2", other), "")  # a chat that did not change its model keeps its transcript

    def test_auto_and_missing_picker_use_the_transcript(self):
        self.assertEqual(self.model("1"), "")
        self.pick("auto")
        self.assertEqual(self.model("2"), "")

    def test_copilot_cli_session_ignores_the_picker(self):
        cli = self.session(f"cli-{self.count}", client="github/cli")
        self.pick("ollama/Ollama/qwen2.5:0.5b")
        self.assertEqual(self.model("1", cli), "")

    def test_prompt_hook_sends_the_picked_model(self):
        self.pick("ollama/Ollama/qwen2.5:0.5b")
        hook = load("akto-validate-prompt")
        sent = []

        def post(url, payload, logger):
            sent.append(json.loads(payload["requestHeaders"]))
            return {}

        event = {"sessionId": self.chat, "prompt": "hi", "timestamp": 1798644844500, "cwd": self.home}
        with mock.patch.object(hook, "post_to_akto", post), mock.patch.object(hook, "send_heartbeat"), \
                mock.patch.object(sys, "stdin", io.StringIO(json.dumps(event))):
            with self.assertRaises(SystemExit):
                hook.main()
        self.assertEqual([h.get("x-akto-installer-model") for h in sent], ["ollama/Ollama/qwen2.5:0.5b"] * 2)


if __name__ == "__main__":
    unittest.main()
