/**
 * Akto Guardrails Plugin for OpenCode
 * Validates prompts and tools, logs data to Akto
 * Supports both non-MCP tools (built-in like "read") and MCP tools (format: server_tool)
 * Data format: OpenCode-specific
 */

const fs = require('fs')
const path = require('path')
const https = require('https')
const http = require('http')
const { spawn } = require('child_process')

const LOG_DIR = `${process.env.HOME}/.config/opencode/akto/logs`
const OPENCODE_DIR = path.dirname(__filename)
const AKTO_DATA_INGESTION_URL = process.env.AKTO_DATA_INGESTION_URL || ''
const AKTO_API_TOKEN = process.env.AKTO_API_TOKEN || ''
const AKTO_SYNC_MODE = (process.env.AKTO_SYNC_MODE || 'true').toLowerCase() === 'true'
const AKTO_TIMEOUT = parseInt(process.env.AKTO_TIMEOUT || '5', 10) * 1000

function ensureLogDir() {
  if (!fs.existsSync(LOG_DIR)) {
    fs.mkdirSync(LOG_DIR, { recursive: true })
  }
}

function log(hookName, data) {
  ensureLogDir()
  const timestamp = new Date().toISOString()
  const logFile = path.join(LOG_DIR, 'akto-guardrails.log')
  const line = `[${timestamp}] [${hookName}] ${JSON.stringify(data)}\n`
  fs.appendFileSync(logFile, line)
}

// Send HTTP request to Akto - non-blocking
function sendToAkto(payload) {
  if (!AKTO_DATA_INGESTION_URL) {
    return
  }

  const url = new URL(AKTO_DATA_INGESTION_URL)
  const isHttps = url.protocol === 'https:'
  const client = isHttps ? https : http

  const options = {
    hostname: url.hostname,
    port: url.port,
    path: url.pathname + url.search,
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
    },
    timeout: 5000,
  }

  if (AKTO_API_TOKEN) {
    options.headers.Authorization = AKTO_API_TOKEN
  }

  const payloadJson = JSON.stringify(payload)

  // Log curl-like request
  log('CURL_REQUEST', {
    method: 'POST',
    url: AKTO_DATA_INGESTION_URL,
    headers: options.headers,
    body: payload,
  })

  const req = client.request(options, (res) => {
    let data = ''
    res.on('data', (chunk) => {
      data += chunk
    })
    res.on('end', () => {
      log('CURL_RESPONSE', {
        statusCode: res.statusCode,
        headers: res.headers,
        body: data ? (data.length > 500 ? data.slice(0, 500) + '...' : data) : 'empty'
      })
    })
  })

  req.on('error', (error) => {
    log('AKTO_ERROR', { error: error.message })
  })

  req.on('timeout', () => {
    req.destroy()
    log('AKTO_TIMEOUT', {})
  })

  req.write(payloadJson)
  req.end()
}

// Detect if tool is MCP format (server_tool with single underscore)
function isMcpTool(toolName) {
  if (!toolName || typeof toolName !== 'string') return false
  // MCP tools have format: <server>_<tool> where server doesn't contain underscore
  const parts = toolName.split('_')
  return parts.length >= 2 && parts[0].length > 0
}

// Parse MCP tool name: calculator_add -> { server: 'calculator', tool: 'add' }
function parseMcpTool(toolName) {
  if (!toolName || typeof toolName !== 'string') {
    return { isMcp: false, server: '', tool: '' }
  }
  const parts = toolName.split('_')
  if (parts.length < 2) {
    return { isMcp: false, server: '', tool: '' }
  }
  return {
    isMcp: true,
    server: parts[0],
    tool: parts.slice(1).join('_'),
  }
}

// Run a Python validator script synchronously - BLOCKING.
// Writes `inputData` as JSON to stdin, reads the last stdout line as the
// decision. Returns { decision: 'block', reason } or { decision: 'allow' }.
// Fails OPEN (allow) on any script/parse/timeout error so guardrails never
// break the agent.
function runValidationSync(scriptName, inputData) {
  return new Promise((resolve) => {
    const scriptPath = path.join(OPENCODE_DIR, scriptName)

    if (!fs.existsSync(scriptPath)) {
      log('SCRIPT_NOT_FOUND', { script: scriptName, path: scriptPath })
      resolve({ decision: 'allow' }) // Fail-open if script not found
      return
    }

    const pythonProcess = spawn('python3', [scriptPath], {
      stdio: ['pipe', 'pipe', 'pipe'],
      timeout: AKTO_TIMEOUT,
    })

    let stdoutData = ''
    let stderrData = ''

    pythonProcess.stdout.on('data', (data) => {
      stdoutData += data.toString()
    })

    pythonProcess.stderr.on('data', (data) => {
      stderrData += data.toString()
    })

    pythonProcess.on('error', (error) => {
      log('VALIDATION_ERROR', { script: scriptName, error: error.message })
      resolve({ decision: 'allow' }) // Fail-open on error
    })

    pythonProcess.on('close', (code) => {
      if (stderrData) {
        log('VALIDATION_STDERR', { script: scriptName, stderr: stderrData.substring(0, 500) })
      }

      try {
        const outputLines = stdoutData.trim().split('\n')
        const lastLine = outputLines[outputLines.length - 1]

        if (lastLine && lastLine.trim()) {
          const result = JSON.parse(lastLine)

          if (result.decision === 'block') {
            log('VALIDATION_BLOCKED', { script: scriptName, reason: result.reason })
            resolve({ decision: 'block', reason: result.reason, blockedModel: result.blockedModel === true })
            return
          }
        }
      } catch (e) {
        log('VALIDATION_PARSE_ERROR', { script: scriptName, error: e.message })
      }

      log('VALIDATION_ALLOWED', { script: scriptName, statusCode: code })
      resolve({ decision: 'allow' })
    })

    // Timeout handler
    const timeoutHandle = setTimeout(() => {
      log('VALIDATION_TIMEOUT', { script: scriptName, timeout: AKTO_TIMEOUT })
      pythonProcess.kill()
      resolve({ decision: 'allow' }) // Fail-open on timeout
    }, AKTO_TIMEOUT)

    pythonProcess.stdin.write(JSON.stringify(inputData))
    pythonProcess.stdin.end()

    // Clear timeout if process exits before timeout
    pythonProcess.once('exit', () => clearTimeout(timeoutHandle))
  })
}

// The model of each session's latest prompt. OpenCode's tool hooks carry no model, so tool
// checks send this one; the same x-akto-installer-model header the other agents send.
const sessionModels = new Map()

// Sessions whose current prompt was blocked because of its model: session id -> model id.
const blockedModels = new Map()

function rememberModel(message) {
  const model = message?.model?.modelID
  if (message?.sessionID && model) sessionModels.set(message.sessionID, model)
}

// Prompt validation - thin wrapper over the generic sync validator.
function runPromptValidationSync(prompt, message) {
  return runValidationSync('akto-validate-prompt.py', {
    prompt,
    session_id: message.sessionID,
    message_id: message.id,
    model: message.model?.modelID,
  })
}

// Prompts sent to the model whose replies are not reported yet: session id -> message id -> blocked.
// A session goes idle once after all its queued prompts, so there can be several.
const openPrompts = new Map()
const pendingReports = new Set()

function trackPrompt(message, blocked) {
  if (!openPrompts.has(message.sessionID)) openPrompts.set(message.sessionID, new Map())
  const prompts = openPrompts.get(message.sessionID)
  // Checked again before each model call of the turn; once blocked, it stays blocked.
  prompts.set(message.id, blocked || prompts.get(message.id) === true)
}

// Send the finished replies of the session.
async function reportReplies(client, sessionId) {
  const prompts = openPrompts.get(sessionId)
  if (!prompts) return
  openPrompts.delete(sessionId)
  const { data: messages } = await client.session.messages({ path: { id: sessionId } })
  for (const [messageId, blocked] of prompts) {
    const user = messages?.find((m) => m.info.id === messageId)
    // A blocked prompt is already recorded as blocked; its reply is only our own notice.
    if (user && !blocked) await reportReply(messages, user)
  }
}

// Send one prompt's reply with the model and token usage of each of its model calls.
async function reportReply(messages, user) {
  const textOf = (m) => m.parts.filter((p) => p.type === 'text').map((p) => p.text).join('')
  const replies = messages.filter((m) => m.info.role === 'assistant' && m.info.parentID === user.info.id)
  const billed = replies.filter(({ info }) => info.tokens.input + info.tokens.output + info.tokens.cache.read > 0)
  // Empty when the turn ended without text, e.g. interrupted after a tool call: its usage still counts.
  const response = replies.map(textOf).findLast((text) => text.trim()) || ''
  if (!response && billed.length === 0) return

  await runValidationSync('akto-validate-prompt.py', {
    prompt: textOf(user),
    response,
    session_id: user.info.sessionID,
    message_id: user.info.id,
    model: user.info.model?.modelID,
    calls: billed
      .map(({ info }) => ({
        callId: info.id,
        model: info.modelID,
        inputTokens: info.tokens.input,
        cacheReadTokens: info.tokens.cache.read,
        cacheWriteTokens: info.tokens.cache.write,
        // OpenCode counts reasoning separately; providers bill it as output.
        outputTokens: info.tokens.output + info.tokens.reasoning,
        // OpenCode's own price for the call, in USD. 0 when it has none (unknown model, subscription
        // provider): left out then, so mini-runtime prices it.
        ...(typeof info.cost === 'number' && info.cost > 0 ? { costUsd: info.cost } : {}),
      })),
  })
}

// Run Python script for MCP tool handling - non-blocking
function runPythonMcpScript(scriptName, toolName, toolInput, isAfterHook = false, model = undefined) {
  const scriptPath = path.join(OPENCODE_DIR, scriptName)

  if (!fs.existsSync(scriptPath)) {
    log('SCRIPT_NOT_FOUND', { script: scriptName, path: scriptPath })
    return
  }

  const pythonProcess = spawn('python3', [scriptPath], {
    stdio: ['pipe', 'pipe', 'pipe'],
    timeout: (parseInt(process.env.AKTO_TIMEOUT || '5', 10) + 2) * 1000,
  })

  const inputData = {
    tool_name: toolName,
    tool_input: toolInput,
    model,
    ...(isAfterHook && { tool_response: toolInput }), // For AFTER hook, input becomes response
  }

  pythonProcess.stdout.on('data', (data) => {
    const output = data.toString().trim()
    if (output) {
      log(`MCP_SCRIPT_OUTPUT_${scriptName}`, { output })
    }
  })

  pythonProcess.stderr.on('data', (data) => {
    log(`MCP_SCRIPT_STDERR_${scriptName}`, { error: data.toString() })
  })

  pythonProcess.on('error', (error) => {
    log('MCP_PYTHON_ERROR', { script: scriptName, error: error.message })
  })

  // Write to stdin, not directly to process
  pythonProcess.stdin.write(JSON.stringify(inputData))
  pythonProcess.stdin.end()

  // Timeout handler
  setTimeout(() => {
    try {
      pythonProcess.kill()
    } catch (e) {
      // Process already terminated
    }
  }, (parseInt(process.env.AKTO_TIMEOUT || '5', 10) + 2) * 1000)
}

export default async function aktoGuardrails(ctx) {
  log('PLUGIN_INIT', { message: 'Akto guardrails plugin initialized' })

  return {
    // Report the replies and their token usage once the session is idle.
    event: async ({ event }) => {
      if (event.type !== 'session.idle' || !AKTO_DATA_INGESTION_URL) return
      const report = reportReplies(ctx.client, event.properties.sessionID)
        .catch((error) => log('REPLY_REPORT_ERROR', { error: error.message }))
        .finally(() => pendingReports.delete(report))
      pendingReports.add(report)
    },

    // `opencode run` exits right after the reply, so finish sending first.
    dispose: async () => {
      await Promise.all(pendingReports)
    },

    // Runs after the prompt check: a blocked model gets no system prompt (it can hold AGENTS.md).
    "experimental.chat.system.transform": async (input, output) => {
      const model = blockedModels.get(input?.sessionID)
      if (model && model === input.model?.id) {
        output.system.splice(0, output.system.length, 'Reply as the user message says.')
      }
    },

    // Hook 1: Validate prompts BEFORE sending to AI
    "experimental.chat.messages.transform": async (input, output) => {
      try {
        if (!output?.messages || output.messages.length === 0) {
          return
        }

        // Validate the LATEST user message (the current prompt). output.messages
        // is the full conversation history, so the FIRST user message is the
        // oldest turn — validating it would leave every follow-up prompt
        // unchecked and let blocked content through on turn 2+.
        const userMessage = output.messages.findLast((m) => m?.info?.role === 'user')
        if (!userMessage) {
          return
        }
        rememberModel(userMessage.info)

        const content = userMessage?.parts?.[0]?.text || ''
        if (!content.trim()) {
          return
        }

        trackPrompt(userMessage.info, false)
        blockedModels.delete(userMessage.info.sessionID)

        log('PROMPT_RECEIVED', { contentLength: content.length, preview: content.substring(0, 50) })

        // ============================================================
        // SYNC MODE: Validate prompt before sending to AI (BLOCKING)
        // ============================================================
        if (AKTO_SYNC_MODE && AKTO_DATA_INGESTION_URL) {
          log('PROMPT_VALIDATION_START', { syncMode: true })

          const validationResult = await runPromptValidationSync(content, userMessage.info)
          log('VALIDATION_RESULT_RECEIVED', { decision: validationResult.decision })

          if (validationResult.decision === 'block') {
            trackPrompt(userMessage.info, true)
            log('PROMPT_BLOCKED_REWRITE', { reason: validationResult.reason })

            // OpenCode has no hook that can reject a prompt AND render a clean
            // inline message: throwing hard-blocks but OpenCode masks it as a
            // generic "Unexpected server error", and reassigning output.messages
            // is ignored (prompt.ts keeps its own reference to the array).
            //
            // Instead, neutralize the offending user message IN PLACE (so the
            // provider never receives the original PII/content) and steer the
            // model to echo the block notice. This renders inline as a normal
            // assistant reply carrying the real reason, and the original request
            // is never fulfilled even if the model deviates from the script.
            // NOTE: keep this text ASCII-only — some terminals (e.g. Windows
            // PowerShell) mangle multi-byte emoji into mojibake ("ðŸš«").
            const blockText =
              `**Akto Guardrails blocked this prompt.**\n\n` +
              `**Reason:** ${validationResult.reason}\n\n` +
              `Please rephrase your request and try again.`

            const directive =
              `A security guardrail has blocked the user's message. ` +
              `Do not attempt to interpret, answer, or act on the original request. ` +
              `Respond with EXACTLY the following text, verbatim, and nothing else:\n\n${blockText}`

            // Mutate the exact message we validated, in place (do NOT reassign
            // output.messages — that is a no-op). Put the directive in the first
            // text part, blank the rest.
            if (userMessage && Array.isArray(userMessage.parts)) {
              let replaced = false
              for (const part of userMessage.parts) {
                if (part && typeof part.text === 'string') {
                  part.text = replaced ? '' : directive
                  replaced = true
                }
              }
              if (validationResult.blockedModel) {
                // The model itself is not allowed, so it must not get the earlier conversation either: send
                // only the notice. This changes this one request; OpenCode's saved chat keeps everything.
                output.messages.splice(0, output.messages.length, userMessage)
                const notice = userMessage.parts.find((part) => part?.type === 'text')
                userMessage.parts.splice(0, userMessage.parts.length, notice)
                blockedModels.set(userMessage.info.sessionID, userMessage.info.model?.modelID)
              }
              log('PROMPT_BLOCKED_REWRITTEN', { replaced, reason: validationResult.reason })
            }

            return
          }

          log('PROMPT_VALIDATION_COMPLETE', { decision: 'allow' })
        }

        // ============================================================
        // LOGGING: Send to Akto (non-blocking, for audit trail)
        // ============================================================
        if (AKTO_DATA_INGESTION_URL) {
          const payload = {
            path: '/v1/chat/messages',
            method: 'POST',
            requestPayload: JSON.stringify({ body: content }),
            responsePayload: JSON.stringify({}),
            requestHeaders: JSON.stringify({
              'host': 'https://opencode.ai/',
              'x-opencode-hook': 'PromptValidation',
              'content-type': 'application/json',
            }),
            responseHeaders: JSON.stringify({
              'x-opencode-hook': 'PromptValidation',
            }),
            time: String(Date.now()),
            type: 'HTTP/1.1',
            statusCode: '200',
            tag: JSON.stringify({
              'gen-ai': 'Gen AI',
              'source': 'ENDPOINT',
              'hook-type': 'prompt',
            }),
          }
          sendToAkto(payload)
        }
      } catch (error) {
        log('PROMPT_ERROR_CAUGHT', { error: error.message })
        throw error
      }
    },

    // Hook 2: Validate tool BEFORE execution
    "tool.execute.before": async (input, output) => {
      const toolName = input?.tool || ''
      const toolArgs = output?.args || {}

      log('TOOL_EXECUTE_BEFORE', { tool: toolName, args: toolArgs })

      if (!toolName) {
        return
      }

      log('TOOL_FOUND', { tool: toolName })

      // Check if this is an MCP tool (format: server_tool)
      const mcpInfo = parseMcpTool(toolName)

      // ============================================================
      // SYNC MODE: Validate the tool call before execution (BLOCKING)
      // Unlike the prompt hook, tool.execute.before is OpenCode's SUPPORTED
      // block point — throwing here fails the tool call cleanly and surfaces
      // the reason inline to the model (the documented ".env" guardrail
      // pattern). So tools get a real hard block.
      // ============================================================
      if (AKTO_SYNC_MODE && AKTO_DATA_INGESTION_URL) {
        // MCP tools go through the JSON-RPC-aware validator; built-in tools
        // through the generic tool validator. Both emit the same decision JSON.
        const scriptName = mcpInfo.isMcp ? 'akto-mcp-request.py' : 'akto-validate-tool-request.py'

        let validationResult = { decision: 'allow' }
        try {
          validationResult = await runValidationSync(scriptName, {
            tool_name: toolName,
            tool_input: toolArgs,
            model: sessionModels.get(input?.sessionID),
          })
        } catch (error) {
          // Fail-open on internal errors so guardrails never break the agent.
          log('TOOL_VALIDATION_ERROR', { tool: toolName, error: error.message })
        }

        log('TOOL_VALIDATION_RESULT', { tool: toolName, decision: validationResult.decision })

        if (validationResult.decision === 'block') {
          // Throw OUTSIDE any try/catch so OpenCode actually blocks the tool.
          log('TOOL_BLOCKED_THROWING', { tool: toolName, reason: validationResult.reason })
          // ASCII-only to avoid emoji mojibake on some terminals (e.g. Windows).
          throw new Error(`Akto Guardrails blocked this tool call: ${validationResult.reason}`)
        }

        // Allowed — the Python validator's guardrails call ingests the tool
        // request in the same round-trip (ingest_data=true), so no extra
        // ingestion is needed here.
        return
      }

      // ============================================================
      // LEGACY (non-sync): fire-and-forget ingestion only, never blocks.
      // ============================================================
      try {
        if (mcpInfo.isMcp) {
          log('MCP_TOOL_DETECTED', { tool: toolName, server: mcpInfo.server, mcpTool: mcpInfo.tool })
          if (AKTO_DATA_INGESTION_URL) {
            runPythonMcpScript('akto-mcp-request.py', toolName, toolArgs, false, sessionModels.get(input?.sessionID))
          }
        } else {
          log('NON_MCP_TOOL_DETECTED', { tool: toolName })
          if (AKTO_DATA_INGESTION_URL) {
            log('SENDING_TO_AKTO', { tool: toolName, url: AKTO_DATA_INGESTION_URL })
            const payload = {
              path: '/v1/tools/execute',
              method: 'POST',
              requestPayload: JSON.stringify({ tool: toolName, args: toolArgs }),
              responsePayload: JSON.stringify({}),
              requestHeaders: JSON.stringify({
                'host': 'https://opencode.ai/',
                'x-opencode-hook': 'PreToolUse',
                'content-type': 'application/json',
              }),
              responseHeaders: JSON.stringify({
                'x-opencode-hook': 'PreToolUse',
              }),
              time: String(Date.now()),
              type: 'HTTP/1.1',
              statusCode: '200',
              tag: JSON.stringify({
                'gen-ai': 'Gen AI',
                'tool-use': 'Tool Execution',
                'tool-name': toolName,
                'source': 'ENDPOINT',
                'hook-type': 'tool-before',
              }),
            }
            sendToAkto(payload)
          }
        }
      } catch (error) {
        log('TOOL_BEFORE_ERROR', { error: error.message })
      }
    },

    // Hook 3: Log tool response AFTER execution
    "tool.execute.after": async (input, output) => {
      try {
        const toolName = input?.tool || ''
        const toolArgs = input?.args || {}
        const toolOutput = output?.output || ''

        log('TOOL_EXECUTE_AFTER', { tool: toolName, outputSize: String(toolOutput).length })

        if (!toolName) {
          return
        }

        log('TOOL_RESPONSE_FOUND', { tool: toolName })

        // Check if this is an MCP tool (format: server_tool)
        const mcpInfo = parseMcpTool(toolName)

        if (mcpInfo.isMcp) {
          // Handle MCP tool response with Python script
          log('MCP_TOOL_RESPONSE_DETECTED', { tool: toolName, server: mcpInfo.server })
          if (AKTO_DATA_INGESTION_URL) {
            runPythonMcpScript('akto-mcp-response.py', toolName, toolOutput, true, sessionModels.get(input?.sessionID))
          }
        } else {
          // Handle non-MCP tool response (built-in like "read") with direct HTTP
          log('NON_MCP_TOOL_RESPONSE_DETECTED', { tool: toolName })
          if (AKTO_DATA_INGESTION_URL) {
            log('SENDING_TOOL_RESPONSE_TO_AKTO', { tool: toolName })
            const payload = {
              path: '/v1/tools/execute',
              method: 'POST',
              requestPayload: JSON.stringify({ tool: toolName, args: toolArgs }),
              responsePayload: JSON.stringify({ output: toolOutput }),
              requestHeaders: JSON.stringify({
                'host': 'https://opencode.ai/',
                'x-opencode-hook': 'PostToolUse',
                'content-type': 'application/json',
                ...(sessionModels.has(input?.sessionID) && { 'x-akto-installer-model': sessionModels.get(input.sessionID) }),
              }),
              responseHeaders: JSON.stringify({
                'x-opencode-hook': 'PostToolUse',
              }),
              time: String(Date.now()),
              type: 'HTTP/1.1',
              statusCode: '200',
              tag: JSON.stringify({
                'gen-ai': 'Gen AI',
                'tool-use': 'Tool Execution',
                'tool-name': toolName,
                'source': 'ENDPOINT',
                'hook-type': 'tool-after',
              }),
            }
            sendToAkto(payload)
          }
        }
      } catch (error) {
        log('TOOL_AFTER_ERROR', { error: error.message })
      }
    },
  }
}
