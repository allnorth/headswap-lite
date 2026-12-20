"""Write only launcher-owned files. Cordis accepts JSON as a YAML document."""
import hashlib
import json
import os
from pathlib import Path
from probe import HOST, MODEL, URL

root = Path(__file__).resolve().parents[2]
ident = hashlib.sha256(str(root).encode()).hexdigest()[:12]
state = Path.home() / ".local/state/headswap" / ident
window = int(os.getenv("HEADSWAP_CONTEXT", "65536"))
effort = os.getenv("HEADSWAP_EFFORT", "low")
if not 16384 <= window <= 163840 or effort not in ("low", "high", "xhigh"):
    raise SystemExit("Expected context 16384..163840 and effort low/high/xhigh")
state = state / f"{HOST}-{URL.rsplit(':', 1)[1]}-{window}-{effort}"
qwen = state / "qwen"
qwen.mkdir(parents=True, exist_ok=True)
skills = qwen / "skills"
if not skills.exists():
    skills.symlink_to(root / ".agents/skills", target_is_directory=True)
server = {"command": str(root / ".venv-headswap/bin/python"),
          "args": [str(root / "dev/mcp/server.py")], "cwd": str(root)}
provider = {"id": MODEL, "baseUrl": URL + "/v1", "envKey": "HEADSWAP_LOCAL_AUTH",
            "generationConfig": {"contextWindowSize": window, "max_tokens": 8192,
                                 "extra_body": {"reasoning_effort": effort}}}
settings = {
    "security": {"auth": {"selectedType": "openai"}},
    "model": {"name": MODEL}, "modelProviders": {"openai": [provider]},
    "mcpServers": {"headswap": server},
    "context": {"fileName": ["AGENTS.md"]},
    "telemetry": {"enabled": False},
}
patch = [
    {"id": "llm-pi-ai", "config": {"providers": {"splash": {
        "api": "openai-completions", "baseURL": URL + "/v1",
        "apiKeyEnv": "HEADSWAP_LOCAL_AUTH",
        "models": [{"id": MODEL, "contextWindow": window, "maxTokens": 8192,
                    "input": ["text", "image"], "reasoningEfforts":
                    {k: k for k in ("low", "high", "xhigh")}}]}}}},
    {"id": "agent-default-model", "config": {
        "provider": "splash", "model": MODEL, "reasoningEffort": effort}},
    {"insert": [{"id": "headswap-dev-mcp", "name": "@deepseek-ai/dsh-mcp-client",
                 "config": dict(server, transport="stdio", serverName="headswap",
                                failOnStartupError=True, startupTimeoutMs=20000)}]},
]
for path, value in [(qwen / "settings.json", settings), (state / "splash.patch.yml", patch)]:
    path.write_text(json.dumps(value, indent=2) + "\n")
print(state)
