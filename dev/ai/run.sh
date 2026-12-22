#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
umask 077
prefix="$PWD/.local/agents"
export PATH="$prefix/node_modules/.bin:$PATH"
mode=${1:-doctor}
if (($#)); then shift; fi
if [[ $mode == install ]]; then
    bash dev/scripts/bootstrap.sh
    npm install --prefix "$prefix" --save-exact --no-audit --no-fund node@24.24.0
    npm install --prefix "$prefix" --save-exact --no-audit --no-fund \
        @deepseek-ai/dsh@0.3.0-rc.4 @qwen-code/qwen-code@0.30.8
    mode=doctor
fi
python="$PWD/.venv-headswap/bin/python"
for tool in "$python" "$prefix/node_modules/.bin/"{node,dsh,qwen}; do
    [[ -x "$tool" ]] || { echo "Run bash dev/ai/run.sh install first" >&2; exit 1; }
done
state=$("$python" dev/ai/configure.py)
export QWEN_HOME="$state/qwen" DSH_HOME="$state/dsh"
export NO_PROXY="localhost,127.0.0.1,host.internal,host.docker.internal,${NO_PROXY:-}"
export no_proxy="$NO_PROXY"
export HEADSWAP_LOCAL_AUTH=local-placeholder
patch="$state/splash.patch.yml"
case "$mode" in
    qwen) exec qwen --approval-mode default "$@" ;;
    dsh|web) exec dsh web --patch "$patch" --host 127.0.0.1 --port 3080 --no-open "$@" ;;
    headless) exec dsh headless --patch "$patch" "$@" ;;
    doctor)
        node -v
        qwen --version
        dsh --version
        for profile in headless web; do
            config=$(dsh "$profile" --patch "$patch" --dump-config)
            grep -q 'headswap-dev-mcp' <<<"$config"
            grep -q 'provider: splash' <<<"$config"
            echo "DSH $profile OK"
        done
        qwen mcp list
        "$python" dev/ai/test_mcp.py
        "$python" dev/ai/probe.py "$@" ;;
    *) echo "Use install | doctor [--bench] | qwen | dsh | web | headless" >&2; exit 2 ;;
esac
