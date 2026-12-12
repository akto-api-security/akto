import React, { useEffect, useReducer, useRef, useState } from 'react';
import { VerticalStack, HorizontalGrid, Checkbox, TextField, HorizontalStack, Text } from '@shopify/polaris';
import Dropdown from "../../../components/layouts/Dropdown";
import SingleDate from "../../../components/layouts/SingleDate";
import func from "@/util/func"
import testingApi from "../../testing/api"
import DropdownSearch from '../../../components/shared/DropdownSearch';
import { getDashboardCategory, mapLabel } from '../../../../main/labelHelper';
import ScriptSelectDropdown from '../../testing/scripts/ScriptSelectDropdown';
import { SCRIPT_TYPES } from '../../testing/scripts/scriptTypes';

// value of the dropdown's default option (not empty: the dropdown matches values as patterns)
const DEFAULT_SMART_TESTING = "DEFAULT_SMART_TESTING"

const RunTestConfiguration = ({ testRun, setTestRun, runTypeOptions, hourlyTimes, testRunTimeOptions, testRolesArr, maxConcurrentRequestsOptions, maxAgentTokensOptions, isAgenticCategory, slackIntegrated, generateLabelForSlackIntegration,getLabel, timeFieldsDisabled, teamsTestingWebhookIntegrated, generateLabelForTeamsIntegration, miniTestingServiceNames, slackChannels, jiraProjectMap, linearTeamsMap, portIOIntegrated, wizIntegrated, generateLabelForJiraIntegration, scriptsState}) => {
    console.log("isAgenticCategory in config", isAgenticCategory)
    // smart agents for the Smart agent dropdown, loaded once smart testing is switched on
    const [smartAgentOptions, setSmartAgentOptions] = useState([{ label: "Default smart testing", value: DEFAULT_SMART_TESTING }])
    useEffect(() => {
        if (!testRun.runAutomatedTests || smartAgentOptions.length > 1) return
        testingApi.fetchSmartAgentProfiles().then((res) => {
            const agents = (res?.smartAgentProfiles || []).map(p => ({ label: p.name, value: p.hexId }))
            if (agents.length > 0) setSmartAgentOptions([{ label: "Default smart testing", value: DEFAULT_SMART_TESTING }, ...agents])
        }).catch(() => {})
    }, [testRun.runAutomatedTests])

    // Black-box: no tests to choose; smart testing decides what to test on each API (one smart test per API)
    const BLACK_BOX = "SMART_BLACK_BOX"
    const allTests = Object.values(testRun.tests || {}).flat()
    const blackBoxAvailable = allTests.some(test => test.value === BLACK_BOX)
    const blackBox = blackBoxAvailable && allTests.every(test => test.selected === (test.value === BLACK_BOX))
    const setBlackBox = (on) => setTestRun(prev => ({
        ...prev,
        tests: Object.fromEntries(Object.entries(prev.tests || {}).map(([category, tests]) => [category,
            tests.map(test => ({ ...test, selected: on ? test.value === BLACK_BOX : (test.value === BLACK_BOX ? false : test.selected) }))])),
    }))
    // a value saved for the run that isn't one of the options (e.g. set in the DB) is shown as its own option, in
    // order; it stays listed after picking another option, so it can be picked again
    const savedMaxConcurrentRequests = String(testRun.maxConcurrentRequests ?? -1)
    const unlistedConcurrency = useRef(new Set())
    if (!maxConcurrentRequestsOptions.some(option => option.value === savedMaxConcurrentRequests)) {
        unlistedConcurrency.current.add(savedMaxConcurrentRequests)
    }
    const concurrencyMenuItems = unlistedConcurrency.current.size === 0
        ? maxConcurrentRequestsOptions
        : [maxConcurrentRequestsOptions[0], ...[
            ...maxConcurrentRequestsOptions.slice(1),
            ...[...unlistedConcurrency.current].map(value => ({ label: value, value })),
        ].sort((a, b) => Number(a.value) - Number(b.value))]
    const reducer = (state, action) => {
        switch (action.type) {
          case "update":
            let scheduledEpoch =  func.getStartOfDayEpoch(new Date(action.obj['selectedDate']));
            let hourlyLabel = testRun.hourlyLabel;
            if(hourlyLabel !== "Now"){
                const val = hourlyTimes.filter((item) => item.label === hourlyLabel)[0].value;
                scheduledEpoch += parseInt(val) * 60 * 60;
            }
            const timeNow = new Date().getTime() / 1000;
            if(Math.abs(timeNow - scheduledEpoch) < 86400){
                scheduledEpoch = func.timeNow()
            }
            setTestRun(prev => ({
                ...prev,
                startTimestamp: scheduledEpoch
            }));
            return {...state, [action.key]: action.obj['selectedDate'] }
          default:
            return state;
        }
    };
    const initialState = { data: (testRun?.runTypeParentLabel === "RECURRING" ? new Date(testRun?.scheduleTimestamp * 1000) : new Date(testRun?.startTimestamp * 1000)) };
    const startDayToday = func.getStartOfTodayEpoch()
    const [state, dispatch] = useReducer(reducer, initialState);

    const allProjects = Object.keys(jiraProjectMap||{}).map((key) => {
        return {label:key, value: key}
    })

    const allIssuesType = Array.isArray(jiraProjectMap?.[testRun?.autoTicketingDetails?.projectId])
        ? jiraProjectMap[testRun.autoTicketingDetails.projectId].map((ele) => ({
            label: ele.issueType,
            value: ele.issueType
        }))
        : [];

    const linearTeams = Object.entries(linearTeamsMap || {}).map(([id, name]) => ({ label: name, value: id }))

    const ticketToolOptions = [
        ...(jiraProjectMap ? [{ label: 'Jira', value: 'JIRA' }] : []),
        ...(linearTeamsMap ? [{ label: 'Linear', value: 'LINEAR' }] : []),
        ...(portIOIntegrated ? [{ label: 'Linear via Port.io', value: 'PORT_IO' }] : []),
        ...(wizIntegrated ? [{ label: 'Wiz', value: 'WIZ' }] : [])
    ]

    const ticketSource = testRun?.autoTicketingDetails?.ticketSource || 'JIRA'
    const isLinearTicketing = ticketSource === 'LINEAR'
    // Port.io and Wiz need no project or team
    const needsNoProject = ticketSource === 'PORT_IO' || ticketSource === 'WIZ'

    function firstProjectAndIssueTypeFor(source) {
        if (source === 'LINEAR') {
            return { projectId: linearTeams[0]?.value || "", issueType: "" }
        }
        if (source === 'PORT_IO' || source === 'WIZ') {
            return { projectId: "", issueType: "" }
        }
        const firstProject = allProjects[0]?.value || "";
        const firstIssueType =
            Array.isArray(jiraProjectMap?.[firstProject]) &&
            jiraProjectMap[firstProject]?.[0]?.issueType
                ? jiraProjectMap[firstProject][0].issueType
                : "";
        return { projectId: firstProject, issueType: firstIssueType }
    }

    // DropdownSearch shows `value` as the field text and highlights `preSelected`, so single-selects need both
    const labelOf = (items, val) => items.find((item) => item.value === val)?.label ?? ""
    const selectedOf = (val) => (val ? [val] : [])

    const severitiesArr = func.getAktoSeverities()
    const allSeverity = severitiesArr.map((x) => {return{value: x, label: func.toSentenceCase(x), id: func.toSentenceCase(x)}})

    function changeTicketTool(source) {
        setTestRun((prev) => ({
            ...prev,
            autoTicketingDetails: {
                ...prev.autoTicketingDetails,
                ticketSource: source,
                ...firstProjectAndIssueTypeFor(source),
            },
        }));
    }

    function toggleCreateTicketCheckbox() {
        const defaultSource = jiraProjectMap ? 'JIRA' : (linearTeamsMap ? 'LINEAR' : (portIOIntegrated ? 'PORT_IO' : 'WIZ'));
        const { projectId, issueType } = firstProjectAndIssueTypeFor(defaultSource);

        const checkPrevToggle = !testRun?.autoTicketingDetails?.shouldCreateTickets;

        if (checkPrevToggle) {
            setTestRun((prev) => ({
                ...prev,
                autoTicketingDetails: {
                    ...prev.autoTicketingDetails,
                    shouldCreateTickets: true,
                    ticketSource: defaultSource,
                    projectId,
                    severities: ["CRITICAL", "HIGH"],
                    issueType,
                },
            }));
        } else {
            setTestRun((prev) => ({
                ...prev,
                autoTicketingDetails: {
                    ...prev.autoTicketingDetails,
                    shouldCreateTickets: false,
                    projectId: "",
                    severities: [],
                    issueType: "",
                },
            }));
        }
    }

    return (
        <VerticalStack gap={"4"}>
            <HorizontalGrid gap={"4"} columns={"3"}>
                <Dropdown
                    label="Run Type"
                    disabled={timeFieldsDisabled}
                    menuItems={runTypeOptions}
                    initial={testRun.runTypeLabel}
                    selected={(runType) => {
                        let recurringDaily = false;
                        let continuousTesting = false;
                        let recurringMonthly = false;
                        let recurringWeekly = false;

                        if (runType === 'Continuously') {
                            continuousTesting = true;
                        } else if (runType === 'Daily') {
                            recurringDaily = true;
                        } else if (runType === 'Weekly') {
                            recurringWeekly = true;
                        } else if (runType === 'Monthly') {
                            recurringMonthly = true;
                        }
                        setTestRun(prev => ({
                            ...prev,
                            recurringDaily,
                            continuousTesting,
                            runTypeLabel: runType,
                            recurringWeekly,
                            recurringMonthly
                        }));
                    }} />
                <div style={{ width: "100%" }}>
                    <SingleDate
                        dispatch={dispatch}
                        data={state.data}
                        dataKey="selectedDate"
                        preferredPosition="above"
                        disableDatesBefore={new Date(new Date().setDate(new Date().getDate() - 1))}
                        label="Select date"
                        allowRange={false}
                        readOnly={true}
                    />
                </div>
                <Dropdown
                    label="Select Time"
                    disabled={testRun.continuousTesting === true || timeFieldsDisabled}
                    menuItems={hourlyTimes.filter((item) => {
                        if(func.isSameDateAsToday(state.data)){
                            return  item.label === "Now" || func.timeNow() <= (startDayToday + parseInt(item.value) * 60 * 60)
                        }else{
                            return item.label !== "Now"
                        }
                    })}
                    initial={testRun.hourlyLabel}
                    selected={(hour) => {
                        let scheduledEpoch = new Date().getTime() / 1000;
                        if (hour !== "Now"){
                            let initialTime = func.getStartOfDayEpoch(state.data);
                            scheduledEpoch = initialTime + parseInt(hour) * 60 * 60;
                        }
                        const hourlyTime = getLabel(hourlyTimes, hour);
                        setTestRun(prev => ({
                            ...prev,
                            startTimestamp: scheduledEpoch,
                            hourlyLabel: hourlyTime ? hourlyTime.label : ""
                        }));
                    }} />
            </HorizontalGrid>
            <HorizontalGrid gap={"4"} columns={"3"}>
                <Dropdown
                    label={mapLabel("Test", getDashboardCategory()) + " run time"}
                    menuItems={testRunTimeOptions}
                    initial={testRun.testRunTimeLabel}
                    selected={(timeInSeconds) => {
                        let testRunTime;
                        if (timeInSeconds === "Till complete") testRunTime = -1;
                        else testRunTime = timeInSeconds;

                        const testRunTimeOption = getLabel(testRunTimeOptions, timeInSeconds);

                        setTestRun(prev => ({
                            ...prev,
                            testRunTime: testRunTime,
                            testRunTimeLabel: testRunTimeOption.label
                        }));
                    }} />
                    <DropdownSearch
                        optionsList={testRolesArr}
                        label={"Select " + mapLabel("Test", getDashboardCategory()) + " Role"}
                        placeholder="Select role"
                        value={labelOf(testRolesArr, testRun.testRoleId) || testRun.testRoleLabel}
                        preSelected={selectedOf(testRun.testRoleId)}
                        setSelected={(requests) => {
                            const testRoleOption = getLabel(testRolesArr, requests);

                            setTestRun(prev => ({
                                ...prev,
                                testRoleId: requests,
                                testRoleLabel: testRoleOption.label
                            }));
                        }} />
                    <Dropdown
                        menuItems={concurrencyMenuItems}
                        label="Max Concurrent Requests"
                        initial={getLabel(concurrencyMenuItems, savedMaxConcurrentRequests).label}
                        selected={(requests) => {
                            let maxConcurrentRequests;
                            if (requests === "Default") maxConcurrentRequests = -1;
                            else maxConcurrentRequests = requests;

                            const maxConcurrentRequestsOption = getLabel(concurrencyMenuItems, requests);

                            setTestRun(prev => ({
                                ...prev,
                                maxConcurrentRequests: maxConcurrentRequests,
                                maxConcurrentRequestsLabel: maxConcurrentRequestsOption.label
                            }));
                        }} />
            </HorizontalGrid>
            {scriptsState?.enabled && (scriptsState.failed ? (
                <Text as="p" color="subdued">Scripts could not be loaded, so this run will use the default scripts (default-test-pre / default-test-post) if they exist.</Text>
            ) : (
                <HorizontalGrid gap={"4"} columns={"3"}>
                    <ScriptSelectDropdown
                        type={SCRIPT_TYPES.PRE_REQUEST}
                        scripts={scriptsState.scripts}
                        value={testRun.preRequestScriptId}
                        onChange={(scriptId) => setTestRun(prev => ({ ...prev, preRequestScriptId: scriptId }))}
                    />
                    <ScriptSelectDropdown
                        type={SCRIPT_TYPES.POST_REQUEST}
                        scripts={scriptsState.scripts}
                        value={testRun.postRequestScriptId}
                        onChange={(scriptId) => setTestRun(prev => ({ ...prev, postRequestScriptId: scriptId }))}
                    />
                </HorizontalGrid>
            ))}
            {isAgenticCategory && (
                <HorizontalGrid gap={"4"} columns={"3"}>
                    <Dropdown
                        menuItems={maxAgentTokensOptions}
                        label="Max Agent Tokens"
                        initial={getLabel(maxAgentTokensOptions, (testRun.maxAgentTokens ?? -1).toString()).label}
                        selected={(val) => {
                            setTestRun(prev => ({
                                ...prev,
                                maxAgentTokens: parseInt(val)
                            }));
                        }} />
                </HorizontalGrid>
            )}
            {
                miniTestingServiceNames?.length > 0 ?
                <DropdownSearch
                    label="Select Testing Module(s)"
                    optionsList={miniTestingServiceNames}
                    placeholder="Select one or more testing modules"
                    setSelected={(selected) => {
                        setTestRun(prev => ({
                            ...prev,
                            miniTestingServiceNames: selected
                        }))
                    }}
                    allowMultiple={true}
                    showSelectAllMinOptions={1}
                    value={testRun?.miniTestingServiceNames?.length > 0 
                        ? `${testRun.miniTestingServiceNames.length} module(s) selected` 
                        : "Any module"}
                    preSelected={testRun?.miniTestingServiceNames || []}
                /> : <></>
            } 

            <HorizontalStack gap={4}>
            <Checkbox
                label={slackIntegrated ? "Send slack alert post test completion" : generateLabelForSlackIntegration()}
                checked={testRun.sendSlackAlert}
                onChange={() => setTestRun(prev => ({ ...prev, sendSlackAlert: !prev.sendSlackAlert }))}
                disabled={!slackIntegrated}
            />

            {
                slackChannels?.length > 0 ?  (
                    <Dropdown
                        label="Slack Channel"
                        menuItems={slackChannels}
                        initial={testRun?.slackChannel || slackChannels?.[0]?.value}
                        selected={(val) => {
                            setTestRun(prev => ({
                                ...prev,
                                slackChannel: val
                            }))
                        }}
                    />
                ) : <></>}
            </HorizontalStack>
            <Checkbox
                label={teamsTestingWebhookIntegrated ? "Send MS Teams alert post test completion" : generateLabelForTeamsIntegration()}
                checked={testRun.sendMsTeamsAlert}
                onChange={() => setTestRun(prev => ({ ...prev, sendMsTeamsAlert: !prev.sendMsTeamsAlert }))}
                disabled={!teamsTestingWebhookIntegrated}
            />
            <HorizontalStack gap={4}>
            <Checkbox
                    disabled={!jiraProjectMap && !linearTeamsMap && !portIOIntegrated && !wizIntegrated}
                    label={generateLabelForJiraIntegration()}
                    checked={testRun.autoTicketingDetails.shouldCreateTickets}
                    onChange={() => { toggleCreateTicketCheckbox()}}
                />
                {testRun.autoTicketingDetails.shouldCreateTickets &&
                    <>
                        {ticketToolOptions.length > 1 &&
                            <DropdownSearch
                                optionsList={ticketToolOptions}
                                setSelected={changeTicketTool}
                                placeholder={"Select Ticket Tool"}
                                value={labelOf(ticketToolOptions, ticketSource)}
                                preSelected={selectedOf(ticketSource)}
                            />
                        }
                        {needsNoProject ? null : isLinearTicketing ?
                            <DropdownSearch
                                key="linear-team"
                                optionsList={linearTeams}
                                setSelected={(val) => {
                                    setTestRun(prev => ({ ...prev, autoTicketingDetails: { ...prev.autoTicketingDetails, projectId: val } }))
                                }}
                                placeholder={"Select Team"}
                                value={labelOf(linearTeams, testRun.autoTicketingDetails.projectId)}
                                preSelected={selectedOf(testRun.autoTicketingDetails.projectId)}
                            />
                            :
                            <>
                                <DropdownSearch
                                    key="jira-project"
                                    optionsList={allProjects}
                                    setSelected={(val) => {
                                        setTestRun(prev => ({ ...prev, autoTicketingDetails: { ...prev.autoTicketingDetails, projectId: val } }))
                                    }}
                                    disabled={!testRun.autoTicketingDetails.shouldCreateTickets}
                                    placeholder={"Select Project"}
                                    value={labelOf(allProjects, testRun.autoTicketingDetails.projectId)}
                                    preSelected={selectedOf(testRun.autoTicketingDetails.projectId)}
                                />
                                <DropdownSearch
                                    key="jira-issue-type"
                                    disabled={!testRun.autoTicketingDetails.shouldCreateTickets}
                                    optionsList={allIssuesType}
                                    setSelected={(val) => { setTestRun(prev => ({ ...prev, autoTicketingDetails: { ...prev.autoTicketingDetails, issueType: val } })) }}
                                    placeholder={"Select Issue Type"}
                                    value={labelOf(allIssuesType, testRun.autoTicketingDetails.issueType)}
                                    preSelected={selectedOf(testRun.autoTicketingDetails.issueType)}
                                />
                            </>
                        }
                        <DropdownSearch
                            optionsList={allSeverity}
                            placeholder={"Select Severity"}
                            setSelected={(val) => {setTestRun(prev => ({ ...prev, autoTicketingDetails: { ...prev.autoTicketingDetails, severities: val } })) }}
                            allowMultiple={true}
                            value={(severitiesArr?.length === testRun?.autoTicketingDetails?.severities?.length)? "All items selected" : func.getSelectedItemsText(testRun?.autoTicketingDetails?.severities?.map((item) => func.toSentenceCase(item)))}
                            preSelected={testRun.autoTicketingDetails.severities}
                            showSelectedItemLabels={true}
                            searchDisable={true}
                            disabled={!testRun.autoTicketingDetails.shouldCreateTickets}
                        />
                    </>}


            </HorizontalStack>
            {/* only one tool is integrated, so there is no picker: say where the tickets go */}
            {testRun.autoTicketingDetails.shouldCreateTickets && ticketToolOptions.length === 1 && labelOf(ticketToolOptions, ticketSource) &&
                <Text as="span" color="subdued">
                    {"Tickets will be created in " + labelOf(ticketToolOptions, ticketSource)}
                </Text>
            }
            <HorizontalGrid columns={2}>
                <Checkbox
                    label={"Use different target for " + mapLabel("testing", getDashboardCategory())}
                    checked={testRun.hasOverriddenTestAppUrl}
                    onChange={() => {
                        setTestRun(prev => ({ ...prev, hasOverriddenTestAppUrl: !prev.hasOverriddenTestAppUrl, overriddenTestAppUrl: "" }))
                    }}
                />
                {testRun.hasOverriddenTestAppUrl &&
                    <div style={{ width: '400px' }}>
                        <TextField
                            placeholder="Override test app host"
                            value={testRun.overriddenTestAppUrl}
                            onChange={(overriddenTestAppUrl) => setTestRun(prev => ({ ...prev, overriddenTestAppUrl: overriddenTestAppUrl }))}
                        />
                    </div>
                }
            </HorizontalGrid>
            <Checkbox
                label="Mark issues as fixed if they don't show up again"
                checked={!testRun.doNotMarkIssuesAsFixed}
                onChange={() => setTestRun(prev => ({ ...prev, doNotMarkIssuesAsFixed: !prev.doNotMarkIssuesAsFixed }))}
            />
            { (window?.STIGG_FEATURE_WISE_ALLOWED?.AUTOMATED_AGENTIC_TEST_RUN?.isGranted === true || window?.USER_NAME?.indexOf("@akto.io") !== -1) && (
                <VerticalStack gap="2">
                    <Checkbox
                        label="Smart Automated Testing"
                        checked={testRun.runAutomatedTests}
                        onChange={(val) => setTestRun(prev => ({ ...prev, runAutomatedTests: val }))}
                    />
                    {testRun.runAutomatedTests && blackBoxAvailable &&
                        <Checkbox
                            label="Black-box: let smart testing decide what to test"
                            helpText="No tests to choose. On each API, smart testing reads the collection's APIs and docs, gets the request working, and tests every kind of vulnerability that fits it."
                            checked={blackBox}
                            onChange={setBlackBox}
                        />
                    }
                    {testRun.runAutomatedTests &&
                        <HorizontalGrid columns={2}>
                            <Dropdown
                                id="smart-agent-dropdown"
                                label="Smart agent"
                                menuItems={smartAgentOptions}
                                initial={testRun.smartAgentProfileId || DEFAULT_SMART_TESTING}
                                selected={(value) => setTestRun(prev => ({ ...prev, smartAgentProfileId: value === DEFAULT_SMART_TESTING ? "" : value }))}
                            />
                        </HorizontalGrid>
                    }
                    {testRun.runAutomatedTests &&
                        <TextField
                            label="Custom prompt for Smart Automated Testing (optional)"
                            multiline
                            placeholder="e.g. Focus on auth bypass and IDOR on admin endpoints"
                            value={testRun.automatedTestsCustomPrompt || ""}
                            onChange={(automatedTestsCustomPrompt) => setTestRun(prev => ({ ...prev, automatedTestsCustomPrompt: automatedTestsCustomPrompt }))}
                        />
                    }
                </VerticalStack>
            )}
            { (window?.STIGG_FEATURE_WISE_ALLOWED?.CLEAN_UP_TESTING_RESOURCES?.isGranted === true) && (
                <Checkbox
                    label="Clean up testing resources after test run"
                    checked={testRun.cleanUpTestingResources}
                    onChange={(val) => setTestRun(prev => ({ ...prev, cleanUpTestingResources: val }))}
                />
            )}
        </VerticalStack>
    );
};

export default RunTestConfiguration;