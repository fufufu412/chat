#!/usr/bin/env bash
#
# 把 assets/ 下的 prompts / model_context_window 打包成 Nacos 配置 JSON
#
# 用法：
#   ./tools/nacos-sync/pack-config.sh                       # 仅打包到 dist/
#   NACOS_SERVER=39.106.125.131:8848 ./tools/nacos-sync/pack-config.sh --upload
#
# 依赖：python3（macOS/Linux 自带；Windows 需安装 Python 3 并加入 PATH）
# 不上传时只生成 dist/chat-prompts.json 与 dist/chat-models.json，方便人工检查后通过
# Nacos 控制台 / OpenAPI 上传。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
ASSETS_DIR="$PROJECT_ROOT/app/src/main/assets"
DIST_DIR="$PROJECT_ROOT/dist/nacos-config"
NAMESPACE="public"
GROUP="DEFAULT_GROUP"

# 跨平台 Python 选择：macOS/Linux 优先 python3，Windows 回落 py launcher
if command -v python3 >/dev/null 2>&1; then
    PY=python3
elif command -v py >/dev/null 2>&1; then
    PY=py
elif command -v python >/dev/null 2>&1; then
    PY=python
else
    echo "ERROR: 未找到 python3 / py / python，请先安装 Python 3" >&2
    exit 1
fi
echo "==> 使用 Python: $($PY --version 2>&1)"

mkdir -p "$DIST_DIR"

echo "==> 打包 prompts → $DIST_DIR/chat-prompts.json"
"$PY" - "$ASSETS_DIR/prompts" "$DIST_DIR/chat-prompts.json" <<'PY'
import json, os, sys

prompts_dir, out_path = sys.argv[1], sys.argv[2]
templates = []
for root, _, files in os.walk(prompts_dir):
    for name in files:
        if not name.endswith("_template.json"):
            continue
        path = os.path.join(root, name)
        # 用 utf-8-sig 兼容部分历史文件的 BOM
        with open(path, "r", encoding="utf-8-sig") as f:
            try:
                dto = json.load(f)
                if dto.get("id") and dto.get("category"):
                    templates.append(dto)
                else:
                    print(f"  skip {path}: missing id or category")
            except Exception as e:
                print(f"  skip {path}: {e}")
templates.sort(key=lambda t: (t.get("category", ""), t.get("id", "")))
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(templates, f, ensure_ascii=False, indent=2)
print(f"  packed {len(templates)} templates")
PY

echo "==> 打包 models → $DIST_DIR/chat-models.json"
"$PY" - "$ASSETS_DIR/model_context_window" "$DIST_DIR/chat-models.json" <<'PY'
import json, os, sys

config_dir, out_path = sys.argv[1], sys.argv[2]
exact_map = {}
provider_fallback = {}

# 1. providerFallback from index.json
index_path = os.path.join(config_dir, "index.json")
if os.path.isfile(index_path):
    with open(index_path, "r", encoding="utf-8") as f:
        idx = json.load(f)
    provider_fallback.update(idx.get("providerFallback", {}))

# 2. exactMap from each provider/models.json
for entry in sorted(os.listdir(config_dir)):
    sub = os.path.join(config_dir, entry)
    if not os.path.isdir(sub):
        continue
    mp = os.path.join(sub, "models.json")
    if not os.path.isfile(mp):
        continue
    with open(mp, "r", encoding="utf-8") as f:
        models = json.load(f)
    exact_map.update(models)

out = {"exactMap": exact_map, "providerFallback": provider_fallback}
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
print(f"  packed {len(exact_map)} models, {len(provider_fallback)} provider fallbacks")
PY

echo ""
echo "==> 打包完成。文件清单："
ls -lh "$DIST_DIR"

# 可选：上传到 Nacos
if [[ "${1:-}" == "--upload" ]]; then
    SERVER="${NACOS_SERVER:-39.106.125.131:8848}"
    echo ""
    echo "==> 上传至 Nacos: $SERVER (namespace=$NAMESPACE, group=$GROUP)"
    for dataId in chat-prompts chat-models; do
        file="$DIST_DIR/$dataId.json"
        if [[ ! -f "$file" ]]; then
            echo "  skip $dataId: file missing"
            continue
        fi
        curl -sS -X POST \
            "http://$SERVER/nacos/v1/cs/configs" \
            -d "dataId=$dataId" \
            -d "group=$GROUP" \
            -d "tenant=$NAMESPACE" \
            -d "content=$(cat "$file")" \
            | head -c 200
        echo ""
        echo "  uploaded $dataId"
    done
fi
