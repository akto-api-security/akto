"""The account's own arbiter model: fetched with the caller's token, cached per token, swapped into FINAL_ARBITER
only. No network."""

import asyncio

import httpx
import pytest

import account_model
import providers
import scan_handler
from settings import settings

BASE = "http://db-abs.test"
HAIKU = {
    "name": "guardrails-validation",
    "type": "ANTHROPIC",
    "params": {"model": "claude-haiku-4-5", "apiKey": "ak-1"},
}
OVERRIDE = {"provider": "anthropic", "model": "claude-haiku-4-5", "apiKey": "ak-1"}


class _Fake:
    """Stands in for the shared httpx client: answers each call with the next (status, body), records requests."""

    def __init__(self, *replies, delay=0.0):
        self.replies, self.delay, self.calls = list(replies), delay, []

    async def post(self, url, headers=None, json=None, **kwargs):
        self.calls.append({"url": url, "headers": headers, "json": json})
        await asyncio.sleep(self.delay)
        status, body = self.replies.pop(0) if len(self.replies) > 1 else self.replies[0]
        return httpx.Response(status, json=body, request=httpx.Request("POST", url))


@pytest.fixture
def fake(monkeypatch):
    account_model._cache.clear()
    account_model._inflight.clear()
    monkeypatch.setattr(settings, "DATABASE_ABSTRACTOR_SERVICE_URL", BASE + "/")

    def install(*replies, delay=0.0):
        client = _Fake(*replies, delay=delay)
        monkeypatch.setattr(account_model.http_client, "get_client", lambda: client)
        return client

    yield install
    account_model._cache.clear()


async def test_no_token_means_no_lookup(fake):
    client = fake((200, [HAIKU]))
    assert await account_model.arbiter_override("") is None
    assert client.calls == []


async def test_model_is_fetched_with_the_callers_token_and_cached(fake):
    client = fake((200, [HAIKU]))
    assert await account_model.arbiter_override("tok-a") == OVERRIDE
    assert await account_model.arbiter_override("tok-a") == OVERRIDE
    assert client.calls == [
        {
            "url": f"{BASE}/api/fetchAgentModels",
            "headers": {"Authorization": "tok-a"},
            "json": {"name": "guardrails-validation"},
        }
    ]


async def test_none_saved_is_cached_too(fake):
    client = fake((200, []))
    assert await account_model.arbiter_override("tok-a") is None
    assert await account_model.arbiter_override("tok-a") is None
    assert len(client.calls) == 1


async def test_each_token_has_its_own_entry(fake):
    client = fake((200, [HAIKU]), (200, []))
    assert await account_model.arbiter_override("tok-a") == OVERRIDE
    assert await account_model.arbiter_override("tok-b") is None
    assert [c["headers"]["Authorization"] for c in client.calls] == ["tok-a", "tok-b"]


@pytest.mark.parametrize(
    "model, expected",
    [
        ({**HAIKU, "type": "OPENAI"}, None),
        ({**HAIKU, "params": {"model": "claude-haiku-4-5"}}, None),
        ({**HAIKU, "params": {"apiKey": "ak-1"}}, None),
        ({**HAIKU, "type": {"_name": "ANTHROPIC"}}, OVERRIDE),
        ({**HAIKU, "name": "akto-default"}, None),
    ],
)
async def test_only_a_usable_anthropic_model_counts(fake, model, expected):
    fake((200, [model]))
    assert await account_model.arbiter_override("tok-a") == expected


async def test_failed_lookup_keeps_the_last_answer_and_retries_sooner(fake, monkeypatch):
    now = [1000.0]
    monkeypatch.setattr(account_model.time, "monotonic", lambda: now[0])
    client = fake((200, [HAIKU]), (500, {}))
    assert await account_model.arbiter_override("tok-a") == OVERRIDE
    now[0] += account_model._TTL_S
    assert await account_model.arbiter_override("tok-a") == OVERRIDE
    assert len(client.calls) == 2
    now[0] += account_model._RETRY_S - 1
    assert await account_model.arbiter_override("tok-a") == OVERRIDE
    assert len(client.calls) == 2


@pytest.mark.parametrize("status", [401, 403])
async def test_rejected_token_drops_the_cached_model(fake, monkeypatch, status):
    now = [1000.0]
    monkeypatch.setattr(account_model.time, "monotonic", lambda: now[0])
    client = fake((200, [HAIKU]), (status, {}))
    assert await account_model.arbiter_override("tok-a") == OVERRIDE
    now[0] += account_model._TTL_S
    assert await account_model.arbiter_override("tok-a") is None
    now[0] += account_model._RETRY_S - 1
    assert await account_model.arbiter_override("tok-a") is None
    assert len(client.calls) == 2


async def test_concurrent_misses_share_one_lookup(fake):
    client = fake((200, [HAIKU]), delay=0.01)
    results = await asyncio.gather(*(account_model.arbiter_override("tok-a") for _ in range(5)))
    assert results == [OVERRIDE] * 5
    assert len(client.calls) == 1


def test_override_replaces_only_the_final_arbiter():
    configs = [
        {"provider": "qwen3guard_fast", "modelRole": "FAST_THREAT_FILTER", "baseUrl": "http://q"},
        {
            "provider": "gemma_foundry",
            "modelRole": "FINAL_ARBITER",
            "model": "gemma",
            "baseUrl": "http://g",
            "deployment": "d",
            "timeoutMs": 8000,
        },
        {"provider": "anthropic", "modelRole": "FINAL_ARBITER_BACKUP", "model": "claude-haiku-4-5"},
    ]
    out = account_model.with_arbiter_override(configs, OVERRIDE)
    assert out[0] == configs[0] and out[2] == configs[2]
    assert out[1] == {**OVERRIDE, "modelRole": "FINAL_ARBITER", "timeoutMs": 8000}
    assert account_model.with_arbiter_override(configs, None) == configs


def test_inbound_api_keys_are_dropped():
    configs = [
        {"provider": "anthropic", "modelRole": "FINAL_ARBITER", "model": "m", "apiKey": "inbound"},
        {"provider": "anthropic", "modelRole": "FINAL_ARBITER_BACKUP", "model": "m", "apiKey": "inbound"},
    ]
    assert all("apiKey" not in e for e in account_model.with_arbiter_override(configs, None))
    out = account_model.with_arbiter_override(configs, OVERRIDE)
    assert out[0]["apiKey"] == OVERRIDE["apiKey"] and "apiKey" not in out[1]


def test_account_key_gets_its_own_provider(monkeypatch):
    providers._PROVIDER_CACHE.clear()
    monkeypatch.setattr(settings, "ANTHROPIC_API_KEY", "akto-env-key")
    entry = {"provider": "anthropic", "model": "claude-haiku-4-5"}
    env_provider = providers.build_provider_from_config(entry)
    account_a = providers.build_provider_from_config({**entry, "apiKey": "ak-1"})
    account_b = providers.build_provider_from_config({**entry, "apiKey": "ak-2"})
    assert (env_provider.api_key, account_a.api_key, account_b.api_key) == ("akto-env-key", "ak-1", "ak-2")
    assert providers.build_provider_from_config({**entry, "apiKey": "ak-1"}) is account_a
    providers._PROVIDER_CACHE.clear()


async def test_scan_runs_the_cascade_on_the_accounts_arbiter(monkeypatch):
    seen = []

    async def fake_override(token):
        return OVERRIDE if token == "tok-a" else None

    async def fake_cascade(scanner_name, scanner_type, text, config, **kwargs):
        seen.append((scanner_name, config["modelConfigs"]))
        return {"is_valid": True, "risk_score": 0.0, "details": {}}

    monkeypatch.setattr(scan_handler.account_model, "arbiter_override", fake_override)
    monkeypatch.setattr(scan_handler, "scan_with_model_map", fake_cascade)
    monkeypatch.setattr(scan_handler.cascade_backpressure, "should_skip_cascade", lambda: False)
    config = {"modelConfigs": [{"provider": "gemma_foundry", "modelRole": "FINAL_ARBITER"}]}
    for token in ("tok-a", ""):
        await scan_handler.scan_payload(
            {"scanner_name": "BanTopics", "text": "hi", "config": config},
            schedule_fn=lambda coro: coro.close(),
            account_token=token,
        )
    arbiters = [[m["provider"] for m in configs if m["modelRole"] == "FINAL_ARBITER"] for _, configs in seen]
    assert arbiters == [["anthropic"], ["gemma_foundry"]]


def test_routes_read_the_token_header(monkeypatch):
    from fastapi.testclient import TestClient

    import app as app_module

    tokens, arbiters = [], []

    async def fake_scan_payload(body, schedule_fn, account_token=""):
        tokens.append(account_token)
        return {"is_valid": True, "details": {}}

    async def fake_override(token):
        return OVERRIDE if token == "tok-a" else None

    class FakeProvider:
        name = "anthropic"

        async def complete(self, prompt):
            return "ok"

    def fake_build_arbiter(configs, model):
        arbiters.append([m["provider"] for m in configs if m["modelRole"] == "FINAL_ARBITER"] + [model])
        return FakeProvider()

    default = {"modelConfigs": [{"provider": "gemma_foundry", "modelRole": "FINAL_ARBITER"}]}
    monkeypatch.setattr(app_module, "scan_payload", fake_scan_payload)
    monkeypatch.setattr(app_module.account_model, "arbiter_override", fake_override)
    monkeypatch.setattr(app_module, "get_default_config", lambda raw="": default)
    monkeypatch.setattr(app_module, "get_enrichment_config", lambda: None)
    monkeypatch.setattr(app_module, "build_arbiter", fake_build_arbiter)
    client = TestClient(app_module.app)  # no `with`: skip lifespan (metrics push, self-check)
    header = {account_model.ACCOUNT_TOKEN_HEADER: "tok-a"}

    client.post("/scan", json={"scanner_name": "BanTopics", "text": "hi"}, headers=header)
    client.post("/scan/batch", json=[{"scanner_name": "BanTopics", "text": "hi"}], headers=header)
    client.post("/scan", json={"scanner_name": "BanTopics", "text": "hi"})
    client.post("/guardrails/llm/session", json={"prompt": "p", "model": "x"}, headers=header)
    client.post("/guardrails/llm/session", json={"prompt": "p", "model": "x"})

    assert tokens == ["tok-a", "tok-a", ""]
    assert arbiters == [["anthropic", ""], ["gemma_foundry", "x"]]
