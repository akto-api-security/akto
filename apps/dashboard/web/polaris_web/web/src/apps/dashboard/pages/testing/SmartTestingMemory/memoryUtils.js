// What smart testing remembers about an API host, by kind. Labels are sentence case for tables, tabs and badges.
export const KINDS = [
    { kind: "RECIPE", label: "Working requests" },
    { kind: "RULE", label: "Rules" },
    { kind: "OWN_OBJECT", label: "Own objects" },
    { kind: "REFUSAL", label: "Refusals" },
    { kind: "OUTCOME", label: "Past results" },
    { kind: "STEERING", label: "Steering" },
    { kind: "ACCESS", label: "Access" },
    { kind: "STACK", label: "Stack" },
]

export const kindLabel = (kind) => KINDS.find(k => k.kind === kind)?.label || kind

export const EMPTY_STATE_TEXT = "Smart testing remembers what it learns about each API host: requests that worked, rules, objects it made, refusals and past results. Run a smart test to start."

export const MEMORY_PATH = "/dashboard/testing/smart-testing-memory"

export const plural = (count, word) => `${count} ${word}${count === 1 ? "" : "s"}`
