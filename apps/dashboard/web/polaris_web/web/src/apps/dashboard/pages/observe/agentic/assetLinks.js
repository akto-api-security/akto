// Where the "click through" links of the asset and tool flyouts land. Both pages read these query params themselves:
// the Users page opens the person (?employee=), the AI inventory opens the asset (?asset=&type=).
export const USERS_PATH = "/dashboard/observe/endpoints";
export const INVENTORY_PATH = "/dashboard/observe/agentic-assets";

export const employeeLink = (username) => `${USERS_PATH}?employee=${encodeURIComponent(username)}`;

export const inventoryAssetLink = (name, type) => `${INVENTORY_PATH}?asset=${encodeURIComponent(name)}&type=${encodeURIComponent(type)}`;

// The inventory's row type for a discovered tool's row type (AtlasAssetStatusService.ROW_TYPE_*).
const INVENTORY_TYPE_BY_ROW_TYPE = { agent: "AI Agent", service: "MCP Server", llm: "LLM", skill: "Skill", plugin: "Plugin" };
export const inventoryTypeOf = (rowType) => INVENTORY_TYPE_BY_ROW_TYPE[rowType];
