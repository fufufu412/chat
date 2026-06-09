#!/usr/bin/env python3
import argparse
import json
import os
import subprocess
import sys
import time


def _load_api_key():
    """从环境变量或 .env 文件读取 API Key（多路径尝试）"""
    key = os.environ.get("NEWSDATA_API_KEY", "").strip()
    if key:
        return key
    # 尝试从脚本同目录或 Termux home 下的 .env 文件读取
    script_dir = os.path.dirname(os.path.abspath(__file__))
    for path in [
        os.path.join(script_dir, ".env"),
        os.path.expanduser("~/.chatapp_skills/.env"),
        os.path.expanduser("~/.env"),
    ]:
        try:
            with open(path) as f:
                for line in f:
                    line = line.strip()
                    if line.startswith("NEWSDATA_API_KEY="):
                        val = line.split("=", 1)[1].strip().strip("'\"")
                        if val:
                            return val
        except FileNotFoundError:
            continue
    # 最终兜底：硬编码（与 NewsUtils.kt 一致）
    return "pub_f85732d14f4749f39d43d46b79f913b7"


NEWSDATA_API_KEY = _load_api_key()

# 类别映射
CATEGORY_MAP = {
    "latest": "top",
    "sports": "sports",
    "tech": "technology",
    "entertainment": "entertainment",
    "health": "health",
    "business": "business",
}

CATEGORY_CN = {
    "latest": "最新",
    "sports": "体育",
    "tech": "科技",
    "entertainment": "娱乐",
    "health": "健康",
    "business": "财经",
}


def _curl_get(url: str, timeout: int = 15) -> dict:
    """使用 curl 发送 GET 请求"""
    result = subprocess.run(
        [
            "curl", "-s", "-m", str(timeout), "-L",
            "-H", "User-Agent: Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36",
            "-w", "\n%{http_code}",
            url
        ],
        capture_output=True, text=True, timeout=timeout + 5
    )
    if result.returncode != 0:
        raise Exception(f"curl 失败 (exit={result.returncode})")

    lines = result.stdout.rsplit("\n", 1)
    if len(lines) == 2:
        body, http_code = lines
    else:
        body, http_code = result.stdout, "unknown"

    if http_code.strip() != "200":
        raise Exception(f"HTTP {http_code}: {body[:200]}")
    if not body.strip():
        raise Exception("curl 返回空响应")
    return json.loads(body)


def fetch_from_newsdata(category: str, limit: int, retries: int = 2) -> list:
    """从 newsdata.io 获取新闻（优先），使用 curl 请求"""
    if not NEWSDATA_API_KEY:
        return []
    api_category = CATEGORY_MAP.get(category, "top")
    url = f"https://newsdata.io/api/1/latest?apikey={NEWSDATA_API_KEY}&country=cn&language=zh&category={api_category}&size={limit}"

    for attempt in range(1, retries + 1):
        try:
            data = _curl_get(url, timeout=15)
            articles = data.get("results", [])
            return [
                {
                    "title": a.get("title", ""),
                    "description": a.get("description", ""),
                    "source": a.get("source_name", ""),
                    "url": a.get("link", ""),
                    "publishedAt": a.get("pubDate", ""),
                }
                for a in articles[:limit]
            ]
        except Exception as e:
            if attempt < retries:
                time.sleep(2)
            else:
                print(f"newsdata.io 请求失败: {e}", file=sys.stderr)
                return []
    return None


def fetch_news(category: str, limit: int) -> list:
    """按优先级尝试多个 API"""
    # 优先 newsdata.io
    articles = fetch_from_newsdata(category, limit)
    if articles:
        return articles

    # 无 API Key 或请求失败，使用模拟数据
    return []


def filter_by_keyword(articles: list, keyword: str) -> list:
    """按关键词过滤新闻"""
    keyword_lower = keyword.lower()
    return [
        a for a in articles
        if keyword_lower in a.get("title", "").lower()
           or keyword_lower in a.get("description", "").lower()
    ]


def format_output(articles: list, category: str) -> str:
    """格式化输出"""
    if not articles:
        return "未找到相关新闻"

    category_cn = CATEGORY_CN.get(category, category)
    lines = [f"## {category_cn}新闻\n"]

    for i, article in enumerate(articles, 1):
        title = article.get("title", "无标题")
        source = article.get("source", "未知来源")
        desc = article.get("description", "")
        lines.append(f"**{i}. {title}**")
        lines.append(f"   来源: {source}")
        if desc:
            lines.append(f"   {desc}")
        lines.append("")

    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description="新闻获取与过滤脚本")
    parser.add_argument("--category", "-c", default="latest",
                        choices=CATEGORY_MAP.keys(),
                        help="新闻类别")
    parser.add_argument("--limit", "-l", type=int, default=5,
                        help="返回条数")
    parser.add_argument("--keyword", "-k", default="",
                        help="关键词过滤")
    parser.add_argument("--json", "-j", action="store_true",
                        help="输出 JSON 格式")
    args = parser.parse_args()

    # 获取新闻（优先 API，降级到模拟数据）
    articles = fetch_news(args.category, args.limit)
    if not articles:
        # 检查是否有 API Key
        has_key = bool(NEWSDATA_API_KEY)
        if not has_key:
            print("提示: 未配置 API Key，使用模拟数据。请在 .env 文件中设置 NEWSDATA_API_KEY", file=sys.stderr)

    # 关键词过滤
    if args.keyword:
        articles = filter_by_keyword(articles, args.keyword)

    # 输出
    if args.json:
        print(json.dumps(articles, ensure_ascii=False, indent=2))
    else:
        print(format_output(articles, args.category))


if __name__ == "__main__":
    main()
