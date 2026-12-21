import {Badge, Box, Navigation, Text} from "@shopify/polaris";
import {
    AppsFilledMajor,
    InventoryFilledMajor,
    MarketingFilledMinor,
    ReportFilledMinor,
    DiamondAlertMinor,
    FinancesMinor,
    LockMajor,
    MagicMinor,
    SocialAdMajor,
} from "@shopify/polaris-icons";
import {useLocation, useNavigate} from "react-router-dom";
import DropdownSearch from "../../shared/DropdownSearch";
import "./LeftNav.css";
import PersistStore from "../../../../main/PersistStore";
import LocalStore from "../../../../main/LocalStorageStore";
import Store from "../../../store";
import api from "../../../../signup/api";
import { useCallback, useEffect, useMemo, useState } from "react";
import func from "@/util/func";
import { usePermissions, pageRequires } from "@/util/permissions";
import Dropdown from "../Dropdown";
import SessionStore from "../../../../main/SessionStore";
import IssuesStore from "../../../pages/issues/issuesStore";
import { CATEGORY_AGENTIC_SECURITY, CATEGORY_API_SECURITY, CATEGORY_ENDPOINT_SECURITY, CATEGORY_DAST, mapLabel, isAgenticSecurityCategory } from "../../../../main/labelHelper";

// The Overview tiles link to these nav pages (and Back returns to Overview); the highlight follows them.
const LINKED_NAV_IDS = new Set(["dashboard_observe_agentic_discovery", "dashboard_observe_agentic_assets", "dashboard_observe_endpoints", "dashboard_observe_agent_discovery", "dashboard_observe_agent_inventory"]);

// a nav item's "requires" is the action its page loads first; items the role can't open are left out,
// a section with nothing left is hidden, and a section opens its first item the role can open
function withoutPagesTheRoleCantOpen(items, canCall) {
    const allowed = (item) => !item.requires || canCall(item.requires)
    const clean = ({ requires, ...item }) => item
    return items.filter(allowed).map(item => {
        if (!item.subNavigationItems || item.subNavigationItems.length === 0) return clean(item)
        const subItems = item.subNavigationItems.filter(allowed)
        if (subItems.length === 0) return null
        const removedFirst = subItems[0] !== item.subNavigationItems[0]
        return {
            ...clean(item),
            subNavigationItems: subItems.map(clean),
            onClick: removedFirst ? subItems[0].onClick : item.onClick,
        }
    }).filter(Boolean)
}

export default function LeftNav() {
    const navigate = useNavigate();
    const location = useLocation();
    const currPathString = func.transformString(location.pathname);

    const [leftNavSelected, setLeftNavSelected] = useState(currPathString);

    const active = PersistStore((state) => state.active);
    const setActive = PersistStore((state) => state.setActive);
    const accounts = Store(state => state.accounts) || {};
    const activeAccount = Store(state => state.activeAccount);
    const resetAll = PersistStore(state => state.resetAll);
    const resetStore = LocalStore(state => state.resetStore);
    const resetSession = SessionStore(state => state.resetStore);
    const resetFields = IssuesStore(state => state.resetStore);

    const handleSelect = (selectedId) => {
        setLeftNavSelected(selectedId);
    };

    // A link (not a nav click) to one of those pages moves the highlight; exact ids only, so sub-pages keep their parent's.
    useEffect(() => {
        const observeId = currPathString.replace(/-/g, "_");
        if (LINKED_NAV_IDS.has(observeId)) setLeftNavSelected(observeId);
        // An agent opened from Inventory keeps Inventory highlighted, also after a refresh.
        else if (observeId.startsWith("dashboard_observe_agent_inventory_agent_")) setLeftNavSelected("dashboard_observe_agent_inventory");
    }, [currPathString]);

    const handleAccountChange = useCallback(async (selected) => {
        const accountId = selected === undefined || selected === null || selected === ""
            ? NaN
            : Number(selected);
        if (!Number.isFinite(accountId) || accountId <= 0) {
            func.setToast(true, true, "Invalid account selection. Please try again.");
            return;
        }
        try {
            // Must run while access-token is still set. Clearing session first forces /api/* to 403
            // without refresh-token fallback (UserDetailsFilter), then a flaky retry path.
            await api.goToAccount(accountId);
            resetAll();
            resetStore();
            resetSession();
            resetFields();
            func.setToast(true, false, `Switched to account ${accounts[accountId] ?? accounts[String(accountId)]}`);
            window.location.replace(`/dashboard/observe/inventory?_=${Date.now()}`);
        } catch {
            func.setToast(true, true, "Could not switch account. Please try again.");
        }
    }, [accounts, resetAll, resetFields, resetSession, resetStore]);

    const accountOptions = Object.keys(accounts).map(accountId => ({
        label: accounts[accountId],
        value: accountId
    }));

    const dashboardCategory = PersistStore((state) => state.dashboardCategory) || "API Security";
    const { canCall } = usePermissions();

    let reportsSubNavigationItems = [
        {
            label: "Issues",
            onClick: () => {
                navigate("/dashboard/reports/issues");
                handleSelect("dashboard_reports_issues");
                setActive("active");
            },
            selected: leftNavSelected === "dashboard_reports_issues",
        }
    ]

    if (window.USER_NAME.indexOf("@akto.io")) {
        reportsSubNavigationItems.push({
            label: "Compliance",
            onClick: () => {
                navigate("/dashboard/reports/compliance");
                handleSelect("dashboard_reports_compliance");
                setActive("active");
            },
            selected: leftNavSelected === "dashboard_reports_compliance",
        })
        reportsSubNavigationItems.push({
            label: "Threat",
            requires: pageRequires("/dashboard/reports/threat"),
            onClick: () => {
                navigate("/dashboard/reports/threat");
                handleSelect("dashboard_reports_tthreat");
                setActive("active");
            },
            selected: leftNavSelected === "dashboard_reports_tthreat",
        })
    }

    // Allowed users for Dashboard access
    const allowedDashboardUsers = [
        "ankush@akto.io",
        "shivam@akto.io",
        "umesh@akto.io",
        "shivansh@akto.io",
        "aryan@akto.io",
        "fenil@akto.io"
    ];
    const isAllowedDashboardUser = window.USER_NAME && allowedDashboardUsers.includes(window.USER_NAME.toLowerCase());

    const showAgenticPosture = isAgenticSecurityCategory();

    const navItems = useMemo(() => {
        let items = [
            {
                label: (!func.checkLocal()) ? (
                    <Box paddingBlockEnd={"2"}>
                        {accountOptions.length > 5 ? (
                            <DropdownSearch
                                id={`select-account`}
                                optionsList={accountOptions}
                                value={accounts[activeAccount]}
                                preSelected={[`${activeAccount}`]}
                                setSelected={(type) => handleAccountChange(type)}
                                searchDisable={false}
                            />
                        ) : (
                            <Dropdown
                                id={`select-account`}
                                menuItems={accountOptions}
                                initial={() => accounts[activeAccount]}
                                selected={(type) => handleAccountChange(type)}
                            />
                        )}
                    </Box>

                ) : null
            },
            ...(isAllowedDashboardUser && dashboardCategory === CATEGORY_AGENTIC_SECURITY ? [{
                label: "Dashboard",
                icon: ReportFilledMinor,
                onClick: () => {
                    handleSelect("dashboard_agentic_dashboard");
                    navigate("/dashboard/agentic-dashboard");
                    setActive("normal");
                },
                selected: leftNavSelected === "dashboard_agentic_dashboard" || currPathString === "dashboard_agentic_dashboard",
                key: "1",
            }] : isAllowedDashboardUser && dashboardCategory === CATEGORY_API_SECURITY ? [{
                label: "Dashboard",
                icon: ReportFilledMinor,
                onClick: () => {
                    handleSelect("dashboard_api_dashboard");
                    navigate("/dashboard/view");
                    setActive("normal");
                },
                selected: leftNavSelected === "dashboard_api_dashboard" || currPathString === "dashboard_view",
                key: "1",
            }] : isAllowedDashboardUser && dashboardCategory === CATEGORY_ENDPOINT_SECURITY ? [{
                label: "Dashboard",
                icon: ReportFilledMinor,
                onClick: () => {
                    handleSelect("dashboard_endpoint_security_dashboard");
                    navigate("/dashboard/endpoint-dashboard");
                    setActive("normal");
                },
                selected: leftNavSelected === "dashboard_endpoint_security_dashboard" || currPathString === "dashboard_endpoint_dashboard",
                key: "1",
            }] : []),
            ...(dashboardCategory === CATEGORY_ENDPOINT_SECURITY ? [{
                label: "AI Security Posture",
                icon: ReportFilledMinor,
                onClick: () => {
                    handleSelect("dashboard_endpoint_posture");
                    navigate("/dashboard/security-posture");
                    setActive("normal");
                },
                selected: leftNavSelected === "dashboard_endpoint_posture",
                key: "2a",
            }] : []),
            ...(dashboardCategory !== "Endpoint Security" ? [{
                label: mapLabel("API Security Posture", dashboardCategory),
                icon: ReportFilledMinor,
                onClick: () => {
                    if (showAgenticPosture) {
                        handleSelect("dashboard_agentic_posture");
                        navigate("/dashboard/agentic-posture");
                    } else {
                        handleSelect("dashboard_home");
                        navigate("/dashboard/home");
                    }
                    setActive("normal");
                },
                selected: showAgenticPosture
                    ? leftNavSelected === "dashboard_agentic_posture" || currPathString.startsWith("dashboard_agentic_posture")
                    : leftNavSelected === "dashboard_home",
                key: "2",
            }] : []),
            {
                url: "#",
                label: (
                    <Text
                        variant="bodyMd"
                        fontWeight="medium"
                        color={
                            leftNavSelected.includes("observe")
                                ? active === "active"
                                    ? "subdued"
                                    : ""
                                : ""
                        }
                    >
                        {mapLabel("API Discovery", dashboardCategory)}
                    </Text>
                ),
                icon: InventoryFilledMajor,
                onClick: () => {
                    const targetPath = dashboardCategory === CATEGORY_ENDPOINT_SECURITY
                        ? "/dashboard/observe/agentic-assets"
                        : "/dashboard/observe/inventory";
                    const targetHandle = dashboardCategory === CATEGORY_ENDPOINT_SECURITY
                        ? "dashboard_observe_agentic_assets"
                        : "dashboard_observe_inventory";
                    handleSelect(targetHandle);
                    navigate(targetPath);
                    setActive("normal");
                },
                selected: leftNavSelected.includes("_observe"),
                subNavigationItems: [
                    ...(dashboardCategory === CATEGORY_AGENTIC_SECURITY ? [{
                        label: "Overview",
                        requires: pageRequires("/dashboard/observe/agent-discovery"),
                        onClick: () => {
                            navigate("/dashboard/observe/agent-discovery");
                            handleSelect("dashboard_observe_agent_discovery");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_agent_discovery",
                    }, {
                        label: "Inventory",
                        requires: pageRequires("/dashboard/observe/agent-inventory"),
                        onClick: () => {
                            navigate("/dashboard/observe/agent-inventory");
                            handleSelect("dashboard_observe_agent_inventory");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_agent_inventory",
                    }] : []),
                    ...(dashboardCategory === CATEGORY_ENDPOINT_SECURITY ? [
                    // { label: "Agentic assets (legacy)", onClick: () => { navigate("/dashboard/observe/agentic-assets"); handleSelect("dashboard_observe_agentic_assets"); setActive("active"); }, selected: leftNavSelected === "dashboard_observe_agentic_assets" },
                    {
                        label: "Overview",
                        requires: pageRequires("/dashboard/observe/agentic-discovery"),
                        onClick: () => {
                            navigate("/dashboard/observe/agentic-discovery");
                            handleSelect("dashboard_observe_agentic_discovery");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_agentic_discovery",
                    },
                    {
                        label: "Agentic assets",
                        onClick: () => {
                            navigate("/dashboard/observe/agentic-assets");
                            handleSelect("dashboard_observe_agentic_assets");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_agentic_assets",
                    },
                    // { label: "Users and devices", onClick: () => { navigate("/dashboard/observe/users-and-devices"); handleSelect("dashboard_observe_users_and_devices"); setActive("active"); }, selected: leftNavSelected === "dashboard_observe_users_and_devices" },
                    {
                        label: "Users",
                        onClick: () => {
                            navigate("/dashboard/observe/endpoints");
                            handleSelect("dashboard_observe_endpoints");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_endpoints",
                    }] : dashboardCategory === CATEGORY_AGENTIC_SECURITY ? [
                    // Argus lists its assets under Inventory; Collections stays for the other products.
                    ] : [{
                        label: "Collections",
                        onClick: () => {
                            navigate("/dashboard/observe/inventory");
                            handleSelect("dashboard_observe_inventory");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_inventory",
                    }]),
                    ...((dashboardCategory === "Agentic Security" || dashboardCategory === "Endpoint Security") && window?.STIGG_FEATURE_WISE_ALLOWED?.AGENT_TRAFFIC_LOGS?.isGranted === true ? [{
                        label: "Traces",
                        requires: pageRequires("/dashboard/observe/llm-observability"),
                        onClick: () => {
                            navigate("/dashboard/observe/llm-observability");
                            handleSelect("dashboard_observe_llm_observability");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_llm_observability",
                    }] : []),
                    // Hidden entirely in Endpoint Security (Atlas); still hidden for demo Agentic accounts.
                    ...(dashboardCategory !== CATEGORY_ENDPOINT_SECURITY && !(func.isDemoAccount() && dashboardCategory === "Agentic Security") ? [
                    {
                        label: "Recent Changes",
                        onClick: () => {
                            navigate("/dashboard/observe/changes");
                            handleSelect("dashboard_observe_changes");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_changes",
                    }] : []),
                    ...((activeAccount === 1669322524 || (dashboardCategory !== CATEGORY_AGENTIC_SECURITY && dashboardCategory !== CATEGORY_ENDPOINT_SECURITY)) ? [{
                        label: "Sensitive Data",
                        requires: pageRequires("/dashboard/observe/sensitive"),
                        onClick: () => {
                            navigate("/dashboard/observe/sensitive");
                            handleSelect("dashboard_observe_sensitive");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_sensitive",
                    }] : []),
                    ...(window?.STIGG_FEATURE_WISE_ALLOWED?.AKTO_DAST?.isGranted && dashboardCategory === CATEGORY_DAST ? [{
                        label: "DAST scans",
                        onClick: () => {
                            navigate("/dashboard/observe/dast-progress");
                            handleSelect("dashboard_observe_dast_progress");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_dast_progress"
                    }] : []),
                    ...((dashboardCategory === "MCP Security" || dashboardCategory === "Endpoint Security") ? [{
                        label: "Audit Data",
                        requires: pageRequires("/dashboard/observe/audit"),
                        onClick: () => {
                            navigate("/dashboard/observe/audit");
                            handleSelect("dashboard_observe_audit");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_audit",
                    }] : []),
                    ...(dashboardCategory === CATEGORY_ENDPOINT_SECURITY ? [{
                        label: "Endpoint Shield",
                        requires: pageRequires("/dashboard/observe/endpoint-shield"),
                        onClick: () => {
                            navigate("/dashboard/observe/endpoint-shield");
                            handleSelect("dashboard_observe_endpoint_shield");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_observe_endpoint_shield",
                    }] : []),
                ],
                key: "3",
            },
            ...(dashboardCategory !== "Endpoint Security" ? [{
                url: "#",
                label: (
                    <Text
                        variant="bodyMd"
                        fontWeight="medium"
                        color={
                            leftNavSelected.includes("testing")
                                ? active === "active"
                                    ? "subdued"
                                    : ""
                                : ""
                        }
                    >
                        {mapLabel("API Testing", dashboardCategory)}
                    </Text>
                ),
                icon: MarketingFilledMinor,
                onClick: () => {
                    navigate("/dashboard/testing/");
                    handleSelect("dashboard_testing");
                    setActive("normal");
                },
                selected: leftNavSelected.includes("_testing"),
                subNavigationItems: [
                    {
                        label: "Results",
                        onClick: () => {
                            navigate("/dashboard/testing/");
                            handleSelect("dashboard_testing");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_testing",
                    },
                    {
                        label: mapLabel("Test", dashboardCategory) + " Roles",
                        onClick: () => {
                            navigate("/dashboard/testing/roles");
                            handleSelect("dashboard_testing_roles");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_testing_roles",
                    },
                    {
                        label: "User Config",
                        onClick: () => {
                            navigate("/dashboard/testing/user-config");
                            handleSelect("dashboard_testing_user_config");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_testing_user_config",
                    },
                    {
                        label:mapLabel("Test", dashboardCategory) + " Suite",
                        onClick:()=>{
                            navigate("/dashboard/testing/test-suite");
                            handleSelect("dashboard_testing_test_suite");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_testing_test_suite",
                    },
                    ...(func.checkForFeatureSaas("TEST_PRE_SCRIPT") ? [{
                        label: "Scripts",
                        onClick: () => {
                            navigate("/dashboard/testing/scripts");
                            handleSelect("dashboard_testing_scripts");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_testing_scripts",
                        requires: pageRequires("/dashboard/testing/scripts"),
                    }] : []),
                    // smart agents: same access as smart testing in the Run test modal
                    ...((window?.STIGG_FEATURE_WISE_ALLOWED?.AUTOMATED_AGENTIC_TEST_RUN?.isGranted === true || window?.USER_NAME?.indexOf("@akto.io") !== -1) ? [{
                        label: "Smart agents",
                        badge: <Badge status="info">Beta</Badge>,
                        onClick: () => {
                            navigate("/dashboard/testing/smart-agents");
                            handleSelect("dashboard_testing_smart_agents");
                            setActive("active");
                        },
                        selected: typeof leftNavSelected === "string" && leftNavSelected.startsWith("dashboard_testing_smart_agents"),
                        requires: pageRequires("/dashboard/testing/smart-agents"),
                    }] : []),
                    // smart testing memory: what smart testing learned about each API host; same access as smart agents
                    ...((window?.STIGG_FEATURE_WISE_ALLOWED?.AUTOMATED_AGENTIC_TEST_RUN?.isGranted === true || window?.USER_NAME?.indexOf("@akto.io") !== -1) ? [{
                        label: "Smart testing memory",
                        badge: <Badge status="info">Beta</Badge>,
                        onClick: () => {
                            navigate("/dashboard/testing/smart-testing-memory");
                            handleSelect("dashboard_testing_smart_testing_memory");
                            setActive("active");
                        },
                        selected: typeof leftNavSelected === "string" && leftNavSelected.startsWith("dashboard_testing_smart_testing_memory"),
                        requires: pageRequires("/dashboard/testing/smart-testing-memory"),
                    }] : []),
                ],
                key: "4",
            }] : []),
            ...(dashboardCategory !== "Endpoint Security" ? [{
                url: "#",
                label: (
                    <Text variant="bodyMd" fontWeight="medium">
                        {mapLabel("Test library", dashboardCategory)}
                    </Text>
                ),
                icon: FinancesMinor,
                onClick: () => {
                    handleSelect("dashboard_test_library_tests");
                    navigate("/dashboard/test-library/tests");
                    setActive("normal");
                },
                selected: leftNavSelected.includes("_test_library"),
                subNavigationItems: [
                    {
                        label: mapLabel("More Tests", dashboardCategory),
                        onClick: () => {
                            navigate("/dashboard/test-library/tests");
                            handleSelect("dashboard_test_library_tests");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_test_library_tests",
                    },
                    {
                        label: "Editor",
                        onClick: () => {
                            navigate("/dashboard/test-editor");
                            handleSelect("dashboard_test_library_test_editor");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_test_library_test_editor",
                    },
                ],
                key: "5",
            }] : []),
            ...(window?.STIGG_FEATURE_WISE_ALLOWED?.NHI_GOVERNANCE?.isGranted && (dashboardCategory === "Agentic Security" || dashboardCategory === "Endpoint Security") ? [{
                label: (
                    <Text variant="bodyMd" fontWeight="medium">
                        NHI Governance
                    </Text>
                ),
                badge: <Badge status="info">Beta</Badge>,
                icon: SocialAdMajor,
                onClick: () => {
                    handleSelect("dashboard_nhi_identities");
                    navigate("/dashboard/nhi/identities");
                    setActive("normal");
                },
                selected: leftNavSelected.includes("_nhi"),
                url: "#",
                key: "nhi_governance",
                subNavigationItems: [
                    {
                        label: "Identities",
                        requires: pageRequires("/dashboard/nhi/identities"),
                        onClick: () => {
                            navigate("/dashboard/nhi/identities");
                            handleSelect("dashboard_nhi_identities");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_nhi_identities",
                    },
                    {
                        label: "Violations",
                        requires: pageRequires("/dashboard/nhi/violations"),
                        onClick: () => {
                            navigate("/dashboard/nhi/violations");
                            handleSelect("dashboard_nhi_violations");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_nhi_violations",
                    },
                    {
                        label: "Policies",
                        requires: pageRequires("/dashboard/nhi/policies"),
                        onClick: () => {
                            navigate("/dashboard/nhi/policies");
                            handleSelect("dashboard_nhi_policies");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_nhi_policies",
                    },
                ],
            }] : []),
            //Prompt Hardening nav item hidden for now
            // ...(dashboardCategory === "Agentic Security" && func.isDemoAccount() ? [{
            //     label: (
            //         <Text variant="bodyMd" fontWeight="medium">
            //             Prompt Hardening
            //         </Text>
            //     ),
            //     icon: AutomationFilledMajor,
            //     onClick: () => {
            //         handleSelect("dashboard_prompt_hardening");
            //         navigate("/dashboard/prompt-hardening");
            //         setActive("normal");
            //     },
            //     selected: leftNavSelected === "dashboard_prompt_hardening",
            //     key: "prompt_hardening",
            // }] : []),
            {
                url: "#",
                label: (
                    <Text
                        variant="bodyMd"
                        fontWeight="medium"
                        color={
                            leftNavSelected.includes("reports")
                                ? active === "active"
                                    ? "subdued"
                                    : ""
                                : ""
                        }
                    >
                        Reports
                    </Text>
                ),
                icon: ReportFilledMinor,
                onClick: () => {
                    const targetPath = dashboardCategory === CATEGORY_ENDPOINT_SECURITY
                        ? "/dashboard/reports/threat"
                        : "/dashboard/reports/issues";
                    const targetHandle = dashboardCategory === CATEGORY_ENDPOINT_SECURITY
                        ? "dashboard_reports_threat"
                        : "dashboard_reports_issues";
                    navigate(targetPath);
                    handleSelect(targetHandle);
                    setActive("normal");
                },
                selected: leftNavSelected.includes("_reports"),
                subNavigationItems: dashboardCategory === CATEGORY_ENDPOINT_SECURITY
                    ? [{
                        label: "Threat",
                        requires: pageRequires("/dashboard/reports/threat"),
                        onClick: () => {
                            navigate("/dashboard/reports/threat");
                            handleSelect("dashboard_reports_threat");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_reports_threat",
                    }]
                    : reportsSubNavigationItems,
                key: "6",
            },
            ...(window?.STIGG_FEATURE_WISE_ALLOWED?.THREAT_DETECTION?.isGranted && dashboardCategory !== CATEGORY_DAST  ? [{
                    label: (
                        <Text variant="bodyMd" fontWeight="medium">
                            {mapLabel("Threat Detection", dashboardCategory)}
                        </Text>
                    ),
                    icon: DiamondAlertMinor,
                    onClick: () => {
                        // Atlas (Endpoint Security) and Argus (Agentic Security) land on the Guardrail Violations
                        // page (new layout; it hands off to the legacy activity page when "Old Layout" is ticked).
                        // Other categories land on Threat Actors.
                        if (dashboardCategory === CATEGORY_ENDPOINT_SECURITY || dashboardCategory === CATEGORY_AGENTIC_SECURITY) {
                            handleSelect("dashboard_threat_activity");
                            navigate("/dashboard/guardrails/violations");
                        } else {
                            handleSelect("dashboard_threat_actor");
                            navigate("/dashboard/protection/threat-actor");
                        }
                        setActive("normal");
                    },
                    selected: (leftNavSelected.includes("_threat") && !leftNavSelected.includes("_reports")) || leftNavSelected.includes("_guardrails"),
                    url: "#",
                    key: "7",
                    subNavigationItems: [
                        ...(dashboardCategory === "Endpoint Security" ? [{
                            label: "Overview",
                            requires: pageRequires("/dashboard/guardrails/atlas-overview"),
                            onClick: () => {
                                navigate("/dashboard/guardrails/atlas-overview");
                                handleSelect("dashboard_atlas_guardrails_overview");
                                setActive("active");
                            },
                            selected: leftNavSelected === "dashboard_atlas_guardrails_overview",
                        }] : []),
                        // Argus has no "AI Agent Guardrails" block (that one is Gen AI only), so Overview lives here.
                        ...(dashboardCategory === CATEGORY_AGENTIC_SECURITY ? [{
                            label: "Overview",
                            requires: pageRequires("/dashboard/guardrails/overview"),
                            onClick: () => {
                                navigate("/dashboard/guardrails/overview");
                                handleSelect("dashboard_guardrails_overview");
                                setActive("active");
                            },
                            selected: leftNavSelected === "dashboard_guardrails_overview",
                        }] : []),
                        ...(dashboardCategory === "API Security" ? [{
                            label: "Dashboard",
                            requires: pageRequires("/dashboard/protection/threat-dashboard"),
                            onClick: () => {
                                navigate("/dashboard/protection/threat-dashboard");
                                handleSelect("dashboard_threat_dashboard");
                                setActive("active");
                            },
                            selected: leftNavSelected === "dashboard_threat_dashboard",
                        }] : []),
                        {
                            label: `${mapLabel("Threat", dashboardCategory)} Actors`,
                            requires: pageRequires("/dashboard/protection/threat-actor"),
                            onClick: () => {
                                navigate("/dashboard/protection/threat-actor");
                                handleSelect("dashboard_threat_actor");
                                setActive("active");
                            },
                            selected: leftNavSelected === "dashboard_threat_actor",
                        },
                        {
                            label: `${mapLabel("Threat", dashboardCategory)} Activity`,
                            requires: pageRequires("/dashboard/protection/threat-activity"),
                            onClick: () => {
                                navigate("/dashboard/protection/threat-activity");
                                handleSelect("dashboard_threat_activity");
                                setActive("active");
                            },
                            selected:
                                leftNavSelected === "dashboard_threat_activity",
                        },
                        {
                            label: `${mapLabel("APIs", dashboardCategory)} Under ${mapLabel("Threat", dashboardCategory)}`,
                            requires: pageRequires("/dashboard/protection/threat-api"),
                            onClick: () => {
                                navigate("/dashboard/protection/threat-api");
                                handleSelect("dashboard_threat_api");
                                setActive("active");
                            },
                            selected:
                                leftNavSelected === "dashboard_threat_api",
                        },
                        ...((dashboardCategory === "Agentic Security" || dashboardCategory === "Endpoint Security") ? [{
                            label: "Guardrail Policies",
                            requires: pageRequires("/dashboard/guardrails/policies"),
                            onClick: () => {
                                navigate("/dashboard/guardrails/policies");
                                handleSelect("dashboard_guardrails_policies");
                                setActive("active");
                            },
                            selected: leftNavSelected === "dashboard_guardrails_policies",
                            }] : []),
                        ...((dashboardCategory === "Endpoint Security") ? [{
                            label: "Misconfigurations",
                            requires: pageRequires("/dashboard/guardrails/misconfigurations"),
                            badge: <Badge status="info">Beta</Badge>,
                            onClick: () => {
                                navigate("/dashboard/guardrails/misconfigurations");
                                handleSelect("dashboard_guardrails_misconfigurations");
                                setActive("active");
                            },
                            selected: leftNavSelected === "dashboard_guardrails_misconfigurations",
                            }] : []),
                        ...(dashboardCategory === CATEGORY_API_SECURITY || dashboardCategory === CATEGORY_DAST ? [{
                            label: "Threat Policies",
                            requires: pageRequires("/dashboard/protection/threat-policy"),
                            onClick: () => {
                                navigate("/dashboard/protection/threat-policy");
                                handleSelect("dashboard_threat_policy");
                                setActive("active");
                            },
                            selected:
                                leftNavSelected === "dashboard_threat_policy",
                        }] : [])
                    ],
                }] : []),
            // ...(window?.STIGG_FEATURE_WISE_ALLOWED?.AI_AGENTS?.isGranted && dashboardCategory === "API Security" ? [{
            //     label: (
            //         <Text variant="bodyMd" fontWeight="medium">
            //             AI Agents
            //         </Text>
            //     ),
            //     icon: StarFilledMinor,
            //     onClick: () => {
            //         handleSelect("agent_team_members");
            //         navigate("/dashboard/agent-team/members");
            //         setActive("normal");
            //     },
            //     selected: leftNavSelected.includes("agent_team"),
            //     url: "#",
            //     key: "8",
            // }] : []),
            ...(dashboardCategory === "MCP Security" ? [{
                label: (
                    <Text variant="bodyMd" fontWeight="medium">
                        MCP Guardrails
                    </Text>
                ),
                icon: LockMajor,
                onClick: () => {
                    handleSelect("dashboard_mcp_guardrails");
                    navigate("/dashboard/guardrails/activity");
                    setActive("normal");
                },
                selected: leftNavSelected.includes("_guardrails"),
                url: "#",
                key: "9",
                subNavigationItems: [
                    {
                        label: "Guardrails Activity",
                        requires: pageRequires("/dashboard/guardrails/activity"),
                        onClick: () => {
                            navigate("/dashboard/guardrails/activity");
                            handleSelect("dashboard_guardrails_activity");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_guardrails_activity",
                    },
                    {
                        label: "Guardrails Policies",
                        requires: pageRequires("/dashboard/guardrails/policies"),
                        onClick: () => {
                            navigate("/dashboard/guardrails/policies");
                            handleSelect("dashboard_guardrails_policies");
                            setActive("active");
                        },
                        selected:
                            leftNavSelected === "dashboard_guardrails_policies",
                    },
                    {
                        label: "Misconfigurations",
                        requires: pageRequires("/dashboard/guardrails/misconfigurations"),
                        badge: <Badge status="info">Beta</Badge>,
                        onClick: () => {
                            navigate("/dashboard/guardrails/misconfigurations");
                            handleSelect("dashboard_guardrails_misconfigurations");
                            setActive("active");
                        },
                        selected:
                            leftNavSelected === "dashboard_guardrails_misconfigurations",
                    }
                ]

            }] : []),
            ...(dashboardCategory === "Gen AI" ? [{
                label: (
                    <Text variant="bodyMd" fontWeight="medium">
                        AI Agent Guardrails
                    </Text>
                ),
                icon: LockMajor,
                onClick: () => {
                    handleSelect("dashboard_ai_agent_guardrails");
                    navigate("/dashboard/guardrails/overview");
                    setActive("normal");
                },
                selected: leftNavSelected.includes("_guardrails"),
                url: "#",
                key: "10",
                subNavigationItems: [
                    {
                        label: "Overview",
                        requires: pageRequires("/dashboard/guardrails/overview"),
                        onClick: () => {
                            navigate("/dashboard/guardrails/overview");
                            handleSelect("dashboard_guardrails_overview");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_guardrails_overview",
                    },
                    {
                        label: "Guardrails Activity",
                        requires: pageRequires("/dashboard/guardrails/activity"),
                        onClick: () => {
                            navigate("/dashboard/guardrails/activity");
                            handleSelect("dashboard_guardrails_activity");
                            setActive("active");
                        },
                        selected: leftNavSelected === "dashboard_guardrails_activity",
                    },
                    {
                        label: "Guardrails Policies",
                        requires: pageRequires("/dashboard/guardrails/policies"),
                        onClick: () => {
                            navigate("/dashboard/guardrails/policies");
                            handleSelect("dashboard_guardrails_policies");
                            setActive("active");
                        },
                        selected:
                            leftNavSelected === "dashboard_guardrails_policies",
                    },
                    {
                        label: "Misconfigurations",
                        requires: pageRequires("/dashboard/guardrails/misconfigurations"),
                        badge: <Badge status="info">Beta</Badge>,
                        onClick: () => {
                            navigate("/dashboard/guardrails/misconfigurations");
                            handleSelect("dashboard_guardrails_misconfigurations");
                            setActive("active");
                        },
                        selected:
                            leftNavSelected === "dashboard_guardrails_misconfigurations",
                    }
                ]
            }] : [])
        ]

        // Add Ask AI navigation item
        const askAiExists = items.find(item => item.key === "ask_ai")
        if (!askAiExists) {
            items.splice(1, 0, {
                label: "Ask Akto",
                icon: MagicMinor,
                onClick: () => {
                    handleSelect("dashboard_ask_ai")
                    navigate("/dashboard/ask-ai")
                    setActive("normal")
                },
                selected: leftNavSelected === "dashboard_ask_ai",
                key: "ask_ai",
            })
        }

        // Add Quick Start navigation item
        const exists = items.find(item => item.key === "quick_start")
        if (!exists) {
            // Find the correct position to insert "Quick Start"
            // It should be inserted after Dashboard (if present) or after the first navigation item
            // For akto users: after Dashboard (index 2)
            // For non-akto users: after "API Security Posture" (if present) or after "API Discovery"
            let insertIndex = 1; // Default: after Account dropdown
            
            // If Dashboard is present (akto users), insert after Dashboard (index 2)
            if (isAllowedDashboardUser && (
                dashboardCategory === CATEGORY_AGENTIC_SECURITY ||
                dashboardCategory === CATEGORY_API_SECURITY ||
                dashboardCategory === CATEGORY_ENDPOINT_SECURITY
            )) {
                insertIndex = 2;
            }
            
            items.splice(insertIndex, 0, {
                label: mapLabel("Quick Start", dashboardCategory),
                icon: AppsFilledMajor,
                onClick: () => {
                    handleSelect("dashboard_quick_start")
                    navigate("/dashboard/quick-start")
                    setActive("normal")
                },
                selected: leftNavSelected === "dashboard_quick_start",
                key: "quick_start",
            })
        }

        return withoutPagesTheRoleCantOpen(items, canCall)
    }, [activeAccount, accounts, dashboardCategory, handleAccountChange, isAllowedDashboardUser, showAgenticPosture, leftNavSelected, currPathString, canCall])

    const navigationMarkup = (
        <div className={`${active} ${dashboardCategory === "Agentic Security" ? "agentic-security-nav" : ""}`}>
            <Navigation location="/">
                <Navigation.Section
                    items={navItems}
                />
            </Navigation>
        </div>
    );

    return navigationMarkup;
}