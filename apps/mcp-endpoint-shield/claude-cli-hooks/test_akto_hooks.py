"""Run: python3 -m unittest test_akto_hooks (from this folder)"""
import importlib.util
import io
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
os.environ["MODE"] = "atlas"
os.environ["CLAUDE_CONFIG_DIR"] = os.environ["CLAUDE_PROJECT_DIR"] = tempfile.mkdtemp()  # not this machine's settings
for name in ("ANTHROPIC_MODEL", "ANTHROPIC_DEFAULT_OPUS_MODEL", "ANTHROPIC_DEFAULT_SONNET_MODEL"):
    os.environ.pop(name, None)
sys.path[:0] = [HERE, os.path.join(HERE, "..", "shared")]


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), os.path.join(HERE, f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


hooks = load("akto-hooks")
response = load("akto-validate-response")
import akto_ingestion_utility as utility  # noqa: E402
from akto_ingestion_utility import (apply_model_switch, installer_headers, learn_model_alias,  # noqa: E402
                                    load_session_state, remember_session_model, resolve_session_info,
                                    save_session_state)

LOG = logging.getLogger("test")


def transcript(*entries):
    path = os.path.join(tempfile.mkdtemp(), "t.jsonl")
    with open(path, "w") as f:
        f.writelines(json.dumps(e) + "\n" for e in entries)
    return path


def message(kind, text, **extra):
    return {"type": kind, "message": {"content": [{"type": "text", "text": text}], **extra}}


class StartModelTest(unittest.TestCase):
    def setUp(self):
        save_session_state(utility._ALIASES_KEY, {}, LOG, drop_keys=("opus", "sonnet", "default"))

    def settings(self, model, name="settings.json"):
        os.makedirs(os.path.join(os.environ["CLAUDE_PROJECT_DIR"], ".claude"), exist_ok=True)
        path = os.path.join(os.environ["CLAUDE_PROJECT_DIR"], name)
        with open(path, "w") as f:
            json.dump({"model": model}, f)
        self.addCleanup(os.remove, path)

    def settings_with_switch_hook(self):
        hook = {"type": "command", "command": "/x/akto-hook-wrapper.sh akto-hooks.py PostModelSwitch"}
        path = os.path.join(os.environ["CLAUDE_PROJECT_DIR"], ".claude", "settings.json")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w") as f:
            json.dump({"hooks": {"PostModelSwitch": [{"hooks": [hook]}]}}, f)
        self.addCleanup(os.remove, path)

    def saved_after(self, argv, env="", source="resume", saved="claude-sonnet-5-6", **extra):
        event = {"session_id": self.id(), "source": source, **extra}
        save_session_state(self.id(), {"model": saved, "cwd": "/x"}, LOG)
        with mock.patch.object(hooks, "claude_process", return_value=(1 if argv else 0, argv)), \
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

    def test_compact_keeps_switched_model(self):
        self.assertEqual(self.saved_after(["claude", "--model", "opus"], source="compact"), "claude-sonnet-5-6")

    def test_clear_and_branch_carry_the_model_to_the_new_session(self):
        for i, source in enumerate(("clear", "fork")):
            old, new, process = f"old{i}", f"new{i}", (4000 + i, ["claude", "--model", "opus"])
            with mock.patch.object(hooks, "claude_process", return_value=process):
                hooks.refresh_start_model({"session_id": old, "source": "startup"}, LOG)
                remember_session_model({"session_id": old}, "claude-sonnet-5-6", LOG)  # /model since
                hooks.refresh_start_model({"session_id": new, "source": source}, LOG)
            self.assertEqual(load_session_state(new, LOG).get("model"), "claude-sonnet-5-6", source)

    def test_agent_can_change_the_model(self):
        self.settings("opus")
        self.assertIsNone(self.saved_after(["claude", "--agent", "x"], source="startup", agent_type="x"))
        self.assertEqual(self.saved_after(["claude", "--agent", "x", "--model", "haiku"], source="startup", agent_type="x"),
                         "claude-haiku-latest")

    def test_settings_flag(self):
        self.settings("opus")
        path = os.path.join(tempfile.mkdtemp(), "s.json")
        with open(path, "w") as f:
            json.dump({"model": "claude-haiku-5-5"}, f)
        for value in (path, '{"model": "claude-haiku-5-5"}'):
            self.assertEqual(self.saved_after(["claude", "--settings", value], source="startup"), "claude-haiku-5-5")
        self.assertEqual(self.saved_after(["claude", "--settings", "{}"], source="startup"), "claude-opus-latest")

    def test_prompt_text_is_not_the_flag(self):
        self.assertEqual(hooks.flag_value(["claude", "-p", "explain --model sonnet"], "--model"), "")
        self.assertEqual(hooks.flag_value(["claude", "--", "--model", "sonnet"], "--model"), "")

    def test_short_names(self):
        self.assertEqual(hooks.full_model_id("sonnet[1m]", LOG), ("claude-sonnet-latest", "sonnet"))
        self.assertEqual(hooks.full_model_id("opusplan", LOG), ("", ""))
        with mock.patch.dict(os.environ, {"ANTHROPIC_DEFAULT_OPUS_MODEL": "claude-opus-5-5"}):
            self.assertEqual(hooks.full_model_id("opus", LOG)[0], "claude-opus-5-5")

    def test_env_is_read_without_ps(self):
        event = {"session_id": self.id(), "source": "startup"}
        with mock.patch.object(hooks, "claude_process", side_effect=FileNotFoundError("ps")), \
                mock.patch.dict(os.environ, {"ANTHROPIC_MODEL": "claude-opus-5-6"}):
            hooks.refresh_start_model(event, LOG)
        self.assertEqual(load_session_state(self.id(), LOG).get("model"), "claude-opus-5-6")

    def windows(self, lines):
        """Saved model of a session started on Windows, whose hook has these parent command lines."""
        event = {"session_id": self.id(), "source": "startup"}
        with mock.patch.object(sys, "platform", "win32"), \
                mock.patch.object(hooks.subprocess, "check_output", return_value=json.dumps([f"{9 + i} {x}" for i, x in enumerate(lines)]).encode()), \
                mock.patch.dict(os.environ, {"ANTHROPIC_MODEL": ""}):
            hooks.refresh_start_model(event, LOG)
        return load_session_state(self.id(), LOG).get("model")

    def test_windows_command_line(self):
        self.settings("opus")
        shell = r'powershell.exe -NoProfile -File "C:\Users\a b\.claude\hooks\akto-hook-wrapper.ps1" SessionStart'
        claude = r'"C:\Users\a b\.local\bin\claude.exe"'
        node = r'"C:\Program Files\nodejs\node.exe" "C:\npm\@anthropic-ai\claude-code\cli.js"'
        self.assertEqual(self.windows([shell, "", claude + " --model sonnet"]), "claude-sonnet-latest")
        self.assertEqual(self.windows([shell, node + " --model=claude-haiku-5-5"]), "claude-haiku-5-5")
        self.assertEqual(self.windows([shell, claude + r' -p "say \"hi\" --model sonnet"']), "claude-opus-latest")
        self.assertIsNone(self.windows([shell]))  # Claude not found: the flag is unknown

    def test_settings_model(self):
        self.settings("claude-haiku-5-5")
        self.assertEqual(self.saved_after(["claude"], source="startup"), "claude-haiku-5-5")
        self.assertEqual(self.saved_after(["claude", "--model", "opus"], source="startup"), "claude-opus-latest")
        self.settings("claude-sonnet-5-5", ".claude/settings.local.json")
        self.assertEqual(self.saved_after(["claude"], source="startup"), "claude-sonnet-5-5")

    def test_resume_uses_settings_only_when_the_session_agrees(self):
        self.settings("opus")
        for last, want in (("claude-opus-5-6", "claude-opus-5-6"), ("claude-haiku-5-5", None)):
            path = transcript(message("assistant", "a", model=last))
            self.assertEqual(self.saved_after(["claude"], transcript_path=path), want)

    def test_resume_ignores_the_context_suffix(self):
        self.settings("claude-opus-5-6[1m]")
        path = transcript(message("assistant", "a", model="claude-opus-5-6"))
        self.assertEqual(self.saved_after(["claude"], transcript_path=path), "claude-opus-5-6")

    def reply(self, model):
        """Run the Stop hook for a reply of this model; returns the headers it sent to guardrails."""
        path = transcript(message("user", "hi"), message("assistant", "a", model=model))
        event = {"session_id": self.id(), "transcript_path": path, "last_assistant_message": "a"}
        sent = []
        with mock.patch.object(response, "AKTO_DATA_INGESTION_URL", "http://x"), \
                mock.patch.object(response, "post_payload_json", side_effect=lambda url, body: sent.append(body) or {}), \
                mock.patch.object(response, "notify_usage_agent"), mock.patch.dict(os.environ, {"CLAUDECODE": "1"}), \
                mock.patch.object(sys, "stdin", io.StringIO(json.dumps(event))), self.assertRaises(SystemExit):
            response.main()
        return json.loads(sent[0]["requestHeaders"])

    def test_default_is_not_trusted_without_the_switch_hook(self):
        learn_model_alias("default", "claude-sonnet-5-6", LOG)  # maybe a fallback nobody told us about
        with mock.patch.object(hooks, "claude_settings", return_value=[{"hooks": {"PostModelSwitch": []}}, {}]):
            self.assertIsNone(self.saved_after(["claude"], source="startup"))
            self.assertEqual(self.saved_after(["claude", "--model", "opus"], source="startup"), "claude-opus-latest")

    def test_short_name_is_learned_from_the_reply(self):
        self.settings_with_switch_hook()
        for argv, alias in ((["claude", "--model", "opus"], "opus"), (["claude"], "default")):
            self.saved_after(argv, source="startup")
            headers = self.reply("claude-opus-5-6")
            self.assertEqual(headers["x-akto-installer-model"], "claude-opus-5-6")
            self.assertNotIn("x-akto-installer-model_alias", headers)
            self.assertEqual(self.saved_after(argv, source="startup"), "claude-opus-5-6", alias)

    def test_other_models_are_not_learned(self):
        self.saved_after(["claude", "--model", "opus"], source="startup")
        self.reply("claude-sonnet-5-6")  # fallback to another family
        self.assertEqual(hooks.full_model_id("opus", LOG)[0], "claude-opus-latest")
        self.saved_after(["claude", "--model", "claude-opus-5-5"], source="startup")
        self.reply("claude-opus-5-5")  # an exact id says nothing about "opus"
        self.assertEqual(hooks.full_model_id("opus", LOG)[0], "claude-opus-latest")

    def test_learned_name_expires(self):
        learn_model_alias("opus", "claude-opus-5-5", LOG)
        self.assertEqual(hooks.full_model_id("opus", LOG)[0], "claude-opus-5-5")
        with mock.patch.object(utility.time, "time", return_value=time.time() + utility._ALIAS_MAX_AGE + 1):
            self.assertEqual(hooks.full_model_id("opus", LOG)[0], "claude-opus-latest")

    def test_switch_teaches_the_short_name(self):
        event = {"session_id": self.id(), "to_model": "claude-opus-5-6", "requested_model": "opus", "source": "command"}
        with mock.patch.object(sys, "stdin", io.StringIO(json.dumps(event))):
            hooks.remember_model_switch()
        self.assertEqual(hooks.full_model_id("opus", LOG)[0], "claude-opus-5-6")

    def test_synthetic_is_not_a_model(self):
        path = transcript(message("user", "hi"), message("assistant", "a", model="claude-opus-5-6"),
                          message("assistant", "API Error", model="<synthetic>"))
        self.assertEqual(response.read_current_turn(path), ("hi", "claude-opus-5-6"))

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


class SubagentModelTest(unittest.TestCase):
    def setUp(self):
        self.main = transcript(message("assistant", "hi", model="claude-sonnet-5-6"))
        self.session = {"session_id": self.main, "transcript_path": self.main}
        remember_session_model(self.session, "claude-sonnet-5-6", LOG)

    def model(self, **event):
        return resolve_session_info({**self.session, **event}, LOG).get("model")

    def test_subagent_model_is_used_but_not_saved(self):
        for event in ("PreToolUse", "PostToolUse", "SubagentStop"):
            self.assertEqual(self.model(hook_event_name=event, agent_id="a1", model="claude-opus-5-6"), "claude-opus-5-6")
            self.assertEqual(self.model(hook_event_name="UserPromptSubmit"), "claude-sonnet-5-6")

    def test_model_is_read_from_the_subagent_transcript(self):
        folder = os.path.join(os.path.splitext(self.main)[0], "subagents")
        os.makedirs(folder)
        with open(os.path.join(folder, "agent-a1.jsonl"), "w") as f:
            f.write(json.dumps(dict(message("assistant", "x", model="claude-opus-5-6"), isSidechain=True)) + "\n")
        self.assertEqual(self.model(hook_event_name="PreToolUse", agent_id="a1"), "claude-opus-5-6")
        self.assertEqual(self.model(hook_event_name="UserPromptSubmit"), "claude-sonnet-5-6")

    def test_unknown_subagent_model_uses_the_session_model(self):
        self.assertEqual(self.model(hook_event_name="PreToolUse", agent_id="a2"), "claude-sonnet-5-6")

    def test_main_thread_model_is_still_saved(self):
        resolve_session_info(self.session, LOG, is_prompt_hook=True)
        self.model(hook_event_name="PreToolUse", model="claude-opus-5-6")
        self.assertEqual(self.model(hook_event_name="UserPromptSubmit"), "claude-opus-5-6")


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
        event["transcript_path"] = transcript(*entries)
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
        self.assertEqual(self.sent(self.switch("Haiku 5.5", -2), self.reply("claude-opus-5-6")), "claude-opus-5-6")
        self.assertEqual(self.sent(self.switch("Haiku 5.5", -60)), "claude-opus-5-6")

    def test_switch_during_a_reply_is_kept(self):
        """The reply that was running still reports the old model, with and without PostModelSwitch."""
        for hook in (True, False):
            event = {"session_id": f"{self.id()}{hook}"}
            remember_session_model(event, "claude-opus-5-6", LOG)
            resolve_session_info(event, LOG, is_prompt_hook=True)
            entries = [self.switch("Haiku 5.5", 0.01), self.reply("claude-opus-5-6", 0.02)]
            time.sleep(0.03)
            if hook:
                remember_session_model(event, "claude-haiku-5-5", LOG)
            stop = resolve_session_info({**event, "hook_event_name": "Stop", "model": "claude-opus-5-6"}, LOG)
            self.assertEqual(stop["model"], "claude-opus-5-6")
            event["transcript_path"] = transcript(*entries)
            info = resolve_session_info(event, LOG, is_prompt_hook=True)
            apply_model_switch(event, info, LOG)
            self.assertEqual(info["model"], "claude-haiku-5-5", hook)

    def test_switch_before_a_resume_is_ignored(self):
        event = {"session_id": self.id()}
        remember_session_model(event, "claude-opus-5-6", LOG)
        save_session_state(self.id(), {"model_at": time.time() - 100}, LOG)
        hooks.refresh_start_model({**event, "source": "resume", "model": "claude-sonnet-5-6"}, LOG)
        event["transcript_path"] = transcript(self.switch("Haiku 5.5", -50))
        info = resolve_session_info(event, LOG, is_prompt_hook=True)
        apply_model_switch(event, info, LOG)
        self.assertEqual(info["model"], "claude-sonnet-5-6")

    def test_unnamed_model_sends_none(self):
        for name in ("Default (recommended)", "Opus Plan Mode", "Opus 5.6 in plan mode, else Sonnet 5.6"):
            self.assertIsNone(self.sent(self.switch(name)), name)


class SessionStateTest(unittest.TestCase):
    def test_simultaneous_hooks_keep_every_model(self):
        """Each hook is its own process, and sessions that start together share one state file."""
        code = (
            "import logging, sys; sys.path[:0] = sys.argv[2:]\n"
            "import akto_ingestion_utility as u\n"
            "log = logging.getLogger('test')\n"
            "for i in range(5):\n"
            "    key = f'{sys.argv[1]}-{i}'\n"
            "    u.save_session_state(key, {'model': key}, log)\n"
            "    assert u.load_session_state(key, log).get('model') == key, key\n"
        )
        started = [
            subprocess.Popen([sys.executable, "-c", code, f"{self.id()}-{n}", HERE, os.path.join(HERE, "..", "shared")],
                             stderr=subprocess.PIPE, text=True)
            for n in range(4)
        ]
        for process in started:
            _, errors = process.communicate(timeout=60)
            self.assertEqual(process.returncode, 0, errors)
        for n in range(4):
            for i in range(5):
                key = f"{self.id()}-{n}-{i}"
                self.assertEqual(load_session_state(key, LOG).get("model"), key)


if __name__ == "__main__":
    unittest.main()
