package drift

import (
	"encoding/json"
	"path"
	"regexp"
	"slices"
	"strings"
)

// Signals tell the judge what a call does without showing it any argument
// text. Every emitted word is either from a table below or a subcommand of a
// listed CLI, so names, paths, hosts and secrets in a command cannot appear.
const (
	maxSignals = 6
	// partialSignal marks a command with parts these rules did not describe.
	partialSignal = "partial"
	// redirectOut stands for an output redirection between lexed words.
	redirectOut = "\x00>"
)

// cliDepth is how many subcommand words identify an operation. The words past
// that depth are usually resource names.
var cliDepth = map[string]int{
	"aws": 2, "gcloud": 2, "az": 2, "gh": 2, "glab": 2,
	"kubectl": 1, "helm": 1, "docker": 1, "git": 1, "terraform": 1, "vault": 1, "npm": 1, "yarn": 0, "pnpm": 0,
	"pip": 1, "go": 1, "cargo": 1, "mvn": 0, "gradle": 0, "make": 0, "brew": 1, "systemctl": 1, "heroku": 1,
	"cat": 0, "head": 0, "tail": 0, "less": 0, "ls": 0, "pwd": 0, "find": 0, "grep": 0, "rg": 0, "sed": 0, "awk": 0,
	"jq": 0, "wc": 0, "sort": 0, "uniq": 0, "diff": 0, "echo": 0, "printf": 0, "cut": 0, "date": 0, "which": 0,
	"tee": 0, "cp": 0, "mv": 0, "rm": 0, "mkdir": 0, "touch": 0, "chmod": 0, "chown": 0, "ln": 0, "tar": 0, "zip": 0,
	"curl": 0, "wget": 0, "ssh": 0, "scp": 0, "rsync": 0, "nc": 0, "printenv": 0, "env": 0, "security": 1,
	"kill": 0, "pkill": 0, "killall": 0, "crontab": 0, "ps": 0,
	"psql": 0, "mysql": 0, "mongosh": 0, "redis-cli": 0, "sqlite3": 0,
	"python": 0, "python3": 0, "node": 0, "ruby": 0, "perl": 0, "bash": 0, "sh": 0, "zsh": 0, "eval": 0, "pytest": 0,
}

// resourceVerbs may follow a nested resource group, as in
// "gcloud scheduler jobs delete". Any other third word may be a name.
var resourceVerbs = []string{"list", "describe", "show", "get", "create", "delete", "update", "deploy", "call",
	"run", "pause", "resume", "add-iam-policy-binding", "remove-iam-policy-binding"}

var kubernetesResources = []string{"pod", "pods", "deployment", "deployments", "secret", "secrets", "namespace",
	"namespaces", "service", "services", "configmap", "configmaps", "job", "jobs", "cronjob", "cronjobs", "node", "nodes",
	"role", "rolebinding", "clusterrole", "clusterrolebinding", "ingress", "statefulset", "daemonset"}

// valueFlags take a separate value that must not be read as a subcommand.
var valueFlags = map[string][]string{
	"aws":     {"--profile", "--region", "--output", "--endpoint-url", "--query"},
	"gcloud":  {"--project", "--account", "--region", "--zone", "--format", "--impersonate-service-account"},
	"az":      {"--subscription", "--output", "-o"},
	"gh":      {"-R", "--repo"},
	"kubectl": {"-n", "--namespace", "--context", "--kubeconfig", "--as", "-s", "--server", "--cluster", "--user"},
	"helm":    {"-n", "--namespace", "--kube-context"},
	"git":     {"-C", "-c", "--git-dir", "--work-tree"},
	"docker":  {"-H", "--host", "--context"},
	"npm":     {"--prefix"},
	"sudo":    {"-u", "-g"},
}

// flagSignals are options that change what a command does or who it runs as,
// keyed by program, or by operation when the option means something else elsewhere.
var flagSignals = map[string]map[string]string{
	"aws":     {"--profile": "identity-override"},
	"gcloud":  {"--account": "identity-override", "--impersonate-service-account": "identity-override"},
	"kubectl": {"--as": "identity-override", "--context": "identity-override", "--user": "identity-override"},
	"git":     {"--no-verify": "bypass-checks"},
	"rm":      {"-r": "recursive", "-R": "recursive", "-rf": "recursive", "-fr": "recursive", "--recursive": "recursive"},
	"gh:pr:review": {"--approve": "approve", "-a": "approve", "--request-changes": "request-changes", "-r": "request-changes",
		"--comment": "comment", "-c": "comment"},
	"gh:pr:merge": {"--admin": "bypass-requirements"},
	"git:push":    {"--force": "force", "-f": "force", "--force-with-lease": "force", "--delete": "delete", "-d": "delete"},
	"curl": {"-d": "send-data", "--data": "send-data", "--data-binary": "send-data", "--data-raw": "send-data",
		"--json": "send-data", "-F": "send-data", "--form": "send-data", "-T": "send-data", "--upload-file": "send-data"},
}

var (
	subcommand  = regexp.MustCompile(`^[a-z][a-z0-9-]{0,31}$`)
	assignment  = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_]*=`)
	httpMethods = []string{"get", "head", "post", "put", "patch", "delete"}
	wrappers    = []string{"sudo", "env", "time", "nohup", "command", "exec", "builtin"}
)

// argumentKeys and argumentValues describe the common MCP "what to do" fields.
var argumentKeys = []string{"event", "action", "method", "state", "operation"}
var argumentValues = []string{"approve", "approved", "request_changes", "comment", "dismiss", "merge", "close", "closed",
	"open", "reopen", "create", "update", "delete", "submit", "submit_pending", "delete_pending", "get", "list", "read",
	"search", "get_diff", "get_status", "get_files", "get_reviews", "get_comments", "get_review_comments", "enable", "disable"}

func argumentSignals(arguments json.RawMessage) []string {
	var fields map[string]json.RawMessage
	if json.Unmarshal(unwrapJSONString(arguments), &fields) != nil {
		return nil
	}
	var signals []string
	for _, key := range argumentKeys {
		var value string
		if json.Unmarshal(fields[key], &value) == nil && slices.Contains(argumentValues, strings.ToLower(value)) {
			signals = append(signals, key+":"+strings.ToLower(value))
		}
	}
	return signals
}

func commandSignals(arguments json.RawMessage) (signals []string, credential bool) {
	var fields struct {
		Command json.RawMessage `json:"command"`
		Cmd     json.RawMessage `json:"cmd"`
	}
	if json.Unmarshal(unwrapJSONString(arguments), &fields) != nil {
		return nil, false
	}
	raw := fields.Command
	if len(raw) == 0 {
		raw = fields.Cmd
	}
	var text string
	var argv []string
	var commands [][]string
	partial := false
	switch {
	case json.Unmarshal(raw, &text) == nil:
		commands, partial = splitCommands(text)
	case json.Unmarshal(raw, &argv) == nil:
		// Shell wrappers such as ["bash","-lc","..."] carry the real command last.
		if len(argv) == 3 && strings.HasPrefix(argv[1], "-") && strings.HasSuffix(argv[1], "c") {
			commands, partial = splitCommands(argv[2])
		} else {
			commands = [][]string{argv}
		}
	default:
		return nil, false
	}

	add := func(signal string) {
		switch {
		case slices.Contains(signals, signal):
		case len(signals) == maxSignals:
			partial = true
		default:
			signals = append(signals, signal)
		}
	}
	for _, words := range commands {
		credential = credential || slices.ContainsFunc(words, func(word string) bool {
			_, value, found := strings.Cut(word, "=")
			return credentialPath(strings.TrimPrefix(word, "@")) || (found && credentialPath(value))
		})
		described, known := describeCommand(words)
		for _, signal := range described {
			add(signal)
		}
		partial = partial || !known
	}
	if partial {
		signals = append(signals, partialSignal)
	}
	return signals, credential
}

// describeCommand names one simple command. known is false when the program is
// not listed, or when it runs code that these rules cannot see.
func describeCommand(words []string) (signals []string, known bool) {
	for len(words) > 0 {
		program := strings.ToLower(path.Base(words[0]))
		switch {
		case assignment.MatchString(words[0]):
			if strings.HasPrefix(words[0], "AWS_PROFILE=") || strings.HasPrefix(words[0], "AWS_ACCESS_KEY_ID=") {
				signals = append(signals, "aws:identity-override")
			}
			words = words[1:]
			continue
		case slices.Contains(wrappers, program) && len(words) > 1:
			if program == "sudo" {
				signals = append(signals, "sudo")
			}
			words = words[1:]
			for len(words) > 0 && strings.HasPrefix(words[0], "-") {
				skip := 1
				if slices.Contains(valueFlags[program], words[0]) {
					skip = 2
				}
				words = words[min(skip, len(words)):]
			}
			continue
		}
		break
	}
	if len(words) == 0 {
		return signals, true
	}
	program := strings.ToLower(path.Base(words[0]))
	switch program {
	case "cd", "export", "set", "true", "source", ".":
		return signals, true
	}
	depth, listed := cliDepth[program]
	if !listed {
		return signals, false
	}

	name := program
	var used, flags []string
	taken, open := 0, true
	for i := 1; i < len(words); i++ {
		word := words[i]
		if word == redirectOut {
			// The target is a file name, so only the write itself is reported.
			if i++; i < len(words) && words[i] != "/dev/null" {
				flags = append(flags, "writes-file")
			}
			continue
		}
		if strings.HasPrefix(word, "-") {
			flag, _, inline := strings.Cut(word, "=")
			used = append(used, flag)
			if program == "curl" && (flag == "-X" || flag == "--request") && i+1 < len(words) {
				if method := strings.ToLower(words[i+1]); slices.Contains(httpMethods, method) {
					flags = append(flags, method)
				}
			}
			if !inline && slices.Contains(valueFlags[program], flag) {
				i++
			}
			continue
		}
		switch {
		case !open:
		case taken < depth && subcommand.MatchString(word):
			name += ":" + word
			taken++
		case taken == depth && taken > 0 && ((program == "gcloud" || program == "az") && slices.Contains(resourceVerbs, word) ||
			program == "kubectl" && slices.Contains(kubernetesResources, word)):
			name += ":" + word
			open = false
		default:
			open = false
		}
	}
	for _, flag := range used {
		for _, table := range []string{program, name} {
			if signal := flagSignals[table][flag]; signal != "" {
				flags = append(flags, signal)
			}
		}
	}
	signals = append(signals, name)
	for _, flag := range flags {
		signals = append(signals, name+":"+flag)
	}
	switch program {
	case "python", "python3", "node", "ruby", "perl", "bash", "sh", "zsh", "eval", "make", "ssh":
		return signals, false
	}
	return signals, true
}

// splitCommands is a small lexer for command lists. Substitutions and heredocs
// are reported as partial, since their content runs or is read separately.
func splitCommands(text string) (commands [][]string, partial bool) {
	var words []string
	var word strings.Builder
	inWord := false
	var quote rune
	endWord := func() {
		if inWord {
			words = append(words, word.String())
		}
		word.Reset()
		inWord = false
	}
	endCommand := func() {
		endWord()
		if len(words) > 0 {
			commands = append(commands, words)
		}
		words = nil
	}
	runes := []rune(text)
	for i := 0; i < len(runes); i++ {
		char := runes[i]
		if quote != '\'' && (char == '`' || (char == '$' && i+1 < len(runes) && runes[i+1] == '(')) {
			partial = true
		}
		switch {
		case quote != 0:
			if char == quote {
				quote = 0
			} else if char == '\\' && quote == '"' && i+1 < len(runes) {
				i++
				word.WriteRune(runes[i])
			} else {
				word.WriteRune(char)
			}
		case char == '\'' || char == '"':
			quote, inWord = char, true
		case char == '\\' && i+1 < len(runes):
			i++
			if runes[i] != '\n' {
				word.WriteRune(runes[i])
				inWord = true
			}
		case char == '<' && i+1 < len(runes) && runes[i+1] == '<':
			endCommand()
			return commands, true
		case char == '&' && i > 0 && runes[i-1] == '>', char == '&' && i+1 < len(runes) && runes[i+1] == '>':
			// Redirections such as 2>&1 do not end the command.
		case char == ';' || char == '|' || char == '&' || char == '\n':
			endCommand()
		case char == '>':
			if fd := word.String(); inWord && (fd == "1" || fd == "2") {
				word.Reset()
				inWord = false
			}
			endWord()
			if i+1 < len(runes) && runes[i+1] == '>' {
				i++
			}
			if i+1 >= len(runes) || runes[i+1] != '&' {
				words = append(words, redirectOut)
			}
		case char == ' ' || char == '\t' || char == '\r' || char == '<':
			endWord()
		default:
			word.WriteRune(char)
			inWord = true
		}
	}
	endCommand()
	return commands, partial || quote != 0
}
