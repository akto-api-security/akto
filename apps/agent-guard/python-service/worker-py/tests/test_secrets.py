"""Secrets local scanner — exercises detect-secrets (real library)."""

import base64
import json

import pytest

from scanners import secrets
from scanners.secret_context import filter_document_revision


def run(text):
    return secrets.scan("prompt", text, {})


def _encoded(text):
    return base64.b64encode(text.encode()).decode()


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


# Hex entropy still applies to opaque values outside known identifier fields.
_OPAQUE_ID = "6d3af0bdb7e5528f0cf1e92846d7643ebd70918fa3e02469cb8cd5071f2ea36d"


@pytest.mark.parametrize(
    "value, detector",
    [
        ("AKIAIOSFODNN7EXAMPLE", "AWS Access Key"),
        (_OPAQUE_ID, "Hex High Entropy String"),
    ],
)
def test_secret_detection_reports_detector(value, detector):
    result = run(f'value = "{value}"')
    assert not result["is_valid"]
    assert detector in result["details"]["reason"]
    assert value not in result["details"]["reason"]
    assert value not in result["sanitized_text"]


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
    assert "Hex High Entropy String" in result["details"]["types"]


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
    assert "Hex High Entropy String" in result["details"]["types"]
    assert _OPAQUE_ID not in result["sanitized_text"]


def test_escaped_identifier_copy_outside_known_field_keeps_the_entropy_alert():
    plain = json.dumps(_rpc("update_doc", {"documentId": _OPAQUE_ID}))[:-1]
    escaped = f"\\u{ord(_OPAQUE_ID[0]):04x}{_OPAQUE_ID[1:]}"
    text = plain + f', "notes": "{escaped}"}}'
    result = run(text)
    assert not result["is_valid"]
    assert "Hex High Entropy String" in result["details"]["types"]


def test_provider_detection_is_retained_in_identifier_field():
    key = "AKIAIOSFODNN7EXAMPLE"
    result = run(json.dumps(_rpc("update_doc", {"documentId": key})))
    assert "AWS Access Key" in result["details"]["types"]
    assert key not in result["sanitized_text"]


def test_duplicate_json_keys_disable_identifier_exception():
    text = json.dumps(_rpc("update_doc", {"documentId": _OPAQUE_ID}))[:-1] + ', "id": 2}'
    result = run(text)
    assert "Hex High Entropy String" in result["details"]["types"]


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


def _revision_hits(text):
    # Feed a detector hit directly to test the exception independently of
    # whether the installed plugin includes escaped JSON quotes in a match.
    return filter_document_revision(text, [("Hex High Entropy String", 1, _OPAQUE_ID)])


def test_embedded_document_result_revision_is_ignored():
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}}
    text = _embedded_document_result(result)
    assert not _revision_hits(text)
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
    assert _revision_hits(_embedded_document_result(result))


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
    assert _revision_hits(json.dumps(wrapper))


def test_oversized_embedded_document_result_keeps_entropy_alert():
    result = {"replies": [{}], "writeControl": {"requiredRevisionId": _OPAQUE_ID}, "other": "x" * 8192}
    assert _revision_hits(_embedded_document_result(result))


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
    assert set(result["details"]["types"]) == {"Password Field", "Hex High Entropy String"}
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
def test_encoded_key_next_to_escaped_quotes_masks_only_the_token(slashes):
    key = _encoded("AKIAIOSFODNN7EXAMPLE")
    quote = "\\" * slashes + '"'
    text = json.dumps({"body": f"before\n{quote}{key}{quote}\nafter"})
    result = run(text)
    assert "AWS Access Key" in result["details"]["types"]
    assert result["sanitized_text"] == text.replace(key, secrets.REDACT_MASK)


_PUBLIC_DATA = json.dumps({"name": "Alex", "data": [1, 2, 3], "message": "Summary of Q3 results and product planning."})


@pytest.mark.parametrize(
    "value",
    [
        _encoded(_PUBLIC_DATA),
        base64.b64encode(bytes(range(256))).decode(),
        "gD1kVTs3n8MhQL9ycbJr4ZP5mN02uvUwXEKCeBiHSlO6oI7xfaqGzRFY",
    ],
)
def test_base64_alone_is_not_a_secret(value):
    text = json.dumps({"body": json.dumps({"data": value})})
    result = run(text)
    assert result["is_valid"]
    assert result["risk_score"] == 0
    assert result["sanitized_text"] == text
    assert result["details"]["secrets"] == []


@pytest.mark.parametrize(
    ("content", "detector"),
    [
        ("AKIAIOSFODNN7EXAMPLE", "AWS Access Key"),
        ("passwd=x", "Password Field"),
        ('{"api_key":"Blue7!"}', "API Key Field"),
        ("Report\n" + _PUBLIC_DATA + "\nAuthorization: Bearer Blue7!", "Authorization Credential"),
    ],
)
def test_decoded_secrets_report_outer_line_and_mask_only_the_encoded_token(content, detector):
    encoded = _encoded(content)
    text = json.dumps({"keep": "hello", "data": encoded}, indent=2)
    result = run(text)
    assert not result["is_valid"]
    assert result["details"]["types"] == [detector]
    assert result["details"]["secrets"] == [{"type": detector, "line": 3}]
    assert result["sanitized_text"] == text.replace(encoded, secrets.REDACT_MASK)
    assert encoded not in str(result)
    assert content not in str(result)


def test_urlsafe_unpadded_base64_in_prose():
    encoded = base64.urlsafe_b64encode(b'password="??>!!"').decode().rstrip("=")
    assert "_" in encoded or "-" in encoded
    result = run(f"check {encoded} please")
    assert result["details"]["types"] == ["Password Field"]
    assert result["sanitized_text"] == "check ****** please"


def test_base64_in_embedded_json_keeps_unrelated_content():
    safe = _encoded(_PUBLIC_DATA)
    secret = _encoded('{"password":"Blue7!"}')
    text = json.dumps({"body": json.dumps({"file": safe, "other": secret})})
    result = run(text)
    assert result["details"]["types"] == ["Password Field"]
    assert result["sanitized_text"] == text.replace(secret, secrets.REDACT_MASK)


def test_explicit_credentials_still_flag_even_when_base64_decodes_to_clean_text():
    value = _encoded(_PUBLIC_DATA)
    result = run(json.dumps({"access_token": value, "note": "keep"}))
    assert result["details"]["types"] == ["Token Field"]
    assert value not in result["sanitized_text"]


def test_base64_and_plaintext_findings_keep_their_own_lines_and_unrelated_data():
    secret = _encoded('{"password":"Blue7!","api_key":"Z4!2"}')
    clean = _encoded(_PUBLIC_DATA)
    text = f"photo={clean}\nblob={secret}\nexport AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE\ncopy={secret}"
    result = run(text)
    assert result["sanitized_text"] == text.replace(secret, secrets.REDACT_MASK).replace(
        "AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE", secrets.REDACT_MASK
    )
    assert sorted((item["line"], item["type"]) for item in result["details"]["secrets"]) == [
        (2, "API Key Field"),
        (2, "Password Field"),
        (3, "AWS Access Key"),
        (4, "API Key Field"),
        (4, "Password Field"),
    ]


def test_malformed_or_oversized_base64_does_not_hide_other_findings(monkeypatch):
    secret = _encoded("password=Blue7!").rstrip("=")
    monkeypatch.setattr(secrets, "_MAX_ENCODED_CHARS", len(secret))
    text = f"invalid=YWJjZGVmZ2g===\nlarge={_encoded(_PUBLIC_DATA)}\n{secret}"
    result = run(text)
    assert result["details"]["secrets"] == [{"type": "Password Field", "line": 3}]
    assert result["sanitized_text"] == text[: -len(secret)] + secrets.REDACT_MASK


@pytest.mark.parametrize("separator", ["\n", "\r\n", "\t"])
def test_encoded_secrets_after_escaped_whitespace_preserve_json(separator):
    token = _encoded('{"password":"Blue7!"}')
    text = json.dumps({"body": f"attached{separator}{token}\nend"})
    result = run(text)
    assert result["details"]["secrets"] == [{"type": "Password Field", "line": 1}]
    assert result["sanitized_text"] == text.replace(token, secrets.REDACT_MASK)


def test_base64_data_uri_and_neighbouring_text_are_preserved():
    token = _encoded("AKIAIOSFODNN7EXAMPLE")
    text = json.dumps({"data": f"data:text/plain;base64,{token}", "public": _encoded(_PUBLIC_DATA)})
    result = run(text)
    assert result["details"]["types"] == ["AWS Access Key"]
    assert result["sanitized_text"] == text.replace(token, secrets.REDACT_MASK)


@pytest.mark.parametrize(
    ("line", "detector"),
    [
        ("cloudant_pw=abbccddefghijkmnopqrstuv", "Cloudant Credentials"),
        ("softlayer_api_key=" + "o8r4k62c" * 8, "SoftLayer Credentials"),
        ("IAM_KEY=" + "Ab5_Wd28gfp" * 4, "IBM Cloud IAM Key"),
        ("secret_access_key=" + "7acdba5432dc" * 4, "IBM COS HMAC Credentials"),
        ("https://api.softlayer.com/soap/v3/" + "o8r4k62c" * 8, "SoftLayer Credentials"),
    ],
)
def test_keyword_and_url_detectors_still_run_on_plain_and_encoded_lines(line, detector):
    assert detector in run(line)["details"]["types"]
    assert detector in run(_encoded(line))["details"]["types"]


def test_allowlist_is_contextual_even_on_repeated_lines():
    key = "AKIAIOSFODNN7EXAMPLE"
    first = f"# pragma: allowlist nextline secret\r\n{key}"
    assert run(first)["is_valid"]
    assert run(_encoded(first))["is_valid"]
    result = run(f"{first}\r\n{key}")
    assert result["details"]["secrets"] == [{"type": "AWS Access Key", "line": 3}]


@pytest.mark.parametrize("prefix", ["", "[build]\n", "# public config\n"])
def test_config_transformers_preserve_unquoted_hex_detection(prefix):
    assert run(prefix + "item=" + _OPAQUE_ID)["details"]["types"] == ["Hex High Entropy String"]


def test_many_encoded_values_share_detectors_without_temporary_files(monkeypatch):
    import tempfile

    def unexpected_file(*args, **kwargs):
        pytest.fail("Secrets scan wrote a temporary file")

    monkeypatch.setattr(tempfile, "NamedTemporaryFile", unexpected_file)
    detectors = secrets._detectors()
    inputs = [_encoded(f"public line number {i}") for i in range(31)] + [_encoded("password=Blue7!")]
    payload = json.dumps(inputs)
    result = run(payload)
    assert result["sanitized_text"] == payload.replace(inputs[-1], secrets.REDACT_MASK)
    assert secrets._detectors() is detectors


def test_duplicate_base64_tokens_scanned_once_and_cache_is_request_local(monkeypatch):
    token = _encoded("password=Blue7!")
    payload = json.dumps([token] * 50)
    calls = []
    collect_hits = secrets._collect_hits

    def count(text, **kwargs):
        calls.append(text)
        return collect_hits(text, **kwargs)

    monkeypatch.setattr(secrets, "_collect_hits", count)
    for _ in range(2):
        assert run(payload)["sanitized_text"] == payload.replace(token, secrets.REDACT_MASK)
    assert calls == [payload, "password=Blue7!"] * 2


@pytest.mark.parametrize(
    ("secret", "detector"),
    [
        ("AKIAIOSFODNN7EXAMPLE", "AWS Access Key"),
        ("AKC" + "0bCd5" * 5, "Artifactory Credentials"),
        ("-----BEGIN RSA PRIVATE KEY-----", "Private Key"),
        ("cloudant_pw=abbccddefghijkmnopqrstuv", "Cloudant Credentials"),
        ("password=Blue7!", "Password Field"),
    ],
)
def test_multiline_prefilter_finds_secrets_inside_encoded_logs(secret, detector):
    lines = [f"line {n} received" for n in range(100)]
    lines[53] = secret
    log = "\r\n".join(lines)
    assert run(log)["details"]["secrets"] == [{"type": detector, "line": 54}]
    result = run(_encoded(log))
    assert result["details"]["secrets"] == [{"type": detector, "line": 1}]
    assert result["sanitized_text"] == secrets.REDACT_MASK


@pytest.mark.parametrize("key", ["secret_key", "signingSecret", "storage-key", "ACCOUNT_KEY", "privateKey"])
def test_opaque_keys_in_named_fields_are_masked(key):
    value = base64.b64encode(bytes(range(64))).decode()
    text = json.dumps({key: value, "other": "keep"})
    for payload in [text, f"{key}={value}", _encoded(text)]:
        result = run(payload)
        assert not result["is_valid"]
        assert result["sanitized_text"] == (
            secrets.REDACT_MASK if payload == _encoded(text) else payload.replace(value, secrets.REDACT_MASK)
        )
    assert run(json.dumps({key: "${SECRET_KEY}"}))["is_valid"]


def test_nonsecret_key_names_and_storage_paths_are_preserved():
    text = json.dumps(
        {"storageKey": "reports/annual-summary.pdf", "account_key": "team-123", "public_key": _encoded(_PUBLIC_DATA)}
    )
    assert run(text)["is_valid"]


def test_decoded_cursor_ignores_hex_entropy_but_keeps_field_and_plaintext_checks():
    cursor = json.dumps({"id": _OPAQUE_ID, "page": 2})
    assert run(cursor)["details"]["types"] == ["Hex High Entropy String"]
    assert run(_encoded(cursor))["is_valid"]
    assert run(_encoded(json.dumps({"api_key": _OPAQUE_ID})))["details"]["types"] == ["API Key Field"]


@pytest.mark.parametrize("width", [64, 76])
@pytest.mark.parametrize("separator", ["\n", "\r\n", r"\n", r"\r\n"])
def test_wrapped_credential_is_one_finding_and_fully_masked(width, separator):
    token = _encoded("x" * (width * 3 // 4 - 9) + "\nAKIAIOSFODNN7EXAMPLE\n" + "y" * 85)
    wrapped = separator.join(token[i : i + width] for i in range(0, len(token), width))
    text = 'header\n"' + wrapped + '"\nend'
    result = run(text)
    assert result["details"]["secrets"] == [{"type": "AWS Access Key", "line": 2}]
    assert result["sanitized_text"] == 'header\n"******"\nend'


def test_wrapped_attachment_does_not_hide_next_credential():
    lines = [_encoded(f"{n:057}") for n in range(50)]
    value = _encoded("password=Blue7!")
    text = "\n".join([*lines, value])
    result = run(text)
    assert result["details"]["secrets"] == [{"type": "Password Field", "line": 51}]
    assert result["sanitized_text"] == text.replace(value, secrets.REDACT_MASK)


def test_many_unique_values_do_not_hide_later_credentials():
    value = _encoded("password=Blue7!")
    text = json.dumps([_encoded(f"public item {n}") for n in range(512)] + [value])
    result = run(text)
    assert result["sanitized_text"] == text.replace(value, secrets.REDACT_MASK)
    assert "base64_scan_incomplete" not in result["details"]


def test_base64_limit_is_visible_without_disclosing_data_or_skipping_plaintext(monkeypatch):
    monkeypatch.setattr(secrets, "_MAX_ENCODED_CHARS", 24)
    text = f"{_encoded('ordinary note')} {_encoded('password=Blue7!')}\npassword=Other7!"
    result = run(text)
    assert result["details"]["base64_scan_incomplete"] is True
    assert "Blue7!" not in str(result["details"])
    assert "Other7!" not in result["sanitized_text"]


@pytest.mark.parametrize("word", ["end", "message", "next", "done"])
def test_word_after_full_width_base64_cannot_hide_a_credential(word):
    token = _encoded("x" * 35 + "\nAKIAIOSFODNN7EXAMPLE\n")
    assert len(token) == 76
    assert run(f"{token}\n{word}")["sanitized_text"] == f"******\n{word}"


def test_paths_and_account_identifiers_are_not_opaque_keys():
    assert run(
        json.dumps(
            {
                "storageKey": "public/assets/reports/December2026/summary",
                "account_key": _UUID,
                "private_key": "~/.ssh/id_rsa",
            }
        )
    )["is_valid"]


def test_distinct_token_limit_is_visible_and_does_not_prevent_masking_copies(monkeypatch):
    monkeypatch.setattr(secrets, "_MAX_DECODED_SCANS", 1)
    value = _encoded("password=Blue7!")
    text = json.dumps([value, _encoded(_PUBLIC_DATA), value])
    result = run(text)
    assert result["details"]["base64_scan_incomplete"] is True
    assert result["sanitized_text"] == text.replace(value, secrets.REDACT_MASK)


def test_wrapped_urlsafe_utf8_character_spanning_rows():
    token = base64.urlsafe_b64encode(("x" * 56 + "🌍\npassword=Blue7!").encode()).decode().rstrip("=")
    text = json.dumps({"file": token[:76] + "\n" + token[76:]})
    assert json.loads(run(text)["sanitized_text"]) == {"file": secrets.REDACT_MASK}


@pytest.mark.parametrize(
    "text",
    [
        "secret_key = settings.SECRET_KEY",
        "secret_key = var.secret_key",
        "secretKey: my-app-secret",
        "private_key: id_rsa.pem",
        '{"private_key":"keys/deploy.pem"}',
        '{"signingSecret":"config.webhook.secret"}',
        "private_key = /run/secrets/deploy.key",
    ],
)
def test_key_references_do_not_trigger_field_alerts(text):
    for payload in (text, _encoded(text)):
        result = run(payload)
        assert result["is_valid"]
        assert result["sanitized_text"] == payload


def test_key_reference_exceptions_do_not_apply_to_existing_credentials():
    result = run('{"api_key":"settings.API_KEY","password":"my-app-secret"}')
    assert result["details"]["types"] == ["API Key Field", "Password Field"]
    assert json.loads(result["sanitized_text"]) == {"api_key": secrets.REDACT_MASK, "password": secrets.REDACT_MASK}


def test_key_reference_does_not_exempt_other_literals():
    text = json.dumps(
        {"private_key": "keys/deploy.pem", "secret_key": "Ab7.x9Y.Z21", "signing_secret": "whsec_a28Qp7K"}
    )
    result = run(text)
    assert result["details"]["types"] == ["Secret Key Field", "Signing Secret Field"]
    assert json.loads(result["sanitized_text"]) == {
        "private_key": "keys/deploy.pem",
        "secret_key": secrets.REDACT_MASK,
        "signing_secret": secrets.REDACT_MASK,
    }


@pytest.mark.parametrize("width", [64, 76])
@pytest.mark.parametrize("newline", ["\n", "\r\n"])
@pytest.mark.parametrize("split", [False, True])
def test_nested_json_and_indented_yaml_mask_every_wrapped_row(width, newline, split):
    prefix = "x" * (width * 3 // 4 - 9 if split else 3)
    token = _encoded(prefix + "\nAKIAIOSFODNN7EXAMPLE\n" + "y" * 85)
    rows = [token[i : i + width] for i in range(0, len(token), width)]

    def nested(value):
        return json.dumps({"body": json.dumps({"data": value, "other": "keep"})})

    def yaml(value):
        return f"file: |{newline}    {value}{newline}other: keep"

    for payload, expected, line in [
        (nested(newline.join(rows)), nested(secrets.REDACT_MASK), 1),
        (yaml((newline + "    ").join(rows)), yaml(secrets.REDACT_MASK), 2),
    ]:
        result = run(payload)
        assert result["details"]["secrets"] == [{"type": "AWS Access Key", "line": line}]
        assert result["sanitized_text"] == expected


def test_benign_wrapped_attachments_stay_intact_in_nested_json_and_yaml():
    token = _encoded(_PUBLIC_DATA)
    rows = [token[i : i + 76] for i in range(0, len(token), 76)]
    for text in (
        json.dumps({"body": json.dumps({"file": "\n".join(rows)})}),
        "file: |\n  " + "\n  ".join(rows),
    ):
        result = run(text)
        assert result["is_valid"]
        assert result["sanitized_text"] == text
