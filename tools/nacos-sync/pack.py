#!/usr/bin/env python3
"""
把 assets/ 下的 prompts / model_context_window 拆分成 Nacos 配置

拆分规则：
- prompts: 按 category（agent/analysis/chat/scheduler）拆 4 个 dataId
- models: 按 provider 拆 15 个 dataId + 1 个 index dataId

用法：
    py tools/nacos-sync/pack.py                       # 仅打包到 dist/
"""

import json
import os
import sys
from pathlib import Path

PROMPT_CATEGORIES = ["agent", "analysis", "chat", "scheduler"]


def pack_prompts(prompts_dir: Path, dist_dir: Path) -> int:
    """按 category 拆分 prompts，返回总条数"""
    total = 0
    for cat in PROMPT_CATEGORIES:
        cat_dir = prompts_dir / cat
        out_path = dist_dir / f"chat-prompts.{cat}.json"
        templates = []
        if cat_dir.is_dir():
            for name in sorted(cat_dir.iterdir()):
                if not name.name.endswith("_template.json"):
                    continue
                with open(name, "r", encoding="utf-8-sig") as f:
                    try:
                        dto = json.load(f)
                        if dto.get("id") and dto.get("category"):
                            templates.append(dto)
                        else:
                            print(f"  skip {name}: missing id or category")
                    except Exception as e:
                        print(f"  skip {name}: {e}")
        templates.sort(key=lambda t: t.get("id", ""))
        with open(out_path, "w", encoding="utf-8") as f:
            json.dump(templates, f, ensure_ascii=False, indent=2)
        print(f"  {cat}: {len(templates)} templates -> {out_path.name}")
        total += len(templates)
    return total


def pack_models(config_dir: Path, dist_dir: Path) -> tuple:
    """按 provider 拆分 models + 1 个 index，返回 (总模型数, provider 数)"""
    # 1) index.json -> chat-models.index.json
    index_path = config_dir / "index.json"
    out_index = dist_dir / "chat-models.index.json"
    provider_fallback = {}
    if index_path.is_file():
        with open(index_path, "r", encoding="utf-8") as f:
            idx = json.load(f)
        provider_fallback = idx.get("providerFallback", {})
    with open(out_index, "w", encoding="utf-8") as f:
        json.dump({"providerFallback": provider_fallback}, f, ensure_ascii=False, indent=2)
    print(f"  index: {len(provider_fallback)} providers -> {out_index.name}")

    # 2) 各 provider/models.json -> chat-models.{provider}.json
    total_models = 0
    provider_count = 0
    for entry in sorted(config_dir.iterdir()):
        if not entry.is_dir():
            continue
        mp = entry / "models.json"
        if not mp.is_file():
            continue
        with open(mp, "r", encoding="utf-8") as f:
            models = json.load(f)
        out_path = dist_dir / f"chat-models.{entry.name}.json"
        sorted_models = dict(sorted(models.items()))
        with open(out_path, "w", encoding="utf-8") as f:
            json.dump(sorted_models, f, ensure_ascii=False, indent=2)
        print(f"  {entry.name}: {len(models)} models -> {out_path.name}")
        total_models += len(models)
        provider_count += 1

    return total_models, provider_count


def main():
    project_root = Path(__file__).resolve().parent.parent.parent
    assets_dir = project_root / "app" / "src" / "main" / "assets"
    dist_dir = project_root / "dist" / "nacos-config"
    dist_dir.mkdir(parents=True, exist_ok=True)

    # 清理旧文件（包括合并版 chat-prompts.json / chat-models.json）
    for f in dist_dir.glob("chat-prompts*.json"):
        f.unlink()
    for f in dist_dir.glob("chat-models*.json"):
        f.unlink()

    print("==> 打包 prompts（按 category 拆）")
    prompt_total = pack_prompts(assets_dir / "prompts", dist_dir)
    print(f"  TOTAL: {prompt_total} templates")

    print("")
    print("==> 打包 models（按 provider 拆）")
    model_total, provider_count = pack_models(assets_dir / "model_context_window", dist_dir)
    print(f"  TOTAL: {model_total} models across {provider_count} providers")

    print("")
    print("==> 打包完成。")


if __name__ == "__main__":
    main()
