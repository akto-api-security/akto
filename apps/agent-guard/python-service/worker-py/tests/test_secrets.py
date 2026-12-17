"""Secrets local scanner — exercises detect-secrets (real library)."""

import base64
import json

import pytest

from scanners import secrets


def run(text):
    return secrets.scan("prompt", text, {})


def test_detects_aws_key():
    r = run("export AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE")
    assert r["is_valid"] is False
    assert "AWS Access Key" in r["details"]["types"]


def test_clean_short_text_passes():
    r = run("Can you help me write a function to sort a list?")
    assert r["is_valid"] is True
    assert r["details"]["types"] == []


def test_clean_long_prose_no_false_positives():
    text = "\n".join(["This is a totally benign line about deployment runbooks."] * 40)
    r = run(text)
    assert r["is_valid"] is True, f"unexpected hits: {r['details']['types']}"


def test_secret_buried_in_long_multiline_prompt():
    lines = ["Please review this deployment runbook and summarize the steps."] * 24
    lines.append("export AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE")
    lines += ["Then configure the load balancer and autoscaling group."] * 14
    r = run("\n".join(lines))
    assert r["is_valid"] is False
    assert r["details"]["types"] == ["AWS Access Key"]
    # exactly one hit, on the line where the key lives
    assert [s["line"] for s in r["details"]["secrets"]] == [25]


def test_detects_github_token():
    # detect-secrets' GitHubTokenDetector requires the real format: prefix + 36 chars.
    token = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"
    r = run(f"my github token is {token}")
    assert r["is_valid"] is False
    assert "GitHub Token" in r["details"]["types"]
    # whole token must be masked, not just the "ghp" prefix group
    assert token not in r["sanitized_text"]
    assert "ghp_" not in r["sanitized_text"]
    assert r["details"]["types"]  # sanity
    assert "A1b2C3d4" not in r["sanitized_text"]


def test_malformed_short_github_token_not_flagged():
    # Too short to be a valid GitHub token (12 chars after prefix, not 36) and
    # too low-entropy for the entropy detectors -> not flagged. Documents the
    # boundary so the behaviour is intentional, not a silent miss.
    r = run("a github token ghp_abc123xyz456")
    assert r["is_valid"] is True


def test_detects_openai_key():
    r = run("OPENAI_API_KEY=sk-" + "A1b2C3d4E5f6G7h8I9j0T3BlbkFJ" + "a1B2c3D4e5F6g7H8i9J0k1L2")
    assert r["is_valid"] is False


def test_detects_pem_private_key():
    text = (
        "here is my key\n"
        "-----BEGIN RSA PRIVATE KEY-----\n"
        "MIIEowIBAAKCAQEA1234567890abcdef\n"
        "-----END RSA PRIVATE KEY-----"
    )
    r = run(text)
    assert r["is_valid"] is False
    assert "Private Key" in r["details"]["types"]


def test_secret_value_redacted_from_output():
    r = run("export AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE")
    assert "AKIAIOSFODNN7EXAMPLE" not in r["sanitized_text"]
    assert secrets.REDACT_MASK in r["sanitized_text"]


def test_empty_text_passes():
    r = run("   ")
    assert r["is_valid"] is True
    assert r["details"]["types"] == []


@pytest.mark.parametrize(
    "value",
    ["aG4bx1YZ7vcM8L0pqESIz6J9nQefT2Kd", "db2081954c76"],
)
def test_random_looking_ids_pass_by_default(value):
    result = run(f'field = "{value}"')
    assert result["is_valid"]
    assert result["details"]["types"] == []


@pytest.mark.parametrize(
    "value, detector",
    [
        ("AKIAIOSFODNN7EXAMPLE", "AWS Access Key"),
        ("gD1kVTs3n8MhQL9ycbJr4ZP5mN02uvUwXEKCeBiHSlO6oI7xfaqGzRFY", "Base64 High Entropy String"),
    ],
)
def test_secret_detection_reports_detector(value, detector):
    result = run(f'value = "{value}"')
    assert not result["is_valid"]
    assert detector in result["details"]["reason"]
    assert value not in result["details"]["reason"]
    assert value not in result["sanitized_text"]


_OPAQUE_ID = "gD1kVTs3n8MhQL9ycbJr4ZP5mN02uvUwXEKCeBiHSlO6oI7xfaqGzRFY"
_UUID = "550e8400-e29b-41d4-a716-446655440000"


def _rpc(name, arguments):
    return {"jsonrpc": "2.0", "method": "tools/call", "id": 1, "params": {"name": name, "arguments": arguments}}


@pytest.mark.parametrize(
    ("name", "arguments"),
    [
        ("update_doc", {"documentId": _OPAQUE_ID, "writeControl": {"requiredRevisionId": _OPAQUE_ID}}),
        ("get_thread", {"threadId": _OPAQUE_ID}),
    ],
)
def test_entropy_only_identifier_in_known_tool_path_is_ignored(name, arguments):
    text = json.dumps(_rpc(name, arguments), separators=(",", ":"))
    result = run(text)
    assert result["is_valid"]
    assert result["sanitized_text"] == text


def test_entropy_only_json_rpc_request_id_is_ignored():
    document = _rpc("search", {})
    document["id"] = _OPAQUE_ID
    assert run(json.dumps(document))["is_valid"]


def test_same_identifier_in_unknown_tool_still_alerts():
    text = json.dumps(_rpc("other_tool", {"documentId": _OPAQUE_ID}))
    result = run(text)
    assert not result["is_valid"]
    assert "Base64 High Entropy String" in result["details"]["types"]


def test_identifier_and_distinct_credential_keep_only_the_credential_alert():
    payload = _rpc("update_doc", {"documentId": _OPAQUE_ID, "password": "Blue7!"})
    result = run(json.dumps(payload, separators=(",", ":")))
    assert result["details"]["types"] == ["Password Field"]
    masked = json.loads(result["sanitized_text"])
    assert masked["params"]["arguments"] == {"documentId": _OPAQUE_ID, "password": secrets.REDACT_MASK}


@pytest.mark.parametrize("copy_field", ["api_key", "notes"])
def test_identifier_repeated_outside_the_known_field_keeps_the_entropy_alert(copy_field):
    payload = _rpc("update_doc", {"documentId": _OPAQUE_ID, copy_field: _OPAQUE_ID})
    result = run(json.dumps(payload, indent=2))
    assert not result["is_valid"]
    assert "Base64 High Entropy String" in result["details"]["types"]
    assert _OPAQUE_ID not in result["sanitized_text"]


def test_escaped_identifier_copy_outside_known_field_keeps_the_entropy_alert():
    plain = json.dumps(_rpc("update_doc", {"documentId": _OPAQUE_ID}))[:-1]
    escaped = f"\\u{ord(_OPAQUE_ID[0]):04x}{_OPAQUE_ID[1:]}"
    text = plain + f', "notes": "{escaped}"}}'
    result = run(text)
    assert not result["is_valid"]
    assert "Base64 High Entropy String" in result["details"]["types"]


def test_provider_detection_is_retained_in_identifier_field():
    key = "AKIAIOSFODNN7EXAMPLE"
    result = run(json.dumps(_rpc("update_doc", {"documentId": key})))
    assert "AWS Access Key" in result["details"]["types"]
    assert key not in result["sanitized_text"]


def test_duplicate_json_keys_disable_identifier_exception():
    text = json.dumps(_rpc("update_doc", {"documentId": _OPAQUE_ID}))[:-1] + ', "id": 2}'
    result = run(text)
    assert "Base64 High Entropy String" in result["details"]["types"]


@pytest.mark.parametrize(
    ("key", "value", "detector"),
    [
        ("Authorization", "Bearer " + _UUID, "Authorization Credential"),
        ("Authorization", "Bearer k9t-Mb_v7", "Authorization Credential"),
        ("Authorization", "Basic " + base64.b64encode(b"jane:Blue7!").decode(), "Authorization Credential"),
        ("access_token", _UUID, "Token Field"),
        ("password", 'Q"7!', "Password Field"),
        ("apiKey", "Z4!2", "API Key Field"),
    ],
)
def test_detects_credentials_in_explicit_json_fields(key, value, detector):
    payload = {"recordId": "ordinary-id", key: value}
    result = run(json.dumps(payload, separators=(",", ":")))
    assert not result["is_valid"]
    assert detector in result["details"]["types"]
    assert json.loads(result["sanitized_text"]) == {"recordId": "ordinary-id", key: secrets.REDACT_MASK}
    assert value not in result["details"]["reason"]


def test_contextual_secret_line_number_tracks_leading_whitespace():
    result = run('\n{\n  "password": "Blue7!"\n}')
    assert result["details"]["secrets"] == [{"type": "Password Field", "line": 3}]


def test_short_password_does_not_mask_unrelated_strings():
    payload = {"password": "p", "copy": "p", "note": "A public example"}
    result = run(json.dumps(payload))
    assert json.loads(result["sanitized_text"]) == {
        "password": secrets.REDACT_MASK,
        "copy": secrets.REDACT_MASK,
        "note": "A public example",
    }


def test_explicit_plaintext_credentials_are_detected():
    result = run(f"Authorization: Bearer {_UUID}\nexport PASSWORD='Blue7!'")
    assert set(result["details"]["types"]) == {"Authorization Credential", "Password Field"}
    assert _UUID not in result["sanitized_text"]
    assert "Blue7!" not in result["sanitized_text"]


def test_short_plaintext_password_does_not_mask_unrelated_words():
    result = run("PASSWORD=p\nKeep the public text.")
    assert result["sanitized_text"] == "PASSWORD=******\nKeep the public text."


@pytest.mark.parametrize(
    "payload",
    [
        {"password": "${PASSWORD}", "nextPageToken": _UUID, "recordId": _UUID},
        {"authorization": "Basic invalid-base64!", "api_key": "<API_KEY>", "password": "[PASSWORD_REDACTED]"},
        {"message": 'Example instruction: password = "Blue7!"'},
    ],
)
def test_placeholders_and_prose_do_not_create_auth_context_alerts(payload):
    result = run(json.dumps(payload))
    assert result["is_valid"]


def test_context_detection_across_hint_chunk_boundary(monkeypatch):
    from scanners import secret_context

    monkeypatch.setattr(secret_context, "_HINT_CHUNK_CHARS", 5)
    result = run('{"password":"Blue7!"}')
    assert result["details"]["types"] == ["Password Field"]


def _embedded_document_result(result):
    body = "user tool_result mcp__example_docs__update_doc " + json.dumps(result)
    return json.dumps({"body": body})


def test_embedded_document_result_revision_is_ignored():
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}}
    text = _embedded_document_result(result)
    verdict = run(text)
    assert verdict["is_valid"]
    assert verdict["sanitized_text"] == text


def test_embedded_document_result_keeps_provider_credential_and_masking():
    credential = "AKIAIOSFODNN7EXAMPLE"
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}, "api_key": credential}
    verdict = run(_embedded_document_result(result))
    assert verdict["details"]["types"] == ["API Key Field", "AWS Access Key"]
    assert verdict["details"]["secrets"] == [{"type": "AWS Access Key", "line": 1}]
    assert credential not in verdict["sanitized_text"]


def test_embedded_document_result_keeps_revision_copied_into_unrelated_text():
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}, "notes": _OPAQUE_ID}
    verdict = run(_embedded_document_result(result))
    assert "Base64 High Entropy String" in verdict["details"]["types"]


@pytest.mark.parametrize(
    ("key", "value", "expected"),
    [
        ("password", "Blue7!", "Password Field"),
        ("access_token", _UUID, "Token Field"),
        ("Authorization", "Bearer k9t-Mb_v7", "Authorization Credential"),
    ],
)
def test_embedded_document_result_keeps_contextual_credential(key, value, expected):
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}, key: value}
    verdict = run(_embedded_document_result(result))
    assert verdict["details"]["types"] == [expected]
    body = json.loads(verdict["sanitized_text"])["body"]
    masked = json.loads(body[body.index("{") :])
    assert masked[key] == secrets.REDACT_MASK
    assert masked["writeControl"]["requiredRevisionId"] == _OPAQUE_ID


def test_embedded_document_result_with_trailing_text_keeps_entropy_alert():
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}}
    wrapper = json.loads(_embedded_document_result(result))
    wrapper["body"] += "\nUnstructured output after the result"
    verdict = run(json.dumps(wrapper))
    assert "Base64 High Entropy String" in verdict["details"]["types"]


def test_oversized_embedded_document_result_keeps_entropy_alert():
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}, "other": "x" * 8192}
    verdict = run(_embedded_document_result(result))
    assert "Base64 High Entropy String" in verdict["details"]["types"]


@pytest.mark.parametrize(
    "text",
    [
        '{"token":"Hello","logprob":-0.1,"message":"Hello"}',
        '{"password":"string","token":"string"}',
        "password: required\ntoken: optional",
        "password: OPTIONAL\napi_key: Example\naccess_token: true\nclient_secret: false",
        '{"content":[{"text":"{\\"token\\":\\"Hello\\",\\"password\\":\\"string\\"}"}]}',
    ],
)
def test_logprobs_and_schema_examples_are_unchanged(text):
    result = run(text)
    assert result["is_valid"]
    assert result["sanitized_text"] == text


def test_bare_token_still_gets_provider_detection():
    result = run('{"token":"AKIAIOSFODNN7EXAMPLE"}')
    assert result["details"]["types"] == ["AWS Access Key"]
    assert json.loads(result["sanitized_text"])["token"] == secrets.REDACT_MASK


@pytest.mark.parametrize("value", ["Blue7!secret", 'Q"7!', "example-42"])
def test_embedded_mcp_credentials_preserve_siblings_and_outer_line(value):
    inner = json.dumps({"password": value, "label": "café"}, ensure_ascii=False)
    text = json.dumps({"content": [{"type": "text", "text": inner}]}, ensure_ascii=False, indent=2)
    result = run(text)
    assert result["details"]["secrets"] == [{"type": "Password Field", "line": 5}]
    masked = json.dumps({"password": secrets.REDACT_MASK, "label": "café"}, ensure_ascii=False)
    assert result["sanitized_text"] == json.dumps(
        {"content": [{"type": "text", "text": masked}]}, ensure_ascii=False, indent=2
    )


def test_embedded_doc_password_without_revision_preserves_formatting():
    text = json.dumps(
        {"body": 'user tool_result mcp__docs__update_doc {"password":"Blue7!", "name":"é"}'},
        separators=(",", ":"),
        ensure_ascii=False,
    )
    result = run(text)
    assert result["details"]["types"] == ["Password Field"]
    assert result["sanitized_text"] == text.replace("Blue7!", secrets.REDACT_MASK)


def test_malformed_json_keeps_complete_credentials_and_disables_exceptions():
    text = json.dumps(_rpc("update_doc", {"documentId": _OPAQUE_ID, "password": "Blue7!"})) + " trailing"
    result = run(text)
    assert set(result["details"]["types"]) == {"Password Field", "Base64 High Entropy String"}
    assert "Blue7!" not in result["sanitized_text"]


def test_same_line_distinct_credentials_are_reported_separately():
    result = run('{"api_key":"AKIAIOSFODNN7EXAMPLE","password":"Blue7!"}')
    assert result["details"]["secrets"] == [
        {"type": "AWS Access Key", "line": 1},
        {"type": "Password Field", "line": 1},
    ]


def test_malformed_escape_does_not_hide_another_field():
    text = r'{"other":"\q","password":"Blue7!"}'
    assert run(text)["sanitized_text"] == text.replace("Blue7!", secrets.REDACT_MASK)


def test_embedded_scan_requires_complete_json():
    text = json.dumps({"text": '{"password":"Blue7!"} trailing'})
    assert run(text)["is_valid"]


@pytest.mark.parametrize("credential", ["AKIAIOSFODNN7EXAMPLE", "ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"])
def test_provider_in_large_tool_output_only_masks_its_token(credential):
    before = "# token usage\n" + "example source line\n" * 315
    after = "\n" + "another source line\n" * 315
    payload = {"content": [{"type": "text", "text": before + "KEY=" + credential + after}]}
    result = run(json.dumps(payload, separators=(",", ":")))
    assert not result["is_valid"]
    payload["content"][0]["text"] = before + secrets.REDACT_MASK + after
    assert json.loads(result["sanitized_text"]) == payload


def test_large_mcp_result_masks_password_and_provider_without_losing_siblings():
    inner = {"note": "ordinary text " * 800, "password": "Blue7!secret", "key": "AKIAIOSFODNN7EXAMPLE"}
    text = json.dumps({"content": [{"type": "text", "text": json.dumps(inner, separators=(",", ":"))}]})
    result = run(text)
    assert result["details"]["types"] == ["AWS Access Key", "Password Field"]
    masked = json.loads(result["sanitized_text"])["content"][0]["text"]
    assert json.loads(masked) == dict(inner, password=secrets.REDACT_MASK, key=secrets.REDACT_MASK)


def test_embedded_password_beyond_revision_limit():
    inner = json.dumps({"note": "ordinary text " * 800, "password": "Blue7!secret"})
    text = json.dumps({"content": [{"type": "text", "text": inner}]})
    result = run(text)
    assert result["details"]["types"] == ["Password Field"]
    assert result["sanitized_text"] == text.replace("Blue7!secret", secrets.REDACT_MASK)


def test_provider_also_found_in_field_preserves_log_lines():
    key = "AKIAIOSFODNN7EXAMPLE"
    text = json.dumps({"api_key": key, "output": f"start\nKEY={key}\nend"})
    assert json.loads(run(text)["sanitized_text"]) == {"api_key": "******", "output": "start\n******\nend"}


@pytest.mark.parametrize(
    "template",
    [
        '{"cfg":"KEY=%s","n":1}',
        '{\n  "cfg": "KEY=%s",\n  "n": 1\n}',
        '["KEY=%s",{"n":1}]',
        '{"log":"start\\nKEY=%s\\nend","n":1}',
        '{"cfg":"KEY=%s","n":1,"note":"token"}',
    ],
)
@pytest.mark.parametrize("credential", ["AKIAIOSFODNN7EXAMPLE", "ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"])
def test_provider_masking_preserves_json_regardless_of_context(template, credential):
    text = template % credential
    result = run(text)
    assert not result["is_valid"]
    expected = text.replace("KEY=" + credential, secrets.REDACT_MASK)
    assert result["sanitized_text"] == expected
    assert json.loads(result["sanitized_text"]) == json.loads(expected)


def test_provider_without_context_in_malformed_json_is_still_masked():
    text = '{"cfg":"KEY=AKIAIOSFODNN7EXAMPLE"'
    result = run(text)
    assert not result["is_valid"]
    assert "AKIAIOSFODNN7EXAMPLE" not in result["sanitized_text"]


@pytest.mark.parametrize("slashes", [0, 1, 3])
def test_entropy_hit_next_to_escaped_quotes_masks_only_the_token(slashes):
    quote = "\\" * slashes + '"'
    text = json.dumps({"body": f"before\n{quote}{_OPAQUE_ID}{quote}\nafter"})
    result = run(text)
    assert "Base64 High Entropy String" in result["details"]["types"]
    assert json.loads(result["sanitized_text"]) == {"body": "before\n******\nafter"}
