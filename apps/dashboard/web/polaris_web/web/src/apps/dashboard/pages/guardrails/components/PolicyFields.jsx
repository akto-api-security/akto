// Native controls inherit disabled from the fieldset. Some policy steps also
// use clickable cards and custom keyboard shortcuts outside native controls.
function preventEdit(event) {
    event.preventDefault();
    event.stopPropagation();
}

export default function PolicyFields({ readOnly, children }) {
    if (!readOnly) return children;
    return (
        <fieldset
            disabled
            className="guardrail-read-only-fields"
            aria-label="Policy settings"
            onClickCapture={preventEdit}
            onKeyDownCapture={event => {
                if (['Enter', ' ', 'ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(event.key)) {
                    preventEdit(event);
                }
            }}
        >
            {children}
        </fieldset>
    );
}
