"""Scan plaintext and Base64-encoded text with detect-secrets and credential field checks.

Reuse the same detect-secrets plugins and default filters for the whole request.
Base64 entropy alone is common in ordinary attachments, so only the content or
credential context should trigger a finding.

Coverage note vs llm_guard: the ~50 custom-regex plugins llm_guard loads from
bundled files (niche provider tokens) are omitted — they need on-disk plugin
files. The built-in detectors below cover the common, high-impact secret types.
"""

import base64
import re
from functools import cache
from io import StringIO
from typing import TYPE_CHECKING, Any, cast

from .secret_context import (
    SecretHit,
    filter_document_revision,
    redact_context_text,
    redact_json,
    redact_tokens,
    refine_hits,
)

if TYPE_CHECKING:
    from detect_secrets.plugins.base import BasePlugin
    from detect_secrets.types import SelfAwareCallable

REDACT_MASK = "******"

_PLUGIN_NAMES = (
    "SoftlayerDetector",
    "StripeDetector",
    "NpmDetector",
    "IbmCosHmacDetector",
    "DiscordBotTokenDetector",
    "BasicAuthDetector",
    "AzureStorageKeyDetector",
    "ArtifactoryDetector",
    "AWSKeyDetector",
    "CloudantDetector",
    "IbmCloudIamDetector",
    "JwtTokenDetector",
    "MailchimpDetector",
    "SquareOAuthDetector",
    "PrivateKeyDetector",
    "TwilioKeyDetector",
    # Modern prefix-anchored detectors built into detect-secrets but absent from
    # llm_guard's default list. All regex/prefix based (low false-positive), so
    # safe to add and they close real coverage gaps (GitHub/GitLab/OpenAI/etc).
    "GitHubTokenDetector",
    "GitLabTokenDetector",
    "OpenAIDetector",
    "SlackDetector",
    "SendGridDetector",
    "PypiTokenDetector",
    "TelegramBotTokenDetector",
)


# Eleven characters cover even an unpadded, encoded "passwd=x". Match entire
# tokens, including those outside quotes, independently of their entropy.
# Preserve an escaped JSON whitespace prefix so its letter doesn't join the token.
_BASE64 = re.compile(
    r"(?P<prefix>\\[nrtfb]|(?<![A-Za-z0-9+/_-]))"
    r"(?P<token>[A-Za-z0-9+/_-]{11,}={0,2})(?![A-Za-z0-9+/_=-])"
)
_MAX_ENCODED_CHARS = 1 << 20
_MAX_DECODED_SCANS = 32


# In detect-secrets 1.5 these four patterns require either a credential
# assignment or a URL. Avoid running their expensive lookbehinds over blobs.
_KEY_PLUGINS = {"CloudantDetector", "SoftlayerDetector", "IbmCosHmacDetector", "IbmCloudIamDetector"}
_KEY_HINT = re.compile(r"""(?:key|pwd?|pass(?:word)?|token)["'\] :=]|://""", re.I)


@cache
def _detectors() -> tuple[tuple["BasePlugin", ...], tuple["BasePlugin", ...], tuple["SelfAwareCallable", ...]]:
    """Construct the fixed, read-only detectors once without mutating global settings."""
    from detect_secrets.core.plugins.initialize import from_plugin_classname
    from detect_secrets.plugins.high_entropy_strings import HexHighEntropyString
    from detect_secrets.settings import get_filters

    plugins: tuple[BasePlugin, ...] = tuple(from_plugin_classname(name) for name in _PLUGIN_NAMES) + (
        HexHighEntropyString(limit=3.6),
    )
    common = tuple(p for p in plugins if type(p).__name__ not in _KEY_PLUGINS)
    # A prompt has no file on disk. Keep all content filters.
    filters = tuple(check for check in get_filters() if check.injectable_variables != {"filename"})
    return plugins, common, filters


# INI normalization can expose unquoted hex values or provider keys. Short
# labels and log counters cannot produce these matches. A pragma can change
# meaning when a config line is normalized, so preserve the library's retry.
_CONFIG_VALUE = re.compile(r"[\w+/=-]{11,}|pragma:")


def _line_hits(lines: list[str], text: str | None = None) -> list[SecretHit]:
    """Run the file plugins in memory. Only actual matches need snippets and filters."""
    from detect_secrets.plugins.base import RegexBasedDetector
    from detect_secrets.util.code_snippet import get_code_snippet
    from detect_secrets.util.inject import call_function_with_arguments

    plugins, common, filters = _detectors()
    # For logs, avoid dispatching every plugin on thousands of short lines.
    # Use each detector's own regexes to rule it out for the entire document.
    # Unknown plugin implementations always run.
    bulk = len(lines) > 16
    if bulk:
        if text is None:
            text = "\n".join(lines)
        eligible = plugins if _KEY_HINT.search(text) else common
        plugins = tuple(
            p
            for p in eligible
            if not isinstance(p, RegexBasedDetector) or any(regex.search(text) for regex in p.denylist)
        )
    found = set()
    for number, raw in enumerate(lines, 1):
        line = raw.rstrip()
        if not line:
            continue
        candidates = plugins if bulk or _KEY_HINT.search(line) else common
        for plugin in candidates:
            for hit in plugin.analyze_line(filename="prompt", line=line, line_number=number):
                if hit in found:
                    continue
                context = get_code_snippet(lines, number)
                if not any(
                    call_function_with_arguments(
                        check, filename="prompt", line=line, plugin=plugin, secret=hit.secret_value, context=context
                    )
                    for check in filters
                ):
                    found.add(hit)
    return [(hit.type, hit.line_number, hit.secret_value) for hit in found if hit.secret_value is not None]


def _config_lines(text: str, *, eager: bool = False) -> list[str] | None:
    from detect_secrets.transformers import get_transformed_file
    from detect_secrets.types import NamedIO

    with StringIO(text, newline=None) as buf:
        buf.name = "prompt"
        return get_transformed_file(cast(NamedIO, buf), use_eager_transformers=eager)


def _collect_hits(text: str) -> tuple[list[SecretHit], list[SecretHit], bool]:
    # Match an extensionless file's line endings and INI support. Only try
    # the headerless config transformer for a plausible first assignment.
    normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    lines = normalized.split("\n")
    first = next((line.lstrip() for line in lines if line.strip() and not line.lstrip().startswith(("#", ";"))), "")
    if first.startswith("[") and len(lines) > 1 and (transformed := _config_lines(text)):
        hits = _line_hits(transformed)
    else:
        hits = _line_hits(lines, normalized)
    if (
        not hits
        and not first.startswith(("{", "["))
        and (":" in first or "=" in first.rstrip("="))
        and _CONFIG_VALUE.search(text)
        and (transformed := _config_lines(text, eager=True))
    ):
        hits = _line_hits(transformed)
    hits, context_hits, structured = refine_hits(text, hits)
    hits = filter_document_revision(text, hits)
    return hits, context_hits, structured


def _encoded_hits(text: str) -> list[SecretHit]:
    """Scan one layer locally. Only the original spelling may reach masking or reporting."""
    hits: list[SecretHit] = []
    remaining = _MAX_ENCODED_CHARS
    scanned: dict[str, list[str]] = {}
    previous = 0
    line = 1
    for match in _BASE64.finditer(text):
        size = match.end("token") - match.start("token")
        if size > _MAX_ENCODED_CHARS or size % 4 == 1:
            continue
        token = match["token"]
        if token not in scanned:
            if len(scanned) >= _MAX_DECODED_SCANS or len(token) > remaining:
                continue
            padding = -len(token) % 4
            if padding and token.endswith("="):
                continue
            try:
                decoded = base64.b64decode(token + "=" * padding, altchars=b"-_", validate=True).decode("utf-8")
            except ValueError:
                continue
            remaining -= len(token)
            inner, fields, _ = _collect_hits(decoded)
            scanned[token] = sorted({kind for kind, _, _ in inner + fields})
        if scanned[token]:
            line += text.count("\n", previous, match.start())
            previous = match.start()
            hits.extend((kind, line, token) for kind in scanned[token])
    return hits


def scan(scanner_type: str, text: str, config: dict[str, Any]) -> dict[str, Any]:
    if not text.strip():
        return {
            "is_valid": True,
            "risk_score": 0.0,
            "sanitized_text": text,
            "details": {"scanner_type": scanner_type, "types": [], "secrets": []},
        }

    hits, context_hits, structured = _collect_hits(text)
    encoded_hits = _encoded_hits(text)
    # Keep both detector labels, but report a matching field and plugin only once.
    findings = hits + encoded_hits
    plugin_matches = {(line, value) for _, line, value in findings}
    findings.extend(hit for hit in dict.fromkeys(context_hits) if (hit[1], hit[2]) not in plugin_matches)
    flagged = bool(findings)
    sanitized = text
    if hits or context_hits:
        if structured:
            sanitized = redact_json(sanitized, hits, context_hits, REDACT_MASK)
            # A legacy detector can report a match outside a JSON string.
            remaining = [value for _, _, value in hits if value in sanitized]
            if remaining:
                sanitized = redact_tokens(sanitized, remaining, REDACT_MASK)
        else:
            sanitized = redact_tokens(
                redact_context_text(sanitized, context_hits, REDACT_MASK),
                [value for _, _, value in hits],
                REDACT_MASK,
            )
    # Encoded values can span hundreds of KB. Replace the exact tokens without
    # compiling a regex from the blob or removing adjacent JSON punctuation.
    if encoded_hits:
        values = {value for _, _, value in encoded_hits}
        sanitized = _BASE64.sub(lambda m: m["prefix"] + REDACT_MASK if m["token"] in values else m[0], sanitized)
    types = sorted({kind for kind, _, _ in hits + encoded_hits + context_hits})
    details = {
        "scanner_type": scanner_type,
        "types": types,
        "secrets": [{"type": t, "line": ln} for t, ln, _v in findings],
    }
    if flagged:
        details["reason"] = "Potential secret detected by " + ", ".join(types) + "."
    return {
        "is_valid": not flagged,
        "risk_score": 1.0 if flagged else 0.0,
        "sanitized_text": sanitized,
        "details": details,
    }
