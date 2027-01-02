/**
 * Akto Guardrails extension for pi (https://pi.dev).
 *
 * pi has no shell-command hook mechanism; its interception point is an extension,
 * a TypeScript module auto-discovered from ~/.pi/agent/extensions/. This file is
 * that extension. It bridges pi's events onto the same Python validators the
 * other Akto connectors use:
 *
 *   session_start -> akto-hooks.py SessionStart   (observational)
 *   input         -> akto-validate-prompt.py      (blocking: {action: "handled"})
 *   tool_call     -> akto-validate-pre-tool.py    (blocking: {block: true} / in-place input rewrite)
 *   tool_result   -> akto-validate-post-tool.py   (blocking: replaces the tool output)
 *   agent_end     -> akto-validate-response.py    (report-only, see below)
 *
 * pi's agent_end is notification-only, so the model's final text can be REPORTED
 * but not retracted. Sensitive content flowing back from tools IS blockable at
 * tool_result, which is where file/shell/MCP output enters the conversation.
 *
 * pi names MCP tools `mcp__<server>__<tool>`. MCP calls made from a codemode
 * script are nested calls, which pi also routes through tool_call and tool_result
 * under their own names, so they are guarded the same way as direct calls.
 *
 * Live flags. The two hook groups can be switched off without restarting pi, the
 * same way the other connectors' wrapper scripts honour their flags:
 *
 *   ENABLE_PROMPT_HOOKS_PI=false  -> input and agent_end pass through untouched
 *   ENABLE_MCP_HOOKS_PI=false     -> tool_call and tool_result pass through untouched
 *
 * The flags are re-read on every event from AKTO_FLAGS_FILE (default: the Akto
 * Endpoint Shield's config.env), which the agent rewrites when the dashboard
 * setting changes. Only the literal "false" disables a group.
 *
 * Coexistence with other extensions. pi runs every extension's handlers in turn.
 * This one only ever returns a result when Akto denies or rewrites something; in
 * every other case it returns undefined, so other extensions' transforms, blocks
 * and result patches stand. A handler that throws would make pi block the tool
 * call ("Extension failed, blocking execution") and skip the extensions after
 * this one, so every handler is wrapped to fail open instead.
 *
 * Every path fails OPEN: if a validator is missing, errors, times out, or emits
 * unparseable output, the action is allowed. Guardrails must never wedge the agent.
 *
 * Install as ~/.pi/agent/extensions/akto-guardrails/index.ts with the Python
 * validators beside it; the extension resolves them relative to its own path.
 */

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { appendFileSync, existsSync, mkdirSync, readFileSync, renameSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const EXTENSION_DIR =
	typeof __dirname === "string" ? __dirname : dirname(fileURLToPath(import.meta.url));

function expandHome(p: string): string {
	return p.startsWith("~") ? join(homedir(), p.slice(1)) : p;
}

/** Parse a KEY=VALUE file (comments, blank lines and quotes tolerated). Never throws. */
function parseKeyValueFile(path: string): Record<string, string> {
	const values: Record<string, string> = {};
	try {
		if (!existsSync(path)) return values;
		for (const raw of readFileSync(path, "utf8").split(/\r?\n/)) {
			const line = raw.trim().replace(/^export\s+/, "");
			if (!line || line.startsWith("#")) continue;
			const eq = line.indexOf("=");
			if (eq < 1) continue;
			values[line.slice(0, eq).trim()] = line
				.slice(eq + 1)
				.trim()
				.replace(/^["']|["']$/g, "");
		}
	} catch {
		// A malformed file must not stop pi from starting.
	}
	return values;
}

/**
 * KEY=VALUE config read from ~/.pi/akto/config (override with AKTO_CONFIG_FILE).
 * A pi started from a GUI or an IDE does not inherit a shell profile, so the file
 * is the reliable place to configure a managed install.
 */
const FILE_CONFIG = parseKeyValueFile(expandHome(process.env.AKTO_CONFIG_FILE || "~/.pi/akto/config"));

/** Real environment wins; the config file supplies defaults. */
function cfg(key: string, fallback = ""): string {
	const fromEnv = process.env[key];
	if (fromEnv !== undefined && fromEnv !== "") return fromEnv;
	return FILE_CONFIG[key] ?? fallback;
}

/** Environment handed to the Python validators, with config-file values filled in. */
const CHILD_ENV: NodeJS.ProcessEnv = { ...process.env };
for (const [key, value] of Object.entries(FILE_CONFIG)) {
	if (!CHILD_ENV[key]) CHILD_ENV[key] = value;
}
CHILD_ENV.AKTO_CONNECTOR = CHILD_ENV.AKTO_CONNECTOR || "pi";

const AKTO_DATA_INGESTION_URL = cfg("AKTO_DATA_INGESTION_URL");
const AKTO_SYNC_MODE = cfg("AKTO_SYNC_MODE", "true").toLowerCase() === "true";
// AKTO_TIMEOUT bounds each API call inside a validator. The process also starts
// Python and may send a heartbeat first, so it gets a few seconds on top.
const AKTO_TIMEOUT_S = parseFloat(cfg("AKTO_TIMEOUT", "5")) || 5;
const VALIDATOR_TIMEOUT_MS = (AKTO_TIMEOUT_S + 5) * 1000;
const PYTHON_BIN = cfg("AKTO_PYTHON", "python3");
const LOG_DIR = expandHome(cfg("LOG_DIR", "~/.pi/akto/logs"));
const LOG_LEVEL = cfg("LOG_LEVEL", "INFO").toUpperCase();
const LOG_FILE = join(LOG_DIR, "akto-guardrails.log");
// akto-guardrails.log rotates to akto-guardrails.log.1 past this size.
const LOG_MAX_BYTES = 10 * 1024 * 1024;
const FLAGS_FILE = expandHome(cfg("AKTO_FLAGS_FILE", "~/.akto-endpoint-shield/config/config.env"));
CHILD_ENV.LOG_DIR = LOG_DIR;

const SCRIPTS = {
	hooks: "akto-hooks.py",
	prompt: "akto-validate-prompt.py",
	preTool: "akto-validate-pre-tool.py",
	postTool: "akto-validate-post-tool.py",
	response: "akto-validate-response.py",
} as const;

/** Decision emitted on the validator's last stdout line. Absent/unparseable => allow. */
interface Decision {
	decision?: "block" | "allow";
	reason?: string;
	/** Guardrail-rewritten tool arguments; replaces the tool input wholesale. */
	updatedInput?: Record<string, unknown>;
}

const ALLOW: Decision = { decision: "allow" };

/**
 * The decision on the last line of a validator's stdout. `undefined` when there is
 * none (the validators print nothing when they allow); an error string when the
 * line is not a JSON object, which the caller treats as allow.
 */
function parseDecision(stdout: string): { decision?: Decision; error?: string } {
	const lines = stdout.trim().split("\n");
	const lastLine = lines[lines.length - 1]?.trim();
	if (!lastLine) return {};
	try {
		const parsed: unknown = JSON.parse(lastLine);
		if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
			return { error: `decision is not an object: ${lastLine.slice(0, 100)}` };
		}
		return { decision: parsed as Decision };
	} catch (e) {
		return { error: errorMessage(e) };
	}
}

// ── Logging ─────────────────────────────────────────────────────────────────

type Level = "INFO" | "WARN" | "ERROR";

/**
 * One line per event in akto-guardrails.log. LOG_LEVEL=ERROR keeps only errors;
 * anything else logs everything. Never throws.
 */
function log(event: string, data: Record<string, unknown> = {}, level: Level = "INFO"): void {
	if (LOG_LEVEL === "ERROR" && level !== "ERROR") return;
	try {
		if (!existsSync(LOG_DIR)) mkdirSync(LOG_DIR, { recursive: true });
		try {
			if (statSync(LOG_FILE).size > LOG_MAX_BYTES) renameSync(LOG_FILE, `${LOG_FILE}.1`);
		} catch {
			// No log file yet.
		}
		const line = `${new Date().toISOString()} ${level} [${event}] ${JSON.stringify(data)}\n`;
		appendFileSync(LOG_FILE, line);
	} catch {
		// Logging must never break the agent.
	}
}

function errorMessage(error: unknown): string {
	return error instanceof Error ? error.message : String(error);
}

// ── Live enable flags ───────────────────────────────────────────────────────

type HookGroup = "prompt" | "tool";

const GROUP_FLAG: Record<HookGroup, string> = {
	prompt: "ENABLE_PROMPT_HOOKS_PI",
	tool: "ENABLE_MCP_HOOKS_PI",
};

let flagsCache: { mtimeMs: number; values: Record<string, string> } = { mtimeMs: -1, values: {} };

/** FLAGS_FILE's values, re-parsed only when the file changes. */
function liveFlags(): Record<string, string> {
	try {
		const { mtimeMs } = statSync(FLAGS_FILE);
		if (mtimeMs !== flagsCache.mtimeMs) flagsCache = { mtimeMs, values: parseKeyValueFile(FLAGS_FILE) };
	} catch {
		flagsCache = { mtimeMs: -1, values: {} };
	}
	return flagsCache.values;
}

const lastGroupState: Partial<Record<HookGroup, boolean>> = {};

/**
 * Whether a hook group is on. The flags file is the live control and wins, as
 * when the other connectors' wrappers `source` config.env; then the environment,
 * then ~/.pi/akto/config. Only "false" disables. State changes are logged once.
 */
function groupEnabled(group: HookGroup): boolean {
	const key = GROUP_FLAG[group];
	const value = liveFlags()[key] ?? process.env[key] ?? FILE_CONFIG[key] ?? "";
	const enabled = value.trim().toLowerCase() !== "false";
	if (lastGroupState[group] !== enabled) {
		if (lastGroupState[group] !== undefined || !enabled) {
			log(enabled ? "HOOKS_ENABLED" : "HOOKS_DISABLED", { group, flag: key });
		}
		lastGroupState[group] = enabled;
	}
	return enabled;
}

// ── Validator bridge ────────────────────────────────────────────────────────

/**
 * Run a validator with `payload` on stdin and read its decision off the last
 * stdout line. Resolves to allow on any failure (fail-open). An abort signal
 * (Esc in pi) kills the validator. Every run leaves one VALIDATION line with the
 * outcome and duration, tagged with `context` (session, tool, ...).
 */
function runValidator(
	script: string,
	payload: Record<string, unknown>,
	context: Record<string, unknown>,
	args: string[] = [],
	signal?: AbortSignal,
): Promise<Decision> {
	return new Promise((resolve) => {
		const startedAt = Date.now();
		const scriptPath = join(EXTENSION_DIR, script);
		if (!existsSync(scriptPath)) {
			log("SCRIPT_NOT_FOUND", { script, path: scriptPath, ...context }, "ERROR");
			resolve(ALLOW);
			return;
		}

		let settled = false;
		let timer: ReturnType<typeof setTimeout> | undefined;
		const finish = (result: Decision, outcome: Record<string, unknown>, level: Level = "INFO") => {
			if (settled) return;
			settled = true;
			try {
				if (timer) clearTimeout(timer);
				signal?.removeEventListener("abort", onAbort);
				log(
					"VALIDATION",
					{
						script,
						...context,
						decision: result.decision ?? "allow",
						...(result.updatedInput ? { modified: true } : {}),
						...outcome,
						durationMs: Date.now() - startedAt,
					},
					level,
				);
			} finally {
				// Whatever happens above, the pi event must not be left waiting.
				resolve(result);
			}
		};

		// Hoisted: finish() refers to it before the spawn below.
		function onAbort() {
			child?.kill("SIGKILL");
			finish(ALLOW, { failOpen: "aborted" }, "WARN");
		}

		let child: ReturnType<typeof spawn> | undefined;
		try {
			child = spawn(PYTHON_BIN, [scriptPath, ...args], {
				cwd: EXTENSION_DIR,
				stdio: ["pipe", "pipe", "pipe"],
				env: CHILD_ENV,
			});
		} catch (error) {
			finish(ALLOW, { failOpen: "spawn", error: errorMessage(error), python: PYTHON_BIN }, "ERROR");
			return;
		}

		signal?.addEventListener("abort", onAbort);

		let stdout = "";
		timer = setTimeout(() => {
			child?.kill("SIGKILL");
			// The validators print their decision before ingesting the record, so a
			// slow ingest must not turn an Akto block (or rewrite) into an allow.
			const { decision } = parseDecision(stdout);
			if (decision) {
				finish(decision, { timedOutAfterDecision: true, timeoutMs: VALIDATOR_TIMEOUT_MS }, "WARN");
			} else {
				finish(ALLOW, { failOpen: "timeout", timeoutMs: VALIDATOR_TIMEOUT_MS }, "WARN");
			}
		}, VALIDATOR_TIMEOUT_MS);

		let stderr = "";
		child.stdout?.on("data", (chunk) => (stdout += chunk.toString()));
		child.stderr?.on("data", (chunk) => (stderr += chunk.toString()));

		child.on("error", (error: Error) => {
			finish(ALLOW, { failOpen: "spawn", error: error.message, python: PYTHON_BIN }, "ERROR");
		});

		child.on("close", (code) => {
			if (stderr.trim()) log("VALIDATION_STDERR", { script, ...context, stderr: stderr.slice(0, 500) }, "WARN");
			const { decision, error } = parseDecision(stdout);
			if (decision) {
				finish(decision, { exitCode: code });
				return;
			}
			if (error) {
				finish(ALLOW, { failOpen: "unparseable", exitCode: code, error }, "ERROR");
				return;
			}
			// No decision line: the validators print nothing when they allow.
			finish(ALLOW, code === 0 ? { exitCode: code } : { exitCode: code, failOpen: "exit" }, code === 0 ? "INFO" : "ERROR");
		});

		// stdin can EPIPE if the validator exits early; that is already a fail-open path.
		child.stdin?.on("error", () => {});
		child.stdin?.end(JSON.stringify(payload));
	});
}

// ── Helpers ─────────────────────────────────────────────────────────────────

/** Show a message in the TUI or RPC client; on stderr in print/JSON mode. */
function notifyUser(ctx: ExtensionContext, message: string, level: "warning" | "error"): void {
	try {
		if (ctx.hasUI) {
			ctx.ui.notify(message, level);
		} else {
			process.stderr.write(`${message}\n`);
		}
	} catch {
		// UI failures must never break the agent.
	}
}

/** Text blocks of a pi message's content, joined. Images and tool calls are skipped. */
function textOf(content: unknown): string {
	if (typeof content === "string") return content;
	if (!Array.isArray(content)) return "";
	return content
		.filter((block) => block?.type === "text" && typeof block.text === "string")
		.map((block) => block.text as string)
		.join("");
}

/** Concatenated text of the last assistant message in a run. */
function lastAssistantText(messages: unknown[]): { text: string; stopReason: string } {
	for (let i = messages.length - 1; i >= 0; i--) {
		const message = messages[i] as { role?: string; content?: unknown; stopReason?: string };
		if (message?.role !== "assistant") continue;
		return { text: textOf(message.content), stopReason: message.stopReason || "stop" };
	}
	return { text: "", stopReason: "stop" };
}

/** Token usage of each model call in a run. pi's `input` excludes cached tokens. */
function modelCalls(messages: unknown[]): Record<string, unknown>[] {
	return (messages as any[])
		.filter((m) => m?.role === "assistant" && m.usage?.totalTokens > 0)
		.map((m) => {
			const call: Record<string, unknown> = {
				callId: m.responseId ?? String(m.timestamp),
				model: m.responseModel ?? m.model,
				inputTokens: m.usage.input,
				cacheReadTokens: m.usage.cacheRead,
				cacheWriteTokens: m.usage.cacheWrite,
				cacheWrite1hTokens: m.usage.cacheWrite1h ?? 0,
				outputTokens: m.usage.output,
			};
			// pi's own price for the call, in USD. 0 when pi has no price for the model: mini-runtime prices it then.
			const cost = m.usage.cost?.total;
			if (typeof cost === "number" && cost > 0) call.costUsd = cost;
			return call;
		});
}

/** Replace `target`'s keys with `source`'s, so the tool runs with exactly the rewritten args. */
function replaceInPlace(target: Record<string, unknown>, source: Record<string, unknown>): void {
	for (const key of Object.keys(target)) {
		if (!(key in source)) delete target[key];
	}
	Object.assign(target, source);
}

/** Session id for log lines; never throws. */
function sessionIdOf(ctx: ExtensionContext): string | undefined {
	try {
		return ctx.sessionManager.getSessionId();
	} catch {
		return undefined;
	}
}

/**
 * Run a handler body and turn any exception into `fallback` (fail open). pi treats
 * a throwing tool_call handler as a block and stops calling later extensions.
 */
async function failOpen<T>(event: string, ctx: ExtensionContext, fallback: T, body: () => Promise<T>): Promise<T> {
	try {
		return await body();
	} catch (error) {
		log("HANDLER_ERROR", { event, session: sessionIdOf(ctx), error: errorMessage(error) }, "ERROR");
		return fallback;
	}
}

// ── Extension ───────────────────────────────────────────────────────────────

export default function (pi: ExtensionAPI) {
	log("EXTENSION_INIT", {
		ingestionConfigured: Boolean(AKTO_DATA_INGESTION_URL),
		syncMode: AKTO_SYNC_MODE,
		promptHooks: groupEnabled("prompt"),
		toolHooks: groupEnabled("tool"),
		flagsFile: existsSync(FLAGS_FILE) ? FLAGS_FILE : null,
		python: PYTHON_BIN,
		validatorTimeoutMs: VALIDATOR_TIMEOUT_MS,
		extensionDir: EXTENSION_DIR,
	});

	if (!AKTO_DATA_INGESTION_URL) {
		// Factories may run in invocations that never start a session (e.g. `pi --list-models`),
		// so stay silent and register nothing.
		return;
	}

	// The prompt that started the current run, for the agent_end record.
	let lastPrompt = "";

	const sessionFields = (ctx: ExtensionContext) => {
		const sessionId = ctx.sessionManager.getSessionId();
		return {
			session_id: sessionId,
			conversation_id: sessionId,
			cwd: ctx.cwd,
			model: ctx.model?.id,
		};
	};

	// Observability only, dispatched through the shared akto-hooks.py runner that the
	// other connectors use for their SessionStart hook. Not awaited, so a slow Akto
	// cannot delay pi's startup.
	pi.on("session_start", (event, ctx) => {
		void failOpen("session_start", ctx, undefined, async () => {
			if (!groupEnabled("prompt") && !groupEnabled("tool")) return;
			const session = sessionIdOf(ctx);
			log("SESSION_START", { session, reason: event.reason });
			await runValidator(
				SCRIPTS.hooks,
				{ ...sessionFields(ctx), hook_event_name: "SessionStart", source: event.reason },
				{ session },
				["SessionStart"],
			);
		});
	});

	// Prompt guardrail. Returning {action: "handled"} skips the agent entirely, so a
	// blocked prompt never reaches the model. Otherwise return nothing, so another
	// extension's transform of the same input stands.
	pi.on("input", (event, ctx) =>
		failOpen("input", ctx, undefined, async () => {
			// Reset first, so agent_end never pairs a reply with an earlier prompt.
			lastPrompt = event.text || "";
			if (!groupEnabled("prompt")) return undefined;
			const prompt = event.text || "";
			if (!prompt.trim()) return undefined;

			const session = sessionIdOf(ctx);
			const result = await runValidator(
				SCRIPTS.prompt,
				{
					...sessionFields(ctx),
					prompt,
					message_id: randomUUID(),
					source: event.source,
					hook_event_name: "UserPromptSubmit",
				},
				{ session, event: "input", source: event.source, promptChars: prompt.length },
				[],
				ctx.signal,
			);

			// In observe mode the validator only ingests; it never returns a block.
			if (AKTO_SYNC_MODE && result.decision === "block") {
				const reason = result.reason || "Policy violation";
				log("PROMPT_BLOCKED", { session, reason }, "WARN");
				notifyUser(ctx, `Akto Guardrails blocked this prompt. ${reason}`, "warning");
				return { action: "handled" as const };
			}

			return undefined;
		}),
	);

	pi.on("tool_call", (event, ctx) =>
		failOpen("tool_call", ctx, undefined, async () => {
			if (!groupEnabled("tool")) return undefined;
			const input = (event.input || {}) as Record<string, unknown>;
			const session = sessionIdOf(ctx);
			const result = await runValidator(
				SCRIPTS.preTool,
				{
					...sessionFields(ctx),
					tool_name: event.toolName,
					tool_input: input,
					tool_use_id: event.toolCallId,
					parent_tool_use_id: event.parentToolCallId,
					hook_event_name: "PreToolUse",
				},
				{ session, event: "tool_call", tool: event.toolName, toolCallId: event.toolCallId },
				[],
				ctx.signal,
			);

			if (AKTO_SYNC_MODE && result.decision === "block") {
				const reason = result.reason || "Policy violation";
				log("TOOL_BLOCKED", { session, tool: event.toolName, toolCallId: event.toolCallId, reason }, "WARN");
				return { block: true, reason };
			}

			// pi applies in-place mutations of event.input to the actual execution.
			if (AKTO_SYNC_MODE && result.updatedInput && typeof result.updatedInput === "object") {
				log("TOOL_INPUT_MODIFIED", { session, tool: event.toolName, toolCallId: event.toolCallId }, "WARN");
				replaceInPlace(input, result.updatedInput);
			}

			return undefined;
		}),
	);

	// Response guardrail on tool output. The tool already ran and its side effects
	// stand, but the output has not reached the model yet, so replacing it keeps
	// sensitive file/shell/MCP output out of the conversation. Returning undefined
	// keeps the result as pi (and any earlier extension) left it.
	pi.on("tool_result", (event, ctx) =>
		failOpen("tool_result", ctx, undefined, async () => {
			if (!groupEnabled("tool")) return undefined;
			const session = sessionIdOf(ctx);
			const result = await runValidator(
				SCRIPTS.postTool,
				{
					...sessionFields(ctx),
					tool_name: event.toolName,
					tool_input: event.input || {},
					tool_response: event.content ?? [],
					status: event.isError ? "error" : "done",
					tool_use_id: event.toolCallId,
					parent_tool_use_id: event.parentToolCallId,
					hook_event_name: "PostToolUse",
				},
				{ session, event: "tool_result", tool: event.toolName, toolCallId: event.toolCallId, isError: event.isError },
				[],
				ctx.signal,
			);

			if (AKTO_SYNC_MODE && result.decision === "block") {
				const reason = result.reason || "Policy violation";
				log("TOOL_RESULT_BLOCKED", { session, tool: event.toolName, toolCallId: event.toolCallId, reason }, "WARN");
				// Replacing content without structuredContent drops the structured copy too.
				return { content: [{ type: "text" as const, text: reason }], isError: true };
			}

			return undefined;
		}),
	);

	// Response guardrail, report-only. agent_end cannot retract a reply that has
	// already streamed to the user, so a violation is flagged in Akto and shown to
	// the user, but the text is not suppressed.
	pi.on("agent_end", (event, ctx) =>
		failOpen("agent_end", ctx, undefined, async () => {
			if (!groupEnabled("prompt")) return;
			const { text, stopReason } = lastAssistantText(event.messages as unknown[]);
			const session = sessionIdOf(ctx);
			const result = await runValidator(
				SCRIPTS.response,
				{
					...sessionFields(ctx),
					prompt: lastPrompt,
					response: text,
					calls: modelCalls(event.messages as unknown[]),
					status: stopReason === "stop" || stopReason === "length" ? "done" : stopReason,
					hook_event_name: "Stop",
				},
				{ session, event: "agent_end", stopReason, responseChars: text.length },
			);

			if (AKTO_SYNC_MODE && result.decision === "block") {
				const reason = result.reason || "Policy violation";
				log("RESPONSE_FLAGGED", { session, reason }, "WARN");
				notifyUser(ctx, `Akto Guardrails flagged this response. ${reason}`, "warning");
			}
		}),
	);
}
