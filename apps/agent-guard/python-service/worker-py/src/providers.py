"""LLM provider implementations (async port for the Worker runtime).

Differences from the container version:
  - httpx.AsyncClient + async complete()
  - every request sets Accept-Encoding: identity (Pyodide double-gunzip fix)
  - Vertex auth uses gcp_auth.get_token() instead of google-auth credentials
  - Bedrock IAM auth uses aws_auth.sign_headers() instead of botocore
"""

import asyncio
import functools
import json
import logging
import math
import os
import time
from abc import ABC, abstractmethod
from collections.abc import Awaitable, Callable
from contextlib import contextmanager
from contextvars import ContextVar
from typing import Any, Optional
from urllib.parse import quote, urlparse

import httpx

import alerts
import aws_auth
import gcp_auth
import http_client
import reachback
from constants import observes
from prompts.toxicity import CATEGORY_DEFINITIONS
from settings import is_on, settings

logger = logging.getLogger(__name__)

DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
_DEFAULT_MAX_TOKENS = 256
_ASYNC_MAX_TOKENS = 4096
_relaxed_limits: ContextVar[bool] = ContextVar("relaxed_limits", default=False)


@contextmanager
def relaxed_limits(enabled: bool = True):
    token = _relaxed_limits.set(enabled)
    try:
        yield
    finally:
        _relaxed_limits.reset(token)


def _max_tokens() -> int:
    return _ASYNC_MAX_TOKENS if _relaxed_limits.get() else _DEFAULT_MAX_TOKENS


DEFAULT_ANTHROPIC_MODEL = "claude-haiku-4-5-20251001"

_IDENTITY = {"Accept-Encoding": "identity"}

# Greedy decoding for every verdict call: the same input should get the same
# verdict, so a block never flips to allow between identical requests.
_TEMPERATURE = 0.0

# Process-wide cache of built providers, keyed by (provider, model, base_url, deployment).
_PROVIDER_CACHE: dict[tuple[str, str, str, str], "LLMProvider"] = {}


def _redact_secret(secret: str, keep: int = 4) -> str:
    """First/last `keep` chars + length, middle redacted — enough to eyeball
    "is this even the right key" / "did whitespace sneak into the env var"
    without a debugger, never enough to reconstruct the secret. Deliberately
    does NOT strip before measuring length, so leading/trailing whitespace
    (a common .env copy-paste mistake) shows up as a mismatched length."""
    if not secret:
        return "<empty>"
    stripped = secret.strip()
    if len(stripped) <= keep * 2:
        redacted = "*" * len(stripped)
    else:
        redacted = f"{stripped[:keep]}...{stripped[-keep:]}"
    note = f" len={len(secret)}"
    if secret != stripped:
        note += " (has leading/trailing whitespace!)"
    return f"{redacted}{note}"


def _cached_provider(
    cache_key: tuple[str, str, str, str], builder: Callable[[], Optional["LLMProvider"]]
) -> Optional["LLMProvider"]:
    cached = _PROVIDER_CACHE.get(cache_key)
    if cached is not None:
        return cached
    built = builder()
    if built is not None:
        _PROVIDER_CACHE[cache_key] = built
    return built


async def _post_json_logged(
    client: httpx.AsyncClient,
    url: str,
    headers: dict,
    json_body: dict | None,
    log_tag: str,
    extra: str = "",
    *,
    content: bytes | None = None,
) -> dict:
    """POST + parse JSON, logging enough on failure to diagnose without a debugger.

    Every branch that can raise logs first: network-level failures (DNS,
    connection refused, timeout), HTTP error status (with the response body —
    this is where providers put the actual reason: auth failure, wrong
    deployment, quota exceeded), and non-JSON/malformed bodies. Callers still
    see the same exceptions as before (nothing swallowed), just with a log
    line alongside so a client-only failure doesn't require a repro to debug.

    Pass pre-serialized `content` instead of `json_body` when the request is
    signed over its body bytes (SigV4) — those exact bytes must be what's sent.
    """
    ctx = f" ({extra})" if extra else ""
    body_kwargs: dict[str, Any] = {"content": content} if content is not None else {"json": json_body}
    try:
        resp = await client.post(url, headers=headers, **body_kwargs)
    except httpx.RequestError as exc:
        logger.error(f"{log_tag} request to {url} failed{ctx}: {exc!r}")
        raise
    try:
        resp.raise_for_status()
    except httpx.HTTPStatusError:
        body = getattr(resp, "text", "")
        resp_headers = dict(getattr(resp, "headers", {}) or {})
        logger.error(
            f"{log_tag} HTTP {resp.status_code} from {url}{ctx}: {body[:1000]!r} response_headers={resp_headers}"
        )
        raise
    try:
        return resp.json()
    except ValueError as exc:
        body = getattr(resp, "text", "")
        logger.error(f"{log_tag} non-JSON response from {url}{ctx}: {body[:500]!r}")
        raise ValueError(f"{log_tag} non-JSON response from {url}: {body[:200]!r}") from exc


def _log_vllm_metrics(provider: str, model: str, base_url: str, body: Any, client_ms: float) -> None:
    metrics = body.get("metrics") if isinstance(body, dict) else None
    if isinstance(metrics, dict):
        fields = " ".join(f"{key}={value}" for key, value in metrics.items())
        ttft = metrics.get("time_to_first_token_ms")
        generation = metrics.get("generation_time_ms")
        if isinstance(ttft, (int, float)) and isinstance(generation, (int, float)):
            llm_ms = ttft + generation
            fields += f" llm_ms={llm_ms:.1f} network_ms={client_ms - llm_ms:.1f}"
    elif metrics is None:
        fields = "metrics=missing"
    else:
        fields = "metrics=invalid"
    req_id = body.get("id") if isinstance(body, dict) else None
    logger.info(
        f"[vllm-metrics] provider={provider} model={model} host={urlparse(base_url).netloc} "
        f"req_id={req_id} client_ms={client_ms:.1f} {fields}"
    )


# max_model_len an OpenAI-compatible (vLLM) endpoint reports on /models, per (base_url, model): (value,
# expires_at). Re-read every 10 min so a server restarted with a longer context is picked up; a failed
# read keeps the last known value and is retried after a minute.
_MODEL_LEN_TTL_S = 600.0
_MODEL_LEN_RETRY_S = 60.0
_MODEL_LEN_TIMEOUT_S = 2.0
_MODEL_LEN: dict[tuple[str, str], tuple[int | None, float]] = {}
# The one in-flight /models read per (base_url, model), shared by every scan that needs it.
_MODEL_LEN_FETCH: dict[tuple[str, str], asyncio.Task] = {}
# Tokens the chat template wraps around the user message (BOS, turn markers), with room to spare.
_CHAT_TEMPLATE_TOKENS = 64


async def _fetch_max_model_len(base_url: str, model: str, api_key: str) -> None:
    key = (base_url, model)
    value = _MODEL_LEN.get(key, (None, 0.0))[0]  # an unreadable /models keeps the last known value
    headers = dict(_IDENTITY, **({"Authorization": f"Bearer {api_key}"} if api_key else {}))
    try:
        resp = await http_client.get_client().get(f"{base_url}/models", headers=headers, timeout=_MODEL_LEN_TIMEOUT_S)
        resp.raise_for_status()
        value = next((m.get("max_model_len") for m in resp.json()["data"] if m.get("id") == model), None)
        ttl = _MODEL_LEN_TTL_S
    except Exception as exc:
        logger.warning(f"[Providers] could not read max_model_len from {base_url}/models: {exc!r}")
        ttl = _MODEL_LEN_RETRY_S
    _MODEL_LEN[key] = (value, time.monotonic() + ttl)


async def _max_model_len(base_url: str, model: str, api_key: str) -> int | None:
    """Cached max_model_len. A scan never waits on a refresh: an expired value is returned as is while one
    background read, shared by concurrent scans, updates it. Only the first lookup in a process waits, on that
    same shared read (bounded by _MODEL_LEN_TIMEOUT_S)."""
    key = (base_url, model)
    cached = _MODEL_LEN.get(key)
    if cached is not None and time.monotonic() < cached[1]:
        return cached[0]
    fetch = _MODEL_LEN_FETCH.get(key)
    if fetch is None or fetch.done() or fetch.get_loop() is not asyncio.get_running_loop():
        fetch = asyncio.ensure_future(_fetch_max_model_len(base_url, model, api_key))
        _MODEL_LEN_FETCH[key] = fetch
    if cached is not None:
        return cached[0]
    await asyncio.shield(fetch)
    return _MODEL_LEN[key][0]


class LLMProvider(ABC):
    name: str = ""

    @property
    def prompt_name(self) -> str:
        """Name the prompt builders key their model-specific templates on
        (e.g. the Gemma-tuned BanTopics prompt for any "gemma*" name)."""
        return self.name

    @abstractmethod
    async def complete(self, prompt: str) -> str: ...

    async def prompt_budget_bytes(self) -> int | None:
        """Longest prompt, in UTF-8 bytes, certain to fit the model's context window; None = no known limit."""
        return None

    async def complete_with_image(self, prompt: str, image_b64: str, mime: str, max_tokens: int) -> str:
        """The prompt with one image attached (POST /ocr). Only providers whose API carries images override this;
        reads_images() says which."""
        raise NotImplementedError(f"{self.name} can't take image input")


def reads_images(provider: LLMProvider) -> bool:
    """Whether a provider overrides complete_with_image; for a FallbackProvider, whether its primary does."""
    if isinstance(provider, FallbackProvider):
        return reads_images(provider.primary)
    return type(provider).complete_with_image is not LLMProvider.complete_with_image


def _image_messages(prompt: str, image_b64: str, mime: str) -> list[dict[str, Any]]:
    """An OpenAI chat-completions user turn: the prompt, then the image as a data URL."""
    return [
        {
            "role": "user",
            "content": [
                {"type": "text", "text": prompt},
                {"type": "image_url", "image_url": {"url": f"data:{mime};base64,{image_b64}"}},
            ],
        }
    ]


class OpenAIProvider(LLMProvider):
    """OpenAI-compatible (OpenAI, Ollama, vLLM, LM Studio, …)."""

    def __init__(self, api_key: str, model: str, base_url: str = ""):
        self.api_key = api_key
        self.model = model or DEFAULT_OPENAI_MODEL
        self.base_url = (base_url or "https://api.openai.com/v1").rstrip("/")
        self.name = "openai" if "openai.com" in self.base_url else "openai_compatible"
        logger.info(f"[OpenAI] model={self.model} base_url={self.base_url} api_key={_redact_secret(self.api_key)}")

    include_metrics = False

    async def complete(self, prompt: str) -> str:
        return await self._chat([{"role": "user", "content": prompt}], _max_tokens())

    async def complete_with_image(self, prompt: str, image_b64: str, mime: str, max_tokens: int) -> str:
        return await self._chat(_image_messages(prompt, image_b64, mime), max_tokens)

    async def _chat(self, messages: list[dict[str, Any]], max_tokens: int) -> str:
        headers = dict(_IDENTITY, **{"Content-Type": "application/json"})
        if self.api_key:
            headers["Authorization"] = f"Bearer {self.api_key}"
        payload = {
            "model": self.model,
            "temperature": _TEMPERATURE,
            "max_tokens": max_tokens,
            "messages": messages,
        }
        if self.include_metrics:
            payload["include_metrics"] = True
        client = http_client.get_client()
        started = time.perf_counter()
        resp = await client.post(f"{self.base_url}/chat/completions", headers=headers, json=payload)
        client_ms = (time.perf_counter() - started) * 1000
        resp.raise_for_status()
        body = resp.json()
        if self.include_metrics:
            _log_vllm_metrics(self.name, self.model, self.base_url, body, client_ms)
        return body["choices"][0]["message"]["content"]

    async def prompt_budget_bytes(self) -> int | None:
        # A byte-fallback tokenizer (Gemma, Qwen, Llama) never makes more tokens than the text has UTF-8
        # bytes, so a prompt of N bytes always fits in N tokens: no tokenizer or /tokenize round trip.
        # ponytail: bytes over-count English ~5x, so long English splits more than it must; count with
        # vLLM /tokenize if the extra chunk calls show up in cost.
        limit = await _max_model_len(self.base_url, self.model, self.api_key)
        return None if limit is None else limit - _max_tokens() - _CHAT_TEMPLATE_TOKENS


class AnthropicProvider(LLMProvider):
    """Anthropic Messages API — direct api.anthropic.com by default.

    URL and auth headers are factored into overridable helpers so hosted
    variants (e.g. Azure Foundry's native Anthropic route) can reuse the
    identical request body and response parsing."""

    name = "anthropic"
    _log_tag = "[Anthropic]"
    _DEFAULT_BASE_URL = "https://api.anthropic.com"

    def __init__(self, api_key: str, model: str, base_url: str = ""):
        self.api_key = api_key
        self.model = model or DEFAULT_ANTHROPIC_MODEL
        self.base_url = (base_url or self._DEFAULT_BASE_URL).rstrip("/")
        logger.info(
            f"{self._log_tag} model={self.model} base_url={self.base_url} api_key={_redact_secret(self.api_key)}"
        )

    def _messages_url(self) -> str:
        return f"{self.base_url}/v1/messages"

    def _headers(self) -> dict[str, str]:
        return dict(
            _IDENTITY,
            **{
                "Content-Type": "application/json",
                "x-api-key": self.api_key,
                "anthropic-version": "2023-06-01",
            },
        )

    async def complete(self, prompt: str) -> str:
        # Deliberately not logging `prompt` here — this is the customer's
        # scanned text, not our own config; for the Password scanner it IS the
        # secret the scan exists to catch.
        client = http_client.get_client()
        body = await _post_json_logged(
            client,
            self._messages_url(),
            self._headers(),
            {
                "model": self.model,
                "max_tokens": _max_tokens(),
                "messages": [{"role": "user", "content": prompt}],
            },
            self._log_tag,
        )
        return _anthropic_text(body)


def _anthropic_text(body: dict) -> str:
    """The first text block of a Messages API reply. Current Claude models think by default, so the
    reply can open with a `thinking` block (no "text" key) before the answer; a refusal has no answer."""
    if body.get("stop_reason") == "refusal":
        raise ValueError(f"Anthropic declined the request (stop_reason=refusal): {body!r}"[:500])
    for block in body.get("content") or []:
        if "text" in block:
            return block["text"]
    raise ValueError(f"Anthropic response has no text content block: {body!r}"[:500])


def _normalize_anthropic_foundry_base_url(base_url: str) -> str:
    """Reduce an Azure Foundry Anthropic-route URL to its host+/anthropic base.

    The portal/docs show this route in several shapes (bare ".../anthropic",
    ".../anthropic/v1", the full ".../anthropic/v1/messages" path, or a
    managed-compute ".../score"); the Messages API always lives at
    "{base}/v1/messages", so peel those suffixes back to the base.
    """
    url = (base_url or "").strip().rstrip("/")
    for suffix in ("/score", "/messages", "/v1"):
        if url.endswith(suffix):
            url = url[: -len(suffix)].rstrip("/")
    return url


class AnthropicFoundryProvider(AnthropicProvider):
    """Anthropic (Claude) served through Azure AI Foundry's native Anthropic
    route (host *.services.ai.azure.com/anthropic).

    Same Messages API schema as direct Anthropic — only host, base path, and
    auth differ: Azure authenticates with the endpoint key as `api-key` (and
    Bearer), and the deployment is selected by the body `model` field (also
    mirrored to the azureml-model-deployment header for managed compute)."""

    name = "anthropic_foundry"
    _log_tag = "[AnthropicFoundry]"

    def __init__(self, base_url: str, api_key: str, deployment: str = "", model: str = ""):
        self.deployment = (deployment or "").strip()
        super().__init__(
            api_key=api_key,
            model=model or self.deployment,
            base_url=_normalize_anthropic_foundry_base_url(base_url),
        )

    def _headers(self) -> dict[str, str]:
        headers = dict(
            _IDENTITY,
            **{
                "Content-Type": "application/json",
                "api-key": self.api_key,
                "Authorization": f"Bearer {self.api_key}",
                "anthropic-version": "2023-06-01",
            },
        )
        if self.deployment:
            headers["azureml-model-deployment"] = self.deployment
        return headers


class VertexAIProvider(LLMProvider):
    """Vertex AI predict endpoint over the chatCompletions request format."""

    name = "vertexai"
    _log_tag = "[VertexAI]"

    def __init__(self, sa_key_json_b64: str, project: str, location: str, endpoint_id: str, dedicated_dns: str = ""):
        self.sa_info = gcp_auth.sa_info_from_b64(sa_key_json_b64)
        self.project = project
        self.location = location
        self.endpoint_id = endpoint_id
        self.dedicated_dns = (dedicated_dns or "").strip()
        logger.info(
            f"{self._log_tag} project={project} location={location} endpoint={endpoint_id} "
            f"sa_key={_redact_secret(sa_key_json_b64)}"
        )

    def _predict_url(self) -> str:
        host = self.dedicated_dns or f"{self.location}-aiplatform.googleapis.com"
        return (
            f"https://{host}/v1/projects/{self.project}/locations/{self.location}/endpoints/{self.endpoint_id}:predict"
        )

    async def _post(self, instance: dict[str, Any]) -> dict:
        token = await gcp_auth.get_token(self.sa_info)
        client = http_client.get_client()
        url = self._predict_url()
        headers = dict(
            _IDENTITY,
            **{
                "Content-Type": "application/json",
                "Authorization": f"Bearer {token}",
            },
        )
        extra = f"project={self.project} location={self.location} endpoint={self.endpoint_id}"
        return await _post_json_logged(client, url, headers, {"instances": [instance]}, self._log_tag, extra)

    async def complete(self, prompt: str) -> str:
        body = await self._post(
            {
                "@requestFormat": "chatCompletions",
                "messages": [{"role": "user", "content": prompt}],
                "max_tokens": 512,
                "temperature": _TEMPERATURE,
            }
        )
        return body["predictions"]["choices"][0]["message"]["content"]


class GemmaVertexProvider(VertexAIProvider):
    name = "gemma_vertexai"
    _log_tag = "[GemmaVertex]"


def _qwen3guard_params(text: str, top_logprobs: int, temperature: float) -> dict[str, Any]:
    """OpenAI-style chatCompletions params shared by all Qwen3Guard backends."""
    params: dict[str, Any] = {
        "messages": [{"role": "user", "content": text}],
        # The verdict and its logprobs come from the first label token after "Safety:" —
        # " Safe" / " Unsafe" / " Cont"(roversial) — so "Safety", ":", label token is enough.
        "max_tokens": 3,
        "temperature": temperature,
    }
    if top_logprobs > 0:
        params["logprobs"] = True
        params["top_logprobs"] = top_logprobs
    return params


def _choice_content_and_logprobs(chat_completion: dict) -> tuple[str, list | None]:
    """Extract (content, logprobs.content) from an OpenAI-shaped chat completion.

    Raises a descriptive ValueError (with the actual body attached) instead of
    a bare KeyError/IndexError — a deployment that doesn't speak the expected
    OpenAI shape (wrong route, custom scoring format, empty choices on a
    content-filtered response) needs to be diagnosable straight from the log
    line, since this is untested against the real endpoints.
    """
    choices = chat_completion.get("choices") or []
    if not choices:
        raise ValueError(f"chat completion response has no 'choices': {chat_completion!r}"[:500])
    message = choices[0].get("message") or {}
    if "content" not in message:
        raise ValueError(f"chat completion choice has no message.content: {choices[0]!r}"[:500])
    return message["content"], (choices[0].get("logprobs") or {}).get("content")


class Qwen3GuardOutput:
    """Qwen3Guard guard classifier — emits Safety:/Categories: and exposes a
    probability distribution via first-token top_logprobs. Mixin shared by the
    Vertex and Azure Foundry backends; concrete classes supply
    complete_with_logprobs over their own transport. LLMScanner routes any
    provider carrying this mixin through parse_qwen3guard_result."""

    # A classifier, not a reader: no image input even over an OpenAI-compatible or Foundry transport.
    complete_with_image = LLMProvider.complete_with_image

    async def complete_with_logprobs(
        self, text: str, top_logprobs: int = 5, temperature: float = 0.0
    ) -> tuple[str, list | None]:
        raise NotImplementedError

    async def complete(self, prompt: str) -> str:
        content, _ = await self.complete_with_logprobs(prompt, top_logprobs=0)
        return content


class Qwen3GuardProvider(Qwen3GuardOutput, VertexAIProvider):
    name = "qwen3guard"
    _log_tag = "[Qwen3Guard]"

    async def complete_with_logprobs(
        self, text: str, top_logprobs: int = 5, temperature: float = 0.0
    ) -> tuple[str, list | None]:
        instance = {"@requestFormat": "chatCompletions", **_qwen3guard_params(text, top_logprobs, temperature)}
        body = await self._post(instance)
        return _choice_content_and_logprobs(body["predictions"])


def _normalize_foundry_base_url(base_url: str) -> str:
    """Accept the Foundry portal's endpoint URL in any of its shapes.

    The portal displays managed-compute endpoints as ".../score" (the default
    scoring route); the OpenAI-compatible API lives at ".../v1/chat/completions"
    on the same host, so strip "/score" and ensure a "/v1" suffix.
    """
    url = (base_url or "").strip().rstrip("/")
    if url.endswith("/score"):
        url = url[: -len("/score")]
    if not url.endswith("/v1"):
        url += "/v1"
    return url


class AzureFoundryProvider(LLMProvider):
    """Azure AI Foundry endpoint (managed compute / vLLM, OpenAI-compatible).

    Managed-compute endpoints authenticate with the endpoint key as a Bearer
    token and route to a specific deployment via the azureml-model-deployment
    header; the api-key header is also sent so the same provider works against
    serverless *.services.ai.azure.com routes."""

    name = "azure_foundry"
    _log_tag = "[AzureFoundry]"

    def __init__(self, base_url: str, api_key: str, deployment: str = "", model: str = ""):
        self.base_url = _normalize_foundry_base_url(base_url)
        self.api_key = api_key
        self.deployment = (deployment or "").strip()
        self.model = (model or "").strip()
        logger.info(
            f"{self._log_tag} base_url={self.base_url} deployment={self.deployment} model={self.model} "
            f"api_key={_redact_secret(self.api_key)}"
        )
        if self.deployment and not self.model:
            # Deployment selection is sent via the azureml-model-deployment header
            # (classic AML managed-online-endpoint convention). Nextgen Foundry's
            # unified endpoint (*.services.ai.azure.com) instead routes by the
            # request body's "model" field — if this Foundry resource hosts more
            # than one deployment behind one base_url, the header alone may not
            # land on the right one. Set *_FOUNDRY_MODEL to the deployment name
            # too if requests seem to hit the wrong model.
            logger.warning(
                f"{self._log_tag} deployment={self.deployment!r} set without model — if this endpoint hosts "
                f"multiple deployments, routing may not work via the azureml-model-deployment header alone; "
                f"set the matching *_FOUNDRY_MODEL to the deployment name as well."
            )

    async def _chat(self, params: dict[str, Any]) -> dict:
        headers = dict(
            _IDENTITY,
            **{
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self.api_key}",
                "api-key": self.api_key,
            },
        )
        if self.deployment:
            headers["azureml-model-deployment"] = self.deployment
        body = {"model": self.model, **params} if self.model else params
        client = http_client.get_client()
        url = f"{self.base_url}/chat/completions"
        extra = f"deployment={self.deployment}" if self.deployment else ""
        return await _post_json_logged(client, url, headers, body, self._log_tag, extra)

    async def complete(self, prompt: str) -> str:
        return await self._chat_text([{"role": "user", "content": prompt}], 512)

    async def complete_with_image(self, prompt: str, image_b64: str, mime: str, max_tokens: int) -> str:
        return await self._chat_text(_image_messages(prompt, image_b64, mime), max_tokens)

    async def _chat_text(self, messages: list[dict[str, Any]], max_tokens: int) -> str:
        body = await self._chat({"messages": messages, "max_tokens": max_tokens, "temperature": _TEMPERATURE})
        content, _ = _choice_content_and_logprobs(body)
        return content


class GemmaFoundryProvider(AzureFoundryProvider):
    name = "gemma_foundry"
    _log_tag = "[GemmaFoundry]"


class Qwen3GuardFoundryProvider(Qwen3GuardOutput, AzureFoundryProvider):
    name = "qwen3guard_foundry"
    _log_tag = "[Qwen3GuardFoundry]"

    async def complete_with_logprobs(
        self, text: str, top_logprobs: int = 5, temperature: float = 0.0
    ) -> tuple[str, list | None]:
        body = await self._chat(_qwen3guard_params(text, top_logprobs, temperature))
        return _choice_content_and_logprobs(body)


class ReachbackProvider(LLMProvider):
    """Model behind a client's reach-back gateway (OpenAI chat completions).

    Auth (Azure AD token + mTLS) and transport live in reachback.py, shared
    with POST /reachback/test. Reasoning is off (`reasoning_effort: "none"`)
    so the verdict is not spent on hidden reasoning tokens and greedy
    `temperature` is accepted; models that cannot turn reasoning off
    (gpt-6-astra, gpt-6.1-sol) reject this with a 400. Uses
    `max_completion_tokens`, as GPT-5/6 models reject `max_tokens`."""

    name = "reachback"

    def __init__(self, model: str):
        self.model = model
        logger.info(f"[Reachback] model={self.model} base_url={settings.REACHBACK_BASE_URL}")

    async def complete(self, prompt: str) -> str:
        result = await reachback.chat(
            {
                "model": self.model,
                "messages": [{"role": "user", "content": prompt}],
                "max_completion_tokens": _max_tokens(),
                "temperature": _TEMPERATURE,
                "reasoning_effort": "none",
            }
        )
        content, _ = _choice_content_and_logprobs(result["response"])
        return content


# Converse stopReasons meaning Bedrock itself withheld the answer — surfaced as
# errors so the cascade counts them as a provider failure, not a verdict.
_BEDROCK_BLOCKED_STOP_REASONS = {"guardrail_intervened", "content_filtered"}


def _converse_text(body: dict) -> str:
    """Extract the first text block from a Bedrock Converse response.

    Skips non-text blocks (e.g. reasoningContent from reasoning models, which
    precede the answer) and raises a descriptive ValueError with the body
    attached — same rationale as _choice_content_and_logprobs.
    """
    stop_reason = body.get("stopReason")
    if stop_reason in _BEDROCK_BLOCKED_STOP_REASONS:
        raise ValueError(f"Bedrock withheld the response (stopReason={stop_reason}): {body!r}"[:500])
    message = (body.get("output") or {}).get("message") or {}
    for block in message.get("content") or []:
        if "text" in block:
            return block["text"]
    raise ValueError(f"Converse response has no text content block: {body!r}"[:500])


class _BedrockAuthProvider(LLMProvider):
    """Shared AWS Bedrock auth + transport for the bedrock-runtime (Converse)
    and bedrock-mantle (OpenAI chat completions) providers.

    Auth, in precedence order: a Bedrock API key (sent as Bearer); static IAM
    credentials; else the pod's IAM role (EKS Pod Identity / IRSA), fetched
    and refreshed by aws_auth. Both IAM modes are SigV4-signed per request,
    under the endpoint's own signing service name."""

    _log_tag = "[Bedrock]"
    _signing_service = "bedrock"

    def __init__(
        self,
        model: str,
        region: str,
        api_key: str = "",
        credentials: aws_auth.AwsCredentials | None = None,
        base_url: str = "",
    ):
        if api_key:
            auth = f"api_key={_redact_secret(api_key)}"
        elif credentials is not None:
            auth = f"iam access_key_id={_redact_secret(credentials.access_key_id)}"
        elif source := aws_auth.role_credentials_source():
            auth = f"iam role via {source}"
        else:
            raise ValueError(
                f"{type(self).__name__} needs an api_key, IAM credentials or an IAM role in the environment"
            )
        self.model = model
        self.region = region
        self.api_key = api_key
        self.credentials = credentials
        self.base_url = (base_url or self._default_base_url(region)).rstrip("/")
        logger.info(f"{self._log_tag} model={self.model} region={self.region} base_url={self.base_url} {auth}")

    @staticmethod
    def _default_base_url(region: str) -> str:
        raise NotImplementedError

    @property
    def prompt_name(self) -> str:
        # One "bedrock" provider name serves every model, so Gemma-tuned
        # prompts are keyed on the model instead.
        return "gemma_bedrock" if "gemma" in self.model.lower() else self.name

    async def _headers(self, url: str, payload: bytes) -> dict[str, str]:
        headers = dict(_IDENTITY, **{"Content-Type": "application/json", "Accept": "application/json"})
        if self.api_key:
            headers["Authorization"] = f"Bearer {self.api_key}"
            return headers
        creds = self.credentials or await aws_auth.get_role_credentials(self.region)
        headers.update(
            aws_auth.sign_headers("POST", url, headers, payload, creds, self.region, service=self._signing_service)
        )
        return headers

    async def _post(self, url: str, body: dict[str, Any]) -> dict:
        # Serialized once: SigV4 signs these exact bytes, so they must be what's sent.
        payload = json.dumps(body, separators=(",", ":")).encode()
        return await _post_json_logged(
            http_client.get_client(),
            url,
            await self._headers(url, payload),
            None,
            self._log_tag,
            f"model={self.model} region={self.region}",
            content=payload,
        )


class BedrockProvider(_BedrockAuthProvider):
    """Any AWS Bedrock model via the model-agnostic Converse API (bedrock-runtime).

    The model id may be a foundation model id, a cross-region inference
    profile (us.anthropic.…) or an ARN — it is percent-encoded into the path
    either way."""

    name = "bedrock"
    _log_tag = "[Bedrock]"

    @staticmethod
    def _default_base_url(region: str) -> str:
        return f"https://bedrock-runtime.{region}.amazonaws.com"

    def _converse_url(self) -> str:
        return f"{self.base_url}/model/{quote(self.model, safe='')}/converse"

    async def complete(self, prompt: str) -> str:
        body = await self._post(
            self._converse_url(),
            {
                "messages": [{"role": "user", "content": [{"text": prompt}]}],
                "inferenceConfig": {"maxTokens": 512, "temperature": _TEMPERATURE},
            },
        )
        return _converse_text(body)


class BedrockMantleProvider(_BedrockAuthProvider):
    """Bedrock models served only on the bedrock-mantle endpoint (Gemma 4),
    through its OpenAI-compatible chat completions route (Gemma 4 lives under
    /openai/v1, not /v1). Picked automatically by the "bedrock" provider for
    _MANTLE_ONLY_MODEL_PREFIXES, so it reports the same "bedrock" name. Same
    auth as BedrockProvider, but SigV4 is signed for the "bedrock-mantle"
    service and IAM needs bedrock-mantle:CreateInference."""

    name = "bedrock"
    _log_tag = "[BedrockMantle]"
    _signing_service = "bedrock-mantle"

    @staticmethod
    def _default_base_url(region: str) -> str:
        return f"https://bedrock-mantle.{region}.api.aws/openai/v1"

    async def complete(self, prompt: str) -> str:
        return await self._chat_text([{"role": "user", "content": prompt}], 512)

    async def complete_with_image(self, prompt: str, image_b64: str, mime: str, max_tokens: int) -> str:
        return await self._chat_text(_image_messages(prompt, image_b64, mime), max_tokens)

    async def _chat_text(self, messages: list[dict[str, Any]], max_tokens: int) -> str:
        body = await self._post(
            f"{self.base_url}/chat/completions",
            {"model": self.model, "messages": messages, "max_tokens": max_tokens, "temperature": _TEMPERATURE},
        )
        content, _ = _choice_content_and_logprobs(body)
        return content


# ── Qwen3Guard parser (ported verbatim — sync) ────────────────────────────────

_QWEN3GUARD_LABELS = ("safe", "unsafe", "controversial")


def _qwen3guard_label(value: str) -> str | None:
    """Full label for a Safety value or its first token ("Cont" -> "controversial")."""
    value = value.strip().lower().lstrip(":").strip().strip("\"'")
    if not value:
        return None
    for label in _QWEN3GUARD_LABELS:
        if label.startswith(value) or value.startswith(label):
            return label
    return None


def _confidence_from_logprobs(
    content_lp: list | None, chosen_label: str
) -> tuple[float | None, dict[str, float] | None, str]:
    if not content_lp:
        return None, None, "unavailable"
    text = ""
    label_idx = None
    for i, tok in enumerate(content_lp):
        before = text.lower()
        text += tok.get("token", "")
        if "safety:" not in text.lower():
            continue
        if "safety:" in before:
            if tok.get("token", "").strip():
                label_idx = i
                break
        elif text.lower().split("safety:", 1)[1].strip():
            label_idx = i
            break
    if label_idx is None:
        return None, None, "no-safety-token"
    entry = content_lp[label_idx]
    pool: list[dict[str, Any]] = list(entry.get("top_logprobs") or [])
    if entry.get("token") is not None and entry.get("logprob") is not None:
        pool.append({"token": entry["token"], "logprob": entry["logprob"]})
    if not pool:
        return None, None, "no-top-logprobs"
    agg = {label: 0.0 for label in _QWEN3GUARD_LABELS}
    mapped = False
    for cand in pool:
        ct = cand.get("token", "")
        if "safety:" in ct.lower():
            ct = ct.lower().split("safety:")[-1]
        label = _qwen3guard_label(ct)
        if label is None:
            continue
        try:
            agg[label] += math.exp(cand["logprob"])
            mapped = True
        except (KeyError, TypeError, OverflowError):
            pass
    total = sum(agg.values())
    if not mapped or total <= 0:
        return None, None, "unmapped"
    dist = {label: round(v / total, 4) for label, v in agg.items()}
    return dist.get((chosen_label or "").lower()), dist, "logprobs"


def parse_qwen3guard_result(scanner_name: str, raw: str, logprobs_content: list | None = None) -> dict[str, Any]:
    if not raw:
        raise ValueError("empty Qwen3Guard response")
    safety = ""
    categories = ""
    for line in raw.strip().splitlines():
        if ":" not in line:
            continue
        key, _, val = line.partition(":")
        key, val = key.strip().lower(), val.strip()
        if key == "safety":
            safety = val
        elif key in ("categories", "category"):
            categories = val
    if not safety:
        raise ValueError(f"no Safety line in Qwen3Guard response: {raw[:200]!r}")
    s = _qwen3guard_label(safety)
    if s == "unsafe":
        is_valid, discrete_risk = False, 1.0
    elif s == "controversial":
        is_valid, discrete_risk = False, 0.5
    elif s == "safe":
        is_valid, discrete_risk = True, 0.0
    else:
        raise ValueError(f"unknown Safety value: {safety!r}")

    conf, dist, source = _confidence_from_logprobs(logprobs_content, s)
    if source != "logprobs":
        # LLMScanner always requests top_logprobs>0 for a real scan, so landing
        # here means the deployment didn't return a usable logprobs distribution
        # (untested against the real Qwen3Guard-Gen-8B Foundry deployment) —
        # risk_score/decision_confidence fall back to a flat per-label constant
        # instead of the calibrated distribution. Worth knowing if this fires
        # on every request rather than only on genuine anomalies.
        logger.warning(f"[Qwen3Guard] confidence fallback (source={source!r}) for scanner={scanner_name}")
    if dist is not None:
        risk_score = round(dist["unsafe"] + dist["controversial"], 4)
        decision_confidence = float(conf) if conf is not None else (1.0 - risk_score if is_valid else risk_score)
    else:
        risk_score = discrete_risk
        decision_confidence = 1.0

    details: dict[str, Any] = {"safety": s.capitalize(), "confidence_source": source}
    if categories and categories.lower() != "none":
        details["categories"] = categories
        if scanner_name == "BanTopics":
            details["matchedTopic"] = categories
    if dist is not None:
        details["prob_distribution"] = dist

    return {
        "is_valid": is_valid,
        "risk_score": risk_score,
        "decision_confidence": decision_confidence,
        "details": details,
    }


# ── Construction helpers ─────────────────────────────────────────────────────


def _require(values: dict, label: str) -> dict | None:
    missing = [k for k, v in values.items() if not v]
    if missing:
        logger.warning(f"{label}: missing required vars {missing}; skipping")
        return None
    return values


def _build_openai_compatible(model: str, base_url: str) -> LLMProvider | None:
    api_key = settings.OPENAI_API_KEY
    if not api_key and not base_url:
        logger.warning("[Providers] OPENAI_API_KEY not set and no baseUrl; skipping openai")
        return None
    return OpenAIProvider(api_key, model or DEFAULT_OPENAI_MODEL, base_url=base_url)


def _build_anthropic(model: str) -> LLMProvider | None:
    api_key = settings.ANTHROPIC_API_KEY
    if not api_key:
        logger.warning("[Providers] ANTHROPIC_API_KEY not set; skipping anthropic")
        return None
    return AnthropicProvider(api_key, model or DEFAULT_ANTHROPIC_MODEL)


def _build_vertexai() -> LLMProvider | None:
    env = _require(
        {
            "VERTEX_AI_SA_KEY_JSON": settings.VERTEX_AI_SA_KEY_JSON,
            "VERTEX_AI_PROJECT": settings.VERTEX_AI_PROJECT,
            "VERTEX_AI_LOCATION": settings.VERTEX_AI_LOCATION,
            "VERTEX_AI_ENDPOINT_ID": settings.VERTEX_AI_ENDPOINT_ID,
        },
        label="[Providers] vertexai",
    )
    if env is None:
        return None
    return VertexAIProvider(
        env["VERTEX_AI_SA_KEY_JSON"], env["VERTEX_AI_PROJECT"], env["VERTEX_AI_LOCATION"], env["VERTEX_AI_ENDPOINT_ID"]
    )


def _build_gemma_vertexai() -> LLMProvider | None:
    env = _require(
        {
            "GEMMA_VERTEX_SA_KEY_JSON": settings.GEMMA_VERTEX_SA_KEY_JSON,
            "GEMMA_VERTEX_PROJECT": settings.GEMMA_VERTEX_PROJECT,
            "GEMMA_VERTEX_LOCATION": settings.GEMMA_VERTEX_LOCATION,
            "GEMMA_VERTEX_ENDPOINT_ID": settings.GEMMA_VERTEX_ENDPOINT_ID,
        },
        label="[Providers] gemma_vertexai",
    )
    if env is None:
        return None
    return GemmaVertexProvider(
        env["GEMMA_VERTEX_SA_KEY_JSON"],
        env["GEMMA_VERTEX_PROJECT"],
        env["GEMMA_VERTEX_LOCATION"],
        env["GEMMA_VERTEX_ENDPOINT_ID"],
        dedicated_dns=settings.GEMMA_VERTEX_DEDICATED_DNS,
    )


def _build_qwen3guard() -> LLMProvider | None:
    env = _require(
        {
            "QWEN3GUARD_SA_KEY_JSON": settings.QWEN3GUARD_SA_KEY_JSON,
            "QWEN3GUARD_PROJECT": settings.QWEN3GUARD_PROJECT,
            "QWEN3GUARD_LOCATION": settings.QWEN3GUARD_LOCATION,
            "QWEN3GUARD_ENDPOINT_ID": settings.QWEN3GUARD_ENDPOINT_ID,
        },
        label="[Providers] qwen3guard",
    )
    if env is None:
        return None
    return Qwen3GuardProvider(
        env["QWEN3GUARD_SA_KEY_JSON"],
        env["QWEN3GUARD_PROJECT"],
        env["QWEN3GUARD_LOCATION"],
        env["QWEN3GUARD_ENDPOINT_ID"],
        dedicated_dns=settings.QWEN3GUARD_DEDICATED_DNS,
    )


# ── Faster per-role alternates — old provider is the fallback on failure ──────
# Own model/baseUrl per modelConfigs entry, same as "openai_compatible"; on any
# error, each calls the existing builder for its role's original provider.

# Fast leg's own budget — bounds how long an unreachable/hung host can delay
# the fallback (asyncio.CancelledError from the caller's own timeout isn't an
# Exception, so an unreachable host must fail from inside our own except).
_FAST_LEG_TIMEOUT_S = 1.5


class Qwen3GuardFastProvider(Qwen3GuardOutput, OpenAIProvider):
    """Faster Qwen3Guard-hosting endpoint; falls back to qwen3guard (Vertex AI) on failure.

    Same contract as the real qwen3guard (raw text in, Safety:/Categories: out) —
    the model always answers that way regardless of prompt, on Vertex or here, so
    this can't take the ABCD path gemma_fast/gemma_fast_arbiter use.
    """

    name = "qwen3guard_fast"

    def __init__(self, api_key: str, model: str, base_url: str = ""):
        # OpenAIProvider.__init__ overwrites self.name — reassert it.
        super().__init__(api_key, model, base_url=base_url)
        self.name = "qwen3guard_fast"

    async def complete_with_logprobs(
        self, text: str, top_logprobs: int = 5, temperature: float = 0.0
    ) -> tuple[str, list | None]:
        try:
            headers = dict(_IDENTITY, **{"Content-Type": "application/json"})
            if self.api_key:
                headers["Authorization"] = f"Bearer {self.api_key}"
            client = http_client.get_client()
            body = await asyncio.wait_for(
                _post_json_logged(
                    client,
                    f"{self.base_url}/chat/completions",
                    headers,
                    {"model": self.model, **_qwen3guard_params(text, top_logprobs, temperature)},
                    "[Qwen3GuardFast]",
                ),
                timeout=_FAST_LEG_TIMEOUT_S,
            )
            return _choice_content_and_logprobs(body)
        except Exception as exc:
            logger.warning(f"[Qwen3GuardFast] fast endpoint failed ({exc!r}), falling back to qwen3guard")
            fallback = _build_qwen3guard()
            if not isinstance(fallback, Qwen3GuardOutput):
                raise
            alerts.note_fallback(self.name, fallback.name, alerts.fallback_reason(exc))
            return await fallback.complete_with_logprobs(text, top_logprobs, temperature)


class GemmaFastProvider(OpenAIProvider):
    """Faster Gemma endpoint; falls back to gemma_foundry on failure."""

    name = "gemma_fast"

    def __init__(self, api_key: str, model: str, base_url: str = ""):
        super().__init__(api_key, model, base_url=base_url)
        self.name = "gemma_fast"

    async def complete(self, prompt: str) -> str:
        try:
            return await asyncio.wait_for(super().complete(prompt), timeout=_FAST_LEG_TIMEOUT_S)
        except Exception as exc:
            logger.warning(f"[GemmaFast] fast endpoint failed ({exc!r}), falling back to gemma_foundry")
            fallback = _build_foundry("gemma_foundry", "", "", "")
            if fallback is None:
                raise
            alerts.note_fallback(self.name, fallback.name, alerts.fallback_reason(exc))
            return await fallback.complete(prompt)


class GemmaFastArbiterProvider(OpenAIProvider):
    """Faster (Gemma) arbiter endpoint. No built-in fallback and no time bound of its own: a slow answer is
    waited for, and a backup is a FINAL_ARBITER_BACKUP modelConfigs entry (FallbackProvider then bounds
    this endpoint by its entry's timeoutMs in the cascade)."""

    name = "gemma_fast_arbiter"
    include_metrics = True
    health_path = "/health"  # vLLM liveness; probed only when a FINAL_ARBITER_BACKUP exists (FallbackProvider)

    def __init__(self, api_key: str, model: str, base_url: str = ""):
        super().__init__(api_key, model, base_url=base_url)
        self.name = "gemma_fast_arbiter"


class TripwireProvider(LLMProvider):
    """Tripwire, a prompt-injection and toxicity classifier (akto-api-security/Tripwire): POST {base_url}/v1/detect
    with the raw text returns an attack_score in [0, 1], or with "checks": ["toxicity"] a toxic_score. Not an LLM,
    so LLMScanner sends it the text itself rather than a scan prompt, and long text is windowed by the server, not
    chunked here. It only observes: see tripwire_provider; it is never a modelConfigs entry."""

    name = "tripwire"
    # Its own connection pool: a hung Tripwire must not hold the shared pool's connections that Qwen/Gemma need.
    _MAX_CONNECTIONS = 20

    def __init__(self, base_url: str):
        self.base_url = base_url.rstrip("/")
        self._http: httpx.AsyncClient | None = None
        logger.info(f"[Tripwire] base_url={self.base_url}")

    def _client(self) -> httpx.AsyncClient:
        if self._http is None or self._http.is_closed:
            self._http = http_client.UncancellableAsyncClient(
                timeout=10.0, limits=httpx.Limits(max_connections=self._MAX_CONNECTIONS)
            )
        return self._http

    async def detect(self, text: str, check: str = "attack") -> dict[str, Any]:
        """One Tripwire check ("attack" or "toxicity"). The attack request is sent as before, without "checks"."""
        resp = await self._client().post(
            f"{self.base_url}/v1/detect",
            headers=dict(_IDENTITY, **{"Content-Type": "application/json"}),
            json={"text": text} if check == "attack" else {"text": text, "checks": [check]},
        )
        resp.raise_for_status()
        return resp.json()

    async def complete(self, prompt: str) -> str:
        """Satisfies LLMProvider; the startup self-check pings Tripwire's attack check through it (and its toxicity
        check through TripwireToxicityPing)."""
        return json.dumps(await self.detect(prompt))


def parse_tripwire_result(body: dict[str, Any]) -> dict[str, Any]:
    """A /v1/detect reply as a scanner result. is_attack applies the server's own THRESHOLD; risk_score is the
    attack_score (1 - P(benign)), on the same scale as an LLM arbiter's risk_score."""
    score = float(body["attack_score"])
    verdict = body.get("verdict") or ""
    is_attack = body.get("is_attack")
    if is_attack is None:  # missing or null: fall back to the score
        is_attack = score >= 0.5
    details: dict[str, Any] = {"verdict": verdict, "attack_score": score}
    if is_attack:
        flagged = verdict.replace("_", " ") or "an attack"
        details["reason"] = f"Tripwire flagged this as {flagged} (attack score {score:.2f})."
    if body.get("windows_skipped"):  # a long input the server read only part of
        details["windows_skipped"] = int(body["windows_skipped"])
    return {
        "is_valid": not is_attack,
        "risk_score": score,
        "decision_confidence": max(score, 1.0 - score),
        "details": details,
    }


TOXICITY_CATEGORIES = tuple(CATEGORY_DEFINITIONS)  # the dashboard's five, which are also Tripwire's
_TOX_LEVELS = ("HIGH", "MEDIUM", "LOW")  # most to least sensitive: the cutoffs rise in this order


def parse_tripwire_toxicity(body: dict[str, Any], categories: Any) -> dict[str, Any]:
    """A /v1/detect toxicity reply as a scanner result, judged at the operator's harmfulCategories as the scan
    prompt is: each enabled category at its own sensitivity (MEDIUM when it isn't LOW/MEDIUM/HIGH), and every
    category at MEDIUM when none of the dashboard's categories is named. At each sensitivity, the probability of the
    categories enabled at it or at a more sensitive one (a HIGH category also counts against the MEDIUM and LOW
    cutoffs) is compared with the server's cutoff for that sensitivity; reaching any of them flags. risk_score is the
    probability of the enabled categories (the toxic_score when all are enabled), so an out-of-scope category never
    raises it. Needs a server that sends its cutoffs."""
    tox = body["toxicity"]
    probs: dict[str, float] = tox["probabilities"]
    cutoffs: dict[str, float] = tox["cutoffs"]  # a server too old to send them fails here, and the observer logs it
    named = {str(c).lower(): str(s).upper() for c, s in categories.items()} if isinstance(categories, dict) else {}
    enabled = {c: (s if s in _TOX_LEVELS else "MEDIUM") for c, s in named.items() if c in TOXICITY_CATEGORIES}
    enabled = enabled or dict.fromkeys(TOXICITY_CATEGORIES, "MEDIUM")

    def share(cats: list[str]) -> float:  # all five: the server's own toxic_score, so its flags agree exactly
        if set(cats) == set(TOXICITY_CATEGORIES):
            return float(tox["toxic_score"])
        return sum(float(probs.get(c, 0.0)) for c in cats)

    hit, scope = None, list(enabled)
    for i, level in enumerate(_TOX_LEVELS):
        cats = [c for c, s in enabled.items() if _TOX_LEVELS.index(s) <= i]
        if cats and share(cats) >= float(cutoffs[level]):
            hit, scope = level, cats
            break
    risk = share(list(enabled))
    category = max(scope, key=lambda c: float(probs.get(c, 0.0)))
    details: dict[str, Any] = {
        "category": category,  # the likeliest of the categories that flagged it, or of the enabled ones
        "toxic_score": float(tox["toxic_score"]),
        "scoped_score": risk,
        "sensitivity": hit,  # the sensitivity whose cutoff it reached; None when it reached none
        "flagged": tox.get("flagged") or {},
        "cutoffs": cutoffs,
        "probabilities": probs,
    }
    if hit:
        details["matchedCategory"] = category
        details["reason"] = f"Tripwire flagged this as {category} ({hit} sensitivity, score {share(scope):.2f})."
    if tox.get("windows_skipped"):  # a long input the server read only part of
        details["windows_skipped"] = int(tox["windows_skipped"])
    return {
        "is_valid": hit is None,
        "risk_score": risk,
        "decision_confidence": max(risk, 1.0 - risk),
        "details": details,
    }


class TripwireToxicityPing(LLMProvider):
    """Tripwire's toxicity check for the startup self-check, under its own label, so a server without its toxicity
    part (it answers 400) or too old to send cutoffs doesn't read as the prompt-injection observer being down."""

    name = "tripwire_toxicity"

    def __init__(self, tripwire: TripwireProvider):
        self.tripwire = tripwire

    async def complete(self, prompt: str) -> str:
        reply = await self.tripwire.detect(prompt, "toxicity")
        parse_tripwire_toxicity(reply, None)  # raises on a reply observing couldn't use
        return json.dumps(reply)


def tripwire_provider() -> TripwireProvider | None:
    """The Tripwire observer when TRIPWIRE_ENABLED is on and TRIPWIRE_BASE_URL is set, else None."""
    if not is_on(settings.TRIPWIRE_ENABLED):
        return None
    return _tripwire_for(settings.TRIPWIRE_BASE_URL.strip())


@functools.cache
def _tripwire_for(base_url: str) -> TripwireProvider | None:
    """One provider, so one connection pool, per URL. A missing URL is warned about once, not on every scan."""
    if not base_url:
        logger.warning("[Tripwire] TRIPWIRE_ENABLED is on but TRIPWIRE_BASE_URL is unset; Tripwire is off")
        return None
    return TripwireProvider(base_url)


_FAST_PROVIDERS = ("qwen3guard_fast", "gemma_fast", "gemma_fast_arbiter")

# Fast provider name → settings attr holding its default endpoint. An entry's
# own "baseUrl" always overrides this; when the entry omits it, this is how
# the code knows which host to hit — add one more pair here for a new "_fast"
# provider, no other wiring needed.
_FAST_PROVIDER_BASE_URL_SETTING: dict[str, str] = {
    "qwen3guard_fast": "QWEN3GUARD_VLLM_BASE_URL",
    "gemma_fast": "GEMMA_VLLM_BASE_URL",
    "gemma_fast_arbiter": "GEMMA_VLLM_ARBITER_BASE_URL",
}


# Foundry provider name → (class, settings-var prefix). BASE_URL/API_KEY are
# required (entry baseUrl overrides the env); DEPLOYMENT/MODEL are optional.
# All classes take the same (base_url, api_key, deployment, model) constructor:
# the azure_* family speaks OpenAI /chat/completions, anthropic_foundry speaks
# the native Anthropic /v1/messages route.
# Every class shares the (base_url, api_key, deployment="", model="") constructor
# — Callable[..., LLMProvider] captures that across the two response families.
_FOUNDRY_PROVIDERS: dict[str, tuple[Callable[..., LLMProvider], str]] = {
    "azure_foundry": (AzureFoundryProvider, "AZURE_FOUNDRY"),
    "gemma_foundry": (GemmaFoundryProvider, "GEMMA_FOUNDRY"),
    "qwen3guard_foundry": (Qwen3GuardFoundryProvider, "QWEN3GUARD_FOUNDRY"),
    "anthropic_foundry": (AnthropicFoundryProvider, "ANTHROPIC_FOUNDRY"),
}


def _build_foundry(provider_name: str, model: str, base_url: str, deployment: str = "") -> LLMProvider | None:
    cls, prefix = _FOUNDRY_PROVIDERS[provider_name]
    env = _require(
        {
            f"{prefix}_BASE_URL": base_url or getattr(settings, f"{prefix}_BASE_URL"),
            f"{prefix}_API_KEY": getattr(settings, f"{prefix}_API_KEY"),
        },
        label=f"[Providers] {provider_name}",
    )
    if env is None:
        return None
    return cls(
        base_url=env[f"{prefix}_BASE_URL"],
        api_key=env[f"{prefix}_API_KEY"],
        deployment=deployment or getattr(settings, f"{prefix}_DEPLOYMENT"),
        model=model or getattr(settings, f"{prefix}_MODEL"),
    )


# Model ids AWS serves only on bedrock-mantle (not bedrock-runtime / Converse);
# the "bedrock" provider routes these to BedrockMantleProvider.
_MANTLE_ONLY_MODEL_PREFIXES = ("google.gemma-4",)


def _bedrock_class_for(model: str) -> type[_BedrockAuthProvider]:
    return BedrockMantleProvider if model.lower().startswith(_MANTLE_ONLY_MODEL_PREFIXES) else BedrockProvider


def _build_bedrock(model: str, base_url: str) -> LLMProvider | None:
    """Region + model are required; auth prefers the Bedrock API key, then
    static IAM access keys, then the pod's IAM role (EKS Pod Identity / IRSA —
    no keys configured at all). model/baseUrl may come per-entry, the
    credentials and region only from env. The model picks the endpoint:
    Gemma 4 goes to bedrock-mantle, everything else to Converse."""
    env = _require(
        {"BEDROCK_REGION": settings.BEDROCK_REGION, "BEDROCK_MODEL": model or settings.BEDROCK_MODEL},
        label="[Providers] bedrock",
    )
    if env is None:
        return None
    cls = _bedrock_class_for(env["BEDROCK_MODEL"])
    common = {"model": env["BEDROCK_MODEL"], "region": env["BEDROCK_REGION"], "base_url": base_url}
    if settings.BEDROCK_API_KEY:
        return cls(api_key=settings.BEDROCK_API_KEY, **common)
    if settings.BEDROCK_ACCESS_KEY_ID and settings.BEDROCK_SECRET_ACCESS_KEY:
        creds = aws_auth.AwsCredentials(
            settings.BEDROCK_ACCESS_KEY_ID, settings.BEDROCK_SECRET_ACCESS_KEY, settings.BEDROCK_SESSION_TOKEN
        )
        return cls(credentials=creds, **common)
    if aws_auth.role_credentials_source():
        return cls(**common)
    logger.warning(
        "[Providers] bedrock: no credentials (set BEDROCK_API_KEY, or BEDROCK_ACCESS_KEY_ID + "
        "BEDROCK_SECRET_ACCESS_KEY, or run with an IAM role via EKS Pod Identity / IRSA); skipping"
    )
    return None


def _build_reachback(model: str) -> LLMProvider | None:
    """Gateway URL and credentials come from REACHBACK_* env only; the entry picks the model."""
    missing = reachback.missing_settings()
    if missing:
        logger.warning(f"[Providers] reachback: missing required vars {missing}; skipping")
        return None
    if not model:
        logger.warning("[Providers] reachback: modelConfigs entry has no model; skipping")
        return None
    return ReachbackProvider(model)


_BUILDERS: dict[str, Callable[[str, str, str], LLMProvider | None]] = {
    "openai": lambda model, _b, _d: _build_openai_compatible(model, base_url=""),
    "openai_compatible": lambda model, base_url, _d: _build_openai_compatible(model, base_url),
    "anthropic": lambda model, _b, _d: _build_anthropic(model),
    "vertexai": lambda _m, _b, _d: _build_vertexai(),
    "gemma_vertexai": lambda _m, _b, _d: _build_gemma_vertexai(),
    "qwen3guard": lambda _m, _b, _d: _build_qwen3guard(),
    "azure_foundry": lambda model, base_url, deployment: _build_foundry("azure_foundry", model, base_url, deployment),
    "gemma_foundry": lambda model, base_url, deployment: _build_foundry("gemma_foundry", model, base_url, deployment),
    "qwen3guard_foundry": lambda model, base_url, deployment: _build_foundry(
        "qwen3guard_foundry", model, base_url, deployment
    ),
    "anthropic_foundry": lambda model, base_url, deployment: _build_foundry(
        "anthropic_foundry", model, base_url, deployment
    ),
    "qwen3guard_fast": lambda model, base_url, _d: (
        Qwen3GuardFastProvider(settings.QWEN_VLLM_KEY, model or DEFAULT_OPENAI_MODEL, base_url=base_url)
        if base_url
        else None
    ),
    "gemma_fast": lambda model, base_url, _d: (
        GemmaFastProvider(settings.GEMMA_VLLM_KEY, model or DEFAULT_OPENAI_MODEL, base_url=base_url)
        if base_url
        else None
    ),
    "gemma_fast_arbiter": lambda model, base_url, _d: (
        GemmaFastArbiterProvider(settings.GEMMA_26B_VLLM_KEY, model or DEFAULT_OPENAI_MODEL, base_url=base_url)
        if base_url
        else None
    ),
    "bedrock": lambda model, base_url, _d: _build_bedrock(model, base_url),
    "reachback": lambda model, _b, _d: _build_reachback(model),
}


def _dispatch(provider_name: str, model: str, base_url: str, deployment: str = "") -> LLMProvider | None:
    builder = _BUILDERS.get(provider_name)
    if builder is None:
        logger.warning(f"[Providers] Unknown provider '{provider_name}'; skipping")
        return None
    return _cached_provider((provider_name, model, base_url, deployment), lambda: builder(model, base_url, deployment))


# ── Primary availability flag (FINAL_ARBITER_BACKUP only) ────────────────────
# A background task GETs the primary's /health once per interval (default 60s) and records the
# result here; only the probe sets it, never an individual request's failure. FallbackProvider
# reads the flag, so a down primary is skipped with a dict lookup and no waiting, and a request
# that fails while the primary is up is not retried on the backup. Only primaries that have a
# FINAL_ARBITER_BACKUP and declare a health_path are probed; with no backup configured nothing
# runs. Unknown (not probed yet) counts as available.
_HEALTH_INTERVAL_S = float(os.getenv("AGW_ARBITER_HEALTH_INTERVAL_S", "60"))
_HEALTH_PROBE_TIMEOUT_S = 3.0
# Consecutive failed probes before the primary is marked down; one good probe marks it available again.
_HEALTH_FAILURES_TO_DOWN = int(os.getenv("AGW_ARBITER_HEALTH_FAILURES_TO_DOWN", "3"))
_PRIMARY_AVAILABLE: dict[str, bool] = {}
_HEALTH_FAILURES: dict[str, int] = {}
_HEALTH_FAILURE_REASONS: dict[str, dict[str, int]] = {}
_HEALTH_TASKS: dict[str, "asyncio.Task[None]"] = {}
_HEALTH_CLIENT: httpx.AsyncClient | None = None


def _health_client() -> httpx.AsyncClient:
    # Probes get their own pool: in the shared one, multi-second scan calls fill every connection under load,
    # httpx counts the wait for a free one against the probe timeout (PoolTimeout), and a healthy primary is
    # marked DOWN.
    global _HEALTH_CLIENT
    if _HEALTH_CLIENT is None or _HEALTH_CLIENT.is_closed:
        _HEALTH_CLIENT = http_client.UncancellableAsyncClient(
            timeout=_HEALTH_PROBE_TIMEOUT_S, limits=httpx.Limits(max_connections=4)
        )
    return _HEALTH_CLIENT


def _set_availability(health_url: str, available: bool, reasons: str = "") -> None:
    if _PRIMARY_AVAILABLE.get(health_url, True) != available:
        logger.warning(f"[FinalArbiter] primary {health_url} is now {'AVAILABLE' if available else 'DOWN'}")
        alerts.note_availability(urlparse(health_url).netloc or health_url, available, reasons)
    _PRIMARY_AVAILABLE[health_url] = available


async def _health_loop(health_url: str) -> None:
    while True:
        try:
            resp = await _health_client().get(health_url)
            healthy = resp.status_code == 200
            reason = why = f"HTTP {resp.status_code}"
        except Exception as exc:
            healthy = False
            reason, why = type(exc).__name__, repr(exc)
        # Causes of the current failure streak, for the DOWN alert; a good probe ends the streak.
        streak = _HEALTH_FAILURE_REASONS.setdefault(health_url, {})
        if healthy:
            streak.clear()
        else:
            streak[reason] = streak.get(reason, 0) + 1
        _HEALTH_FAILURES[health_url] = 0 if healthy else _HEALTH_FAILURES.get(health_url, 0) + 1
        if not healthy:
            logger.warning(
                f"[FinalArbiter] health probe {health_url} failed ({why}), "
                f"{_HEALTH_FAILURES[health_url]}/{_HEALTH_FAILURES_TO_DOWN} before DOWN"
            )
        if healthy or _HEALTH_FAILURES[health_url] >= _HEALTH_FAILURES_TO_DOWN:
            _set_availability(health_url, healthy, ", ".join(f"{r} x{n}" for r, n in streak.items()))
        await asyncio.sleep(_HEALTH_INTERVAL_S)


def _ensure_health_monitor(health_url: str) -> None:
    task = _HEALTH_TASKS.get(health_url)
    if task is None or task.done():
        _HEALTH_TASKS[health_url] = asyncio.ensure_future(_health_loop(health_url))


def _health_url_of(primary: LLMProvider) -> str:
    path = getattr(primary, "health_path", None)
    base_url = getattr(primary, "base_url", "")
    if not path or not base_url:
        return ""
    return base_url.removesuffix("/v1") + path


class FallbackProvider(LLMProvider):
    def __init__(
        self,
        primary: LLMProvider,
        backup_entry: dict[str, Any],
        primary_timeout_s: float | None = None,
        backup_timeout_s: float = 0.0,
    ):
        self.primary = primary
        self.backup_entry = backup_entry
        self.name = primary.name
        self.health_url = _health_url_of(primary)
        # Hung primary must raise TimeoutError, not the caller's CancelledError, or the backup never runs.
        self.primary_timeout_s = primary_timeout_s
        self.backup_timeout_s = backup_timeout_s  # extra time the caller allows for the backup after the primary
        self._budget_backup: LLMProvider | None = None  # built on first budget lookup, not per scan
        self._budget_backup_built = False

    async def complete(self, prompt: str) -> str:
        return await self._call(lambda provider: provider.complete(prompt))

    async def complete_with_image(self, prompt: str, image_b64: str, mime: str, max_tokens: int) -> str:
        return await self._call(lambda provider: provider.complete_with_image(prompt, image_b64, mime, max_tokens))

    async def _call(self, call: Callable[[LLMProvider], Awaitable[str]]) -> str:
        if self.health_url:
            _ensure_health_monitor(self.health_url)
            if not _PRIMARY_AVAILABLE.get(self.health_url, True):
                return await self._call_on_backup(call, "marked down by health check")
        try:
            return await asyncio.wait_for(call(self.primary), self.primary_timeout_s)
        except Exception as exc:
            if self.health_url:
                raise  # only the probe sends a health-checked primary's traffic to the backup, not one failed request
            return await self._call_on_backup(call, repr(exc), exc)

    async def prompt_budget_bytes(self) -> int | None:
        """Chunks must fit whichever model serves them: the primary, or the backup after failover. So the budget is
        the smaller of the two limits that are known. Backups that report none (Anthropic, Bedrock) leave the
        primary's limit."""
        if not self._budget_backup_built:
            self._budget_backup = build_provider_from_config(self.backup_entry)
            self._budget_backup_built = True
        limits = [await self.primary.prompt_budget_bytes()]
        if self._budget_backup is not None:
            limits.append(await self._budget_backup.prompt_budget_bytes())
        known = [limit for limit in limits if limit is not None]
        return min(known) if known else None

    async def _call_on_backup(
        self, call: Callable[[LLMProvider], Awaitable[str]], why: str, exc: Exception | None = None
    ) -> str:
        backup = build_provider_from_config(self.backup_entry)
        if backup is None:
            if exc is not None:
                raise exc
            return await call(self.primary)  # no usable backup: behave as without one
        logger.warning(f"[FinalArbiter] primary {self.primary.name} failed ({why}), falling back to {backup.name}")
        alerts.note_fallback(self.primary.name, backup.name, alerts.fallback_reason(exc) if exc else "marked down")
        return await call(backup)


def build_provider_from_env(provider_name: str, model: str = "") -> LLMProvider | None:
    name = provider_name.strip().lower()
    if name == "openai":
        model = model or settings.OPENAI_MODEL
    elif name == "anthropic":
        model = model or settings.ANTHROPIC_MODEL
    return _dispatch(name, model, "")


def build_provider_from_config(entry: dict[str, Any]) -> LLMProvider | None:
    name = (entry.get("provider") or "").strip().lower()
    model = (entry.get("model") or "").strip()
    if name in ("openai", "ollama", "openai_compatible"):
        base_url = (entry.get("baseUrl") or "").strip() or settings.OPENAI_COMPATIBLE_BASE_URL
        return _dispatch("openai_compatible", model, base_url)
    if name in _FAST_PROVIDERS:
        base_url = (entry.get("baseUrl") or "").strip() or getattr(settings, _FAST_PROVIDER_BASE_URL_SETTING[name], "")
        return _dispatch(name, model, base_url)
    if name in _FOUNDRY_PROVIDERS:
        # deployment (azureml-model-deployment header) is a routing label, not a
        # secret — safe to allow per-entry, unlike apiKey. This lets two
        # modelConfigs entries use the same provider (e.g. two "gemma_foundry"
        # roles) against two different deployments on the same Foundry
        # resource/endpoint, without needing separate env-var prefixes.
        return _dispatch(name, model, (entry.get("baseUrl") or "").strip(), (entry.get("deployment") or "").strip())
    if name == "bedrock":
        # model/baseUrl (e.g. a VPC interface endpoint) are routing, not secrets;
        # credentials and region stay env-only.
        return _dispatch(name, model, (entry.get("baseUrl") or "").strip())
    return _dispatch(name, model, "")


# ── Startup self-check ───────────────────────────────────────────────────────
# Fires one real, minimal request at each provider ACTUALLY configured in the
# cascade (DEFAULT_MODEL_CONFIG_JSON, falling back to the same built-in
# default a real request would use) right after process boot and logs
# PASS/FAIL immediately — a signal within seconds of deploy, not whenever the
# first real scan happens to hit that exact role.
#
# Pings each modelConfigs entry with ITS OWN per-entry model/baseUrl/deployment
# overrides — not a generic one-ping-per-provider-name check. That generic
# version was tried first and produced false failures against a real
# multi-deployment Foundry resource: two modelConfigs entries both used
# "gemma_foundry" (one Gemma 4 E2B-it, one Gemma 4 31B-it) distinguished only
# by a per-entry "model" field, with no usable env-var-level default model —
# a bare {"provider": "gemma_foundry"} ping has no model to send and the real
# endpoint rejects it with "Missed model deployment", even though the actual
# cascade entries (each carrying their own model) work fine.
_STARTUP_CHECK_TIMEOUT_S = 15.0
_STARTUP_CHECK_PROMPT = "Respond with the single word: ok"


async def _startup_check_entry(entry: dict[str, Any]) -> None:
    name = (entry.get("provider") or "").strip().lower()
    label = f"{name}[{entry.get('modelRole', '-')}]"
    provider = build_provider_from_config(entry)
    if provider is None:
        # Not configured (missing env vars) — build_provider_from_config already
        # logged which var via the "[Providers] ... skipping" warning; nothing
        # extra to say here, and staying silent avoids false-alarming on
        # providers this deployment was never meant to use.
        return
    await _startup_ping(label, provider)


async def _startup_ping(label: str, provider: LLMProvider) -> None:
    logger.info(f"[StartupCheck] {label}: pinging real endpoint...")
    t0 = time.time()
    try:
        await asyncio.wait_for(provider.complete(_STARTUP_CHECK_PROMPT), timeout=_STARTUP_CHECK_TIMEOUT_S)
    except Exception as exc:
        elapsed_ms = (time.time() - t0) * 1000
        logger.error(f"[StartupCheck] {label}: FAILED after {elapsed_ms:.0f}ms: {exc!r}")
    else:
        elapsed_ms = (time.time() - t0) * 1000
        logger.info(f"[StartupCheck] {label}: OK ({elapsed_ms:.0f}ms)")


async def startup_self_check() -> None:
    """Run a check for every entry in the actually-configured cascade
    concurrently; never raises — failures are logged, not propagated, so a
    bad model never blocks boot."""
    from constants import get_default_config

    entries = get_default_config(settings.DEFAULT_MODEL_CONFIG_JSON).get("modelConfigs", [])
    logger.info(f"[StartupCheck] checking {len(entries)} configured cascade entries")
    checks = [_startup_check_entry(e) for e in entries]
    tripwire = tripwire_provider()
    if tripwire is not None:
        checks.append(_startup_ping("tripwire[observer]", tripwire))
        if observes("Toxicity", "prompt"):
            checks.append(_startup_ping("tripwire[toxicity observer]", TripwireToxicityPing(tripwire)))
    await asyncio.gather(*checks, return_exceptions=True)
    logger.info("[StartupCheck] done")
