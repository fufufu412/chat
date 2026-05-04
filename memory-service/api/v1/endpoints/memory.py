"""
Memory API Endpoints
"""
import logging
from typing import List, Optional

from fastapi import APIRouter, Depends, HTTPException

from api.v1.schemas import (
    AddMemoryRequest,
    AddMemoryResponse,
    BatchAddMemoryRequest,
    BatchAddMemoryResponse,
    BatchAddMemoryResult,
    DeleteMemoryRequest,
    DeleteMemoryResponse,
    GraphSearchRequest,
    GraphSearchResponse,
    MemoryHistoryItem,
    MemoryHistoryResponse,
    MultiHopPathItem,
    MultiHopSearchRequest,
    MultiHopSearchResponse,
    SearchIntent,
    SearchRequest,
    SearchResponse,
    SearchResultItem,
    SmartAsOfSearchRequest,
    SmartAsOfSearchResponse,
    SmartSearchRequest,
    SmartSearchResponse,
    TimeParsingIntent,
    TripleItem,
    TripleSearchRequest,
    UpdateMemoryRequest,
    UpdateMemoryResponse,
    UserStatsResponse,
)
from core.memory_store import MemoryStore
from dependencies import get_memory_store

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/memory", tags=["Memory"])


@router.post("/add", response_model=AddMemoryResponse)
async def add_memory(
    request: AddMemoryRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Add a new memory (direct ADD operation)

    Triggers:
    1. Extract time information from content (if observation_date not provided)
    2. Embed content → Qdrant
    3. Extract entities + triples → Neo4j
    4. Entity dedup and collection update
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    result = await store.add_memory(
        user_id=request.user_id,
        content=request.content,
        metadata=request.metadata,
        observation_date=request.observation_date,
    )

    return AddMemoryResponse(
        success=result.success,
        memory_id=result.memory_id,
        event=result.event.value if result.event else "ADD",
        message=result.message
    )


@router.post("/add-batch", response_model=BatchAddMemoryResponse)
async def add_memory_batch(
    request: BatchAddMemoryRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Add multiple memories in batch with TRUE batch processing.
    
    Features:
    - ONE LLM call for time extraction of all memories
    - Each memory can have different user_id
    - Automatic batch time extraction
    - Individual error handling (one failure doesn't stop others)
    
    Example:
    ```json
    {
      "memories": [
        {"user_id": "moljok", "content": "moljok 上个月去了北京"},
        {"user_id": "yuzuki", "content": "yuzuki 喜欢打篮球"},
        {"user_id": "moljok", "content": "moljok 是软件工程师", "observation_date": "2026-04-20"}
      ]
    }
    ```
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")
    
    # Prepare memory dicts
    memories = [
        {
            "user_id": item.user_id,
            "content": item.content,
            "metadata": item.metadata,
            "observation_date": item.observation_date,
        }
        for item in request.memories
    ]
    
    # Call batch add (TRUE batch processing)
    results = await store.add_memory_batch(memories)
    
    # Convert to response format
    batch_results = []
    for idx, (item, result) in enumerate(zip(request.memories, results)):
        batch_results.append(BatchAddMemoryResult(
            index=idx,
            user_id=item.user_id,
            success=result.success,
            memory_id=result.memory_id if result.success else None,
            message=result.message if not result.success else ""
        ))
    
    # Calculate statistics
    success_count = sum(1 for r in batch_results if r.success)
    failed_count = len(batch_results) - success_count
    
    return BatchAddMemoryResponse(
        success=failed_count == 0,
        total=len(request.memories),
        success_count=success_count,
        failed_count=failed_count,
        results=batch_results
    )


@router.post("/add_with_decision", response_model=List[AddMemoryResponse])
async def add_memory_with_decision(
    user_id: str,
    content: str,
    last_k_messages: str = None,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Add memory with LLM-driven decision (mem0 V3 pipeline)

    Triggers:
    1. LLM extraction (ADDITIVE_EXTRACTION_PROMPT)
    2. Hash dedup
    3. Embed + persist to Qdrant + Neo4j
    4. Entity extraction + dedup + boost collection
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    results = await store.add_memory_with_decision(
        user_id=user_id,
        new_messages=content,
        last_k_messages=[{"role": "user", "content": content}] if content else None
    )

    return [
        AddMemoryResponse(
            success=r.success,
            memory_id=r.memory_id,
            event=r.event.value if r.event else "ADD",
            message=r.message
        )
        for r in results
    ]


@router.post("/update", response_model=UpdateMemoryResponse)
async def update_memory(
    request: UpdateMemoryRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Update an existing memory with LLM decision (UPDATE/DELETE/NOOP)

    The LLM compares existing memory vs new content and decides:
    - UPDATE: merge new information
    - DELETE: contradicting information
    - NOOP: no change needed
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    result = await store.update_memory(
        memory_id=request.memory_id,
        user_id=request.user_id,
        new_content=request.new_content
    )

    return UpdateMemoryResponse(
        success=result.success,
        memory_id=result.memory_id,
        event=result.event.value if result.event else "NOOP",
        message=result.message
    )


@router.post("/delete", response_model=DeleteMemoryResponse)
async def delete_memory(
    request: DeleteMemoryRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """Delete a memory and clean up associated entities"""
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    result = await store.delete_memory(
        memory_id=request.memory_id,
        user_id=request.user_id
    )

    return DeleteMemoryResponse(
        success=result.success,
        memory_id=result.memory_id,
        message=result.message
    )


@router.post("/search", response_model=SearchResponse)
async def search_memories(
    request: SearchRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Search memories with hybrid vector + entity boost (mem0 style)

    Temporal filters:
    - current_only (default True): only return currently-valid memories
    - as_of: ISO datetime string for point-in-time query (e.g. "2024-06-01T00:00:00Z")
    - include_expired: include superseded/soft-deleted memories
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    results = await store.search_memories(
        user_id=request.user_id,
        query=request.query,
        limit=request.limit,
        current_only=request.current_only,
        as_of=request.as_of,
        include_expired=request.include_expired,
    )

    return SearchResponse(
        success=True,
        results=[
            SearchResultItem(
                memory_id=r.memory_id,
                text=r.text,
                score=r.score,
                entities=[{"name": e.name, "type": e.type} for e in r.entities],
                valid_from=r.valid_from,
                valid_until=r.valid_until,
            )
            for r in results
        ],
        total=len(results)
    )


@router.post("/search/triple", response_model=SearchResponse)
async def search_by_triple(
    request: TripleSearchRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Search memories by (entity → entity) edge

    Example: source_entity="摩尔", target_entity="腾讯"
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    results = await store.search_by_triple(
        user_id=request.user_id,
        source_entity=request.source_entity,
        target_entity=request.target_entity
    )

    return SearchResponse(
        success=True,
        results=[
            SearchResultItem(
                memory_id=r.memory_id,
                text=r.text,
                score=r.score,
                entities=[{"name": e.name, "type": e.type} for e in r.entities]
            )
            for r in results
        ],
        total=len(results)
    )


@router.get("/triples/{user_id}", response_model=List[TripleItem])
async def get_user_triples(
    user_id: str,
    store: MemoryStore = Depends(get_memory_store)
):
    """Get all (entity, relation, entity) triples for a user"""
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    triples = store.get_triples_for_user(user_id)

    return [
        TripleItem(
            source_entity=t.source_entity,
            relation=t.relation,
            target_entity=t.target_entity,
            description=t.description,
            strength=t.strength
        )
        for t in triples
    ]


@router.get("/graph/{user_id}")
async def get_user_graph(
    user_id: str,
    limit: int = 100,
    store: MemoryStore = Depends(get_memory_store)
):
    """Get knowledge graph data for a user (nodes + edges with relationship metadata)"""
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    graph_data = store.graph_store.get_graph_data(user_id, limit)

    return {
        "success": True,
        "nodes": graph_data["nodes"],
        "edges": graph_data["edges"]
    }


@router.post("/search/multi-hop", response_model=MultiHopSearchResponse)
async def search_multi_hop(
    request: MultiHopSearchRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Multi-hop entity relationship search

    Examples:
    - source_entity="小明", max_hops=2: 小明的朋友的朋友
    - source_entity="摩尔", target_entity="小红", max_hops=3: 摩尔到小红的所有路径（最変3跳）
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    paths = store.graph_store.get_multi_hop_paths(
        source_entity=request.source_entity,
        user_id=request.user_id,
        max_hops=request.max_hops,
        target_entity=request.target_entity,
    )

    return MultiHopSearchResponse(
        success=True,
        paths=[
            MultiHopPathItem(
                entities=p["entities"],
                relationships=p["relationships"],
                length=p["length"],
                memories=p.get("memories", []),
            )
            for p in paths
        ],
        total=len(paths),
        source_entity=request.source_entity,
        target_entity=request.target_entity,
    )


@router.post("/search/smart", response_model=SmartSearchResponse)
async def smart_search(
    request: SmartSearchRequest,
    store: MemoryStore = Depends(get_memory_store)
):
    """
    Smart search with LLM intent recognition

    Features:
    1. Uses LLM to detect if query has multi-hop intent
    2. ALWAYS performs semantic search
    3. If multi-hop detected, ALSO performs multi-hop graph search
    4. Returns combined results

    Examples:
    - "小明的朋友的朋友是谁": intent=multi-hop, returns both semantic + paths
    - "摩尔喜欢什么": intent=semantic, returns only semantic results
    - "摩尔怎么认识小红": intent=multi-hop, returns semantic + path from 摩尔 to 小红
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    # Step 1: Intent recognition via LLM
    from llm.intent_recognizer import IntentRecognizer
    recognizer = IntentRecognizer(store.decision_engine.llm)
    intent_data = recognizer.recognize(request.query)

    intent_type = intent_data.get("intent_type", "semantic")
    source_entity = intent_data.get("source_entity")
    target_entity = intent_data.get("target_entity")
    hops = intent_data.get("hops", 2)

    # Step 2: ALWAYS perform semantic search
    semantic_results = await store.search_memories(
        user_id=request.user_id,
        query=request.query,
        limit=request.limit,
        current_only=True,
    )

    # Step 3: If multi-hop intent detected, also perform graph search
    multi_hop_paths = []
    if intent_type in ["multi-hop", "both"] and source_entity:
        try:
            logger.info(
                f"Multi-hop intent detected: source={source_entity}, "
                f"target={target_entity}, hops={hops}"
            )
            multi_hop_paths = store.graph_store.get_multi_hop_paths(
                source_entity=source_entity,
                user_id=request.user_id,
                max_hops=hops,
                target_entity=target_entity,
            )
        except Exception as e:
            logger.error(f"Multi-hop search failed: {e}")
            # Continue with semantic results only
            multi_hop_paths = []

    # Build response
    intent = SearchIntent(
        intent_type=intent_type,
        source_entity=source_entity,
        target_entity=target_entity,
        hops=hops,
        confidence=intent_data.get("confidence", 0.0),
        reasoning=intent_data.get("reasoning", ""),
    )

    return SmartSearchResponse(
        success=True,
        intent=intent,
        semantic_results=[
            SearchResultItem(
                memory_id=r.memory_id,
                text=r.text,
                score=r.score,
                entities=[{"name": e.name, "type": e.type} for e in r.entities],
                valid_from=r.valid_from,
                valid_until=r.valid_until,
            )
            for r in semantic_results
        ],
        multi_hop_paths=[
            MultiHopPathItem(
                entities=p["entities"],
                relationships=p["relationships"],
                length=p["length"],
                memories=p.get("memories", []),
            )
            for p in multi_hop_paths
        ],
        semantic_total=len(semantic_results),
        multi_hop_total=len(multi_hop_paths),
    )


@router.get("/stats/{user_id}", response_model=UserStatsResponse)
async def get_user_stats(
    user_id: str,
    store: MemoryStore = Depends(get_memory_store)
):
    """Get memory statistics for a user"""
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    stats = store.get_user_stats(user_id)

    return UserStatsResponse(
        success=True,
        memory_count=stats.get("memory_count", 0),
        entity_count=stats.get("entity_count", 0)
    )


@router.get("/users")
async def list_users(
    store: MemoryStore = Depends(get_memory_store)
):
    """Get all users with their memory and entity counts"""
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    users = store.graph_store.get_all_users()

    return {"success": True, "users": users}


@router.delete("/all")
async def delete_all_memories(
    store: MemoryStore = Depends(get_memory_store)
):
    """Delete all memories and entities from Neo4j and Qdrant"""
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    result = store.delete_all()

    return {
        "success": True,
        "deleted_memories": result.get("deleted_memories", 0),
        "deleted_entities": result.get("deleted_entities", 0),
        "deleted_vectors": result.get("deleted_vectors", 0),
        "deleted_redis_keys": result.get("deleted_redis_keys", 0),
        "message": "All data deleted successfully"
    }


@router.get("/{memory_id}")
async def get_memory(
    memory_id: str,
    store: MemoryStore = Depends(get_memory_store)
):
    """Get a specific memory by ID"""
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    memory = store.graph_store.get_memory(memory_id)
    if not memory:
        raise HTTPException(status_code=404, detail="Memory not found")

    # Also get entity-entity relationships for this memory
    relationships = store.graph_store.get_relationships_for_memory(memory_id)

    return {
        "success": True,
        "memory": memory,
        "relationships": relationships
    }


# ── Temporal / History endpoints ───────────────────────────────────────────────

@router.get("/history/{user_id}", response_model=MemoryHistoryResponse)
async def get_memory_history(
    user_id: str,
    include_current: bool = True,
    include_expired: bool = True,
    limit: int = 50,
    store: MemoryStore = Depends(get_memory_store),
):
    """
    Get temporal timeline of all memories for a user.

    - include_current=True, include_expired=True (default): returns everything
    - include_current=True, include_expired=False: only currently-valid memories
    - include_current=False, include_expired=True: only expired/superseded memories
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    history = store.graph_store.get_memory_history(
        user_id=user_id,
        limit=limit,
        include_current=include_current,
        include_expired=include_expired,
    )

    items = [
        MemoryHistoryItem(
            memory_id=h["id"],
            text=h.get("text", ""),
            event="ADD",  # All entries were originally ADDed
            valid_from=h.get("valid_from"),
            valid_until=h.get("valid_until"),
            is_current=h.get("valid_until") is None,
        )
        for h in history
    ]

    return MemoryHistoryResponse(
        success=True,
        user_id=user_id,
        history=items,
        total=len(items),
    )


@router.get("/timeline/{user_id}/{entity_name}")
async def get_entity_timeline(
    user_id: str,
    entity_name: str,
    store: MemoryStore = Depends(get_memory_store),
):
    """
    Get how knowledge about a specific entity evolved over time.

    Example: /memory/timeline/user1/张三
    Returns chronological list of facts about 张三, showing which are
    currently valid and which have been superseded.
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    timeline = store.graph_store.get_entity_timeline(
        entity_name=entity_name,
        user_id=user_id,
    )

    return {
        "success": True,
        "entity_name": entity_name,
        "user_id": user_id,
        "timeline": timeline,
        "total": len(timeline),
    }


@router.post("/search/as_of")
async def search_memories_as_of(
    user_id: str,
    as_of: str,
    limit: int = 50,
    store: MemoryStore = Depends(get_memory_store),
):
    """
    Point-in-time query: what did we know about a user at a specific datetime?

    Args:
        as_of: ISO datetime string (e.g. "2024-06-01T00:00:00Z")
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    results = store.graph_store.get_memories_as_of(
        user_id=user_id,
        as_of_iso=as_of,
        limit=limit,
    )

    return {
        "success": True,
        "as_of": as_of,
        "results": results,
        "total": len(results),
    }


@router.post("/search/smart-as_of", response_model=SmartAsOfSearchResponse)
async def smart_search_as_of(
    request: SmartAsOfSearchRequest,
    store: MemoryStore = Depends(get_memory_store),
):
    """
    Smart as-of time search with natural language time parsing

    Features:
    1. Uses LLM to parse natural language time expressions
    2. Converts to ISO datetime
    3. Queries memories valid at that point in time
    4. Optionally combines with semantic search if query provided

    Examples:
    - time_expression="上个月": Returns memories valid last month
    - time_expression="2024年初", query="摩尔": Returns 摩尔's memories from early 2024
    - time_expression="半年前": Returns memories valid 6 months ago
    """
    if not store:
        raise HTTPException(status_code=503, detail="Service not initialized")

    # Step 1: Parse time expression via LLM
    from llm.time_parser import TimeExpressionParser
    parser = TimeExpressionParser(store.decision_engine.llm)
    time_data = parser.parse(request.time_expression)

    parsed_datetime = time_data["parsed_datetime"]

    # Step 2: Query memories at that point in time
    results = store.graph_store.get_memories_as_of(
        user_id=request.user_id,
        as_of_iso=parsed_datetime,
        limit=request.limit,
    )

    # Step 3: If query provided, also perform semantic search filtered by time
    has_query = request.query is not None and request.query.strip() != ""
    if has_query:
        # Perform semantic search with as_of filter
        semantic_results = await store.search_memories(
            user_id=request.user_id,
            query=request.query,
            limit=request.limit,
            current_only=False,  # Include historical memories
            as_of=parsed_datetime,
        )
        # Override results with semantic search results
        results = [
            {
                "id": r.memory_id,
                "text": r.text,
                "score": r.score,
                "valid_from": r.valid_from,
                "valid_until": r.valid_until,
                "entities": [{"name": e.name, "type": e.type} for e in r.entities],
            }
            for r in semantic_results
        ]

    # Build response
    time_intent = TimeParsingIntent(
        original_expression=time_data.get("original_expression", request.time_expression),
        parsed_datetime=parsed_datetime,
        confidence=time_data.get("confidence", 0.0),
        reasoning=time_data.get("reasoning", ""),
        relative_description=time_data.get("relative_description", ""),
    )

    return SmartAsOfSearchResponse(
        success=True,
        time_intent=time_intent,
        as_of_datetime=parsed_datetime,
        results=results,
        total=len(results),
        has_query=has_query,
    )


# ── Debug endpoints ──────────────────────────────────────────────────────────

@router.get("/debug/list")
async def debug_list_memories(
    store: MemoryStore = Depends(get_memory_store)
):
    """Debug endpoint - list all memories"""
    try:
        results = store.vector_store.list_by_user("user1", limit=10)
        return {"success": True, "results": results}
    except Exception as e:
        return {"success": False, "error": str(e)}


@router.get("/debug/embed")
async def debug_embed(
    store: MemoryStore = Depends(get_memory_store)
):
    """Debug endpoint - test embedding"""
    try:
        vector = store.embedding_model.embed("Hello world")
        return {
            "success": True,
            "vector_type": type(vector).__name__,
            "vector_len": len(vector) if vector else 0,
            "vector_sample": vector[:5] if vector and len(vector) > 5 else vector
        }
    except Exception as e:
        return {"success": False, "error": str(e)}


@router.get("/debug/llm")
async def debug_llm(
    store: MemoryStore = Depends(get_memory_store)
):
    """Debug endpoint - test LLM call"""
    try:
        response = store.decision_engine.llm.generate_response(
            messages=[{"role": "user", "content": "Say hello in 3 words"}]
        )
        return {
            "success": True,
            "response": response,
            "model": store.decision_engine.llm.model,
            "base_url": store.decision_engine.llm.base_url
        }
    except Exception as e:
        return {"success": False, "error": str(e)}


@router.get("/debug/entity")
async def debug_entity(
    store: MemoryStore = Depends(get_memory_store)
):
    """Debug endpoint - test entity extraction (GraphRAG-style triplets)"""
    try:
        from llm.extractor import ENTITY_EXTRACTION_SYSTEM_PROMPT, ENTITY_EXTRACTION_USER_TEMPLATE
        text = "摩尔在深圳工作，他是一名软件工程师，喜欢打篮球"
        # Capture raw LLM response before full extraction pipeline
        user_prompt = ENTITY_EXTRACTION_USER_TEMPLATE.replace("{input_text}", text)
        raw_response = store.entity_extractor.llm.generate_response(
            messages=[
                {"role": "system", "content": ENTITY_EXTRACTION_SYSTEM_PROMPT},
                {"role": "user", "content": user_prompt},
            ],
            response_format={"type": "text"},
        )
        entities, relationships = await store.entity_extractor.extract(text)

        # Build (source, relation, target) triples directly from relationships
        triples = [
            {
                "source": r.from_entity,
                "relation": r.relation_type,
                "target": r.to_entity,
                "description": r.description,
                "strength": r.strength,
            }
            for r in relationships
        ]

        return {
            "success": True,
            "text": text,
            "entities": [
                {"name": e.name, "type": e.type, "description": e.description}
                for e in entities
            ],
            "relationships": [
                {
                    "from": r.from_entity,
                    "to": r.to_entity,
                    "type": r.relation_type,
                    "description": r.description,
                    "strength": r.strength,
                }
                for r in relationships
            ],
            "triples": triples,
            "raw_response": raw_response,
        }
    except Exception as e:
        return {"success": False, "error": str(e)}


@router.get("/debug/neo4j")
async def debug_neo4j(
    store: MemoryStore = Depends(get_memory_store)
):
    """Debug endpoint - check Neo4j data"""
    try:
        with store.graph_store.driver.session() as session:
            mem_result = session.run("MATCH (m:Memory) RETURN m.id, m.text, m.user_id LIMIT 10")
            memories = [dict(r) for r in mem_result]

            ent_result = session.run("MATCH (e:Entity) RETURN e.name, e.type, e.description LIMIT 20")
            entities = [dict(r) for r in ent_result]

            rel_result = session.run("""
                MATCH (e1:Entity)-[r]->(e2:Entity)
                WHERE NOT type(r) = 'LINKED_TO'
                RETURN e1.name AS from_entity, type(r) AS rel_type, e2.name AS to_entity,
                       r.description AS description, r.strength AS strength
                LIMIT 20
            """)
            relationships = [dict(r) for r in rel_result]

            return {
                "success": True,
                "memory_count": len(memories),
                "entity_count": len(entities),
                "memories": memories,
                "entities": entities,
                "relationships": relationships
            }
    except Exception as e:
        return {"success": False, "error": str(e)}


@router.get("/debug/qdrant")
async def debug_qdrant(
    store: MemoryStore = Depends(get_memory_store)
):
    """Debug endpoint - check Qdrant status"""
    try:
        collection = store.vector_store.client.get_collection(store.vector_store.collection_name)

        # Try to get entity collection too
        entity_info = {}
        try:
            entity_collection = store.vector_store.client.get_collection(store.vector_store.entity_collection_name)
            entity_info = {
                "entity_collection_status": entity_collection.status,
                "entity_collection_points": entity_collection.points_count
            }
        except Exception:
            entity_info = {"entity_collection": "not found"}

        return {
            "success": True,
            "status": collection.status,
            "indexed_vectors_count": collection.indexed_vectors_count,
            "points_count": collection.points_count,
            **entity_info
        }
    except Exception as e:
        return {"success": False, "error": str(e)}
