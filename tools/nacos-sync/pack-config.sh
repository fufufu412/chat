#!/usr/bin/env bash
#
# Linux/macOS 一键打包 + 上传 Nacos
# 实际逻辑已抽到 pack.py，这里只做命令调度
#
# 用法：
#   ./tools/nacos-sync/pack-config.sh                       # 仅打包
#   NACOS_SERVER=host:port ./tools/nacos-sync/pack-config.sh --upload

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# 跨平台 Python 选择
if command -v python3 >/dev/null 2>&1; then
    PY=python3
elif command -v py >/dev/null 2>&1; then
    PY=py
elif command -v python >/dev/null 2>&1; then
    PY=python
else
    echo "ERROR: 未找到 python3 / py / python" >&2
    exit 1
fi

"$PY" "$SCRIPT_DIR/pack.py"

if [[ "${1:-}" == "--upload" ]]; then
    SERVER="${NACOS_SERVER:-39.106.125.131:8848}"
    GROUP="DEFAULT_GROUP"
    NAMESPACE="public"
    PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
    DIST_DIR="$PROJECT_ROOT/dist/nacos-config"

    echo ""
    echo "==> 上传至 Nacos: $SERVER (namespace=$NAMESPACE, group=$GROUP)"
    shopt -s nullglob
    files=("$DIST_DIR"/chat-prompts.*.json "$DIST_DIR"/chat-models.*.json)
    for file in "${files[@]}"; do
        dataId=$(basename "$file" .json)
        curl -sS -X POST \
            "http://$SERVER/nacos/v1/cs/configs" \
            -d "dataId=$dataId" \
            -d "group=$GROUP" \
            -d "tenant=$NAMESPACE" \
            --data-urlencode "content@${file}" \
            | head -c 200 > /dev/null
        echo "  uploaded $dataId"
    done
fi
