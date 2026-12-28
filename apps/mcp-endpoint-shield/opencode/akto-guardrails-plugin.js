/**
 * Akto Guardrails Plugin for OpenCode
 * Checks prompts and tool calls against Akto's guardrails and reports them, tool results and answers to Akto.
 * The Python scripts next to this file talk to Akto; this file only connects them to OpenCode's hooks.
 * Tools of MCP servers are called <server>_<tool>, built-in ones have plain names like "read".
 * OpenCode 1 calls server() and OpenCode 2 calls setup(), see the end of this file.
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
// The reason, if one of the complete lines is a decision to block.
function blockReason(output) {
  for (const line of output.split('\n').slice(0, -1)) {
    try {
      const result = JSON.parse(line)
      if (result?.decision === 'block') {
        return result.reason || 'Policy violation'
      }
    } catch (e) {
      // Not a decision.
    }
  }
  return undefined
}

function runValidation(scriptName, inputData) {
  return new Promise((resolve) => {
    const allow = (event, data) => {
      log(event, { script: scriptName, ...data })
      resolve({ decision: 'allow' })
    }
    let decided = false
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
    pythonProcess.stdout.on('data', (data) => {
      stdoutData += data.toString()
      // The script prints a block first and reports it to Akto afterwards. Waiting for its end could take longer
      // than the time limit, and then the blocked request would go through.
      const reason = decided ? undefined : blockReason(stdoutData)
      if (reason !== undefined) {
        decided = true
        clearTimeout(timeoutHandle)
        log('VALIDATION_BLOCKED', { script: scriptName, reason })
        resolve({ decision: 'block', reason })
      }
    })
    pythonProcess.stderr.on('data', (data) => { stderrData += data.toString() })
    pythonProcess.stdin.on('error', () => {}) // the script ended early: 'close' has the result

    const timeoutHandle = setTimeout(() => {
      pythonProcess.kill()
      allow('VALIDATION_TIMEOUT', { timeout: AKTO_TIMEOUT })
    }, AKTO_TIMEOUT)

    pythonProcess.on('error', (error) => {
      clearTimeout(timeoutHandle)
      if (!decided) allow('VALIDATION_ERROR', { error: error.message })
    })
    pythonProcess.on('close', (code) => {
      clearTimeout(timeoutHandle)
      if (stderrData) {
        log('VALIDATION_STDERR', { script: scriptName, stderr: stderrData.substring(0, 500) })
      }
      if (decided) {
        return
      }
      const reason = blockReason(`${stdoutData}\n`)
      if (reason !== undefined) {
        log('VALIDATION_BLOCKED', { script: scriptName, reason })
        resolve({ decision: 'block', reason })
        return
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

// Asks Akto about a tool call. Throws if it is blocked: both versions of OpenCode then don't run the tool, and the
// model gets the reason.
async function checkTool(toolName, isMcp, args) {
  if (!toolName || !AKTO_DATA_INGESTION_URL) {
    return
  }
  log('TOOL_EXECUTE_BEFORE', { tool: toolName, isMcp })
  let result = { decision: 'allow' }
  try {
    result = await check(isMcp ? 'akto-mcp-request.py' : 'akto-validate-tool-request.py', {
      tool_name: toolName,
      tool_input: args || {},
    })
  } catch (error) {
    log('TOOL_VALIDATION_ERROR', { tool: toolName, error: error.message })
  }
  if (result.decision === 'block') {
    // Outside of any try/catch, or OpenCode would run the tool.
    log('TOOL_BLOCKED_THROWING', { tool: toolName, reason: result.reason })
    throw new Error(`Akto Guardrails blocked this tool call: ${result.reason}`)
  }
}

function reportToolResult(toolName, isMcp, args, result) {
  if (!toolName || !AKTO_DATA_INGESTION_URL || !(isMcp || REPORT_BUILTIN_RESULTS)) {
    return
  }
  log('TOOL_EXECUTE_AFTER', { tool: toolName, isMcp })
  report(isMcp ? 'akto-mcp-response.py' : 'akto-validate-tool-response.py', {
    tool_name: toolName,
    tool_input: args || {},
    tool_response: result,
  })
}

const withoutMedia = (content) => (Array.isArray(content) ? content : []).filter((c) => !['image', 'audio', 'file'].includes(c?.type))

// ---------------------------------------------------------------- OpenCode 1
let isVersion1 = false

async function server() {
  isVersion1 = true
  log('PLUGIN_INIT', { message: 'Akto guardrails plugin initialized' })

  const checked = new Set() // ids of the user messages that Akto has seen
  const blocked = new Map() // id of a blocked user message -> reason
  const prompts = new Map() // session -> its current prompt, for the record of the answer
  const compacting = new Set() // sessions whose next text is a summary, not an answer

  async function checkPrompt(message, parts, sessionID) {
    const prompt = userText(parts)
    if (!AKTO_DATA_INGESTION_URL || !prompt.trim()) {
      return
    }
    prompts.delete(sessionID)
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
        prompts.delete(output.message.sessionID)
        compacting.delete(output.message.sessionID) // a compaction that failed left it behind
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
        // After OpenCode has compacted a long session, the last message is its own "continue": the prompt stays.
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
      await checkTool(input?.tool, isMcpTool(input?.tool || ''), output?.args)
    },

    // Hook 4: report the result of a tool.
    "tool.execute.after": async (input, output) => {
      try {
        // Built-in tools have `output`, MCP tools the `content` of the MCP protocol.
        reportToolResult(input?.tool, isMcpTool(input?.tool || ''), input?.args, output?.output ?? { content: withoutMedia(output?.content) })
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

// ---------------------------------------------------------------- OpenCode 2
// It does not run hooks of version 1. Its own ones do the same, with other names and events.
async function setup(ctx) {
  if (isVersion1 || !ctx.session?.hook || !ctx.tool?.hook) {
    return // recent releases of version 1 call this, too, but without these hooks
  }
  log('PLUGIN_INIT', { message: 'Akto guardrails plugin initialized', opencode: ctx.app?.version })
  const prompts = new Map() // session -> its current prompt, for the record of the answer

  // Hook 1: check the prompt before OpenCode stores it. A blocked one is replaced by the notice, attachments go,
  // too. The mark is stored with the message, so that hook 2 finds it again.
  await ctx.session.hook('prompt', async (event) => {
    try {
      prompts.delete(event.sessionID)
      const prompt = event.prompt?.text || ''
      if (!AKTO_DATA_INGESTION_URL || !prompt.trim()) {
        return
      }
      log('PROMPT_RECEIVED', { contentLength: prompt.length })
      const result = await check('akto-validate-prompt.py', { prompt })
      if (result.decision !== 'block') {
        prompts.set(event.sessionID, prompt)
        return
      }
      event.prompt.text = blockNotice(result.reason)
      event.prompt.files = event.prompt.agents = event.prompt.skills = undefined
      event.metadata = { ...event.metadata, aktoBlocked: result.reason }
      log('PROMPT_BLOCKED_REPLACED', { reason: result.reason })
    } catch (error) {
      log('PROMPT_ERROR_CAUGHT', { error: error.message })
    }
  })

  // Hook 2: has the model repeat the notice, so that the user sees it as the answer.
  await ctx.session.hook('context', (event) => {
    try {
      const last = event.messages.findLast((message) => message?.role === 'user')
      const reason = last?.metadata?.aktoBlocked
      if (reason !== undefined) {
        last.content = [{ type: 'text', text: blockDirective(reason) }]
      }
    } catch (error) {
      log('PROMPT_ERROR_CAUGHT', { error: error.message })
    }
  })

  // The tools of an MCP server have its name as their namespace. The names of plugins' tools look the same.
  const isMcp = async (event) => {
    const namespace = event.info?.options?.namespace
    if (event.info && !namespace) {
      return false
    }
    try {
      const servers = await ctx.mcp.list()
      const names = (Array.isArray(servers) ? servers : servers.data).map((server) => server.name.replace(/[^a-zA-Z0-9_-]/g, '_'))
      return event.info ? names.includes(namespace) : names.some((name) => event.tool.startsWith(`${name}_`)) // 2.0 has no info
    } catch (error) {
      log('MCP_LIST_ERROR', { error: error.message })
      return isMcpTool(event.tool)
    }
  }

  // Hook 3 and 4: tool calls and their results. Tools that the model calls from a program (the tool "execute")
  // come here one by one, too.
  await ctx.tool.hook('execute.before', async (event) => {
    await checkTool(event.tool, await isMcp(event), event.input)
  })
  await ctx.tool.hook('execute.after', async (event) => {
    try {
      if (event.status === 'completed') {
        const { content, output } = event.result || {}
        const mcp = await isMcp(event)
        const text = withoutMedia(typeof content === 'string' ? [{ type: 'text', text: content }] : content)
        reportToolResult(event.tool, mcp, event.input, mcp ? { content: text.length ? text : [{ type: 'text', text: JSON.stringify(output ?? null) }] } : content ?? output)
      }
    } catch (error) {
      log('TOOL_AFTER_ERROR', { error: error.message })
    }
  })

  // The answers. This stream has the sessions of all folders, but only this instance knows the prompts of its own.
  // Summaries and titles are other events.
  const controller = new AbortController()
  void (async () => {
    for await (const event of ctx.event.subscribe({ types: ['session.text.ended'], signal: controller.signal })) {
      if (event.type !== 'session.text.ended') {
        continue // 2.0 does not know the filter
      }
      const { sessionID, text } = event.data || {}
      const prompt = prompts.get(sessionID)
      if (prompt && text?.trim()) {
        log('ANSWER_COMPLETE', { contentLength: text.length })
        report('akto-validate-prompt.py', { prompt, response: text })
      }
    }
  })().catch((error) => log('ANSWER_ERROR', { error: error.message }))
  return () => controller.abort()
}

// OpenCode before 1.3.7 calls every export, so it needs a function. Version 2 accepts only an object, and always has
// Bun 1.4 or later. In between, both work.
const [bunMajor, bunMinor] = (process.versions.bun || '').split('.').map(Number)
export default bunMajor === 1 && bunMinor < 4 ? server : { id: 'akto-guardrails', server, setup }
