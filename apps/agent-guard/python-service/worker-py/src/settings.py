"""Worker configuration.

Cloudflare Python Workers receive bindings/secrets on the `env` object passed
to on_fetch (`settings.init`). Portable deployments read the same fields from
`os.environ` via `settings.init_from_env`.
"""

import logging
import os

logger = logging.getLogger(__name__)

DEFAULT_DATABASE_ABSTRACTOR_URL = "https://ultron.akto.io"


def is_on(value: str | None) -> bool:
    """An on/off switch's value read as on: "1", "true", "yes" or "on", in any case, surrounding spaces ignored."""
    return (value or "").strip().lower() in ("1", "true", "yes", "on")


def _read_env(name: str) -> str | None:
    """An environment variable's value. When <name>_FILE is set, the contents of that file instead, without
    trailing whitespace (secrets mounted as files). A file that is missing (normal for a provider that isn't used)
    or unreadable is logged and reads as unset: falling back to the plain variable would hide a broken mount."""
    path = os.environ.get(f"{name}_FILE", "").strip()
    if not path:
        return os.environ.get(name)
    try:
        with open(path, encoding="utf-8") as f:
            return f.read().rstrip()
    except FileNotFoundError:
        logger.info("%s is unset: %s does not exist", name, path)
        return None
    except (OSError, UnicodeDecodeError) as e:
        logger.error("%s_FILE could not be read: %s", name, e)
        return None


_FIELDS = (
    # OpenAI / openai-compatible
    "OPENAI_API_KEY",
    "OPENAI_MODEL",
    "OPENAI_COMPATIBLE_BASE_URL",
    # Anthropic
    "ANTHROPIC_API_KEY",
    "ANTHROPIC_MODEL",
    # Vertex (generic)
    "VERTEX_AI_SA_KEY_JSON",
    "VERTEX_AI_PROJECT",
    "VERTEX_AI_LOCATION",
    "VERTEX_AI_ENDPOINT_ID",
    # Gemma on Vertex
    "GEMMA_VERTEX_SA_KEY_JSON",
    "GEMMA_VERTEX_PROJECT",
    "GEMMA_VERTEX_LOCATION",
    "GEMMA_VERTEX_ENDPOINT_ID",
    "GEMMA_VERTEX_DEDICATED_DNS",
    # Qwen3Guard on Vertex
    "QWEN3GUARD_SA_KEY_JSON",
    "QWEN3GUARD_PROJECT",
    "QWEN3GUARD_LOCATION",
    "QWEN3GUARD_ENDPOINT_ID",
    "QWEN3GUARD_DEDICATED_DNS",
    # Azure AI Foundry — generic (any OpenAI-compatible Foundry deployment)
    "AZURE_FOUNDRY_BASE_URL",
    "AZURE_FOUNDRY_API_KEY",
    "AZURE_FOUNDRY_DEPLOYMENT",
    "AZURE_FOUNDRY_MODEL",
    # Gemma on Azure Foundry
    "GEMMA_FOUNDRY_BASE_URL",
    "GEMMA_FOUNDRY_API_KEY",
    "GEMMA_FOUNDRY_DEPLOYMENT",
    "GEMMA_FOUNDRY_MODEL",
    # Qwen3Guard on Azure Foundry
    "QWEN3GUARD_FOUNDRY_BASE_URL",
    "QWEN3GUARD_FOUNDRY_API_KEY",
    "QWEN3GUARD_FOUNDRY_DEPLOYMENT",
    "QWEN3GUARD_FOUNDRY_MODEL",
    # Anthropic (Claude) on Azure Foundry — native /anthropic Messages route
    "ANTHROPIC_FOUNDRY_BASE_URL",
    "ANTHROPIC_FOUNDRY_API_KEY",
    "ANTHROPIC_FOUNDRY_DEPLOYMENT",
    "ANTHROPIC_FOUNDRY_MODEL",
    # AWS Bedrock (Converse API). Auth: BEDROCK_API_KEY (Bearer) wins; else
    # IAM BEDROCK_ACCESS_KEY_ID + BEDROCK_SECRET_ACCESS_KEY (+ optional
    # BEDROCK_SESSION_TOKEN), SigV4-signed.
    "BEDROCK_REGION",
    "BEDROCK_MODEL",
    "BEDROCK_API_KEY",
    "BEDROCK_ACCESS_KEY_ID",
    "BEDROCK_SECRET_ACCESS_KEY",
    "BEDROCK_SESSION_TOKEN",
    # Seconds before expiry to refresh pod IAM-role credentials (EKS Pod
    # Identity / IRSA). Default 1800 (30 min); capped at half their lifetime.
    "BEDROCK_CREDENTIALS_REFRESH_MARGIN_SEC",
    # Reach-back gateway ("reachback" provider, POST /reachback/test). Azure AD token
    # (TENANT/CLIENT_ID/SCOPE/THUMBPRINT + SPN key file) and mTLS (cert/key/CA
    # files) are both required — see reachback.py.
    "REACHBACK_BASE_URL",
    "REACHBACK_TENANT",
    "REACHBACK_CLIENT_ID",
    "REACHBACK_SCOPE",
    "REACHBACK_THUMBPRINT",
    "REACHBACK_SPN_KEY_FILE",
    "REACHBACK_MTLS_CERT_FILE",
    "REACHBACK_MTLS_KEY_FILE",
    "REACHBACK_CA_FILE",
    # Image OCR (POST /ocr) reads OCR_MODEL_CONFIG_JSON and the OCR_* variables its entries name through
    # env_value() instead: the config decides which variables exist (see ocr.py).
    # Integrations
    "SLACK_WEBHOOK_URL",
    "DATABASE_ABSTRACTOR_SERVICE_URL",
    # Per-deployment cascade default modelMap (JSON). Empty → built-in default.
    "DEFAULT_MODEL_CONFIG_JSON",
    # Model for post-verdict enrichment (/guardrails/llm/async, /scan enrichment=reason), same JSON
    # shape. Empty → those calls use the core model exactly as before (see get_enrichment_config).
    "ENRICHMENT_MODEL_CONFIG_JSON",
    "SCANNER_RESPONSE_FORMAT",
    # PromptInjection input-side rules: "v1" (default) or "v2" (prompts/prompt_injection.py).
    "PROMPT_INJECTION_PROMPT_VERSION",
    # Portable anonymizer service URL (e.g. http://anonymizer:8093).
    "ANONYMIZER_URL",
    # --- Per-scanner semantic cache (Redis vector store + embedder service) ---
    # CACHE_MODE: off | observe | decide (default observe; see cache.py).
    # CACHE_SHADOW_ENABLED is a back-compat alias: true/1 → observe.
    "CACHE_MODE",
    "CACHE_SHADOW_ENABLED",
    # CACHE_DISTANCE_THRESHOLD: safe (is_valid=True) match tolerance (default 0.15).
    # CACHE_BLOCK_DISTANCE_THRESHOLD: blocked (is_valid=False) match tolerance
    #   (default 0.0 = blocks never served). COSINE distance of identical text is
    #   ~1e-7, so use a small epsilon like 1e-4 to serve blocks only on exact repeat.
    "CACHE_DISTANCE_THRESHOLD",
    "CACHE_BLOCK_DISTANCE_THRESHOLD",
    "CACHE_TTL_SECONDS",
    # Portable embedder service URL (e.g. http://embedder:8094).
    "EMBEDDER_URL",
    # Redis with the RediSearch module (e.g. redis://redis:6379, rediss://... on Azure).
    "REDIS_URL",
    "CACHE_REDIS_INDEX",
    # Separate webhook for cache shadow/served alerts (keeps SLACK_WEBHOOK_URL clean).
    "CACHE_SHADOW_SLACK_WEBHOOK_URL",
    # Separate webhook for model-fallback alerts (a primary model failed and its backup answered).
    "FALLBACK_SLACK_WEBHOOK_URL",
    # INTENT_SCOPE_DISTANCE: still used by the semantic verdict cache's
    # cache-neighbour check (cache.py) — unrelated to the multi-class classifier.
    "INTENT_SCOPE_DISTANCE",
    # Max chunks used by payload.normalize() for the semantic cache's canonical
    # text (cache.py only — unrelated to intent/segmenter.py's unit extraction).
    "INTENT_MAX_CHUNKS",
    "DATABASE_ABSTRACTOR_SERVICE_TOKEN",
    # Seconds between metric pushes to database-abstractor. Default 60s.
    "METRICS_PUSH_INTERVAL_SEC",
    # Default endpoint for each "_fast" provider (providers.py); a modelConfigs
    # entry's own "baseUrl" overrides this per-request.
    "QWEN3GUARD_VLLM_BASE_URL",
    "GEMMA_VLLM_BASE_URL",
    "GEMMA_VLLM_ARBITER_BASE_URL",
    # Tripwire prompt-injection classifier: when TRIPWIRE_ENABLED is on ("true"/"1"/"yes"/"on") it observes
    # every PromptInjection input scan (POST {TRIPWIRE_BASE_URL}/v1/detect). The server has no auth of its
    # own, so the URL must be internal only.
    "TRIPWIRE_ENABLED",
    "TRIPWIRE_CONTEXT_SHADOW",
    "TRIPWIRE_BASE_URL",
    # With TRIPWIRE_ENABLED also on, Tripwire's toxicity check observes every Toxicity input scan too (same URL;
    # the server needs its toxicity part, so not TOXICITY=0). Off by default.
    "TRIPWIRE_TOXICITY_ENABLED",
    # Milliseconds to wait for Tripwire's answer before dropping it (default 5000). The scan never waits for it:
    # a later answer only delays storing that scan's results.
    "TRIPWIRE_TIMEOUT_MS",
    # Azure Blob Storage container URL with a SAS token that can create blobs; each Tripwire answer is stored
    # there as one JSON file (alerts.store_tripwire_result). Include text for disagreements and joint
    # Tripwire and Gemma prompt-injection flags. Failed-open scans omit text. Never log the URL.
    "TRIPWIRE_RESULTS_BLOB_URL",
    # Per-"_fast"-provider auth (sent as Authorization: Bearer) — one key per
    # container, matching the base URLs above.
    "QWEN_VLLM_KEY",
    "GEMMA_VLLM_KEY",
    "GEMMA_26B_VLLM_KEY",
)


class Settings:
    # Declared for mypy only — __init__ below is the actual runtime source of
    # truth, setting these (and only these, per _FIELDS) via setattr.
    OPENAI_API_KEY: str
    OPENAI_MODEL: str
    OPENAI_COMPATIBLE_BASE_URL: str
    ANTHROPIC_API_KEY: str
    ANTHROPIC_MODEL: str
    VERTEX_AI_SA_KEY_JSON: str
    VERTEX_AI_PROJECT: str
    VERTEX_AI_LOCATION: str
    VERTEX_AI_ENDPOINT_ID: str
    GEMMA_VERTEX_SA_KEY_JSON: str
    GEMMA_VERTEX_PROJECT: str
    GEMMA_VERTEX_LOCATION: str
    GEMMA_VERTEX_ENDPOINT_ID: str
    GEMMA_VERTEX_DEDICATED_DNS: str
    QWEN3GUARD_SA_KEY_JSON: str
    QWEN3GUARD_PROJECT: str
    QWEN3GUARD_LOCATION: str
    QWEN3GUARD_ENDPOINT_ID: str
    QWEN3GUARD_DEDICATED_DNS: str
    AZURE_FOUNDRY_BASE_URL: str
    AZURE_FOUNDRY_API_KEY: str
    AZURE_FOUNDRY_DEPLOYMENT: str
    AZURE_FOUNDRY_MODEL: str
    GEMMA_FOUNDRY_BASE_URL: str
    GEMMA_FOUNDRY_API_KEY: str
    GEMMA_FOUNDRY_DEPLOYMENT: str
    GEMMA_FOUNDRY_MODEL: str
    QWEN3GUARD_FOUNDRY_BASE_URL: str
    QWEN3GUARD_FOUNDRY_API_KEY: str
    QWEN3GUARD_FOUNDRY_DEPLOYMENT: str
    QWEN3GUARD_FOUNDRY_MODEL: str
    ANTHROPIC_FOUNDRY_BASE_URL: str
    ANTHROPIC_FOUNDRY_API_KEY: str
    ANTHROPIC_FOUNDRY_DEPLOYMENT: str
    ANTHROPIC_FOUNDRY_MODEL: str
    BEDROCK_REGION: str
    BEDROCK_MODEL: str
    BEDROCK_API_KEY: str
    BEDROCK_ACCESS_KEY_ID: str
    BEDROCK_SECRET_ACCESS_KEY: str
    BEDROCK_SESSION_TOKEN: str
    BEDROCK_CREDENTIALS_REFRESH_MARGIN_SEC: str
    REACHBACK_BASE_URL: str
    REACHBACK_TENANT: str
    REACHBACK_CLIENT_ID: str
    REACHBACK_SCOPE: str
    REACHBACK_THUMBPRINT: str
    REACHBACK_SPN_KEY_FILE: str
    REACHBACK_MTLS_CERT_FILE: str
    REACHBACK_MTLS_KEY_FILE: str
    REACHBACK_CA_FILE: str
    SLACK_WEBHOOK_URL: str
    FALLBACK_SLACK_WEBHOOK_URL: str
    DATABASE_ABSTRACTOR_SERVICE_URL: str
    DEFAULT_MODEL_CONFIG_JSON: str
    ENRICHMENT_MODEL_CONFIG_JSON: str
    SCANNER_RESPONSE_FORMAT: str
    PROMPT_INJECTION_PROMPT_VERSION: str
    ANONYMIZER_URL: str
    DATABASE_ABSTRACTOR_SERVICE_TOKEN: str
    METRICS_PUSH_INTERVAL_SEC: str
    QWEN3GUARD_VLLM_BASE_URL: str
    GEMMA_VLLM_BASE_URL: str
    GEMMA_VLLM_ARBITER_BASE_URL: str
    TRIPWIRE_ENABLED: str
    TRIPWIRE_CONTEXT_SHADOW: str
    TRIPWIRE_BASE_URL: str
    TRIPWIRE_TOXICITY_ENABLED: str
    TRIPWIRE_TIMEOUT_MS: str
    TRIPWIRE_RESULTS_BLOB_URL: str
    QWEN_VLLM_KEY: str
    GEMMA_VLLM_KEY: str
    GEMMA_26B_VLLM_KEY: str

    def __init__(self):
        for f in _FIELDS:
            setattr(self, f, "")
        self._loaded = False
        self._env = None  # the Worker env binding, once init() has seen one

    def _apply(self, values: dict[str, str]) -> None:
        for f in _FIELDS:
            setattr(self, f, values.get(f, ""))
        self._loaded = True

    def init(self, env) -> None:
        """Populate from the Worker `env` binding object (idempotent)."""
        if self._loaded:
            return
        self._env = env
        values = {}
        for f in _FIELDS:
            v = getattr(env, f, None)
            values[f] = "" if v is None else str(v)
        self._apply(values)

    def init_from_env(self) -> None:
        """Populate from process environment (idempotent)."""
        if self._loaded:
            return
        self._apply({f: _read_env(f) or "" for f in _FIELDS})

    def env_value(self, name: str) -> str:
        """Any variable by name, for settings that config names rather than code (OCR_*): from the Worker env
        once init() has seen one, else the process environment."""
        value = getattr(self._env, name, None) if self._env is not None else _read_env(name)
        return "" if value is None else str(value)

    def database_abstractor_url(self) -> str:
        """DATABASE_ABSTRACTOR_SERVICE_URL without its trailing slash, else Akto's hosted one."""
        return (self.DATABASE_ABSTRACTOR_SERVICE_URL or "").strip().rstrip("/") or DEFAULT_DATABASE_ABSTRACTOR_URL


settings = Settings()
