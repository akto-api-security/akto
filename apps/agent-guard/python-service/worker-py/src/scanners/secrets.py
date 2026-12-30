"""Scan plaintext and Base64-encoded text with detect-secrets and credential field checks.

Use the full `SecretsCollection.scan_file` pipeline for both so detect-secrets'
default false-positive filters apply. Base64 entropy alone is common in ordinary
attachments, so only the content or credential context should trigger a finding.

Coverage note vs llm_guard: the ~50 custom-regex plugins llm_guard loads from
bundled files (niche provider tokens) are omitted — they need on-disk plugin
files. The built-in detectors below cover the common, high-impact secret types.
"""

import base64
import os
import re
import tempfile
from typing import Any

from .secret_context import (
    SecretHit,
    filter_document_revision,
    redact_context_text,
    redact_json,
    redact_tokens,
    refine_hits,
)

REDACT_MASK = "******"

_PLUGINS = [
    {"name": "SoftlayerDetector"},
    {"name": "StripeDetector"},
    {"name": "NpmDetector"},
    {"name": "IbmCosHmacDetector"},
    {"name": "DiscordBotTokenDetector"},
    {"name": "BasicAuthDetector"},
    {"name": "AzureStorageKeyDetector"},
    {"name": "ArtifactoryDetector"},
    {"name": "AWSKeyDetector"},
    {"name": "CloudantDetector"},
    {"name": "IbmCloudIamDetector"},
    {"name": "JwtTokenDetector"},
    {"name": "MailchimpDetector"},
    {"name": "SquareOAuthDetector"},
    {"name": "PrivateKeyDetector"},
    {"name": "TwilioKeyDetector"},
    # Modern prefix-anchored detectors built into detect-secrets but absent from
    # llm_guard's default list. All regex/prefix based (low false-positive), so
    # safe to add and they close real coverage gaps (GitHub/GitLab/OpenAI/etc).
    {"name": "GitHubTokenDetector"},
    {"name": "GitLabTokenDetector"},
    {"name": "OpenAIDetector"},
    {"name": "SlackDetector"},
    {"name": "SendGridDetector"},
    {"name": "PypiTokenDetector"},
    {"name": "TelegramBotTokenDetector"},
    {"name": "HexHighEntropyString", "limit": 3.6},
]


# Eleven characters cover even an unpadded, encoded "passwd=x". Match entire
# tokens, including those outside quotes, independently of their entropy.
# Preserve an escaped JSON whitespace prefix so its letter doesn't join the token.
_BASE64 = re.compile(
    r"(?P<prefix>\\[nrtfb]|(?<![A-Za-z0-9+/_-]))"
    r"(?P<token>[A-Za-z0-9+/_-]{11,}={0,2})(?![A-Za-z0-9+/_=-])"
)
_MAX_ENCODED_CHARS = 1 << 20
_MAX_DECODED_SCANS = 32


def _collect_hits(text: str) -> tuple[list[SecretHit], list[SecretHit], bool]:
    from detect_secrets.core.secrets_collection import SecretsCollection
    from detect_secrets.settings import transient_settings

    hits: list[SecretHit] = []
    secrets = SecretsCollection()
    tmp = tempfile.NamedTemporaryFile(delete=False)
    try:
        tmp.write(text.encode("utf-8"))
        tmp.close()
        with transient_settings({"plugins_used": _PLUGINS}):
            secrets.scan_file(tmp.name)

        for f in secrets.files:
            for s in secrets[f]:
                if s.secret_value is None:
                    continue
                hits.append((s.type, s.line_number, s.secret_value))
    finally:
        os.remove(tmp.name)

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
