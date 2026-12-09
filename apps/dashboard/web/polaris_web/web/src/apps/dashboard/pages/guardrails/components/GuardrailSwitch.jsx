import "./guardrailSwitch.css";

/**
 * Shared on/off switch used by the policies table and wizard ToggleCard.
 * tone="success" uses Polaris success tokens (table); tone="accent" uses wizard accent.
 */
export default function GuardrailSwitch({
  checked = false,
  onChange,
  disabled = false,
  ariaLabel,
  tone = "success",
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={!!checked}
      aria-label={ariaLabel}
      className={`gr-switch gr-switch--${tone}${checked ? " is-on" : ""}${disabled ? " is-disabled" : ""}`}
      disabled={disabled}
      onClick={() => {
        if (!disabled) onChange?.(!checked);
      }}
    >
      <span className="gr-switch-knob" />
    </button>
  );
}
