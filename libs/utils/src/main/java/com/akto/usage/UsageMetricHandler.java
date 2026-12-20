package com.akto.usage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.bson.conversions.Bson;
import org.json.JSONObject;

import com.akto.billing.UsageMetricUtils;
import com.akto.dao.AccountSettingsDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.dao.usage.UsageMetricInfoDao;
import com.akto.dao.usage.UsageMetricsDao;
import com.akto.dto.AccountSettings;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.dto.usage.MetricTypes;
import com.akto.dto.usage.UsageMetric;
import com.akto.dto.usage.UsageMetricInfo;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.DashboardMode;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndReplaceOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Updates;

public class UsageMetricHandler {

    private static final LoggerMaker loggerMaker = new LoggerMaker(UsageMetricHandler.class, LogDb.DASHBOARD);

    private static void updateOrgMeteredUsage(Organization organization) {

        Set<Integer> accounts = organization.getAccounts();
        HashMap<String, FeatureAccess> featureWiseAllowed = organization.getFeatureWiseAllowed();
        featureWiseAllowed = updateFeatureMapWithLocalUsageMetrics(featureWiseAllowed, accounts);
        organization.setFeatureWiseAllowed(featureWiseAllowed);

        OrganizationsDao.instance.updateOne(
                Filters.eq(Organization.ID, organization.getId()),
                Updates.set(Organization.FEATURE_WISE_ALLOWED, organization.getFeatureWiseAllowed()));
    }

    public static FeatureAccess calcAndFetchFeatureAccessUsingDeltaUsage(MetricTypes metricType, int accountId, int deltaUsage) {
        return calcAndFetchFeatureAccessUsingDeltaUsage(metricType, accountId, deltaUsage,
                Filters.in(Organization.ACCOUNTS, accountId));
    }

    public static FeatureAccess calcAndFetchFeatureAccessUsingDeltaUsage(MetricTypes metricType, int accountId,
            int deltaUsage, Bson organizationQuery) {
        FeatureAccess featureAccess = FeatureAccess.fullAccess;

        try {
            AccountSettings accountSettings = AccountSettingsDao.instance.findOne(
                    AccountSettingsDao.generateFilter());

            // Get organization to which account belongs to
            Organization organization = OrganizationsDao.instance.findOne(organizationQuery);

            if (organization == null) {
                throw new Exception("Organization not found for account: " + accountId);
            }

            featureAccess = UsageMetricUtils.getFeatureAccess(organization, metricType);
            int usageBefore = featureAccess.getUsage();
            int usageAfter = Math.max(usageBefore + deltaUsage, 0);
            featureAccess.setUsage(usageAfter);
            if (!featureAccess.checkBooleanOrUnlimited() &&
                    featureAccess.getUsage() >= featureAccess.getUsageLimit()) {
                if (featureAccess.getOverageFirstDetected() == -1) {
                    int now = Context.now();
                    String logMessage = String.format("Overage detected for %s at %s", metricType, now);
                    loggerMaker.infoAndAddToDb(logMessage);
                    featureAccess.setOverageFirstDetected(now);
                    raiseMixpanelEvent(organization, accountId,
                            featureAccess.getUsage() - featureAccess.getUsageLimit(), featureAccess.getUsageLimit());
                    sendToSlack(organization, accountId, featureAccess.getUsage(),
                            featureAccess.getUsageLimit(), metricType.toString());
                }
            } else {
                featureAccess.setOverageFirstDetected(-1);
            }
            organization.getFeatureWiseAllowed().put(metricType.name(), featureAccess);
            
            String organizationId = organization.getId();
            String dashboardVersion = accountSettings.getDashboardVersion();            
            UsageMetric usageMetric = createUsageMetric(organizationId, accountId, metricType, dashboardVersion);
            usageMetric.setRecordedAt(Context.now());
            usageMetric.setUsage(usageAfter);
            usageMetric.setAktoSaveEpoch(Context.now());

            usageMetric = UsageMetricsDao.instance.getMCollection().findOneAndReplace(
                    Filters.and(
                            UsageMetricsDao.generateFilter(organizationId, accountId, metricType),
                            Filters.eq(UsageMetric.SYNCED_WITH_AKTO, false),
                            Filters.eq(UsageMetric.SYNC_EPOCH, usageMetric.getSyncEpoch())),
                    usageMetric, new FindOneAndReplaceOptions().upsert(true)
                            .returnDocument(ReturnDocument.AFTER));

            OrganizationsDao.instance.updateOne(
                    Filters.eq(Organization.ID, organization.getId()),
                    Updates.set(Organization.FEATURE_WISE_ALLOWED, organization.getFeatureWiseAllowed()));                

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error while calculating usage limit " + e.toString(), LogDb.DASHBOARD);
        }

        return featureAccess;
    }

    public static UsageMetric createUsageMetric(String organizationId, int accountId, MetricTypes metricType, String dashboardVersion){
        UsageMetricInfo usageMetricInfo = UsageMetricInfoDao.instance.findOne(
                UsageMetricsDao.generateFilter(organizationId, accountId, metricType));

        if (usageMetricInfo == null) {
            usageMetricInfo = new UsageMetricInfo(organizationId, accountId, metricType);
            UsageMetricInfoDao.instance.insertOne(usageMetricInfo);
        }

        int syncEpoch = usageMetricInfo.getSyncEpoch();
        int measureEpoch = usageMetricInfo.getMeasureEpoch();

        // Reset measureEpoch every month
        if (Context.now() - measureEpoch > UsageMetricInfo.MEASURE_PERIOD) {
            if (syncEpoch > Context.now() - 86400) {
                measureEpoch = Context.now();

                UsageMetricInfoDao.instance.updateOne(
                        UsageMetricsDao.generateFilter(organizationId, accountId, metricType),
                        Updates.set(UsageMetricInfo.MEASURE_EPOCH, measureEpoch));
            }
        }

        String dashboardMode = DashboardMode.getDashboardMode().toString();

        UsageMetric usageMetric = new UsageMetric(
                organizationId, accountId, metricType, syncEpoch, measureEpoch,
                dashboardMode, dashboardVersion);

        return usageMetric;
    }

    /**
     * Records each metric on its own, so one metric that cannot be measured (a failed query, a
     * metric that is not measured) does not stop the others. A failed metric writes no usage
     * document, so it is never reported as 0.
     *
     * @return the metrics that failed, in order; empty when all were recorded
     */
    static List<MetricTypes> recordEachMetric(List<MetricTypes> metricTypes, Consumer<MetricTypes> recorder, int accountId) {
        List<MetricTypes> failed = new ArrayList<>();
        for (MetricTypes metricType : metricTypes) {
            long startMs = System.currentTimeMillis();
            try {
                recorder.accept(metricType);
            } catch (Exception e) {
                failed.add(metricType);
                loggerMaker.errorAndAddToDb(e, String.format("Usage metric %s not recorded for account %d after %dms. Error: %s",
                        metricType, accountId, System.currentTimeMillis() - startMs, e.getMessage()), LogDb.DASHBOARD);
            }
        }

        String summary = String.format("Usage recorded for account %d: measured=%d failed=%d%s",
                accountId, metricTypes.size() - failed.size(), failed.size(), failed.isEmpty() ? "" : " " + failed);
        if (failed.isEmpty()) {
            loggerMaker.info(summary);
        } else {
            loggerMaker.errorAndAddToDb(summary, LogDb.DASHBOARD);
        }
        return failed;
    }

    /**
     * @return the ACTIVE_ENDPOINTS usage metric recorded in this run, or null when it was not
     *         recorded (settings or organization missing, or the metric failed). Callers must not
     *         treat null as 0.
     */
    public static UsageMetric calcAndSyncAccountUsage(int accountId) {
        return calcAndSyncAccountUsage(accountId, false, Filters.in(Organization.ACCOUNTS, accountId));
    }

    public static UsageMetric calcAndSyncScheduledUsage(int accountId, Bson organizationQuery) {
        return calcAndSyncAccountUsage(accountId, true, organizationQuery);
    }

    static void recordScheduledMetrics(List<MetricTypes> types, Consumer<MetricTypes> recorder,
                                       int accountId, Runnable refreshTotals) {
        List<MetricTypes> failed = recordEachMetric(types, recorder, accountId);
        if (failed.size() < types.size()) {
            refreshTotals.run();
        }
    }

    private static UsageMetric calcAndSyncAccountUsage(int accountId, boolean scheduled, Bson organizationQuery) {
        UsageMetric[] apiEndpointsUsageMetric = new UsageMetric[1];
        try {
            AccountSettings accountSettings = AccountSettingsDao.instance.findOne(
                    AccountSettingsDao.generateFilter(), Projections.include(AccountSettings.DASHBOARD_VERSION));

            if (accountSettings == null) {
                loggerMaker.errorAndAddToDb("AccountSettings not found for account: " + accountId, LogDb.DASHBOARD);
                return null;
            }
            
            Organization organization = OrganizationsDao.instance.findOne(organizationQuery);

            if (organization == null) {
                loggerMaker.errorAndAddToDb("Organization not found for account: " + accountId, LogDb.DASHBOARD);
                return null;
            }

            loggerMaker.info("Measuring usage for account {}", accountId);

            String organizationId = organization.getId();
            String dashboardVersion = accountSettings.getDashboardVersion();

            Consumer<MetricTypes> record = metricType -> {
                UsageMetric usageMetric = createUsageMetric(organizationId, accountId, metricType, dashboardVersion);

                //calculate usage for metric
                UsageMetricCalculator.calculateUsageMetric(usageMetric);
                usageMetric.setAktoSaveEpoch(Context.now());

                UsageMetricsDao.instance.insertOne(usageMetric);
                UsageMetricUtils.syncUsageMetricWithAkto(usageMetric);
                if (scheduled) {
                    UsageMetricUtils.syncUsageMetricWithMixpanel(usageMetric, organization);
                } else {
                    UsageMetricUtils.syncUsageMetricWithMixpanel(usageMetric);
                    updateOrgMeteredUsage(organization);
                }
                if (MetricTypes.ACTIVE_ENDPOINTS.equals(metricType)) {
                    apiEndpointsUsageMetric[0] = usageMetric;
                }
            };
            if (scheduled) {
                // The aggregate already covers every metric. Publish totals once after all independent attempts.
                recordScheduledMetrics(MetricTypes.measured(), record, accountId, () -> updateOrgMeteredUsage(organization));
            } else {
                recordEachMetric(MetricTypes.measured(), record, accountId);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, String.format("Error while measuring usage for account %d. Error: %s", accountId, e.getMessage()), LogDb.DASHBOARD);
        }

        return apiEndpointsUsageMetric[0];
    }

    public static HashMap<String, FeatureAccess> updateFeatureMapWithLocalUsageMetrics(HashMap<String, FeatureAccess> featureWiseAllowed, Set<Integer> accounts){

        if (featureWiseAllowed == null) {
            featureWiseAllowed = new HashMap<>();
        }

        // since an org can have multiple accounts, we need to consolidate the usage.
        Map<String, FeatureAccess> consolidatedOrgUsage = UsageMetricsDao.instance.findLatestUsageMetricsForOrganization(accounts);

        for (Map.Entry<String, FeatureAccess> entry : featureWiseAllowed.entrySet()) {
            String featureLabel = entry.getKey();
            FeatureAccess featureAccess = entry.getValue();

            if (consolidatedOrgUsage.containsKey(featureLabel)) {
                FeatureAccess orgUsage = consolidatedOrgUsage.get(featureLabel);
                featureAccess.setUsage(orgUsage.getUsage());

                if(!featureAccess.checkBooleanOrUnlimited() && featureAccess.getUsage() >= featureAccess.getUsageLimit()) {
                    if(featureAccess.getOverageFirstDetected() == -1){
                        featureAccess.setOverageFirstDetected(orgUsage.getOverageFirstDetected());
                    }
                } else {
                    featureAccess.setOverageFirstDetected(-1);
                }
                featureWiseAllowed.put(featureLabel, featureAccess);
            }
        }
        return featureWiseAllowed;
    }

    private static void raiseMixpanelEvent(Organization organization, int accountId, int overage, int usageLimit) {
        try {
            String eventName = "OVERAGE_DETECTED";
            JSONObject props = new JSONObject();
            props.put("Overage", overage);
            props.put("Usage limit", usageLimit);
            String instanceType =  System.getenv("AKTO_INSTANCE_TYPE");
            if (instanceType == null || instanceType.isEmpty()){
                instanceType = "DASHBOARD";
            }
            props.put("Source", instanceType);

            UsageMetricUtils.raiseUsageMixpanelEvent(organization, accountId, eventName, props);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in raising mixpanel event");
        }
    }

    private static void sendToSlack(Organization organization, int accountId, int usage, int usageLimit,
            String feature) {
        if (organization == null) {
            return;
        }
        String txt = String.format("Overage found for feature: %s, Org: %s %s acc: %s limit: %s usage: %s.",
                feature, organization.getId(), organization.getAdminEmail(), accountId, usageLimit, usage);
        UsageMetricUtils.sendToUsageSlack(txt);
    }
}
