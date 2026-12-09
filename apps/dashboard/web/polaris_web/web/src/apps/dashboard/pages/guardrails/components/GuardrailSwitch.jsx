import "./guardrailSwitch.css";

const TONE_COLOR = {
  success: "var(--p-color-bg-success-strong)",
  accent: "var(--gw-accent, #6B2BE8)",
};

/**
 * Shared on/off switch used by the policies table and the wizard's ToggleCard.
 * `tone` picks a preset on-colour; `onColor` (any CSS colour) overrides it. size: "md" | "sm".
 */
export default function GuardrailSwitch({
  checked = false,
  onChange,
  disabled = false,
  ariaLabel,
  tone = "success",
  onColor,
  size = "md",
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={!!checked}
      aria-label={ariaLabel}
      className={`gr-switch gr-switch--${size}${checked ? " is-on" : ""}${disabled ? " is-disabled" : ""}`}
      style={{ "--gr-switch-on": onColor || TONE_COLOR[tone] || TONE_COLOR.success }}
      disabled={disabled}
      onClick={() => {
        if (!disabled) onChange?.(!checked);
      }}
    >
      <span className="gr-switch-knob" />
    </button>
  );
}
