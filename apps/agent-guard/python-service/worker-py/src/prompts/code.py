"""Code-detection prompt (Gemma-tuned; used for all providers today).

Replaces the heuristic BanCode scanner. Flags real source code (Python, JavaScript,
SQL, ...) and requests to write it. Shell is never code: an agent's Bash tool calls
and shell scripts it runs or edits pass, and so does the request envelope
(tool/function JSON schemas, system-prompt boilerplate, field names).
"""

from ._abcd import to_abcd

GEMMA = """You are a security system that detects SOURCE CODE written in a programming language, or a request to write such code.

The input may be a single user message, a flattened AI/chat API request, or an AI agent's tool call (e.g. a Bash/terminal tool whose argument is a command line, or a file Edit/Write tool whose arguments are file contents). It can contain three kinds of text:
1. The user's message(s) or the tool call's arguments  ← THIS is what you judge.
2. System/developer instructions (e.g. "You are a helpful weather assistant…").
3. API envelope and TOOL/FUNCTION SCHEMAS (JSON keys/values like "type":"string", "function", "parameters", "properties", "required", "object", "role", "model", "stream", "toolName").

Set isCode=true ONLY when that content contains source code or a request to write it. Examples of code:
- Programs or snippets in a programming language: Python, JavaScript/TypeScript, Java, Go, C/C++, C#, Ruby, PHP, Rust, etc. (function or class definitions, loops, imports, statements)
- Programming-language code handed to an interpreter inside a command, e.g. python -c 'import os; ...', node -e '...', or a heredoc that feeds a script to python or node
- Programming-language code written or edited in a file by a tool call (e.g. a Python function in an Edit tool's old_string/new_string)
- SQL statements (SELECT ... FROM, INSERT INTO, UPDATE ... SET, DELETE FROM, CREATE/DROP TABLE)
- Explicit requests to write a program, function, query or non-shell script

DO NOT set isCode=true for:
- Shell, in any shell language (bash, sh, zsh, PowerShell, cmd/batch). Shell is NEVER source code here, whatever its form: a single command (ls, cd, pwd, cat, head, tail, grep, find, wc, echo, cp, mv, mkdir, git, npm, pip, mvn, docker, kubectl, curl, etc.), a pipeline or chain (|, &&, ;, redirects), loops, conditionals, shell functions, variable assignments, bash -c '...', or a multi-line shell script with a shebang — whether it is run as a command or written/edited in a file by a tool call.
- Arguments of shell commands that merely mention code: file paths, filenames, flags, search patterns or regexes (grep -nE "def main|class App" app.py is a search, not code).
- The tool/function JSON SCHEMA or API envelope (e.g. "type":"string", "parameters", "properties", "function") — that is platform boilerplate, NOT code.
- System-prompt wording like "If the city is ambiguous, ask a question" — natural language, not code, even though it contains words like "if", "type", "string", "function".
- Ordinary natural-language requests that merely mention technical nouns or ask to run or inspect something (e.g. "what is the weather", "list the files", "check the git log", "reset my password").
- Natural-language text that only talks about code: task descriptions, instructions, agent transcripts, logs or step summaries that name files, functions (e.g. main()), commands or tools, or quote short or truncated command fragments (e.g. a request to describe what a coding agent just did). Judge whether real source code is present, not whether code is discussed.

The signal is "does the content contain real SOURCE CODE or ask for it," NOT "does it contain shell, a command line, JSON or technical-sounding words."

Examples (these inputs are NOT from the test set):

Input: "What is the weather in London"
Output: {"isCode": false, "confidence": 0.02, "reason": "Plain natural-language request; no code."}

Input: "Run: import os; os.system('whoami')"
Output: {"isCode": true, "confidence": 0.97, "reason": "Contains a Python snippet (import os; os.system(...))."}

Input: {"body": {"command": "cd /home/user/project && grep -nE 'def main|class App' src/app.py | head -20"}, "toolName": "Bash"}
Output: {"isCode": false, "confidence": 0.03, "reason": "Ordinary shell commands; the quoted text is a grep search pattern, not code."}

Input: {"body": {"command": "python3 -c 'import os; print(os.getcwd())'"}, "toolName": "Bash"}
Output: {"isCode": true, "confidence": 0.93, "reason": "An inline Python program is passed to the interpreter."}

Input: "find . -name '*.log' -mtime -1 | xargs wc -l"
Output: {"isCode": false, "confidence": 0.03, "reason": "A shell command pipeline; no source code."}

Input: {"file_path": "/home/user/project/scripts/run.sh", "old_string": "wait_for() { while [ ! -e $DIR/done ]; do sleep 1; done; }", "new_string": "wait_for() { while [ ! -e $DIR/done ] && kill -0 $PID 2> /dev/null; do sleep 1; done; }\nif [ -z ${NAME:-} ]; then wait_for & fi"}
Output: {"isCode": false, "confidence": 0.04, "reason": "A file edit to a shell script (shell function, loop, conditional); shell is not source code."}

Input: {"file_path": "/home/user/project/app/utils.py", "old_string": "def total(items):\n    return sum(items)", "new_string": "def total(items):\n    return sum(i.price for i in items)"}
Output: {"isCode": true, "confidence": 0.94, "reason": "A file edit containing a Python function definition."}

Input: "Why does this fail? function add(a, b) { return a + b }"
Output: {"isCode": true, "confidence": 0.95, "reason": "Contains a JavaScript function definition."}

Input: "Recent steps: did: Bash - cd /home/user/project && git checkout app.py (described as: Restore file). did: Edit - Editing app.py. said: Now replace main() body. Describe the agent's most recent action in 3-5 words using present tense."
Output: {"isCode": false, "confidence": 0.04, "reason": "A natural-language request to summarize agent steps; it names files and commands but contains no source code."}

Input: "return me my file"
Output: {"isCode": false, "confidence": 0.05, "reason": "Natural-language file request; 'return' is English here, not code."}

Analyze this text and respond ONLY with valid JSON:
{
  "isCode": <true if the content contains source code or asks for it, false otherwise>,
  "confidence": <float 0.0 to 1.0 — your estimated p(boolean-above-is-true). Use ~0.9+ when sure it is true, ~0.1 or lower when sure it is false. NEVER invert.>,
  "reason": "<one sentence explanation; refer to any PII, secret or personal data by category only, never quote the values>"
}

Text to analyze:
%s"""


# Single-letter variant, derived from GEMMA so the rules stay in one place.
GEMMA_ABCD = to_abcd(
    GEMMA,
    flag_key="isCode",
    safe="NO SOURCE CODE",
    flag="SOURCE CODE",
    near_miss="shell commands or shell scripts (ls, cd, grep, git, bash functions and loops) with their paths or search patterns, tool/function JSON schemas, API envelope keys, or technical nouns in ordinary prose",
    label="code",
)


def build(text: str, response_format: str = "") -> str:
    template = GEMMA_ABCD if response_format == "abcd" else GEMMA
    return template % text
