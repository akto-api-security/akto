package drift

import "os"

// INTENT_DRIFT_MODE decides what a verdict may do: shadow only logs it, enforce applies the
// policy's behaviour. Anything else turns detection off.
const (
	ModeShadow  = "shadow"
	ModeEnforce = "enforce"
)

func Active() bool {
	mode := os.Getenv("INTENT_DRIFT_MODE")
	return mode == ModeShadow || mode == ModeEnforce
}

func Enforcing() bool { return os.Getenv("INTENT_DRIFT_MODE") == ModeEnforce }
