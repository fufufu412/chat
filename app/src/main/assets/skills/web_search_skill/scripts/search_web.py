#!/usr/bin/env python3
# -*- coding: utf-8 -*-

"""
DuckDuckGo RAG 检索流程

完整流程:
  DuckDuckGo 搜索 → 取前 20 条 → 抓取正文 → 过滤垃圾页
    → Embedding 召回 → BGE-Reranker → Top K

依赖:
  pip install beautifulsoup4 sentence-transformers FlagEmbedding

用法:
  python search_web.py "Qwen Agent"
  python search_web.py "DDPG温控系统" --limit 3
"""

import argparse
import datetime
import re
import subprocess
import sys
import traceback
import urllib.parse
from pathlib import Path

try:
    from bs4 import BeautifulSoup
except ImportError:
    print("请安装 beautifulsoup4 sentence-transformers FlagEmbedding")
    print("pip install beautifulsoup4 sentence-transformers FlagEmbedding")
    sys.exit(1)


# ===== 常量 =====

UA = (
    "Mozilla/5.0 (Linux; Android 14) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/120.0.0.0 Safari/537.36"
)

TIMEOUT = 15
MAX_CONTENT = 1000

BASE_URL = "https://html.duckduckgo.com/html/"

# 流程阈值
FETCH_TOP_N = 20  # 从搜索结果抓正文的数量
RETURN_TOP_K = 5  # 最终返回条数
MIN_CONTENT_LEN = 200  # 垃圾页过滤：正文长度阈值

# 模型名称
EMBED_MODEL = "BAAI/bge-small-zh-v1.5"
RERANK_MODEL = "BAAI/bge-reranker-base"

# 启发式垃圾页黑词（文本/URL 中包含即判定为垃圾）
JUNK_TEXT_KEYWORDS = (
    "advertisement", "sponsored", "推广", "广告",
    "立即下载", "立即注册", "扫码下载",
    "404 not found", "页面不存在", "page not found",
    "access denied", "forbidden",
)

JUNK_URL_KEYWORDS = (
    "ad.", "ads.", "/ads/", "doubleclick", "googlesyndication",
)


# ===== 错误日志 =====

# Termux home 下的固定路径，子 agent 可用 readFile 读取完整堆栈
ERROR_LOG_PATH = Path.home() / ".chatapp_skills" / "web_search_skill" / "last_error.txt"


def _write_error_log(phase: str, exc: BaseException) -> None:
    """把错误详情（含完整 traceback）写入文件，便于子 agent 用 readFile 读取。

    写文件本身失败时静默忽略：不能因为日志失败让原始错误信息丢失。
    """
    try:
        ERROR_LOG_PATH.parent.mkdir(parents=True, exist_ok=True)
        content = (
            "=== Web Search Error ===\n"
            f"Time: {datetime.datetime.now().isoformat(timespec='seconds')}\n"
            f"Phase: {phase}\n"
            f"Type: {type(exc).__name__}\n"
            f"Message: {exc}\n"
            "\n--- Traceback ---\n"
            f"{traceback.format_exc()}"
        )
        ERROR_LOG_PATH.write_text(content, encoding="utf-8")
    except Exception:
        # 日志写入失败也不能掩盖原始错误
        pass


# ===== Lazy-loaded 模型 =====

_embed_model = None
_rerank_model = None


def _get_embed_model():
    """延迟加载 Embedding 模型（首次调用时初始化）"""
    global _embed_model
    if _embed_model is None:
        try:
            from sentence_transformers import SentenceTransformer
        except ImportError:
            print("缺少依赖 sentence-transformers，请先: pip install sentence-transformers")
            sys.exit(1)
        _embed_model = SentenceTransformer(EMBED_MODEL)
    return _embed_model


def _get_rerank_model():
    """延迟加载 BGE-Reranker 模型（首次调用时初始化）"""
    global _rerank_model
    if _rerank_model is None:
        try:
            from FlagEmbedding import FlagReranker
        except ImportError:
            print("缺少依赖 FlagEmbedding，请先: pip install FlagEmbedding")
            sys.exit(1)
        _rerank_model = FlagReranker(RERANK_MODEL, use_fp16=True)
    return _rerank_model


# ===== 工具函数 =====

def curl_get(url: str) -> str:
    """通过 curl 获取网页"""

    result = subprocess.run(
        [
            "curl",
            "-sS",
            "-L",
            "-m",
            str(TIMEOUT),
            "-H",
            f"User-Agent: {UA}",
            "-H",
            "Accept-Language: zh-CN,zh;q=0.9,en;q=0.8",
            url,
        ],
        capture_output=True,
        text=True,
        timeout=TIMEOUT + 5,
    )

    if result.returncode != 0:
        raise RuntimeError(result.stderr)

    return result.stdout


def normalize_query(query: str) -> str:
    """去除中文之间的多余空格"""

    CJK = r"一-鿿"

    return re.sub(
        f"(?<=[{CJK}])\\s+(?=[{CJK}])",
        "",
        query,
    )


# ===== 步骤 1-2: DuckDuckGo 搜索 + 取前 N 条 =====

def search(query: str, limit: int = FETCH_TOP_N) -> list:
    """搜索并返回前 N 条原始结果"""

    query = normalize_query(query)

    encoded = urllib.parse.quote_plus(query)

    url = f"{BASE_URL}?q={encoded}"

    html = curl_get(url)

    soup = BeautifulSoup(html, "html.parser")

    results = []

    seen = set()

    for item in soup.select(".result"):

        title_el = item.select_one(".result__title a")

        if not title_el:
            continue

        title = title_el.get_text(" ", strip=True)

        href = title_el.get("href", "")

        if not href:
            continue

        if href.startswith("//"):
            href = "https:" + href

        if href in seen:
            continue

        seen.add(href)

        snippet_el = item.select_one(".result__snippet")

        snippet = (
            snippet_el.get_text(" ", strip=True)
            if snippet_el
            else ""
        )

        results.append(
            {
                "title": title,
                "url": href,
                "summary": snippet,
            }
        )

        if len(results) >= limit:
            break

    return results


# ===== 步骤 3: 抓取正文 =====

def fetch_content(url: str) -> str:
    """抓取页面正文"""

    try:
        html = curl_get(url)
    except Exception:
        return ""

    soup = BeautifulSoup(html, "html.parser")

    for tag in soup(
            [
                "script",
                "style",
                "nav",
                "header",
                "footer",
                "aside",
                "iframe",
            ]
    ):
        tag.decompose()

    text = ""

    for selector in [
        "article",
        "main",
        ".content",
        "#content",
        ".article",
        ".post-content",
        "body",
    ]:
        node = soup.select_one(selector)

        if node:
            text = node.get_text(" ", strip=True)
            break

    text = re.sub(r"\s+", " ", text)

    return text[:MAX_CONTENT]


# ===== 步骤 4: 过滤垃圾页 =====

def is_junk(item: dict, content: str) -> bool:
    """启发式判定是否为垃圾页"""

    title = item.get("title", "")
    summary = item.get("summary", "")
    url = item.get("url", "")

    # 正文为空或过短
    if not content or len(content) < MIN_CONTENT_LEN:
        return True

    # 文本黑词
    text_blob = f"{title} {summary} {content[:500]}".lower()
    if any(kw in text_blob for kw in JUNK_TEXT_KEYWORDS):
        return True

    # URL 黑词
    lower_url = url.lower()
    if any(kw in lower_url for kw in JUNK_URL_KEYWORDS):
        return True

    return False


# ===== 步骤 5: Embedding 召回 =====

def embed_recall(query: str, items: list, top_n: int) -> list:
    """Embedding 召回：按语义相似度排序，取前 top_n"""

    if not items:
        return []

    model = _get_embed_model()

    corpus = [it["content"] for it in items]

    query_emb = model.encode(
        query,
        normalize_embeddings=True,
        show_progress_bar=False,
    )

    doc_embs = model.encode(
        corpus,
        normalize_embeddings=True,
        batch_size=32,
        show_progress_bar=False,
    )

    scores = (doc_embs @ query_emb).tolist()

    ranked = sorted(
        zip(scores, items),
        key=lambda x: x[0],
        reverse=True,
    )

    return [it for _, it in ranked[:top_n]]


# ===== 步骤 6: BGE-Reranker =====

def rerank(query: str, items: list, top_k: int) -> list:
    """BGE-Reranker 精排，取前 top_k"""

    if not items:
        return []

    model = _get_rerank_model()

    pairs = [(query, it["content"]) for it in items]

    scores = model.compute_score(pairs, normalize=True)

    # FlagReranker 在单条时返回 float，多条时返回 list
    if isinstance(scores, float):
        scores = [scores]

    ranked = sorted(
        zip(scores, items),
        key=lambda x: x[0],
        reverse=True,
    )

    results = []
    for score, it in ranked[:top_k]:
        out = dict(it)
        out["score"] = float(score)
        results.append(out)

    return results


# ===== 步骤 7: 主流程编排 =====

def search_rag(query: str, limit: int = RETURN_TOP_K) -> list:
    """完整 RAG 检索流程"""

    # 1+2: 搜索，取前 N 条
    raw = search(query, FETCH_TOP_N)

    # 3: 抓正文
    for item in raw:
        item["content"] = fetch_content(item["url"])

    # 4: 过滤垃圾页
    filtered = [
        it for it in raw
        if not is_junk(it, it.get("content", ""))
    ]

    if not filtered:
        return []

    # 5: Embedding 召回（保留所有候选，让 Reranker 严格筛选）
    recalled = embed_recall(query, filtered, top_n=len(filtered))

    # 6: BGE-Reranker → Top K
    return rerank(query, recalled, top_k=limit)


# ===== 输出 =====

def format_text(query: str, results: list) -> str:
    """格式化输出"""

    if not results:
        return f"未找到与「{query}」相关的内容"

    lines = [
        f"「{query}」搜索结果（共 {len(results)} 条）",
        "",
    ]

    for idx, item in enumerate(results, 1):

        lines.append(f"{idx}. {item['title']}")
        lines.append(f"   链接: {item['url']}")

        if item.get("score") is not None:
            lines.append(f"   相关度: {item['score']:.4f}")

        if item.get("summary"):
            lines.append(f"   摘要: {item['summary']}")

        if item.get("content"):
            lines.append(f"   内容: {item['content'][:150]}...")

        lines.append("")

    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser()

    parser.add_argument(
        "query",
        help="搜索关键词",
    )

    parser.add_argument(
        "-l",
        "--limit",
        type=int,
        default=RETURN_TOP_K,
        help=f"最终返回条数（默认 {RETURN_TOP_K}）",
    )

    args = parser.parse_args()

    try:
        results = search_rag(args.query, args.limit)

        print(format_text(args.query, results))

    except Exception as e:
        print(f"搜索失败: {e}")
        sys.exit(1)


if __name__ == "__main__":
    main()
