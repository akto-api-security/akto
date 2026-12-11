import { TopBar, Icon, Text, ActionList, Modal, TextField, HorizontalStack, Box, Avatar, VerticalStack, Button, Scrollable, Popover, Spinner } from '@shopify/polaris';
import { NotificationMajor, CustomerPlusMajor, LogOutMinor, NoteMinor, ResourcesMajor, UpdateInventoryMajor, PhoneMajor, ChatMajor, SettingsMajor, MagicMinor } from '@shopify/polaris-icons';
import { useState, useCallback, useMemo, useEffect, lazy, Suspense } from 'react';
import { useNavigate } from 'react-router-dom';
import Store from '../../../store';
import PersistStore from '../../../../main/PersistStore';
import './Headers.css'
import api from '../../../../signup/api';
import func from '@/util/func';
import SemiCircleProgress from '../../shared/SemiCircleProgress';
import { usePolling } from '../../../../main/PollingProvider';
import { debounce } from 'lodash';
import LocalStore from '../../../../main/LocalStorageStore';
import SessionStore from '../../../../main/SessionStore';
import IssuesStore from '../../../pages/issues/issuesStore';
import Dropdown from '../Dropdown';
import Wrapped2025 from './Wrapped2025';
import { isRewindSeason, REWIND_YEAR } from './rewind/rewindSeason';
import './rewind/rewindLogo.css';
import RewindLoading from './rewind/RewindLoading';
import { isEndpointSecurityCategory, shortNameToCategory, CATEGORY_API_SECURITY, CATEGORY_AGENTIC_SECURITY, CATEGORY_ENDPOINT_SECURITY, CATEGORY_DAST } from '../../../../main/labelHelper';
import insightsApi from '@/apps/dashboard/pages/observe/agentic/insights/insightsApi';
import AskOverlayButton from '@/apps/dashboard/pages/dashboard/ask/AskOverlayButton';
import { INSIGHT_GROUP, INSIGHT_GROUP_LABEL, INSIGHT_GROUP_ROUTE, INSIGHT_DEEP_LINK_PARAM } from '@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers';

// Loaded on first open so the video, three.js and the player stay out of the main bundle.
// If that chunk can't load, the overlay just closes instead of breaking the header.
const RewindOverlay = lazy(() => import('./rewind/RewindOverlay').catch(() => ({ default: function RewindUnavailable({ onClose }) { useEffect(() => { onClose(); }, [onClose]); return null; } })));

const INSIGHT_POPOVER_GROUPS = [INSIGHT_GROUP.ATLAS_DISCOVERY, INSIGHT_GROUP.GUARDRAIL_VIOLATIONS];
const INSIGHT_POPOVER_TOP_N = 2;

// Order matches the dropdown; used as the fallback when a user has no scope mapping.
const DASHBOARD_CATEGORY_ORDER = [CATEGORY_API_SECURITY, CATEGORY_AGENTIC_SECURITY, CATEGORY_ENDPOINT_SECURITY, CATEGORY_DAST];

// Accounts that only get Argus + Atlas in the product switcher (cosmetic gating only, not enforced by the backend).
const ARGUS_ATLAS_ONLY_ACCOUNT_IDS = [1767812031];

// Mirrors RBAC.getRoleForScope: once a scope mapping exists, a missing scope key is NO_ACCESS too.
const hasScopeAccess = (mapping, scope) => {
    const role = mapping?.[scope];
    return !!role && role !== "NO_ACCESS" && role !== "NO ACCESS";
};

function ContentWithIcon({ icon, text, isAvatar = false }) {
    return (
        <HorizontalStack gap={2}>
            <Box width='20px'>
                {isAvatar ? <div className='reduce-size'><Avatar size="extraSmall" source={icon} /> </div> :
                    <Icon source={icon} color="base" />}
            </Box>
            <Text>{text}</Text>
        </HorizontalStack>
    )
}

export default function Header() {
    const [isUserMenuOpen, setIsUserMenuOpen] = useState(false);
    const [searchValue, setSearchValue] = useState('');
    const [newAccount, setNewAccount] = useState('')
    const [showCreateAccount, setShowCreateAccount] = useState(false)
    const [showWrapped, setShowWrapped] = useState(false);
    const [showRewind, setShowRewind] = useState(false);
    const { currentTestsObj, clearPollingInterval } = usePolling();
    const navigate = useNavigate()

    const username = Store((state) => state.username)
    const resetAll = PersistStore(state => state.resetAll)
    const resetStore = LocalStore(state => state.resetStore)
    const resetSession = SessionStore(state => state.resetStore)
    const resetFields = IssuesStore(state => state.resetStore)

    const dashboardCategory = PersistStore((state) => state.dashboardCategory) || "API Security";
    const setDashboardCategory = PersistStore((state) => state.setDashboardCategory);

    useEffect(() => {
        if (window.beamer_config) {
            const isOnPrem = window.DASHBOARD_MODE === 'ON_PREM';
            const isAgentic = dashboardCategory === 'Agentic Security';
            const isEndpoint = dashboardCategory === 'Endpoint Security';

            const productId = (isAgentic || isEndpoint)
                ? (isOnPrem ? 'shUignSe80215' : 'ijUqfdSQ80078')
                : (isOnPrem ? 'rggteHBr72897' : 'cJtNevEq80216');

            const filterTag = isOnPrem ? 'onprem' : 'saas';

            if (window.beamer_config.product_id !== productId || window.beamer_config.filter !== filterTag) {
                window.beamer_config.product_id = productId;
                window.beamer_config.filter = filterTag;
                window.beamer_config.selector = '#beamer-btn';
                window.beamer_config.onOpen = function () {
                    var closeButton = document.createElement('div');
                    closeButton.id = 'beamer-custom-close';
                    closeButton.innerHTML = '&times;';
                    closeButton.style.cssText = 'position: fixed; top: 7px; right: 5px; z-index: 2147483650; width: 40px; height: 40px; cursor: pointer; color: black; font-size: 30px; display: flex; align-items: center; justify-content: center; opacity: 0;';
                    closeButton.onclick = function () {
                        window.Beamer.hide();
                    };
                    document.body.appendChild(closeButton);
                };
                window.beamer_config.onClose = function () {
                    var closeButton = document.getElementById('beamer-custom-close');
                    if (closeButton) closeButton.remove();
                };
                if (window.Beamer) {
                    window.Beamer.destroy();
                    window.Beamer.init();
                }
            }
        }
    }, [dashboardCategory]);

    const handleBeamerClick = useCallback(() => {
        if (window.Beamer) {
            window.Beamer.show();
        }
    }, []);

    /* Pinned insights entry point — a small popover previewing the top actionable insights from
       both surfaces (Atlas Discovery + guardrail/violations), which never mix in one list (see
       InsightId.Group). There's no dedicated insights page here — clicking an insight or "Show
       more" navigates to whichever page actually owns that group's InsightsFlyout
       (AgenticAssetsPage / ViolationsPage), which auto-opens it via the `?insight=` deep link. */
    const [insightsPopoverActive, setInsightsPopoverActive] = useState(false);
    const [topInsightsByGroup, setTopInsightsByGroup] = useState({});
    const [topInsightsLoaded, setTopInsightsLoaded] = useState(false);
    const [topInsightsLoading, setTopInsightsLoading] = useState(false);
    const [topInsightsError, setTopInsightsError] = useState(false);

    const { insightsStartTimestamp, insightsEndTimestamp } = useMemo(() => {
        const end = Math.floor(Date.now() / 1000);
        return { insightsStartTimestamp: end - 30 * 24 * 60 * 60, insightsEndTimestamp: end };
    }, []);

    const handleToggleInsightsPopover = useCallback(() => {
        setInsightsPopoverActive((active) => {
            const next = !active;
            if (next && !topInsightsLoaded) {
                setTopInsightsLoading(true);
                setTopInsightsError(false);
                Promise.all(INSIGHT_POPOVER_GROUPS.map((group) =>
                    insightsApi.fetchInsightsList({ startTimestamp: insightsStartTimestamp, endTimestamp: insightsEndTimestamp, group })
                ))
                    .then((resultsByGroup) => {
                        const byGroup = {};
                        INSIGHT_POPOVER_GROUPS.forEach((group, i) => {
                            byGroup[group] = resultsByGroup[i].filter((insight) => insight.category === "ACTIONABLE");
                        });
                        setTopInsightsByGroup(byGroup);
                        setTopInsightsLoaded(true);
                    })
                    .catch(() => setTopInsightsError(true))
                    .finally(() => setTopInsightsLoading(false));
            }
            return next;
        });
    }, [topInsightsLoaded, insightsStartTimestamp, insightsEndTimestamp]);

    const handleCloseInsightsPopover = useCallback(() => setInsightsPopoverActive(false), []);

    // Empty insightId opens straight to the list (used by "Show more").
    const goToInsight = useCallback((group, insightId) => {
        setInsightsPopoverActive(false);
        const query = new URLSearchParams({ [INSIGHT_DEEP_LINK_PARAM]: insightId || "" });
        navigate(`${INSIGHT_GROUP_ROUTE[group]}?${query.toString()}`);
    }, [navigate]);

    const hasAnyTopInsights = INSIGHT_POPOVER_GROUPS.some((group) => (topInsightsByGroup[group] || []).length > 0);

    const topInsightsMarkup = (
        <Box width="360px">
            <Box padding="4" borderBlockEndWidth="1" borderColor="border-subdued">
                <Text variant="headingSm" as="h3">Insights</Text>
            </Box>
            {topInsightsLoading ? (
                <Box padding="5">
                    <HorizontalStack align="center"><Spinner size="small" accessibilityLabel="Loading insights" /></HorizontalStack>
                </Box>
            ) : topInsightsError ? (
                <Box padding="5"><Text color="subdued" variant="bodySm">Couldn't load insights.</Text></Box>
            ) : !hasAnyTopInsights ? (
                <Box padding="5"><Text color="subdued" variant="bodySm">No actionable insights available.</Text></Box>
            ) : (
                <Scrollable style={{ maxHeight: '480px' }}>
                    {INSIGHT_POPOVER_GROUPS.map((group) => {
                        const groupInsights = (topInsightsByGroup[group] || []).slice(0, INSIGHT_POPOVER_TOP_N);
                        if (groupInsights.length === 0) return null;
                        return (
                            <Box key={group} padding="3">
                                <VerticalStack gap={"2"}>
                                    <Text variant="headingSm" color="subdued">{INSIGHT_GROUP_LABEL[group]}</Text>
                                    {groupInsights.map((insight) => (
                                        <Box
                                            key={insight.insightId}
                                            padding="3"
                                            borderBlockEndWidth="1"
                                            borderColor="border-subdued"
                                            onClick={() => goToInsight(group, insight.insightId)}
                                            style={{ cursor: 'pointer' }}
                                        >
                                            <VerticalStack gap="2">
                                                <Text variant="bodyMd" fontWeight="semibold">{insight.title}</Text>
                                                {(insight.headline || insight.metrics?.[0]?.formatted) ? (
                                                    <Text variant="bodySm" color="subdued">{insight.headline || insight.metrics[0].formatted}</Text>
                                                ) : null}
                                            </VerticalStack>
                                            
                                        </Box>
                                    ))}
                                </VerticalStack>
                                <Box padding="2">
                                    <Button plain fullWidth onClick={() => goToInsight(group, null)}>
                                        {`Show more in ${INSIGHT_GROUP_LABEL[group]}`}
                                    </Button>
                                </Box>
                            </Box>
                        );
                    })}
                </Scrollable>
            )}
        </Box>
    );


    const logoSrc = dashboardCategory === "Agentic Security" ? "/public/white_logo.svg" : "/public/akto_name_with_logo.svg";
    const { agenticSecurityGranted, endpointSecurityGranted, dastGranted, mcpSecurityGranted } = func.getStiggFeatureGrants();
    const dashboardInsightsGranted = func.checkLocal() || func.checkForFeatureSaas("DASHBOARD_INSIGHTS");

    const disabledDashboardCategories = useMemo(() => {
        const disabled = [];
        if(func.checkLocal()){
            return disabled;
        }
        if (mcpSecurityGranted === false) {
            disabled.push("MCP Security");
        }
        if (agenticSecurityGranted === false) {
            disabled.push("Agentic Security");
        }
        if (dastGranted === false) {
            disabled.push("DAST")
        }
        if (endpointSecurityGranted === false) {
            disabled.push("Endpoint Security")
        }
        return disabled;
    }, [mcpSecurityGranted, agenticSecurityGranted, dastGranted, endpointSecurityGranted]);

    const scopeMapping = window.SCOPE_ROLE_MAPPING;
    const hasScopeMapping = !!scopeMapping && Object.keys(scopeMapping).length > 0;

    // A category is visible only if the user has access to its scope (missing or NO_ACCESS => hidden).
    // DAST additionally needs func.isDastAllowedUser; restricted accounts only get Argus + Atlas.
    const hiddenDashboardCategories = useMemo(() => {
        const hidden = new Set();
        if (!func.isDastAllowedUser()) {
            hidden.add(CATEGORY_DAST);
        }
        if (ARGUS_ATLAS_ONLY_ACCOUNT_IDS.includes(Number(window.ACTIVE_ACCOUNT))) {
            hidden.add(CATEGORY_API_SECURITY);
            hidden.add(CATEGORY_DAST);
        }
        if (hasScopeMapping && !func.checkLocal()) {
            Object.entries(shortNameToCategory).forEach(([scope, category]) => {
                if (!hasScopeAccess(scopeMapping, scope)) {
                    hidden.add(category);
                }
            });
        }
        return Array.from(hidden);
    }, [scopeMapping, hasScopeMapping]);

    // First scope in the user's role mapping that they can access and that is visible;
    // without a mapping, the first visible category in dropdown order.
    const firstAccessibleCategory = useMemo(() => {
        const fromMapping = hasScopeMapping
            ? Object.keys(scopeMapping)
                .filter(scope => hasScopeAccess(scopeMapping, scope))
                .map(scope => shortNameToCategory[scope])
                .find(category => category && !hiddenDashboardCategories.includes(category))
            : null;
        return fromMapping
            || DASHBOARD_CATEGORY_ORDER.find(category => !hiddenDashboardCategories.includes(category))
            || CATEGORY_API_SECURITY;
    }, [scopeMapping, hasScopeMapping, hiddenDashboardCategories]);

    const dropdownInitial = disabledDashboardCategories.includes(dashboardCategory) || hiddenDashboardCategories.includes(dashboardCategory)
        ? firstAccessibleCategory
        : (dashboardCategory || "API Security");

    useEffect(() => {
        // Onboarding flow disabled - the `pathname !== "/dashboard/onboarding"` guard that
        // used to be part of this condition is dead, nothing routes there any more.
        if (hiddenDashboardCategories.includes(dashboardCategory)) {
            // Force the persisted category onto one the user can actually see.
            setDashboardCategory(firstAccessibleCategory);
        } else if (!hasScopeMapping && disabledDashboardCategories.includes(dashboardCategory) && dashboardCategory !== "API Security") {
            // Stigg-disabled category for users without a scope mapping falls back to API Security.
            setDashboardCategory("API Security");
        }
    }, [dashboardCategory, disabledDashboardCategories, hiddenDashboardCategories, firstAccessibleCategory, hasScopeMapping, setDashboardCategory]);

    /* Search bar */
    //const allRoutes = Store((state) => state.allRoutes)
    const allCollections = PersistStore((state) => state.allCollections)
    const subCategoryMap = LocalStore(state => state.subCategoryMap)
    const searchItemsArr = useMemo(() => func.getSearchItemsArr(allCollections, subCategoryMap), [allCollections, subCategoryMap])
    const [filteredItemsArr, setFilteredItemsArr] = useState(searchItemsArr);

    useEffect(() => {
        setFilteredItemsArr(searchItemsArr);
    }, [searchItemsArr]);

    const debouncedSearch = useMemo(() => debounce(async (searchQuery) => {
        if (searchQuery.length === 0) {
            setFilteredItemsArr(searchItemsArr);
        } else {
            const resultArr = searchItemsArr.filter((x) => x.content.toLowerCase().includes(searchQuery));
            setFilteredItemsArr(resultArr);
        }
    }, 500), [searchItemsArr]);

    useEffect(() => {
        return () => {
            debouncedSearch.cancel();
        };
    }, [debouncedSearch]);

    const handleSearchChange = useCallback((value) => {
        setSearchValue(value);
        debouncedSearch(value.toLowerCase());
    }, [debouncedSearch]);

    const handleNavigateSearch = useCallback((url) => {
        navigate(url);
        handleSearchChange('');
    }, [navigate, handleSearchChange]);

    const searchResultSections = useMemo(() => func.getSearchResults(filteredItemsArr, handleNavigateSearch), [filteredItemsArr, handleNavigateSearch])

    const searchResultsMarkup = (
        <Scrollable key={searchValue} style={{ maxHeight: '500px' }} shadow>
            <ActionList
                sections={searchResultSections}
            />
        </Scrollable>
    );

    const searchFieldMarkup = (
        <TopBar.SearchField
            placeholder="Search collections, tests and connectors"
            showFocusBorder
            onChange={handleSearchChange}
            value={searchValue}
        />
    );
    /* Search bar */


    const toggleIsUserMenuOpen = useCallback(
        () => setIsUserMenuOpen((isUserMenuOpen) => !isUserMenuOpen),
        [],
    );

    const handleLogOut = async () => {
        clearPollingInterval()
        api.logout().then(res => {
            resetAll();
            resetStore();
            resetSession();
            resetFields();
            if (res.logoutUrl) {
                window.location.href = res.logoutUrl
            } else {
                navigate("/login")
            }
        }).catch(err => {
            navigate("/");
        })
    }

    const handleDashboardChange = (value) => {
        PersistStore.getState().setAllCollections([]);
        PersistStore.getState().setCollectionsMap({});
        PersistStore.getState().setHostNameMap({});
        PersistStore.getState().setLastCalledSensitiveInfo(0);
        PersistStore.getState().setLastFetchedInfo({ lastRiskScoreInfo: 0, lastSensitiveInfo: 0 });
        LocalStore.getState().setCategoryMap({});
        LocalStore.getState().setSubCategoryMap({});
        SessionStore.getState().setThreatFiltersMap({});
        PersistStore.getState().setFiltersMap({});
        setDashboardCategory(value);
        const targetPath = value === "Endpoint Security"
            ? "/dashboard/observe/agentic-assets"
            : "/dashboard/observe/inventory";
        navigate(targetPath);

        // Reload page to trigger ProfileAction with new dashboard category context
        // This ensures window.USER_ROLE is updated based on scopeRoleMapping for the new scope
        window.location.reload();
    }

    function createNewAccount() {
        api.saveToAccount(newAccount).then(resp => {
            setShowCreateAccount(false)
            setNewAccount('')
            resetAll();
            resetStore();
            // Onboarding flow disabled — see SignUp.jsx.
            // window.location.href = "/dashboard/onboarding"
            window.location.href = "/dashboard/observe/inventory"
        })
    }

    const getColorForIcon = () => {
        switch (window.DASHBOARD_MODE) {
            case "ON_PREM":
                return "onprem_icon";
            case "LOCAL_DEPLOY":
                if (window.IS_SAAS !== "true")
                    return "local_icon"
                return "";
            default:
                return ""
        }
    }

    const userMenuMarkup = (
        <TopBar.UserMenu
            actions={[
                {
                    items: [
                        (window.IS_SAAS !== "true" && (window?.DASHBOARD_MODE === 'LOCAL_DEPLOY' || window?.DASHBOARD_MODE === "ON_PREM")) ? {} :
                            { id: "create_account", content: <ContentWithIcon icon={CustomerPlusMajor} text={"Create account"} />, onAction: () => setShowCreateAccount(true) },
                        // { id: "manage", content: 'Manage account' },
                        { id: "log-out", content: <ContentWithIcon icon={LogOutMinor} text={"Logout"} />, onAction: handleLogOut }
                    ],
                },
                {
                    items: [
                        { content: <ContentWithIcon text={"Documentation"} icon={NoteMinor} />, onAction: () => { window.open("https://docs.akto.io/readme") } },
                        { content: <ContentWithIcon text={"Book a call"} icon={PhoneMajor} />, onAction: () => { window.open("https://akto.io/api-security-demo") } },
                        {
                            content: <ContentWithIcon text={"Contact Us"} icon={ChatMajor} />, onAction: () => {
                                if (window?.Intercom) {
                                    window.Intercom('show');
                                }
                            }
                        },
                        { content: <ContentWithIcon text={"Tutorials"} icon={ResourcesMajor} />, onAction: () => { window.open("https://www.youtube.com/@aktodotio") } },
                        { content: <ContentWithIcon icon={UpdateInventoryMajor} text={"Changelog"} />, onAction: () => { window.open("https://app.getbeamer.com/akto/en") } },
                        { content: <ContentWithIcon icon="/public/discord.svg" text={"Discord Support"} isAvatar={true} />, onAction: () => { window.open("https://discord.com/invite/Wpc6xVME4s") } },
                        { content: <ContentWithIcon icon="/public/github_icon.svg" text={"Star On Github"} isAvatar={true} />, onAction: () => { window.open("https://github.com/akto-api-security/akto") } }
                    ],
                },
            ]}
            initials={func.initials(username)}
            open={isUserMenuOpen}
            onToggle={toggleIsUserMenuOpen}
        />
    );

    const handleTestingNavigate = () => {
        let navUrl = "/dashboard/testing"
        if (currentTestsObj.testRunsArr.length === 1) {
            navUrl = navUrl + "/" + currentTestsObj.testRunsArr[0].testingRunId
        }
        navigate(navUrl)
    }

    const progress = useMemo(() => {
        return currentTestsObj.totalTestsInitiated === 0 ? 0 : Math.floor((currentTestsObj.totalTestsCompleted * 100) / currentTestsObj.totalTestsInitiated);
    }, [currentTestsObj.totalTestsCompleted, currentTestsObj.totalTestsInitiated]);


    const secondaryMenuMarkup = (
        <HorizontalStack gap="1">
            {(Object.keys(currentTestsObj).length > 0 && currentTestsObj?.testRunsArr?.length !== 0 && currentTestsObj?.totalTestsCompleted > 0) ?
                <HorizontalStack gap="1">
                    <Button plain monochrome onClick={() => { handleTestingNavigate() }}>
                        <SemiCircleProgress key={"progress"} progress={Math.min(progress, 100)} size={60} height={55} width={75} />
                    </Button>
                    <VerticalStack gap="1">
                        <Text fontWeight="medium">Test run status</Text>
                        <Text color="subdued" variant="bodySm">{`${currentTestsObj.totalTestsQueued} tests queued`}</Text>
                    </VerticalStack>
                </HorizontalStack> : null}

            {/* 2025 Wrapped Button */}
            {/* <div style={{ display: 'flex', alignItems: 'center', cursor: 'pointer' }} onClick={() => setShowWrapped(true)}>
                <div style={{ background: 'linear-gradient(to right, #ff416c, #ff4b2b)', borderRadius: '4px', padding: '4px 8px', color: 'white', fontWeight: 'bold', fontSize: '12px' }}>
                    2025 Wrapped <span style={{marginInlineStart: '2px'}}>🎁</span>
                </div>
            </div> */}

            {/* Same entitlement the overlay's own endpoints check (usageInterceptor DASHBOARD_INSIGHTS). */}
            <AskOverlayButton />

            {dashboardInsightsGranted && isEndpointSecurityCategory() && (
                <Popover
                    active={insightsPopoverActive}
                    onClose={handleCloseInsightsPopover}
                    preferredAlignment="right"
                    activator={
                        <Button id="insights-btn" plain monochrome onClick={handleToggleInsightsPopover} accessibilityLabel="Insights">
                            <Icon source={MagicMinor} />
                        </Button>
                    }
                >
                    {topInsightsMarkup}
                </Popover>
            )}

            <Button id="beamer-btn" plain monochrome onClick={handleBeamerClick}>
                <span className={getColorForIcon()}>
                    <Icon source={NotificationMajor} />
                </span>
            </Button>
            <TopBar.Menu
                activatorContent={
                    <span style={{ cursor: 'pointer' }} onClick={() => navigate("/dashboard/settings/about")}>
                        <Icon source={SettingsMajor} />
                    </span>
                }
            />
        </HorizontalStack>
    );

    const topBarMarkup = (
        <div className='topbar'>
            {showWrapped && <Wrapped2025 onClose={() => setShowWrapped(false)} />}
            {showRewind && <Suspense fallback={<RewindLoading />}><RewindOverlay category={dropdownInitial} allowedCategories={DASHBOARD_CATEGORY_ORDER.filter(c => !disabledDashboardCategories.includes(c) && !hiddenDashboardCategories.includes(c))} onClose={() => setShowRewind(false)} /></Suspense>}
            <TopBar
                showNavigationToggle
                userMenu={userMenuMarkup}
                contextControl={
                    <Box paddingInlineStart={3} paddingInlineEnd={3}>
                        <HorizontalStack gap={4} wrap={false}>
                            {isRewindSeason() ? (
                                <div style={{ cursor: 'pointer' }} onClick={() => setShowRewind(true)} onKeyDown={(e) => (e.key === 'Enter' || e.key === ' ') && (e.preventDefault(), setShowRewind(true))}
                                    className='logo akto-rewind-logo' role='button' tabIndex={0} aria-label={`Play your ${REWIND_YEAR} Rewind`}>
                                    <img src={logoSrc} alt="Akto Logo" style={{ maxWidth: '78px' }} />
                                    <span className='akto-rewind-tag' aria-hidden='true'><span className='akto-rewind-play' />{REWIND_YEAR} Rewind</span>
                                    <span className='akto-rewind-tip' aria-hidden='true'>Watch your {REWIND_YEAR} with Akto</span>
                                </div>
                            ) : (
                                <div style={{ cursor: 'pointer' }} onClick={() => window.location.href = "/dashboard/observe/inventory"} className='logo'>
                                    <img src={logoSrc} alt="Akto Logo" style={{ maxWidth: '78px' }} />
                                </div>
                            )}

                            <Box minWidth='170px'>
                                <Dropdown
                                    id="dashboard-category-dropdown"
                                    menuItems={[
                                        {
                                            value: "API Security",
                                            label: "API Security",
                                            id: "api-security",
                                            helpText: "Discover and Secure Your APIs"
                                        },
                                        {
                                            value: "Agentic Security",
                                            label: "Akto ARGUS",
                                            id: "agentic-security",
                                            helpText: "Agentic AI Security for Homegrown AI"
                                        },
                                        {
                                            value: "Endpoint Security",
                                            label: "Akto ATLAS",
                                            id: "endpoint-security",
                                            helpText: "Agentic AI Security for Employee Endpoints"
                                        },
                                        {
                                            value: "DAST",
                                            label: "DAST",
                                            id: "dast",
                                            helpText: "Scan Your Apps for Vulnerabilities"
                                        },
                                    ].filter(item => !hiddenDashboardCategories.includes(item.value))}
                                    initial={dropdownInitial}
                                    selected={(val) => handleDashboardChange(val)}
                                    disabledOptions={disabledDashboardCategories}
                                />
                            </Box>
                        </HorizontalStack>
                    </Box>
                }
                searchField={searchFieldMarkup}
                searchResultsVisible={searchValue.length > 0}
                searchResults={searchResultsMarkup}
                onSearchResultsDismiss={() => handleSearchChange('')}
                secondaryMenu={secondaryMenuMarkup}
            />
            <Modal
                open={showCreateAccount}
                onClose={() => setShowCreateAccount(false)}
                title="Create new account"
                primaryAction={{
                    content: 'Create',
                    onAction: createNewAccount,
                }}
            >
                <Modal.Section>

                    <TextField
                        id="create-account-name"
                        label="Name"
                        helpText="Enter name for new account"
                        value={newAccount}
                        onChange={(input) => setNewAccount(input)}
                        autoComplete="off"
                        maxLength="24"

                        autoFocus
                    />


                </Modal.Section>
            </Modal>
        </div>
    );

    return (
        topBarMarkup
    );
}