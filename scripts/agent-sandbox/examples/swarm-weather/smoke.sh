#!/usr/bin/env bash
# 在 Linux Docker 中复测固定提交的 Swarm 天气示例。默认模拟上游，实时模式需另接模型。
set -euo pipefail
mode=${1:---mock}
case "$mode" in
    --mock|--live|--serve-live) ;;
    *) echo "用法：bash smoke.sh [--mock|--live|--serve-live]" >&2; exit 2 ;;
esac
docker info >/dev/null
umask 022
here=$(cd "$(dirname "$0")" && pwd)
sandbox=$(cd "$here/../.." && pwd)
sha=6af0b4caf37dca4526dfd98e9fbd8ce36e7eeb22
work=$(mktemp -d /tmp/hub-weather.XXXXXXXXXX)
prefix="hub-weather-$(openssl rand -hex 6)"
agent="$prefix-agent"
proxy="$prefix-proxy"
fixture="$prefix-fixture"
gateway=""
cleanup() {
    if [[ -n "${gateway:-}" ]]; then
        docker logs "$gateway" || true
        docker rm -f "$gateway" >/dev/null 2>&1 || true
    fi
    docker rm -f "$agent" "$proxy" "$fixture" >/dev/null 2>&1 || true
    docker network rm "$prefix-int" "$prefix-out" >/dev/null 2>&1 || true
    docker image rm "$agent" "$proxy" >/dev/null 2>&1 || true
    if [[ "$work" == /tmp/hub-weather.?????????? && -d "$work" ]]; then
        rm -rf -- "$work"
    fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM

# 可复用本机已按相同固定提交构建的两个受信镜像；始终只清理本轮的临时标签。
if [[ "$mode" != --mock && -n "${SWARM_LIVE_IMAGE:-}" ]]; then
    docker tag "$SWARM_LIVE_IMAGE" "$agent"
    docker tag "${SWARM_PROXY_IMAGE:?需要指定已构建的受控代理镜像}" "$proxy"
    source "$here/live.sh"
    exit 0
fi

git init -q "$work/upstream"
git -C "$work/upstream" fetch -q --depth=1 --no-tags https://github.com/openai/swarm.git "$sha"
test "$(git -C "$work/upstream" rev-parse FETCH_HEAD)" = "$sha"
mkdir -p "$work/agent/repo" "$work/proxy"
git -C "$work/upstream" archive FETCH_HEAD swarm examples/weather_agent/agents.py LICENSE |
    tar -x -C "$work/agent/repo"
cp "$here/weather_entry.py" "$here/live_entry.py" "$work/agent/repo/"
cp "$sandbox"/{agent_bridge.py,Dockerfile.agent} "$work/agent/"
cp "$sandbox"/{llm_proxy.py,Dockerfile.proxy} "$work/proxy/"
docker build --network none -q -t "$proxy" -f "$work/proxy/Dockerfile.proxy" "$work/proxy"
# 只下载二进制依赖。构建时断网，不执行仓库自带的安装脚本。
deps="openai==1.68.2 pydantic==2.11.7 httpx==0.28.1"
mkdir "$work/agent/repo/wheels"
docker run --rm --read-only --cap-drop=ALL --security-opt=no-new-privileges \
    --user "$(id -u):$(id -g)" --cpus=1 --memory=512m --pids-limit=64 \
    --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m -v "$work/agent/repo/wheels:/wheels" \
    python:3.12-slim python -m pip download --no-cache-dir --disable-pip-version-check \
    --only-binary=:all: --index-url "${SWARM_PYPI_INDEX:-https://pypi.org/simple}" -d /wheels $deps
docker build --network none -q -t "$agent" -f "$work/agent/Dockerfile.agent" \
    --build-arg "INSTALL_CMD=python -m pip install --no-cache-dir --no-index --find-links=wheels $deps" "$work/agent"

if [[ "$mode" != --mock ]]; then
    source "$here/live.sh"
    exit 0
fi

docker network create --internal "$prefix-int" >/dev/null
docker network create "$prefix-out" >/dev/null
HUB_SANDBOX_LLM_TOKEN=$(openssl rand -hex 32)
HUB_PROXY_INTERNAL_TOKEN=$(openssl rand -hex 32)
HUB_LLM_UPSTREAM_API_KEY=$(openssl rand -hex 32)
export HUB_SANDBOX_LLM_TOKEN HUB_PROXY_INTERNAL_TOKEN HUB_LLM_UPSTREAM_API_KEY
export FIXTURE_KEY="$HUB_LLM_UPSTREAM_API_KEY"
common=(--read-only --cap-drop=ALL --security-opt=no-new-privileges --pids-limit=64)
docker run -d --name "$fixture" --network "$prefix-out" --network-alias fixture \
    "${common[@]}" --user 65534:65534 --cpus=0.5 --memory=256m -e FIXTURE_KEY \
    -v "$here/fixture.py:/fixture.py:ro" python:3.12-slim python -IBu /fixture.py >/dev/null
docker run -d --name "$proxy" --network "$prefix-out" "${common[@]}" --cpus=0.5 --memory=256m \
    -p 127.0.0.1::18080 -e HUB_LLM_UPSTREAM_URL=http://fixture:8000/v1 -e HUB_LLM_UPSTREAM_API_KEY \
    -e HUB_SANDBOX_LLM_TOKEN -e HUB_PROXY_INTERNAL_TOKEN -e HUB_LLM_ALLOWED_MODEL=weather-fixture \
    -e HUB_MAX_CALLS_PER_SAMPLE=2 -e HUB_MAX_TOKENS_PER_SAMPLE=128 \
    -e HUB_AGENT_BRIDGE_URL="http://$agent:8080" -e HUB_AGENT_TIMEOUT_SECONDS=45 "$proxy" >/dev/null
docker network connect "$prefix-int" "$proxy"
docker run -d --name "$agent" --network "$prefix-int" "${common[@]}" --user 65534:65534 \
    --cpus=1 --memory=512m --memory-swap=512m --tmpfs /tmp:rw,noexec,nosuid,nodev,size=64m \
    -e HUB_AGENT_ENTRY_TYPE=python-callable -e HUB_AGENT_ENTRY=weather_entry:solve \
    -e HUB_AGENT_ROOT=/workspace/repo -e HUB_LLM_PROXY_URL="http://$proxy:18080" \
    -e HUB_SANDBOX_LLM_TOKEN -e HUB_PROXY_INTERNAL_TOKEN -e HUB_SAMPLE_TIMEOUT_SECONDS=30 "$agent" >/dev/null
origin="http://$(docker port "$proxy" 18080/tcp)"
for attempt in {1..15}; do
    if curl --noproxy '*' -fs --max-time 5 "$origin/health"; then break; fi
    sleep 1
done
curl --noproxy '*' -fsS --max-time 5 "$origin/health" >/dev/null
echo
python3 -I "$here/check.py" "$origin"
docker exec "$agent" python -IB -c '
import glob, os
assert not glob.glob("/tmp/hub-sample-*")
assert os.geteuid() == 65534 and "HUB_LLM_UPSTREAM_API_KEY" not in os.environ
assert not any(line.split()[1] == "00000000" for line in open("/proc/net/route").readlines()[1:])
'
docker stop -t 1 "$agent" >/dev/null
test "$(curl --noproxy '*' -s -o /dev/null -w '%{http_code}' "$origin/health")" = 503
echo "Swarm $sha 验收通过，Agent 停止后代理返回 503"
