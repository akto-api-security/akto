import asyncio

from fastapi.testclient import TestClient

import app
from token_usage import record_attempt, record_usage


def test_scan_headers_sum_parallel_providers_and_reset(monkeypatch):
    async def complete(body):
        record_attempt()
        record_usage(body)

    async def scan(payload, **kwargs):
        if payload["text"]:
            await asyncio.gather(
                complete({"predictions": {"usage": {"prompt_tokens": 10, "completion_tokens": 2}}}),
                complete({"usage": {"inputTokens": 4, "outputTokens": 0}}),
                complete({"usage": {"input_tokens": 3, "output_tokens": 1}}),
                complete({"usage": {"input_tokens": -5, "output_tokens": 7}}),
            )
        return {"is_valid": True}

    monkeypatch.setattr(app, "scan_payload", scan)
    client = TestClient(app.app)
    response = client.post("/scan", json={"scanner_name": "test", "text": "hello"})
    assert response.json() == {"is_valid": True}
    assert response.headers["X-Akto-Input-Tokens"] == "17"
    assert response.headers["X-Akto-Output-Tokens"] == "3"
    assert response.headers["X-Akto-Model-Calls"] == "4"
    assert response.headers["X-Akto-Model-Calls-With-Usage"] == "3"
    empty = client.post("/scan", json={"scanner_name": "test"})
    assert "X-Akto-Input-Tokens" not in empty.headers
    assert empty.headers["X-Akto-Model-Calls"] == "0"
    assert empty.headers["X-Akto-Model-Calls-With-Usage"] == "0"
