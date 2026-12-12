package com.akto.util;

import com.akto.dao.test_editor.TestConfigYamlParser;
import com.akto.dto.test_editor.TestConfig;
import com.akto.util.enums.GlobalEnums.TestCategory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One smart testing template per vulnerability class smart testing can prove. A black-box run is started by one
 * runner template, and each API's proved result is stored under the template of the class it proved, so the result
 * and its issue show that class's name, category, severity and remediation everywhere Akto shows tests. They are
 * ordinary active smart templates in Akto's own categories, like every other smart template; run on their own, each
 * tests only its class. Their YAML is generated from the fixed table below (never from model text) and is used only
 * when Akto's own parser reads it back with the same id, category, severity, name, filter and execution.
 */
public final class SmartFindingTemplates {

    public static final String PREFIX = "SMART_FINDING_";

    private SmartFindingTemplates() {}

    static final class Entry {
        final String name;
        final TestCategory category;
        final String severity;
        final String description;
        final String impact;
        final String remediation;
        final List<String> cwe;

        Entry(String name, TestCategory category, String severity, String description, String impact, String remediation, String... cwe) {
            this.name = name;
            this.category = category;
            this.severity = severity;
            this.description = description;
            this.impact = impact;
            this.remediation = remediation;
            this.cwe = Arrays.asList(cwe);
        }
    }

    // The service's closed taxonomy of vulnerability classes (core/findings.py) -> how each is shown in Akto.
    static final Map<String, Entry> CLASSES;
    static {
        Map<String, Entry> m = new LinkedHashMap<>();
        m.put("BOLA", new Entry("Broken object level authorization", TestCategory.BOLA, "HIGH",
                "A user can read or change another user's object through this API by using that object's id.",
                "Any user can read or change data that belongs to other users.",
                "Check on every request that the signed-in user may access the object the id names, using the server-side session, never an id or role sent by the client.",
                "CWE-639"));
        m.put("BFLA", new Entry("Broken function level authorization", TestCategory.BFLA, "HIGH",
                "A user with a lower role can use a function meant for a higher role through this API.",
                "Users can perform actions their role should not allow, such as administrative ones.",
                "Enforce role checks on the server for every function, deny by default, and do not rely on the client hiding functions.",
                "CWE-285"));
        m.put("NO_AUTH", new Entry("Missing authentication", TestCategory.NO_AUTH, "HIGH",
                "This API serves the request without any credential.",
                "Anyone who can reach the API can use it without signing in.",
                "Require a valid credential for this API and reject requests without one.",
                "CWE-306"));
        m.put("BROKEN_AUTHENTICATION", new Entry("Broken authentication", TestCategory.NO_AUTH, "HIGH",
                "The authentication of this API can be bypassed or forged.",
                "An attacker can act as another user or without a valid sign-in.",
                "Validate every credential on the server: its signature, expiry, issuer and the user it belongs to.",
                "CWE-287"));
        m.put("JWT_WEAK_SECRET", new Entry("JWT signed with a guessable secret", TestCategory.NO_AUTH, "HIGH",
                "This API accepts a token signed with a secret that can be guessed.",
                "An attacker who guesses the secret can sign tokens for any user.",
                "Sign tokens with a long random secret or an asymmetric key, rotate it, and keep it out of code.",
                "CWE-347"));
        m.put("JWT_NONE_ALG", new Entry("JWT accepted without a valid signature", TestCategory.NO_AUTH, "HIGH",
                "This API accepts a token whose algorithm is 'none' or whose signature was removed.",
                "An attacker can write any claims into a token, such as another user's id, and the API accepts them.",
                "Verify every token's signature with a fixed list of allowed algorithms and reject 'none' and unsigned tokens.",
                "CWE-347"));
        m.put("USER_ENUMERATION", new Entry("Account enumeration", TestCategory.NO_AUTH, "LOW",
                "Responses of this API show whether an account exists.",
                "An attacker can find valid accounts to target with password guessing or phishing.",
                "Return the same response, status and timing whether or not the account exists.",
                "CWE-204"));
        m.put("MASS_ASSIGNMENT", new Entry("Mass assignment", TestCategory.MA, "HIGH",
                "This API accepts a property the client should not set, and the change takes effect.",
                "Users can change fields such as their role, price or owner that only the server should set.",
                "Accept only an explicit list of client-settable properties for each operation and ignore or reject the rest.",
                "CWE-915"));
        m.put("PROPERTY_SILENTLY_ACCEPTED", new Entry("Unknown property accepted without an error", TestCategory.INPUT, "LOW",
                "This API accepts a property it does not define, or one the server manages, without an error.",
                "Clients get no signal that input was ignored, which hides mistakes and probing.",
                "Validate request bodies against the API's schema and reject unknown or read-only properties.",
                "CWE-20"));
        m.put("EXCESSIVE_DATA_EXPOSURE", new Entry("Sensitive data exposure", TestCategory.EDE, "MEDIUM",
                "A response of this API carries sensitive data the caller should not get.",
                "Callers receive data such as password hashes, secrets or other users' personal details.",
                "Return only the fields each caller needs, chosen on the server, and never secrets or credential hashes.",
                "CWE-213"));
        m.put("SQL_INJECTION", new Entry("SQL injection", TestCategory.INJ, "HIGH",
                "Input sent to this API reaches an SQL query.",
                "An attacker can read or change data in the database, and sometimes run commands on it.",
                "Use parameterized queries or a query builder for every value from the request; never build SQL from strings.",
                "CWE-89"));
        m.put("NOSQL_INJECTION", new Entry("NoSQL injection", TestCategory.INJ, "HIGH",
                "Input sent to this API reaches a NoSQL query.",
                "An attacker can change what the query matches, for example to read or update other users' records.",
                "Accept only values of the expected type and never pass request objects into queries as operators.",
                "CWE-943"));
        m.put("COMMAND_INJECTION", new Entry("Command injection", TestCategory.COMMAND_INJECTION, "HIGH",
                "Input sent to this API reaches a shell command.",
                "An attacker can run commands on the server.",
                "Do not pass request values to a shell; call programs with fixed arguments and validate every value.",
                "CWE-78"));
        m.put("SSTI", new Entry("Server-side template injection", TestCategory.SSTI, "HIGH",
                "Input sent to this API is evaluated by a server-side template engine.",
                "An attacker can run code on the server.",
                "Pass request values to templates only as data, never as template source.",
                "CWE-1336"));
        m.put("SSRF", new Entry("Server-side request forgery", TestCategory.SSRF, "HIGH",
                "This API makes the server fetch an address the caller chooses, or stores one past validation.",
                "An attacker can reach internal services or cloud metadata through the server.",
                "Allow only known destinations, resolve and check the address on the server, and block internal ranges.",
                "CWE-918"));
        m.put("PATH_TRAVERSAL", new Entry("Path traversal", TestCategory.LFI, "HIGH",
                "Input sent to this API reaches a file path on the server.",
                "An attacker can read files outside the intended folder.",
                "Map request values to files through an allow list, or normalize the path and check it stays inside the folder.",
                "CWE-22"));
        m.put("XXE", new Entry("XML external entity", TestCategory.INJ, "HIGH",
                "The XML parser of this API resolves external entities.",
                "An attacker can read server files or make the server send requests.",
                "Disable DTDs and external entities in the XML parser.",
                "CWE-611"));
        m.put("VERBOSE_ERROR", new Entry("Verbose error messages", TestCategory.VEM, "LOW",
                "Errors of this API reveal internal details such as stack traces, file paths or queries.",
                "Attackers learn the technology, code layout and queries behind the API, which helps other attacks.",
                "Return generic error messages to clients and keep details in server logs.",
                "CWE-209"));
        m.put("CORS_MISCONFIGURATION", new Entry("CORS misconfiguration", TestCategory.CORS, "LOW",
                "This API allows cross-origin requests with credentials from origins it should not trust.",
                "A malicious website can read this API's responses in a signed-in user's browser.",
                "Allow credentialed cross-origin requests only from an explicit list of trusted origins.",
                "CWE-942"));
        m.put("OPEN_REDIRECT", new Entry("Open redirect", TestCategory.SM, "LOW",
                "This API redirects to an address the caller chooses.",
                "Attackers can use the site's own links to send users to malicious pages.",
                "Redirect only to relative paths or an allow list of destinations.",
                "CWE-601"));
        m.put("RATE_LIMIT", new Entry("Missing rate limiting", TestCategory.RL, "MEDIUM",
                "This API accepts repeated attempts without a limit where one is needed.",
                "Attackers can guess passwords or codes, or abuse the operation at scale.",
                "Limit attempts per user, client and address, and slow down or lock after repeated failures.",
                "CWE-307"));
        m.put("BUSINESS_LOGIC", new Entry("Business logic flaw", TestCategory.INPUT, "MEDIUM",
                "A business rule of this API, such as a price, quantity, state or limit, can be broken.",
                "Users can get goods, credit or states the business rules should not allow.",
                "Enforce every business rule on the server, including ranges, ownership and allowed state changes.",
                "CWE-840"));
        m.put("GRAPHQL_MISCONFIGURATION", new Entry("GraphQL misconfiguration", TestCategory.SM, "LOW",
                "This GraphQL API allows introspection, batching or query depth it should not.",
                "Attackers can map the whole schema or send expensive queries.",
                "Disable introspection in production and limit query depth, cost and batching.",
                "CWE-200"));
        m.put("REDOS", new Entry("Regular expression denial of service", TestCategory.INPUT, "MEDIUM",
                "Input sent to this API makes a regular expression backtrack for a long time.",
                "A few requests can keep the server busy and slow it for everyone.",
                "Use regular expressions without nested repetition, or a linear-time engine, and limit input length.",
                "CWE-1333"));
        CLASSES = Collections.unmodifiableMap(m);
    }

    /** The display template id of a vulnerability class, or null if the class is not one this table knows. */
    public static String idFor(String vulnClass) {
        if (vulnClass == null) return null;
        String key = vulnClass.trim().toUpperCase();
        return CLASSES.containsKey(key) ? PREFIX + key : null;
    }

    // Akto's own smart testing templates whose name says exactly what a class's proof shows: a result of the class is
    // filed under it when the account has it. They are smart tests, so only smart testing retests (and can close) the
    // issue. Every other class has no existing template that names only what was proved, and uses its own above.
    static final Map<String, String> EXISTING;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("BOLA", "SMART_REPLACE_AUTH_TOKEN");  // "BOLA by changing auth token - Smart Testing": another identity's token reaches the object
        m.put("BFLA", "SMART_VERTICAL_PRIVILEGE_ESCALATION");  // "Vertical Privilege Escalation - Smart Testing"
        EXISTING = Collections.unmodifiableMap(m);
    }

    /** The templates a proved result of this class may be filed under, best first; empty for an unknown class. */
    public static List<String> candidates(String vulnClass) {
        String own = idFor(vulnClass);
        if (own == null) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        String existing = EXISTING.get(vulnClass.trim().toUpperCase());
        if (existing != null) out.add(existing);
        out.add(own);
        return out;
    }

    /**
     * The template (id and its Akto category) a proved result of this class is filed under: the first candidate the
     * account has. `categoryOfSaved` gives a saved template's category name, or null if the account does not have it.
     * Null when none is there: the result stays under the test that ran.
     */
    public static String[] resolve(String vulnClass, java.util.function.Function<String, String> categoryOfSaved) {
        for (String id : candidates(vulnClass)) {
            try {
                String category = categoryOfSaved.apply(id);
                if (category != null && !category.isEmpty()) return new String[]{id, category};
            } catch (Throwable t) {
                // this candidate cannot be read: try the next
            }
        }
        return null;
    }

    /** A saved template's category name from its YAML, or null if it does not parse. */
    public static String categoryOfContent(String content) {
        try {
            TestConfig config = content == null ? null : TestConfigYamlParser.parseTemplate(content);
            return config == null || config.getInfo() == null || config.getInfo().getCategory() == null
                    ? null : config.getInfo().getCategory().getName();
        } catch (Throwable t) {
            return null;
        }
    }

    public static List<String> ids() {
        List<String> ids = new ArrayList<>();
        for (String key : CLASSES.keySet()) ids.add(PREFIX + key);
        return ids;
    }

    /** The category name (Akto's test category) of a display template id, or null if the id is not one of them. */
    public static String categoryOf(String templateId) {
        if (templateId == null || !templateId.startsWith(PREFIX)) return null;
        Entry e = CLASSES.get(templateId.substring(PREFIX.length()));
        return e == null ? null : e.category.getName();
    }

    /** The YAML of a class's display template, or null if the class is unknown or the YAML does not read back. */
    public static String yaml(String vulnClass) {
        String id = idFor(vulnClass);
        if (id == null) return null;
        Entry e = CLASSES.get(vulnClass.trim().toUpperCase());
        String content = render(id, e);
        return content != null && parsesBack(content, id, e) ? content : null;
    }

    /** YAML written by a YAML library from plain maps and strings, so any text in a value stays text. */
    static String render(String id, Entry e) {
        Map<String, Object> category = new LinkedHashMap<>();
        category.put("name", e.category.getName());
        category.put("shortName", e.category.getShortName());
        category.put("displayName", e.category.getDisplayName());
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", e.name + " - Smart Testing");
        info.put("description", e.description);
        info.put("details", "Found by smart testing. The agents proved it against control requests and an independent review before reporting it; the attempts show the requests that prove it.");
        info.put("impact", e.impact);
        info.put("remediation", e.remediation);
        info.put("category", category);
        info.put("subCategory", id);
        info.put("severity", e.severity);
        info.put("tags", Collections.singletonList("Smart testing"));
        info.put("references", Collections.singletonList("https://owasp.org/API-Security/editions/2023/en/0x11-t10/"));
        info.put("cwe", e.cwe);
        info.put("agenticTestingAllowed", true);
        info.put("onlySmartTestingAllowed", true);
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("nature", "INTRUSIVE");
        attributes.put("plan", "PRO");
        attributes.put("duration", "SLOW");
        // every API: smart testing gets a failing request working itself, so no answer is ruled out here
        Map<String, Object> responseCode = new LinkedHashMap<>();
        responseCode.put("gte", 0);
        Map<String, Object> filters = new LinkedHashMap<>();
        filters.put("response_code", responseCode);
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("x-akto-smart-testing", id.substring(PREFIX.length()).toLowerCase());
        Map<String, Object> addHeader = new LinkedHashMap<>();
        addHeader.put("add_header", header);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("req", Collections.singletonList(addHeader));
        Map<String, Object> execute = new LinkedHashMap<>();
        execute.put("type", "single");
        execute.put("requests", Collections.singletonList(request));
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("id", id);
        template.put("info", info);
        template.put("attributes", attributes);
        template.put("api_selection_filters", filters);
        template.put("execute", execute);
        try {
            return new ObjectMapper(new YAMLFactory()).writeValueAsString(template);
        } catch (Exception ex) {
            return null;
        }
    }

    /** Akto's own parser reads the template back with the same id, category, severity and name. */
    static boolean parsesBack(String content, String id, Entry e) {
        try {
            TestConfig config = TestConfigYamlParser.parseTemplate(content);
            return config != null && id.equals(config.getId()) && config.getInfo() != null
                    && id.equals(config.getInfo().getSubCategory())
                    && config.getInfo().getCategory() != null
                    && e.category.getName().equals(config.getInfo().getCategory().getName())
                    && e.severity.equals(config.getInfo().getSeverity())
                    && config.getInfo().getName() != null && config.getInfo().getName().startsWith(e.name)
                    && Boolean.TRUE.equals(config.getInfo().getOnlySmartTestingAllowed())
                    && Boolean.TRUE.equals(config.getInfo().getAgenticTestingAllowed())
                    && config.getApiSelectionFilters() != null && config.getExecute() != null;
        } catch (Exception ex) {
            return false;
        }
    }
}
