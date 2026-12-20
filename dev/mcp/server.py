"""Small, read-only project tools. No user-supplied paths or shell commands."""
from collections import Counter
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

from mcp.server.fastmcp import FastMCP

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "android/app/build"
mcp = FastMCP("headswap-dev")


def run(*args):
    proc = subprocess.run(args, cwd=ROOT, capture_output=True, text=True, timeout=15)
    if proc.returncode:
        raise RuntimeError(f"{args[0]} exited {proc.returncode}")
    return proc.stdout


@mcp.tool()
def project_status() -> str:
    """Current Git revision, branch, pending paths and local SDK availability."""
    import os
    sdk = Path(os.environ.get("ANDROID_HOME", "/opt/android-sdk"))
    packages = {p: (sdk / p).is_file() for p in
                ("platforms/android-37.0/android.jar", "build-tools/36.0.0/aapt2")}
    status = run("git", "--no-optional-locks", "status", "--short", "--branch")
    return f"{run('git', 'rev-parse', '--short', 'HEAD').strip()} SDK {packages}\n{status[:1600]}"


@mcp.tool()
def symbol_files(symbol: str) -> str:
    """Find a Kotlin, Java or Python identifier in tracked sources. Returns paths and line numbers."""
    if not re.fullmatch(r"[a-zA-Z_][a-zA-Z0-9_]{2,79}", symbol):
        return "Use one identifier of 3-80 characters."
    p = subprocess.run(["git", "grep", "-n", "-I", "-w", "-F", symbol, "--",
                        "android/app/src/*.kt", "android/app/src/*.java",
                        "android/app/src/*/AndroidManifest.xml", "pc-headunit/*.py"],
                       cwd=ROOT, text=True, capture_output=True, timeout=15)
    if p.returncode not in (0, 1):
        raise RuntimeError("git grep failed")
    hits = {}
    for line in p.stdout.splitlines():
        path, number, *_ = line.split(":", 2)
        hits.setdefault(path, []).append(number)
    rows = [f"{path}:{','.join(nums[:5])}" for path, nums in hits.items()]
    return f"{len(rows)} files, first 24 shown\n" + "\n".join(rows[:24])[:2600]


@mcp.tool()
def android_reports() -> str:
    """Summarize local JUnit and lint XML, which can predate the current checkout."""
    tests, lint = Counter(), Counter()
    failures = []
    for path in (BUILD / "test-results/testDebugUnitTest").glob("TEST-*.xml"):
        suite = ET.parse(path).getroot()
        for key in ("tests", "skipped", "failures", "errors"):
            tests[key] += int(suite.get(key, 0))
        if int(suite.get("failures", 0)) or int(suite.get("errors", 0)):
            failures.append(path.stem[:120])
    report = BUILD / "reports/lint-results-debug.xml"
    if report.is_file():
        for issue in ET.parse(report).findall("issue"):
            if issue.get("severity") in ("Fatal", "Error"):
                lint[issue.get("id")] += 1
    return (f"Cached reports only. JUnit {dict(tests) or 'missing'}, failed suites {failures[:6]}. "
            f"Lint errors {dict(lint) if report.is_file() else 'missing'}")[:1600]


if __name__ == "__main__":
    mcp.run(transport="stdio")
