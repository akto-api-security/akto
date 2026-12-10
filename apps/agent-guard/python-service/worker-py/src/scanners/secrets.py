"""Secrets — detect-secrets, mirroring llm_guard's Secrets scanner.

Faithful to llm_guard: same curated `plugins_used` config and the full
`SecretsCollection.scan_file` pipeline — which applies detect-secrets' default
false-positive filters. (scan_line alone bypasses those filters and the
high-entropy detectors then flag ordinary prose, so we must scan a file.)

Coverage note vs llm_guard: the ~50 custom-regex plugins llm_guard loads from
bundled files (niche provider tokens) are omitted — they need on-disk plugin
files. The built-in detectors below cover the common, high-impact secret types.
"""

import os
import re
import tempfile
from typing import Any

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
    {"name": "Base64HighEntropyString", "limit": 4.5},
    {"name": "HexHighEntropyString", "limit": 3.0},
]


_HEX_HIT = "Hex High Entropy String"
# Key words that label a hex value as a hash or an identifier rather than a credential.
_HASH_OR_ID_WORD = re.compile(r"sha\d*|md5|hash|digest|checksum|commit|etag|uuid|guid|id")
# A key naming a credential is never a hash/id label, e.g. "secret_hash", "session_id".
_CREDENTIAL_WORD = re.compile(
    r"(?i)secret|token|passw|pwd|api_?key|private|auth|credential|signing|hmac|salt|session|cookie"
)
_KEY_BEFORE_VALUE = re.compile(r"([A-Za-z0-9_.-]+)[\"']?\s*[:=]\s*[\"']?$")
_KEY_WORD_SPLIT = re.compile(r"[_.-]|(?<=[a-z0-9])(?=[A-Z])")


def _labels_hash_or_id(key: str) -> bool:
    if _CREDENTIAL_WORD.search(key):
        return False
    return any(_HASH_OR_ID_WORD.fullmatch(w.lower()) for w in _KEY_WORD_SPLIT.split(key) if w)


def _is_labelled_hash_or_id(line: str, value: str) -> bool:
    """True when every occurrence of a hex hit on its line sits under a hash/id key, e.g. "sha256": "<hex>"."""
    found = False
    for m in re.finditer(re.escape(value), line):
        key = _KEY_BEFORE_VALUE.search(line[: m.start()])
        if not key or not _labels_hash_or_id(key.group(1)):
            return False
        found = True
    return found


def _redact(text: str, values: list[str]) -> str:
    """Mask each detected secret.

    detect-secrets returns only the captured group for regex detectors with a
    group (e.g. GitHubTokenDetector yields "ghp", not the full token), so we
    mask the entire non-whitespace token containing each hit — never leave part
    of a secret visible. Longest values first so short hits don't pre-empt them.
    """
    out = text
    for v in sorted(set(values), key=len, reverse=True):
        if not v:
            continue
        out = re.sub(r"\S*" + re.escape(v) + r"\S*", REDACT_MASK, out)
    return out


def scan(scanner_type: str, text: str, config: dict[str, Any]) -> dict[str, Any]:
    from detect_secrets.core.secrets_collection import SecretsCollection
    from detect_secrets.settings import transient_settings

    if not text.strip():
        return {
            "is_valid": True,
            "risk_score": 0.0,
            "sanitized_text": text,
            "details": {"scanner_type": scanner_type, "types": [], "secrets": []},
        }

    secrets = SecretsCollection()
    tmp = tempfile.NamedTemporaryFile(delete=False)
    try:
        tmp.write(text.encode("utf-8"))
        tmp.close()
        with transient_settings({"plugins_used": _PLUGINS}):
            secrets.scan_file(tmp.name)

        hits = []  # (type, line, value)
        lines = text.split("\n")
        for f in secrets.files:
            for s in secrets[f]:
                if s.secret_value is None:
                    continue
                line = lines[s.line_number - 1] if 0 < s.line_number <= len(lines) else ""
                if s.type == _HEX_HIT and _is_labelled_hash_or_id(line, s.secret_value):
                    continue
                hits.append((s.type, s.line_number, s.secret_value))
    finally:
        os.remove(tmp.name)

    flagged = bool(hits)
    sanitized = _redact(text, [v for _t, _ln, v in hits]) if flagged else text
    return {
        "is_valid": not flagged,
        "risk_score": 1.0 if flagged else 0.0,
        "sanitized_text": sanitized,
        "details": {
            "scanner_type": scanner_type,
            "types": sorted({t for t, _ln, _v in hits}),
            "secrets": [{"type": t, "line": ln} for t, ln, _v in hits],
        },
    }
