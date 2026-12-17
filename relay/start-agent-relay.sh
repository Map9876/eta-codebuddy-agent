#!/bin/bash
# 启动 ETA 远程 Agent 控制中继（CNB 动态域名）。
# token 从环境变量 RELAY_TOKEN 读取（不落盘）；端口默认 7893。
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
PORT="${AGENT_RELAY_PORT:-7893}"
HOST="${AGENT_RELAY_HOST:-0.0.0.0}"

if [ -z "${RELAY_TOKEN:-}" ]; then
  echo "RELAY_TOKEN 未设置，跳过 ETA agent relay" >&2
  exit 0
fi

if curl -s --max-time 2 "http://127.0.0.1:$PORT/health" 2>/dev/null | grep -q '"ok"'; then
  echo "ETA agent relay 已在 $PORT 运行"
  exit 0
fi

cd "$DIR"
RELAY_TOKEN="$RELAY_TOKEN" PORT="$PORT" HOST="$HOST" \
  nohup node agent-relay.js >> /tmp/eta-agent-relay.log 2>&1 < /dev/null &
echo "ETA agent relay 已启动于 $PORT (域名 $(echo "${CNB_VSCODE_PROXY_URI:-}" | sed -E "s#\{\{port\}\}#$PORT#"))"
