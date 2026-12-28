const MAX_LENGTHS = 5

// One line per kind of detection: how many matches, and how long each was where the detector
// reports a position. A start of 0 is left out of the JSON, so only `end` says a position exists.
export function detectionLines(errors) {
    const byMessage = new Map()
    errors.forEach((error) => {
        const lengths = byMessage.get(error?.message) || []
        lengths.push(error?.end > 0 ? error.end - (error.start || 0) : null)
        byMessage.set(error?.message, lengths)
    })
    return Array.from(byMessage, ([message, lengths]) => {
        const known = lengths.filter((length) => length !== null)
        const parts = [message]
        if (lengths.length > 1) parts.push(`${lengths.length} matches`)
        if (known.length > 0) {
            const shown = known.slice(0, MAX_LENGTHS).join(', ')
            parts.push(`${shown}${known.length > MAX_LENGTHS ? ', …' : ''} bytes`)
        }
        return parts.join(' · ')
    })
}
