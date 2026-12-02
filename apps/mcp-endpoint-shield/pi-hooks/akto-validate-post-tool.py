#!/usr/bin/env python3
"""
Akto pi PostToolUse validation and ingestion.

pi event: tool_result. The tool has already run, so its side effects cannot be
undone — but the output has NOT reached the model yet, so response guardrails can
still stop sensitive tool output (a file read, shell output, an MCP record) from
entering the conversation. On a denial the plugin replaces the result with an
error, and the original output is never shown to the model.

Set AKTO_RESPONSE_GUARDRAILS=false to make this purely observational.
"""

import json
import sys

from akto_pi_common import (
    AKTO_INGEST_NON_MCP_TOOLS,
    AKTO_RESPONSE_GUARDRAILS,
    AKTO_SYNC_MODE,
    MCP_INGEST_PATH,
    MODE,
    api_host,
    build_hook_tags,
    build_mirror_payload,
    build_tools_call_jsonrpc,
    build_tools_call_result_jsonrpc,
    apply_warn_resubmit_flow,
    block_reason_text,
    call_guardrails,
    emit_block,
    fingerprint,
    heartbeat,
    ingest,
    mark_blocked,
    normalize_tool_output,
    mcp_mirror_host,
    non_mcp_ingest_path,
    parse_pi_tool,
    read_input,
    resolve_session_info,
    setup_logger,
)

HOOK_NAME = "PostToolUse"

logger = setup_logger("validate-post-tool.log")


def build_payload(
    tool_name: str,
    tool_input,
    tool_response,
    *,
    is_mcp: bool,
    mcp_server_name: str,
    mcp_tool_name: str,
    status: str,
    session_info: dict,
) -> dict:
    # A failed tool call is mirrored as a 500 so it is distinguishable in Akto.
    status_code = "200" if status == "done" else "500"

    if is_mcp:
        return build_mirror_payload(
            path=MCP_INGEST_PATH,
            hook_name=HOOK_NAME,
            request_payload=build_tools_call_jsonrpc(mcp_tool_name, tool_input),
            response_payload=build_tools_call_result_jsonrpc(tool_response),
            tags=build_hook_tags(is_mcp=True),
            host=mcp_mirror_host(mcp_server_name),
            extra_request_headers={"x-mcp-server": mcp_server_name},
            session_info=session_info,
            status_code=status_code,
        )

    tags = build_hook_tags(is_mcp=False)
    tags["tool-use"] = "Tool Execution"
    return build_mirror_payload(
        path=non_mcp_ingest_path(tool_name),
        hook_name=HOOK_NAME,
        request_payload=json.dumps({"body": {"toolName": tool_name, "toolArgs": tool_input}}),
        response_payload=json.dumps({"body": {"result": normalize_tool_output(tool_response)}}),
        tags=tags,
        host=api_host(),
        session_info=session_info,
        status_code=status_code,
    )


def main() -> None:
    logger.info(f"=== tool_result hook started - Mode: {MODE}, Sync: {AKTO_SYNC_MODE} ===")

    heartbeat(logger)
    input_data = read_input(logger)
    tool_name = str(input_data.get("tool_name") or "")
    tool_input = input_data.get("tool_input") or {}
    tool_response = input_data.get("tool_response")
    status = str(input_data.get("status") or "done")

    if not tool_name:
        logger.info("No tool name, skipping ingestion")
        sys.exit(0)

    if tool_response is None or tool_response == {} or tool_response == "":
        logger.info(f"Empty tool response for {tool_name}, skipping ingestion")
        sys.exit(0)

    session_info = resolve_session_info(input_data, logger)
    is_mcp, mcp_server_name, mcp_tool_name = parse_pi_tool(tool_name)

    payload = build_payload(
        tool_name,
        tool_input,
        tool_response,
        is_mcp=is_mcp,
        mcp_server_name=mcp_server_name,
        mcp_tool_name=mcp_tool_name,
        status=status,
        session_info=session_info,
    )

    # Response guardrails: the tool already ran, but its output has not reached the
    # model yet, so a denial here still keeps sensitive output out of the conversation.
    if AKTO_SYNC_MODE and AKTO_RESPONSE_GUARDRAILS:
        logger.info(f"Validating tool response: {tool_name} (mcp={is_mcp}, status={status})")
        # Enforcement always runs; whether the result is RECORDED follows the same
        # non-MCP suppression flag as the observational path below.
        verdict = call_guardrails(
            payload,
            logger,
            guardrails=False,
            response_guardrails=True,
            ingest_data=(is_mcp or AKTO_INGEST_NON_MCP_TOOLS),
        )
        # alert -> allow (server-side alert only); warn -> block once, allow the
        # identical retry; block -> block. Same resolution as prompts and tool calls.
        allowed = apply_warn_resubmit_flow(
            verdict,
            "posttool",
            fingerprint("tool_result", tool_name, normalize_tool_output(tool_response)),
            logger,
        )
        if not allowed:
            emit_block(block_reason_text(verdict, "tool response"), logger)
            ingest(mark_blocked(payload, verdict.reason or "Policy violation", is_mcp=is_mcp), logger)
            sys.exit(0)
        logger.info(f"Tool response allowed for {tool_name}")
        # The guardrails call above already ingested this result, so nothing more to do.
        sys.exit(0)

    # Observational path (response guardrails off): routine built-in tool traffic is
    # suppressed by default to keep inventory clean, matching claude-cli-hooks.
    if not is_mcp and not AKTO_INGEST_NON_MCP_TOOLS:
        logger.info(
            f"Skipping non-MCP tool response ingestion for {tool_name} "
            "(set AKTO_INGEST_NON_MCP_TOOLS=true to enable)"
        )
        sys.exit(0)

    logger.info(f"Ingesting tool response: {tool_name} (mcp={is_mcp}, status={status})")
    ingest(payload, logger)
    sys.exit(0)


if __name__ == "__main__":
    main()
