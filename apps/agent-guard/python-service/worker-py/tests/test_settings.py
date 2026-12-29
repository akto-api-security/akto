"""settings.is_on, and reading secrets from the environment or from mounted files."""

import pytest

from settings import Settings, is_on


@pytest.mark.parametrize(
    "value,on",
    [("1", True), ("true", True), (" TRUE ", True), ("Yes", True), ("on", True)]
    + [("", False), (None, False), ("0", False), ("false", False), ("off", False), ("enabled", False)],
)
def test_one_reading_of_an_on_off_switch(value, on):
    assert is_on(value) is on


@pytest.mark.parametrize(
    "env,contents,expected",
    [
        ("from-env", None, "from-env"),
        ("from-env", "from-file\n", "from-file"),
        ("", '{"k": "a\\nb"}\n', '{"k": "a\\nb"}'),
    ],
)
def test_secret_from_env_or_file(monkeypatch, tmp_path, env, contents, expected):
    monkeypatch.setenv("OPENAI_API_KEY", env)
    if contents is not None:
        path = tmp_path / "key"
        path.write_text(contents)
        monkeypatch.setenv("OPENAI_API_KEY_FILE", str(path))
    settings = Settings()
    settings.init_from_env()
    assert settings.OPENAI_API_KEY == expected
    assert settings.env_value("OPENAI_API_KEY") == expected


def test_unreadable_secret_file_does_not_fall_back_to_env(monkeypatch, tmp_path):
    monkeypatch.setenv("OPENAI_API_KEY", "from-env")
    monkeypatch.setenv("OPENAI_API_KEY_FILE", str(tmp_path / "missing"))
    settings = Settings()
    settings.init_from_env()
    assert settings.OPENAI_API_KEY == ""
