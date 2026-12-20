"""Test the actual stdio protocol, including rejected search input."""
import asyncio
from pathlib import Path
import sys
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def check():
    server = Path(__file__).resolve().parents[1] / "mcp/server.py"
    params = StdioServerParameters(command=sys.executable, args=[str(server)])
    async with stdio_client(params) as (reader, writer):
        async with ClientSession(reader, writer) as session:
            await session.initialize()
            names = {t.name for t in (await session.list_tools()).tools}
            assert names == {"project_status", "symbol_files", "android_reports"}
            for name in sorted(names):
                args = {"symbol": "BridgeService"} if name == "symbol_files" else {}
                result = await session.call_tool(name, args)
                assert not result.isError and result.content
                if args:
                    assert "BridgeService.kt" in result.content[0].text
                print("MCP OK", name)
            bad = await session.call_tool("symbol_files", {"symbol": "../private"})
            assert "Use one identifier" in bad.content[0].text


if __name__ == "__main__":
    asyncio.run(asyncio.wait_for(check(), timeout=30))
