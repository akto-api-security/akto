"""OpenAIProvider request shape: OpenAI hosts get the same request as the Anthropic backup (model, messages,
token cap, reasoning off; no temperature) plus store=false. Other OpenAI-compatible hosts are unchanged.
No network."""

import httpx
import pytest

import providers
from providers import AnthropicProvider, FallbackProvider, GemmaFastProvider, OpenAIProvider
from settings import settings
from token_usage import collect_usage

US = "https://us.api.openai.com/v1"
B64 = "iVBORw0KGgo="


class _Fake:
    """Stands in for the shared httpx client: answers every call with `body`, records each request."""

    def __init__(self, body, status=200):
        self.body, self.status, self.calls = body, status, []

    async def post(self, url, headers=None, json=None, content=None):
        self.calls.append({"url": url, "headers": headers, "json": json})
        return httpx.Response(self.status, json=self.body, request=httpx.Request("POST", url))


def _openai_reply(text):
    return {"choices": [{"message": {"content": text}, "finish_reason": "stop"}]}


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
        "reasoning_effort": "none",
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
    # Haiku 4.5 with no `thinking` field runs without thinking; OpenAI gets reasoning turned off.
    assert not {"temperature", "thinking"} & anthropic_body.keys()
    assert "temperature" not in openai_body and openai_body["reasoning_effort"] == "none"


@pytest.mark.parametrize(
    "model, thinking",
    [
        ("claude-haiku-5-5", {"type": "disabled"}),
        ("claude-sonnet-5", {"type": "disabled"}),
        ("claude-sonnet-5-5", {"type": "between_tools"}),
        ("claude-opus-5-5", None),
    ],
)
async def test_anthropic_turns_thinking_off_on_haiku_and_sonnet(fake, model, thinking):
    client = fake({"content": [{"type": "text", "text": "SAFE"}]})
    await AnthropicProvider("ak", model).complete("hi")
    assert client.calls[0]["json"].get("thinking") == thinking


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
    assert body["store"] is False and body["max_completion_tokens"] == 4096 and body["reasoning_effort"] == "none"
    assert "temperature" not in body and "max_tokens" not in body


async def test_other_hosts_are_unchanged(fake):
    client = fake(_openai_reply("ok"))
    await OpenAIProvider("k", "m", base_url="http://vllm.example/v1").complete("hi")
    assert client.calls[0]["json"] == {
        "model": "m",
        "temperature": 0.0,
        "max_tokens": providers._DEFAULT_MAX_TOKENS,
        "messages": [{"role": "user", "content": "hi"}],
    }


async def test_gemma_fast_is_unchanged(fake):
    client = fake(_openai_reply("ok"))
    await GemmaFastProvider("k", "gemma-4-e2b-it", base_url="http://vllm:80/v1").complete("hi")
    body = client.calls[0]["json"]
    assert body["temperature"] == 0.0 and "max_tokens" in body
    assert "store" not in body and "reasoning_effort" not in body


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


async def test_openai_usage_is_recorded_once(fake):
    fake({**_openai_reply("SAFE"), "usage": {"prompt_tokens": 12, "completion_tokens": 1}})
    with collect_usage() as usage:
        assert await OpenAIProvider("sk-test", "gpt-6-luna", base_url=US).complete("hi") == "SAFE"
    assert usage.headers() == {
        "X-Akto-Input-Tokens": "12",
        "X-Akto-Output-Tokens": "1",
        "X-Akto-Model-Calls": "1",
        "X-Akto-Model-Calls-With-Usage": "1",
    }


async def test_missing_usage_still_counts_the_call(fake):
    fake(_openai_reply("SAFE"))
    with collect_usage() as usage:
        await OpenAIProvider("sk-test", "gpt-6-luna", base_url=US).complete("hi")
    assert usage.headers() == {"X-Akto-Model-Calls": "1", "X-Akto-Model-Calls-With-Usage": "0"}
