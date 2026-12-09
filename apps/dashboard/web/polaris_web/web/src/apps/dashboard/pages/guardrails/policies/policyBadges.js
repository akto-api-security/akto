export function severityLabel(severity) {
  const s = String(severity || '').toUpperCase();
  if (s === 'CRITICAL') return 'Crit';
  if (s === 'HIGH') return 'High';
  if (s === 'MEDIUM') return 'Med';
  if (s === 'LOW') return 'Low';
  return s || '—';
}

// GuardrailTag tones. HIGH and CRITICAL share a tone, as they did when these were Badges.
export function severityTagTone(severity) {
  const s = String(severity || '').toUpperCase();
  if (s === 'CRITICAL' || s === 'HIGH') return 'critical';
  if (s === 'MEDIUM') return 'caution';
  if (s === 'LOW') return 'info';
  return 'neutral';
}

export function behaviourTagTone(tone) {
  if (tone === 'alert') return 'caution';
  if (tone === 'approval') return 'info';
  return 'magic';
}

export function strengthBadgeStatus(label) {
  const value = String(label || '').toLowerCase();
  if (value.includes('strong')) return 'success';
  if (value.includes('weak')) return 'critical';
  return 'attention';
}
