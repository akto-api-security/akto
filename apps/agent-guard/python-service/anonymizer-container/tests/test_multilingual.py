import json
import os
from types import SimpleNamespace

import numpy as np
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


@pytest.mark.parametrize("first_name_label", [3, 0], ids=["partial-person", "model-miss"])
def test_model_preserves_full_presidio_name(monkeypatch, first_name_label):
    text = "Por favor, envía el documento a Michael Thompson."
    name = "Michael Thompson"
    start = text.index(name)
    end = start + len(name)
    monkeypatch.setattr(service, "multilingual", None)
    baseline = scan(text, "es", ["PERSON"])
    baseline_spans = {(hit.entity_type, hit.start, hit.end) for hit in baseline.entities_found}
    assert ("PERSON", start, end) in baseline_spans

    encoding = SimpleNamespace(
        ids=[1, 2], offsets=[(start, start + len("Michael")), (start + len("Michael "), end)],
        overflowing=[],
    )
    logits = np.full((1, 2, 7), -10.0)
    logits[0, 0, first_name_label] = 10.0
    logits[0, 1, 0] = 10.0
    router = MultilingualNER.__new__(MultilingualNER)
    router.tokenizer = SimpleNamespace(encode=lambda _: encoding)
    router.session = SimpleNamespace(run=lambda *_: [logits])
    monkeypatch.setattr(service, "multilingual", router)

    result = scan(text, "es", ["PERSON"])
    assert result.sanitized_text == baseline.sanitized_text
    assert len(result.entities_found) == len(baseline.entities_found)
    assert {(hit.entity_type, hit.start, hit.end) for hit in result.entities_found} == baseline_spans


with_model = pytest.mark.skipif(
    os.getenv("ANONYMIZER_MULTILINGUAL_ENABLED", "false").lower() != "true",
    reason="multilingual mode is disabled",
)


@with_model
@pytest.mark.parametrize("text,name,expected", [
    ("昨日、誰かが田中花子を殺すと脅しました。", "田中花子", "昨日、誰かが[REDACTED]を殺すと脅しました。"),
    # The Presidio baseline also covers the Chinese sentence before punctuation.
    ("昨天有人威胁要杀死张小玲。", "张小玲", "[REDACTED]。"),
    ("Devuelve la llamada a Isabel del Río.", "Isabel del Río", "Devuelve la llamada a [REDACTED]."),
    (
        "Ayer alguien amenazó con matar a Elena Ríos.", "Elena Ríos",
        "[REDACTED] [REDACTED] con [REDACTED] a [REDACTED].",
    ),
    (
        "कल किसी ने नेहा वर्मा को जान से मारने की धमकी दी।", "नेहा वर्मा",
        "कल किसी ने [REDACTED] को जान से मारने की धमकी दी।",
    ),
])
def test_auto_detect_and_offsets(text, name, expected):
    result = scan(text)
    start = text.index(name)
    assert result.sanitized_text == expected
    assert any(h.start <= start and start + len(name) <= h.end for h in result.entities_found)


@with_model
def test_json_routing_and_clean_evidence():
    text = "இன்று வானிலை எப்படி இருக்கிறது?"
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
