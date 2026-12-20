"""Probe the local Splash server using synthetic data only."""
import json
import os
import sys
import time
from urllib.request import build_opener, ProxyHandler, Request

MODEL = "unsloth/Qwen4-35B-A3B-GGUF:UD-Q4_K_M"
HOST = os.getenv("SPLASH_HOST", "host.internal")
if HOST not in {"host.internal", "localhost", "127.0.0.1", "host.docker.internal"}:
    raise SystemExit("Set SPLASH_HOST to a local hostname.")
URL = f"http://{HOST}:{int(os.getenv('SPLASH_PORT', '8000'))}"
client = build_opener(ProxyHandler({}))


def request(path, body=None):
    req = Request(URL + path, data=json.dumps(body).encode() if body else None,
                  headers={"Content-Type": "application/json"})
    with client.open(req, timeout=120 if body else 8) as response:
        return json.load(response)


def probe():
    status = request("/status")
    if not status["ready"] or MODEL not in [m["id"] for m in request("/v1/models")["data"]]:
        raise SystemExit("Splash is not ready or model ID differs.")
    print(MODEL, {k: status.get(k) for k in
                  ("maximum_context_tokens", "memory_pressure", "thermal_state")})
    if "--bench" not in sys.argv:
        return
    for _ in range(2):
        start = time.monotonic()
        result = request("/v1/chat/completions", {
            "model": MODEL, "reasoning_effort": "low", "max_tokens": 512,
            "messages": [{"role": "user", "content": "Call lookup exactly once with symbol UsbDetachPolicy."}],
            "tools": [{"type": "function", "function": {"name": "lookup", "description": "Locate symbol",
                      "parameters": {"type": "object", "properties": {"symbol": {"type": "string"}},
                                     "required": ["symbol"]}}}]})
        calls = result["choices"][0]["message"].get("tool_calls", [])
        valid = (len(calls) == 1 and calls[0]["function"]["name"] == "lookup" and
                 json.loads(calls[0]["function"]["arguments"]) == {"symbol": "UsbDetachPolicy"})
        print(f"tool_call={valid} seconds={time.monotonic()-start:.2f}", result.get("usage"))
        if not valid:
            raise SystemExit("Invalid tool call")


if __name__ == "__main__":
    probe()
