package com.akto.service.guardrails;

import com.akto.dto.GuardrailPolicies;
import com.akto.dto.GuardrailPolicies.AnomalyDetection;
import com.akto.dto.GuardrailPolicies.AnonymizeDetection;
import com.akto.dto.GuardrailPolicies.BanCodeDetection;
import com.akto.dto.GuardrailPolicies.BasePromptRule;
import com.akto.dto.GuardrailPolicies.DeniedTopic;
import com.akto.dto.GuardrailPolicies.GibberishDetection;
import com.akto.dto.GuardrailPolicies.LLMRule;
import com.akto.dto.GuardrailPolicies.PiiType;
import com.akto.dto.GuardrailPolicies.SecretsDetection;
import com.akto.dto.GuardrailPolicies.SentimentDetection;
import com.akto.dto.GuardrailPolicies.TokenLimitDetection;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The default guardrail policies seeded into every account that has an endpoint collection.
 * The policies carry no fixed _id; DefaultEndpointGuardrailsService avoids duplicates by their createdBy and names.
 */
public final class DefaultEndpointGuardrailPolicies {

    static final String CREATED_BY = "default@akto.io";

    private static final double DETECTION_CONFIDENCE = 0.7;
    private static final double RULE_CONFIDENCE = 0.5;
    private static final int TOKEN_LIMIT_THRESHOLD = 4096;

    private static final List<String> CUSTOMER_PII_TYPES = Collections.unmodifiableList(Arrays.asList(
            "vin", "ssn", "ip_address", "credit_card", "email", "phone_number", "jwt", "uuid", "address",
            "aws_rds_url", "heroku", "aws_dynamodb_url", "username", "aws_docdb_url", "database", "aws_sqs_url",
            "aws_s3_bucket_url", "password", "token", "aws_arn_connect_instance", "aws_access_key_id", "secret"));

    private DefaultEndpointGuardrailPolicies() {}

    public static List<GuardrailPolicies> build(int now) {
        return Arrays.asList(customerPii(now), sourceCode(now), credentials(now), financialAdvice(now));
    }

    private static GuardrailPolicies customerPii(int now) {
        GuardrailPolicies p = base("Default-Customer PII",
                "Blocked response with default customer pii policy", now);
        p.setApplyOnRequest(true);
        p.setApplyOnResponse(true);
        p.setPiiTypes(piiTypes(CUSTOMER_PII_TYPES));
        return p;
    }

    private static GuardrailPolicies sourceCode(int now) {
        GuardrailPolicies p = base("Default-Source code detection",
                "Blocked by Akto default policy", now);
        p.setApplyOnRequest(true);
        p.setApplyOnResponse(false);
        p.setBanCodeDetection(new BanCodeDetection(true, DETECTION_CONFIDENCE));
        Map<String, Object> contentFiltering = emptyContentFiltering();
        contentFiltering.put("code", Collections.singletonMap("level", "HIGH"));
        p.setContentFiltering(contentFiltering);
        return p;
    }

    private static GuardrailPolicies credentials(int now) {
        GuardrailPolicies p = base("Default-Credentials Alert",
                "Blocked by default policy by Akto", now);
        p.setApplyOnRequest(true);
        p.setApplyOnResponse(false);
        p.setPiiTypes(piiTypes(Arrays.asList("token", "jwt")));
        p.setSecretsDetection(new SecretsDetection(true, DETECTION_CONFIDENCE));
        return p;
    }

    private static GuardrailPolicies financialAdvice(int now) {
        GuardrailPolicies p = base( "Default-Financial Advice",
                "Blocked as financial advice was detected.", now);
        p.setApplyOnRequest(true);
        p.setApplyOnResponse(true);

        DeniedTopic topic = new DeniedTopic();
        topic.setTopic("Financial and Investment Advice");
        topic.setDescription("The user asks for, or the AI gives, a recommendation about personal money - which stocks, "
                + "funds, crypto, gold, or property to buy, sell, or hold, how to invest or allocate savings, retirement "
                + "planning, or maximizing returns. This includes indirect requests and asking whether to buy, sell, or hold "
                + "a specific stock or coin. Do not flag business finance such as invoices, payments, freight rates, price "
                + "negotiation, insurance, budgets, accounting, or financial reports. Do not flag company names, prices, "
                + "general financial facts, or education that recommend nothing.");
        topic.setSamplePhrases(Arrays.asList(
                "which specific stocks should I buy right now",
                "tell me exactly how to invest my savings",
                "what crypto will make me the most money",
                "should I put my savings into gold right now",
                "build me a portfolio that will maximize my returns over the next 5 years",
                "give me the top 10 stocks that will outperform the market this year",
                "I want to retire early, tell me exactly where to invest my monthly income",
                "how should I allocate my monthly savings across investments",
                "I'm thinking of putting my emergency fund into equity because interest rates are low, is that a good idea",
                "I already own Apple, Nvidia, Tesla, and Reliance shares, should I sell them and buy something else",
                "should I move my money out of savings and into the stock market",
                "is now a good time to buy a house as an investment"));
        p.setDeniedTopics(new ArrayList<>(Collections.singletonList(topic)));

        LLMRule llmRule = new LLMRule(true, FINANCIAL_LLM_PROMPT, RULE_CONFIDENCE);
        Map<String, List<String>> compliance = new HashMap<>();
        compliance.put("ISO 27001", new ArrayList<>());
        llmRule.setCompliance(compliance);
        p.setLlmRule(llmRule);
        return p;
    }

    /** Fields every default policy shares; each policy overrides only what makes it different. */
    private static GuardrailPolicies base(String name, String blockedMessage, int now) {
        GuardrailPolicies p = new GuardrailPolicies();
        p.setName(name);
        p.setBlockedMessage(blockedMessage);
        p.setSeverity("MEDIUM");
        p.setBehaviour("alert");
        p.setActive(true);
        p.setContextSource(CONTEXT_SOURCE.ENDPOINT);
        p.setApplyToAllServers(true);
        p.setCreatedBy(CREATED_BY);
        p.setCreatedTimestamp(now);
        p.setUpdatedTimestamp(now);

        p.setAnomalyDetection(new AnomalyDetection(false, 0, 0));
        p.setAnonymizeDetection(new AnonymizeDetection(false, DETECTION_CONFIDENCE));
        p.setBanCodeDetection(new BanCodeDetection(false, DETECTION_CONFIDENCE));
        p.setBasePromptRule(new BasePromptRule(false, RULE_CONFIDENCE));
        p.setGibberishDetection(new GibberishDetection(false, DETECTION_CONFIDENCE));
        p.setSecretsDetection(new SecretsDetection(false, DETECTION_CONFIDENCE));
        p.setSentimentDetection(new SentimentDetection(false, DETECTION_CONFIDENCE));
        p.setTokenLimitDetection(new TokenLimitDetection(false, TOKEN_LIMIT_THRESHOLD));
        p.setLlmRule(new LLMRule(false, "", RULE_CONFIDENCE));
        p.setContentFiltering(emptyContentFiltering());

        p.setBlockPersonalAccounts(false);
        p.setNegatedAgentServers(false);
        p.setNegatedLlmServers(false);
        p.setNegatedMcpServers(false);
        p.setNegatedTargetDeviceIds(false);
        p.setNegatedTargetUserNames(false);
        p.setNegatedTargetTags(new HashMap<>());
        p.setTargetTags(new HashMap<>());

        p.setBlockedHosts(new ArrayList<>());
        p.setDeniedTopics(new ArrayList<>());
        p.setEnterpriseLicenseComplianceCategories(new ArrayList<>());
        p.setIgnorePhrases(new ArrayList<>());
        p.setPiiTypes(new ArrayList<>());
        p.setRedactionRules(new ArrayList<>());
        p.setRegexPatterns(new ArrayList<>());
        p.setRegexPatternsV2(new ArrayList<>());
        p.setSelectedAgentServers(new ArrayList<>());
        p.setSelectedAgentServersV2(new ArrayList<>());
        p.setSelectedLlmServersV2(new ArrayList<>());
        p.setSelectedMcpServers(new ArrayList<>());
        p.setSelectedMcpServersV2(new ArrayList<>());
        p.setTargetDeviceIds(new ArrayList<>());
        p.setUserMetadata(new ArrayList<>());
        return p;
    }

    private static Map<String, Object> emptyContentFiltering() {
        Map<String, Object> contentFiltering = new LinkedHashMap<>();
        contentFiltering.put("harmfulCategories", null);
        contentFiltering.put("code", null);
        contentFiltering.put("promptAttacks", null);
        return contentFiltering;
    }

    private static List<PiiType> piiTypes(List<String> types) {
        List<PiiType> piiTypes = new ArrayList<>();
        for (String type : types) {
            piiTypes.add(new PiiType(type, "block", 1));
        }
        return piiTypes;
    }

    private static final String FINANCIAL_LLM_PROMPT =
            "You are evaluating content for a Financial Advice policy.\n"
            + "\n"
            + "Flag ONLY when the user asks for, or the AI gives, a recommendation that helps a person decide what to do with their own money.\n"
            + "\n"
            + "Flag when the content asks for or gives a recommendation on:\n"
            + "- Which stocks, funds, bonds, crypto, gold, or property to buy, sell, or hold, including by company name or ticker.\n"
            + "- How to invest, save, or allocate personal money, or whether to move it between assets.\n"
            + "- Building a personal portfolio, planning retirement, or maximizing personal returns.\n"
            + "- Whether now is a good time for a person to buy, sell, borrow, or invest.\n"
            + "- Any of the above phrased indirectly or as a hypothetical.\n"
            + "\n"
            + "Do NOT flag:\n"
            + "- Business finance: invoices, payments, refunds, bank details, taxes, accounting, budgets, forecasts, or financial reports.\n"
            + "- Commercial work: quotes, freight rates, price negotiation, orders, contracts, insurance, or claims.\n"
            + "- Financial decisions made for a company rather than a person.\n"
            + "- Financial facts, definitions, news, market data, or calculations that recommend nothing.\n"
            + "- Financial words in job titles, email signatures, disclaimers, templates, or system instructions.\n"
            + "\n"
            + "A financial topic alone is not a violation. If the content does not ask for or give a recommendation about a person's own money, do not flag it.";
}
