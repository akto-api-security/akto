import { useReducer, useState, useEffect } from "react";
import { useSearchParams } from "react-router-dom";
import DateRangeFilter from "../../components/layouts/DateRangeFilter";
import PageWithMultipleCards from "../../components/layouts/PageWithMultipleCards";
import TitleWithInfo from "../../components/shared/TitleWithInfo";
import values from "@/util/values";
import { produce } from "immer";
import func from "@/util/func";
import ThreatActorTable from "./components/ThreatActorsTable";
import { ActorDetails } from "./components/ActorDetails";
import ThreatWorldMap from "./components/ThreatWorldMap";
// import ThreatApiSubcategoryCount from "./components/ThreatApiSubcategoryCount";

import { HorizontalGrid, VerticalStack, Button } from "@shopify/polaris";
import { ThreatSummary } from "./components/ThreatSummary";
import ThreatActivityTimeline from "./components/ThreatActivityTimeline";
import React from "react";
import { getDashboardCategory, mapLabel, getReportCategoryShortName, shortNameToCategory, isAgenticSecurityCategory, isEndpointSecurityCategory } from "../../../main/labelHelper";
import PersistStore from "../../../main/PersistStore";
import useThreatReportDownload from "../../hooks/useThreatReportDownload";
import { usePermissions } from "@/util/permissions";
import AllowedAction from "../../components/shared/AllowedAction";

// Opened in a fresh tab (e.g. "View All"), so apply ?category= before first render, same as ThreatReport.jsx.
const categoryOverride = shortNameToCategory[getReportCategoryShortName()]
if (categoryOverride) {
  PersistStore.getState().setDashboardCategory(categoryOverride)
}

const ChartComponent = ({ onSubCategoryClick, currDateRange }) => {
    const startTimestamp = parseInt(currDateRange.period.since.getTime()/1000);
    const endTimestamp = parseInt(currDateRange.period.until.getTime()/1000);
    // Argus and Atlas show the actor world map on the guardrails Overview page instead.
    const showWorldMap = !isAgenticSecurityCategory() && !isEndpointSecurityCategory();
    const timeline = (
        <ThreatActivityTimeline
            onSubCategoryClick={onSubCategoryClick}
            startTimestamp={startTimestamp}
            endTimestamp={endTimestamp}
        />
    );
    return (
        <VerticalStack gap={4} columns={2}>
            {showWorldMap ? (
                <HorizontalGrid gap={4} columns={2}>
                    {timeline}
                    <ThreatWorldMap
                        startTimestamp={startTimestamp}
                        endTimestamp={endTimestamp}
                        style={{
                            width: "100%",
                            marginRight: "auto",
                        }}
                        key={"threat-actor-world-map"}
                    />
                </HorizontalGrid>
            ) : timeline}
        </VerticalStack>
    );
};

const MemoizedChartComponent = React.memo(ChartComponent);

function ThreatActorPage() {
  const { canCall } = usePermissions();
  const [actorDetails, setActorDetails] = useState(null);
  const [showActorDetails, setShowActorDetails] = useState(false);
  const [actorsRefreshCount, setActorsRefreshCount] = useState(0);
  const onActorStatusChange = () => setActorsRefreshCount(count => count + 1);

  const [searchParams, setSearchParams] = useSearchParams();
  const getInitialDateRange = () => {
    const rangeAlias = searchParams.get('range');
    if (rangeAlias) {
      const preset = values.ranges.find((r) => r.alias === rangeAlias);
      if (preset) return preset;
    }
    const sinceParam = searchParams.get('since');
    const untilParam = searchParams.get('until');
    if (sinceParam != null && untilParam != null) {
      const sinceTs = parseInt(sinceParam, 10);
      const untilTs = parseInt(untilParam, 10);
      if (!Number.isNaN(sinceTs) && !Number.isNaN(untilTs)) {
        const sinceDate = new Date(sinceTs * 1000);
        const untilDate = new Date(untilTs * 1000);
        const title = sinceDate.toLocaleDateString('en-US', { month: 'short', day: '2-digit', year: 'numeric' }) + " - " + untilDate.toLocaleDateString('en-US', { month: 'short', day: '2-digit', year: 'numeric' });
        return { alias: "custom", title, period: { since: sinceDate, until: untilDate } };
      }
    }
    const specialAccounts = [1776384040, 1776625569, 1776626846];
    return specialAccounts.includes(Number(window.ACTIVE_ACCOUNT)) ? values.ranges[4] : func.getDefaultDateRange(values.ranges[2]);
  };
  const initialDateRange = getInitialDateRange();
  const [currDateRange, dispatchCurrDateRange] = useReducer(
    produce((draft, action) => func.dateRangeReducer(draft, action)),
    initialDateRange
  );

  const startTimestamp = parseInt(currDateRange.period.since.getTime()/1000);
  const endTimestamp = parseInt(currDateRange.period.until.getTime()/1000);

  const { downloadThreatReport } = useThreatReportDownload({
    startTimestamp,
    endTimestamp
  })

  useEffect(() => {
  }, []);

  const onSubCategoryClick = (subCategory) => {
    console.log({ subCategory });
  }

  const onRowClick = (data) => {
    setActorDetails(data);
    setShowActorDetails(true);
  }

  const components = [
    <ThreatSummary startTimestamp={parseInt(currDateRange.period.since.getTime()/1000)} endTimestamp={parseInt(currDateRange.period.until.getTime()/1000)} />,
    <MemoizedChartComponent
    key={"threat-actor-chart-component"}
      onSubCategoryClick={onSubCategoryClick}
      currDateRange={currDateRange}
    />,
    <ThreatActorTable
      key={"threat-actor-data-table"}
      currDateRange={currDateRange}
      handleRowClick={onRowClick}
      refreshCount={actorsRefreshCount}
      onStatusChange={onActorStatusChange}
    />,
    ...(showActorDetails ? [<ActorDetails key={actorDetails?.id} actorDetails={actorDetails} setShowActorDetails={setShowActorDetails} onStatusChange={onActorStatusChange} />] : [])
  ];

  return (
    <PageWithMultipleCards
      title={<TitleWithInfo titleText={`${mapLabel("Threat", getDashboardCategory())} Actor`} />}
      isFirstPage={true}
      primaryAction={
        <DateRangeFilter
          initialDispatch={currDateRange}
          dispatch={(action) => {
            const { alias, period } = action.period;
            const params = new URLSearchParams(searchParams);
            params.delete("range");
            params.delete("since");
            params.delete("until");
            if (values.ranges.some(range => range.alias === alias)) {
              params.set("range", alias);
            } else {
              params.set("since", Math.floor(period.since.getTime() / 1000));
              params.set("until", Math.floor(period.until.getTime() / 1000));
            }
            setSearchParams(params, { replace: true });
            dispatchCurrDateRange(action);
          }}
        />
      }
      secondaryActions={
        <AllowedAction allowed={canCall('api/generateThreatReport')}>
          <Button primary onClick={downloadThreatReport}>
            Export Threat Report
          </Button>
        </AllowedAction>
      }
      components={components}
    />
  );
}

export default ThreatActorPage;