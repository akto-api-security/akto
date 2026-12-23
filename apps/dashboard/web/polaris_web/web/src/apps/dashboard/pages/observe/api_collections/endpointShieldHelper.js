import settingRequests from "../../settings/api";

// Shared constants for endpoint shield functionality
const MODULE_TYPE = {
    MCP_ENDPOINT_SHIELD: 'MCP_ENDPOINT_SHIELD'
};
const DEFAULT_VALUE = '-';

// Installer device IDs are raw hex (no hyphens); extension IDs are hyphenated UUIDs or missing ("-").
// Newer extension builds also suffix their version with "-extension"
const isExtensionAgent = (deviceId, agentVersion) =>
    !deviceId || deviceId.includes('-') || !!agentVersion?.toLowerCase().includes('extension');

const USERNAME_TAG_KEYS = new Set([
    'username',
    'user',
    'useremail',
    'employee',
    'employeeemail',
    'employeemail',
]);

const normalizeKey = (keyName) =>
    typeof keyName === 'string' ? keyName.toLowerCase().replace(/\s/g, '') : '';

const findUsernameFromEnvTypeTags = (envType) => {
    if (!Array.isArray(envType)) return null;
    for (const tag of envType) {
        if (!tag?.keyName || !tag.value) continue;
        if (USERNAME_TAG_KEYS.has(normalizeKey(tag.keyName))) {
            const v = String(tag.value).trim();
            if (v) return v;
        }
    }
    return null;
};

const resolveModuleUsername = (module) => {
    const ad = module?.additionalData || {};
    const candidates = [ad.username, ad.userName, ad.user, ad.email].filter(
        (v) => typeof v === 'string' && v.trim().length > 0 && v.trim() !== DEFAULT_VALUE
    );
    return candidates.length > 0 ? candidates[0].trim() : null;
};

const registerDeviceKeys = (usernameMap, username, rawIds) => {
    rawIds.filter(Boolean).forEach((id) => {
        const k = String(id).toLowerCase();
        if (k) {
            usernameMap[`__deviceId__${k}`] = username;
        }
    });
};

const buildUsernameMapFromModuleInfos = (moduleInfos = []) => {
    const usernameMap = {};
    moduleInfos.forEach((module) => {
        const username = resolveModuleUsername(module);
        if (!username) return;

        const ad = module.additionalData || {};
        registerDeviceKeys(usernameMap, username, [
            module.name,
            ad.deviceId,
            ad.endpointId,
        ]);

        // Server sends just the collection-name list (endpointShieldHelper's only use of the
        // mcpServers sub-object) instead of the full per-server clientType/url/updatedTs data —
        // see ModuleInfoAction.fetchEndpointShieldUserMetadata.
        (ad.mcpServerCollectionNames || []).forEach((name) => {
            if (name) usernameMap[name.toLowerCase()] = username;
        });
    });
    return usernameMap;
};

/**
 * UserAnalysisData keys from Endpoint Shield: serviceId = module id, deviceId = module name
 * (matches ES / UserAnalysisCron and collection hostnames <deviceId>.<source>.<service>).
 */
const buildUserAnalysisKeysByDeviceId = (moduleInfos = []) => {
    const byDeviceId = new Map();
    moduleInfos.forEach((module) => {
        const serviceId = module.id != null ? String(module.id) : (module._id != null ? String(module._id) : null);
        const deviceId = module.name;
        if (!serviceId || !deviceId) return;
        const entry = { serviceId, deviceId };
        byDeviceId.set(deviceId, entry);
        byDeviceId.set(String(deviceId).toLowerCase(), entry);
    });
    return byDeviceId;
};

/**
 * Fetches endpoint shield module info and builds username map from additionalData.
 * @returns {Promise<Object>}
 */
const fetchEndpointShieldUsernameMap = async () => {
    try {
        const response = await settingRequests.fetchEndpointShieldUserMetadata();
        return buildUsernameMapFromModuleInfos(response?.moduleInfos || []);
    } catch (e) {
        return {};
    }
};

// The Agentic-assets / Users-and-devices / Device-endpoints pages redirect-chain into each other on
// mount (agenticNewLayout), so each landing fires this twice+ (each = fetchEndpointShieldUserMetadata +
// fetchAgenticUsers). Collapse that burst with an in-flight promise dedup + a short TTL cache. The TTL is
// small enough that a genuine re-navigation after a few seconds still refetches.
let _shieldMetaCache = { ts: 0, data: null };
let _shieldMetaInflight = null;
const SHIELD_META_TTL_MS = 3000;

// force=true bypasses the TTL cache (but still joins an in-flight fetch rather than firing a
// second one) — used right after writing a device tag, where the caller needs the just-saved
// value back immediately rather than whatever was cached before the write.
const fetchEndpointShieldUserMetadata = async (force = false) => {
    const now = Date.now();
    if (!force && _shieldMetaCache.data && now - _shieldMetaCache.ts <= SHIELD_META_TTL_MS) return _shieldMetaCache.data;
    if (_shieldMetaInflight) return _shieldMetaInflight;

    _shieldMetaInflight = (async () => {
        try {
            const [moduleResp, agenticUsersResp] = await Promise.all([
                settingRequests.fetchEndpointShieldUserMetadata(),
                settingRequests.fetchAgenticUsers().catch(() => ({ agenticUsers: [] })),
            ]);

            const moduleInfos = moduleResp?.moduleInfos || [];
            const usernameMap = buildUsernameMapFromModuleInfos(moduleInfos);
            const userAnalysisKeysByDeviceId = buildUserAnalysisKeysByDeviceId(moduleInfos);

            // Generic key-value device tags (team/role/department/arbitrary Okta groups, ...)
            // replace the old dedicated teamName/userRole/teamSource/roleSource fields.
            const userMetadataMap = {};
            const agenticUsers = agenticUsersResp?.agenticUsers || [];
            agenticUsers.forEach((u) => {
                if (!u?.userName) return;
                // First row wins. fetchAgenticUsers emits the username-deduped row — the one whose
                // deviceTags are the union across that identity's docs — before appending any
                // org-scoped Claude rows, which deliberately share its userName. Overwriting here
                // would hand this map one org's doc instead, and a doc created after the last tag
                // write carries no tags at all, silently blanking that user's team/role/department.
                if (userMetadataMap[u.userName]) return;
                userMetadataMap[u.userName] = {
                    userEmail: u.userEmail || '',
                    tags: u.deviceTags || [],
                };
            });

            const result = { usernameMap, userMetadataMap, userAnalysisKeysByDeviceId, moduleInfos };
            _shieldMetaCache = { ts: Date.now(), data: result };
            return result;
        } catch (e) {
            // eslint-disable-next-line no-console
            console.error("fetchEndpointShieldUserMetadata failed:", e);
            return { usernameMap: {}, userMetadataMap: {}, userAnalysisKeysByDeviceId: new Map(), moduleInfos: [] };
        } finally {
            _shieldMetaInflight = null;
        }
    })();
    return _shieldMetaInflight;
};

const PLACEHOLDER_ACTORS = new Set(['', '-', '127.0.0.1', '0.0.0.0']);

const coworkActorFallback = (collection, actor) => {
    const host = (collection?.displayName || collection?.name || '').toLowerCase();
    if (!host.includes('cowork')) return null;
    const a = typeof actor === 'string' ? actor.trim() : '';
    if (!a || PLACEHOLDER_ACTORS.has(a)) return null;
    return a;
};

/**
 * Gets username for a collection from the username map
 * Collection name format: <device-id>.<source-id>.<service-name>
 * where <device-id> is also called endpoint-id
 *
 * Tries multiple matching strategies:
 * 1. Full displayName match (exact collectionName from endpoint shield)
 * 2. Full name match
 * 3. By deviceId/endpointId directly (first part of collection name)
 * 4. Endpoint shield format: deviceId.serviceName (skipping source-id)
 * 5. Claude Cowork hosts: optional actor (user.email) when shield map misses
 *
 * @param {Object} collection - Collection object with displayName and/or name
 * @param {Object} usernameMap - Map of collection name to username
 * @param {string} [actor] - Optional threat-event actor (e.g. user.email for Cowork)
 * @returns {string} - Username or "-" if not found
 */
// Cheap presence check — avoids Object.keys(usernameMap) allocating/copying every key just to test
// emptiness. Matters here because this runs once per collection (thousands of calls per page).
const hasAnyKey = (obj) => {
    for (const _ in obj) return true;
    return false;
};

const getUsernameForCollection = (collection, usernameMap, actor) => {
    if (!usernameMap || !collection || !hasAnyKey(usernameMap)) return DEFAULT_VALUE;

    const displayName = collection.displayName?.toLowerCase();
    const name = collection.name?.toLowerCase();

    if (displayName && usernameMap[displayName]) {
        return usernameMap[displayName];
    }

    if (name && usernameMap[name]) {
        return usernameMap[name];
    }

    const collectionName = displayName || name;
    if (collectionName) {
        const parts = collectionName.split('.');
        if (parts.length >= 1) {
            const deviceId = parts[0];

            const deviceIdKey = `__deviceId__${String(deviceId).toLowerCase()}`;
            if (usernameMap[deviceIdKey]) {
                return usernameMap[deviceIdKey];
            }

            if (parts.length >= 3) {
                const serviceName = parts.slice(2).join('.');
                const endpointShieldKey = `${String(deviceId)}.${serviceName}`.toLowerCase();
                if (usernameMap[endpointShieldKey]) {
                    return usernameMap[endpointShieldKey];
                }
            }
        }
    }

    return coworkActorFallback(collection, actor) || DEFAULT_VALUE;
};

const BROWSER_EXTENSION_HOST = /^[^.]+\.(chrome|edge|opera|firefox|safari|unknown)\./i;

const getBrowserExtensionActorEmail = (host, actor) => {
    if (typeof host !== 'string' || !BROWSER_EXTENSION_HOST.test(host)) return null;
    const a = typeof actor === 'string' ? actor.trim() : '';
    return a.includes('@') ? a : null;
};

/**
 * Username from Endpoint Shield map, else from envType tags (e.g. username=) for local / mixed setups.
 */
const getResolvedUsernameForCollection = (collection, usernameMap) => {
    const fromShield = getUsernameForCollection(collection, usernameMap);
    if (fromShield !== DEFAULT_VALUE) return fromShield;
    const fromTags = findUsernameFromEnvTypeTags(collection.envType);
    return fromTags || DEFAULT_VALUE;
};

// installStatus values written by the endpoint-shield installers:
//   in progress: pending → installing → postinstall
//   failed:      failed (installer error, or exit 90 nothing running / 91 agent
//                never reported / 93 pkg failed), verify-failed (standalone
//                verifier), uninstall-failed
// The agent reports "running" once it is up, which supersedes any of these.
// Exactly ModuleInfoAction.INSTALL_FAILED_STATUSES — the server classifies the device
// into currentStatus from the same two values, and a row's icon, the Status filter and
// this banner have to agree about what "failed" means. "uninstall-failed" is deliberately
// not one of them: a removal that did not go through usually leaves the agent running.
const INSTALL_FAILED_STATUSES = ['failed', 'verify-failed'];
const isInstallFailed = (installStatus) =>
    typeof installStatus === 'string' && INSTALL_FAILED_STATUSES.includes(installStatus);

// Mirrors the install_failed branch of ModuleInfoAction.endpointShieldCurrentStatusExpr,
// so the panel's banner and the row's status icon answer the same question. installOutcome
// is the installer's verdict for the latest attempt — the agent never overwrites it, so a
// failed deploy still reads as failed once an older agent heartbeats again; a later attempt
// that recovers or rolls back writes its own outcome and that one wins.
const hasFailedDeployment = (agent) =>
    isInstallFailed(agent?.installStatus) || agent?.installOutcome === 'failed';

// installId is "yyyyMMddTHHmmssZ-<suffix>" (UTC) → epoch seconds, or null.
const installIdToEpoch = (installId) => {
    const m = typeof installId === 'string' && installId.match(/^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z/);
    if (!m) return null;
    return Math.floor(Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]) / 1000);
};

// Latest deployment attempt, from the fields the installers write on every attempt
// (installStartedTs / installFinishedTs / installOutcome / installVersion — never
// written by the agent, so its "running" heartbeat cannot hide a failed deploy).
// An attempt still "in-progress" after this long never reported an end: the
// installer was killed, timed out, or lost power mid-run.
const INSTALL_STALE_SECONDS = 30 * 60;

// Returns { startedTs, finishedTs, outcome, version } or null when the device has
// no attempt data (installed before installers sent it; e.g. Windows today).
// outcome: 'installed' | 'failed' | 'in-progress' | 'did-not-finish'
const getDeploymentAttempt = (agent) => {
    const startedTs = agent?.installStartedTs || 0;
    if (!startedTs) return null;
    let outcome = agent?.installOutcome || null;
    if (outcome === 'in-progress' && (Date.now() / 1000) - startedTs > INSTALL_STALE_SECONDS) {
        outcome = 'did-not-finish';
    }
    return {
        startedTs,
        finishedTs: agent?.installFinishedTs || 0,
        outcome,
        version: agent?.installVersion || null,
    };
};

// A skill activity's traffic collection can differ from its inventory collection.
export const resolveSkillCollectionId = (host, hostNameMap, collectionsMap) => {
    if (!host || host === '-') return null;
    const match = (map) => Object.keys(map || {}).find((id) => map[id] === host);
    return match(hostNameMap) || match(collectionsMap) || null;
};

export {
    INSTALL_STALE_SECONDS,
    getDeploymentAttempt,
    INSTALL_FAILED_STATUSES,
    hasFailedDeployment,
    installIdToEpoch,
    fetchEndpointShieldUsernameMap,
    fetchEndpointShieldUserMetadata,
    buildUserAnalysisKeysByDeviceId,
    getUsernameForCollection,
    getBrowserExtensionActorEmail,
    getResolvedUsernameForCollection,
    MODULE_TYPE,
    DEFAULT_VALUE,
    isExtensionAgent
};
