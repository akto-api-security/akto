/**
 * Akto Guardrails Plugin for OpenCode
 * Checks prompts and tool calls against Akto's guardrails and reports them, tool results and answers to Akto.
 * The Python scripts next to this file talk to Akto; this file only connects them to OpenCode's hooks.
 * Tools of MCP servers are called <server>_<tool>, built-in ones have plain names like "read".
 */

const fs = require('fs')
const path = require('path')
const { spawn } = require('child_process')

const LOG_DIR = `${process.env.HOME}/.config/opencode/akto/logs`
const MAX_LOG_SIZE = 10 * 1024 * 1024 // the previous log is kept as .1
const OPENCODE_DIR = path.dirname(__filename)
const AKTO_DATA_INGESTION_URL = process.env.AKTO_DATA_INGESTION_URL || ''
const AKTO_SYNC_MODE = (process.env.AKTO_SYNC_MODE || 'true').toLowerCase() === 'true'
const AKTO_TIMEOUT = parseInt(process.env.AKTO_TIMEOUT || '5', 10) * 1000
// Built-in tools run very often and their results are whole files, so these are only reported on request.
const REPORT_BUILTIN_RESULTS = (process.env.AKTO_INGEST_NON_MCP_TOOLS || 'false').toLowerCase() === 'true'
const BUILTIN_TOOLS_WITH_UNDERSCORE = [
  'apply_patch', 'plan_enter', 'plan_exit', 'list_mcp_resources', 'list_mcp_resource_templates', 'read_mcp_resource',
]

// Never pass prompts, tool arguments, results or the token to this: only names, sizes and decisions.
function log(hookName, data) {
  try {
    fs.mkdirSync(LOG_DIR, { recursive: true })
    const logFile = path.join(LOG_DIR, 'akto-guardrails.log')
    if (fs.existsSync(logFile) && fs.statSync(logFile).size > MAX_LOG_SIZE) {
      fs.renameSync(logFile, `${logFile}.1`)
    }
    fs.appendFileSync(logFile, `[${new Date().toISOString()}] [${hookName}] ${JSON.stringify(data)}\n`)
  } catch (e) {
    // A full disk must not stop OpenCode.
  }
}

function isMcpTool(toolName) {
  return toolName.indexOf('_') > 0 && !BUILTIN_TOOLS_WITH_UNDERSCORE.includes(toolName)
}

// Runs a script with `inputData` as JSON on stdin. Its last line on stdout is the decision.
// Resolves to { decision: 'block', reason } or { decision: 'allow' }, and to allow on any
// error or timeout, so that guardrails never break the agent.
function runValidation(scriptName, inputData) {
  return new Promise((resolve) => {
    const allow = (event, data) => {
      log(event, { script: scriptName, ...data })
      resolve({ decision: 'allow' })
    }
    const scriptPath = path.join(OPENCODE_DIR, scriptName)
    if (!fs.existsSync(scriptPath)) {
      allow('SCRIPT_NOT_FOUND', { path: scriptPath })
      return
    }

    const pythonProcess = spawn('python3', [scriptPath], {
      stdio: ['pipe', 'pipe', 'pipe'],
      windowsHide: true,
    })
    let stdoutData = ''
    let stderrData = ''
    pythonProcess.stdout.on('data', (data) => { stdoutData += data.toString() })
    pythonProcess.stderr.on('data', (data) => { stderrData += data.toString() })
    pythonProcess.stdin.on('error', () => {}) // the script ended early: 'close' has the result

    const timeoutHandle = setTimeout(() => {
      pythonProcess.kill()
      allow('VALIDATION_TIMEOUT', { timeout: AKTO_TIMEOUT })
    }, AKTO_TIMEOUT)

    pythonProcess.on('error', (error) => {
      clearTimeout(timeoutHandle)
      allow('VALIDATION_ERROR', { error: error.message })
    })
    pythonProcess.on('close', (code) => {
      clearTimeout(timeoutHandle)
      if (stderrData) {
        log('VALIDATION_STDERR', { script: scriptName, stderr: stderrData.substring(0, 500) })
      }
      const lastLine = stdoutData.trim().split('\n').pop()
      if (lastLine) {
        try {
          const result = JSON.parse(lastLine)
          if (result.decision === 'block') {
            log('VALIDATION_BLOCKED', { script: scriptName, reason: result.reason })
            resolve({ decision: 'block', reason: result.reason })
            return
          }
        } catch (e) {
          log('VALIDATION_PARSE_ERROR', { script: scriptName, error: e.message })
        }
      }
      allow('VALIDATION_ALLOWED', { statusCode: code })
    })

    pythonProcess.stdin.end(JSON.stringify(inputData))
  })
}

// Runs a script in the background. It may outlive OpenCode: "opencode run" ends right after the answer.
function report(scriptName, inputData) {
  const scriptPath = path.join(OPENCODE_DIR, scriptName)
  if (!fs.existsSync(scriptPath)) {
    log('SCRIPT_NOT_FOUND', { script: scriptName, path: scriptPath })
    return
  }
  const pythonProcess = spawn('python3', [scriptPath], {
    stdio: ['pipe', 'ignore', 'ignore'],
    detached: process.platform !== 'win32',
    windowsHide: true,
  })
  pythonProcess.on('error', (error) => log('REPORT_ERROR', { script: scriptName, error: error.message }))
  pythonProcess.stdin.on('error', () => {})
  pythonProcess.stdin.end(JSON.stringify(inputData))
  pythonProcess.unref()
}

// In async mode the script only reports, and nothing waits for it.
async function check(scriptName, inputData) {
  if (AKTO_SYNC_MODE) {
    return runValidation(scriptName, inputData)
  }
  report(scriptName, inputData)
  return { decision: 'allow' }
}

// What the user wrote. OpenCode adds synthetic parts of its own, such as the contents of attached files.
function userText(parts) {
  return (parts || [])
    .filter((part) => part?.type === 'text' && !part.synthetic && typeof part.text === 'string')
    .map((part) => part.text)
    .join('\n')
}

// Keep these texts ASCII-only: some terminals (e.g. Windows PowerShell) mangle multi-byte emoji.
function blockNotice(reason) {
  return `**Akto Guardrails blocked this prompt.**\n\n**Reason:** ${reason}\n\nPlease rephrase your request and try again.`
}

function blockDirective(reason) {
  return `A security guardrail has blocked the user's message. ` +
    `Do not attempt to interpret, answer, or act on the original request. ` +
    `Respond with EXACTLY the following text, verbatim, and nothing else:\n\n${blockNotice(reason)}`
}

// Changes the array in place: OpenCode keeps its own reference to it. Attachments go, too.
function replaceParts(parts, text) {
  const first = parts.find((part) => part?.type === 'text')
  if (first) {
    first.text = text
    first.synthetic = false
    parts.splice(0, parts.length, first)
  }
}

export default async function aktoGuardrails(ctx) {
  log('PLUGIN_INIT', { message: 'Akto guardrails plugin initialized' })

  const checked = new Set() // ids of the user messages that Akto has seen
  const blocked = new Map() // id of a blocked user message -> reason
  const prompts = new Map() // session -> its current prompt, for the record of the answer
  const compacting = new Set() // sessions whose next text is a summary, not an answer

  async function checkPrompt(message, parts, sessionID) {
    prompts.delete(sessionID)
    const prompt = userText(parts)
    if (!AKTO_DATA_INGESTION_URL || !prompt.trim()) {
      return
    }
    checked.add(message.id)
    log('PROMPT_RECEIVED', { contentLength: prompt.length })
    const result = await check('akto-validate-prompt.py', { prompt })
    if (result.decision === 'block') {
      blocked.set(message.id, result.reason)
    } else {
      prompts.set(sessionID, prompt)
    }
  }

  return {
    // Hook 1: check the prompt BEFORE OpenCode stores it. OpenCode has no hook that can reject a prompt, so a
    // blocked one is replaced by the notice. Everything that is made from the stored prompt then has only the
    // notice: the request for the session's title, which no other hook sees, and all later turns.
    "chat.message": async (input, output) => {
      try {
        await checkPrompt(output.message, output.parts, output.message.sessionID)
        const reason = blocked.get(output.message.id)
        if (reason !== undefined) {
          replaceParts(output.parts, blockNotice(reason))
          log('PROMPT_BLOCKED_REPLACED', { reason })
        }
      } catch (error) {
        log('PROMPT_ERROR_CAUGHT', { error: error.message })
      }
    },

    // Hook 2: the messages on their way to the model. Has the model repeat the notice, so that the user sees it
    // as the answer. Also checks the prompt if the hook above did not get it.
    "experimental.chat.messages.transform": async (input, output) => {
      try {
        const last = output?.messages?.findLast((m) => m?.info?.role === 'user')
        if (!last) {
          return
        }
        if (!checked.has(last.info.id)) {
          await checkPrompt(last.info, last.parts, last.info.sessionID)
        }
        for (const message of output.messages) {
          const reason = blocked.get(message?.info?.id)
          if (reason !== undefined) {
            replaceParts(message.parts, message === last ? blockDirective(reason) : blockNotice(reason))
          }
        }
      } catch (error) {
        log('PROMPT_ERROR_CAUGHT', { error: error.message })
      }
    },

    // Hook 3: check a tool call BEFORE it runs. Throwing is OpenCode's supported way to stop a tool: the
    // call fails and the model gets the reason.
    "tool.execute.before": async (input, output) => {
      const toolName = input?.tool || ''
      if (!toolName || !AKTO_DATA_INGESTION_URL) {
        return
      }
      const isMcp = isMcpTool(toolName)
      log('TOOL_EXECUTE_BEFORE', { tool: toolName, isMcp })

      let result = { decision: 'allow' }
      try {
        result = await check(isMcp ? 'akto-mcp-request.py' : 'akto-validate-tool-request.py', {
          tool_name: toolName,
          tool_input: output?.args || {},
        })
      } catch (error) {
        log('TOOL_VALIDATION_ERROR', { tool: toolName, error: error.message })
      }
      if (result.decision === 'block') {
        // Outside of any try/catch, or OpenCode would run the tool.
        log('TOOL_BLOCKED_THROWING', { tool: toolName, reason: result.reason })
        throw new Error(`Akto Guardrails blocked this tool call: ${result.reason}`)
      }
    },

    // Hook 4: report the result of a tool.
    "tool.execute.after": async (input, output) => {
      try {
        const toolName = input?.tool || ''
        const isMcp = isMcpTool(toolName)
        if (!toolName || !AKTO_DATA_INGESTION_URL || !(isMcp || REPORT_BUILTIN_RESULTS)) {
          return
        }
        // Built-in tools have `output`, MCP tools the `content` of the MCP protocol.
        const toolOutput = output?.output ?? { content: (output?.content || []).filter((c) => !['image', 'audio'].includes(c?.type)) }
        log('TOOL_EXECUTE_AFTER', { tool: toolName, isMcp })
        report(isMcp ? 'akto-mcp-response.py' : 'akto-validate-tool-response.py', {
          tool_name: toolName,
          tool_input: input?.args || {},
          tool_response: toolOutput,
        })
      } catch (error) {
        log('TOOL_AFTER_ERROR', { error: error.message })
      }
    },

    "experimental.session.compacting": async (input) => {
      compacting.add(input.sessionID)
    },

    // Hook 5: report what the model answered. The user has already seen it, so it can't be blocked.
    "experimental.text.complete": async (input, output) => {
      try {
        const prompt = prompts.get(input.sessionID) // none after a blocked prompt
        if (compacting.delete(input.sessionID) || !prompt || !output?.text?.trim()) {
          return
        }
        log('ANSWER_COMPLETE', { contentLength: output.text.length })
        report('akto-validate-prompt.py', { prompt, response: output.text })
      } catch (error) {
        log('ANSWER_ERROR', { error: error.message })
      }
    },
  }
}
