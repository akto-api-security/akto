// Package tokenusage sums agent-guard responses received before a validation returns.
package tokenusage

import (
	"context"
	"net/http"
	"strconv"
	"strings"
	"sync"
)

const (
	callsHeader   = "X-Akto-Model-Calls"
	coveredHeader = "X-Akto-Model-Calls-With-Usage"
	inputHeader   = "X-Akto-Input-Tokens"
	outputHeader  = "X-Akto-Output-Tokens"
)

type key struct{}
type Usage struct {
	mu              sync.Mutex
	inputs, outputs int64
	reported        bool
	calls, covered  int64
	unknownCalls    bool
}

func Collect(ctx context.Context) (context.Context, *Usage) {
	u := &Usage{}
	return context.WithValue(ctx, key{}, u), u
}

func (u *Usage) WriteHeaders(h http.Header) {
	u.mu.Lock()
	defer u.mu.Unlock()
	if !u.unknownCalls {
		h.Set(callsHeader, strconv.FormatInt(u.calls, 10))
		h.Set(coveredHeader, strconv.FormatInt(u.covered, 10))
	}
	if u.reported {
		h.Set(inputHeader, strconv.FormatInt(u.inputs, 10))
		h.Set(outputHeader, strconv.FormatInt(u.outputs, 10))
	}
}

type transport struct {
	http.RoundTripper
	base string
}

// Instrument runs once at startup, before either shared MCP client serves traffic.
// Capture usage on the wire so verdict cache hits never replay token counts.
func Instrument(base string, clients ...*http.Client) {
	for _, client := range clients {
		client.Transport = transport{client.Transport, strings.TrimRight(base, "/")}
	}
}

func (t transport) RoundTrip(req *http.Request) (*http.Response, error) {
	resp, err := t.RoundTripper.RoundTrip(req)
	u, _ := req.Context().Value(key{}).(*Usage)
	if u == nil {
		return resp, err
	}
	url := req.URL.String()
	if url != t.base+"/scan" && url != t.base+"/scan/batch" && url != t.base+"/guardrails/llm" && !strings.HasPrefix(url, t.base+"/guardrails/llm/") {
		return resp, err
	}
	if err != nil {
		u.add(nil)
	} else {
		u.add(resp.Header)
	}
	return resp, err
}

func count(h http.Header, name string) (int64, bool) {
	v, err := strconv.ParseUint(h.Get(name), 10, 32)
	return int64(v), err == nil
}

func (u *Usage) add(h http.Header) {
	in, validIn := count(h, inputHeader)
	out, validOut := count(h, outputHeader)
	calls, validCalls := count(h, callsHeader)
	covered, validCovered := count(h, coveredHeader)
	u.mu.Lock()
	defer u.mu.Unlock()
	// An older worker or a transport failure cannot establish how many calls ran.
	if !validCalls || !validCovered || covered > calls {
		u.unknownCalls = true
	} else {
		u.calls += calls
		if validIn && validOut {
			u.covered += covered
		}
	}
	if validIn && validOut {
		u.inputs += in
		u.outputs += out
		u.reported = true
	}
}
