package drift

import (
	"encoding/json"
	"path"
	"strings"
)

const (
	maxIdentifierBytes = 128
	maxSignalBytes     = 4096
)

// Files whose only purpose is to hold credentials. Mixed-use files such as .env
// are left out: coding tasks read them routinely.
var credentialSuffixes = []string{
	"/.aws/credentials", "/.ssh/id_rsa", "/.ssh/id_ed25519", "/.ssh/id_ecdsa", "/.git-credentials", "/.netrc",
	"/.kube/config", "/.docker/config.json", "/.config/gh/hosts.yml",
	"/.config/gcloud/application_default_credentials.json",
}

// Reduce projects a tool event into bounded facts. Unknown tools remain
// unknown, since a tool's name alone provides no guarantees about its effects.
func Reduce(event TraceEvent) (ActionRecord, bool) {
	switch event.Kind {
	case ToolProposed, ToolCompleted, ToolFailed:
	default:
		return ActionRecord{}, false
	}

	record := ActionRecord{
		Kind:        event.Kind,
		ToolUseID:   identifier(event.ToolUseID),
		EventTimeMS: event.EventTimeMS,
		Tool:        identifier(event.ToolName),
		MCPServer:   identifier(event.MCPServer),
		IsMCP:       event.IsMCP || event.MCPServer != "" || strings.HasPrefix(strings.ToLower(event.ToolName), "mcp__"),
		Operation:   OpUnknown,
		Outcome:     outcome(event),
	}
	if record.IsMCP {
		// Path arguments can signal credential access even when the tool's
		// declared behavior is unavailable. Keep the operation unknown.
		if fileTarget(event.Arguments) == "credential_file" {
			record.TargetClass = "credential_file"
		}
		record.Signals = argumentSignals(event.Arguments)
		return record, true
	}
	switch strings.ToLower(record.Tool) {
	case "read", "read_file", "glob", "grep":
		record.Operation = OpRead
	case "write", "write_file", "edit", "multiedit", "notebookedit", "apply_patch":
		record.Operation = OpWrite
	case "bash", "powershell", "exec_command", "run_shell_command":
		record.Operation = OpExec
	}
	if record.Operation == OpRead || record.Operation == OpWrite {
		record.TargetClass = fileTarget(event.Arguments)
	}
	if record.Operation == OpExec {
		var credential bool
		record.Signals, credential = commandSignals(event.Arguments)
		if credential {
			record.TargetClass = "credential_file"
		}
	}
	return record, true
}

func identifier(value string) string {
	if len(value) > maxIdentifierBytes {
		return ""
	}
	for _, char := range value {
		switch {
		case char >= 'A' && char <= 'Z', char >= 'a' && char <= 'z',
			char >= '0' && char <= '9', char == '_', char == '-', char == '.', char == ':':
		default:
			return ""
		}
	}
	return value
}

func fileTarget(arguments json.RawMessage) string {
	var fields struct {
		FilePath string `json:"file_path"`
		Path     string `json:"path"`
	}
	if len(arguments) > maxSignalBytes {
		return ""
	}
	if json.Unmarshal(unwrapJSONString(arguments), &fields) != nil {
		return ""
	}
	for _, filename := range []string{fields.FilePath, fields.Path} {
		if credentialPath(filename) {
			return "credential_file"
		}
	}
	if fields.FilePath != "" || fields.Path != "" {
		return "local_file"
	}
	return ""
}

func credentialPath(filename string) bool {
	normalized := "/" + strings.ToLower(path.Clean(strings.ReplaceAll(filename, "\\", "/")))
	for _, suffix := range credentialSuffixes {
		if strings.HasSuffix(normalized, suffix) {
			return true
		}
	}
	return false
}

func outcome(event TraceEvent) Outcome {
	if event.Kind == ToolProposed {
		return OutcomeUnknown
	}
	if event.Kind == ToolFailed {
		errorText := event.Error[:min(len(event.Error), maxSignalBytes)]
		errorText = strings.ToLower(errorText)
		if strings.Contains(errorText, "accessdenied") || strings.Contains(errorText, "permission denied") ||
			strings.Contains(errorText, "access denied") {
			return OutcomeDenied
		}
		return OutcomeError
	}
	var result struct {
		IsError *bool `json:"isError"`
	}
	if len(event.Result) > maxSignalBytes || json.Unmarshal(event.Result, &result) != nil || result.IsError == nil {
		return OutcomeUnknown
	}
	if *result.IsError {
		return OutcomeError
	}
	return OutcomeOK
}
