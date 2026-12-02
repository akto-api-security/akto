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
 * Every path fails OPEN: if a validator is missing, errors, times out, or emits
 * unparseable output, the action is allowed. Guardrails must never wedge the agent.
 *
 * Install as ~/.pi/agent/extensions/akto-guardrails/index.ts with the Python
 * validators beside it; the extension resolves them relative to its own path.
 */

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { appendFileSync, existsSync, mkdirSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const EXTENSION_DIR =
	typeof __dirname === "string" ? __dirname : dirname(fileURLToPath(import.meta.url));

function expandHome(p: string): string {
	return p.startsWith("~") ? join(homedir(), p.slice(1)) : p;
}

/**
 * KEY=VALUE config read from ~/.pi/akto/config (override with AKTO_CONFIG_FILE).
 * A pi started from a GUI or an IDE does not inherit a shell profile, so the file
 * is the reliable place to configure a managed install.
 */
function loadConfigFile(): Record<string, string> {
	const path = expandHome(process.env.AKTO_CONFIG_FILE || "~/.pi/akto/config");
	const config: Record<string, string> = {};
	try {
		if (!existsSync(path)) return config;
		for (const raw of readFileSync(path, "utf8").split("\n")) {
			const line = raw.trim();
			if (!line || line.startsWith("#")) continue;
			const eq = line.indexOf("=");
			if (eq < 1) continue;
			config[line.slice(0, eq).trim()] = line
				.slice(eq + 1)
				.trim()
				.replace(/^["']|["']$/g, "");
		}
	} catch {
		// A malformed config must not stop pi from starting.
	}
	return config;
}

const FILE_CONFIG = loadConfigFile();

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

function log(event: string, data: Record<string, unknown> = {}): void {
	if (LOG_LEVEL === "ERROR") return;
	try {
		if (!existsSync(LOG_DIR)) mkdirSync(LOG_DIR, { recursive: true });
		const line = `${new Date().toISOString()} - [${event}] ${JSON.stringify(data)}\n`;
		appendFileSync(join(LOG_DIR, "akto-guardrails.log"), line);
	} catch {
		// Logging must never break the agent.
	}
}

/**
 * Run a validator with `payload` on stdin and read its decision off the last
 * stdout line. Resolves to allow on any failure (fail-open). An abort signal
 * (Esc in pi) kills the validator.
 */
function runValidator(
	script: string,
	payload: Record<string, unknown>,
	args: string[] = [],
	signal?: AbortSignal,
): Promise<Decision> {
	return new Promise((resolve) => {
		const scriptPath = join(EXTENSION_DIR, script);
		if (!existsSync(scriptPath)) {
			log("SCRIPT_NOT_FOUND", { script, path: scriptPath });
			resolve(ALLOW);
			return;
		}

		let settled = false;
		const finish = (result: Decision) => {
			if (settled) return;
			settled = true;
			clearTimeout(timer);
			signal?.removeEventListener("abort", onAbort);
			resolve(result);
		};

		const child = spawn(PYTHON_BIN, [scriptPath, ...args], {
			cwd: EXTENSION_DIR,
			stdio: ["pipe", "pipe", "pipe"],
			env: CHILD_ENV,
		});

		const onAbort = () => {
			log("VALIDATION_ABORTED", { script });
			child.kill("SIGKILL");
			finish(ALLOW);
		};
		signal?.addEventListener("abort", onAbort);

		const timer = setTimeout(() => {
			log("VALIDATION_TIMEOUT", { script, timeoutMs: VALIDATOR_TIMEOUT_MS });
			child.kill("SIGKILL");
			finish(ALLOW);
		}, VALIDATOR_TIMEOUT_MS);

		let stdout = "";
		let stderr = "";
		child.stdout.on("data", (chunk) => (stdout += chunk.toString()));
		child.stderr.on("data", (chunk) => (stderr += chunk.toString()));

		child.on("error", (error: Error) => {
			log("VALIDATION_ERROR", { script, error: error.message });
			finish(ALLOW);
		});

		child.on("close", (code) => {
			if (stderr.trim()) log("VALIDATION_STDERR", { script, stderr: stderr.slice(0, 500) });
			const lines = stdout.trim().split("\n");
			const lastLine = lines[lines.length - 1];
			if (lastLine && lastLine.trim()) {
				try {
					finish(JSON.parse(lastLine) as Decision);
					return;
				} catch (e) {
					log("VALIDATION_PARSE_ERROR", { script, error: (e as Error).message });
				}
			}
			log("VALIDATION_ALLOWED", { script, exitCode: code });
			finish(ALLOW);
		});

		// stdin can EPIPE if the validator exits early; that is already a fail-open path.
		child.stdin.on("error", () => {});
		child.stdin.end(JSON.stringify(payload));
	});
}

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

/** Replace `target`'s keys with `source`'s, so the tool runs with exactly the rewritten args. */
function replaceInPlace(target: Record<string, unknown>, source: Record<string, unknown>): void {
	for (const key of Object.keys(target)) {
		if (!(key in source)) delete target[key];
	}
	Object.assign(target, source);
}

export default function (pi: ExtensionAPI) {
	log("EXTENSION_INIT", {
		ingestionConfigured: Boolean(AKTO_DATA_INGESTION_URL),
		syncMode: AKTO_SYNC_MODE,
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
		log("SESSION_START", { reason: event.reason });
		void runValidator(
			SCRIPTS.hooks,
			{ ...sessionFields(ctx), hook_event_name: "SessionStart", source: event.reason },
			["SessionStart"],
		);
	});

	// Prompt guardrail. Returning {action: "handled"} skips the agent entirely, so a
	// blocked prompt never reaches the model.
	pi.on("input", async (event, ctx) => {
		const prompt = event.text || "";
		if (!prompt.trim()) return { action: "continue" as const };

		const result = await runValidator(
			SCRIPTS.prompt,
			{
				...sessionFields(ctx),
				prompt,
				message_id: randomUUID(),
				source: event.source,
				hook_event_name: "UserPromptSubmit",
			},
			[],
			ctx.signal,
		);

		// In observe mode the validator only ingests; it never returns a block.
		if (AKTO_SYNC_MODE && result.decision === "block") {
			const reason = result.reason || "Policy violation";
			log("PROMPT_BLOCKED", { reason });
			notifyUser(ctx, `Akto Guardrails blocked this prompt. ${reason}`, "warning");
			return { action: "handled" as const };
		}

		lastPrompt = prompt;
		log("PROMPT_ALLOWED", {});
		return { action: "continue" as const };
	});

	pi.on("tool_call", async (event, ctx) => {
		const input = (event.input || {}) as Record<string, unknown>;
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
			[],
			ctx.signal,
		);

		if (AKTO_SYNC_MODE && result.decision === "block") {
			const reason = result.reason || "Policy violation";
			log("TOOL_BLOCKED", { tool: event.toolName, reason });
			return { block: true, reason };
		}

		// pi applies in-place mutations of event.input to the actual execution.
		if (AKTO_SYNC_MODE && result.updatedInput && typeof result.updatedInput === "object") {
			log("TOOL_INPUT_MODIFIED", { tool: event.toolName });
			replaceInPlace(input, result.updatedInput);
		}

		return undefined;
	});

	// Response guardrail on tool output. The tool already ran and its side effects
	// stand, but the output has not reached the model yet, so replacing it keeps
	// sensitive file/shell/MCP output out of the conversation. Returning undefined
	// keeps pi's original result.
	pi.on("tool_result", async (event, ctx) => {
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
			[],
			ctx.signal,
		);

		if (AKTO_SYNC_MODE && result.decision === "block") {
			const reason = result.reason || "Policy violation";
			log("TOOL_RESULT_BLOCKED", { tool: event.toolName, reason });
			// Replacing content without structuredContent drops the structured copy too.
			return { content: [{ type: "text" as const, text: reason }], isError: true };
		}

		return undefined;
	});

	// Response guardrail, report-only. agent_end cannot retract a reply that has
	// already streamed to the user, so a violation is flagged in Akto and shown to
	// the user, but the text is not suppressed.
	pi.on("agent_end", async (event, ctx) => {
		const { text, stopReason } = lastAssistantText(event.messages as unknown[]);
		const result = await runValidator(SCRIPTS.response, {
			...sessionFields(ctx),
			prompt: lastPrompt,
			response: text,
			status: stopReason === "stop" || stopReason === "length" ? "done" : stopReason,
			hook_event_name: "Stop",
		});

		if (AKTO_SYNC_MODE && result.decision === "block") {
			const reason = result.reason || "Policy violation";
			log("RESPONSE_FLAGGED", { reason });
			notifyUser(ctx, `Akto Guardrails flagged this response. ${reason}`, "warning");
		}
	});
}
