import { CheckIcon } from '../../components/icons/GuardrailIcons';

export default function RadioCard({ selected, onSelect, children, className = '', role = 'radio', tabIndex, ariaLabel, }) {
    return (<button type="button" role={role} aria-checked={selected} aria-label={ariaLabel} tabIndex={tabIndex} onClick={onSelect} className={`gw-radio-card ${selected ? 'is-selected' : ''} ${className}`.trim()}>
      {children}
    </button>);
}
export function RadioMark({ selected }) {
    return (<span className={`gw-radio-mark ${selected ? 'is-checked' : ''}`}>
      <span className="gw-radio-mark-dot"/>
    </span>);
}
export function CheckMark({ selected }) {
    return (<span className={`gw-check-mark ${selected ? 'is-checked' : ''}`} aria-hidden="true">
      <CheckIcon size={12} strokeWidth={3.4} />
    </span>);
}
