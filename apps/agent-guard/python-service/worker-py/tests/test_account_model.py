"""The account's own Guardrails Validation model: fetched with the caller's token, cached per token, and used only to
recheck blocks. No network."""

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
    assert await account_model.lookup("") is None
    assert client.calls == []


async def test_model_is_fetched_with_the_callers_token_and_cached(fake):
    client = fake((200, [HAIKU]))
    assert await account_model.lookup("tok-a") == OVERRIDE
    assert await account_model.lookup("tok-a") == OVERRIDE
    assert client.calls == [
        {
            "url": f"{BASE}/api/fetchAgentModels",
            "headers": {"Authorization": "tok-a"},
            "json": {"name": "guardrails-validation"},
        }
    ]


async def test_none_saved_is_cached_too(fake):
    client = fake((200, []))
    assert await account_model.lookup("tok-a") is None
    assert await account_model.lookup("tok-a") is None
    assert len(client.calls) == 1


async def test_each_token_has_its_own_entry(fake):
    client = fake((200, [HAIKU]), (200, []))
    assert await account_model.lookup("tok-a") == OVERRIDE
    assert await account_model.lookup("tok-b") is None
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
    assert await account_model.lookup("tok-a") == expected


async def test_failed_lookup_keeps_the_last_answer_and_retries_sooner(fake, monkeypatch):
    now = [1000.0]
    monkeypatch.setattr(account_model.time, "monotonic", lambda: now[0])
    client = fake((200, [HAIKU]), (500, {}))
    assert await account_model.lookup("tok-a") == OVERRIDE
    now[0] += account_model._TTL_S
    assert await account_model.lookup("tok-a") == OVERRIDE
    assert len(client.calls) == 2
    now[0] += account_model._RETRY_S - 1
    assert await account_model.lookup("tok-a") == OVERRIDE
    assert len(client.calls) == 2


@pytest.mark.parametrize("status", [401, 403])
async def test_rejected_token_drops_the_cached_model(fake, monkeypatch, status):
    now = [1000.0]
    monkeypatch.setattr(account_model.time, "monotonic", lambda: now[0])
    client = fake((200, [HAIKU]), (status, {}))
    assert await account_model.lookup("tok-a") == OVERRIDE
    now[0] += account_model._TTL_S
    assert await account_model.lookup("tok-a") is None
    now[0] += account_model._RETRY_S - 1
    assert await account_model.lookup("tok-a") is None
    assert len(client.calls) == 2


async def test_concurrent_misses_share_one_lookup(fake):
    client = fake((200, [HAIKU]), delay=0.01)
    results = await asyncio.gather(*(account_model.lookup("tok-a") for _ in range(5)))
    assert results == [OVERRIDE] * 5
    assert len(client.calls) == 1


def test_inbound_api_keys_are_dropped():
    configs = [
        {"provider": "anthropic", "modelRole": "FINAL_ARBITER", "model": "m", "apiKey": "inbound"},
        {"provider": "gemma_foundry", "modelRole": "FAST_THREAT_FILTER"},
    ]
    assert account_model.strip_api_keys(configs) == [
        {"provider": "anthropic", "modelRole": "FINAL_ARBITER", "model": "m"},
        {"provider": "gemma_foundry", "modelRole": "FAST_THREAT_FILTER"},
    ]
    assert account_model.strip_api_keys(None) == []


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


BLOCKED = {
    "is_valid": False,
    "risk_score": 0.9,
    "details": {"reason": "looks like an injection", "llm_provider": "gemma_foundry", "scanner_type": "prompt"},
}
CASCADE_CONFIG = {
    "modelConfigs": [{"provider": "gemma_foundry", "modelRole": "FINAL_ARBITER", "responseFormat": "abcd"}]
}


class _FakeProvider:
    """A built provider: the account's Anthropic model when the entry has a key, else the cascade's arbiter."""

    def __init__(self, entry):
        self.key = entry.get("apiKey", "")
        self.name = "anthropic" if self.key else entry["provider"]
        self.prompt_name = self.name
        self.prompts: list[str] = []

    async def complete(self, prompt):
        self.prompts.append(prompt)
        return '{"isBanned": false, "confidence": 0.05, "matchedTopic": "", "reason": "analytical"}'


@pytest.fixture
def account_scanner(monkeypatch):
    """Stands in for the account model's LLMScanner: answers with `verdict`, raises it, or sleeps."""
    seen = {}

    def install(verdict=None, delay=0.0):
        class FakeScanner:
            def __init__(self, provider, response_format="", prompt_name=""):
                seen.update(provider=provider.key, response_format=response_format, prompt_name=prompt_name)

            async def scan(self, scanner_name, scanner_type, text, config, *, require_explicit_flag=False):
                seen["relaxed"] = providers._max_tokens() > providers._DEFAULT_MAX_TOKENS
                await asyncio.sleep(delay)
                if isinstance(verdict, Exception):
                    raise verdict
                return verdict

        monkeypatch.setattr(account_model, "LLMScanner", FakeScanner)
        monkeypatch.setattr(account_model.providers, "build_provider_from_config", _FakeProvider)
        return seen

    return install


async def _recheck():
    return await account_model.recheck_block(BLOCKED, "PromptInjection", "prompt", "hi", CASCADE_CONFIG, OVERRIDE)


async def test_recheck_that_says_safe_overturns_the_block(account_scanner):
    seen = account_scanner(
        {"is_valid": True, "risk_score": 0.1, "details": {"reason": "benign", "llm_provider": "anthropic"}}
    )
    out = await _recheck()
    assert (out["is_valid"], out["risk_score"], out["details"]["reason"]) == (True, 0.1, "benign")
    assert out["details"]["recheck"]["status"] == "overturned"
    assert out["details"]["llm_provider"] == "gemma_foundry"
    assert seen == {"provider": "ak-1", "response_format": "abcd", "prompt_name": "gemma_foundry", "relaxed": True}


async def test_recheck_that_agrees_keeps_the_block(account_scanner):
    account_scanner(
        {"is_valid": False, "risk_score": 0.95, "details": {"reason": "attack", "llm_provider": "anthropic"}}
    )
    out = await _recheck()
    assert (out["is_valid"], out["risk_score"], out["details"]["reason"]) == (False, 0.9, "looks like an injection")
    assert out["details"]["recheck"] == {
        "status": "confirmed",
        "llm_provider": "anthropic",
        "risk_score": 0.95,
        "reason": "attack",
        "ms": out["details"]["recheck"]["ms"],
    }


@pytest.mark.parametrize(
    "verdict, delay",
    [(RuntimeError("anthropic 529"), 0.0), ({"is_valid": True, "risk_score": 0.0, "details": {}}, 0.05)],
    ids=["error", "timeout"],
)
async def test_failed_recheck_keeps_the_block(account_scanner, monkeypatch, verdict, delay):
    monkeypatch.setattr(account_model, "RECHECK_TIMEOUT_S", 0.01)
    account_scanner(verdict, delay)
    out = await _recheck()
    assert (out["is_valid"], out["risk_score"]) == (False, 0.9)
    assert out["details"]["recheck"] == {"status": "failed"}


async def test_recheck_asks_the_account_model_gemmas_prompt(monkeypatch):
    built: list[_FakeProvider] = []

    def build(entry):
        built.append(_FakeProvider(entry))
        return built[-1]

    monkeypatch.setattr(account_model.providers, "build_provider_from_config", build)
    config = {"topics": ["drugs"], "modelConfigs": [{"provider": "gemma_foundry", "modelRole": "FINAL_ARBITER"}]}
    blocked = {"is_valid": False, "risk_score": 0.9, "details": {"llm_provider": "gemma_foundry"}}
    out = await account_model.recheck_block(blocked, "BanTopics", "prompt", "history of drugs", config, OVERRIDE)
    assert out["details"]["recheck"]["status"] == "overturned"
    account = next(p for p in built if p.key == "ak-1")
    assert len(account.prompts) == 1 and "INTENT and ACTIVE ENGAGEMENT" in account.prompts[0]


async def test_recheck_without_an_explicit_safe_keeps_the_block(account_scanner):
    account_scanner({"risk_score": 0.0, "details": {}})
    assert (await _recheck())["is_valid"] is False


@pytest.mark.parametrize("reply", ["{}", '{"isInjection":null}', '{"isInjection":false}'])
async def test_json_recheck_requires_a_boolean_verdict(monkeypatch, reply):
    class Provider(_FakeProvider):
        async def complete(self, prompt):
            return reply

    monkeypatch.setattr(account_model.providers, "build_provider_from_config", Provider)
    config = {"modelConfigs": [{"provider": "gemma_foundry", "modelRole": "FINAL_ARBITER"}]}
    result = await account_model.recheck_block(BLOCKED, "PromptInjection", "prompt", "hi", config, OVERRIDE)
    assert result["is_valid"] is (reply == '{"isInjection":false}')


@pytest.fixture
def scan(monkeypatch):
    """scan_payload over a fake cascade answering `cascade_result`; records lookups and rechecks."""
    calls = {"lookup": [], "recheck": [], "configs": []}

    def install(cascade_result, override=OVERRIDE):
        async def fake_cascade(scanner_name, scanner_type, text, config, **kwargs):
            calls["configs"].append(config["modelConfigs"])
            return dict(cascade_result)

        async def fake_lookup(token):
            calls["lookup"].append(token)
            return override

        async def fake_recheck(blocked, scanner_name, scanner_type, text, config, account):
            calls["recheck"].append(account)
            return {**blocked, "is_valid": True, "details": {"recheck": {"status": "overturned"}}}

        monkeypatch.setattr(scan_handler, "scan_with_model_map", fake_cascade)
        monkeypatch.setattr(scan_handler.account_model, "lookup", fake_lookup)
        monkeypatch.setattr(scan_handler.account_model, "recheck_block", fake_recheck)
        monkeypatch.setattr(scan_handler.cascade_backpressure, "should_skip_cascade", lambda: False)

        async def run(scanner_name="PromptInjection", token="tok-a", config=None):
            payload = {"scanner_name": scanner_name, "text": "hi", "config": config or {}}
            return await scan_handler.scan_payload(payload, schedule_fn=lambda coro: coro.close(), account_token=token)

        return run

    install.calls = calls
    return install


async def test_block_is_rechecked_with_the_account_model_without_alerting(scan, monkeypatch):
    def unexpected_alert(*args):
        pytest.fail("an overturned block should not post to Slack")

    monkeypatch.setattr(scan_handler.alerts, "post_slack", unexpected_alert)
    run = scan(BLOCKED)
    assert (await run())["is_valid"] is True
    assert scan.calls["lookup"] == ["tok-a"] and scan.calls["recheck"] == [OVERRIDE]


@pytest.mark.parametrize(
    "cascade_result, token, override, scanner_name",
    [
        ({"is_valid": True, "risk_score": 0.0, "details": {}}, "tok-a", OVERRIDE, "PromptInjection"),
        (BLOCKED, "", OVERRIDE, "PromptInjection"),
        (BLOCKED, "tok-a", OVERRIDE, "Password"),
    ],
    ids=["allowed", "no-token", "single-model-scanner"],
)
async def test_no_recheck_without_a_block_a_token_or_a_cascade(scan, cascade_result, token, override, scanner_name):
    run = scan(cascade_result, override)
    out = await run(scanner_name=scanner_name, token=token)
    assert out["is_valid"] is cascade_result["is_valid"]
    assert scan.calls["lookup"] == [] and scan.calls["recheck"] == []


async def test_block_stands_when_the_account_has_no_model(scan):
    run = scan(BLOCKED, override=None)
    assert (await run())["is_valid"] is False
    assert scan.calls["lookup"] == ["tok-a"] and scan.calls["recheck"] == []


async def test_cascade_never_takes_an_inbound_api_key(scan):
    run = scan({"is_valid": True, "risk_score": 0.0, "details": {}})
    config = {"modelConfigs": [{"provider": "anthropic", "modelRole": "FINAL_ARBITER", "apiKey": "inbound"}]}
    await run(config=config)
    assert all("apiKey" not in entry for entry in scan.calls["configs"][0])


@pytest.fixture
def client(monkeypatch):
    from fastapi.testclient import TestClient

    import app as app_module

    state = {"tokens": [], "arbiters": [], "reply": "ok"}

    async def fake_scan_payload(body, schedule_fn, account_token=""):
        state["tokens"].append(account_token)
        return {"is_valid": True, "details": {}}

    async def fake_lookup(token):
        return OVERRIDE if token == "tok-a" else None

    class FakeProvider:
        def __init__(self, name):
            self.name = name

        async def complete(self, prompt):
            if isinstance(state["reply"], Exception):
                raise state["reply"]
            return state["reply"]

    def fake_build_arbiter(configs, model):
        state["arbiters"].append([m["provider"] for m in configs if m["modelRole"] == "FINAL_ARBITER"] + [model])
        return FakeProvider("gemma_foundry")

    default = {"modelConfigs": [{"provider": "gemma_foundry", "modelRole": "FINAL_ARBITER"}]}
    monkeypatch.setattr(app_module, "scan_payload", fake_scan_payload)
    monkeypatch.setattr(app_module.account_model, "lookup", fake_lookup)
    monkeypatch.setattr(
        app_module.providers, "build_provider_from_config", lambda entry: FakeProvider(entry["provider"])
    )
    monkeypatch.setattr(app_module, "get_default_config", lambda raw="": default)
    monkeypatch.setattr(app_module, "get_enrichment_config", lambda: None)
    monkeypatch.setattr(app_module, "build_arbiter", fake_build_arbiter)
    test_client = TestClient(app_module.app)  # no `with`: skip lifespan (metrics push, self-check)
    test_client.state = state
    return test_client


HEADER = {account_model.ACCOUNT_TOKEN_HEADER: "tok-a"}


def test_scan_routes_pass_the_token_on(client):
    client.post("/scan", json={"scanner_name": "BanTopics", "text": "hi"}, headers=HEADER)
    client.post("/scan/batch", json=[{"scanner_name": "BanTopics", "text": "hi"}], headers=HEADER)
    client.post("/scan", json={"scanner_name": "BanTopics", "text": "hi"})
    assert client.state["tokens"] == ["tok-a", "tok-a", ""]


def test_guardrails_llm_routes_stay_on_akto_model(client):
    for route in ("/guardrails/llm", "/guardrails/llm/session"):
        client.post(route, json={"prompt": "p", "model": "x"}, headers=HEADER)
    assert client.state["arbiters"] == [["gemma_foundry", "x"], ["gemma_foundry", "x"]]


def test_verify_runs_on_the_account_model_only(client):
    resp = client.post("/guardrails/llm/verify", json={"prompt": "p", "model": "x"}, headers=HEADER)
    assert (resp.status_code, resp.json()) == (200, {"content": "ok"})
    assert client.state["arbiters"] == []


@pytest.mark.parametrize(
    "headers", [{}, {account_model.ACCOUNT_TOKEN_HEADER: "tok-other"}], ids=["no-token", "no-model"]
)
def test_verify_is_404_without_an_account_model(client, headers):
    assert client.post("/guardrails/llm/verify", json={"prompt": "p"}, headers=headers).status_code == 404


def test_verify_is_502_when_the_account_model_fails(client):
    client.state["reply"] = RuntimeError("anthropic 529")
    assert client.post("/guardrails/llm/verify", json={"prompt": "p"}, headers=HEADER).status_code == 502
