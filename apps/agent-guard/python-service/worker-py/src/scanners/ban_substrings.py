"""BanSubstrings — pure-Python local scanner.

Supports the llm_guard BanSubstrings options Akto uses, but matches whole words by default:
  - substrings: list[str]            (required)
  - match_type: "str" | "word"      (default "word")
  - case_sensitive: bool             (default False)
  - contains_all: bool               (default False — flag if ANY match;
                                       True — flag only if ALL present)
  - redact: bool                     (default False — replace matches in output)
"""

import re
from typing import Any

REDACTED = "[REDACTED]"


def _pattern(sub: str, match_type: str) -> str:
    # ASCII-only boundaries: \b would never match a phrase inside unspaced text such as Chinese.
    return rf"(?<![A-Za-z0-9]){re.escape(sub)}(?![A-Za-z0-9])" if match_type == "word" else re.escape(sub)


def _matches(text: str, sub: str, match_type: str, case_sensitive: bool) -> bool:
    hay = text if case_sensitive else text.lower()
    needle = sub if case_sensitive else sub.lower()
    if needle not in hay:
        return False
    return match_type != "word" or re.search(_pattern(needle, match_type), hay) is not None


def _redact(text: str, subs: list[str], match_type: str, case_sensitive: bool) -> str:
    flags = 0 if case_sensitive else re.IGNORECASE
    out = text
    for sub in subs:
        out = re.sub(_pattern(sub, match_type), REDACTED, out, flags=flags)
    return out


def scan(scanner_type: str, text: str, config: dict[str, Any]) -> dict[str, Any]:
    substrings: list[str] = list(config.get("substrings") or [])
    match_type = config.get("match_type", "word")
    case_sensitive = bool(config.get("case_sensitive", False))
    contains_all = bool(config.get("contains_all", False))
    redact = bool(config.get("redact", False))

    if not substrings:
        # Nothing to ban — pass through.
        return {
            "is_valid": True,
            "risk_score": 0.0,
            "sanitized_text": text,
            "details": {"scanner_type": scanner_type, "matched": []},
        }

    matched = [s for s in substrings if _matches(text, s, match_type, case_sensitive)]
    flagged = (len(matched) == len(substrings)) if contains_all else bool(matched)

    sanitized = _redact(text, matched, match_type, case_sensitive) if (redact and matched) else text
    return {
        "is_valid": not flagged,
        "risk_score": 1.0 if flagged else 0.0,
        "sanitized_text": sanitized,
        "details": {"scanner_type": scanner_type, "matched": matched},
    }
