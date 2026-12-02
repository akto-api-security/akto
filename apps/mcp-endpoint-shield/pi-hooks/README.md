# Akto Guardrails for pi

Validate prompts, tool calls, and MCP tool calls against Akto AI Guardrails in
[pi](https://pi.dev) (`@earendil-works/pi-coding-agent`).

> **Why an extension and not a `hooks.json`:** pi has no shell-command hook
> mechanism. Its interception point is an extension, a TypeScript module that pi
> auto-discovers from `~/.pi/agent/extensions/` and loads without a build step.
> `index.ts` is that extension; all validation logic stays in the same Python
> scripts the other Akto connectors use.

Verified against pi `1.7.0`.

## Prerequisites

- pi (`pi --version`)
- Python 3 (`python3 --version`)

## Setup

### 1. Install the extension

pi auto-discovers extensions, so there is no config entry to add. Copy the
extension and its validators into one directory:

```bash
DEST=~/.pi/agent/extensions/akto-guardrails
mkdir -p "$DEST"
cp index.ts akto-*.py akto_pi_common.py akto_heartbeat.py akto_machine_id.py "$DEST/"
cp ../shared/akto_ingestion_utility.py "$DEST/"
```

The Python files must sit **next to** `index.ts`; the extension resolves them
relative to its own path. For a single repository, use `<repo>/.pi/extensions/akto-guardrails/`
instead (pi loads project extensions only after the project is trusted).

### 2. Configure

A pi started from an IDE or another GUI process does not inherit a shell
profile, so the config file is the reliable option. Environment variables of the
same name take precedence.

```bash
mkdir -p ~/.pi/akto
cat > ~/.pi/akto/config << 'EOF'
AKTO_DATA_INGESTION_URL=ingestion-service-url   # required
AKTO_API_TOKEN=your-akto-api-token
AKTO_SYNC_MODE=true      # true = enforce, false = observe only (still ingests)
MODE=argus               # argus (default) or atlas
DEVICE_ID=               # optional: custom device ID in atlas mode
AKTO_HEARTBEAT_ENABLED=false  # true registers this device with the abstractor (off by default)
EOF
chmod 600 ~/.pi/akto/config
```

Override the path with `AKTO_CONFIG_FILE`. See `config.example` for every option.

Without `AKTO_DATA_INGESTION_URL` the extension logs `EXTENSION_INIT` with
`"ingestionConfigured":false` and registers no handlers.

### 3. Reload pi

Run `/reload` in pi, or restart it.

## How It Works

| pi event | Script | Blocking? |
|----------|--------|-----------|
| `session_start` | `akto-hooks.py SessionStart` | No, audit trail only |
| `input` | `akto-validate-prompt.py` | Yes, the prompt never reaches the model |
| `tool_call` | `akto-validate-pre-tool.py` | Yes, the tool never runs |
| `tool_result` | `akto-validate-post-tool.py` | Yes, the output is replaced before the model sees it |
| `agent_end` | `akto-validate-response.py` | No, report-only |

The extension writes one JSON object to a validator's stdin and reads the
decision off the last stdout line:

```json
{"decision": "block", "reason": "..."}
{"decision": "allow", "updatedInput": {...}}
```

No output means allow.

### Prompt validation (`input`)

A block returns `{ action: "handled" }`, which skips the agent run entirely. The
user sees the reason as a notification (on stderr in `--print` / JSON mode).

### Tool validation (`tool_call`)

A block returns `{ block: true, reason }`: the tool never runs and the model
receives the reason, so it can choose a different route. When Akto returns a
rewritten payload (`Modified` / `ModifiedPayload`), the extension rewrites
`event.input` in place, which pi applies to the actual execution.

### Tool output validation (`tool_result`)

The tool has already run, so its side effects stand, but its output has not
reached the model yet. A block replaces the result with the reason and marks it
as an error, keeping sensitive file, shell, or MCP output out of the conversation.
Set `AKTO_RESPONSE_GUARDRAILS=false` to make this step observational.

### Assistant response (`agent_end`)

pi's `agent_end` is notification-only, and the reply has already streamed to the
user, so a violation is recorded in Akto and shown as a notification, but the text
is not retracted.

### Warn and alert behaviours

Matching the other connectors:

- `block`: denied outright
- `warn`: denied the first time; submitting the identical prompt or tool call
  again bypasses it (fingerprints persist in `LOG_DIR`)
- `alert`: allowed; Akto records the violation server-side

### MCP support

pi names MCP tools `mcp__<server>__<tool>`, so MCP and built-in tools are told
apart from the tool name alone:

| Tool type | Example | Mirrored path | Payload |
|-----------|---------|---------------|---------|
| MCP | `mcp__github__search_code` | `/mcp` | JSON-RPC 2.0 `tools/call` |
| Built-in | `bash` | `/tool/bash` | `{"body": ..., "toolName": ...}` |

MCP traffic is mirrored with host `<device-id>.pi.<server>` and an
`x-mcp-server` header so Akto attributes it to the right server.

pi exposes MCP servers through `codemode` by default, so the model usually calls
MCP tools from inside a codemode script. pi routes each of those nested calls
through `tool_call` and `tool_result` under its own `mcp__<server>__<tool>` name,
so they are guarded exactly like direct calls. The enclosing `codemode` call is
itself validated as a built-in tool (`/tool/codemode`).

## Fail-Open Design

Guardrails never wedge the agent. The action is allowed when a validator is
missing, errors, times out, returns unparseable output, or when Akto is
unreachable. Blocking only happens on an explicit deny from Akto. Pressing Esc in
pi cancels a running validator.

## Configuration Options

| Variable | Default | Description |
|----------|---------|-------------|
| `AKTO_DATA_INGESTION_URL` | (required) | Akto data ingestion service URL |
| `AKTO_SYNC_MODE` | `true` | `true` enforces guardrails; `false` still ingests every event but never blocks |
| `AKTO_TIMEOUT` | `5` | Timeout in seconds for each Akto API call. A validator process gets 5 seconds more |
| `AKTO_API_TOKEN` | (none) | Sent as the `Authorization` header |
| `MODE` | `argus` | Operation mode: `argus` or `atlas` |
| `DEVICE_ID` | (auto-generated) | Custom device ID for atlas mode |
| `PI_API_URL` | `https://pi.dev` | Host recorded for non-MCP traffic |
| `AKTO_PYTHON` | `python3` | Python interpreter used to run validators |
| `AKTO_RESPONSE_GUARDRAILS` | `true` | Validate tool output and assistant replies |
| `AKTO_INGEST_NON_MCP_TOOLS` | `false` | Also ingest routine built-in tool traffic |
| `AKTO_HEARTBEAT_ENABLED` | `false` | Register this device with the abstractor (needed for traces) |
| `MCP_INGEST_PATH` | `/mcp` | Mirrored path for MCP traffic |
| `NON_MCP_TOOL_PATH_PREFIX` | `/tool` | Mirrored path prefix for built-in tools |
| `LOG_DIR` | `~/.pi/akto/logs` | Directory for log files |
| `LOG_LEVEL` | `INFO` | DEBUG, INFO, WARNING, ERROR |
| `LOG_PAYLOADS` | `false` | Log request/response payload previews |
| `AKTO_CONFIG_FILE` | `~/.pi/akto/config` | Path of the KEY=VALUE config file |

## Viewing Logs

Default log directory: `~/.pi/akto/logs/`

- `akto-guardrails.log`: extension activity (init, decisions, timeouts)
- `validate-prompt.log`: prompt validation
- `validate-pre-tool.log`: tool request validation
- `validate-post-tool.log`: tool output validation and ingestion
- `validate-response.log`: turn ingestion
- `hook-executions.log`: session-start observability

```bash
tail -f ~/.pi/akto/logs/*.log
```

## Troubleshooting

### Extension not loading

1. Confirm the file is at `~/.pi/agent/extensions/akto-guardrails/index.ts`
2. Run `/reload` in pi
3. Check `~/.pi/akto/logs/akto-guardrails.log` for an `EXTENSION_INIT` line

### Nothing is being validated

1. `"ingestionConfigured":false` in `EXTENSION_INIT` means `AKTO_DATA_INGESTION_URL`
   was not visible to pi: set it in `~/.pi/akto/config` and restart pi
2. Ensure Python 3 is installed: `python3 --version`
3. Look for `SCRIPT_NOT_FOUND` in `akto-guardrails.log`; the `.py` files must sit
   beside `index.ts`

### Service unavailable errors

Akto being unreachable fails open (everything is allowed). Inspect failures:

```bash
grep "API CALL FAILED" ~/.pi/akto/logs/*.log
```
