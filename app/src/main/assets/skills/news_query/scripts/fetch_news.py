#!/usr/bin/env python3
import argparse
import json
import os
import subprocess
import sys
import time

NEWSDATA_API_KEY = os.environ.get("NEWSDATA_API_KEY", "").strip()

# 类别映射：用户输入 → newsdata.io API category
CATEGORY_MAP = {
    "latest": "top",
    "breaking": "breaking",
    "business": "business",
    "crime": "crime",
    "domestic": "domestic",
    "education": "education",
    "entertainment": "entertainment",
    "environment": "environment",
    "food": "food",
    "health": "health",
    "lifestyle": "lifestyle",
    "politics": "politics",
    "science": "science",
    "sports": "sports",
    "tech": "technology",
    "top": "top",
    "tourism": "tourism",
    "world": "world",
    "other": "other",
}

CATEGORY_CN = {
    "latest": "最新",
    "breaking": "突发",
    "business": "财经",
    "crime": "犯罪",
    "domestic": "国内",
    "education": "教育",
    "entertainment": "娱乐",
    "environment": "环境",
    "food": "美食",
    "health": "健康",
    "lifestyle": "生活",
    "politics": "政治",
    "science": "科学",
    "sports": "体育",
    "tech": "科技",
    "top": "头条",
    "tourism": "旅游",
    "world": "国际",
    "other": "其他",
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
    # newsdata.io 免费版 size 上限为 10
    api_size = min(limit, 10)
    url = f"https://newsdata.io/api/1/latest?apikey={NEWSDATA_API_KEY}&country=cn&language=zh&category={api_category}&size={api_size}"

    for attempt in range(1, retries + 1):
        try:
            data = _curl_get(url, timeout=15)
            articles = data.get("results", [])
            return [
                {
                    "title": a.get("title") or "",
                    "source": a.get("source_name") or "",
                    "publishedAt": a.get("pubDate") or "",
                    "url": a.get("link") or "",
                }
                for a in articles[:limit]
            ]
        except Exception as e:
            if attempt < retries:
                time.sleep(2)
            else:
                print(f"newsdata.io 请求失败: {e}", file=sys.stderr)
                return []

def fetch_news(category: str, limit: int) -> list:
    """按优先级尝试多个 API"""
    articles = fetch_from_newsdata(category, limit)
    if articles:
        return articles
    return []


def filter_by_keyword(articles: list, keyword: str) -> list:
    """按关键词过滤新闻"""
    keyword_lower = keyword.lower()
    return [
        a for a in articles
        if keyword_lower in (a.get("title") or "").lower()
    ]


def format_output(articles: list, category: str) -> str:
    """格式化输出"""
    if not articles:
        return "未找到相关新闻"

    category_cn = CATEGORY_CN.get(category, category)
    lines = [f"## {category_cn}新闻\n"]

    for i, article in enumerate(articles, 1):
        title = article.get("title") or "无标题"
        source = article.get("source") or "未知来源"
        pub = article.get("publishedAt") or ""
        lines.append(f"**{i}. {title}**")
        lines.append(f"   来源: {source}" + (f"  |  {pub}" if pub else ""))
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
    args = parser.parse_args()

    # 获取新闻
    articles = fetch_news(args.category, args.limit)
    if not articles:
        has_key = bool(NEWSDATA_API_KEY)
        if not has_key:
            print("提示: 未配置 API Key，请在 .env 文件中设置 NEWSDATA_API_KEY", file=sys.stderr)

    # 关键词过滤
    if args.keyword:
        articles = filter_by_keyword(articles, args.keyword)

    # 输出
    print(format_output(articles, args.category))


if __name__ == "__main__":
    main()
