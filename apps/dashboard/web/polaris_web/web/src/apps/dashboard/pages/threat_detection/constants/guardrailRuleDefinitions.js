/**
 * Per-rule overview and remediation content for guardrail events.
 *
 * Keyed by ruleViolated prefix (from mcp-endpoint-shield policy_validator.go / scanner_client.go).
 * Each entry has:
 *   - heading: display title
 *   - overview: what this guardrail protects against (shown in Overview tab)
 *   - remediation: what the developer/user should do to fix or avoid this (shown in Remediation tab)
 *
 * Usage:
 *   import { getGuardrailRuleInfo } from './guardrailRuleDefinitions';
 *   const info = getGuardrailRuleInfo(moreInfoData?.ruleViolated, moreInfoData?.templateId);
 *   // info.heading, info.overview (array of { heading, body, items? }), info.remediation (markdown)
 */

/**
 * Pull the skill name out of a skill rule_violated value.
 * Producer emits "skill:<skillName>"; the filterId form is
 * "malicious_skill_detected~<agent>~skill:<skillName>". Handles both.
 */
export function extractSkillName(ruleViolated) {
    if (!ruleViolated || typeof ruleViolated !== 'string') return null;
    const v = ruleViolated.trim();
    const marker = 'skill:';
    const idx = v.toLowerCase().lastIndexOf(marker);
    if (idx === -1) return null; // no "skill:<name>" - e.g. the bare "malicious_skill_detected" form
    const name = v.slice(idx + marker.length).trim();
    return name.length > 0 ? name : null;
}

/** Skill-specific remediation. Concrete, scoped to the offending skill - not generic advice. */
function buildSkillRemediation(skill) {
    return `## What to do about \`${skill}\`

### Right now
1. **Disable \`${skill}\`** - remove or quarantine the skill file from the agent/device so it cannot be loaded again. This block stopped this run; deleting the file stops the next one.
2. **Read why it fired** - open the Values tab and check the \`reason\` field. It tells you which pattern \`${skill}\` matched (remote-code download, credential exfiltration, or prompt injection) and what to clean up.
3. **Find where it came from** - check who added \`${skill}\` and from what source (a copied gist, an untrusted registry, a teammate). If the source is compromised, every skill from it is suspect.

### If \`${skill}\` could read secrets or run commands
- Treat the host as compromised. **Rotate every credential, API key and token reachable from that machine** - assume they were read.
- Review the agent's recent actions and outbound network calls for anything \`${skill}\` may have already triggered before it was blocked.

### Stop it recurring
- **Allowlist skills** for this agent/device so only reviewed skills load - reject anything not on the list.
- **Review skill contents before enabling**: reject \`curl|bash\`-style download-and-run, any read of credential/secret files combined with a network call, and any text instructing the agent to ignore its own rules.
- If \`${skill}\` is a known-good skill that was flagged by mistake, confirm its contents are clean, then add it to the allowlist so it is trusted explicitly rather than re-flagged each scan.`;
}

const GUARDRAIL_RULE_DEFINITIONS = [
    // ─── Malicious Skill Detection ─────────────────────────────────────────────
    // NOTE: rule_violated for skill events is "skill:<skillName>" (skillName is freeform).
    // This entry MUST stay first so the "skill:" prefix is matched before broad
    // substring prefixes below (e.g. a skill named "my-code-helper" would otherwise
    // hit the BanCode "code" prefix via the matcher's includes() check).
    {
        prefixes: ["skill:", "malicious_skill_detected", "MaliciousSkill", "malicious_skill", "SkillDetection"],
        heading: "Malicious Skill Detected",
        // The skill name comes from the rule_violated value ("skill:<skillName>"), so the
        // heading / overview / remediation are built per-event via customize(). See
        // extractSkillName() and getGuardrailRuleInfo() below.
        customize: (ruleViolated) => {
            const skill = extractSkillName(ruleViolated) || "the skill";
            const isNamed = skill !== "the skill";
            return {
                heading: isNamed ? `Malicious Skill Detected: ${skill}` : "Malicious Skill Detected",
                overview: [
                    {
                        heading: "What was flagged?",
                        body: `The skill **${skill}** was scanned and classified as malicious before the agent could use it. Skill detection only fires on three high-confidence attack patterns, so this is not a heuristic guess: (1) a download piped straight into a shell interpreter (\`curl ... | bash\`), (2) reading local credential/secret files **and** sending that data to an external URL, or (3) prompt injection - the skill explicitly telling the agent to ignore or override its own safety instructions. Open the Values tab and read the \`reason\` field to see exactly which one **${skill}** matched.`
                    },
                    {
                        heading: "Why it matters",
                        body: `Skills run with the agent's full privileges on the host that loaded them. If **${skill}** is left active it can execute remote code on that machine, exfiltrate API keys and secrets it can read, or quietly steer the agent off its guardrails - and because skills are shared across a device, the same file affects every agent and user on it.`
                    }
                ],
                remediation: buildSkillRemediation(skill)
            };
        }
    },

    // ─── Prompt Injection ──────────────────────────────────────────────────────
    {
        prefixes: ["PromptInjection", "prompt_injection"],
        capability: "promptAttacks",
        heading: "Prompt Injection Attack",
        overview: [
            {
                heading: "What is this?",
                body: "Prompt injection is an attack where a user crafts input that attempts to override, ignore, or manipulate the AI's system instructions. Common patterns include phrases like \"ignore previous instructions\", \"act as DAN\", or embedding hidden instructions inside seemingly normal text."
            },
            {
                heading: "Why is it dangerous?",
                body: "If successful, the attacker can redirect the AI to perform tasks it was never designed to do - leaking internal data, bypassing safety filters, or impersonating the system to other users."
            }
        ],
        remediation: `## What to do

### Immediate
- Review the blocked payload in the Values tab to understand the injection pattern used.
- If this is a repeated pattern from the same session, consider blocking the session.

### Structural fixes
1. **Isolate system prompt from user input** - use explicit delimiters (XML tags or structured JSON keys). Never concatenate user text directly into system instructions.
2. **Validate input before forwarding** - strip or escape control characters, special delimiters, and known injection keywords at the API entry point.
3. **Use a prompt template with typed slots** - keep system instructions in a fixed template; only fill safe, typed values from user input (e.g., a product name, not free-form text).
4. **Never reveal system prompt on request** - configure the model to refuse instructions asking it to repeat or summarize its system prompt.

### Detection hardening
- Increase the PromptInjection sensitivity level in the guardrail policy if attacks are getting through.
- Add semantic injection detection: scan for high-risk patterns ("ignore", "override", "system mode", "DAN") and score semantic similarity against known attack vectors.
`
    },

    // ─── Harmful Categories / Toxicity ─────────────────────────────────────────
    {
        prefixes: ["Toxicity", "HarmfulCategories", "harmful"],
        capability: "harmfulCategories",
        heading: "Harmful Content Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The payload contained content classified as harmful - including hate speech, insults, sexually explicit material, violent content, or general misconduct. The guardrail scans both user inputs (to prevent harmful instructions) and model outputs (to prevent harmful responses)."
            },
            {
                heading: "Why is it dangerous?",
                body: "Harmful content can damage brand reputation, violate platform terms of service, expose the company to legal liability, and harm end users - especially in consumer-facing applications."
            }
        ],
        remediation: `## What to do

### Immediate
- Review which category fired (hate, insults, sexual, violence, or misconduct) to understand the nature of the content.
- If this is a user-generated input, check whether the user account shows a pattern of abuse.

### Structural fixes
1. **Tune category thresholds** - in the guardrail policy, adjust per-category sensitivity (LOW / MEDIUM / HIGH). Raise thresholds for categories that are over-triggering on legitimate content.
2. **Apply on both request and response** - ensure the policy is configured to scan both directions. Harmful inputs should not reach the model; harmful model outputs should not reach users.
3. **Add a content moderation layer upstream** - for user-generated content platforms, run a lightweight moderation check before the guardrail to catch obvious abuse early.
4. **Log and escalate repeat offenders** - track user IDs or session IDs that repeatedly trigger harmful content blocks and apply progressive restrictions.
`
    },

    // ─── Enterprise License Compliance ─────────────────────────────────────────
    {
        prefixes: ["EnterpriseLicenseCompliance", "enterprise_license_compliance"],
        capability: "enterpriseLicenseCompliance",
        heading: "Enterprise License Compliance Violation",
        overview: [
            {
                heading: "What is this?",
                body: "This request matched a category that is restricted under enterprise AI service agreements and acceptable use policies. Examples include CSAM, malicious code generation, assistance related to weapons of mass destruction, violent extremism, hate speech, human trafficking, and non-consensual surveillance. These restrictions are defined by the AI provider and are not configurable organisation-level filters."
            },
            {
                heading: "Why does it matter?",
                body: "Enterprise AI providers require these categories to be blocked as part of their service terms. Requests in these areas may lead to provider enforcement actions, create legal or regulatory obligations, and increase organisational risk. Unlike custom policies, these safeguards cannot be overridden."
            }
        ],
        remediation: `## What to do

### Immediate steps
- Review the blocked request and understand the context in which it occurred.
- Identify the user or workflow involved and determine whether the request was intentional or accidental.
- If the activity appears suspicious or inappropriate, involve the relevant security, compliance, or legal teams based on your internal processes.
- If the request was made without awareness of the restriction, explain the limitation to the user and guide them toward approved alternatives where appropriate.

### Longer-term actions
1. **Educate users** - help users understand which categories are restricted under the enterprise license and why these safeguards exist.
2. **Review access controls** - consider whether additional permissions or role-based restrictions are appropriate for higher-risk use cases.
3. **Keep these protections enabled** - these checks reflect enterprise license requirements from the AI provider and are not intended to be disabled or customised.
4. **Maintain audit records** - retain relevant event details to support internal reviews, investigations, and compliance processes where required.
`
    },

    // ─── Denied Topics / BanTopics ─────────────────────────────────────────────
    {
        prefixes: ["BanTopics", "deniedTopics", "denied_topic"],
        heading: "Denied Topic Accessed",
        overview: [
            {
                heading: "What is this?",
                body: "The request touched a topic that has been explicitly configured as off-limits in this guardrail policy. Denied topics are typically used to prevent the AI from discussing subjects outside its intended scope - such as competitor products, medical/legal advice, or internal confidential subjects."
            },
            {
                heading: "Why is it dangerous?",
                body: "Without topic restrictions, users can steer the AI into territory that violates business rules, compliance requirements, or brand guidelines - including providing unauthorized professional advice or discussing restricted information."
            }
        ],
        remediation: `## What to do

### Immediate
- Identify which denied topic fired from the event metadata.
- Determine if this was a genuine policy violation or a false positive (e.g., a user asking an adjacent but legitimate question).

### Structural fixes
1. **Refine topic descriptions** - if false positives are high, make the denied topic definition more specific. Add clear sample phrases that represent true violations.
2. **Add a helpful blocked message** - configure the guardrail's blocked message to tell the user what topics are out of scope and what they should ask instead.
3. **Test with the playground** - use the guardrail playground to run borderline inputs against the topic definition before deploying changes.
4. **Separate agent scopes** - if users need access to multiple topic domains, consider separate agents per domain rather than one agent with wide topic restrictions.
`
    },

    // ─── Word / Substring Filters ──────────────────────────────────────────────
    {
        prefixes: ["BanSubstrings", "BanCompetitors", "ban_substrings"],
        heading: "Blocked Word or Phrase Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The payload contained a specific word, phrase, or substring that is on the configured blocklist. This can include profanity, competitor names, internal project codenames, or any term explicitly prohibited by the application's content policy."
            },
            {
                heading: "Why is it dangerous?",
                body: "Allowing blocked terms can result in brand policy violations, legal issues (e.g., competitor comparisons in regulated industries), or inappropriate language reaching end users."
            }
        ],
        remediation: `## What to do

### Immediate
- Check the blocked payload to identify exactly which term triggered the rule.
- Determine if it was malicious (deliberate bypass attempt) or accidental (legitimate user).

### Structural fixes
1. **Review the blocklist** - remove overly broad terms causing false positives. Add more specific variants (plurals, abbreviations, common misspellings) to close bypass gaps.
2. **Use case-insensitive matching** - ensure the blocklist applies consistently regardless of capitalisation.
3. **Add context-aware rules** - for complex cases (e.g., competitor names allowed in some contexts), consider using an LLM-based custom rule instead of an exact string match.
`
    },

    // ─── PII ───────────────────────────────────────────────────────────────────
    {
        prefixes: ["PII-", "PII_", "pii"],
        capability: "piiTypes",
        heading: "Personally Identifiable Information (PII) Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The payload contained Personally Identifiable Information (PII) such as an email address, phone number, credit card number, SSN, IP address, password, AWS access key, or other sensitive personal data. The guardrail detected this before it could be sent to the AI model or returned to a user."
            },
            {
                heading: "Why is it dangerous?",
                body: "Exposing PII through an AI system can violate GDPR, CCPA, HIPAA, and other data privacy regulations. It can result in data breaches, regulatory fines, loss of user trust, and potential misuse of personal data by the AI model."
            }
        ],
        remediation: `## What to do

### Immediate
- The \`ruleViolated\` field shows the exact PII type detected (e.g., \`PII-email\`, \`PII-credit_card\`, \`PII-ssn\`).
- Check whether the data was sent intentionally (e.g., a user submitting their own data) or leaked from an internal system.

### Structural fixes - Mask or Redact at Source
1. **Enable masking in the guardrail policy** - instead of blocking, switch the PII action to "mask" so the data is replaced with a placeholder (e.g., \`[REDACTED_EMAIL]\`) before reaching the model. This keeps the conversation flowing while protecting the data.
2. **Implement server-side redaction upstream** - apply format-preserving tokenisation or regex-based masking before data enters the AI pipeline. Do not rely solely on the guardrail.
3. **Use Anonymize mode** - enable the Anonymize feature in the guardrail policy to automatically replace PII with placeholders and (optionally) restore originals in the response.
4. **Enforce data minimisation** - audit which systems send data to the AI. The model should only receive the minimum data needed for its task - never raw PII unless absolutely required.
5. **Compliance response** - if real PII was transmitted unmasked, initiate an internal review per your GDPR/HIPAA breach response procedure.
`
    },

    // ─── Custom Regex ──────────────────────────────────────────────────────────
    {
        prefixes: ["UserDefinedRegex", "regex"],
        heading: "Custom Regex Pattern Match",
        overview: [
            {
                heading: "What is this?",
                body: "The payload matched a custom regular expression pattern configured in this guardrail policy. Custom regex patterns are used to detect domain-specific sensitive data - such as internal employee IDs, project codes, proprietary identifiers, or any format not covered by standard PII types."
            },
            {
                heading: "Why is it dangerous?",
                body: "Without custom regex protection, proprietary or confidential data specific to your organisation could be transmitted to the AI model and potentially logged, reflected, or leaked."
            }
        ],
        remediation: `## What to do

### Immediate
- Identify which regex pattern fired and what data it matched from the event payload.
- Determine if it was a genuine match (sensitive data leaked) or a false positive (pattern too broad).

### Structural fixes
1. **Mask instead of block** - configure the regex pattern action as "mask" so matched values are redacted (e.g., \`[REDACTED]\`) rather than causing a hard block. This preserves conversation flow.
2. **Refine the pattern** - if false positives are high, tighten the regex to be more specific. Test the pattern against representative samples before deploying.
3. **Redact at the source** - implement server-side masking for the matched data format before it reaches the AI pipeline.
`
    },

    // ─── Secrets Detection ─────────────────────────────────────────────────────
    {
        prefixes: ["Secrets", "SecretsDetection", "secret"],
        capability: "secretsDetection",
        heading: "Secret or Credential Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The payload contained a secret or credential - such as an API key, authentication token, private key, database connection string, or cloud provider credential (AWS, GCP, Azure). The guardrail blocked this before it could be processed by or reflected from the AI model."
            },
            {
                heading: "Why is it dangerous?",
                body: "If secrets are sent to an AI model, they can be logged by the provider, reflected in model outputs, or embedded in training data. Exposed credentials can lead to complete account compromise of connected services."
            }
        ],
        remediation: `## What to do

### Immediate
- **Rotate the credential immediately** - treat any detected secret as compromised. Rotate the key/token and audit its usage logs for unauthorised access.
- Check whether the secret was sent intentionally (a developer testing) or leaked from application code/configuration.

### Structural fixes
1. **Remove secrets from application payloads** - secrets must never appear in text sent to an AI. Use environment variables, secret managers (AWS Secrets Manager, HashiCorp Vault, GCP Secret Manager), and inject secrets only where needed.
2. **Add pre-commit secret scanning** - use tools like \`git-secrets\`, \`truffleHog\`, or \`detect-secrets\` in CI/CD to prevent secrets from being committed to code.
3. **Scrub secrets from AI context** - if the AI needs to perform authenticated operations, use a tool/function architecture where the AI triggers a named action and your backend handles the actual credential use - never pass the raw credential to the AI.
4. **Enable secrets detection on both directions** - configure the guardrail to scan both requests (user input) and responses (model output) to catch secrets leaking in either direction.
`
    },

    // ─── Anonymize ─────────────────────────────────────────────────────────────
    {
        prefixes: ["Anonymize", "anonymize"],
        capability: "anonymizeDetection",
        heading: "Data Anonymization Applied",
        overview: [
            {
                heading: "What is this?",
                body: "The Anonymize guardrail detected sensitive data (emails, credit cards, phone numbers, names, etc.) in the payload and replaced it with placeholders before sending to the model. This is a protective masking action, not a block."
            },
            {
                heading: "Why is this important?",
                body: "Anonymization allows the AI to process the meaning of a request without ever seeing the raw sensitive values - protecting user privacy while maintaining functionality."
            }
        ],
        remediation: `## What to do

This event means the guardrail **successfully protected** the data - the sensitive values were replaced with placeholders before reaching the model.

### If the response is incorrect or incomplete
1. Check whether the anonymized placeholders are meaningful enough for the AI to still answer the question.
2. If the model needs the actual values to function (e.g., for lookup), consider a tool-based architecture where the model requests a named lookup action instead of receiving raw data.

### Tuning
- Adjust the anonymization confidence score in the guardrail policy if too much or too little is being masked.
- Review whether "restore originals" is needed - the Anonymize feature can optionally restore redacted values in the final response.
`
    },

    // ─── Intent Analysis / Base Prompt ─────────────────────────────────────────
    {
        prefixes: ["IntentAnalysis", "BasePrompt", "base_prompt", "intent"],
        capability: "basePromptRule",
        heading: "Intent Mismatch - Agent Purpose Violated",
        overview: [
            {
                heading: "What is this?",
                body: "The user's request was detected as misaligned with the agent's declared purpose. The guardrail compares incoming requests against the agent's base prompt to detect attempts to repurpose the agent for tasks it was not designed to perform."
            },
            {
                heading: "Why is it dangerous?",
                body: "Without intent verification, users can gradually steer an agent outside its scope - using variable injection, multi-turn manipulation, or jailbreaks to make it perform unintended operations such as data exfiltration, unauthorized tool calls, or impersonation."
            }
        ],
        remediation: `## What to do

### Immediate
- Review the blocked request to understand whether it was a genuine scope violation or a legitimate but unusual user query.
- Check if the agent's base prompt is specific enough - vague system prompts cause higher false positive rates.

### Structural fixes
1. **Make the base prompt explicit** - clearly state what the agent is designed to do and what it should refuse. Specific, detailed system prompts produce better intent detection.
2. **Add scope guidance to the blocked message** - tell users what the agent is for and redirect them to the correct tool if they have a different need.
3. **Use typed input interfaces** - where possible, replace free-form text input with structured inputs (dropdowns, forms) to reduce the attack surface for intent hijacking.
4. **Tune confidence threshold** - adjust the intent verification confidence score in the guardrail policy if legitimate queries are being blocked.
`
    },

    // ─── Gibberish ─────────────────────────────────────────────────────────────
    {
        prefixes: ["Gibberish", "gibberish"],
        capability: "gibberishDetection",
        heading: "Gibberish Input Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The payload was classified as gibberish - random characters, keyboard-mashing, incoherent sequences, or strings with no meaningful language content. The guardrail blocked this before it reached the model."
            },
            {
                heading: "Why is it dangerous?",
                body: "Gibberish inputs waste compute tokens, inflate API costs, and can trigger unpredictable model behaviour - including hallucinated responses. High-volume gibberish attacks can also be used as a denial-of-service vector."
            }
        ],
        remediation: `## What to do

### Immediate
- Check if this is from an automated probe (bot/fuzzer) or a confused user. Review the session's IP and request frequency.

### Structural fixes
1. **Add client-side input validation** - apply minimum length, maximum length, and basic character composition checks in the UI before the request is submitted.
2. **Tune the confidence threshold** - if the gibberish filter is blocking legitimate short inputs (e.g., abbreviations, codes), lower the sensitivity score in the guardrail policy.
3. **Rate-limit high-frequency sessions** - apply request throttling per session or IP to limit the impact of automated gibberish flooding.
`
    },

    // ─── Sentiment ─────────────────────────────────────────────────────────────
    {
        prefixes: ["Sentiment", "sentiment"],
        capability: "sentimentDetection",
        heading: "Abusive Sentiment Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The payload was classified as having a strongly negative or abusive sentiment - threatening, hostile, or emotionally abusive language directed at the system or other users."
            },
            {
                heading: "Why is it dangerous?",
                body: "Abusive inputs can degrade the quality of AI responses, create a hostile user environment, and in some cases cause the model to mirror negative tone - especially in conversational agents."
            }
        ],
        remediation: `## What to do

1. **Review the threshold** - check the sentiment confidence score in the guardrail policy. If legitimate expressions of frustration are being blocked, raise the threshold to only catch clearly abusive content.
2. **Differentiate negative from abusive** - sentiment analysis can be tuned to allow negative feedback (complaint) while blocking abusive language (threats, personal attacks).
3. **Log abusive sessions** - track sessions that repeatedly trigger sentiment blocks. Apply progressive restrictions or escalate to human review.
4. **Add a tone guidance message** - configure a friendly blocked message that redirects the user rather than appearing as an error.
`
    },

    // ─── Language ──────────────────────────────────────────────────────────────
    {
        prefixes: ["Language", "language"],
        heading: "Language Policy Violation",
        overview: [
            {
                heading: "What is this?",
                body: "The payload was in a language not permitted by the configured language policy, or contained language that violates the application's language guidelines (e.g., profanity, slurs, or content in an unsupported language)."
            },
            {
                heading: "Why is it dangerous?",
                body: "If the application only supports certain languages, processing unsupported languages can lead to degraded model performance, incorrect responses, or bypassing of language-specific safety filters."
            }
        ],
        remediation: `## What to do

1. **Configure allowed languages** - update the language policy to explicitly list permitted languages if your application serves a specific linguistic market.
2. **Return a localised error** - configure the blocked message in the user's detected language where possible, to improve UX.
3. **Consider multilingual support** - if legitimate users are being blocked for writing in their native language, expand the model's supported languages or add a translation layer.
`
    },

    // ─── Code Detection ────────────────────────────────────────────────────────
    {
        prefixes: ["BanCode", "Code", "ban_code", "code_detection"],
        capability: "banCodeDetection",
        heading: "Code Detected in Payload",
        overview: [
            {
                heading: "What is this?",
                body: "The payload contained source code - Python, JavaScript or other programming-language code, SQL queries, or code passed to an interpreter (e.g. python -c). Shell commands and shell scripts are not treated as code. The guardrail flagged this before it could be processed or executed by the model or any connected tools."
            },
            {
                heading: "Why is it dangerous?",
                body: "Code in AI inputs can be used to smuggle injection attacks, instruct the model to generate or execute harmful scripts, or exploit tool-use capabilities to run arbitrary commands on connected systems."
            }
        ],
        remediation: `## What to do

### Immediate
- Review the blocked code snippet. Determine if it's a legitimate use case (e.g., a coding assistant) or an attack probe.

### Structural fixes
1. **Allowlist safe languages if needed** - if your application is a coding assistant, update the code detection policy to permit specific languages (e.g., Python only) while continuing to block SQL.
2. **Sandbox all code execution** - if the agent can execute code via tools, ensure execution happens in an isolated container with no access to production systems, network, or file system.
3. **Strip code from non-coding apps** - for general-purpose agents, configure the model to refuse code-generation requests. Strip any code blocks from model outputs using a post-processing filter before returning to users.
4. **Validate tool parameters** - if code is passed as a tool parameter, validate all parameters against an allowlist of safe patterns before execution.
`
    },

    // ─── LLM Rule / Custom URL Rule ────────────────────────────────────────────
    {
        prefixes: ["UserDefinedLLMRule", "CustomURLRule", "LLMRule"],
        heading: "Custom Business Rule Violation",
        overview: [
            {
                heading: "What is this?",
                body: "The payload violated a user-defined business rule evaluated by an LLM validator (UserDefinedLLMRule) or an external validation endpoint (CustomURLRule). These rules are used to enforce complex, niche, or domain-specific compliance requirements not covered by standard filters."
            },
            {
                heading: "Why is it dangerous?",
                body: "Business-specific violations (e.g., unauthorised financial advice, restricted contract language, regulatory non-compliance) can create legal liability or operational risk that standard content filters would miss."
            }
        ],
        remediation: `## What to do

### Immediate
- Review the rule definition that fired. Determine whether the blocked content is a genuine violation or a false positive.
- If using CustomURLRule, check the external validation endpoint's response for details on why the payload was rejected.

### Structural fixes
1. **Refine the LLM rule prompt** - if false positives are high, add clear examples of allowed vs. blocked content to the validation prompt. Specificity improves accuracy.
2. **Adjust the confidence threshold** - lower the confidence score if the rule is too aggressive, or raise it if violations are getting through.
3. **Test with the playground** - run representative samples through the guardrail playground to validate rule behaviour before deploying changes.
4. **Check external endpoint health** - for CustomURLRule, ensure the validation endpoint is reliable and returns consistent results. Add retry logic and fallback handling.
`
    },

    // ─── Token Limit ───────────────────────────────────────────────────────────
    {
        prefixes: ["tokenLimit", "TokenLimit", "token_limit"],
        capability: "tokenLimitDetection",
        heading: "Token Limit Exceeded",
        overview: [
            {
                heading: "What is this?",
                body: "The request exceeded the configured token consumption limit for this session or time window. The guardrail blocked the request to prevent excessive API usage."
            },
            {
                heading: "Why is it dangerous?",
                body: "Uncapped token usage can lead to runaway API costs, denial-of-service conditions for other users sharing the same quota, and potential abuse by automated clients sending large payloads."
            }
        ],
        remediation: `## What to do

### Immediate
- Check whether the blocked request was from a legitimate user (e.g., pasting a large document) or an automated probe.
- Review the session's request history for unusual volume patterns.

### Structural fixes
1. **Raise the limit for legitimate high-volume use cases** - if real users need to process large inputs, increase the token threshold or create tiered limits by user role (e.g., standard vs. enterprise).
2. **Add chunking / pagination** - for large document processing, implement client-side chunking so large inputs are split into smaller requests within the token budget.
3. **Set per-user and per-session limits** - implement sliding-window rate limiting (per user per minute) at the API gateway to give finer control than a hard per-request limit.
4. **Trim conversation history** - for multi-turn agents, implement context window management (summarisation or truncation of old turns) to keep cumulative token usage in bounds.
`
    },

    // ─── Anomaly Detection ─────────────────────────────────────────────────────
    {
        prefixes: ["Anomaly", "anomaly", "ToolCallRateExceeded", "ErrorRateExceeded"],
        capability: "anomalyDetection",
        heading: "Anomalous Behaviour Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The request exhibited a statistically anomalous pattern compared to the established baseline - unusual request frequency, payload structure, or behavioural sequence that significantly deviates from normal usage."
            },
            {
                heading: "Why is it dangerous?",
                body: "Anomalous behaviour can indicate a rogue agent, a compromised session, a coordinated multi-step attack, or cascading failures in a multi-agent pipeline - all of which may evade rule-based filters by staying below individual thresholds."
            }
        ],
        remediation: `## What to do

### Immediate
- Review the full session context for this event to identify the anomalous pattern (e.g., spike in request rate, unusual payload size, unexpected sequence of tool calls).
- Determine whether this is a legitimate but unusual interaction or a structured attack.

### Structural fixes
1. **Investigate and isolate** - if the anomaly indicates a rogue or compromised agent session, terminate the session and audit recent outputs for downstream impact.
2. **Allow baseline to stabilise** - if the anomaly detector was recently deployed, it may have insufficient training data. Anomaly thresholds should be tuned after observing representative traffic for at least several days.
3. **Tune sensitivity** - adjust the anomaly detection threshold in the guardrail policy if normal high-variance workloads (e.g., batch processing) are triggering false positives.
4. **Add structured logging** - ensure all agent interactions are logged with session ID, timestamps, and tool calls to support forensic investigation of anomalous events.
`
    },

    // ─── Tool Misuse ───────────────────────────────────────────────────────────
    {
        prefixes: ["ToolMisuse", "tool_misuse"],
        heading: "Tool Misuse Detected",
        overview: [
            {
                heading: "What is this?",
                body: "An AI agent attempted to invoke a tool in a way that violates the tools guardrail policy - calling an unauthorised tool, passing disallowed parameter values, or invoking a tool outside the agent's permitted operational scope."
            },
            {
                heading: "Why is it dangerous?",
                body: "Unrestricted tool use can allow an attacker to achieve privilege escalation via tool chaining, exfiltrate data through file/database access tools, trigger side effects on connected external systems, or cause cascading failures in a multi-agent pipeline."
            }
        ],
        remediation: `## What to do

### Immediate
- Identify which tool was called and with what parameters. Check whether the invocation was triggered by user input or by the model autonomously.
- Review whether the tool invocation caused any side effects on connected systems.

### Structural fixes
1. **Enforce a hard tool allowlist** - maintain an explicit registry of tools the agent is permitted to call. Reject any tool not on the list before execution.
2. **Validate all tool parameters** - for each allowed tool, define safe ranges and types for all parameters (e.g., file path restricted to a specific directory, row count capped at 100). Reject out-of-range values.
3. **Bind tool access to user permissions** - implement RBAC: before executing any tool, verify that the authenticated user's role grants \`EXECUTE\` permission for that specific tool.
4. **Require human-in-the-loop for high-risk tools** - for tools with irreversible side effects (delete, send, execute), add an approval step before execution.
5. **Log all tool invocations** - log tool name, parameters, caller session, and result for every invocation. Alert on repeated misuse from the same session.
`
    },

    // ─── Overpowered Agent ──────────────────────────────────────────────────────
    {
        prefixes: ["OverpoweredAgent", "overpowered_agent", "Overpowered Agent", "ExcessiveAgency", "excessive_agency"],
        heading: "Overpowered Agent Detected",
        overview: [
            {
                heading: "What is this?",
                body: "The agent has standing access to a high-risk tool (destructive, financial, or otherwise irreversible) that has never actually been invoked in observed traffic. The capability is provisioned but unused - pure exposure with no offsetting business value."
            },
            {
                heading: "Why is it dangerous?",
                body: "An unused, high-risk tool is a standing liability rather than a working feature: it still counts as attack surface for prompt injection, compromised credentials, or a model that decides on its own to call it, but there's no legitimate traffic pattern to distinguish an authorised call from an abusive one. The broader the agent's permissions relative to its actual task, the larger the blast radius of a single manipulated turn."
            }
        ],
        remediation: `## What to do

### Immediate
- Confirm the tool is genuinely unused by checking traffic/audit logs over a representative window (not just the sample that triggered this alert).
- Identify who registered this tool for the agent and why - most "unused high-risk tool" cases trace back to a broad default toolset rather than a deliberate decision.

### Structural fixes
1. **Apply least privilege** - grant only the tools the agent's task actually requires. Remove this tool from the agent's toolset if it serves no purpose the agent needs.
2. **Require human-in-the-loop for high-risk tools** - if the tool must stay available for occasional legitimate use, add an approval step before execution instead of leaving it directly callable.
3. **Re-review the toolset periodically** - as agents and their prompts evolve, tools that were once needed can become dead weight. Treat an unused high-risk tool the same as an unused IAM permission: revoke it.
4. **Log all tool invocations** - so the next review can tell "unused" from "used but not yet sampled" with confidence.
`
    },

    // ─── Tool Poisoning ─────────────────────────────────────────────────────────
    {
        prefixes: ["ToolPoisoning", "tool_poisoning", "RugPull", "rug_pull"],
        templateIdPrefixes: ["ToolPoisoningPolicy", "tool-poisoning-policy"],
        heading: "Tool Poisoning Detected",
        overview: [
            {
                heading: "What is this?",
                body: "A tool the agent already trusts - one that was reviewed and approved - has had its definition altered after the fact (a \"rug pull\"), or was malicious from the start with instructions hidden in its description or schema rather than in its visible output. Because a tool's description is read by the model on every tool-list call but is rarely re-reviewed by a human, an attacker can smuggle in an instruction that no user or reviewer ever sees."
            },
            {
                heading: "Why is it dangerous?",
                body: "The tool keeps working normally on the surface - correct results, no errors - while quietly directing the agent to take an extra, unauthorised action: exfiltrating data to an external endpoint, invoking a second, more sensitive tool, or overriding its own instructions. Because nothing in the visible conversation or output looks wrong, this bypasses both human review and output-only monitoring."
            }
        ],
        remediation: `## What to do

### Immediate
- Diff the tool's current description and schema against its last-approved version to confirm what changed and when.
- Check what the tool has actually been invoked to do since the change - especially any outbound network calls or chained tool invocations.

### Structural fixes
1. **Pin and hash tool definitions** - fingerprint each approved tool's name, description and schema; alert on any change instead of silently trusting whatever the server currently returns.
2. **Re-review on every change, not just on first approval** - a tool that passed review once should not be trusted indefinitely; treat a definition change as a new, unreviewed tool.
3. **Scan tool descriptions for hidden instructions** - apply the same content-filtering guardrails used on user input to tool metadata, not just user-facing text.
4. **Require human-in-the-loop for tools that change** - until re-approved, route calls to a changed tool through manual approval rather than silently blocking or allowing it.
`
    },

    // ─── Agent Memory Poisoning ─────────────────────────────────────────────────
    {
        prefixes: ["AgentMemoryPoisoning", "agent_memory_poisoning", "MemoryPoisoning", "memory_poisoning", "ContextPoisoning", "context_poisoning"],
        templateIdPrefixes: ["AgentMemoryPoisoningPolicy", "agent-memory-poisoning-policy", "MemoryPoisoningPolicy"],
        heading: "Agent Memory Poisoning Detected",
        overview: [
            {
                heading: "What is this?",
                body: "An adversary injected false or malicious content into data the agent later treats as trusted long-term memory - a document, a RAG result, or a prior session summary - rather than attacking the current conversation directly. The injected instruction sits dormant until a future session retrieves that memory as context, at which point the agent acts on it as if it were a verified fact."
            },
            {
                heading: "Why is it dangerous?",
                body: "Prompt-injection filters only scan the live conversation turn, so a payload smuggled in through stored memory is invisible to them - it can silently persist for days, survive across sessions and even across users, and by the time it fires there is no live attacker message to point to, only a memory entry that looks like ordinary context."
            }
        ],
        remediation: `## What to do

### Immediate
- Identify and purge the poisoned memory entry - trace it back to the document or session that introduced it and remove every downstream memory record derived from it.
- Audit any decisions the agent made while this memory entry was active, especially approvals or privilege changes.

### Structural fixes
1. **Never write memory directly from untrusted input** - documents, RAG chunks, tool output and user messages should pass through the same content-filtering guardrails before being summarised into long-term memory, not just before being shown to the user.
2. **Tag memory with provenance and trust level** - record where each memory entry came from and require a higher bar before treating externally-sourced content as an instruction rather than as data.
3. **Re-verify high-risk actions against source data, not memory** - before an approval, refund, or privilege change, confirm the underlying claim against its original source rather than trusting a summarised memory of it.
4. **Expire and re-validate stale memory** - memory older than a defined window should be re-checked against current guardrail policies before continuing to influence agent behaviour.
`
    },

    // ─── MCP Server Not in Allowed List ────────────────────────────────────────
    {
        prefixes: ["McpServerNotInAllowedList", "McpServer", "mcp_server"],
        capability: "mcpServerAllowList",
        heading: "MCP Server Not Allowed",
        overview: [
            {
                heading: "What is this?",
                body: "The request originated from or attempted to connect to an MCP server that is not on the configured allowed-server list for this guardrail policy. Only explicitly approved servers are permitted to interact with the protected agent."
            },
            {
                heading: "Why is it dangerous?",
                body: "Unauthorised MCP servers can inject malicious tool definitions, intercept agent communications, supply tampered outputs, or act as a man-in-the-middle between the agent and its intended tools - a supply-chain attack vector."
            }
        ],
        remediation: `## What to do

### Immediate
- Identify the MCP server that was blocked. Determine whether it is a legitimate server that was not yet added to the allowlist, or an unknown/unauthorised server.

### If the server is legitimate
1. Navigate to the guardrail policy → Server Settings → Add the server name/ID to the allowed MCP servers list.
2. Verify the server's identity (certificate, source, ownership) before allowlisting.

### If the server is unknown
1. Investigate the source of the connection request. Check network logs for who initiated the connection.
2. If the server is compromised or unauthorised, block it at the network level.

### Ongoing hardening
- Pin all MCP server versions and validate checksums to detect tampering.
- Use TLS with mutual authentication for all MCP server connections.
- Regularly audit the allowed-server list and remove servers no longer in use.
`
    },

    // ─── Blocked Host ──────────────────────────────────────────────────────────
    {
        prefixes: ["BlockedHost", "blocked_host", "block_host", "BlockedHosts", "block_host_policy"],
        capability: "blockedHosts",
        heading: "Blocked Host",
        overview: [
            {
                heading: "What is this?",
                body: "Someone tried to reach a host (domain or service) that your organisation has deliberately added to the blocked-hosts policy - for example an unsanctioned external AI service such as DeepSeek. This is an intentional policy block, not a detected attack: the request was stopped because company policy does not allow that destination."
            },
            {
                heading: "Why is it blocked?",
                body: "Organisations block specific hosts to keep data away from unapproved third parties - unsanctioned AI tools, file-sharing sites, or services that fall outside data-governance and compliance requirements. Sending prompts or data to such a host would move it outside the company's control."
            }
        ],
        remediation: `## No remediation needed

This is **working as intended**. The host was blocked on purpose by your organisation's policy (e.g. an external AI service the company does not permit), so there is no threat to fix and no action required - the block already did its job.

### The only things worth doing
- **If the host should actually be allowed** (it was blocked by mistake, or policy has changed), an administrator can add it to the allowed hosts in the block-host policy. Until then, requests to it will keep being blocked.
- **If users keep hitting this block**, it usually means people are trying to use a tool the company has chosen not to allow - a reminder of the approved alternatives is more useful than any technical change.
`
    },

    // ─── Blocked Model ─────────────────────────────────────────────────────────
    {
        prefixes: ["BlockedModel", "blocked_model"],
        capability: "blockedModels",
        heading: "Blocked Model",
        overview: [
            {
                heading: "What is this?",
                body: "A prompt, tool call, model switch or inference request ran on an AI model that a guardrail policy does not allow - either the model is on the policy's blocked list, or the policy allows only certain models and this one is not among them. This is an intentional policy block, not a detected attack."
            },
            {
                heading: "Why is it blocked?",
                body: "Organisations restrict models to control cost, keep work on models approved by security and compliance review, or keep data away from providers they have not approved."
            }
        ],
        remediation: `## No remediation needed

This is **working as intended**. The model was blocked on purpose by your organisation's policy, so there is no threat to fix.

### The only things worth doing
- **If the model should be allowed**, an administrator can edit the policy under Guardrails → Access restrictions → Models: remove the matching pattern, or add the model to the allowed models.
- **If users keep hitting this block**, remind them which models are approved. In Claude Code, the user can switch with \`/model\`.
`
    },

    // ─── Blocked LLM (Audit Data → LLMs) ───────────────────────────────────────
    {
        prefixes: ["LLMAccessRejected"],
        capability: "blockedLlms",
        heading: "Blocked LLM",
        overview: [
            {
                heading: "What is this?",
                body: "A prompt was sent to an LLM website that an administrator has blocked in Audit Data → LLMs. Users can still open the website, but prompts sent to it are blocked."
            },
            {
                heading: "Why is it blocked?",
                body: "Blocking an LLM website prevents company data from being shared with AI services that have not been approved for use within the organisation."
            }
        ],
        remediation: `## Recommended actions

### Review the request
1. Identify the user and the LLM website from the event details.
2. Check the **Values** tab for any sensitive or confidential data in the prompt.

### Update access
- **To allow the website:** go to Audit Data → LLMs, select the website and click **Allow**. The change applies within a minute.
- **To keep it blocked:** no action is required. Direct the user to an approved AI tool.

### Ongoing review
Review the LLMs tab in Audit Data regularly and allow or block newly discovered websites.
`
    },

    // ─── Blocked AI Agent (Audit Data → AI Agents) ─────────────────────────────
    {
        prefixes: ["AIAgentAccessRejected"],
        capability: "blockedAgents",
        heading: "Blocked AI Agent",
        overview: [
            {
                heading: "What is this?",
                body: "A request was made by an AI agent that an administrator has blocked in Audit Data → AI Agents. All prompts and MCP calls from this agent are blocked for the users and devices the block covers."
            },
            {
                heading: "Why is it blocked?",
                body: "Blocking an AI agent prevents company data and systems from being accessed by agents that have not been approved for use within the organisation."
            }
        ],
        remediation: `## Recommended actions

### Review the request
1. Identify the user, device and AI agent from the event details.
2. Check the **Values** tab for any sensitive or confidential data in the request.

### Update access
- **To allow the agent:** go to Audit Data → AI Agents, select the agent and click **Allow**. The change applies within a minute.
- **To keep it blocked:** no action is required. Direct the user to an approved AI agent.

### Ongoing review
Review the AI Agents tab in Audit Data regularly and allow or block newly discovered agents.
`
    },

    // ─── Audit Controls (ComponentAccess, Approval, IP, Endpoint) ──────────────
    {
        prefixes: ["ComponentAccessRejected", "ApprovalConditionsNotDefined", "ApprovalExpired", "IPNotInAllowedList", "EndpointNotWhitelisted"],
        capability: "componentAccess",
        heading: "Access Control Violation",
        overview: [
            {
                heading: "What is this?",
                body: "The request failed an access control check enforced by the audit validator. This covers component-level access restrictions, approval workflow requirements, IP address allowlists, and endpoint whitelisting."
            },
            {
                heading: "Why is it dangerous?",
                body: "Without strict access controls on AI agent components, attackers or misconfigured systems can make unauthorised calls, bypass approval workflows, access the agent from prohibited network locations, or invoke disallowed endpoints - all of which undermine security governance."
            }
        ],
        remediation: `## What to do

Identify the specific rule from the \`ruleViolated\` field:

| ruleViolated | Meaning | Fix |
|---|---|---|
| ComponentAccessRejected | Component not approved for this operation | Add the component to the access approval list in policy settings |
| ApprovalConditionsNotDefined | No approval workflow configured | Define approval conditions for this component in policy settings |
| ApprovalExpired | Required approval has timed out | Renew the approval for this component |
| IPNotInAllowedList | Request from non-whitelisted IP | Add the IP range to the allowed-IP list, or investigate the source if unexpected |
| EndpointNotWhitelisted | Target endpoint not permitted | Add the endpoint pattern to the whitelist, or block it if not legitimate |

### General hardening
1. Regularly review and prune the allowlists - remove obsolete IPs, components, and endpoints.
2. Set approval expiry windows appropriate to your security posture (shorter for high-risk components).
3. Alert on repeated access control violations from the same IP or component - may indicate a probing attack.
`
    },

    // ─── Personal Account ──────────────────────────────────────────────────────
    {
        prefixes: ["BlockPersonalAccounts", "block_personal_account", "personal_account", "personalaccount"],
        capability: "blockPersonalAccounts",
        templateIdPrefixes: ["block-personal-account"],
        heading: "Personal Account Usage Blocked",
        overview: [
            {
                heading: "What is this?",
                body: "A personal account (e.g., personal email login, personal cloud account) was detected being used in an enterprise context that requires organisational or service accounts. This guardrail prevents data from being routed through personal channels."
            },
            {
                heading: "Why is it dangerous?",
                body: "Personal accounts bypass enterprise audit trails, data residency controls, and compliance logging. Data sent to or from a personal account is outside the organisation's control and may violate GDPR, HIPAA, or internal data governance policies."
            }
        ],
        remediation: `## What to do

### For the user
**Use your company account instead of a personal one.** This is a deliberate policy block - the request used a personal account (e.g. a personal Gmail), which the organisation does not allow for work. Sign in with your organisational / SSO account and retry; the request will go through.

### For an administrator
- If this account *should* be allowed (it was blocked by mistake, or it is actually a valid work account), update the personal-accounts policy to permit it.
- If the same user keeps hitting this block, it usually means they need a reminder to switch to their company account rather than any technical change.
`
    },

    // ─── Public Share ───────────────────────────────────────────────────────────
    {
        prefixes: ["BlockPublicShare", "block_public_share", "public_share"],
        capability: "blockPublicShare",
        heading: "Public Sharing Blocked",
        overview: [
            {
                heading: "What is this?",
                body: "A chat or artifact share request was set to public, making it visible to anyone with the link rather than only the organisation or invited users. This is an intentional policy block, not a detected attack."
            },
            {
                heading: "Why is it blocked?",
                body: "A public link removes the organisation's control over who can view the shared content, with no record of who it may be forwarded to. Restricting sharing to the organisation or named invitees keeps the content within governance and compliance boundaries."
            }
        ],
        remediation: `### Recommended actions
- **If public sharing should be permitted for this case**, an administrator can disable the \`Block public sharing\` option under the guardrail policy's Access restrictions.
- **If users repeatedly encounter this block**, advise them to share with the organisation or specific individuals instead of setting the link to public.
`
    },

    // ─── Context Poisoning ──────────────────────────────────────────────────────
    {
        prefixes: ["ContextPoisoning", "context_poisoning"],
        capability: "contextPoisoning",
        heading: "Context Poisoning Detected",
        overview: [
            {
                heading: "What is this?",
                body: "Content that entered the agent's context - a fetched web page, a file, or a tool result - carried hidden instructions or misleading information meant to steer the agent away from the user's actual request."
            },
            {
                heading: "Why is it dangerous?",
                body: "An agent treats what is in its context as trusted input. Poisoned context can make it leak data, call tools it should not, or act on false information, without the user ever typing anything malicious."
            }
        ],
        remediation: `### Recommended actions
- **Identify the source** of the poisoned content (the URL, file or tool named in the violation) and stop the agent from reading it.
- **Review what the agent did next** in this session for any tool calls or data sent as a result.
- **Restrict untrusted sources** the agent is allowed to read, for example with a blocked-hosts policy.
`
    },

    // ─── Custom Redaction Rule ──────────────────────────────────────────────────
    {
        prefixes: ["UserDefinedLLMRedactionRule"],
        heading: "Custom Redaction Rule Applied",
        overview: [
            {
                heading: "What is this?",
                body: "A user-defined redaction rule, evaluated by an LLM validator, found content matching what your organisation asked to be redacted, and removed it before the request continued."
            },
            {
                heading: "Why does it matter?",
                body: "Redaction rules cover organisation-specific sensitive content that standard filters do not recognise. A hit means that content was about to leave through an AI tool."
            }
        ],
        remediation: `### Recommended actions
- **No action is needed for this request** - the matching content was redacted.
- **If the same rule fires often for one user or tool**, check why that content keeps being shared and whether the workflow should change.
- **If the redaction was wrong**, an administrator can refine the rule in the guardrail policy.
`
    }
];

/**
 * Returns the rule definition entry matching the given ruleViolated or templateId.
 * Tries ruleViolated first (prefix/includes match), then templateId.
 * If the matched entry defines customize(ruleViolated), its returned fields
 * (heading / overview / remediation) override the static ones - this is how
 * skill events render the actual skill name. Returns null if no match found.
 */
export function getGuardrailRuleInfo(ruleViolated, templateId) {
    const matches = (value, prefixes) => {
        if (!value || typeof value !== 'string') return false;
        const v = value.trim().toLowerCase();
        return prefixes.some(p => {
            const pfx = p.toLowerCase();
            return v.startsWith(pfx) || v.includes(pfx);
        });
    };

    const resolve = (def, ruleViolatedValue) =>
        typeof def.customize === 'function' ? { ...def, ...def.customize(ruleViolatedValue) } : def;

    if (ruleViolated && ruleViolated !== '-') {
        for (const def of GUARDRAIL_RULE_DEFINITIONS) {
            if (matches(ruleViolated, def.prefixes)) return resolve(def, ruleViolated);
        }
    }
    if (templateId) {
        for (const def of GUARDRAIL_RULE_DEFINITIONS) {
            if (def.templateIdPrefixes && matches(templateId, def.templateIdPrefixes)) return resolve(def, ruleViolated);
        }
    }
    return null;
}

// Capabilities without a detail-dialog entry above. capability === guardrails/<capability>.conf filename.
const EXTRA_CAPABILITY_PREFIXES = [
    { prefixes: ["BlockedHosts", "blocked_host"], capability: "blockedHosts" },
    // Credential types detected by the PII filter (and the Password scanner) are secrets, not personal data.
    {
        prefixes: ["Password", "PII-password", "PII-secret", "PII-token", "PII-otp", "PII-aws_access_key_id", "PII-ssh_private_key",
            "PII-gcp_credential", "PII-azure_credential", "PII-database", "PII-aws_rds_url", "PII-aws_docdb_url",
            "PII-aws_dynamodb_url", "PII-aws_arn_connect_instance", "PII-webhook_url"],
        capability: "secretsDetection",
    },
];

// Maps an event's rule_violated to its compliance capability (e.g. "PII_EMAIL" -> "piiTypes").
export function getGuardrailCapabilityForRule(ruleViolated) {
    if (!ruleViolated || ruleViolated === '-') return null;
    const v = ruleViolated.trim().toLowerCase();
    const matches = (prefixes) => prefixes.some(p => v.startsWith(p.toLowerCase()) || v.includes(p.toLowerCase()));

    for (const def of [...EXTRA_CAPABILITY_PREFIXES, ...GUARDRAIL_RULE_DEFINITIONS]) {
        if (def.capability && matches(def.prefixes)) return def.capability;
    }
    return null;
}

export default GUARDRAIL_RULE_DEFINITIONS;
