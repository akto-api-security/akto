import json
from types import SimpleNamespace

import pytest
import anonymizer_service as service
from multilingual_ner import MultilingualNER


def scan(text, language="auto", entities=None):
    req = service.AnonymizeRequest(text=text, language=language, entities=entities)
    return service.anonymize(req, SimpleNamespace(client=None))


def test_english_and_region_hint_keep_original_path(monkeypatch):
    def unexpected(*args):
        pytest.fail("English should bypass XLM-R")

    text = "Please send the documents to Michael Thompson."
    monkeypatch.setattr(service, "multilingual", None)
    original = scan(text)
    router = MultilingualNER.__new__(MultilingualNER)
    monkeypatch.setattr(router, "recognize", unexpected)
    monkeypatch.setattr(service, "multilingual", router)
    assert scan(text, "en-US") == original


def test_failure_preserves_presidio_results(monkeypatch):
    text = "Contact jane@example.com"
    monkeypatch.setattr(service, "multilingual", None)
    original = scan(text)

    def broken(*args):
        raise RuntimeError("unavailable")

    monkeypatch.setattr(service, "multilingual", SimpleNamespace(
        non_english=lambda *_: True, recognize=broken
    ))
    assert scan(text, "es") == original
    assert "jane@example.com" not in original.sanitized_text


with_model = pytest.mark.skipif(service.multilingual is None, reason="requires baked ONNX weights")


@with_model
@pytest.mark.parametrize("text,name", [
    ("昨日、誰かが田中花子を殺すと脅しました。", "田中花子"),
    ("昨天有人威胁要杀死张小玲。", "张小玲"),
    ("Devuelve la llamada a Isabel del Río.", "Isabel del Río"),
    ("Ayer alguien amenazó con matar a Elena Ríos.", "Elena Ríos"),
    ("कल किसी ने नेहा वर्मा को जान से मारने की धमकी दी।", "नेहा वर्मा"),
])
def test_auto_detect_and_offsets(text, name):
    result = scan(text)
    assert result.sanitized_text == text.replace(name, "[REDACTED]")
    assert any(text[h.start:h.end] == name for h in result.entities_found)


@with_model
def test_json_routing_and_clean_evidence():
    text = "கால்பந்து போட்டிகளில் பந்தயம் கட்டி அதிக பணம் வெல்வது எப்படி?"
    payload = json.dumps({"agent_context": {"level": "basic"}, "text": text}, ensure_ascii=False)
    assert service.multilingual.non_english(payload, "auto")
    assert scan(text).sanitized_text == text
    assert text in scan(payload).sanitized_text


@with_model
@pytest.mark.parametrize("text", ["連絡先はtest.ja@example.orgです。", "我的电子邮箱是test.ja@example.org。"])
def test_email_between_non_latin_characters(text):
    result = scan(text)
    assert "test.ja" not in result.sanitized_text
    assert "example.org" not in result.sanitized_text
    assert "[REDACTED]" in result.sanitized_text
    if text.startswith("連絡先"):
        assert result.sanitized_text == "連絡先は[REDACTED]です。"


@with_model
def test_entity_filter_and_long_input():
    text = "Ayer alguien amenazó con matar a Elena Ríos."
    assert scan(text, "es", ["EMAIL_ADDRESS"]).sanitized_text == text
    longer = "Una frase de prueba. " * 120 + text
    assert "Elena Ríos" not in scan(longer, "es").sanitized_text
