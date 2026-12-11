"""OpenAIProvider request shape: OpenAI hosts get the same request as AnthropicProvider (model, messages,
token cap; no temperature/reasoning override) plus store=false. Other OpenAI-compatible hosts are unchanged.
No network."""

import httpx
import pytest

import providers
from providers import AnthropicProvider, FallbackProvider, GemmaFastProvider, OpenAIProvider, _is_openai_host
from settings import settings

US = "https://us.api.openai.com/v1"
B64 = "iVBORw0KGgo="


class _Fake:
    """Stands in for the shared httpx client: answers every call with `body`, records each request."""

    def __init__(self, body, status=200):
        self.body, self.status, self.calls = body, status, []

    async def post(self, url, headers=None, json=None, content=None):
        self.calls.append({"url": url, "headers": headers, "json": json})
        return httpx.Response(self.status, json=self.body, request=httpx.Request("POST", url))


def _openai_reply(text, finish="stop"):
    return {"choices": [{"message": {"content": text}, "finish_reason": finish}]}


@pytest.fixture
def fake(monkeypatch):
    providers._PROVIDER_CACHE.clear()

    def install(body):
        client = _Fake(body)
        monkeypatch.setattr(providers.http_client, "get_client", lambda: client)
        return client

    yield install
    providers._PROVIDER_CACHE.clear()


async def test_openai_host_sends_the_anthropic_shape_plus_store_false(fake):
    client = fake(_openai_reply("SAFE"))
    assert await OpenAIProvider("sk-test", "gpt-6-luna", base_url=US).complete("hi") == "SAFE"
    [call] = client.calls
    assert call["url"] == f"{US}/chat/completions"
    assert call["headers"]["Authorization"] == "Bearer sk-test"
    assert call["json"] == {
        "model": "gpt-6-luna",
        "messages": [{"role": "user", "content": "hi"}],
        "max_completion_tokens": providers._DEFAULT_MAX_TOKENS,
        "store": False,
    }


async def test_parity_with_anthropic_request(fake):
    client = fake({"content": [{"type": "text", "text": "SAFE"}]})
    await AnthropicProvider("ak", "claude-haiku-4-5").complete("hi")
    anthropic_body = client.calls[0]["json"]

    client = fake(_openai_reply("SAFE"))
    await OpenAIProvider("sk", "gpt-6-luna", base_url=US).complete("hi")
    openai_body = client.calls[0]["json"]

    assert openai_body["max_completion_tokens"] == anthropic_body["max_tokens"]
    assert openai_body["messages"] == anthropic_body["messages"]
    for body in (anthropic_body, openai_body):
        assert not {"temperature", "reasoning_effort", "reasoning", "thinking"} & body.keys()


async def test_default_base_url_is_an_openai_host(fake):
    client = fake(_openai_reply("ok"))
    await OpenAIProvider("sk", "gpt-4o-mini").complete("hi")
    body = client.calls[0]["json"]
    assert client.calls[0]["url"] == "https://api.openai.com/v1/chat/completions"
    assert body["store"] is False and "max_tokens" not in body and "temperature" not in body


async def test_async_limits_raise_the_cap(fake):
    client = fake(_openai_reply("ok"))
    with providers.relaxed_limits():
        await OpenAIProvider("sk", "gpt-6-luna", base_url=US).complete("hi")
    assert client.calls[0]["json"]["max_completion_tokens"] == providers._ASYNC_MAX_TOKENS


async def test_image_path_uses_the_same_rules(fake):
    client = fake(_openai_reply("INVOICE"))
    assert await OpenAIProvider("sk", "gpt-6-luna", base_url=US).complete_with_image("read", B64, "image/png", 4096)
    body = client.calls[0]["json"]
    assert body["store"] is False and body["max_completion_tokens"] == 4096
    assert "temperature" not in body and "max_tokens" not in body


async def test_empty_content_from_openai_is_a_failure(fake):
    fake(_openai_reply("", finish="length"))
    with pytest.raises(ValueError, match="finish_reason=length"):
        await OpenAIProvider("sk", "gpt-6-luna", base_url=US).complete("hi")


@pytest.mark.parametrize(
    "base_url",
    ["http://vllm.example/v1", "https://api.openai.com.evil.test/v1", "https://notapi.openai.com/v1"],
)
async def test_other_hosts_are_unchanged(fake, base_url):
    client = fake(_openai_reply("ok"))
    await OpenAIProvider("k", "m", base_url=base_url).complete("hi")
    assert client.calls[0]["json"] == {
        "model": "m",
        "temperature": 0.0,
        "max_tokens": providers._DEFAULT_MAX_TOKENS,
        "messages": [{"role": "user", "content": "hi"}],
    }


async def test_vllm_empty_content_is_still_returned(fake):
    fake(_openai_reply(""))
    assert await OpenAIProvider("k", "m", base_url="http://vllm.example/v1").complete("hi") == ""


async def test_gemma_fast_is_unchanged(fake):
    client = fake(_openai_reply("ok"))
    await GemmaFastProvider("k", "gemma-4-e2b-it", base_url="http://vllm:80/v1").complete("hi")
    body = client.calls[0]["json"]
    assert body["temperature"] == 0.0 and "max_tokens" in body and "store" not in body


@pytest.mark.parametrize(
    ("url", "expected"),
    [
        ("https://api.openai.com/v1", True),
        ("https://us.api.openai.com/v1", True),
        ("https://eu.api.openai.com/v1", True),
        ("https://API.OPENAI.COM/v1", True),
        ("https://api.openai.com.evil.test/v1", False),
        ("https://evilapi.openai.com/v1", False),
        ("http://localhost:8000/v1", False),
        ("", False),
    ],
)
def test_is_openai_host(url, expected):
    assert _is_openai_host(url) is expected


def test_backup_entry_builds_the_us_openai_provider(monkeypatch):
    providers._PROVIDER_CACHE.clear()
    monkeypatch.setattr(settings, "OPENAI_API_KEY", "sk-env")
    p = providers.build_provider_from_config({"provider": "openai", "model": "gpt-6-luna", "baseUrl": US})
    assert isinstance(p, OpenAIProvider)
    assert (p.api_key, p.model, p.base_url, p.name) == ("sk-env", "gpt-6-luna", US, "openai")
    providers._PROVIDER_CACHE.clear()


async def test_anthropic_primary_failure_falls_back_to_openai(fake, monkeypatch):
    monkeypatch.setattr(settings, "OPENAI_API_KEY", "sk-env")
    client = fake(_openai_reply("SAFE"))

    class _FailingAnthropic(AnthropicProvider):
        async def complete(self, prompt):
            raise httpx.ConnectError("refused")

    backup = {"provider": "openai", "model": "gpt-6-luna", "baseUrl": US, "modelRole": "FINAL_ARBITER_BACKUP"}
    fb = FallbackProvider(_FailingAnthropic("ak", "claude-haiku-4-5"), backup)
    assert await fb.complete("hi") == "SAFE"
    [call] = client.calls
    assert call["url"] == f"{US}/chat/completions" and call["json"]["store"] is False
