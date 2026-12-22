"""Exercise the stand with isolated fake tools, without a phone or real adb."""
import os
from pathlib import Path
import shutil
import subprocess

import pytest


@pytest.mark.parametrize("prepare", [True, False])
def test_linux_stand(tmp_path, prepare):
    bench = tmp_path / "bench"
    bench.mkdir()
    script = bench / "stand.sh"
    shutil.copyfile(Path(__file__).resolve().parents[1] / "stand.sh", script)
    apk = tmp_path / "android/app/build/outputs/apk/smoke/app-smoke.apk"
    apk.parent.mkdir(parents=True)
    apk.write_text("test")
    tools = tmp_path / "bin"
    tools.mkdir()
    # Do not inherit system paths. Only these programs can run in the subprocess.
    for name in ("bash", "dirname", "date", "grep", "sleep", "mkdir", "tr", "sed"):
        (tools / name).symlink_to(shutil.which(name))
    adb = tools / "adb"
    adb.write_text("""#!/bin/bash
echo "$*" >>"$TRACE"
case "$1" in
    get-state) echo device ;;
    shell) if [[ $2 == am && $3 == start-foreground-service ]]; then : >"$READY"; fi ;;
esac
""")
    emulator = tools / "emulator"
    emulator.write_text("""#!/bin/bash
[[ $2 == --help ]] && exit 0
echo "$*" >>"$TRACE"
while [[ $# -gt 0 && $1 != --out ]]; do shift; done
echo 'listening on 127.0.0.1:7240' >"$2/carlife_hu.log"
for ((i=0; i<100; i++)); do
    [[ -f $READY ]] && exit 0
    sleep 0.05
done
exit 1
""")
    for exe in (adb, emulator):
        exe.chmod(0o700)
    trace = tmp_path / "trace"
    env = dict(PATH=str(tools), PYTHON=str(emulator), TRACE=str(trace), READY=str(tmp_path / "ready"))
    args = ["bash", str(script), "--out", str(tmp_path / "output dir")]
    args += ["--prepare-only"] if prepare else ["--hu", "mazda", "--no-view", "--", "--touch-test"]
    subprocess.run(args, env=env, check=True, timeout=15)
    log = trace.read_text()
    assert "install -r " in log and "reverse tcp:7240 tcp:7240" in log
    if prepare:
        assert "start-foreground-service" not in log
    else:
        assert "--size 1728x648 --hu mazda --touch-test" in log
        assert "start-foreground-service" in log and "--ei debug_tcp 7240" in log
        assert "reverse --remove tcp:7240" in log
