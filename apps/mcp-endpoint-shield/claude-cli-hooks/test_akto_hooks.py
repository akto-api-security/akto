"""Run: python3 -m unittest test_akto_hooks (from this folder)"""
import importlib.util
import json
import logging
import os
import subprocess
import sys
import tempfile
import time
import unittest
from datetime import datetime, timezone
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
os.environ["LOG_DIR"] = tempfile.mkdtemp()
os.environ["AKTO_CONNECTOR"] = "claude_code_cli"
sys.path[:0] = [HERE, os.path.join(HERE, "..", "shared")]
spec = importlib.util.spec_from_file_location("akto_hooks", os.path.join(HERE, "akto-hooks.py"))
hooks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hooks)
from akto_ingestion_utility import (apply_model_switch, installer_headers, load_session_state,  # noqa: E402
                                    remember_session_model, resolve_session_info, save_session_state)

LOG = logging.getLogger("test")


class StartModelTest(unittest.TestCase):
    def saved_after(self, argv, env="", source="resume", saved="claude-sonnet-5-6", **extra):
        event = {"session_id": self.id(), "source": source, **extra}
        save_session_state(self.id(), {"model": saved, "cwd": "/x"}, LOG)
        with mock.patch.object(hooks, "claude_argv", return_value=argv), \
                mock.patch.dict(os.environ, {"ANTHROPIC_MODEL": env}):
            hooks.refresh_start_model(event, LOG)
        row = load_session_state(self.id(), LOG)
        self.assertEqual(row["cwd"], "/x")
        return row.get("model")

    def test_flag_replaces_saved_model(self):
        self.assertEqual(self.saved_after(["claude", "--model", "claude-opus-5-6"]), "claude-opus-5-6")
        self.assertEqual(self.saved_after(["claude", "--model=opus"]), "claude-opus-latest")

    def test_flag_wins_over_env(self):
        self.assertEqual(self.saved_after(["claude", "--model", "opus"], env="sonnet"), "claude-opus-latest")
        self.assertEqual(self.saved_after(["claude"], env="claude-haiku-5-5"), "claude-haiku-5-5")

    def test_unknown_model_clears_saved(self):
        self.assertIsNone(self.saved_after(["claude"]))
        self.assertIsNone(self.saved_after(["claude", "--model", "default"]))

    def test_clear_and_compact_keep_switched_model(self):
        for source in ("clear", "compact"):
            self.assertEqual(self.saved_after(["claude", "--model", "opus"], source=source), "claude-sonnet-5-6")

    def test_prompt_text_is_not_the_flag(self):
        self.assertEqual(hooks.model_flag(["claude", "-p", "explain --model sonnet"]), "")
        self.assertEqual(hooks.model_flag(["claude", "--", "--model", "sonnet"]), "")

    def test_short_names(self):
        self.assertEqual(hooks.full_model_id("sonnet[1m]"), "claude-sonnet-latest")
        self.assertEqual(hooks.full_model_id("opusplan"), "")

    @unittest.skipUnless(sys.platform == "darwin" or sys.platform.startswith("linux"), "needs process arguments")
    def test_reads_real_arguments(self):
        child = subprocess.Popen([sys.executable, "-c", "input()", "a b", "--model", "opus"], stdin=subprocess.PIPE)
        try:
            for _ in range(100):  # until the child has replaced the forked copy of this process
                argv = hooks.process_argv(child.pid)
                if argv[-3:] == ["a b", "--model", "opus"]:
                    break
            self.assertEqual(argv[-3:], ["a b", "--model", "opus"])
        finally:
            child.communicate(b"\n")


class ModelSwitchTest(unittest.TestCase):
    """Without PostModelSwitch (Windows, older Claude Code) the prompt hook finds /model in the transcript."""

    def switch(self, name, at=1, kind="user"):
        text = f"<local-command-stdout>Set model to {name}</local-command-stdout>"
        body = {"content": text} if kind == "system" else {"message": {"content": text}}
        return {"type": kind, "timestamp": self.time(at), **body}

    def reply(self, model, at=0):
        return {"type": "assistant", "timestamp": self.time(at), "message": {"model": model}}

    def time(self, offset):
        moment = datetime.fromtimestamp(time.time() + offset, timezone.utc)
        return moment.isoformat(timespec="milliseconds").replace("+00:00", "Z")

    def sent(self, *entries, saved="claude-opus-5-6"):
        """Model header of the next prompt after `saved` was remembered and `entries` were written."""
        event = {"session_id": self.id()}
        remember_session_model(event, saved, LOG)
        path = os.path.join(tempfile.mkdtemp(), "t.jsonl")
        with open(path, "w") as f:
            f.writelines(json.dumps(e) + "\n" for e in entries)
        event["transcript_path"] = path
        info = resolve_session_info(event, LOG, is_prompt_hook=True)
        apply_model_switch(event, info, LOG)
        headers = installer_headers(info)
        self.assertNotIn("x-akto-installer-model_at", headers)
        self.assertEqual(load_session_state(self.id(), LOG).get("model"), info.get("model"))
        return headers.get("x-akto-installer-model")

    def test_switch_after_the_last_reply_is_used(self):
        opus = self.reply("claude-opus-5-6")
        for name in ("`Sonnet 5.6` and saved as your default for new sessions", "`claude-sonnet-5-6`",
                     "\x1b[1mSonnet 5.6\x1b[22m", "`Sonnet 5.6` for this session only", "Sonnet 5.6 (1M context)"):
            self.assertEqual(self.sent(opus, self.switch(name)), "claude-sonnet-5-6", name)
        self.assertEqual(self.sent(opus, self.switch("Haiku 5.5", kind="system")), "claude-haiku-5-5")

    def test_blocked_model_stays_until_a_switch(self):
        self.assertEqual(self.sent(self.reply("claude-opus-5-6"), {"type": "user", "message": {"content": "again"}}),
                         "claude-opus-5-6")

    def test_last_switch_wins(self):
        self.assertEqual(self.sent(self.switch("Haiku 5.5", 1), self.switch("Sonnet 5.6", 2)), "claude-sonnet-5-6")

    def test_older_switches_are_ignored(self):
        # Before the last reply, and before the model was saved (e.g. resumed with --model since).
        self.assertEqual(self.sent(self.switch("Haiku 5.5"), self.reply("claude-opus-5-6")), "claude-opus-5-6")
        self.assertEqual(self.sent(self.switch("Haiku 5.5", -60)), "claude-opus-5-6")

    def test_unnamed_model_sends_none(self):
        for name in ("Default (recommended)", "Opus Plan Mode", "Opus 5.6 in plan mode, else Sonnet 5.6"):
            self.assertIsNone(self.sent(self.switch(name)), name)


if __name__ == "__main__":
    unittest.main()
