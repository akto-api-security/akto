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
    // Same cap as the other Ask Akto contexts.
    private static final int MAX_DATA_CHARS = 120_000;

    private static final String RULES = "Dates are in the user's time zone and 'today' is today. Never add up, count, subtract or divide numbers or dates yourself (no totals, percentages or time between dates): use the totals given, or give the values. "
            + "Never merge tools into an 'other' row; list each one given. "
            + "End with at most three actions, each to approve, block or mark under review a named tool; never suggest policies, governance, audits, investigations, enforcement, logging, classification or other product features. "
            + "Name only tools, servers and people that appear in the data; never infer one. "
            // The Endpoint system prompt's mandatory tool routing would send these questions to tools whose numbers differ from the page.
            + "This data overrides the tool routing rules for every question it covers: do not call akto_atlas_agentic_assets_list, akto_agentic_assets_stats, "
            + "akto_api_collections_list, or the posture, insights or guardrail tools for them. Use a tool only for what the data does not include. "
            + "Sections listed in unavailableSources failed to load: say that data is unavailable, never zero. ";

    private static final String TOOLS_GUIDANCE = "tools: the tools called in its traffic. observed and classified are counts; names may list only some. "
            + "risky: tools Akto's classifier rated FILE_WRITE, CRITICAL_RESOURCE_WRITE, RESOURCE_DELETE or CREDENTIAL_OR_PII_READ (riskyCount is the count; the first three can write). "
            + "Say a tool can write only when it is in risky; when classified is 0, say its tools are not classified yet and never infer a capability from tool names. ";

    // Restated last, where the model follows rules most reliably.
    private static final String REMINDER = "Before answering, check: every tool is listed by name (no 'other' row), every number is copied from the data (no sums), "
            + "and actions only approve, block or mark under review a named tool.";

    static final String OVERVIEW_GUIDANCE = "CONTEXT SCOPE: Atlas agentic discovery overview. This is the page the user is looking at, "
            + "built from the same data. Answer from it and keep its numbers. "
            + RULES
            + "Tile ids and the names the user sees: agents = AI agents & CLIs, ide = IDE assistants, mcp = MCP servers, browser = Browser AI apps, skills = Skills & plugins; always use the names. "
            + "toolsTotal: all tools across the tiles. tiles: per category, the tool count, tools needing a decision (unapproved), malicious tools and personalAccounts (employees on devices signed in with a personal account). "
            + "personalAccounts: every tool with personal sign-ins and those employees; personalAccountDevices are company devices signed in with a personal account; never call them personal devices. "
            + "The Browser AI apps tile counts only its own category. "
            + "A tool's personalEmployeeCount is its number of employees; personalEmployees may list only some of them. toolsByStatus counts those tools by status and employeesByStatus their distinct employees; quote both as given, never add employee counts. "
            + "newThisWeek: tools first seen in the last 7 days, the same tools as the last bar of the 'New AI tools discovered' chart; skills and plugins are only counted. "
            + "mcpServers: total servers; withRiskyTools counts every server with at least one risky tool; servers lists those first, then the most widespread, "
            + "up to listed servers, so a server not listed is not known to be safe. " + TOOLS_GUIDANCE
            + "A listed server with tools.observed 0 has unknown tools: say so, never call it safe or read-only. " + REMINDER;

    static final String FLYOUT_GUIDANCE = "CONTEXT SCOPE: Atlas tool flyout. This is the tool the user has open, built from the same data "
            + "as the flyout. Answer about this tool from it and keep its numbers. " + RULES
            + "users: employees by most recent use (lastUsed). "
            + "firstUsers: employees by the first time the tool was discovered on their devices, earliest first; when it is empty, "
            + "say no employee is linked to its devices and give firstSeen and the device count. "
            + "approvedAlternatives: approved tools in the same category, most devices first; when it is empty, say none is approved yet. "
            + "If the tool's own status is APPROVED, say so first. " + TOOLS_GUIDANCE + REMINDER;

    private AtlasChatPrompt() {}

    public static String of(Map<String, Object> context, boolean flyout) {
        String guidance = flyout ? FLYOUT_GUIDANCE : OVERVIEW_GUIDANCE;
        String data;
        try {
            data = MAPPER.writeValueAsString(context);
        } catch (Exception e) {
            data = String.valueOf(context);
        }
        return guidance + "\n\n" + StringUtils.abbreviate(data, MAX_DATA_CHARS);
    }

    // UTC when missing or unknown.
    public static ZoneId zoneOf(String timeZone) {
        return StringUtils.isNotBlank(timeZone) && ZoneId.getAvailableZoneIds().contains(timeZone) ? ZoneId.of(timeZone) : ZoneOffset.UTC;
    }
}
