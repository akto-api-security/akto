package session

import (
	"cmp"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"slices"
	"strconv"
	"strings"
	"time"
)

var sessionIDHeaders = []string{
	"X-Akto-Installer-Akto_session_id", "x-akto-installer-akto_session_id", // Akto CLI hooks
	"x-session-id", "X-Session-Id",
}

var conversationIDHeaders = []string{"x-conversation-id", "X-Conversation-Id"}

// Hooks can supply a narrower conversation ID in addition to their session ID.
var installerConversationHeaders = []string{
	"X-Akto-Installer-Akto_conversation_id", "x-akto-installer-akto_conversation_id",
}

var userIDHeaders = []string{"x-user-id", "X-User-Id"}

// ExtractSessionID extracts session ID from headers with fallback chain
func ExtractSessionID(headers map[string]string) string {
	return firstSessionID(headers, slices.Concat(sessionIDHeaders, conversationIDHeaders, userIDHeaders))
}

func firstSessionID(headers map[string]string, keys []string) string {
	for _, key := range keys {
		if val, ok := headers[key]; ok && val != "" {
			return sanitizeSessionID(val)
		}
	}
	return ""
}

// ExtractConversationID prefers a conversation ID, as one session can hold several, and never uses the user ID.
func ExtractConversationID(r *http.Request, requestHeadersJSON string) string {
	outer := firstHeaderValues(r.Header)
	var inner map[string]string
	if json.Unmarshal([]byte(requestHeadersJSON), &inner) != nil {
		inner = nil
	}
	for _, keys := range [][]string{conversationIDHeaders, installerConversationHeaders, sessionIDHeaders} {
		if id := cmp.Or(firstSessionID(outer, keys), firstSessionID(inner, keys)); id != "" {
			return id
		}
	}
	return ""
}

func firstHeaderValues(h http.Header) map[string]string {
	headers := make(map[string]string, len(h))
	for key, values := range h {
		if len(values) > 0 {
			headers[key] = values[0]
		}
	}
	return headers
}

// FromHook reports whether an Akto agent hook sent the request (x-<agent>-hook header).
func FromHook(headers map[string]string) bool {
	for key := range headers {
		key = strings.ToLower(key)
		if strings.HasPrefix(key, "x-") && strings.HasSuffix(key, "-hook") {
			return true
		}
	}
	return false
}

var installerUserEmailHeaders = []string{
	"X-Akto-Installer-User_email", "x-akto-installer-user_email",
}

// ExtractInstallerUserEmail extracts the installer-supplied user email, used to resolve
// which devices a request's user is associated with for device-targeted policies.
func ExtractInstallerUserEmail(headers map[string]string) string {
	for _, key := range installerUserEmailHeaders {
		if val, ok := headers[key]; ok && val != "" {
			return val
		}
	}
	return ""
}

func CopyIdentityHeaders(dst map[string]string, h http.Header) {
	if dst == nil || h == nil {
		return
	}
	for _, key := range installerUserEmailHeaders {
		// http.Header.Get is case-insensitive, so the first key covers both spellings.
		if val := strings.TrimSpace(h.Get(key)); val != "" {
			dst[installerUserEmailHeaders[0]] = val
			return
		}
	}
}

// ExtractRequestID extracts request ID from various headers with fallback
// Supports Kong (x-kong-request-id) and standard request ID headers
func ExtractRequestID(headers map[string]string) string {
	candidates := []string{
		"x-kong-request-id", "X-Kong-Request-Id", // Kong gateway
		"x-request-id", "X-Request-Id", // Standard
		"request-id", "Request-Id", // Alternative
	}

	for _, key := range candidates {
		if val, ok := headers[key]; ok && val != "" {
			return val
		}
	}
	// Return empty string if no request ID found - request/response correlation won't work without it
	return ""
}

func sanitizeSessionID(value string) string {
	// Hash if too long (>100 chars)
	if len(value) > 100 {
		hash := sha256.Sum256([]byte(value))
		return hex.EncodeToString(hash[:])
	}

	return value
}

func isSessionEnabled() bool {
	sessionEnabled := os.Getenv("SESSION_ENABLED")
	if sessionEnabled == "" {
		// Default to true if not set (backward compatibility)
		return true
	}
	enabled, err := strconv.ParseBool(sessionEnabled)
	if err != nil {
		// If parsing fails, default to true
		return true
	}
	return enabled
}

func ExtractSessionIDsFromRequest(r *http.Request, requestHeadersJSON, correlationSeed string) (sessionID, requestID string) {
	if !isSessionEnabled() {
		return "", ""
	}

	headers := firstHeaderValues(r.Header)

	sessionID = ExtractSessionID(headers)
	requestID = ExtractRequestID(headers)

	if sessionID != "" && requestID != "" {
		return sessionID, requestID
	}

	bodySession, bodyRequest := extractSessionIDsFromHeadersJSON(requestHeadersJSON)
	if sessionID == "" {
		sessionID = bodySession
	}
	if requestID == "" {
		requestID = bodyRequest
	}

	// No caller in the current data path emits a request id. Kong used to inject
	// x-kong-request-id and TrackRequest/TrackResponse still refuse to record
	// anything without one, so an empty value here silently disables the whole
	// session feature. Derive one instead of dropping the turn.
	if requestID == "" && sessionID != "" {
		requestID = deriveRequestID(sessionID, correlationSeed)
	}
	return sessionID, requestID
}

// deriveRequestID synthesizes a correlation id when no header carries one.
// Request and response validation arrive as two separate calls, so the id has to
// be derivable from something both of them hold: the request payload. Hashing it
// together with the session id keeps the value identical across the pair (so
// TrackResponse still finds its pending request) without putting payload text
// into an id that gets logged.
func deriveRequestID(sessionID, correlationSeed string) string {
	if strings.TrimSpace(correlationSeed) == "" {
		return randomRequestID()
	}
	sum := sha256.Sum256([]byte(sessionID + "\x00" + correlationSeed))
	return "drv-" + hex.EncodeToString(sum[:])[:16]
}

// randomRequestID is the last resort for callers with no single request payload
// to hash (file validation posts multipart form data). Tracking still works and
// the session is still created; only request/response pairing is lost, so
// TrackResponse records a response-only turn instead of discarding it.
func randomRequestID() string {
	var b [8]byte
	if _, err := rand.Read(b[:]); err != nil {
		return fmt.Sprintf("rnd-%d", time.Now().UnixNano())
	}
	return "rnd-" + hex.EncodeToString(b[:])
}

// extractSessionIDsFromHeadersJSON parses a JSON-encoded headers map (string→string,
// matching how the rest of this service deserializes requestHeaders) and extracts
// session and request IDs from it. Returns empty strings on empty or invalid input.
func extractSessionIDsFromHeadersJSON(headersJSON string) (sessionID, requestID string) {
	headersJSON = strings.TrimSpace(headersJSON)
	if headersJSON == "" {
		return "", ""
	}
	var headers map[string]string
	if err := json.Unmarshal([]byte(headersJSON), &headers); err != nil {
		return "", ""
	}
	return ExtractSessionID(headers), ExtractRequestID(headers)
}
