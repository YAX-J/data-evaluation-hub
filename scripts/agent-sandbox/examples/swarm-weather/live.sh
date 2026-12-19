# 由 smoke.sh 在真实模型模式加载。模型、Agent 和公网天气请求分属不同网络。
: "${SWARM_MODEL_NETWORK:?需要指定已有的模型内部网络，模型别名为 qwen}"
: "${HUB_LLM_UPSTREAM_API_KEY:?需要在当前进程配置模型服务令牌}"
test "$(docker network inspect "$SWARM_MODEL_NETWORK" --format '{{.Internal}}')" = true
gateway="$prefix-weather"
publish=(-p 127.0.0.1:18090:8091)
if [[ -n "${SWARM_HUB_NETWORK:-}" ]]; then
    bridge=$(docker network inspect "$SWARM_HUB_NETWORK" --format '{{(index .IPAM.Config 0).Gateway}}')
    python3 -I -c 'import ipaddress, sys
ip = ipaddress.IPv4Address(sys.argv[1])
if not any(ip in ipaddress.ip_network(net) for net in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")):
    raise ValueError("仅允许内网网桥地址")' "$bridge"
    publish+=(-p "$bridge:18090:8091")
fi
docker network create --internal "$prefix-int" >/dev/null
docker network create "$prefix-out" >/dev/null
HUB_SANDBOX_LLM_TOKEN=$(openssl rand -hex 32)
HUB_PROXY_INTERNAL_TOKEN=$(openssl rand -hex 32)
export HUB_SANDBOX_LLM_TOKEN HUB_PROXY_INTERNAL_TOKEN
common=(--read-only --cap-drop=ALL --security-opt=no-new-privileges --pids-limit=64)
docker run -d --name "$proxy" --network "$prefix-int" --network-alias proxy \
    "${common[@]}" --cpus=0.5 --memory=256m -e HUB_LLM_UPSTREAM_API_KEY \
    -e HUB_SANDBOX_LLM_TOKEN -e HUB_PROXY_INTERNAL_TOKEN \
    -e HUB_LLM_UPSTREAM_URL=http://qwen:8080/v1 -e HUB_LLM_ALLOWED_MODEL=qwen2.5-1.5b-instruct \
    -e HUB_MAX_CALLS_PER_SAMPLE=3 -e HUB_MAX_TOKENS_PER_SAMPLE=4096 \
    -e HUB_AGENT_BRIDGE_URL="http://$agent:8080" -e HUB_AGENT_TIMEOUT_SECONDS=45 "$proxy" >/dev/null
docker network connect "$SWARM_MODEL_NETWORK" "$proxy"
docker run -d --name "$agent" --network "$prefix-int" "${common[@]}" --user 65534:65534 \
    --cpus=1 --memory=512m --memory-swap=512m --tmpfs /tmp:rw,noexec,nosuid,nodev,size=64m \
    -e HUB_AGENT_ENTRY_TYPE=python-callable -e HUB_AGENT_ENTRY=live_entry:solve \
    -e HUB_AGENT_ROOT=/workspace/repo -e HUB_LLM_PROXY_URL=http://proxy:18080 \
    -e HUB_SANDBOX_LLM_TOKEN -e HUB_PROXY_INTERNAL_TOKEN -e HUB_SAMPLE_TIMEOUT_SECONDS=30 "$agent" >/dev/null
docker run -d --name "$gateway" --network "$prefix-out" "${common[@]}" --user 65534:65534 \
    --cpus=0.5 --memory=256m "${publish[@]}" -v "$here/weather_gateway.py:/gateway.py:ro" \
    python:3.12-slim python -IBu /gateway.py >/dev/null
docker network connect --alias weather "$prefix-int" "$gateway"
origin=http://127.0.0.1:18090
for attempt in {1..15}; do
    if curl --noproxy '*' -fs --max-time 3 "$origin/health" >/dev/null; then break; fi
    sleep 1
done
curl --noproxy '*' -fsS --max-time 3 "$origin/health" >/dev/null
docker exec "$agent" python -IB -c '
import os
assert os.geteuid() == 65534 and "HUB_LLM_UPSTREAM_API_KEY" not in os.environ
assert not any(line.split()[1] == "00000000" for line in open("/proc/net/route").readlines()[1:])
'
echo "READY $gateway"
if [[ "$mode" == --serve-live ]]; then
    # 保持在前台，调用方可提前终止。退出时先导出证据再删除本次资源。
    for second in {1..600}; do sleep 1; done
else
    for city in Beijing Paris Tokyo; do
        curl --noproxy '*' -fsS --max-time 40 -H 'Content-Type: application/json' \
            -d "{\"prompt\":\"Weather in $city?\"}" "$origin/predict" >/dev/null
    done
    docker logs "$gateway" | python3 -I -c '
import json, sys
rows = [json.loads(s) for s in sys.stdin]
if len(rows) != 3 or not all(row["passed"] for row in rows):
    raise SystemExit("天气核验未通过，详见逐次证据")'
fi
