export function severityLabel(severity) {
  const s = String(severity || '').toUpperCase();
  if (s === 'CRITICAL') return 'Crit';
  if (s === 'HIGH') return 'High';
  if (s === 'MEDIUM') return 'Med';
  if (s === 'LOW') return 'Low';
  return s || '—';
}

export function severityBadgeStatus(severity) {
  const s = String(severity || '').toUpperCase();
  if (s === 'CRITICAL' || s === 'HIGH') return 'critical';
  if (s === 'MEDIUM') return 'attention';
  if (s === 'LOW') return 'info';
  return undefined;
}

export function behaviourBadgeStatus(tone) {
  if (tone === 'alert') return 'attention';
  if (tone === 'approval') return 'info';
  return undefined;
}

export function strengthBadgeStatus(label) {
  const value = String(label || '').toLowerCase();
  if (value.includes('strong')) return 'success';
  if (value.includes('weak')) return 'critical';
  return 'attention';
}
