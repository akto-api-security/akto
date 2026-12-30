package models

// IngestDataBatch represents the batch data received from traffic sources
// Similar to IngestDataBatch.java from mini-runtime-service
type IngestDataBatch struct {
	Path               string   `json:"path"`
	RequestHeaders     string   `json:"requestHeaders"`
	ResponseHeaders    string   `json:"responseHeaders"`
	Method             string   `json:"method"`
	RequestPayload     string   `json:"requestPayload"`
	ResponsePayload    string   `json:"responsePayload"`
	IP                 string   `json:"ip"`
	DestIP             string   `json:"destIp"`
	Time               string   `json:"time"`
	StatusCode         string   `json:"statusCode"`
	Type               string   `json:"type"`
	Status             string   `json:"status"`
	AktoAccountID      string   `json:"akto_account_id"`
	AktoVxlanID        string   `json:"akto_vxlan_id"`
	IsPending          string   `json:"is_pending"`
	Source             string   `json:"source"`
	Direction          string   `json:"direction"`
	ProcessID          string   `json:"process_id"`
	SocketID           string   `json:"socket_id"`
	DaemonsetID        string   `json:"daemonset_id"`
	EnabledGraph       string   `json:"enabled_graph"`
	Tag                string   `json:"tag"`
	ContextSource      string   `json:"contextSource,omitempty"`
	ParentMcpToolNames []string `json:"parentMcpToolNames"`
	// "false" when an http-proxy caller did not opt into request guardrails; empty for other sources.
	RequestGuardrails string `json:"request_guardrails,omitempty"`
	// "false" when an http-proxy caller did not opt into response guardrails; empty for other sources.
	ResponseGuardrails string `json:"response_guardrails,omitempty"`
}

// HttpRequestParams represents HTTP request parameters
// Similar to HttpRequestParams.java
type HttpRequestParams struct {
	Method          string              `json:"method"`
	URL             string              `json:"url"`
	Type            string              `json:"type"`
	Headers         map[string][]string `json:"headers"`
	Payload         string              `json:"payload"`
	ApiCollectionID int                 `json:"apiCollectionId"`
}

// HttpResponseParams represents HTTP response parameters
// Similar to HttpResponseParams.java
type HttpResponseParams struct {
	AccountID          string              `json:"accountId"`
	Type               string              `json:"type"`
	StatusCode         int                 `json:"statusCode"`
	Status             string              `json:"status"`
	Headers            map[string][]string `json:"headers"`
	Payload            string              `json:"payload"`
	Time               int                 `json:"time"`
	RequestParams      *HttpRequestParams  `json:"requestParams"`
	IsPending          bool                `json:"isPending"`
	Source             string              `json:"source"`
	Orig               string              `json:"orig"`
	SourceIP           string              `json:"sourceIP"`
	DestIP             string              `json:"destIP"`
	Direction          string              `json:"direction"`
	Tags               string              `json:"tags"`
	ParentMcpToolNames []string            `json:"parentMcpToolNames"`
}

// ValidateRequestParams holds context fields for single request validation
// Matches the IngestDataBatch format sent by traffic sources
type ValidateRequestParams struct {
	Path            string `json:"path,omitempty"`
	RequestHeaders  string `json:"requestHeaders,omitempty"`
	ResponseHeaders string `json:"responseHeaders,omitempty"`
	Method          string `json:"method,omitempty"`
	RequestPayload  string `json:"requestPayload,omitempty"`
	// LegacyPayload is the JSON field "payload" (e.g. legacy /api/validate/response clients).
	LegacyPayload   string `json:"payload,omitempty"`
	ResponsePayload string `json:"responsePayload,omitempty"`
	IP              string `json:"ip,omitempty"`
	DestIP          string `json:"destIp,omitempty"`
	Time            string `json:"time,omitempty"`
	StatusCode      string `json:"statusCode,omitempty"`
	Type            string `json:"type,omitempty"`
	Status          string `json:"status,omitempty"`
	AktoAccountID   string `json:"akto_account_id,omitempty"`
	AktoVxlanID     string `json:"akto_vxlan_id,omitempty"`
	IsPending       string `json:"is_pending,omitempty"`
	Source          string `json:"source,omitempty"`
	Direction       string `json:"direction,omitempty"`
	ProcessID       string `json:"process_id,omitempty"`
	SocketID        string `json:"socket_id,omitempty"`
	DaemonsetID     string `json:"daemonset_id,omitempty"`
	EnabledGraph    string `json:"enabled_graph,omitempty"`
	Tag             string `json:"tag,omitempty"`
	Metadata        string `json:"metadata,omitempty"`
	ContextSource   string `json:"contextSource,omitempty"` // Optional context source for policy filtering
	// PolicyName optionally names the policies to enforce (comma-separated), e.g. chosen in the
	// LiteLLM guardrail config via an akto_vxlan_id "policy:" directive. Named active policies are
	// enforced regardless of context source, scope and GUARDRAILS_SKIP_PATHS; when none of the names
	// is an active policy, no guardrails are applied.
	PolicyName string `json:"policyName,omitempty"`
	// SkipThreat is optional; nil/absent means false (same semantics as batch ingest).
	SkipThreat *bool `json:"skipThreat,omitempty"` // Optional: skip threat reporting to TBS (default: false)
	// ActivityID, when set, turns this call into a Human Approval status check instead of
	// a fresh validation — no other field is required.
	ActivityID string `json:"activityId,omitempty"`
	// FullRequest is the raw request from endpoint shield, used for account-type detection.
	FullRequest string `json:"fullRequest,omitempty"`
	// ConversationID is set from the headers; empty when the client sends none.
	ConversationID string `json:"-"`
}

// EffectiveSkipThreat returns skip threat reporting bypass: false when nil or unset.
func (p *ValidateRequestParams) EffectiveSkipThreat() bool {
	if p == nil || p.SkipThreat == nil {
		return false
	}
	return *p.SkipThreat
}

// ValidationRequest represents the request to validate payloads
type ValidationRequest struct {
	BatchData     []IngestDataBatch `json:"batchData"`
	ContextSource string            `json:"contextSource,omitempty"` // Optional context source for policy filtering
	SkipThreat    *bool             `json:"skipThreat,omitempty"`    // Optional: skip threat reporting to TBS (default: false)
}

// ValidationResponse represents the response from validation
type ValidationResponse struct {
	Success bool     `json:"success"`
	Result  string   `json:"result"`
	Errors  []string `json:"errors,omitempty"`
}
