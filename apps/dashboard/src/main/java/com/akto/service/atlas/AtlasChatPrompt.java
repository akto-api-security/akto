package com.akto.service.atlas;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;

/** Ask Atlas's chat scope and the guidance sent with AtlasChatContext. */
public final class AtlasChatPrompt {

    // Matches ATLAS_DISCOVERY_CHAT_SCOPE in the frontend.
    public static final String SCOPE = "atlas_agentic_discovery";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String RULES = "Dates are in the user's time zone and 'today' is today. Never add up, count, subtract or divide numbers or dates yourself (no totals, percentages or time between dates): use the totals given, or give the values. "
            + "Never merge tools into an 'other' row; list each one given. "
            + "End with at most three actions, each to approve, block or mark under review a named tool; never suggest policies, governance, audits, investigations, enforcement, logging, classification or other product features. "
            + "Name only tools, servers and people that appear in the data; never infer one. ";

    static final String OVERVIEW_GUIDANCE = "CONTEXT SCOPE: Atlas agentic discovery overview. This is the page the user is looking at, "
            + "built from the same data. Answer from it and keep its numbers; do not use the posture, insights or guardrail tools for anything it covers. "
            + RULES
            + "toolsTotal: all tools across the tiles. tiles: per category, the tool count, tools needing a decision, malicious tools and personalAccounts (employees on devices signed in with a personal account). "
            + "personalAccounts: every tool with personal sign-ins and those employees; personalAccountDevices are company devices signed in with a personal account; never call them personal devices. "
            + "The Browser AI apps tile counts only its own category. "
            + "A tool's personalEmployeeCount is its number of employees; personalEmployees may list only some of them. toolsByStatus counts those tools by status and employeesByStatus their distinct employees; quote both as given, never add employee counts. "
            + "newThisWeek: tools first seen in the last 7 days, the same tools as the last bar of the 'New AI tools discovered' chart; skills and plugins are only counted. "
            + "mcpServers: each server's tools called in its traffic (tools may list only some; toolsObserved is the count); withUnknownTools counts servers with none observed. "
            + "riskyTools are the tools Akto's classifier rated FILE_WRITE, CRITICAL_RESOURCE_WRITE, RESOURCE_DELETE or CREDENTIAL_OR_PII_READ; "
            + "the first three can write. Say a tool can write only when it is in riskyTools; with no riskyTools, say no tool is classified yet and never infer a capability from tool names. "
            + "A server with toolsObserved 0 has unknown tools: say so, never call it safe or read-only. "
            + "Sections listed in unavailableSources failed to load: say that data is unavailable.";

    static final String FLYOUT_GUIDANCE = "CONTEXT SCOPE: Atlas tool flyout. This is the tool the user has open, built from the same data "
            + "as the flyout. Answer about this tool from it and keep its numbers. " + RULES
            + "users: employees by most recent use (lastUsed). "
            + "firstUsers: employees by the first time the tool was discovered on their devices, earliest first; when it is empty, "
            + "say no employee is linked to its devices and give firstSeen and the device count. "
            + "approvedAlternatives: approved tools in the same category, most devices first; when it is empty, say none is approved yet. "
            + "If the tool's own status is APPROVED, say so first. tools: tool names called in its traffic; riskyTools: those Akto's classifier rated beyond SAFE.";

    private AtlasChatPrompt() {}

    public static String of(Map<String, Object> context, boolean flyout) {
        String guidance = flyout ? FLYOUT_GUIDANCE : OVERVIEW_GUIDANCE;
        try {
            return guidance + "\n\n" + MAPPER.writeValueAsString(context);
        } catch (Exception e) {
            return guidance + "\n\n" + context;
        }
    }

    // UTC when missing or unknown.
    public static ZoneId zoneOf(String timeZone) {
        return StringUtils.isNotBlank(timeZone) && ZoneId.getAvailableZoneIds().contains(timeZone) ? ZoneId.of(timeZone) : ZoneOffset.UTC;
    }
}
