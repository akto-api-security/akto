"""
Common utilities for Akto AI agent hooks (Claude CLI, Cursor, and others).
Shared config, HTTP, ingestion payload building, transcript reading, and hook runners.
"""
import base64
import json
import logging
import os
import re
import ssl
import sys
import time
import urllib.request
from datetime import datetime
from typing import Any, Dict, Iterable, List, Optional, Tuple, Union

try:  # POSIX only
    import fcntl
except ImportError:  # pragma: no cover
    fcntl = None
try:  # Windows only
    import msvcrt
except ImportError:
    msvcrt = None

try:
    from akto_machine_id import get_machine_id, get_username
except ImportError:
    # Some connectors (e.g. argus) never use the machine id (vxlan stays 0) and may not
    # ship akto_machine_id.py. Degrade gracefully rather than crash the hook at import.
    def get_machine_id() -> str:
        return ""

    def get_username() -> str:
        return os.getenv("USER") or os.getenv("USERNAME") or "unknown"

# ── Config ────────────────────────────────────────────────────────────────────

MODE = os.getenv("MODE", "argus").lower()
AKTO_DATA_INGESTION_URL = os.getenv("AKTO_DATA_INGESTION_URL")
AKTO_API_TOKEN = os.getenv("AKTO_API_TOKEN", "")
AKTO_TIMEOUT = float(os.getenv("AKTO_TIMEOUT", "5"))
AKTO_SYNC_MODE = os.getenv("AKTO_SYNC_MODE", "true").lower() == "true"
AKTO_CONNECTOR = os.getenv("AKTO_CONNECTOR", "")
CONTEXT_SOURCE = os.getenv("CONTEXT_SOURCE", "ENDPOINT")

# Map AKTO_CONNECTOR to a short tag name used in headers, ai-agent tag, and atlas URL suffix.
# Add new connectors here without touching anything else.
_CONNECTOR_TAG: Dict[str, str] = {
    "claude_code_cli": "claudecli",
    "cursor": "cursor",
    "vscode": "copilot",
    "gemini_cli": "geminicli",
    "github": "github",
    "github_cli": "copilot",
    "codex_cli": "codexcli",
    "kiro_cli": "kirocli",
    "pi": "pi",
}
TAG_NAME = _CONNECTOR_TAG.get(AKTO_CONNECTOR, AKTO_CONNECTOR)

_HOOK_HEADER = f"x-{TAG_NAME}-hook"

if MODE == "atlas":
    _device_id = os.getenv("DEVICE_ID") or get_machine_id()
    AI_AGENT_API_URL = f"https://{_device_id}.ai-agent.{TAG_NAME}" if _device_id else os.getenv("AKTO_API_URL", "")
else:
    AI_AGENT_API_URL = os.getenv("AKTO_API_URL", "")


def invoked_by_claude_code() -> bool:
    """True only when Claude Code launched the hook (it sets CLAUDECODE=1); other agents like Cursor can run Claude hooks too."""
    return os.getenv("CLAUDECODE") == "1"

# ── Logging helpers ───────────────────────────────────────────────────────────

_CONNECTOR_LOG_DIR: Dict[str, str] = {
    "claude_code_cli":  "~/.claude/akto/logs",
    "claude_agent_sdk": "~/.claude/akto/logs",
    "cursor":           "~/.cursor/akto/chat-logs",
    "gemini_cli":       "~/.gemini/akto/chat-logs",
    "codex_cli":        "~/.codex/akto/logs",
    "github":           "~/akto/.github/akto/vscode/logs",
    "opencode":         "~/.config/opencode/akto/logs",
    "kiro_cli":         "~/.kiro/akto/logs",
    "pi":               "~/.pi/akto/logs",
    "amp":              "~/.config/amp/akto/logs",
    "pi":               "~/.pi/akto/logs",
}
_default_log_dir = _CONNECTOR_LOG_DIR.get(AKTO_CONNECTOR, f"~/akto/{AKTO_CONNECTOR}-hooks/logs")
LOG_DIR = os.path.expanduser(os.getenv("LOG_DIR", _default_log_dir))
LOG_LEVEL = os.getenv("LOG_LEVEL", "INFO").upper()
LOG_PAYLOADS = os.getenv("LOG_PAYLOADS", "false").lower() == "true"


def setup_logger(log_filename: str) -> logging.Logger:
    """Return a logger that writes to LOG_DIR/<log_filename> and errors to stderr."""
    os.makedirs(LOG_DIR, exist_ok=True)
    logger = logging.getLogger(log_filename)
    if logger.handlers:
        return logger
    logger.setLevel(getattr(logging, LOG_LEVEL, logging.INFO))

    fh = logging.FileHandler(os.path.join(LOG_DIR, log_filename))
    fh.setLevel(getattr(logging, LOG_LEVEL, logging.INFO))
    fh.setFormatter(logging.Formatter("%(asctime)s - %(levelname)s - %(message)s"))
    logger.addHandler(fh)

    ch = logging.StreamHandler()
    ch.setLevel(logging.ERROR)
    logger.addHandler(ch)

    return logger


# ── HTTP ──────────────────────────────────────────────────────────────────────

def create_ssl_context() -> ssl.SSLContext:
    return ssl._create_unverified_context()


def build_http_proxy_url(*, guardrails: bool, ingest_data: bool, client_hook: str = "") -> str:
    params = []
    if guardrails:
        params.append("guardrails=true")
    params.append(f"akto_connector={AKTO_CONNECTOR}")
    if ingest_data:
        params.append("ingest_data=true")
    if client_hook:
        params.append(f"client_hook={client_hook}")
    return f"{AKTO_DATA_INGESTION_URL}/api/http-proxy?{'&'.join(params)}"


def post_payload_json(
    url: str,
    payload: Dict[str, Any],
    logger: logging.Logger,
) -> Union[Dict[str, Any], str]:
    logger.info(f"API CALL: POST {url}")
    if LOG_PAYLOADS:
        logger.debug(f"Request payload: {json.dumps(payload)[:1000]}...")

    headers = {"Content-Type": "application/json"}
    if AKTO_API_TOKEN:
        headers["Authorization"] = AKTO_API_TOKEN
    request = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    start_time = time.time()
    try:
        with urllib.request.urlopen(request, context=create_ssl_context(), timeout=AKTO_TIMEOUT) as response:
            duration_ms = int((time.time() - start_time) * 1000)
            status_code = response.getcode()
            raw = response.read().decode("utf-8")
            logger.info(f"API RESPONSE: Status {status_code}, Duration: {duration_ms}ms, Size: {len(raw)} bytes")
            if LOG_PAYLOADS:
                logger.debug(f"Response body: {raw[:1000]}...")
            try:
                return json.loads(raw)
            except json.JSONDecodeError:
                return raw
    except Exception as e:
        duration_ms = int((time.time() - start_time) * 1000)
        logger.error(f"API CALL FAILED after {duration_ms}ms: {e}")
        raise


# ── Session state (cross-event correlation) ────────────────────────────────────
#
# Downstream observability stitches the agent lifecycle (prompt → tools → response)
# into spans/traces, which needs the same session / conversation / message ids on
# every mirrored event as x-akto-installer-* headers. Each agent exposes those ids
# differently (verified from each agent's hook docs):
#   - cursor: conversation_id + generation_id on EVERY hook (pass-through).
#   - claude/github/gemini: only session_id on hooks, NO message id anywhere; the
#     message id is established by the prompt hook and floated to later events via
#     the session-state file.

SESSION_STATE_PATH = os.path.join(LOG_DIR, "akto_session_state.json")

# Per-agent field map, keyed by AKTO_CONNECTOR.
#   session_id_field    -> input key for the session            (-> akto_session_id)
#   conversation_field  -> input key for conversation/thread     (-> akto_conversation_id)
#   message_id_field    -> input key carrying a msg id on the hook itself, else None
#   message_id_strategy -> how the prompt hook derives the message id:
#                          "passthrough"     (id is on every hook),
#                          "transcript_uuid" (uuid of latest transcript entry),
#                          "turn_counter"    (synthesize session_id:turn_seq)
#   state_key           -> which id field keys the state-file row
#   extra_fields        -> other session fields to also forward (raw)
_SESSION_FIELD_MAP: Dict[str, Dict[str, Any]] = {
    "cursor": {
        # conversation_id is on every Cursor hook; backend groups sessions by akto_session_id
        "session_id_field": "conversation_id",
        "conversation_field": "conversation_id",
        "message_id_field": "generation_id",
        "message_id_strategy": "passthrough",
        "state_key": "conversation_id",
        "extra_fields": ("model", "transcript_path", "user_email",
                         "cursor_version", "hook_event_name"),
    },
    "claude_code_cli": {
        "session_id_field": "session_id",
        "conversation_field": None,
        "message_id_field": None,
        "message_id_strategy": "transcript_uuid",
        "state_key": "session_id",
        # user_email never arrives on Claude's stdin — it is resolved locally from
        # ~/.claude.json (see _LOCAL_IDENTITY_CONNECTORS). Declared here so it is
        # also picked up should the CLI ever start sending it.
        # model: only SessionStart (sometimes) and PostModelSwitch carry it. Kept on the
        # row so prompt and tool hooks, which never carry it, send the session's model too.
        "extra_fields": ("transcript_path", "cwd", "permission_mode",
                         "hook_event_name", "user_email", "model"),
    },
    # pi.dev: Claude Code-compatible hook payload via @hsingjui/pi-hooks extension.
    "pi": {
        "session_id_field": "session_id",
        "conversation_field": None,
        "message_id_field": None,
        "message_id_strategy": "transcript_uuid",
        "state_key": "session_id",
        "extra_fields": ("transcript_path", "cwd", "permission_mode",
                         "hook_event_name", "user_email"),
    },
    "gemini_cli": {
        "session_id_field": "session_id",
        "conversation_field": None,
        "message_id_field": None,
        "message_id_strategy": "turn_counter",
        "state_key": "session_id",
        "extra_fields": ("transcript_path", "cwd", "hook_event_name"),
    },
    "github": {
        "session_id_field": "session_id",
        "conversation_field": None,
        "message_id_field": None,
        "message_id_strategy": "turn_counter",
        "state_key": "session_id",
        "extra_fields": ("cwd", "hook_event_name"),
    },
    # kiro-cli (Amazon Q Developer CLI lineage): hooks expose session_id only; no
    # message id, so synthesize a per-session turn counter like gemini/github.
    "kiro_cli": {
        "session_id_field": "session_id",
        "conversation_field": None,
        "message_id_field": None,
        "message_id_strategy": "turn_counter",
        "state_key": "session_id",
        "extra_fields": ("cwd", "hook_event_name"),
    },
    # amp: the plugin forwards the thread id as both session and conversation, and
    # agent.start carries a real message id, so the prompt hook can pass it through.
    "amp": {
        "session_id_field": "session_id",
        "conversation_field": "conversation_id",
        "message_id_field": "message_id",
        "message_id_strategy": "passthrough",
        "state_key": "session_id",
        "extra_fields": ("cwd", "hook_event_name"),
    },
    # pi: the extension forwards pi's session id as both session and conversation,
    # and mints a message id per prompt on the input event, so it passes through.
    "pi": {
        "session_id_field": "session_id",
        "conversation_field": "conversation_id",
        "message_id_field": "message_id",
        "message_id_strategy": "passthrough",
        "state_key": "session_id",
        "extra_fields": ("cwd", "hook_event_name", "model"),
    },
    # opencode: the plugin sends the id of the user message being answered, and that
    # message's model (sent as x-akto-installer-model).
    "opencode": {
        "session_id_field": "session_id",
        "conversation_field": None,
        "message_id_field": "message_id",
        "message_id_strategy": "passthrough",
        "state_key": "session_id",
        "extra_fields": ("model",),
    },
    # NOTE: codex_cli not yet verified against docs; uses the default map until confirmed.
}
_DEFAULT_FIELD_MAP: Dict[str, Any] = {
    "session_id_field": "session_id",
    "conversation_field": "conversation_id",
    "message_id_field": "generation_id",
    "message_id_strategy": "turn_counter",
    "state_key": "session_id",
    "extra_fields": ("model", "transcript_path", "user_email", "cwd",
                     "permission_mode", "hook_event_name"),
}

# Field written onto the row to carry the current message turn across events.
_CURRENT_MESSAGE_ID = "current_message_id"
_TURN_SEQ = "turn_seq"
_MODEL_AT = "model_at"  # when the row's model was saved; never sent
_PROMPT_AT = "prompt_at"  # when the session's latest prompt was sent (Claude); never sent
_MODEL_ALIAS = "model_alias"  # short name the session was started with ("opus", "default"); never sent

# Row (not a session) with the full model id each short name last ran as on this machine.
_ALIASES_KEY = "_model_aliases"
_ALIAS_MAX_AGE = 7 * 24 * 3600  # a short name moves to newer models; a stale id must not block for long


def _field_map() -> Dict[str, Any]:
    return _SESSION_FIELD_MAP.get(AKTO_CONNECTOR, _DEFAULT_FIELD_MAP)


def _id_fields(fm: Dict[str, Any]) -> List[str]:
    """Ordered, de-duplicated list of the id/extra input keys this agent forwards."""
    fields: List[str] = []
    for key in (fm["session_id_field"], fm["conversation_field"], fm["message_id_field"]):
        if key and key not in fields:
            fields.append(key)
    for key in fm["extra_fields"]:
        if key not in fields:
            fields.append(key)
    return fields


# Terminal `copilot` CLI sends camelCase; VS Code's Copilot Chat sends snake_case.
INPUT_FIELD_TRANSFORMATIONS = {"sessionId": "session_id", "transcriptPath": "transcript_path"}


def _alias_camel_keys(input_data: Dict[str, Any]) -> Dict[str, Any]:
    """Fill in the snake_case key from its camelCase alias when only the latter is present."""
    for camel, snake in INPUT_FIELD_TRANSFORMATIONS.items():
        if snake not in input_data and camel in input_data:
            input_data[snake] = input_data[camel]
    return input_data


# ── Locally resolved identity ──────────────────────────────────────────────────
#
# Some agents carry no user identity on their hook stdin, so the email is read from
# the agent's own profile file instead. For these the locally resolved value is
# AUTHORITATIVE: it must overwrite — and when empty, delete — whatever the session
# state row holds, because the row may have been written before a login or logout.
# (cursor/github pass user_email through on stdin; they must not be touched here.)
#
# Readers live here, keyed by connector, rather than in each agent's own
# akto_machine_id.py: that file is a separate copy per agent (claude's and codex's
# differ by ~55 lines), so a per-agent helper would mean one copy of the same logic
# per connector. This module is installed into every agent's hooks dir, so one map
# serves them all and a new agent is a single small function.


def _profile_home(subdir: str, env_override: str = "") -> str:
    """Path to an agent's profile dir: $<env_override> if set, else ~/<subdir>.

    The override is expanded rather than used verbatim: os.open() performs no
    tilde expansion, and these vars reach us unexpanded from quoted assignments
    ("~/.codex"), launchd plists and MDM-provisioned environments — which would
    otherwise resolve nothing at all. abspath() keeps a relative override from
    resolving against the hook's cwd, which is whatever project the user is in.

    Under root/launchd ~ is /var/root, so the console user's home is used instead.
    That lookup is best effort: get_username() falls back to the literal "unknown"
    when the console user cannot be determined and getpwnam() raises KeyError for
    it, so any failure degrades to ~ instead of abandoning the resolution (the
    caller cannot tell an exception from "signed out" — both yield no header).
    """
    override = (os.environ.get(env_override) or "").strip() if env_override else ""
    if override:
        return os.path.abspath(os.path.expanduser(os.path.expandvars(override)))

    home = os.path.expanduser("~")
    if hasattr(os, "getuid"):  # absent on Windows
        try:
            if os.getuid() == 0:
                user = get_username()
                if user and user not in ("unknown", "root"):
                    import pwd  # Unix-only
                    home = pwd.getpwnam(user).pw_dir
        except Exception:
            pass  # ImportError, KeyError (no such user), anything else — keep ~
    return os.path.join(home, subdir)


def _email_from_jwt_claim(token: Any, claim: str = "email") -> str:
    """One claim from a JWT's payload segment ('' if absent/undecodable).

    The token is NOT verified: this reads a local file to label our own telemetry,
    it authenticates nobody. An EXPIRED token is still used — the claim identifies
    the account, and refusing it would blank the header between token refreshes.
    """
    if not isinstance(token, str) or token.count(".") < 2:
        return ""
    try:
        seg = token.split(".")[1]
        payload = json.loads(base64.urlsafe_b64decode(seg + "=" * (-len(seg) % 4)))
        return str(payload.get(claim) or "").strip()
    except Exception:
        return ""


def _codex_user_email() -> str:
    """Signed-in Codex account, from $CODEX_HOME/auth.json (default ~/.codex).

    Shared by the Codex CLI and the codex bundled in ChatGPT.app — both read this
    same file. The address is the `email` claim inside tokens.id_token, not a plain
    key. Returns "" for an API-key login (no tokens block), which has no email at
    all. Only the claim is ever returned; the tokens themselves are never logged.
    """
    try:
        path = os.path.join(_profile_home(".codex", "CODEX_HOME"), "auth.json")
        with open(path, encoding="utf-8") as f:
            auth = json.load(f)
        email = _email_from_jwt_claim((auth.get("tokens") or {}).get("id_token"))
        if not email:  # shape drift / other login paths
            email = str(auth.get("email") or "").strip()
        return email if "@" in email else ""
    except Exception:
        return ""


# connector → reader. Membership here is what makes a connector locally resolved.
_PROFILE_READERS = {
    "codex_cli": _codex_user_email,
}

_LOCAL_IDENTITY_CONNECTORS = {"claude_code_cli", "pi"} | set(_PROFILE_READERS)


def _local_user_email() -> str:
    """Current account email for connectors that resolve identity locally ('' if none).

    The agent's own akto_machine_id.get_user_email wins when it exists (claude ships
    one); otherwise the connector's reader from _PROFILE_READERS is used.
    """
    try:
        from akto_machine_id import get_user_email
        return get_user_email()
    except Exception:
        pass
    reader = _PROFILE_READERS.get(AKTO_CONNECTOR)
    if reader is None:
        return ""
    try:
        return reader()
    except Exception:
        return ""


def extract_session_info(input_data: Dict[str, Any]) -> Dict[str, Any]:
    """Pull the present (non-None) id/extra fields from a hook's stdin input, using
    this agent's field map. Keys are the agent's RAW field names."""
    fm = _field_map()
    info: Dict[str, Any] = {}
    for key in _id_fields(fm):
        value = input_data.get(key)
        if value is not None:
            info[key] = value
    if AKTO_CONNECTOR == "cursor":
        # Same choice as Cursor's MCP and response hooks, so one policy matches them all.
        info.pop("model", None)
        model = cursor_model_id(input_data)
        if model:
            info["model"] = model
    return info


def _state_key(input_data: Dict[str, Any], session_info: Dict[str, Any]) -> str:
    fm = _field_map()
    key_field = fm["state_key"]
    value = input_data.get(key_field) or session_info.get(key_field)
    if value:
        return str(value)
    for fallback in (fm["session_id_field"], fm["conversation_field"]):
        if fallback and session_info.get(fallback):
            return str(session_info[fallback])
    return "_latest"


def remember_session_model(input_data: Dict[str, Any], model: Any, logger: logging.Logger, at: float = 0) -> None:
    """Store the session's current model on its row; later hooks send it from there.
    at: since when the session uses it (default now)."""
    if not isinstance(model, str) or model.strip().lower() in ("", "unknown", "unknown-model", "<synthetic>"):
        return
    session_info = extract_session_info(input_data)
    save_session_state(_state_key(input_data, session_info), {"model": model.strip(), _MODEL_AT: at or time.time()}, logger)


def remember_reply_model(input_data: Dict[str, Any], model: Any, logger: logging.Logger) -> None:
    """Store the model a Claude reply ran on, unless the user switched models while it was running:
    the reply still reports the old model, and the next prompt runs on the new one."""
    row = load_session_state(_state_key(input_data, extract_session_info(input_data)), logger)
    prompt_at = row.get(_PROMPT_AT) or 0
    if (row.get(_MODEL_AT) or 0) <= prompt_at:
        remember_session_model(input_data, model, logger, at=prompt_at)


def forget_session_model(input_data: Dict[str, Any], logger: logging.Logger) -> None:
    """The session now runs a model we cannot name: send none rather than the old one."""
    session_info = extract_session_info(input_data)
    save_session_state(_state_key(input_data, session_info), {_MODEL_AT: time.time()}, logger, drop_keys=("model",))


def set_model_alias(input_data: Dict[str, Any], alias: str, logger: logging.Logger) -> None:
    """Note the short name behind the session's model, so its next reply can tell what it stands for; "" for none."""
    key = _state_key(input_data, extract_session_info(input_data))
    save_session_state(key, {_MODEL_ALIAS: alias or None}, logger, drop_keys=() if alias else (_MODEL_ALIAS,))


def learn_model_alias(alias: Any, model: str, logger: logging.Logger) -> None:
    """Remember the full id a short name ran as. A family name only takes a model of that family, so an
    automatic fallback to another model is not learned."""
    if alias and model and (alias == "default" or alias in model.lower()) and not model.endswith("-latest"):
        save_session_state(_ALIASES_KEY, {alias: {"model": model, "at": time.time()}}, logger)


def known_model_alias(alias: str, logger: logging.Logger) -> str:
    """Full id the short name recently ran as; "" when not known."""
    known = load_session_state(_ALIASES_KEY, logger).get(alias) or {}
    return known.get("model", "") if time.time() - known.get("at", 0) < _ALIAS_MAX_AGE else ""


def _transcript_tail(transcript_path: Any, tail_bytes: int = 1 << 20) -> Iterable[Dict[str, Any]]:
    """Entries near the end of a Claude transcript, newest first."""
    if not isinstance(transcript_path, str) or not transcript_path:
        return
    try:
        with open(transcript_path, "rb") as f:
            f.seek(0, os.SEEK_END)
            start = max(0, f.tell() - tail_bytes)
            f.seek(start)
            lines = f.read().split(b"\n")
    except OSError:
        return
    if start > 0:
        lines = lines[1:]  # first line is cut off
    for line in reversed(lines):
        try:
            entry = json.loads(line)
        except ValueError:
            continue
        if isinstance(entry, dict):
            yield entry


def _reply_model(entry: Dict[str, Any], sidechain: bool = False) -> str:
    """Model of a main-thread (or, with sidechain, a subagent's) assistant entry; "" for any other entry."""
    if entry.get("type") != "assistant" or bool(entry.get("isSidechain")) != sidechain:
        return ""
    message = entry.get("message")
    model = message.get("model") if isinstance(message, dict) else None
    if isinstance(model, str) and model.strip().lower() not in ("", "unknown", "unknown-model", "<synthetic>"):
        return model.strip()
    return ""


def latest_transcript_model(transcript_path: Any) -> str:
    """Model of the newest main-thread assistant entry near the end of a Claude transcript; "" if none.
    Claude writes the assistant message holding a tool call before PreToolUse runs, so the turn's model is there."""
    return next(filter(None, map(_reply_model, _transcript_tail(transcript_path))), "")


def _subagent_model(input_data: Dict[str, Any]) -> str:
    """Model of the Claude subagent an event comes from; "" if unknown. Older Claude versions do not
    send it, so it is read from the subagent's own transcript: <session>/subagents/agent-<id>.jsonl."""
    model = input_data.get("model")
    if isinstance(model, str) and model.strip():
        return model.strip()
    session_dir = os.path.splitext(str(input_data.get("transcript_path") or ""))[0]
    path = os.path.join(session_dir, "subagents", f"agent-{input_data['agent_id']}.jsonl")
    return next(filter(None, (_reply_model(e, sidechain=True) for e in _transcript_tail(path))), "")


_SWITCH_OUTPUT = "<local-command-stdout>Set model to "


def _switch_model_id(label: str) -> str:
    """Model id from the name /model prints ("Opus 5.6", "claude-sonnet-5-6"); "" if it names no single model."""
    label = re.split(r"</local-command-stdout>| and saved | for this session", label)[0].strip()
    if re.search(r"claude-\w", label):
        return re.search(r"claude-[\w.\-]+", label).group()
    names = re.findall(r"\b(opus|sonnet|haiku|fable|mythos)\b(?: (\d+(?:\.\d+)*))?", label.lower())
    if len(names) == 1 and "plan" not in label.lower():
        family, version = names[0]
        return f"claude-{family}-{version.replace('.', '-') or 'latest'}"
    return label if label and " " not in label and "-" in label else ""


def _entry_time(entry: Dict[str, Any]) -> float:
    try:
        return datetime.fromisoformat(entry["timestamp"].replace("Z", "+00:00")).timestamp()
    except (KeyError, AttributeError, ValueError):
        return 0


def apply_model_switch(input_data: Dict[str, Any], session_info: Dict[str, Any], logger: logging.Logger) -> None:
    """Use the model of a /model switch made since the last reply started. PostModelSwitch does not run on Windows
    or on Claude Code before 2.1.251, and a blocked prompt gets no reply that would correct the saved
    model: without this, a session whose model was blocked stays blocked after switching to an allowed one."""
    try:
        model_at = float(session_info.get(_MODEL_AT) or 0)
        for entry in _transcript_tail(input_data.get("transcript_path")):
            if _reply_model(entry) and (not model_at or _entry_time(entry) <= model_at):
                return  # the reply's model is already saved
            message = entry.get("message")
            text = message.get("content") if isinstance(message, dict) else entry.get("content")
            if not isinstance(text, str):
                continue
            text = re.sub(r"\x1b\[[0-9;]*m|`", "", text)
            if not text.startswith(_SWITCH_OUTPUT):
                continue
            switched_at = _entry_time(entry)
            if switched_at <= model_at:
                return  # already known, or the session was restarted with another model since
            model = _switch_model_id(text[len(_SWITCH_OUTPUT):])
            set_model_alias(input_data, "", logger)
            if model:
                session_info["model"] = model
                remember_session_model(input_data, model, logger, at=switched_at)
            else:
                session_info.pop("model", None)
                forget_session_model(input_data, logger)
            return
    except Exception as e:
        logger.warning(f"Could not read a model switch from the transcript: {e}")


def _retry_while_in_use(action, seconds: float = 1.0):
    """Windows refuses to open or replace a file another hook is using at that moment: try again briefly."""
    deadline = time.time() + seconds
    while True:
        try:
            return action()
        except PermissionError:
            if msvcrt is None or time.time() >= deadline:
                raise
            time.sleep(0.01)


def _read_state_file() -> Any:
    with open(SESSION_STATE_PATH, encoding="utf-8") as f:
        return json.load(f)


def load_session_state(key: str, logger: logging.Logger) -> Dict[str, Any]:
    if not os.path.exists(SESSION_STATE_PATH):
        return {}
    try:
        data = _retry_while_in_use(_read_state_file)
        return data.get(key, {}) if isinstance(data, dict) else {}
    except (json.JSONDecodeError, OSError) as e:
        logger.warning(f"Could not read session state: {e}")
        return {}


def save_session_state(
    key: str,
    session_info: Dict[str, Any],
    logger: logging.Logger,
    drop_keys: Iterable[str] = (),
) -> None:
    """Upsert-merge session_info into the keyed row (atomic write).

    drop_keys are removed from the row afterwards. Needed for locally resolved
    identity fields that must be cleared on sign-out, since a merge can only ever
    add or overwrite — never delete."""
    lock_fd = None
    try:
        os.makedirs(os.path.dirname(SESSION_STATE_PATH), exist_ok=True)
        # Hold an exclusive lock across load -> merge -> replace. pi runs SessionStart
        # alongside the first prompt, and without the lock the slower writer replaced
        # the file with a copy missing the other's fields (e.g. current_message_id).
        if fcntl is not None:
            try:
                lock_fd = os.open(SESSION_STATE_PATH + ".lock", os.O_CREAT | os.O_RDWR, 0o600)
                fcntl.flock(lock_fd, fcntl.LOCK_EX)
            except OSError as e:
                logger.warning(f"Could not lock session state, writing unlocked: {e}")
        elif msvcrt is not None:
            try:
                lock_fd = os.open(SESSION_STATE_PATH + ".lock", os.O_CREAT | os.O_RDWR, 0o600)
                _retry_while_in_use(lambda: msvcrt.locking(lock_fd, msvcrt.LK_NBLCK, 1), 2.0)
            except OSError as e:
                logger.warning(f"Could not lock session state, writing unlocked: {e}")
        data: Dict[str, Any] = {}
        if os.path.exists(SESSION_STATE_PATH):
            loaded = _retry_while_in_use(_read_state_file)
            if isinstance(loaded, dict):
                data = loaded
        row = data.get(key, {}) if isinstance(data.get(key), dict) else {}
        row.update({k: v for k, v in session_info.items() if v is not None})
        for drop in drop_keys:
            row.pop(drop, None)
        data[key] = row
        # Per-process temp name: two hooks of one session can save at once (pi runs
        # SessionStart alongside the first prompt), and a shared ".tmp" made the
        # slower one fail its rename.
        tmp_path = f"{SESSION_STATE_PATH}.{os.getpid()}.tmp"
        with open(tmp_path, "w", encoding="utf-8") as f:
            json.dump(data, f)
            f.write("\n")
        _retry_while_in_use(lambda: os.replace(tmp_path, SESSION_STATE_PATH))
    except (json.JSONDecodeError, OSError) as e:
        logger.error(f"Could not persist session state: {e}")
    finally:
        if lock_fd is not None:
            os.close(lock_fd)  # releases the lock


def get_last_entry_uuid(transcript_path: str, logger: logging.Logger) -> str:
    """Return the `uuid` of the latest entry in a JSONL transcript ('' if unavailable)."""
    if not transcript_path:
        return ""
    path = os.path.expanduser(transcript_path)
    if not os.path.exists(path):
        return ""
    try:
        with open(path, "r") as f:
            lines = f.readlines()
        for line in reversed(lines):
            try:
                entry = json.loads(line)
            except json.JSONDecodeError:
                continue
            uuid_val = entry.get("uuid")
            if uuid_val:
                return str(uuid_val)
        return ""
    except OSError as e:
        logger.error(f"Error reading transcript for uuid: {e}")
        return ""


def open_message_turn(
    input_data: Dict[str, Any],
    session_info: Dict[str, Any],
    state_key: str,
    row: Dict[str, Any],
    logger: logging.Logger,
) -> Dict[str, Any]:
    """Prompt-hook only. Establish/rotate the message turn and return the fields to
    persist (current_message_id + turn_seq). Strategy chosen by the agent's field map."""
    fm = _field_map()
    strategy = fm["message_id_strategy"]

    if strategy == "passthrough":
        msg_field = fm["message_id_field"]
        message_id = input_data.get(msg_field) or session_info.get(msg_field)
        if message_id:
            return {_CURRENT_MESSAGE_ID: str(message_id)}

    if strategy == "transcript_uuid":
        message_id = get_last_entry_uuid(input_data.get("transcript_path", ""), logger)
        if message_id:
            return {_CURRENT_MESSAGE_ID: message_id}
        # fall through to turn_counter when no transcript uuid is available

    # turn_counter (also the fallback for the above): deterministic per-session sequence
    next_seq = int(row.get(_TURN_SEQ, 0)) + 1
    return {_TURN_SEQ: next_seq, _CURRENT_MESSAGE_ID: f"{state_key}:{next_seq}"}


def resolve_session_info(
    input_data: Dict[str, Any],
    logger: logging.Logger,
    *,
    is_prompt_hook: bool = False,
) -> Dict[str, Any]:
    """Extract this event's session info, persist it, and merge in stored row fields.

    Prompt hooks (is_prompt_hook=True) rotate the message turn; all other events read
    the current message id back from the row. Fail-open: any error returns just the
    fields present on this event."""
    try:
        session_info = extract_session_info(input_data)
        state_key = _state_key(input_data, session_info)
        row = load_session_state(state_key, logger)

        event_model = ""
        if AKTO_CONNECTOR == "claude_code_cli":
            if is_prompt_hook:
                session_info[_PROMPT_AT] = time.time()
            if input_data.get("agent_id"):
                # A subagent can run another model than the main thread. Use it for this event only: saved on
                # the row, the main thread's next prompt (which carries no model) would be checked with it.
                event_model = _subagent_model(input_data)
                session_info.pop("model", None)
            elif session_info.get("model"):
                event_model = session_info.pop("model")
                remember_reply_model(input_data, event_model, logger)

        # Resolve identity on EVERY event (not just prompt hooks), so an account
        # switch mid-session propagates on the next hook of any kind.
        drop_keys: Tuple[str, ...] = ()
        if AKTO_CONNECTOR in _LOCAL_IDENTITY_CONNECTORS and not session_info.get("user_email"):
            email = _local_user_email()
            if email:
                session_info["user_email"] = email  # switch: overwrites the row below
            else:
                # Signed out: neither backfill the old address into this event's
                # headers nor leave it on disk for the next one. Never write "" —
                # installer_headers skips only None, so "" ships as an empty header.
                row.pop("user_email", None)
                drop_keys = ("user_email",)

        if is_prompt_hook:
            session_info.update(open_message_turn(input_data, session_info, state_key, row, logger))

        save_session_state(state_key, session_info, logger, drop_keys=drop_keys)

        # Backfill any id/extra fields and the current message id from the stored row.
        merged = dict(row)
        merged.update(session_info)
        if not merged.get(_CURRENT_MESSAGE_ID) and row.get(_CURRENT_MESSAGE_ID):
            merged[_CURRENT_MESSAGE_ID] = row[_CURRENT_MESSAGE_ID]
        if event_model:
            merged["model"] = event_model
        return merged
    except Exception as e:
        logger.error(f"resolve_session_info error: {e}")
        return extract_session_info(input_data)


def installer_headers(
    session_info: Dict[str, Any],
    input_data: Optional[Dict[str, Any]] = None,
) -> Dict[str, str]:
    """Build x-akto-installer-* request headers from session info: the agent's RAW
    field names plus normalized akto_session_id / akto_conversation_id / akto_message_id."""
    headers: Dict[str, str] = {}

    def _put(name: str, value: Any) -> None:
        if value is None:
            return
        headers[f"x-akto-installer-{name}"] = (
            json.dumps(value) if isinstance(value, (dict, list)) else str(value)
        )

    for key, value in session_info.items():
        if key in (_TURN_SEQ, _MODEL_AT, _PROMPT_AT, _MODEL_ALIAS):
            continue
        _put(key, value)

    fm = _field_map()
    src = dict(session_info)
    if input_data:
        # input_data values win for the live ids on this event.
        for key in (fm["session_id_field"], fm["conversation_field"], fm["message_id_field"]):
            if key and input_data.get(key) is not None:
                src[key] = input_data[key]

    if fm["session_id_field"]:
        _put("akto_session_id", src.get(fm["session_id_field"]))
    if fm["conversation_field"]:
        _put("akto_conversation_id", src.get(fm["conversation_field"]))

    message_id = src.get(_CURRENT_MESSAGE_ID)
    if not message_id and fm["message_id_field"]:
        message_id = src.get(fm["message_id_field"])
    _put("akto_message_id", message_id)

    return headers


# ── Ingestion payload ─────────────────────────────────────────────────────────

def cursor_model_id(input_data: Dict[str, Any]) -> Optional[str]:
    for key in ("model_id", "model"):
        value = input_data.get(key)
        if isinstance(value, str):
            model = value.strip()
            if model and model.lower() not in ("unknown", "unknown-model", "<synthetic>"):
                return model
    return None

def build_ingestion_payload(
    *,
    hook_name: str,
    request_payload: Any,
    response_payload: Any,
    response_model: Optional[str] = None,
    model_source: Optional[str] = None,
    calls: Optional[List[Dict[str, Any]]] = None,
    extra_headers: Optional[Dict[str, str]] = None,
    session_info: Optional[Dict[str, Any]] = None,
    input_data: Optional[Dict[str, Any]] = None,
    tags: Optional[Dict[str, str]] = None,
    status_code: str = "200",
) -> Dict[str, Any]:
    base_tags: Dict[str, str] = {"gen-ai": "Gen AI", "hook": hook_name}
    if MODE == "atlas":
        base_tags["ai-agent"] = TAG_NAME
        base_tags["source"] = CONTEXT_SOURCE
    if tags:
        base_tags.update(tags)

    device_id = os.getenv("DEVICE_ID") or get_machine_id()
    host = AI_AGENT_API_URL.replace("https://", "").replace("http://", "")

    req_headers = {"host": host, _HOOK_HEADER: hook_name, "content-type": "application/json"}
    if session_info:
        req_headers.update(installer_headers(session_info, input_data))
    resp_headers: Dict[str, str] = {_HOOK_HEADER: hook_name, "content-type": "application/json"}
    if extra_headers:
        resp_headers.update(extra_headers)

    response = {"body": response_payload}
    if MODE == "atlas" and response_model:
        response["model"] = response_model
        if model_source:
            response["model_source"] = model_source
        if calls:
            response["calls"] = calls

    return {
        "path": f"/v1/hooks/{hook_name}",
        "requestHeaders": json.dumps(req_headers),
        "responseHeaders": json.dumps(resp_headers),
        "method": "POST",
        "requestPayload": json.dumps({"body": request_payload}),
        "responsePayload": json.dumps(response),
        "ip": get_username(),
        "destIp": "127.0.0.1",
        "time": str(int(time.time() * 1000)),
        "statusCode": status_code,
        "type": "HTTP/1.1",
        "status": status_code,
        "akto_account_id": "1000000",
        "akto_vxlan_id": device_id,
        "is_pending": "false",
        "source": "MIRRORING",
        "direction": None,
        "process_id": None,
        "socket_id": None,
        "daemonset_id": None,
        "enabled_graph": None,
        "tag": json.dumps(base_tags),
        "metadata": json.dumps(base_tags),
        "contextSource": CONTEXT_SOURCE,
    }


def send_ingestion_data(
    *,
    hook_name: str,
    request_payload: Any,
    response_payload: Any,
    response_model: Optional[str] = None,
    model_source: Optional[str] = None,
    calls: Optional[List[Dict[str, Any]]] = None,
    tags: Optional[Dict[str, str]] = None,
    extra_headers: Optional[Dict[str, str]] = None,
    session_info: Optional[Dict[str, Any]] = None,
    input_data: Optional[Dict[str, Any]] = None,
    status_code: str = "200",
    guardrails: bool = False,
    logger: logging.Logger,
) -> Optional[Union[Dict[str, Any], str]]:
    """Post ingestion data to the Akto HTTP proxy. Returns the API response dict, or None on failure."""
    if not AKTO_DATA_INGESTION_URL:
        logger.info("AKTO_DATA_INGESTION_URL not set, skipping ingestion")
        return

    logger.info(f"Guardrails enabled? -> {guardrails}")

    payload = build_ingestion_payload(
        hook_name=hook_name,
        request_payload=request_payload,
        response_payload=response_payload,
        response_model=response_model,
        model_source=model_source,
        calls=calls,
        extra_headers=extra_headers,
        session_info=session_info,
        input_data=input_data,
        tags=tags,
        status_code=status_code,
    )
    logger.debug(f">>>>>>>>>>>>>>>>>Ingestion payload: {json.dumps(payload)}")
    try:
        result = post_payload_json(
            build_http_proxy_url(guardrails=guardrails, ingest_data=True, client_hook=hook_name),
            payload,
            logger,
        )
        logger.info(f"Ingestion successful for hook: {hook_name}")
        return result
    except Exception as e:
        logger.error(f"Ingestion error: {e}")
        return None


# ── Hook runners ──────────────────────────────────────────────────────────────

def run_observability_hook(hook_name: str) -> None:
    """Run a fire-and-forget observability hook: ingest input_data and exit."""
    logger = setup_logger("hook-executions.log")
    logger.info(f"=== {hook_name} hook started ===")
    try:
        input_data = _alias_camel_keys(json.load(sys.stdin))
        logger.info(f"{hook_name} input:\n%s", json.dumps(input_data, indent=2))
        # Gemini's BeforeAgent fires once per user prompt; its model hooks fire on every model call.
        session_info = resolve_session_info(input_data, logger, is_prompt_hook=hook_name == "BeforeAgent")
        send_ingestion_data(
            hook_name=hook_name,
            request_payload=input_data,
            response_payload={},
            session_info=session_info,
            input_data=input_data,
            guardrails=False,
            logger=logger,
        )
        logger.info(f"=== {hook_name} hook completed ===")
    except Exception as e:
        logger.error(f"Main error: {e}")
    print(json.dumps({}))
    sys.exit(0)


def run_blocking_hook(hook_name: str) -> None:
    """Run a blocking hook: ingest input_data with guardrails and deny if not allowed."""
    logger = setup_logger("hook-executions.log")
    logger.info(f"=== {hook_name} hook started ===")
    try:
        input_data = json.load(sys.stdin)
        logger.info(f"{hook_name} input:\n%s", json.dumps(input_data, indent=2))
        session_info = resolve_session_info(input_data, logger)
        result = send_ingestion_data(
            hook_name=hook_name,
            request_payload=input_data,
            response_payload={},
            session_info=session_info,
            input_data=input_data,
            guardrails=AKTO_SYNC_MODE,
            logger=logger,
        )
        allowed = (result or {}).get("data", {}).get("guardrailsResult", {}).get("Allowed", True)
        if not allowed:
            reason = (result or {}).get("data", {}).get("guardrailsResult", {}).get("Reason", "Policy violation")
            logger.warning(f"BLOCKING {hook_name}: {reason}")
            print(json.dumps({
                "permission": "deny",
                "user_message": f"{hook_name} blocked by Akto: {reason}",
                "agent_message": f"Blocked by Akto Guardrails: {reason}",
            }))
            send_ingestion_data(
                hook_name=hook_name,
                request_payload=input_data,
                response_payload={"reason": reason, "blockedBy": "Akto Proxy"},
                session_info=session_info,
                input_data=input_data,
                guardrails=False,
                status_code="403",
                logger=logger,
            )
            logger.info(f"=== {hook_name} hook completed ===")
            sys.exit(0)
    except Exception as e:
        logger.error(f"Main error: {e}")
    print(json.dumps({"permission": "allow"}))
    sys.exit(0)


def run_exit_code_blocking_hook(hook_name: str) -> None:
    """Blocking hook for agents that signal a block via a non-zero exit code
    (Amazon Q Developer CLI / kiro-cli contract: a non-zero exit from a
    userPromptSubmit or preToolUse hook rejects the action, and stderr is shown
    to the user as the reason). Fail-open on any internal error."""
    logger = setup_logger("hook-executions.log")
    logger.info(f"=== {hook_name} hook started ===")
    try:
        input_data = json.load(sys.stdin)
        logger.info(f"{hook_name} input:\n%s", json.dumps(input_data, indent=2))
        session_info = resolve_session_info(input_data, logger, is_prompt_hook=(hook_name == "userPromptSubmit"))
        result = send_ingestion_data(
            hook_name=hook_name,
            request_payload=input_data,
            response_payload={},
            session_info=session_info,
            input_data=input_data,
            guardrails=AKTO_SYNC_MODE,
            logger=logger,
        )
        allowed = (result or {}).get("data", {}).get("guardrailsResult", {}).get("Allowed", True)
        if not allowed:
            reason = (result or {}).get("data", {}).get("guardrailsResult", {}).get("Reason", "Policy violation")
            logger.warning(f"BLOCKING {hook_name}: {reason}")
            # Record the block, then reject via non-zero exit with the reason on stderr.
            send_ingestion_data(
                hook_name=hook_name,
                request_payload=input_data,
                response_payload={"reason": reason, "blockedBy": "Akto Proxy"},
                session_info=session_info,
                input_data=input_data,
                guardrails=False,
                status_code="403",
                logger=logger,
            )
            print(f"Blocked by Akto Guardrails: {reason}", file=sys.stderr)
            logger.info(f"=== {hook_name} hook completed (blocked) ===")
            sys.exit(2)
    except Exception as e:
        logger.error(f"Main error: {e}")
    # Allow: exit 0 (fail-open).
    sys.exit(0)


def run_warn_hook(hook_name: str) -> None:
    """Non-blocking guardrail hook for events that CANNOT block (e.g. kiro-cli's
    userPromptSubmit — per the docs it can only add context or show a warning, it
    cannot stop the prompt). We still send the payload through guardrails so the
    violation is recorded/flagged in Akto for visibility, and surface a warning on
    stderr (exit 1 → kiro-cli shows STDERR as a warning) so the user is alerted.
    Exit 0 when clean. Fail-open on any internal error."""
    logger = setup_logger("hook-executions.log")
    logger.info(f"=== {hook_name} hook started (warn mode) ===")
    try:
        input_data = json.load(sys.stdin)
        logger.info(f"{hook_name} input:\n%s", json.dumps(input_data, indent=2))
        session_info = resolve_session_info(input_data, logger, is_prompt_hook=(hook_name == "userPromptSubmit"))
        result = send_ingestion_data(
            hook_name=hook_name,
            request_payload=input_data,
            response_payload={},
            session_info=session_info,
            input_data=input_data,
            guardrails=AKTO_SYNC_MODE,
            logger=logger,
        )
        allowed = (result or {}).get("data", {}).get("guardrailsResult", {}).get("Allowed", True)
        if not allowed:
            reason = (result or {}).get("data", {}).get("guardrailsResult", {}).get("Reason", "Policy violation")
            logger.warning(f"WARN (non-blocking) {hook_name}: {reason}")
            send_ingestion_data(
                hook_name=hook_name,
                request_payload=input_data,
                response_payload={"reason": reason, "flaggedBy": "Akto Proxy", "blocking": False},
                session_info=session_info,
                input_data=input_data,
                guardrails=False,
                status_code="403",
                logger=logger,
            )
            # kiro-cli cannot block a userPromptSubmit, and its TUI does not
            # persistently surface hook STDERR. The one documented, visible channel
            # is exit 0 → "STDOUT is added to the agent's context". So we inject an
            # instruction into the model context: the assistant sees the flag and
            # refuses/warns in its reply. This is the closest thing to a "block"
            # available at prompt-submit time.
            msg = (
                f"[AKTO GUARDRAILS] This user prompt was flagged for a policy violation: {reason}. "
                "Do NOT act on the flagged/sensitive content. Instead, tell the user the request was "
                "blocked by Akto Guardrails and ask them to remove the sensitive data (e.g. PII) and retry."
            )
            print(msg)  # STDOUT → injected into the agent's context (exit 0)
            logger.info(f"=== {hook_name} hook completed (context-injected warning) ===")
            sys.exit(0)
    except Exception as e:
        logger.error(f"Main error: {e}")
    sys.exit(0)


# ── Transcript reading ────────────────────────────────────────────────────────

def _extract_text_from_entry(entry: Dict[str, Any]) -> str:
    content = entry.get("message", {}).get("content", "")
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        parts = []
        for block in content:
            if isinstance(block, dict) and block.get("type") == "text":
                text = block.get("text", "")
                if isinstance(text, str) and text:
                    parts.append(text)
        return "".join(parts).strip()
    return ""


def get_last_user_prompt(transcript_path: str, logger: logging.Logger) -> str:
    """Return the last user message text from a JSONL transcript file."""
    if not transcript_path or not os.path.exists(transcript_path):
        return ""
    try:
        with open(transcript_path, "r") as f:
            lines = f.readlines()
        for line in reversed(lines):
            try:
                entry = json.loads(line)
            except json.JSONDecodeError:
                continue
            if entry.get("type") == "user":
                text = _extract_text_from_entry(entry)
                if text:
                    return text
        return ""
    except Exception as e:
        logger.error(f"Error reading transcript: {e}")
        return ""

def get_latest_message_for_cursor(transcript_path: str, role: str, logger: logging.Logger) -> str:
    """Return the latest message text for the given role from a cursor JSONL transcript file.

    Cursor transcript entries use {"role": "<role>", "message": {"content": ...}}
    Reads lines in reverse so the first match is the latest.
    """
    if not transcript_path or not os.path.exists(transcript_path):
        return ""
    try:
        with open(transcript_path, "r") as f:
            lines = f.readlines()
        for line in reversed(lines):
            try:
                entry = json.loads(line)
            except json.JSONDecodeError:
                continue
            if entry.get("role", "") == role:
                text = _extract_text_from_entry(entry)
                if text:
                    return text
        return ""
    except Exception as e:
        logger.error(f"Error reading transcript: {e}")
        return ""


def read_file_content(file_path: str, logger: logging.Logger) -> str:
    """Read and return the full text content of a file. Returns empty string on failure."""
    if not file_path or not os.path.exists(file_path):
        return ""
    try:
        with open(os.path.expanduser(file_path), "r", encoding="utf-8", errors="replace") as f:
            return f.read()
    except Exception as e:
        logger.error(f"Error reading file {file_path}: {e}")
        return ""
