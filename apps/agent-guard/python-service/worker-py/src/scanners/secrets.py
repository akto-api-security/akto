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
from collections.abc import Iterator
from functools import cache
from io import StringIO
from typing import TYPE_CHECKING, Any, cast

from .secret_context import (
    SecretHit,
    canonical_base64,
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
    r"(?:\\[nrtfb]|(?<![A-Za-z0-9+/_-]))"
    r"(?P<token>[A-Za-z0-9+/_-]{11,}={0,2})(?![A-Za-z0-9+/_=-])"
)
_MAX_ENCODED_CHARS = 1 << 20
# Bound detector dispatch and cache size even for a flood of tiny, distinct inputs.
_MAX_DECODED_SCANS = 4096
_UTF8_CONTINUATIONS = bytes(range(0x80, 0xC0))
# Match the raw spelling so masking covers the same rows in indented blocks,
# JSON strings and JSON strings nested inside a tool result.
_LINE_BREAK = re.compile(r"(?:\r?\n|\\(?:r\\)?n|\\\\(?:r\\\\)?n)[ \t]*")
# Mail and PEM wrapping. Only consume complete, unpadded rows followed by
# another row, including escaped line breaks inside JSON strings.
_WRAPPED = {
    width: re.compile(
        rf"(?:[A-Za-z0-9+/_-]{{{width}}}(?P<break>{_LINE_BREAK.pattern}))+"
        rf"(?P<last>[A-Za-z0-9+/_-]{{2,{width}}}={{0,2}})(?![A-Za-z0-9+/_=-])"
    )
    for width in (64, 76)
}


# In detect-secrets 1.5 these four patterns require either a credential
# assignment or a URL. Avoid running their expensive lookbehinds over blobs.
_KEY_PLUGINS = {"CloudantDetector", "SoftlayerDetector", "IbmCosHmacDetector", "IbmCloudIamDetector"}
_KEY_HINT = re.compile(r"""(?:key|pwd?|pass(?:word)?|token)["'\] :=]|://""", re.I)


@cache
def _detectors(
    *,
    decoded: bool = False,
) -> tuple[tuple["BasePlugin", ...], tuple["BasePlugin", ...], tuple["SelfAwareCallable", ...]]:
    """Construct the fixed, read-only detectors once without mutating global settings."""
    from detect_secrets.core.plugins.initialize import from_plugin_classname
    from detect_secrets.plugins.high_entropy_strings import HexHighEntropyString
    from detect_secrets.settings import get_filters

    # Encoded hash IDs and cursors are common. Restrict hex entropy to the original input.
    if decoded:
        all_plugins, common_plugins, filters = _detectors()
        return (
            tuple(p for p in all_plugins if not isinstance(p, HexHighEntropyString)),
            tuple(p for p in common_plugins if not isinstance(p, HexHighEntropyString)),
            filters,
        )
    plugins: tuple[BasePlugin, ...] = tuple(from_plugin_classname(name) for name in _PLUGIN_NAMES)
    plugins += (HexHighEntropyString(limit=3.6),)
    common = tuple(p for p in plugins if type(p).__name__ not in _KEY_PLUGINS)
    # A prompt has no file on disk. Keep all content filters.
    filters = tuple(check for check in get_filters() if check.injectable_variables != {"filename"})
    return plugins, common, filters


# INI normalization can expose unquoted hex values or provider keys. Short
# labels and log counters cannot produce these matches. A pragma can change
# meaning when a config line is normalized, so preserve the library's retry.
_CONFIG_VALUE = re.compile(r"[\w+/=-]{11,}|pragma:")


def _line_hits(lines: list[str], text: str | None = None, *, decoded: bool = False) -> list[SecretHit]:
    """Run the file plugins in memory. Only actual matches need snippets and filters."""
    from detect_secrets.plugins.base import RegexBasedDetector
    from detect_secrets.util.code_snippet import get_code_snippet
    from detect_secrets.util.inject import call_function_with_arguments

    plugins, common, filters = _detectors(decoded=True) if decoded else _detectors()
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


def _collect_hits(text: str, *, decoded: bool = False) -> tuple[list[SecretHit], list[SecretHit], bool]:
    # Match an extensionless file's line endings and INI support. Only try
    # the headerless config transformer for a plausible first assignment.
    normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    lines = normalized.split("\n")
    first = next((line.lstrip() for line in lines if line.strip() and not line.lstrip().startswith(("#", ";"))), "")
    if first.startswith("[") and len(lines) > 1 and (transformed := _config_lines(text)):
        hits = _line_hits(transformed, decoded=decoded)
    else:
        hits = _line_hits(lines, normalized, decoded=decoded)
    if (
        not hits
        and not first.startswith(("{", "["))
        and (":" in first or "=" in first.rstrip("="))
        and _CONFIG_VALUE.search(text)
        and (transformed := _config_lines(text, eager=True))
    ):
        hits = _line_hits(transformed, decoded=decoded)
    hits, context_hits, structured = refine_hits(text, hits)
    hits = filter_document_revision(text, hits)
    return hits, context_hits, structured


def _encoded_spans(text: str) -> Iterator[tuple[int, int, bool]]:
    """Visit each run once, including a possible independent token on the last row."""
    skip_until = 0
    for match in _BASE64.finditer(text):
        start, end = match.span("token")
        if start < skip_until:
            continue
        pattern = _WRAPPED.get(end - start)
        wrapped = pattern.match(text, start) if pattern else None
        if wrapped:
            # A paragraph after an exact-width final row can look like an
            # unpadded continuation. Do not let it invalidate a clean prefix.
            last = canonical_base64(wrapped["last"])
            if last is not None:
                # A UTF-8 character can straddle the line boundary.
                try:
                    last.lstrip(_UTF8_CONTINUATIONS).decode("utf-8")
                except UnicodeDecodeError:
                    last = None
            yield start, wrapped.end() if last is not None else wrapped.start("break"), True
            skip_until = wrapped.start("last")
        else:
            yield start, end, False


def _encoded_hits(text: str) -> tuple[list[SecretHit], bool]:
    """Scan one layer locally. Only the original spelling may reach masking or reporting."""
    hits: list[SecretHit] = []
    remaining = _MAX_ENCODED_CHARS
    scanned: dict[str, list[str]] = {}
    incomplete = False
    previous = 0
    line = 1
    masked_until = 0
    for start, end, wrapped in _encoded_spans(text):
        if start < masked_until:
            continue
        if end - start > _MAX_ENCODED_CHARS:
            incomplete = True
            continue
        raw = text[start:end]
        token = _LINE_BREAK.sub("", raw) if wrapped else raw
        if len(token) % 4 == 1:
            continue
        if token not in scanned:
            if len(scanned) >= _MAX_DECODED_SCANS or len(token) > remaining:
                incomplete = True
                continue
            padding = -len(token) % 4
            if padding and token.endswith("="):
                continue
            try:
                decoded = base64.b64decode(token + "=" * padding, altchars=b"-_", validate=True).decode("utf-8")
            except ValueError:
                continue
            remaining -= len(token)
            inner, fields, _ = _collect_hits(decoded, decoded=True)
            scanned[token] = sorted({kind for kind, _, _ in inner + fields})
        if scanned[token]:
            masked_until = end
            line += text.count("\n", previous, start)
            previous = start
            hits.extend((kind, line, raw) for kind in scanned[token])
    return hits, incomplete


def _mask_encoded(text: str, values: set[str]) -> str:
    """Replace exact tokens, including all wrapped rows, without building a regex from user input."""
    parts: list[str] = []
    previous = 0
    for start, end, _ in _encoded_spans(text):
        if start < previous or text[start:end] not in values:
            continue
        parts.extend((text[previous:start], REDACT_MASK))
        previous = end
    parts.append(text[previous:])
    return "".join(parts)


def scan(scanner_type: str, text: str, config: dict[str, Any]) -> dict[str, Any]:
    if not text.strip():
        return {
            "is_valid": True,
            "risk_score": 0.0,
            "sanitized_text": text,
            "details": {"scanner_type": scanner_type, "types": [], "secrets": []},
        }

    hits, context_hits, structured = _collect_hits(text)
    encoded_hits, incomplete = _encoded_hits(text)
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
        sanitized = _mask_encoded(sanitized, values)
    types = sorted({kind for kind, _, _ in hits + encoded_hits + context_hits})
    details: dict[str, Any] = {
        "scanner_type": scanner_type,
        "types": types,
        "secrets": [{"type": t, "line": ln} for t, ln, _v in findings],
    }
    if incomplete:
        details["base64_scan_incomplete"] = True
    if flagged:
        details["reason"] = "Potential secret detected by " + ", ".join(types) + "."
    return {
        "is_valid": not flagged,
        "risk_score": 1.0 if flagged else 0.0,
        "sanitized_text": sanitized,
        "details": details,
    }
