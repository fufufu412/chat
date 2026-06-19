#!/usr/bin/env bash
#
# 把 assets/ 下的 prompts / model_context_window 拆分成 Nacos 配置
#
# 拆分规则：
# - prompts: 按 category（agent/analysis/chat/scheduler）拆 4 个 dataId
# - models: 按 provider 拆 16 个 dataId + 1 个 index dataId
#
# 生成的 Nacos dataId 与 docs/CONFIG_LAYER.md 完全对应，便于 Nacos 端单条目管理。
#
# 用法：
#   ./tools/nacos-sync/pack-config.sh                       # 仅打包到 dist/
#   NACOS_SERVER=39.106.125.131:8848 ./tools/nacos-sync/pack-config.sh --upload
#
# 依赖：python3（macOS/Linux 自带；Windows 需安装 Python 3 并加入 PATH）

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
ASSETS_DIR="$PROJECT_ROOT/app/src/main/assets"
DIST_DIR="$PROJECT_ROOT/dist/nacos-config"
NAMESPACE="public"
GROUP="DEFAULT_GROUP"

# 跨平台 Python 选择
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

# 清理旧文件（包括旧的合并版 chat-prompts.json / chat-models.json），避免遗留
rm -f "$DIST_DIR"/chat-prompts*.json "$DIST_DIR"/chat-models*.json

# ============================================================
# 1) Prompts：按 category 拆
# ============================================================
echo ""
echo "==> 打包 prompts（按 category 拆）"
"$PY" - "$ASSETS_DIR/prompts" "$DIST_DIR" <<'PY'
import json, os, sys

prompts_dir, dist_dir = sys.argv[1], sys.argv[2]

CATEGORIES = ["agent", "analysis", "chat", "scheduler"]
total = 0
for cat in CATEGORIES:
    cat_dir = os.path.join(prompts_dir, cat)
    out_path = os.path.join(dist_dir, f"chat-prompts.{cat}.json")
    templates = []
    if os.path.isdir(cat_dir):
        for name in sorted(os.listdir(cat_dir)):
            if not name.endswith("_template.json"):
                continue
            path = os.path.join(cat_dir, name)
            with open(path, "r", encoding="utf-8-sig") as f:
                try:
                    dto = json.load(f)
                    if dto.get("id") and dto.get("category"):
                        templates.append(dto)
                    else:
                        print(f"  skip {path}: missing id or category")
                except Exception as e:
                    print(f"  skip {path}: {e}")
    templates.sort(key=lambda t: t.get("id", ""))
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(templates, f, ensure_ascii=False, indent=2)
    print(f"  {cat}: {len(templates)} templates → {os.path.basename(out_path)}")
    total += len(templates)
print(f"  TOTAL: {total} templates")
PY

# ============================================================
# 2) Models：按 provider 拆 + 1 个 index
# ============================================================
echo ""
echo "==> 打包 models（按 provider 拆）"
"$PY" - "$ASSETS_DIR/model_context_window" "$DIST_DIR" <<'PY'
import json, os, sys

config_dir, dist_dir = sys.argv[1], sys.argv[2]

# 1) index.json → chat-models.index.json（只保留 providerFallback）
index_path = os.path.join(config_dir, "index.json")
out_index = os.path.join(dist_dir, "chat-models.index.json")
provider_fallback = {}
if os.path.isfile(index_path):
    with open(index_path, "r", encoding="utf-8") as f:
        idx = json.load(f)
    provider_fallback = idx.get("providerFallback", {})
with open(out_index, "w", encoding="utf-8") as f:
    json.dump({"providerFallback": provider_fallback}, f, ensure_ascii=False, indent=2)
print(f"  index: {len(provider_fallback)} providers → {os.path.basename(out_index)}")

# 2) 各 provider/models.json → chat-models.{provider}.json
total_models = 0
provider_count = 0
for entry in sorted(os.listdir(config_dir)):
    sub = os.path.join(config_dir, entry)
    if not os.path.isdir(sub):
        continue
    mp = os.path.join(sub, "models.json")
    if not os.path.isfile(mp):
        continue
    with open(mp, "r", encoding="utf-8") as f:
        models = json.load(f)
    out_path = os.path.join(dist_dir, f"chat-models.{entry}.json")
    # 排序让 diff 更友好
    sorted_models = dict(sorted(models.items()))
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(sorted_models, f, ensure_ascii=False, indent=2)
    print(f"  {entry}: {len(models)} models → {os.path.basename(out_path)}")
    total_models += len(models)
    provider_count += 1

print(f"  TOTAL: {total_models} models across {provider_count} providers")
PY

echo ""
echo "==> 打包完成。文件清单："
ls -lh "$DIST_DIR"

# ============================================================
# 3) 可选：上传到 Nacos
# ============================================================
if [[ "${1:-}" == "--upload" ]]; then
    SERVER="${NACOS_SERVER:-39.106.125.131:8848}"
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
    echo "==> 上传完成。"
fi
