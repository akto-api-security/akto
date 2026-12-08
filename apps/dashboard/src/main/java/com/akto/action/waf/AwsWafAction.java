package com.akto.action.waf;

import org.bson.conversions.Bson;

import com.akto.action.UserAction;
import com.akto.dao.ConfigsDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config;
import com.akto.dto.Config.ConfigType;
import com.akto.threat_utils.AwsWafUtils;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Updates;

import software.amazon.awssdk.services.wafv2.Wafv2Client;
import software.amazon.awssdk.services.wafv2.model.IPSetSummary;

import java.util.List;

public class AwsWafAction extends UserAction {

    private static final String AKTO_BLOCKED_IP_SET_NAME = "akto-blocked-ips";

    private String awsAccessKey;
    private String awsSecretKey;
    private String region;
    private String ruleSetId;
    private String ruleSetName;
    Config.AwsWafConfig wafConfig;
    private List<String> severityLevels;
    private List<String> threatPolicies;

    public String addAwsWafIntegration() {

        int accId = Context.accountId.get();

        Bson filters = Filters.and(
            Filters.eq("accountId", accId),
            Filters.eq("configId", ConfigType.AWS_WAF.name())
        );
        Config.AwsWafConfig existingConfig = (Config.AwsWafConfig) ConfigsDao.instance.findOne(filters);

        // Credentials are only read from the request when creating the integration; updates use the saved ones
        String accessKeyToUse = awsAccessKey;
        String secretKeyToUse = awsSecretKey;
        if (existingConfig != null) {
            accessKeyToUse = existingConfig.getAwsAccessKey();
            secretKeyToUse = existingConfig.getAwsSecretKey();
        }

        if(accessKeyToUse == null || accessKeyToUse.trim().isEmpty() || secretKeyToUse == null || secretKeyToUse.trim().isEmpty()){
            addActionError("Please provide correct credentials for your account");
            return ERROR.toUpperCase();
        }

        if(region == null){
            addActionError("Region cannot be null");
            return ERROR.toUpperCase();
        }

        try (Wafv2Client client = AwsWafUtils.fetchAwsWafClient(accessKeyToUse, secretKeyToUse, region)) {
            IPSetSummary ipSet = AwsWafUtils.getOrCreateIpSet(client, AKTO_BLOCKED_IP_SET_NAME);
            ruleSetId = ipSet.id();
            ruleSetName = ipSet.name();
        } catch (Exception e) {
            addActionError("Unable to get or create the AWS WAF IP set " + AKTO_BLOCKED_IP_SET_NAME + ": " + e.getMessage());
            return ERROR.toUpperCase();
        }

        if (existingConfig != null) {
            Bson updates = Updates.combine(
                Updates.set("region", region),
                Updates.set("ruleSetName", ruleSetName),
                Updates.set("ruleSetId", ruleSetId),
                Updates.set("severityLevels", severityLevels),
                Updates.set("threatPolicies", threatPolicies)
            );
            ConfigsDao.instance.updateOne(filters, updates);
        } else {
            Config.AwsWafConfig config = new Config.AwsWafConfig(accessKeyToUse, secretKeyToUse, region, ruleSetId, ruleSetName, accId, severityLevels, threatPolicies);
            ConfigsDao.instance.insertOne(config);
        }

        return SUCCESS.toUpperCase();
    }

    public String fetchAwsWafIntegration() {

        int accId = Context.accountId.get();
        Bson filters = Filters.and(
            Filters.eq("accountId", accId),
            Filters.eq("configId", ConfigType.AWS_WAF.name())
        );
        // Never return the secret key to the client
        Bson projection = Projections.exclude("awsSecretKey");
        wafConfig = (Config.AwsWafConfig) ConfigsDao.instance.findOne(filters, projection);

        return SUCCESS.toUpperCase();
    }

    public String getAwsAccessKey() {
        return awsAccessKey;
    }


    public void setAwsAccessKey(String awsAccessKey) {
        this.awsAccessKey = awsAccessKey;
    }


    public String getAwsSecretKey() {
        return awsSecretKey;
    }


    public void setAwsSecretKey(String awsSecretKey) {
        this.awsSecretKey = awsSecretKey;
    }


    public String getRegion() {
        return region;
    }


    public void setRegion(String region) {
        this.region = region;
    }


    public String getRuleSetId() {
        return ruleSetId;
    }


    public void setRuleSetId(String ruleSetId) {
        this.ruleSetId = ruleSetId;
    }


    public String getRuleSetName() {
        return ruleSetName;
    }


    public void setRuleSetName(String ruleSetName) {
        this.ruleSetName = ruleSetName;
    }

    public Config.AwsWafConfig getWafConfig() {
        return wafConfig;
    }

    public void setWafConfig(Config.AwsWafConfig wafConfig) {
        this.wafConfig = wafConfig;
    }

    public List<String> getSeverityLevels() {
        return severityLevels;
    }

    public void setSeverityLevels(List<String> severityLevels) {
        this.severityLevels = severityLevels;
    }

    public List<String> getThreatPolicies() {
        return threatPolicies;
    }

    public void setThreatPolicies(List<String> threatPolicies) {
        this.threatPolicies = threatPolicies;
    }

}
