import axios from 'axios'
import func from "./func"
import { history } from './history';
import SessionStore from '../apps/main/SessionStore';
import LocalStore from '../apps/main/LocalStorageStore';
import PersistStore from '../apps/main/PersistStore';

const accessTokenUrl = "/dashboard/accessToken"
// De-dupe concurrent 403s (e.g. a page firing many parallel requests on a fresh tab) into one token refresh.
let refreshTokenPromise = null

// set by util/permissions once the user's permissions load: true when the server would refuse this action for the user
let isDeniedAction = () => false
export function setDeniedActionCheck(check) {
  isDeniedAction = check
}
export const ROLE_DENIED_MESSAGE = "Your role does not have access to this. Ask an admin if you need it."

// create axios
const service = axios.create({
  baseURL: window.location.origin, // api base_url
  timeout: 60000, // timeout,
  headers: { 'Access-Control-Allow-Origin': '*' }
})

const err = async (error) => {
  if (error?.config?.suppressErrorToast || error?.config?.url && (
    error.config.url.includes('api/fetchTestResultsStatsCount')
    || error.config.url.includes('api/fetchTestRunStatusSummaries')
    || error.config.url.includes('api/fetchOpenApiSchema')
    || error.config.url.includes('api/fetchGraphQLSchema')
  )) {
    return Promise.reject(error)
  }

  let status
  let data
  if(error.response) {
    status = error.response.status
    data = error.response.data
  } else {
    status = -1
    data = {}
  }

  const { errors } = data
  const { actionErrors } = data
  const standardMessage = "OOPS! Something went wrong"
  let message = standardMessage
  if (actionErrors !== null && actionErrors !== undefined && actionErrors.length > 0) {
    message = actionErrors[0]
  }

  switch (status) {
    case -1:
      func.setToast(true, true, "Connection error. Please try again later.")
      break;
    case 400:
      func.setToast(true, true, message !== standardMessage ? message
        : data?.message ? 'Bad Request ' + data.message : "This request isn't valid. Refresh the page and try again.");
      break;
    case 422:
      func.setToast(true, true, message !== standardMessage ? message : "Couldn't complete that. Please try again.");
      break;
    case 401:
      if (history.location.pathname !== "/login") {
        history.navigate("/login")
      }
      func.setToast(true, true, "Please login again");
      break
    case 423:
      func.setToast(true, true, "Please confirm your email first");
      break
    case 429:
      func.setToast(true, true, "Too many requests!! Please try after 1 hour");
      break
    case 403:

      if (message.localeCompare(standardMessage) != 0) {
        // Check if this is a NO_ACCESS error from the custom response header
        const isNoAccessError = error.response?.headers?.['x-no-access-error'] === 'true';

        if (isNoAccessError) {
          // Set persistent alert for NO_ACCESS errors
          window.SHOW_NO_ACCESS_ALERT = true;
          window.NO_ACCESS_ALERT_MESSAGE = message;
        } else if (error?.config?.suppress403Toast) {
          // Caller opted out of toast — page handles 403 via its own UI
        } else {
          func.setToast(true, true, message);
        }

        if (window?.mixpanel?.track && error?.config?.url) {
          window.mixpanel.track("UNAUTHORIZED_API_BLOCKED", {
            "api": error.config.url
          })
        }
        break;
      }

      const originalRequest = error.config;

      if (originalRequest.url === accessTokenUrl) {
        // if done multiple times, then redirect to login.
        func.setToast(true, true, "Session expired. Redirecting you to login page in some time.")
        setTimeout(()=>{
          window.location.pathname = "/login"
        },1500)
        break
      }

      if (!refreshTokenPromise) {
        refreshTokenPromise = service({ url: accessTokenUrl, method: 'get' })
          .finally(() => { refreshTokenPromise = null })
      }
      await refreshTokenPromise

      return service(originalRequest)
    case 500:
      func.setToast(true, true, message !== standardMessage ? message : "Something went wrong on our side. Please try again.");
      break
    case 502:
    case 503:
    case 504:
      func.setToast(true, true, "The server is busy or restarting. Please try again in a minute.");
      break

    default:
      break;
  }
  return Promise.reject(error)
}

// request interceptor
// For every request that is sent from the vue app, automatically attach the accessToken from the store
service.interceptors.request.use((config) => {
  // a call the server would refuse for this role is not sent: it fails the same way, without a request or a toast
  const action = String(config.url || '').replace(/^\//, '')
  if (action.startsWith('api/') && isDeniedAction(action)) {
    return Promise.reject(Object.assign(new Error(ROLE_DENIED_MESSAGE), {
      config: { ...config, suppress403Toast: true },
      response: { status: 403, data: { actionErrors: [ROLE_DENIED_MESSAGE] }, headers: {} },
      deniedByRole: true,
    }))
  }
  config.headers['Access-Control-Allow-Origin'] = '*'
  config.headers['Content-Type'] = 'application/json'
  config.headers["access-token"] = SessionStore.getState().accessToken
  const currentCategory = PersistStore.getState().dashboardCategory || "API Security";
  let contextSource = "API";
  if (currentCategory === "API Security") {
    contextSource = "API";
  } else if (currentCategory === "MCP Security") {
    contextSource = "MCP";
  } else if (currentCategory === "Agentic Security") {
    contextSource = "AGENTIC";
  } else if (currentCategory === "DAST") {
    contextSource = "DAST";
  } else if (currentCategory === "Endpoint Security") {
    contextSource = "ENDPOINT";
  }
  config.headers['x-context-source'] = config.contextSource || contextSource;


  if (window.ACTIVE_ACCOUNT) {
    config.headers['account'] = window.ACTIVE_ACCOUNT
  }

  return config
}, err)

// response interceptor
// For every response that is sent to the vue app, look for access token in header and set it if not null
service.interceptors.response.use((response) => {
  if (response.headers["access-token"] != null) {
    SessionStore.getState().storeAccessToken(response.headers["access-token"])
  }

  if (['put', 'post', 'delete', 'patch'].includes(response.method) && response.data.meta) {
    func.setToast(true, false, response.data.meta.message )
  }
  if (response?.data?.error !== null && response?.data?.error !== undefined) {
    func.setToast(true, true, response.data.error )
  } else {
    if ( window?.mixpanel?.track && response?.config?.url) {
      raiseMixpanelEvent(response.config.url, response.data)
    }
  }

  return response.data
}, err)

const black_list_apis = ['dashboard/accessToken', 'api/fetchBurpPluginInfo', 'api/fetchActiveLoaders', 'api/fetchAllSubCategories', 'api/fetchVulnerableRequests', 'api/fetchActiveTestRunsStatus']
async function raiseMixpanelEvent(api, data) {
  if (window?.Intercom) {
    if (api?.startsWith("/api/ingestPostman")) {
        window.Intercom("trackEvent", "created-api-collection", {"type": "Postman"})
    }

    if (api?.startsWith("/api/importSwaggerLogs")) {
        window.Intercom("trackEvent", "created-api-collection", {"type": "Swagger"})
    }

    if (api?.startsWith("/api/uploadHar")) {
        window.Intercom("trackEvent", "created-api-collection", {"type": "Har"})
    }

    if (api?.startsWith("/api/startTest")) {
        window.Intercom("trackEvent", "started-test")
    }

    if (api?.startsWith("/api/runTestForGivenTemplate")) {
        window.Intercom("trackEvent", "tested-editor")
    }

    if (api?.startsWith("/api/skipOnboarding") || api?.startsWith("/api/fetchTestSuites")) {
        window.Intercom("trackEvent", "onboarding-started")
    }
  }
  if (api && !black_list_apis.some(black_list_api => api.includes(black_list_api))) {
    const lastEpoch = Number(LocalStore.getState().lastEndpointEpoch) || 0
    const now = Date.now()/1000
    const timeElapsed = now - lastEpoch

    // Check if we should track (first time or more than an hour has passed)
    const shouldTrack = lastEpoch === 0 || timeElapsed > 3600

    if (shouldTrack) {
      // Store the timestamp before tracking
      LocalStore.getState().setLastEndpointEpoch(now)

      if (api?.startsWith('/api/fetchEndpointsCount')) {
        window.mixpanel.track('endpoints_count', { newCount: data.newCount, version: (window.RELEASE_VERSION || "na") })
      } else {
        window.mixpanel.track(api)
      }
    }
  }
}

export default service
