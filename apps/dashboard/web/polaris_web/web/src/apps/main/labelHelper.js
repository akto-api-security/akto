import { labelMap } from "./labelHelperMap"
import PersistStore from "./PersistStore";

/**
 * Maps a label to its category-specific version.
 * @param {string} value - Original label value (e.g. 'API Discovery')
 * @param {string} category - Current dashboard category (e.g. 'MCP Security')
 * @returns {string} - Transformed label for that category
 */
export function mapLabel(value, category) {
  // Apply standard label mappings for all accounts and categories
  return labelMap?.[category]?.[value] || value;
}

export const CATEGORY_MCP_SECURITY = 'MCP Security';
export const CATEGORY_GEN_AI = 'Gen AI';
export const CATEGORY_API_SECURITY = 'API Security';
export const CATEGORY_AGENTIC_SECURITY = 'Agentic Security';
export const CATEGORY_DAST = 'DAST';
export const CATEGORY_ENDPOINT_SECURITY = 'Endpoint Security';

export const shortNameToCategory = {
  'API': CATEGORY_API_SECURITY,
  'AGENTIC': CATEGORY_AGENTIC_SECURITY,
  'ENDPOINT': CATEGORY_ENDPOINT_SECURITY,
  'DAST': CATEGORY_DAST
}

export const categoryToShortName = {
  [CATEGORY_API_SECURITY]: 'API',
  [CATEGORY_AGENTIC_SECURITY]: 'AGENTIC',
  [CATEGORY_ENDPOINT_SECURITY]: 'ENDPOINT',
  [CATEGORY_DAST]: 'DAST'
}


// Mirrors RBAC.getRoleForScope: once a scope mapping exists, a missing scope key is NO_ACCESS too.
export const hasScopeAccess = (mapping, scope) => {
    const role = mapping?.[scope];
    return !!role && role !== "NO_ACCESS" && role !== "NO ACCESS";
};

export const getInitialDashboardCategory = () => {
  const categoryFromServer = window.DASHBOARD_CATEGORY;
  if(categoryFromServer){
    return categoryFromServer;
  }
  return CATEGORY_API_SECURITY; // default category
}

export function getDashboardCategory() {
  try {
    const category = PersistStore.getState().dashboardCategory
    return category
  } catch(e){
    return CATEGORY_API_SECURITY
  }
}

export function isCategory(category) {
  return getDashboardCategory() === category;
}

export function isMCPSecurityCategory() {
  return isCategory(CATEGORY_MCP_SECURITY);
}

export function isGenAISecurityCategory() {
  return isCategory(CATEGORY_GEN_AI);
}

export function isApiSecurityCategory() {
  return isCategory(CATEGORY_API_SECURITY);
}

export function isAgenticSecurityCategory() {
  return isCategory(CATEGORY_AGENTIC_SECURITY);
}

export function isDastCategory() {
  return isCategory(CATEGORY_DAST);
}

export function isEndpointSecurityCategory() {
  return isCategory(CATEGORY_ENDPOINT_SECURITY);
}

// Reads the ?category= query param from the current URL (used by report pages opened in new tabs
// where PersistStore session is unavailable).
export function getReportCategoryShortName() {
  return (new URLSearchParams(window.location.search).get('category') || '').toUpperCase();
}

// Returns the cover-page / PDF-header findings label for the current report URL.
// Matches the logic in pdf.ts so the page title and PDF header are always in sync.
export function getReportFindingsLabel() {
  const short = getReportCategoryShortName();
  if (short === 'AGENTIC') return 'Agentic Security Findings';
  if (short === 'ENDPOINT') return 'ATLAS Security Findings';
  return 'API Security Findings';
}