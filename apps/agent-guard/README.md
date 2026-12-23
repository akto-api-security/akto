# Agent Guard

LLM guardrail scanning: cascade models (Vertex, Azure AI Foundry or AWS Bedrock) + local scanners + Presidio anonymization.

| Doc | Contents |
|-----|----------|
| [ENV.md](ENV.md) | Environment variables (one `.env` file) |
| [PRODUCTION.md](PRODUCTION.md) | **Legacy ONNX executor** (`:8092`, existing deployments) |
| [deploy/azure.md](deploy/azure.md) | Azure Container Apps (Portal + CLI setup) |

## Quick start (Docker)

```bash
cd apps/agent-guard
cp .env.example .env          # see ENV.md
docker compose up -d --build
make smoke                    # http://127.0.0.1:8090
```

Services: **worker** `:8090` (scan API), **anonymizer** `:8093` (internal, Presidio).

> **Legacy ONNX deployments** still on `aktosecurity/akto-agent-guard-executor` (`:8092`) → see [PRODUCTION.md](PRODUCTION.md).

## API

Base URL: `http://127.0.0.1:8090` (docker) or `https://<worker>.workers.dev` (Cloudflare).

```bash
# Health
curl -s localhost:8090/health

# Single scan
curl -s -X POST localhost:8090/scan \
  -H 'content-type: application/json' \
  -d '{"scanner_name":"BanSubstrings","text":"confidential","config":{"substrings":["confidential"]}}'

# Batch
curl -s -X POST localhost:8090/scan/batch \
  -H 'content-type: application/json' \
  -d '[{"scanner_name":"Secrets","text":"AKIAIOSFODNN7EXAMPLE"}]'

# OCR an image (providers from OCR_MODEL_CONFIG_JSON, see ENV.md)
{ printf '{"image_b64":"'; base64 -w0 screenshot.png; printf '"}'; } |
  curl -s -X POST localhost:8090/ocr -H 'content-type: application/json' -d @-

# Anonymize (via worker)
curl -s -X POST localhost:8090/scan \
  -H 'content-type: application/json' \
  -d '{"scanner_name":"Anonymize","text":"email john@example.com"}'
```

**Scanners:** `BanSubstrings`, `Secrets`, `TokenLimit` (local); `PromptInjection`, `BanTopics`, `Toxicity`, `Gibberish`, `BanCode` (cascade, needs Vertex, Azure Foundry or Bedrock creds); `Anonymize` (proxies to anonymizer).

**Cascade model providers** (used in `modelConfigs` / `DEFAULT_MODEL_CONFIG_JSON`): `qwen3guard`, `gemma_vertexai`, `vertexai` (GCP Vertex dedicated endpoints); `qwen3guard_foundry`, `gemma_foundry`, `azure_foundry` (Azure AI Foundry managed-compute endpoints, OpenAI-compatible); `anthropic`, `openai`, `openai_compatible`; `bedrock` (any AWS Bedrock model via the Converse API; Gemma 4 models are routed to Bedrock's `bedrock-mantle` endpoint). Foundry needs `*_FOUNDRY_BASE_URL` + `*_FOUNDRY_API_KEY` per provider; Bedrock needs `BEDROCK_REGION` plus `BEDROCK_API_KEY` or IAM keys (see [ENV.md](ENV.md)), e.g. `{"provider": "bedrock", "model": "us.anthropic.claude-haiku-4-5-20251001-v1:0", "modelRole": "FINAL_ARBITER", "timeoutMs": 30000}`.

**Tripwire** (`TRIPWIRE_ENABLED=true` + `TRIPWIRE_BASE_URL`): a prompt-injection classifier ([akto-api-security/Tripwire](https://github.com/akto-api-security/Tripwire)) that only observes: it never changes a verdict. It runs on every PromptInjection input scan from any source, whatever its `modelConfigs`, starting alongside the cascade, and the scan never waits for it. Its verdict is in `details.tripwire` if it answered before the verdict, and, with `storeAllResults`, in the stored model results once it answers (within `TRIPWIRE_TIMEOUT_MS` of the scan's start, default 5000 ms). With `TRIPWIRE_RESULTS_BLOB_URL` (an Azure Blob Storage container URL with a SAS token), every answer is also stored there as one JSON file: Tripwire's verdict next to the scan's, plus the prompt text when the two disagree or when Tripwire and Gemma both flag a prompt-injection attack. Failed-open scans never include prompt text. For toxicity, only disagreements include text. The container therefore holds customer prompts: keep it in the customer's region, with tight access and a lifecycle rule. It is not a `modelConfigs` provider. With `TRIPWIRE_TOXICITY_ENABLED=true` as well, Tripwire's toxicity check observes every Toxicity input scan in the same way (same URL; the Tripwire server needs its toxicity part and must send its `cutoffs`, Tripwire #11 or later). It is judged at the scan's `harmfulCategories`, each enabled category at its own sensitivity (every category at MEDIUM when none is set). At each sensitivity, the probability of the categories enabled at it or at a more sensitive one is compared with Tripwire's cutoff for that sensitivity; reaching any of them flags. Its blob records go under `toxicity/` and carry the toxic score, the enabled categories' share of it, the category, the sensitivity that flagged it, the server's flags, cutoffs and probabilities, and the scan's `harmfulCategories`, so any other rule can be checked later.

**Agent context shadow** (inference off by default). Guardrails automatically forwards recognized
agent context on prompt injection scans. No Guardrails environment variable is required.
Set `TRIPWIRE_CONTEXT_SHADOW=true` only on Agent Guard alongside the existing Tripwire observer and blob
settings. To stop extra inference, unset the flag on Agent Guard and restart it.
The extra call uses the same Tripwire URL and can increase GPU load. Start with a small deployment and monitor
baseline latency, overload responses and shadow coverage.

- The gateway normalizes `x-<integration>-hook` events across connectors. A new connector can send
  `user_prompt`, `tool_call`, `tool_result` or `assistant_response`. Existing aliases include Cursor’s
  `beforeSubmitPrompt`, Codex’s `PreToolUse` and Gemini’s `BeforeTool`. Tool and MCP server names are optional.
  Without a hook, the gateway can recognize JSON-RPC tools/call, tagged tool calls and unambiguous
  user-only text messages. Mixed-role chat envelopes and unknown events fall back to the original scan.
  Agent Guard stores the integration label alongside the comparison and excludes it from Qwen input.
  Session, device and user identifiers are excluded from the new fields. The event describes the channel
  and does not grant permission. No previous turn is stored or retrieved.
- Only existing PromptInjection input scans with a successful baseline observer and configured blob storage
  are eligible. User prompts and tool calls use the original scanner text as `state.content`. Missing
  context keeps the original path. Tool results and assistant responses do not trigger Qwen.
  Cache hits, skipped policies and prefilters can reduce coverage. Shadow verdicts never enter the cache.
- A background task adds `context_shadow` to the baseline blob. Compare `tripwire.is_attack` and
  `context_shadow.is_attack` only for `status=ok`. The other statuses are `busy` (two active comparisons
  per process), `timeout` and `error`. Blob upload can be delayed by one extra Tripwire timeout.
  No additional prompt text is retained on a shadow-only disagreement. Review labeled examples to measure
  accuracy. Agreement with the production scanner alone does not establish correctness.


**Multilingual anonymization** is opt-in. Set `ANONYMIZER_MULTILINGUAL_ENABLED=true` on the anonymizer and restart it. Use the updated worker and anonymizer together. For `Anonymize`, pass a language hint such as `"config":{"language":"ja"}` or omit it for local detection. English and uncertain inputs retain the existing spaCy path. Presidio pattern recognizers still run for every language.

The image builds [Davlan XLM-R NER](https://huggingface.co/Davlan/xlm-roberta-base-ner-hrl/tree/253f557bd8249b8515114cfd7f71974fe5fa4d2f) as INT8 ONNX with external weights. Each enabled worker loads the model once. Size memory limits for both models. For local tests, run `python build_model.py /path/to/model` from the anonymizer directory with the Dockerfile builder dependencies and set `ANONYMIZER_MODEL_DIR` to that directory.

**Anonymizer direct** (`:8093` if port exposed):

```bash
curl -s -X POST localhost:8093/anonymize \
  -H 'content-type: application/json' \
  -d '{"text":"john@example.com","language":"en"}'
```

Full smoke suite: `python-service/worker-py/scripts/smoke.sh <base-url>`

---

## Cloudflare Workers

Two deployments, same code (`python-service/worker-py`), different secrets/model map:

| | executor-v2 | executor |
|---|-------------|----------|
| Config | `wrangler.jsonc` | `wrangler-exec.jsonc` |
| Name | `akto-agent-guard-executor-v2` | `akto-agent-guard-executor` |

```bash
cd python-service/worker-py
cp ../../.env .dev.vars
./scripts/set-secrets.sh
uv run pywrangler deploy
./scripts/smoke.sh https://akto-agent-guard-executor-v2.billing-53a.workers.dev
```

For **executor** with a different `DEFAULT_MODEL_CONFIG_JSON`: use `.dev.vars.exec` and
`./scripts/set-secrets.sh .dev.vars.exec -c wrangler-exec.jsonc`.

Local dev: `uv run pywrangler dev` (or `-c wrangler-exec.jsonc`).

---

## Docker images (CI)

| Image | Module |
|-------|--------|
| `aktosecurity/akto-agent-guard-executor:<tag>` | legacy ONNX `python-service/container` |
| `aktosecurity/akto-agent-guard-worker:<tag>` | portable `python-service/worker-py` |
| `aktosecurity/akto-agent-guard-anonymizer:<tag>` | `python-service/anonymizer-container` |

Built by `staging.yml`, `prod.yml`, `akto-agent-guard.yml`. Pull via `AGENT_GUARD_WORKER_TAG` / `AGENT_GUARD_ANONYMIZER_TAG` in `.env`.

**Staging manual run:** Actions → Staging → choose build target (`agent-guard-worker`, `agent-guard-anonymizer`, etc.). PR review on `master` builds all.

Compose files: root `docker-compose.yml` (worker + anonymizer), `docker-compose.legacy.yml` (ONNX executor), per-service compose under `worker-py/`, `anonymizer-container/`, and `container/`.

---

## Tests

```bash
cd python-service/worker-py
./tests/run.sh                                    # offline (69 tests)
set -a; source ../../.env; set +a
AGW_LIVE=1 ./tests/run.sh tests/integration -v    # live Vertex (opt-in)
```

## Lint / typecheck / pre-commit

```bash
make setup                                        # one-time: syncs deps + installs the pre-commit hook
```

```bash
cd python-service/worker-py
uv run ruff check .                               # lint (make lint from apps/agent-guard/)
uv run ruff format .                              # format
uv run mypy src                                   # typecheck (make typecheck from apps/agent-guard/)
```

After `make setup`, touching any file under `python-service/worker-py/` runs ruff, mypy, and pytest on `git commit` — everything else is untouched.

---

## Portable vs Cloudflare

Scan logic lives in `scan_handler.py`; Cloudflare `entry.py` and FastAPI `app.py` are thin wrappers. Behavior is the same except:

- `/health` service name differs cosmetically
- Portable uses `ANONYMIZER_URL` (HTTP); Cloudflare uses `ANONYMIZER_WORKER` binding — do not set `ANONYMIZER_URL` on Workers

---

## Layout

```
apps/agent-guard/
  docker-compose.yml          # worker + anonymizer
  .env.example                # secrets template → ENV.md
  python-service/
    worker-py/                # scan API (CF Worker + FastAPI)
    anonymizer-container/     # Presidio
    container/                # legacy ONNX (see PRODUCTION.md)
    worker/                   # CF container wrapper for legacy ONNX
```
