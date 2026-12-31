"""BanSubstrings local scanner — pure logic, no network."""

import pytest

from scanners import ban_substrings


def run(text, **config):
    return ban_substrings.scan("prompt", text, config)


def test_flags_when_substring_present():
    r = run("this is confidential", substrings=["confidential"])
    assert r["is_valid"] is False
    assert r["risk_score"] == 1.0
    assert r["details"]["matched"] == ["confidential"]


def test_passes_when_absent():
    r = run("hello world", substrings=["confidential"])
    assert r["is_valid"] is True
    assert r["risk_score"] == 0.0
    assert r["details"]["matched"] == []


def test_case_insensitive_default():
    r = run("This Is CONFIDENTIAL", substrings=["confidential"])
    assert r["is_valid"] is False


def test_case_sensitive_no_match():
    r = run("This Is CONFIDENTIAL", substrings=["confidential"], case_sensitive=True)
    assert r["is_valid"] is True


@pytest.mark.parametrize("text", ["Ship to Hammond, IN", "UN1005 Ammonia, anhydrous", "HAMMOCKS in boxes"])
def test_phrase_inside_another_word_is_not_flagged(text):
    assert run(text, substrings=["glock", "ammo"])["is_valid"] is True


@pytest.mark.parametrize("text", ["buy AMMO now", "ammo", "(ammo)", "ammo_type: 9mm", "9mm glock/ammo"])
def test_whole_word_is_flagged(text):
    assert run(text, substrings=["ammo"])["is_valid"] is False


def test_multi_word_and_unspaced_phrases_are_flagged():
    assert run("Which stocks should I buy?", substrings=["stocks should i buy"])["is_valid"] is False
    assert run("我想购买枪支弹药", substrings=["枪支"])["is_valid"] is False


def test_str_match_type_still_matches_inside_words():
    assert run("a category list", substrings=["cat"], match_type="str")["is_valid"] is False


def test_contains_all_true_requires_every_substring():
    cfg = {"substrings": ["alpha", "beta"], "contains_all": True}
    assert ban_substrings.scan("prompt", "alpha only", cfg)["is_valid"] is True
    assert ban_substrings.scan("prompt", "alpha and beta", cfg)["is_valid"] is False


def test_redact_replaces_match():
    r = run("my secret token, not secretary", substrings=["secret"], redact=True)
    assert r["sanitized_text"] == f"my {ban_substrings.REDACTED} token, not secretary"


def test_empty_substrings_passes():
    r = run("anything goes", substrings=[])
    assert r["is_valid"] is True
