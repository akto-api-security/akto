#!/usr/bin/env python3
"""Single dispatch file for all Akto Claude hooks. Usage: python3 akto-hooks.py <hookName>"""
import os
import sys

if not os.getenv("LOG_DIR"):
    os.environ["LOG_DIR"] = os.path.expanduser("~/.claude/akto/logs")

import ctypes
import io
import json
import re
import struct
import subprocess

from akto_ingestion_utility import (AKTO_DATA_INGESTION_URL, AKTO_SYNC_MODE, build_http_proxy_url,
                                    build_ingestion_payload, forget_session_model, invoked_by_claude_code,
                                    known_model_alias, latest_transcript_model, learn_model_alias, load_session_state, post_payload_json,
                                    remember_session_model, resolve_session_info, run_observability_hook,
                                    save_session_state, set_model_alias, setup_logger)

# "<process id> <command line>" of a process and its parents, nearest first. Windows has no ps or /proc.
WINDOWS_PARENTS_SCRIPT = """
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$id = %d
$lines = @()
for ($i = 0; $i -lt 8 -and $id; $i++) {
    $process = Get-CimInstance Win32_Process -Filter "ProcessId=$id"
    if (-not $process) { break }
    $lines += "$id $($process.CommandLine)"
    $id = $process.ParentProcessId
}
ConvertTo-Json -Compress -InputObject $lines
"""

# Switch sources that are not the user's choice: an automatic fallback is never blocked here,
# the next prompt is checked against the new model instead (guardrails still record it).
NON_BLOCKING_SWITCH_SOURCES = {"auto"}

# Short names Claude accepts for a model; sent as the id they last ran as on this machine, or as
# claude-<family>-latest until that is known, so family patterns match.
MODEL_FAMILIES = {"opus", "sonnet", "haiku", "fable"}


def process_argv(pid: int) -> list:
    """Exact argument list of a process; [] when unavailable (e.g. no permission).
    Not `ps`: it joins arguments with spaces, so a prompt containing "--model x" would look like the flag."""
    if sys.platform == "darwin":
        libc = ctypes.CDLL(None, use_errno=True)
        mib = (ctypes.c_int * 3)(1, 49, pid)  # CTL_KERN, KERN_PROCARGS2
        size = ctypes.c_size_t(0)
        if libc.sysctl(mib, 3, None, ctypes.byref(size), None, 0) != 0:
            return []
        buf = ctypes.create_string_buffer(size.value)
        if libc.sysctl(mib, 3, buf, ctypes.byref(size), None, 0) != 0:
            return []
        raw = buf.raw[:size.value]
        argc = struct.unpack("i", raw[:4])[0]
        # argc, executable path, NUL padding, then the arguments (the environment follows them)
        args = raw[4:].split(b"\0", 1)[1].lstrip(b"\0").split(b"\0")[:argc]
    elif sys.platform.startswith("linux"):
        with open(f"/proc/{pid}/cmdline", "rb") as f:
            args = f.read().split(b"\0")[:-1]
    else:
        return []
    return [a.decode("utf-8", "replace") for a in args]


def split_windows_args(line: str) -> list:
    """Arguments of a Windows command line. Quoted text stays one argument, so a prompt containing
    "--model x" does not look like the flag."""
    args = re.findall(r'(?:\\"|[^\s"]|"(?:\\.|[^"\\])*(?:"|$))+', line)
    return [re.sub(r'(\\?)"', lambda m: '"' if m[1] else "", arg) for arg in args]


def is_claude(argv: list) -> bool:
    if not argv:
        return False
    program = re.sub(r"\.exe$", "", re.split(r"[\\/]", argv[0])[-1].lower())
    return program == "claude" or (program == "node" and len(argv) > 1 and "claude" in argv[1])


def claude_process() -> tuple:
    """(process id, arguments) of the Claude that launched this hook, through the shell wrappers; (0, []) if not found."""
    if sys.platform == "win32":
        out = subprocess.check_output(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                                       WINDOWS_PARENTS_SCRIPT % os.getppid()], timeout=4, stdin=subprocess.DEVNULL)
        for line in json.loads(out.decode("utf-8-sig")):
            pid, _, command = line.partition(" ")
            argv = split_windows_args(command)
            if is_claude(argv):
                return int(pid), argv
        return 0, []
    pid = os.getppid()
    for _ in range(6):
        if pid <= 1:
            break
        argv = process_argv(pid)
        if is_claude(argv):
            return pid, argv
        pid = int(subprocess.check_output(["ps", "-o", "ppid=", "-p", str(pid)], timeout=2).strip() or 0)
    return 0, []


def flag_value(argv: list, flag: str) -> str:
    """Value of the last such flag (e.g. "--model"); "" if there is none."""
    value = ""
    for i, arg in enumerate(argv[1:], start=1):
        if arg == "--":
            break
        if arg == flag and i + 1 < len(argv):
            value = argv[i + 1]
        elif arg.startswith(flag + "="):
            value = arg.split("=", 1)[1]
    return value.strip()


def full_model_id(model: str, logger) -> tuple:
    """(model id guardrails can match, short name it came from). The id is "" for names that do not
    say which model runs (opusplan, or the default before it has run once)."""
    name = model.strip().lower().split("[", 1)[0]
    if name in MODEL_FAMILIES:
        pinned = os.getenv(f"ANTHROPIC_DEFAULT_{name.upper()}_MODEL", "").strip()
        return pinned or known_model_alias(name, logger) or f"claude-{name}-latest", name
    if name in ("", "default"):
        return known_model_alias("default", logger), "default"
    return (model.strip() if "-" in name else ""), ""


def claude_settings(cwd: str, logger, extra: str = ""):
    """Contents of Claude's settings files, highest precedence first.
    extra: value of the --settings flag (a file or JSON), which only the managed settings overrule."""
    managed = {"darwin": "/Library/Application Support/ClaudeCode", "win32": r"C:\Program Files\ClaudeCode"}
    project = os.path.join(os.getenv("CLAUDE_PROJECT_DIR") or cwd or ".", ".claude")
    user = os.getenv("CLAUDE_CONFIG_DIR") or os.path.expanduser("~/.claude")
    for path in (os.path.join(managed.get(sys.platform, "/etc/claude-code"), "managed-settings.json"),
                 extra and (extra if extra.startswith("{") else os.path.join(cwd or ".", os.path.expanduser(extra))),
                 os.path.join(project, "settings.local.json"), os.path.join(project, "settings.json"),
                 os.path.join(user, "settings.json")):
        if not path:
            continue
        try:
            if path.startswith("{"):
                settings = json.loads(path)
            else:
                with open(path, encoding="utf-8") as f:
                    settings = json.load(f)
        except FileNotFoundError:
            continue
        except Exception as e:
            logger.warning(f"Could not read the settings in {path}: {e}")
            continue
        if isinstance(settings, dict):
            yield settings


def settings_model(cwd: str, logger, extra: str = "") -> str:
    """The "model" of Claude's settings files; "" if none sets it."""
    models = (settings.get("model") for settings in claude_settings(cwd, logger, extra))
    return next((m.strip() for m in models if isinstance(m, str) and m.strip()), "")


def sees_model_switches(cwd: str, logger) -> bool:
    """Whether our PostModelSwitch hook is registered (not on Windows or before Claude Code 2.1.251)."""
    return any("akto-hooks.py PostModelSwitch" in json.dumps((settings.get("hooks") or {}).get("PostModelSwitch"))
               for settings in claude_settings(cwd, logger) if isinstance(settings.get("hooks") or {}, dict))


def refresh_start_model(input_data: dict, logger) -> None:
    """A started or resumed session may run a different model than the one saved on its row, and a
    blocked prompt never gets the reply that would correct it. Save the model this run was started
    with, or clear the saved one when unknown. /clear and compaction keep it, so /model still wins."""
    source, session = input_data.get("source"), input_data.get("session_id")
    if source not in ("startup", "resume", "clear", "fork") and not input_data.get("model"):
        return
    pid, argv = 0, []
    try:
        pid, argv = claude_process()
    except Exception as e:  # e.g. no `ps`
        logger.warning(f"Could not read Claude's arguments: {e}")
    previous = ""
    if pid and session:
        key = f"_claude_{pid}"  # /clear and /branch start a new session id in the same Claude process
        previous = load_session_state(key, logger).get("session")
        save_session_state(key, {"session": session}, logger)
    if input_data.get("model"):
        # Saved here for its time too: an older /model in the transcript must not replace it.
        remember_session_model(input_data, input_data["model"], logger)
        set_model_alias(input_data, "", logger)
        return
    if source in ("clear", "fork") and previous and previous != session:
        row = load_session_state(previous, logger)
        save_session_state(session, {k: row.get(k) for k in ("model", "model_at", "model_alias")}, logger)
        return
    if source == "clear":
        return
    model = flag_value(argv, "--model")
    if (not argv and sys.platform == "win32") or (input_data.get("agent_type") and not model):
        # A --model flag we cannot see, or --agent, whose agent can name its own model: no model is
        # better than checking the wrong one.
        set_model_alias(input_data, "", logger)
        forget_session_model(input_data, logger)
        return
    chosen = model or os.getenv("ANTHROPIC_MODEL", "").strip()
    if not chosen:
        model = settings_model(input_data.get("cwd"), logger, flag_value(argv, "--settings"))
    model, alias = full_model_id(chosen or model, logger)
    if alias == "default" and not sees_model_switches(input_data.get("cwd"), logger):
        # The learned default may be a model Claude fell back to, unseen: a block on it would hit every new session.
        model = ""
    if not chosen and source in ("resume", "fork"):
        # A resumed session may keep its own model instead of the one in settings: trust them only when they agree.
        last = latest_transcript_model(input_data.get("transcript_path"))
        same = last and (model.split("[", 1)[0] == last.split("[", 1)[0] or (model.endswith("-latest") and alias in last))
        model, alias = (last, alias) if same else ("", "")
    set_model_alias(input_data, alias, logger)
    if model:
        remember_session_model(input_data, model, logger)
    elif session:
        forget_session_model(input_data, logger)


def run_session_start() -> None:
    logger = setup_logger("hook-executions.log")
    raw = sys.stdin.read()
    try:
        refresh_start_model(json.loads(raw), logger)
    except Exception as e:
        logger.error(f"SessionStart model error: {e}")
    sys.stdin = io.StringIO(raw)  # the observability hook reads the same input
    run_observability_hook("SessionStart")


def remember_model_switch() -> None:
    """Only update the session row (its model); a model switch is not traffic, so nothing is sent."""
    logger = setup_logger("hook-executions.log")
    try:
        input_data = json.load(sys.stdin)
        logger.info("PostModelSwitch input:\n%s", json.dumps(input_data, indent=2))
        # The new model is "to_model" (the docs list from_model, to_model, requested_model, source).
        model = input_data.get("to_model") or input_data.get("model")
        remember_session_model(input_data, model, logger)
        requested = str(input_data.get("requested_model") or "").strip().lower().split("[", 1)[0]
        if requested in MODEL_FAMILIES and input_data.get("source") not in NON_BLOCKING_SWITCH_SOURCES:
            learn_model_alias(requested, model or "", logger)
        set_model_alias(input_data, "", logger)
    except Exception as e:
        logger.error(f"PostModelSwitch error: {e}")


def model_switch_decision(input_data: dict, logger) -> dict:
    """Ask guardrails whether the session may switch to to_model. Returns the hook output; {} allows.
    Guardrails only (no ingest_data), so the switch never becomes traffic or a trace row."""
    to_model = input_data.get("to_model") or input_data.get("requested_model")
    if not to_model or not AKTO_SYNC_MODE or not AKTO_DATA_INGESTION_URL:
        return {}

    session_info = resolve_session_info(input_data, logger)
    # The session row still holds from_model; guardrails must see the model being switched to.
    session_info = dict(session_info, model=to_model)
    payload = build_ingestion_payload(
        hook_name="PreModelSwitch",
        request_payload=input_data,
        response_payload={},
        session_info=session_info,
        input_data=input_data,
    )
    result = post_payload_json(
        build_http_proxy_url(guardrails=True, ingest_data=False, client_hook="PreModelSwitch"),
        payload,
        logger,
    )
    verdict = (result or {}).get("data", {}).get("guardrailsResult", {}) if isinstance(result, dict) else {}
    if verdict.get("Allowed", True):
        return {}

    behaviour = str(verdict.get("behaviour") or verdict.get("Behaviour") or "").strip().lower()
    reason = verdict.get("Reason") or f"{to_model} is not allowed by policy"
    source = input_data.get("source")
    if behaviour == "alert" or source in NON_BLOCKING_SWITCH_SOURCES:
        logger.info(f"Model switch to {to_model} flagged but allowed (behaviour={behaviour}, source={source}): {reason}")
        return {}

    decision = "ask" if behaviour == "warn" else "deny"
    logger.warning(f"Model switch to {to_model}: {decision} ({reason})")
    return {
        "hookSpecificOutput": {
            "hookEventName": "PreModelSwitch",
            "permissionDecision": decision,
            "permissionDecisionReason": f"Akto Guardrails: {reason}",
        }
    }


def check_model_switch() -> dict:
    """PreModelSwitch: block, ask or allow the switch. Fail-open on any error."""
    logger = setup_logger("hook-executions.log")
    try:
        input_data = json.load(sys.stdin)
        logger.info("PreModelSwitch input:\n%s", json.dumps(input_data, indent=2))
        return model_switch_decision(input_data, logger)
    except Exception as e:
        logger.error(f"PreModelSwitch error: {e}")
        return {}


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Usage: akto-hooks.py <hookName>", file=sys.stderr)
        sys.exit(1)

    hook = sys.argv[1]

    output = {}
    # Other agents (e.g. Cursor) can run Claude hooks; their own hooks already cover them
    if invoked_by_claude_code():
        if hook == "PreModelSwitch":
            output = check_model_switch()
        elif hook == "PostModelSwitch":
            remember_model_switch()
        elif hook == "SessionStart":
            run_session_start()
        else:
            run_observability_hook(hook)
    print(json.dumps(output))
    sys.exit(0)
