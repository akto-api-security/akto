const STORAGE_KEY = 'akto.guardrailCreateLayout';
export function readOldLayoutPreference() {
    try {
        return localStorage.getItem(STORAGE_KEY) === 'old';
    }
    catch {
        return false;
    }
}
export function writeOldLayoutPreference(oldLayout) {
    try {
        localStorage.setItem(STORAGE_KEY, oldLayout ? 'old' : 'new');
    }
    catch {
        // Ignore quota / private-mode failures; in-memory state still works for this session.
    }
}
