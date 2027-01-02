"""Credential fields and narrowly scoped identifier exceptions for Secrets."""

import base64
import json
import re
from collections import Counter

type SecretHit = tuple[str, int, str]

_ENTROPY_TYPES = {"Hex High Entropy String"}
_MAX_JSON_CHARS = 1 << 20
_HINT_CHUNK_CHARS = 1 << 14
_MAX_TOOL_RESULT_CHARS = 8 << 10
_DOC_RESULT_PREFIX = r"user tool_result[ \t]+mcp__[\w-]+__update_doc[ \t]+"
_DOC_RESULT = re.compile(r"\A" + _DOC_RESULT_PREFIX)
_DOC_RESULT_ENVELOPE = re.compile(r'\A\s*\{\s*"body"\s*:\s*"' + _DOC_RESULT_PREFIX)
_JSON_STRING = re.compile(r'"[^"\\]*(?:\\.[^"\\]*)*"')
_CONTEXT_HINTS = (
    "authorization",
    "password",
    "passwd",
    "passphrase",
    "token",
    "apikey",
    "api_key",
    "api-key",
    "secret",
    "storage",
    "account",
    "private",
    "\\u",
)
_KEY_SUFFIX = re.compile(r"\s*:")
_AUTHORIZATION = re.compile(r"\s*(bearer|basic)[ \t]+(\S+)\s*", re.I)
_ASSIGNMENT = re.compile(r"^[ \t]*(?:export[ \t]+)?([a-z][a-z0-9_-]*)[ \t]*[:=][ \t]*(\S[^\r\n]*)", re.I | re.M)
_PLACEHOLDER = re.compile(r"\$\{[^}]+\}|\$[A-Za-z_]\w*|<[^<>]+>|\{\{[^}]+\}\}|\[(?:[\w]+_)?REDACTED\]|\*{3,}", re.I)
_PLACEHOLDER_WORDS = {"null", "none", "redacted", "string", "required", "optional", "true", "false", "example"}
# Config and infrastructure snippets often point to a key instead of supplying it.
_KEY_REFERENCE = re.compile(
    # Limit dotted references to configuration namespaces or key-like members.
    # A literal token can itself contain dot-separated components.
    r"(?i:settings|config|var|local|env|secrets)(?:\.[A-Za-z_]\w*)+"
    r"|(?:[A-Za-z_]\w*\.)+(?i:\w*(?:key|secret))"
    r"|[a-z][a-z0-9]*(?:-[a-z0-9]+)*-(?:secret|key)"  # named resource
    r"|\S+\.(?i:pem|key|p12|pfx|ppk|der|jks)"  # key file, optionally with a path
)
_FIELD_TYPES = {
    "password": "Password Field",
    "passwd": "Password Field",
    "passphrase": "Password Field",
    "apikey": "API Key Field",
    "xapikey": "API Key Field",
    "clientsecret": "Client Secret Field",
    "secretkey": "Secret Key Field",
    "signingsecret": "Signing Secret Field",
    "storagekey": "Storage Key Field",
    "accountkey": "Account Key Field",
    "privatekey": "Private Key Field",
    # Bare "token" is also used for individual words in LLM logprobs.
    "accesstoken": "Token Field",
    "refreshtoken": "Token Field",
    "authtoken": "Token Field",
    "xauthtoken": "Token Field",
    "sessiontoken": "Token Field",
    "authorization": "Authorization Credential",
    "proxyauthorization": "Authorization Credential",
}


def _literal(value: str) -> bool:
    text = value.strip()
    return bool(text and text.lower() not in _PLACEHOLDER_WORDS and not _PLACEHOLDER.fullmatch(text))


def _authorization_value(value: str) -> str:
    match = _AUTHORIZATION.fullmatch(value)
    if match is None or not _literal(match[2]):
        return ""
    scheme, token = match.groups()
    if scheme.lower() == "bearer":
        return token
    try:
        _, separator, password = base64.b64decode(token, validate=True).partition(b":")
    except ValueError:
        return ""
    return token if separator and password else ""


def _field_type(key: str) -> str | None:
    return _FIELD_TYPES.get(key.lower().replace("_", "").replace("-", ""))


def canonical_base64(value: str) -> bytes | None:
    """Check ambiguous key values and line endings for valid padding and unused bits."""
    standard = value.replace("-", "+").replace("_", "/")
    padding = -len(standard) % 4
    if padding and standard.endswith("="):
        return None
    padded = standard + "=" * padding
    try:
        data = base64.b64decode(padded, validate=True)
    except ValueError:
        return None
    return data if base64.b64encode(data).decode() == padded else None


def _credential_value(kind: str, value: str) -> str:
    if kind == "Authorization Credential":
        return _authorization_value(value)
    if kind in {"Secret Key Field", "Signing Secret Field", "Private Key Field"}:
        if _KEY_REFERENCE.fullmatch(value.strip()):
            return ""
    # Storage and account keys can also be object paths or identifiers.
    if kind in {"Storage Key Field", "Account Key Field"}:
        if len(value) < 32 or re.fullmatch(r"[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}", value, re.I):
            return ""
        if canonical_base64(value) is None:
            return ""
    if kind == "Private Key Field" and value.startswith(("~/", "./", "../", "/")) and canonical_base64(value) is None:
        return ""
    return value if _literal(value) else ""


def _string(token: str) -> str:
    try:
        return json.loads(token) if "\\" in token else token[1:-1]
    except ValueError:
        # A malformed payload can still contain other complete field pairs.
        return ""


def _embedded_json(value: str) -> str | None:
    """Inspect one layer within the outer JSON budget. Only ID exceptions use the smaller cap."""
    prefix = _DOC_RESULT.match(value)
    inner = value[prefix.end() :] if prefix else value
    if not inner.lstrip().startswith(("{", "[")):
        return None
    try:
        json.loads(inner, parse_constant=_reject_constant)
    except (ValueError, RecursionError):
        return None
    return inner


def _json_credentials(text: str, *, embedded: bool = False) -> list[SecretHit]:
    hits: list[SecretHit] = []
    previous: re.Match[str] | None = None
    line = 1
    for token in _JSON_STRING.finditer(text):
        if previous is not None:
            between = text[previous.end() : token.start()]
            line += between.count("\n")
            if between.strip() == ":" and (kind := _field_type(_string(previous[0]))):
                if value := _credential_value(kind, _string(token[0])):
                    hits.append((kind, line, value))
        else:
            line += text.count("\n", 0, token.start())
        # An embedded credential field needs escaped quotes in the outer string.
        if not embedded and "\\" in token[0] and not _KEY_SUFFIX.match(text, token.end()):
            inner = _embedded_json(_string(token[0]))
            if inner and _has_context_hint(inner):
                hits.extend((kind, line, value) for kind, _, value in _json_credentials(inner, embedded=True))
        previous = token
    return hits


def _text_credentials(text: str) -> list[SecretHit]:
    hits: list[SecretHit] = []
    line = 1
    previous_start = 0
    for field in _ASSIGNMENT.finditer(text):
        line += text.count("\n", previous_start, field.start())
        previous_start = field.start()
        kind = _field_type(field[1])
        if not kind:
            continue
        value = field[2].strip()
        if value[0] in ('"', "'") and value[0] == value[-1]:
            value = value[1:-1]
        elif kind != "Authorization Credential" and not re.fullmatch(r"[\w./+!=:$@%~^*?\[\]{}<>-]+", value):
            continue
        if value := _credential_value(kind, value):
            hits.append((kind, line, value))
    return hits


def _identifier_counts(document: object) -> Counter[str]:
    """Only known metadata fields in the supported tool envelopes are eligible."""
    if not isinstance(document, dict) or document.get("jsonrpc") != "2.0" or document.get("method") != "tools/call":
        return Counter()
    params = document.get("params")
    if not isinstance(params, dict) or not isinstance(tool := params.get("name"), str) or not tool:
        return Counter()
    arguments = params.get("arguments", {})
    if not isinstance(arguments, dict):
        return Counter()
    values = [document.get("id")]
    if tool == "update_doc":
        values.append(arguments.get("documentId"))
        if isinstance(control := arguments.get("writeControl"), dict):
            values.append(control.get("requiredRevisionId"))
    elif tool == "get_thread":
        values.append(arguments.get("threadId"))
    return Counter(value for value in values if isinstance(value, str) and value)


def _has_context_hint(text: str) -> bool:
    if ":" not in text and "=" not in text:
        return False
    # Overlap adjacent chunks so a field name split between chunks is still found.
    overlap = max(map(len, _CONTEXT_HINTS)) - 1
    for begin in range(0, len(text), _HINT_CHUNK_CHARS):
        sample = text[begin : begin + _HINT_CHUNK_CHARS + overlap].lower()
        if any(hint in sample for hint in _CONTEXT_HINTS):
            return True
    return False


def _reject_constant(value: str) -> None:
    raise ValueError(value)


def refine_hits(text: str, hits: list[SecretHit]) -> tuple[list[SecretHit], list[SecretHit], bool]:
    """Keep scanner hits unless all occurrences are known identifier fields."""
    context_hint = _has_context_hint(text)
    # Plugin hits need JSON-safe masking even when no credential field is present.
    if not context_hint and not hits:
        return hits, [], False
    if not text.lstrip().startswith(("{", "[")):
        return hits, _text_credentials(text) if context_hint else [], False
    if len(text) > _MAX_JSON_CHARS:
        return hits, [], False

    duplicate_keys = False

    def collect_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
        nonlocal duplicate_keys
        obj = dict(pairs)
        duplicate_keys |= len(obj) != len(pairs)
        return obj

    context_hits = _json_credentials(text) if context_hint else []
    if not hits:
        # No plugin matches to filter or redact. Field masking uses the same token stream.
        return hits, context_hits, bool(context_hits)
    try:
        document = json.loads(text, object_pairs_hook=collect_object, parse_constant=_reject_constant)
    except (ValueError, RecursionError):
        # Never grant identifier exceptions on malformed input.
        return hits, context_hits, bool(context_hits)
    rpc_hint = '"jsonrpc"' in text and any(kind in _ENTROPY_TYPES for kind, _, _ in hits)
    identifiers = _identifier_counts(document) if rpc_hint and not duplicate_keys else Counter()
    if not identifiers:
        return hits, context_hits, True

    possible = {value for kind, _, value in hits if kind in _ENTROPY_TYPES and value in identifiers}
    # An escaped copy can appear elsewhere even when all literal copies were accounted for.
    escaped = (
        [_string(token[0]) for token in _JSON_STRING.finditer(text) if "\\" in token[0]]
        if possible and "\\" in text
        else []
    )
    excluded = {
        value
        for value in possible
        if text.count(value) == identifiers[value] and all(value not in token for token in escaped)
    }
    return [hit for hit in hits if hit[0] not in _ENTROPY_TYPES or hit[2] not in excluded], context_hits, True


def _unique_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("duplicate JSON key")
    return obj


def _document_revision_hits(text: str, result: object) -> set[str]:
    if not isinstance(result, dict) or not isinstance(result.get("replies"), list):
        return set()
    write = result.get("writeControl")
    value = write.get("requiredRevisionId") if isinstance(write, dict) else None
    if not isinstance(value, str) or not re.fullmatch(r"[0-9A-Za-z_-]+", value) or text.count(value) != 1:
        return set()

    start = text.index(value)
    end = start + len(value)
    if text[start - 2 : start] != r"\"" or text[end : end + 2] != r"\"":
        return set()

    # An escaped copy elsewhere in the decoded result could be a credential.
    pending = [result]
    occurrences = 0
    while pending:
        node = pending.pop()
        if isinstance(node, dict):
            pending.extend(node)
            pending.extend(node.values())
        elif isinstance(node, list):
            pending.extend(node)
        elif isinstance(node, str):
            occurrences += node.count(value)
            if occurrences > 1:
                return set()

    # The entropy plugin can include the escape adjoining a JSON quote.
    return {value, "\\" + value, value + "\\"} if occurrences == 1 else set()


def filter_document_revision(text: str, hits: list[SecretHit]) -> list[SecretHit]:
    """Ignore an entropy-only revision ID in a recognized document update result."""
    if not hits or len(text) > _MAX_TOOL_RESULT_CHARS:
        return hits
    if not _DOC_RESULT_ENVELOPE.match(text) or not any(kind in _ENTROPY_TYPES for kind, _, _ in hits):
        return hits

    try:
        envelope = json.loads(text, object_pairs_hook=_unique_object, parse_constant=_reject_constant)
        if envelope.keys() != {"body"}:
            return hits
        body = envelope["body"]
        prefix = _DOC_RESULT.match(body)
        if not prefix:
            return hits
        inner_text = body[prefix.end() :]
        result = json.loads(inner_text, object_pairs_hook=_unique_object, parse_constant=_reject_constant)
    except (ValueError, TypeError, RecursionError):
        return hits

    spellings = _document_revision_hits(text, result)
    return [hit for hit in hits if hit[0] not in _ENTROPY_TYPES or hit[2] not in spellings]


def _token_pattern(values: set[str]) -> re.Pattern[str] | None:
    """A plugin may report just a prefix (e.g. ghp). Mask the entire non-space token."""
    matches = "|".join(re.escape(v) for v in sorted(values, key=len, reverse=True) if v)
    # Start only at token boundaries to avoid quadratic retries on long strings.
    return re.compile(rf"(?<!\S)\S*(?:{matches})\S*") if matches else None


def redact_tokens(text: str, values: list[str], marker: str) -> str:
    pattern = _token_pattern(set(values))
    return pattern.sub(marker, text) if pattern else text


def redact_json(text: str, hits: list[SecretHit], context: list[SecretHit], marker: str) -> str:
    """Mask credential fields and individual detector tokens inside JSON strings."""
    contextual_values = {value for _, _, value in context}
    legacy_values = {value for _, _, value in hits}
    # Entropy plugins can include one or more quote escapes in the reported
    # spelling. Match the decoded token too, without changing alert decisions.
    legacy_values.update(value.strip("\\") for kind, _, value in hits if kind in _ENTROPY_TYPES)
    # Short context-only secrets must match the whole value. Otherwise a one-character
    # password would remove unrelated text and field names throughout the payload.
    legacy_pattern = _token_pattern(legacy_values)
    # A provider key copied into a log line still needs only token-level masking.
    contextual_fragments = {
        value
        for value in contextual_values
        if len(value) >= 8 and not (legacy_pattern and legacy_pattern.fullmatch(value))
    }
    context_pattern = re.compile("|".join(map(re.escape, contextual_fragments))) if contextual_fragments else None
    replacement = json.dumps(marker)

    def replace(token: re.Match[str], *, embedded: bool = False) -> str:
        raw = token[0]
        value = _string(raw)
        field = bool(contextual_values) and not _KEY_SUFFIX.match(token.string, token.end())
        if field and (value in contextual_values or _authorization_value(value) in contextual_values):
            return replacement

        if not embedded and "\\" in raw and (inner := _embedded_json(value)):
            # Preserve compact embedded JSON by masking each of its strings first.
            masked = _JSON_STRING.sub(lambda part: replace(part, embedded=True), inner)
            if masked != inner:
                return encode(value[: -len(inner)] + masked, raw)

        if field and context_pattern and context_pattern.search(value):
            return replacement
        if legacy_pattern:
            masked = legacy_pattern.sub(marker, value)
            if masked != value:
                return encode(masked, raw)
            # Some entropy hits include an escape adjacent to a quote.
            if "\\" in raw and legacy_pattern.search(raw[1:-1]):
                return replacement
        return raw

    def encode(value: str, raw: str) -> str:
        # A decoded escape can be an unpaired surrogate, even in valid JSON.
        encoded = json.dumps(value, ensure_ascii=raw.isascii())
        return encoded.encode("utf-8", "backslashreplace").decode("utf-8")

    return _JSON_STRING.sub(replace, text)


def redact_context_text(text: str, context: list[SecretHit], marker: str) -> str:
    if not context:
        return text
    values = sorted({value for _, _, value in context}, key=len, reverse=True)
    matches = "|".join(map(re.escape, values))
    return re.sub(rf"(?<!\w)(?:{matches})(?!\w)", marker, text)
