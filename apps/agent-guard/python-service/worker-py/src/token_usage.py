"""Collect usage from provider attempts in one agent-guard request."""

from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass


@dataclass
class TokenUsage:
    inputs: int = 0
    outputs: int = 0
    calls: int = 0
    with_usage: int = 0

    def headers(self) -> dict[str, str]:
        headers = {
            "X-Akto-Model-Calls": str(self.calls),
            "X-Akto-Model-Calls-With-Usage": str(self.with_usage),
        }
        if self.with_usage:
            headers["X-Akto-Input-Tokens"] = str(self.inputs)
            headers["X-Akto-Output-Tokens"] = str(self.outputs)
        return headers



_current: ContextVar[TokenUsage | None] = ContextVar("token_usage", default=None)


@contextmanager
def collect_usage():
    # Concurrent asyncio tasks inherit the same accumulator. Snapshot at response time.
    totals = TokenUsage()
    token = _current.set(totals)
    try:
        yield totals
    finally:
        _current.reset(token)


def record_attempt() -> None:
    # Count before awaiting the provider so failed attempts and fallbacks are visible.
    totals = _current.get()
    if totals is not None:
        totals.calls += 1


def record_usage(body) -> None:
    totals = _current.get()
    if totals is None or not isinstance(body, dict):
        return
    # Vertex wraps the OpenAI-compatible completion in predictions.
    completion = body.get("predictions", body)
    usage = completion.get("usage") if isinstance(completion, dict) else None
    if not isinstance(usage, dict):
        return
    for input_key, output_key in (
        ("prompt_tokens", "completion_tokens"),
        ("input_tokens", "output_tokens"),
        ("inputTokens", "outputTokens"),
    ):
        inputs, outputs = usage.get(input_key), usage.get(output_key)
        if type(inputs) is int and type(outputs) is int and min(inputs, outputs) >= 0:
            totals.inputs += inputs
            totals.outputs += outputs
            totals.with_usage += 1
            return
