"""
V2 Search - Retrieval-Time Fusion with Smart Search (Mem0 v3 style)

This implements smart search with:
1. LLM intent recognition (semantic vs multi-hop)
2. Semantic search (vector similarity)
3. Multi-hop graph search (when intent detected)
4. Entity-based deduplication at retrieval time
5. Time decay scoring (newer memories ranked higher)
6. Multi-signal fusion ranking
7. Semantic cache with Trie fuzzy matching
"""
import logging
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Depends, HTTPException
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from dependencies import get_memory_store  # Use v1 store for search
from core.semantic_cache import semantic_cache

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/v2/memory", tags=["v2-memory-search"])


# ── Request/Response Models ─────────────────────────────────────────────────

class SearchRequest(BaseModel):
    """V2 search request with fusion and smart search options"""
    query: str
    user_id: str
    limit: int = Field(default=10, ge=1, le=100)
    enable_fusion: bool = Field(
        default=True,
        description="Enable multi-signal fusion ranking"
    )
    enable_smart_search: bool = Field(
        default=True,
        description="Enable LLM intent recognition and multi-hop search"
    )
    time_decay_factor: float = Field(
        default=0.3,
        ge=0.0,
        le=1.0,
        description="Time decay weight (0=no decay, 1=full decay)"
    )


class SearchResultItem(BaseModel):
    """Search result with fusion scores"""
    memory_id: str
    text: str
    score: float
    semantic_score: float
    recency_score: float
    entity_score: float
    entities: List[Dict[str, str]]
    valid_from: Optional[str] = None
    valid_until: Optional[str] = None


class MultiHopPathItem(BaseModel):
    """A single multi-hop path between entities"""
    entities: List[str] = Field(..., description="Entity names in the path")
    relationships: List[str] = Field(default_factory=list, description="Relationship descriptions")
    length: int = Field(..., description="Number of hops")
    memories: List[str] = Field(default_factory=list, description="Supporting memory IDs")


class SearchIntent(BaseModel):
    """Search intent information"""
    intent_type: str = Field(..., description="semantic, multi-hop, or both")
    source_entity: Optional[str] = None
    target_entity: Optional[str] = None
    hops: int = Field(default=2, description="Number of hops for multi-hop")
    confidence: float = Field(default=0.5, description="Intent confidence")
    reasoning: str = Field(default="", description="LLM reasoning")


class SearchResponse(BaseModel):
    """V2 search response with fusion details and smart search"""
    success: bool
    results: List[SearchResultItem]
    total: int
    query: str
    fusion_enabled: bool
    # Smart search fields (always included)
    intent: SearchIntent = Field(
        default_factory=lambda: SearchIntent(
            intent_type="semantic",
            source_entity=None,
            target_entity=None,
            hops=0,
            confidence=0.0,
            reasoning="Smart search disabled or failed"
        ),
        description="Search intent information"
    )
    multi_hop_paths: List[MultiHopPathItem] = Field(
        default_factory=list,
        description="Multi-hop paths found"
    )
    multi_hop_total: int = Field(default=0, description="Number of multi-hop paths")


# ── Scoring Functions ───────────────────────────────────────────────────────

def calculate_recency_score(
    valid_from: Optional[str],
    query_time: datetime = None,
) -> float:
    """
    Calculate recency score based on memory creation time.
    
    Uses exponential decay: score = exp(-days_old / half_life)
    - half_life = 365 days (1 year)
    - New memory: score ≈ 1.0
    - 1 year old: score ≈ 0.37
    - 2 years old: score ≈ 0.14
    """
    if not valid_from:
        return 0.5  # Default medium score
    
    query_time = query_time or datetime.now(timezone.utc)
    
    try:
        # Parse ISO datetime
        if isinstance(valid_from, str):
            memory_time = datetime.fromisoformat(valid_from.replace('Z', '+00:00'))
        else:
            memory_time = valid_from
        
        # Ensure both datetimes have timezone info
        if memory_time.tzinfo is None:
            memory_time = memory_time.replace(tzinfo=timezone.utc)
        if query_time.tzinfo is None:
            query_time = query_time.replace(tzinfo=timezone.utc)
        
        # Calculate days difference
        delta = query_time - memory_time
        days_old = delta.total_seconds() / 86400
        
        # Exponential decay (half-life = 365 days)
        half_life = 365.0
        score = 2 ** (-days_old / half_life)
        
        return max(0.0, min(1.0, score))
    except Exception as e:
        logger.warning(f"Failed to calculate recency score: {e}")
        return 0.5


def calculate_entity_overlap_score(
    memory_entities: List[Dict],
    query_entities: List[str],
) -> float:
    """
    Calculate entity overlap score.
    
    Score = (matched entities) / (query entities)
    """
    if not query_entities:
        return 0.0
    
    memory_entity_names = {e.get("name", "").lower() for e in memory_entities}
    query_entity_set = {e.lower() for e in query_entities}
    
    if not query_entity_set:
        return 0.0
    
    matched = memory_entity_names & query_entity_set
    score = len(matched) / len(query_entity_set)
    
    return score


def fusion_score(
    semantic_score: float,
    recency_score: float,
    entity_score: float,
    time_decay_factor: float = 0.3,
) -> float:
    """
    Multi-signal fusion scoring.
    
    Formula:
    combined = semantic * 0.5 + recency * time_decay_factor + entity * (0.5 - time_decay_factor)
    
    Default weights:
    - Semantic: 50%
    - Recency: 30%
    - Entity: 20%
    """
    semantic_weight = 0.5
    recency_weight = time_decay_factor
    entity_weight = 0.5 - time_decay_factor
    
    combined = (
        semantic_score * semantic_weight +
        recency_score * recency_weight +
        entity_score * entity_weight
    )
    
    return combined


# ── Endpoints ───────────────────────────────────────────────────────────────

@router.post("/search")
async def search_memories(
    request: SearchRequest,
    store=Depends(get_memory_store),
):
    """
    V2 Smart Search with Retrieval-Time Fusion and Multi-Hop Support.
    
    This endpoint implements Mem0 v3 style search:
    1. LLM intent recognition (semantic vs multi-hop)
    2. Semantic search (vector similarity) - ALWAYS executed
    3. Multi-hop graph search (when multi-hop intent detected)
    4. Time decay scoring (newer memories ranked higher)
    5. Entity overlap boost
    6. Multi-signal fusion ranking
    
    The fusion formula:
    combined = semantic * 0.5 + recency * 0.3 + entity * 0.2
    
    This allows V2 to handle duplicate entities at retrieval time
    instead of write time.
    
    Examples:
    - "张三的工作": intent=semantic, returns semantic results
    - "张三的朋友的朋友是谁": intent=multi-hop, returns semantic + multi-hop paths
    - "张三怎么认识李四": intent=multi-hop, returns semantic + path from 张三 to 李四
    """
    try:
        # Step 0: Check semantic cache
        cache_result = semantic_cache.get(request.query, request.user_id)
        if cache_result:
            logger.info(f"✅ Cache HIT for query: '{request.query}' (returning in <0.01s)")
            # Return JSONResponse directly to skip ALL serialization
            return JSONResponse(content=cache_result)
        
        logger.info(f"❌ Cache MISS for query: '{request.query}', performing full search")
        
        # Step 1: Intent recognition (if smart search enabled)
        intent_data = None
        intent_type = "semantic"
        source_entity = None
        target_entity = None
        hops = 2
        
        if request.enable_smart_search:
            try:
                # Try FastText first (faster), fallback to LLM
                use_fasttext = True  # Set to False to use LLM instead
                
                if use_fasttext:
                    try:
                        from llm.fasttext_intent import FastTextIntentClassifier
                        classifier = FastTextIntentClassifier()
                        intent_data = classifier.predict(request.query)
                        logger.info(f"FastText intent: {intent_data.get('intent_type')}")
                    except Exception as e:
                        logger.warning(f"FastText failed: {e}, falling back to LLM")
                        use_fasttext = False
                
                if not use_fasttext:
                    # Fallback to LLM
                    from llm.intent_recognizer import IntentRecognizer
                    
                    # Check if store has decision_engine
                    if not hasattr(store, 'decision_engine') or store.decision_engine is None:
                        logger.warning("Store has no decision_engine, skipping intent recognition")
                    else:
                        recognizer = IntentRecognizer(store.decision_engine.llm)
                        intent_data = recognizer.recognize(request.query)
                
                intent_type = intent_data.get("intent_type", "semantic")
                source_entity = intent_data.get("source_entity")
                target_entity = intent_data.get("target_entity")
                hops = intent_data.get("hops", 2)
                
                logger.info(
                    f"V2 Smart Search: intent={intent_type}, "
                    f"source={source_entity}, target={target_entity}, hops={hops}"
                )
            except Exception as e:
                logger.warning(f"Intent recognition failed: {e}, falling back to semantic")
                import traceback
                logger.warning(traceback.format_exc())
                intent_type = "semantic"
        
        # Step 2: ALWAYS perform semantic search
        semantic_results = await store.search_memories(
            user_id=request.user_id,
            query=request.query,
            limit=request.limit * 2,  # Get more candidates for fusion
            current_only=True,
        )
        
        # Step 3: If multi-hop intent detected, also perform graph search
        multi_hop_paths = []
        if intent_type in ["multi-hop", "both"] and source_entity:
            try:
                logger.info(
                    f"V2 Multi-hop: source={source_entity}, "
                    f"target={target_entity}, hops={hops}"
                )
                multi_hop_paths = store.graph_store.get_multi_hop_paths(
                    source_entity=source_entity,
                    user_id=request.user_id,
                    max_hops=hops,
                    target_entity=target_entity,
                )
                logger.info(f"V2 Multi-hop: found {len(multi_hop_paths)} paths")
            except Exception as e:
                logger.error(f"V2 Multi-hop search failed: {e}")
                # Continue with semantic results only
                multi_hop_paths = []
        
        # Step 4: If no semantic results and no multi-hop paths, return empty
        if not semantic_results and not multi_hop_paths:
            return SearchResponse(
                success=True,
                results=[],
                total=0,
                query=request.query,
                fusion_enabled=request.enable_fusion,
                intent=SearchIntent(
                    intent_type=intent_type,
                    source_entity=source_entity,
                    target_entity=target_entity,
                    hops=hops,
                    confidence=intent_data.get("confidence", 0.0) if intent_data else 0.0,
                    reasoning=intent_data.get("reasoning", "") if intent_data else "",
                ) if request.enable_smart_search else None,
                multi_hop_paths=[],
                multi_hop_total=0,
            )
        
        # Step 5: Calculate fusion scores for semantic results
        scored_results = []
        query_time = datetime.now(timezone.utc)
        
        # Extract entities from query
        query_entities = extract_query_entities(request.query)
        
        for result in semantic_results:
            # Get scores
            semantic_score = result.score
            
            # Calculate recency score
            recency_score = calculate_recency_score(
                result.valid_from,
                query_time
            )
            
            # Calculate entity overlap
            entity_score = calculate_entity_overlap_score(
                [{"name": e.name, "type": e.type} for e in result.entities],
                query_entities
            )
            
            # Fusion scoring
            if request.enable_fusion:
                final_score = fusion_score(
                    semantic_score,
                    recency_score,
                    entity_score,
                    request.time_decay_factor
                )
            else:
                final_score = semantic_score
            
            scored_results.append({
                "memory_id": result.memory_id,
                "text": result.text,
                "score": final_score,
                "semantic_score": semantic_score,
                "recency_score": recency_score,
                "entity_score": entity_score,
                "entities": [{"name": e.name, "type": e.type} for e in result.entities],
                "valid_from": result.valid_from,
                "valid_until": result.valid_until,
            })
        
        # Step 6: Sort by fusion score and deduplicate
        scored_results.sort(key=lambda x: x["score"], reverse=True)
        
        # Simple deduplication: keep highest-scored duplicate
        seen_texts = set()
        unique_results = []
        for r in scored_results:
            text_key = r["text"][:100]  # Use first 100 chars as key
            if text_key not in seen_texts:
                seen_texts.add(text_key)
                unique_results.append(r)
        
        # Take top-K
        top_results = unique_results[:request.limit]
        
        # Step 7: Build response
        # Always create intent object (use default if smart search disabled)
        if request.enable_smart_search and intent_data:
            intent_obj = SearchIntent(
                intent_type=intent_type,
                source_entity=source_entity,
                target_entity=target_entity,
                hops=hops,
                confidence=intent_data.get("confidence", 0.0),
                reasoning=intent_data.get("reasoning", ""),
            )
        else:
            intent_obj = SearchIntent(
                intent_type="semantic",
                source_entity=None,
                target_entity=None,
                hops=0,
                confidence=0.0,
                reasoning="Smart search disabled",
            )
        
        response = SearchResponse(
            success=True,
            results=[SearchResultItem(**r) for r in top_results],
            total=len(top_results),
            query=request.query,
            fusion_enabled=request.enable_fusion,
            intent=intent_obj,
            multi_hop_paths=[
                MultiHopPathItem(
                    entities=p["entities"],
                    relationships=p["relationships"],
                    length=p["length"],
                    memories=p.get("memories", []),
                )
                for p in multi_hop_paths
            ],
            multi_hop_total=len(multi_hop_paths),
        )
        
        # Cache the response as dict (for fast JSON serialization)
        response_dict = response.model_dump()
        semantic_cache.set(request.query, request.user_id, response_dict)
        
        return response
        
    except Exception as e:
        logger.error(f"V2 search failed: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.get("/cache/stats")
async def get_cache_stats():
    """获取语义缓存统计信息"""
    return {
        "success": True,
        "cache_stats": semantic_cache.get_stats()
    }


@router.post("/cache/clear")
async def clear_cache():
    """清空语义缓存"""
    semantic_cache.clear()
    return {
        "success": True,
        "message": "Cache cleared"
    }


# ── Helper Functions ────────────────────────────────────────────────────────

def extract_query_entities(query: str) -> List[str]:
    """
    Simple entity extraction from query.
    
    In production, use spaCy or LLM for better extraction.
    This is a simple keyword-based approach.
    """
    import jieba
    
    # Simple approach: extract nouns (very basic)
    words = jieba.cut(query)
    
    # Filter: keep words with length > 1 and not stop words
    stop_words = {"的", "了", "是", "在", "和", "或", "与", "及", "等", "一个", "这个", "那个"}
    entities = [w for w in words if len(w) > 1 and w not in stop_words]
    
    return entities[:5]  # Limit to top 5 entities


@router.get("/search/explain")
async def explain_fusion():
    """
    Explain the fusion scoring mechanism.
    """
    return {
        "fusion_formula": "combined = semantic * 0.5 + recency * 0.3 + entity * 0.2",
        "weights": {
            "semantic": 0.5,
            "recency": 0.3,
            "entity": 0.2,
        },
        "recency_decay": {
            "formula": "score = 2^(-days_old / 365)",
            "half_life": "365 days",
            "examples": {
                "new_memory": "~1.0",
                "1_year_old": "~0.37",
                "2_years_old": "~0.14",
            }
        },
        "deduplication": "Retrieval-time deduplication based on text similarity",
    }
