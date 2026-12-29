"""Run: python3 -m unittest test_akto_hooks (from this folder)"""
import importlib.util
import logging
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
os.environ["LOG_DIR"] = tempfile.mkdtemp()
os.environ["AKTO_CONNECTOR"] = "claude_code_cli"
sys.path[:0] = [HERE, os.path.join(HERE, "..", "shared")]
spec = importlib.util.spec_from_file_location("akto_hooks", os.path.join(HERE, "akto-hooks.py"))
hooks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hooks)
from akto_ingestion_utility import load_session_state  # noqa: E402

LOG = logging.getLogger("test")


class StartModelTest(unittest.TestCase):
    def saved_after(self, argv, env="", source="resume", saved="claude-sonnet-5-6", **extra):
        event = {"session_id": self.id(), "source": source, **extra}
        hooks.save_session_state(self.id(), {"model": saved, "cwd": "/x"}, LOG)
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


if __name__ == "__main__":
    unittest.main()
