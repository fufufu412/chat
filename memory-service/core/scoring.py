"""Scoring utilities for hybrid retrieval.

Ported from mem0's scoring module with adaptations for our BM25 + jieba pipeline.

Provides:
- **BM25 normalization**: Sigmoid normalization of raw BM25 scores to [0, 1].
- **BM25 parameter selection**: Query-length-adaptive sigmoid parameters.
- **Multi-signal fusion**: Combined scoring with semantic + BM25 + entity boost,
  with adaptive divisor.
- **Dynamic TopK**: Relevance-based result selection (score > min_score,
  top ratio), not a hard-coded count.
"""

from __future__ import annotations

import math
from typing import Any, Dict, List, Optional


def get_bm25_params(query: str, *, lemmatized: Optional[str] = None) -> tuple:
    """Get BM25 sigmoid parameters based on query token count.

    Longer queries tend to produce higher raw BM25 scores, so we shift
    the sigmoid midpoint rightward and soften the steepness.

    Returns:
        (midpoint, steepness) for ``normalize_bm25``.
    """
    if lemmatized is None:
        from storage.vector_store import lemmatize_for_bm25
        lemmatized = lemmatize_for_bm25(query)

    num_terms = len(lemmatized.split()) if lemmatized else 1

    if num_terms <= 3:
        return 5.0, 0.7
    elif num_terms <= 6:
        return 7.0, 0.6
    elif num_terms <= 9:
        return 9.0, 0.5
    elif num_terms <= 15:
        return 10.0, 0.5
    else:
        return 12.0, 0.5


def normalize_bm25(raw_score: float, midpoint: float, steepness: float) -> float:
    """Normalize a raw BM25 score to [0, 1] using logistic sigmoid.

    Args:
        raw_score: Raw BM25 score (unbounded, typically 0–20+).
        midpoint: Score at which sigmoid outputs 0.5.
        steepness: Controls how quickly the sigmoid transitions around midpoint.

    Returns:
        Normalized score in [0, 1].
    """
    return 1.0 / (1.0 + math.exp(-steepness * (raw_score - midpoint)))


# Maximum entity boost contribution (per mem0: 0.5)
ENTITY_BOOST_WEIGHT = 0.5


# ── Dynamic TopK defaults ──
DYNAMIC_MIN_SCORE = 0.1      # Minimum relevance score to be considered
DYNAMIC_TOP_RATIO = 0.8      # Return top 80% of relevant results


def score_and_rank(
    semantic_results: List[Dict[str, Any]],
    bm25_scores: Dict[str, float],
    entity_boosts: Dict[str, float],
    limit: int,
    min_score: float = DYNAMIC_MIN_SCORE,
    top_ratio: float = DYNAMIC_TOP_RATIO,
) -> List[Dict[str, Any]]:
    """Score candidates and return dynamically-selected results.

    For each candidate:
        combined = (semantic + bm25_normalized + entity_boost) / max_possible

    **Dynamic selection** (instead of hard-coded TopK):
      1. Filter: keep only results with ``combined > min_score``.
      2. Ratio:  take the top ``ceil(count * top_ratio)`` of the filtered set.
      3. Cap:    never exceed ``limit`` (the API-level maximum).

    This ensures low-relevance results are dropped while still returning
    a reasonable proportion of genuinely relevant results.

    The divisor adapts based on which signals are actually active:
        - Semantic only           → max_possible = 1.0
        - Semantic + BM25         → max_possible = 2.0
        - Semantic + BM25 + entity → max_possible = 2.5
        - Semantic + entity       → max_possible = 1.5

    Returns:
        Dynamically-selected result dicts sorted by combined score descending.
    """
    has_bm25 = bool(bm25_scores)
    has_entity = bool(entity_boosts)

    max_possible = 1.0
    if has_bm25:
        max_possible += 1.0
    if has_entity:
        max_possible += ENTITY_BOOST_WEIGHT

    scored: List[Dict[str, Any]] = []

    for result in semantic_results:
        mem_id = result.get("id")
        if mem_id is None:
            continue

        semantic_score = result.get("score", 0.0)
        mem_id_str = str(mem_id)
        bm25_score = bm25_scores.get(mem_id_str, 0.0)
        entity_boost = min(
            entity_boosts.get(mem_id_str, 0.0),
            ENTITY_BOOST_WEIGHT,  # cap entity boost
        )

        raw_combined = semantic_score + bm25_score + entity_boost
        combined = min(raw_combined / max_possible, 1.0)

        scored.append({
            "id": mem_id_str,
            "score": combined,
            "payload": result.get("payload"),
        })

    scored.sort(key=lambda x: x["score"], reverse=True)

    # ── Dynamic selection ──
    # 1. Filter by minimum relevance score
    relevant = [r for r in scored if r["score"] > min_score]

    if not relevant:
        return []

    # 2. Take top ratio (ceil to always return at least 1)
    k = max(1, math.ceil(len(relevant) * top_ratio))
    selected = relevant[:k]

    # 3. Cap at API limit
    return selected[:limit]
