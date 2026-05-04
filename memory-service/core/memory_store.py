"""
MemoryStore — Core memory engine

Orchestrates:
1. Vector storage (Qdrant)   — semantic search + BM25 hybrid
2. Graph storage  (Neo4j)    — entity-relation-entity knowledge graph
3. LLM decisions             — ADD / UPDATE / DELETE / NOOP
4. Entity extraction         — GraphRAG-style (entity, relation, entity) triplets

Two main write pipelines:

add_memory()               — simple direct ADD (no LLM extraction)
add_memory_with_decision() — V3 pipeline: extract facts → dedup → persist
update_memory()            — search semantically related → batch LLM decision
                             → execute UPDATE / DELETE / NOOP
"""
import hashlib
import logging
import re
import uuid
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

from core.async_utils import run_sync
from core.types import (
    Entity,
    MemoryEvent,
    MemoryItem,
    OperationResult,
    Relationship,
    SearchResult,
    TripleItem,
)
from llm.decision import MemoryDecisionEngine
from llm.entity_resolver import EntityResolver
from llm.extractor import EntityExtractor
from llm.time_extractor import TimeExtractor
from storage.graph_store import GraphStore
from storage.redis_store import RedisStore
from storage.vector_store import VectorStore

logger = logging.getLogger(__name__)


class MemoryStore:
    """
    Core memory store that orchestrates LLM decisions + storage operations.
    """

    def __init__(
        self,
        vector_store: VectorStore,
        graph_store: GraphStore,
        embedding_model,
        llm_client,
        redis_store: Optional[RedisStore] = None,
    ):
        self.vector_store = vector_store
        self.graph_store = graph_store
        self.embedding_model = embedding_model
        self.decision_engine = MemoryDecisionEngine(llm_client)
        self.entity_extractor = EntityExtractor(llm_client)
        self.entity_resolver = EntityResolver(llm_client)
        self.time_extractor = TimeExtractor(llm_client)
        self.redis: Optional[RedisStore] = redis_store
        # In-memory fallback for user identity resolution
        self._user_identities: Dict[str, str] = {}

    # =========================================================================
    # Pronoun Resolution
    # =========================================================================

    def _get_user_identity(self, user_id: str) -> str:
        """
        Look up the user's established name from Redis cache → Neo4j person entities.
        Falls back to user_id if no name is found.
        """
        if user_id in self._user_identities:
            return self._user_identities[user_id]
    
        # Try Redis cache first
        if self.redis:
            cached = self.redis.get_user_identity(user_id)
            if cached:
                self._user_identities[user_id] = cached
                return cached
    
        try:
            with self.graph_store.driver.session() as session:
                result = session.run(
                    """
                    MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->(e:Entity {type: 'person'})
                    RETURN DISTINCT e.name AS name LIMIT 10
                    """,
                    uid=user_id,
                )
                for record in result:
                    name = record["name"]
                    if name not in {
                        "\u6211", "\u4f60", "\u4ed6", "\u5979", "\u5b83",
                        "Person", "Speaker", "User", "Someone",
                    }:
                        self._user_identities[user_id] = name
                        if self.redis:
                            self.redis.set_user_identity(user_id, name)
                        logger.debug("Found user identity: %s", name)
                        return name
        except Exception as e:
            logger.debug("Could not query user identity: %s", e)
    
        self._user_identities[user_id] = user_id
        return user_id

    def _resolve_pronouns(self, content: str, user_id: str) -> Tuple[str, str]:
        """
        Replace first-person pronouns with the user's actual name for entity extraction.

        Returns (resolved_content, original_content).
        - resolved_content: pronoun-replaced text — used for entity extraction so that
          entity-entity relationships reference real names (not "我/you").
        - original_content: unchanged — stored in Qdrant / Neo4j as-is.
        """
        original = content
        user_name = self._get_user_identity(user_id)

        # Detect identity statements like "我叫张三" / "我是张三"
        name_pattern = re.compile(
            r"(?:我叫?|我是|我的名字叫?|名字叫?)\s*([\u4e00-\u9fffA-Za-z0-9_]+)",
            re.IGNORECASE,
        )
        match = name_pattern.search(content)
        if match:
            established = match.group(1)
            if established != user_name:
                self._user_identities[user_id] = established
                user_name = established
                if self.redis:
                    self.redis.set_user_identity(user_id, established)
                logger.info("Established user identity: %s", user_name)

        resolved = content
        resolved = re.sub(r"\b我的\b", f"{user_name}的", resolved)
        resolved = re.sub(r"\b我自己\b", user_name, resolved)
        resolved = re.sub(r"\b我\b", user_name, resolved)

        if resolved != original:
            logger.debug("Pronoun resolved: '%s' → '%s'", original[:40], resolved[:40])

        return resolved, original

    # =========================================================================
    # ADD Memory — direct (no LLM extraction)
    # =========================================================================

    async def add_memory_batch(
        self,
        memories: List[Dict[str, Any]],
    ) -> List[OperationResult]:
        """
        Optimized batch add with TRUE batch processing:
        
        1. Batch time extraction (ONE LLM call)
        2. Concurrent embedding (asyncio.gather)
        3. Batch entity extraction (ONE LLM call)
        4. Direct storage (skip extraction)
        
        This is MUCH more efficient than calling add_memory() multiple times.
        """
        import asyncio
        
        if not memories:
            return []
        
        results = []
        
        # Step 1: Batch time extraction (ONE LLM call) - run in thread pool
        texts_to_extract = []
        for mem in memories:
            if mem.get("observation_date"):
                texts_to_extract.append(None)
            else:
                texts_to_extract.append(mem["content"])
        
        time_results = await run_sync(
            self.time_extractor.extract_batch,
            [t for t in texts_to_extract if t is not None]
        )
        
        # Map results back to original indices
        time_map = {}
        time_idx = 0
        for i, text in enumerate(texts_to_extract):
            if text is None:
                time_map[i] = {
                    "has_time": True,
                    "time_expression": "explicit",
                    "parsed_datetime": memories[i].get("observation_date"),
                    "confidence": 1.0,
                    "reasoning": "Explicitly provided observation_date",
                }
            else:
                time_map[i] = time_results[time_idx]
                time_idx += 1
        
        logger.info(
            "Batch time extraction: %d memories, %d with time info",
            len(memories),
            sum(1 for r in time_map.values() if r["has_time"])
        )
        
        # Step 2: Batch embedding with concurrency and retry (optimized)
        logger.info("Batch embedding: %d memories", len(memories))
        
        try:
            # Use the optimized embed_batch method with concurrency and retry
            # Run in thread pool to avoid blocking event loop
            vectors = await run_sync(
                self.embedding_model.embed_batch,
                [mem["content"] for mem in memories]
            )
            
            logger.info("Batch embedding completed: %d vectors", len(vectors))
        except Exception as e:
            logger.error(f"Batch embedding failed: {e}")
            return [
                OperationResult(
                    success=False,
                    message=f"Embedding failed: {e}"
                )
                for _ in memories
            ]
        
        # Step 3: Batch entity extraction (ONE LLM call)
        logger.info("Batch entity extraction: %d memories", len(memories))
        contents_for_entity = [
            self._resolve_pronouns(mem["content"], mem["user_id"])[0]
            for mem in memories
        ]
        
        try:
            all_entities, all_relationships = await self.entity_extractor.extract_batch(
                contents_for_entity
            )
            logger.info(
                "Batch entity extraction: %d entities, %d relationships",
                sum(len(e) for e in all_entities),
                sum(len(r) for r in all_relationships)
            )
        except Exception as e:
            logger.error(f"Batch entity extraction failed: {e}")
            all_entities = [[] for _ in memories]
            all_relationships = [[] for _ in memories]
        
        # Step 4: Direct storage (skip extraction steps)
        collected_entities = []  # Collect all entities for batch resolution
        entity_user_pairs = []  # List of (entity, user_id) tuples
        
        for idx, mem in enumerate(memories):
            # Skip if already failed (embedding)
            if idx < len(results) and not results[idx].success:
                continue
            
            try:
                user_id = mem["user_id"]
                content = mem["content"]
                metadata = mem.get("metadata")
                time_info = time_map[idx]
                vector = vectors[idx]
                entities = all_entities[idx] if idx < len(all_entities) else []
                relationships = all_relationships[idx] if idx < len(all_relationships) else []
                
                # Use extracted time
                observation_date = time_info.get("parsed_datetime")
                
                # Direct storage (skip entity resolution for now)
                result = await self._store_memory(
                    user_id=user_id,
                    content=content,
                    metadata=metadata,
                    observation_date=observation_date,
                    vector=vector,
                    entities=entities,
                    relationships=relationships,
                    skip_entity_resolution=True,  # Skip for batch processing
                )
                
                # Collect entities for batch resolution (store as (entity, user_id) pairs)
                if result.success and entities:
                    for entity in entities:
                        collected_entities.append(entity)
                        entity_user_pairs.append((entity, user_id))
                
                # Update result
                if idx < len(results):
                    results[idx] = result
                else:
                    results.append(result)
                
            except Exception as e:
                logger.error(f"Failed to store memory at index {idx}: {e}")
                if idx < len(results):
                    results[idx] = OperationResult(
                        success=False,
                        message=f"Storage failed: {e}"
                    )
                else:
                    results.append(
                        OperationResult(
                            success=False,
                            message=f"Storage failed: {e}"
                        )
                    )
        
        # Step 5: Batch entity resolution (PARALLEL for multiple users)
        if collected_entities:
            logger.info("Batch entity resolution: %d entities", len(collected_entities))
            try:
                # Group entities by user_id using the pairs list
                user_entities_map = {}
                for entity, uid in entity_user_pairs:
                    if uid not in user_entities_map:
                        user_entities_map[uid] = []
                    user_entities_map[uid].append(entity)
                
                # Run batch resolution for each user IN PARALLEL
                import asyncio
                
                async def resolve_user_entities(user_id, entities):
                    """Helper to resolve entities for one user"""
                    try:
                        await self._run_entity_resolution(entities, user_id)
                        return True
                    except Exception as e:
                        logger.error(f"Entity resolution for user {user_id} failed: {e}")
                        return False
                
                # Parallel execution
                resolution_tasks = [
                    resolve_user_entities(user_id, entities)
                    for user_id, entities in user_entities_map.items()
                ]
                
                results_parallel = await asyncio.gather(
                    *resolution_tasks, 
                    return_exceptions=True
                )
                
                success_count = sum(1 for r in results_parallel if r is True)
                logger.info(
                    "Batch entity resolution completed: %d/%d users successful",
                    success_count, len(user_entities_map)
                )
                
            except Exception as e:
                logger.error(f"Batch entity resolution failed: {e}")
                # Don't fail the whole batch if resolution fails
        
        return results
    
    async def _store_memory(
        self,
        user_id: str,
        content: str,
        vector: List[float],
        entities: List[Entity],
        relationships: List[Relationship],
        metadata: Optional[Dict[str, Any]] = None,
        observation_date: Optional[str] = None,
        skip_entity_resolution: bool = False,
    ) -> OperationResult:
        """
        Store a memory to Neo4j and Qdrant (skip all extraction steps).
        
        Args:
            skip_entity_resolution: If True, skip entity resolution (for batch processing)
        """
        import uuid
        from datetime import datetime, timezone
        
        memory_id = str(uuid.uuid4())
        
        # Prepare metadata
        mem_metadata = dict(metadata or {})
        mem_metadata["entity_names"] = [e.name for e in entities]
        mem_metadata["created_at"] = datetime.now(timezone.utc).isoformat()
        
        if observation_date:
            mem_metadata["valid_from"] = observation_date
        
        # Store to Qdrant
        try:
            self.vector_store.add(
                memory_id=memory_id,
                text=content,
                vector=vector,
                metadata=mem_metadata,
                user_id=user_id
            )
        except Exception as e:
            logger.error(f"Qdrant storage failed: {e}")
            return OperationResult(success=False, message=f"Qdrant storage failed: {e}")
        
        # Store to Neo4j
        try:
            self.graph_store.add_memory(
                memory_id=memory_id,
                user_id=user_id,
                text=content,
                entities=entities,
                relationships=relationships,
                metadata=mem_metadata
            )
        except Exception as e:
            logger.error(f"Neo4j storage failed: {e}")
            return OperationResult(success=False, message=f"Neo4j storage failed: {e}")
        
        # Entity resolution (skip if batch processing)
        if entities and not skip_entity_resolution:
            await self._run_entity_resolution(entities, user_id)
        
        logger.info("Memory %s stored successfully", memory_id[:8])
        
        return OperationResult(
            success=True,
            memory_id=memory_id,
            event=MemoryEvent.ADD,
            message="Memory added successfully"
        )

    async def add_memory(
        self,
        user_id: str,
        content: str,
        metadata: Optional[Dict[str, Any]] = None,
        observation_date: Optional[str] = None,
        skip_time_extraction: bool = False,
    ) -> OperationResult:
        """
        Directly add a memory (no LLM extraction step).

        Flow:
          1. Resolve pronouns → resolved text for entity extraction
          2. Extract time information from content (if observation_date not provided)
          3. Embed original text → Qdrant
          4. Extract (entity, relation, entity) triplets → Neo4j
          5. Create Memory + Entity + Relationship nodes
        """
        memory_id = str(uuid.uuid4())

        resolved_content, original_content = self._resolve_pronouns(content, user_id)

        # Idempotency check via Redis
        content_hash = self._compute_hash(original_content)
        if self.redis:
            existing_mid = self.redis.check_idempotency(user_id, content_hash)
            if existing_mid:
                logger.info("Idempotency hit: content already stored as %s", existing_mid)
                return OperationResult(
                    success=True,
                    memory_id=existing_mid,
                    event=MemoryEvent.NOOP,
                    message="Duplicate content (idempotency)",
                )

        # Embed original content
        try:
            vector = self.embedding_model.embed(original_content)
        except Exception as e:
            logger.error("Embedding failed: %s", e)
            return OperationResult(success=False, message=f"Embedding failed: {e}")

        # Extract entities + relationships from resolved text
        entities, relationships = await self.entity_extractor.extract(resolved_content)

        # Extract time information (if not explicitly provided and not skipped)
        if skip_time_extraction and observation_date:
            # Time already extracted by batch processor
            valid_from = observation_date
            time_info = {
                "has_time": True,
                "time_expression": "batch_extracted",
                "parsed_datetime": valid_from,
                "confidence": 1.0,
                "reasoning": "Time extracted by batch processor",
            }
            logger.debug("Using batch-extracted observation_date: %s", valid_from)
        elif observation_date:
            # Use explicitly provided observation_date
            valid_from = observation_date
            time_info = {
                "has_time": True,
                "time_expression": "explicit",
                "parsed_datetime": valid_from,
                "confidence": 1.0,
                "reasoning": "Explicitly provided observation_date",
            }
            logger.debug("Using explicit observation_date: %s", valid_from)
        else:
            # Extract time from content
            time_info = self.time_extractor.extract_with_fallback(resolved_content)
            valid_from = time_info.get("parsed_datetime")
            if time_info["has_time"]:
                logger.debug(
                    "Time extracted from text: '%s' → %s (confidence: %.2f)",
                    time_info["time_expression"],
                    valid_from,
                    time_info["confidence"],
                )
            else:
                logger.debug("No time information found in text, using current time")

        mem_metadata = dict(metadata or {})
        mem_metadata["entity_names"] = [e.name for e in entities]
        mem_metadata["created_at"] = datetime.now(timezone.utc).isoformat()
        mem_metadata["hash"] = content_hash
        if valid_from:
            mem_metadata["valid_from"] = valid_from
            mem_metadata["time_expression"] = time_info.get("time_expression", "")
            mem_metadata["time_confidence"] = time_info.get("confidence", 0.0)

        # Persist to Qdrant
        try:
            self.vector_store.add(
                memory_id=memory_id,
                text=original_content,
                vector=vector,
                user_id=user_id,
                metadata=mem_metadata,
            )
        except Exception as e:
            logger.error("Vector store add failed: %s", e)
            return OperationResult(success=False, message=f"Vector store failed: {e}")

        # Persist to Neo4j
        try:
            self.graph_store.add_memory(
                memory_id=memory_id,
                user_id=user_id,
                text=original_content,
                entities=entities,
                relationships=relationships,
                metadata=mem_metadata,
            )
        except Exception as e:
            logger.error("Graph store add failed: %s", e)
            self.vector_store.delete(memory_id)
            return OperationResult(success=False, message=f"Graph store failed: {e}")

        # LLM-assisted entity resolution: merge duplicates in graph
        await self._run_entity_resolution(entities, user_id)

        # Persist entities to entity collection (mem0 style: dedup + search boost)
        await self._persist_entities_to_vector_store(entities, memory_id, user_id)
        
        # Mark in Redis idempotency cache
        if self.redis:
            self.redis.set_idempotency(user_id, content_hash, memory_id)
        
        logger.info("ADD memory %s: '%s'\u2026", memory_id, original_content[:50])
        return OperationResult(
            success=True,
            memory_id=memory_id,
            event=MemoryEvent.ADD,
            message="Memory added successfully",
            affected_memories=[memory_id],
        )

    # =========================================================================
    # ADD Memory with LLM Decision — V3 pipeline
    # =========================================================================

    async def add_memory_with_decision(
        self,
        user_id: str,
        new_messages: str,
        last_k_messages: Optional[List[Dict[str, str]]] = None,
        custom_instructions: Optional[str] = None,
        observation_date: Optional[str] = None,
    ) -> List[OperationResult]:
        """
        V3 ADD pipeline with LLM-driven extraction.

        Phase 0: Gather context (last messages, existing memories)
        Phase 1: Vector search for existing memories (semantic context)
        Phase 2: LLM extraction — ADDITIVE_EXTRACTION_PROMPT (ADD-only)
        Phase 3: Batch embed
        Phase 4: Hash dedup + Redis idempotency
        Phase 5: Pronoun resolution + persist to Qdrant (batch)
        Phase 6: Entity linking to Neo4j + entity resolution
        """
        results: List[OperationResult] = []

        # Phase 0-1: Retrieve existing memories for context
        existing_raw = self._get_existing_memories_for_user(user_id, limit=10)
        existing_memories = [{"id": m["id"], "text": m["text"]} for m in existing_raw]

        # Phase 2: LLM extraction
        extracted = await self.decision_engine.extract_memories(
            existing_memories=existing_memories,
            new_messages=new_messages,
            last_k_messages=last_k_messages,
            custom_instructions=custom_instructions,
            observation_date=observation_date,
        )
        if not extracted:
            logger.info("No new memories extracted from conversation")
            return results

        # Pre-fetch existing hashes for dedup
        existing_hashes = {
            m.get("payload", {}).get("hash", "")
            for m in self.vector_store.list_by_user(user_id, limit=1000)
        }
        seen_hashes: set = set()

        for item in extracted:
            if not item.text:
                continue

            # Phase 4: Hash dedup (in-memory + Redis idempotency)
            mem_hash = self._compute_hash(item.text)
            if mem_hash in existing_hashes or mem_hash in seen_hashes:
                logger.debug("Skipping duplicate: '%s'…", item.text[:50])
                continue
            if self.redis:
                existing_mid = self.redis.check_idempotency(user_id, mem_hash)
                if existing_mid:
                    logger.debug("Idempotency hit: '%s'", item.text[:50])
                    results.append(OperationResult(
                        success=True, memory_id=existing_mid,
                        event=MemoryEvent.NOOP, message="Duplicate content (idempotency)",
                    ))
                    continue
            seen_hashes.add(mem_hash)

            memory_id = str(uuid.uuid4())

            # Phase 5: Pronoun resolution + embed
            resolved_text, original_text = self._resolve_pronouns(item.text, user_id)

            try:
                vector = self.embedding_model.embed(original_text)
            except Exception as e:
                logger.error("Embedding failed for item '%s': %s", item.text[:30], e)
                continue

            # Extract time information
            if observation_date:
                valid_from = observation_date
                time_info = {
                    "has_time": True,
                    "time_expression": "explicit",
                    "parsed_datetime": valid_from,
                    "confidence": 1.0,
                }
            else:
                time_info = self.time_extractor.extract_with_fallback(resolved_text)
                valid_from = time_info.get("parsed_datetime")

            metadata: Dict[str, Any] = {
                "entity_names": [],
                "created_at": datetime.now(timezone.utc).isoformat(),
                "hash": mem_hash,
                "linked_memory_ids": item.linked_memory_ids,
            }
            if valid_from:
                metadata["valid_from"] = valid_from
                metadata["time_expression"] = time_info.get("time_expression", "")
                metadata["time_confidence"] = time_info.get("confidence", 0.0)

            # Persist to Qdrant
            try:
                self.vector_store.add(
                    memory_id=memory_id,
                    text=original_text,
                    vector=vector,
                    user_id=user_id,
                    metadata=metadata,
                )
            except Exception as e:
                logger.error("Vector store add failed: %s", e)
                continue

            # Phase 6: Entity linking to Neo4j (use resolved text for extraction)
            try:
                entities, relationships = await self.entity_extractor.extract(resolved_text)
                metadata["entity_names"] = [e.name for e in entities]
                self.graph_store.add_memory(
                    memory_id=memory_id,
                    user_id=user_id,
                    text=original_text,
                    entities=entities,
                    relationships=relationships,
                    metadata=metadata,
                )
                # Entity resolution: merge duplicates
                await self._run_entity_resolution(entities, user_id)
                # Entity collection update
                await self._persist_entities_to_vector_store(entities, memory_id, user_id)
            except Exception as e:
                logger.error("Graph store add failed: %s", e)

            # Mark in Redis idempotency cache
            if self.redis:
                self.redis.set_idempotency(user_id, mem_hash, memory_id)

            results.append(OperationResult(
                success=True,
                memory_id=memory_id,
                event=MemoryEvent.ADD,
                message="Memory added successfully",
                affected_memories=[memory_id],
            ))

        return results

    # =========================================================================
    # UPDATE Memory — vector search + batch LLM decision
    # =========================================================================

    async def update_memory(
        self,
        memory_id: str,
        user_id: str,
        new_content: str,
    ) -> OperationResult:
        """
        Update a memory using batch LLM decision.

        Flow:
          1. Verify the target memory exists and belongs to the user
          2. Vector-search semantically related memories (top-10)
          3. Batch LLM decision: compare new_content against all related memories
          4. Execute each actionable decision:
             - UPDATE: re-embed + update Qdrant + update Neo4j
             - DELETE: remove from Qdrant + Neo4j
             - ADD: create new memory
        """
        # Step 1: Verify target memory
        existing = self.graph_store.get_memory(memory_id)
        if not existing:
            return OperationResult(
                success=False, message=f"Memory {memory_id} not found"
            )
        if existing.get("user_id") != user_id:
            return OperationResult(
                success=False, message="Memory does not belong to user"
            )

        # Step 2: Vector-search related memories (semantic neighbours)
        try:
            query_vector = self.embedding_model.embed(new_content)
            candidates_raw = self.vector_store.search(
                query_vector=query_vector,
                user_id=user_id,
                top_k=10,
            )
        except Exception as e:
            logger.warning("Vector search in update failed: %s", e)
            candidates_raw = []

        # Build existing-memories list for batch decision
        # Always include the target memory
        candidate_map: Dict[str, Dict[str, Any]] = {}
        candidate_map[memory_id] = existing

        for r in candidates_raw:
            cid = str(r["id"])
            if cid not in candidate_map:
                candidate_map[cid] = {
                    "id": cid,
                    "text": r.get("payload", {}).get("data", ""),
                    "user_id": user_id,
                }

        existing_memories = [
            {"id": cid, "text": m.get("text", m.get("data", ""))}
            for cid, m in candidate_map.items()
        ]

        # Step 3: Batch LLM decision
        decisions = await self.decision_engine.decide_updates_batch(
            existing_memories=existing_memories,
            new_facts=[new_content],
        )

        if not decisions:
            return OperationResult(
                success=True,
                memory_id=memory_id,
                event=MemoryEvent.NOOP,
                message="No update needed",
            )

        affected: List[str] = []
        primary_result: Optional[OperationResult] = None

        for decision in decisions:
            if decision.event == MemoryEvent.NOOP:
                continue

            if decision.event == MemoryEvent.UPDATE:
                res = await self._apply_update(decision.id, user_id, decision.text)
                affected.append(decision.id)
                if decision.id == memory_id:
                    primary_result = res

            elif decision.event == MemoryEvent.DELETE:
                res = await self._delete_memory_internal(decision.id)
                affected.append(decision.id)
                if decision.id == memory_id:
                    primary_result = res

            elif decision.event == MemoryEvent.ADD:
                res = await self.add_memory(user_id=user_id, content=decision.text)
                if res.success and res.memory_id:
                    affected.append(res.memory_id)

        if primary_result is None:
            primary_result = OperationResult(
                success=True,
                memory_id=memory_id,
                event=MemoryEvent.NOOP,
                message="Target memory unchanged; related memories updated",
                affected_memories=affected,
            )
        else:
            primary_result.affected_memories = affected

        return primary_result

    async def _apply_update(
        self,
        memory_id: str,
        user_id: str,
        new_text: str,
    ) -> OperationResult:
        """
        Apply an UPDATE decision with temporal tracking.

        Instead of overwriting the old memory in-place, we:
        1. Expire the old memory (set valid_until = now in Neo4j + Qdrant)
        2. Create a brand-new memory with the updated text (valid_from = now)

        This preserves the old version for temporal/history queries while
        ensuring the new version becomes the "current" fact.
        """
        # Re-embed the updated text
        try:
            vector = self.embedding_model.embed(new_text)
        except Exception as e:
            logger.error("Embedding failed for UPDATE: %s", e)
            return OperationResult(success=False, message=f"Embedding failed: {e}")

        # Re-extract entities
        entities, relationships = await self.entity_extractor.extract(new_text)

        # ── Step 1: Expire old memory (soft-delete) ──
        try:
            self.graph_store.expire_memory(memory_id)
            self.vector_store.expire(memory_id)
        except Exception as e:
            logger.warning("Failed to expire old memory %s: %s", memory_id, e)

        # ── Step 2: Create new memory ──
        new_memory_id = str(uuid.uuid4())
        now_iso = datetime.now(timezone.utc).isoformat()
        metadata = {
            "entity_names": [e.name for e in entities],
            "created_at": now_iso,
            "valid_from": now_iso,
            "updated_at": now_iso,
            "hash": self._compute_hash(new_text),
            "user_id": user_id,
            "supersedes": memory_id,  # Track lineage: which memory this replaced
        }

        # Persist new version to Qdrant - run in thread pool
        try:
            await run_sync(
                self.vector_store.add,
                memory_id=new_memory_id,
                text=new_text,
                vector=vector,
                user_id=user_id,
                metadata=metadata,
            )
        except Exception as e:
            logger.error("Vector add failed for UPDATE: %s", e)
            return OperationResult(success=False, message=f"Vector update failed: {e}")

        # Persist new version to Neo4j - run in thread pool
        try:
            await run_sync(
                self.graph_store.add_memory,
                memory_id=new_memory_id,
                user_id=user_id,
                text=new_text,
                entities=entities,
                relationships=relationships,
                metadata=metadata,
            )
        except Exception as e:
            logger.error("Graph add failed for UPDATE: %s", e)
            return OperationResult(success=False, message=f"Graph update failed: {e}")

        logger.info(
            "UPDATE memory: expired %s → created %s", memory_id, new_memory_id
        )
        return OperationResult(
            success=True,
            memory_id=new_memory_id,
            event=MemoryEvent.UPDATE,
            message=f"Memory updated (old={memory_id} expired, new={new_memory_id})",
            affected_memories=[memory_id, new_memory_id],
        )

    # =========================================================================
    # DELETE Memory
    # =========================================================================

    async def delete_memory(self, memory_id: str, user_id: str, hard: bool = False) -> OperationResult:
        """
        Delete a memory after verifying ownership.

        By default performs a soft-delete (expire: set valid_until = now).
        Pass hard=True for permanent removal.
        """
        existing = self.graph_store.get_memory(memory_id)
        if not existing:
            return OperationResult(success=False, message=f"Memory {memory_id} not found")
        if existing.get("user_id") != user_id:
            return OperationResult(success=False, message="Memory does not belong to user")
        if hard:
            return await self._hard_delete_memory(memory_id, user_id)
        return await self._delete_memory_internal(memory_id, user_id)

    async def _delete_memory_internal(self, memory_id: str, user_id: str = "") -> OperationResult:
        """
        Soft-delete: expire the memory (set valid_until = now).
        The memory remains in both Qdrant and Neo4j for temporal queries.
        """
        try:
            await run_sync(self.graph_store.expire_memory, memory_id)
        except Exception as e:
            logger.error("Graph expire failed: %s", e)
            return OperationResult(success=False, message=f"Graph expire failed: {e}")

        try:
            await run_sync(self.vector_store.expire, memory_id)
        except Exception as e:
            logger.error("Vector expire failed: %s", e)

        logger.info("SOFT-DELETE (expire) memory %s", memory_id)
        return OperationResult(
            success=True,
            memory_id=memory_id,
            event=MemoryEvent.DELETE,
            message="Memory expired (soft-delete)",
            affected_memories=[memory_id],
        )

    async def _hard_delete_memory(self, memory_id: str, user_id: str = "") -> OperationResult:
        """Permanent removal — hard-delete from Qdrant + Neo4j."""
        try:
            await run_sync(self.vector_store.delete, memory_id)
        except Exception as e:
            logger.error("Vector delete failed: %s", e)

        try:
            await run_sync(self.graph_store.delete_memory, memory_id)
        except Exception as e:
            logger.error("Graph delete failed: %s", e)
            return OperationResult(success=False, message=f"Graph delete failed: {e}")

        # Clean up entity collection
        if user_id:
            try:
                await run_sync(self.vector_store.remove_memory_from_entities, memory_id, user_id)
            except Exception as e:
                logger.warning("Entity cleanup failed for memory %s: %s", memory_id, e)

        logger.info("HARD-DELETE memory %s", memory_id)
        return OperationResult(
            success=True,
            memory_id=memory_id,
            event=MemoryEvent.DELETE,
            message="Memory permanently deleted",
            affected_memories=[memory_id],
        )

    # =========================================================================
    # Search
    # =========================================================================

    async def search_memories(
        self,
        user_id: str,
        query: str,
        limit: int = 10,
        boost_entities: Optional[Dict[str, float]] = None,
        current_only: bool = True,
        as_of: Optional[str] = None,
        include_expired: bool = False,
    ) -> List[SearchResult]:
        """
        Hybrid search: dense vector + BM25 (sigmoid) + entity boosting.

        Scoring pipeline with **dynamic selection**:
          1. Embed query → dense vector
          2. Entity collection lookup → per-memory boost scores
          3. Dense Qdrant search → semantic candidates [0,1]
          4. BM25 scoring on each candidate → sigmoid normalized [0,1]
          5. score_and_rank(): combined = (semantic + bm25 + entity) / max_possible
          6. Dynamic selection: filter score > 0.1 → take top 80% → cap at limit

        Temporal filters:
        - current_only=True (default): only return memories with valid_until IS NULL
        - include_expired=True: return all memories (current + expired)
        - as_of="2024-01-15T00:00:00Z": point-in-time query (delegates to Neo4j)
        """
        # Point-in-time query: delegate to Neo4j (Qdrant doesn't support range filters on nullable dates easily)
        if as_of:
            neo4j_results = self.graph_store.get_memories_as_of(
                user_id=user_id,
                as_of_iso=as_of,
                limit=limit,
            )
            return [
                SearchResult(
                    memory_id=r["id"],
                    text=r.get("text", ""),
                    score=1.0,
                    valid_from=r.get("valid_from"),
                    valid_until=r.get("valid_until"),
                )
                for r in neo4j_results
            ]

        try:
            query_vector = await run_sync(self.embedding_model.embed, query)
        except Exception as e:
            logger.error("Query embedding failed: %s", e)
            return []

        # Entity boosting (mem0 style): if no external boosts, compute from entity collection
        if boost_entities is None:
            boost_entities = self.vector_store.get_entity_boosts(
                query_text=query,
                query_vector=query_vector,
                user_id=user_id,
                top_k=5,
            )

        # Determine temporal filter for Qdrant search
        qdrant_current_only = current_only and not include_expired

        results = await run_sync(
            self.vector_store.search_hybrid,
            query_text=query,
            query_vector=query_vector,
            user_id=user_id,
            limit=limit,
            boost_entities=boost_entities,
            current_only=qdrant_current_only,
        )

        search_results: List[SearchResult] = []
        for r in results:
            payload = r.get("payload", {})
            entities = [
                Entity(name=name, type="extracted")
                for name in payload.get("entity_names", [])
            ]
            search_results.append(SearchResult(
                memory_id=str(r["id"]),
                text=payload.get("data", ""),
                score=r["score"],
                metadata=payload,
                entities=entities,
                valid_from=payload.get("valid_from"),
                valid_until=payload.get("valid_until"),
            ))

        return search_results

    async def search_by_entity(
        self,
        user_id: str,
        entity_name: str,
        entity_type: Optional[str] = None,
    ) -> List[SearchResult]:
        """Search memories containing a specific entity (exact match via Neo4j)."""
        results = self.graph_store.search_by_entity(
            entity_name=entity_name,
            user_id=user_id,
            entity_type=entity_type,
        )
        return [
            SearchResult(
                memory_id=r["id"],
                text=r["text"],
                score=1.0,
                metadata={},
                entities=[Entity(name=r["entity_name"], type=r["entity_type"])],
            )
            for r in results
        ]

    # =========================================================================
    # Entity Resolution (LLM-assisted)
    # =========================================================================

    async def _run_entity_resolution(
        self,
        entities: List[Entity],
        user_id: str,
    ):
        """
        After adding entities to Neo4j, check if any newly created entity
        is a duplicate of an existing one and merge them.

        This is a post-write pass: entities are already in the graph via MERGE.
        We only look for *different-name-but-same-concept* duplicates.
        """
        if not entities:
            return

        try:
            merge_map = await self.entity_resolver.resolve_batch(
                new_entities=entities,
                graph_store=self.graph_store,
                user_id=user_id,
            )

            for new_name, existing_name in merge_map.items():
                if existing_name and existing_name != new_name:
                    self.graph_store.merge_entities(
                        source_name=new_name,
                        target_name=existing_name,
                    )
        except Exception as e:
            logger.warning("Entity resolution pass failed (non-fatal): %s", e)

    # =========================================================================
    # Utilities
    # =========================================================================

    @staticmethod
    def _compute_hash(text: str) -> str:
        return hashlib.md5(text.encode()).hexdigest()

    def _get_existing_memories_for_user(
        self,
        user_id: str,
        limit: int = 10,
    ) -> List[Dict[str, Any]]:
        """Return [{id, text, payload}] for the user's most recent memories."""
        memories = self.vector_store.list_by_user(user_id, limit=limit)
        return [
            {
                "id": m["id"],
                "text": m.get("payload", {}).get("data", ""),
                "payload": m.get("payload", {}),
            }
            for m in memories
        ]

    def get_user_stats(self, user_id: str) -> Dict[str, int]:
        return self.graph_store.get_user_stats(user_id)

    async def search_by_triple(
        self,
        user_id: str,
        source_entity: str,
        target_entity: str,
    ) -> List[SearchResult]:
        """Search memories by (entity → entity) edge."""
        results = self.graph_store.search_by_relationship(
            entity1=source_entity,
            entity2=target_entity,
            user_id=user_id,
        )
        return [
            SearchResult(
                memory_id=r["id"],
                text=r["text"],
                score=1.0,
                metadata={},
                entities=[
                    Entity(name=r.get("from_entity", ""), type=""),
                    Entity(name=r.get("to_entity", ""), type=""),
                ],
            )
            for r in results
        ]

    def get_triples_for_user(self, user_id: str) -> List[TripleItem]:
        """Get all (entity, relation, entity) triples for a user from Neo4j."""
        graph_data = self.graph_store.get_graph_data(user_id, limit=500)

        triples: List[TripleItem] = []
        for edge in graph_data.get("edges", []):
            if edge.get("type") == "LINKED_TO" or edge.get("label") == "LINKED_TO":
                continue
            source_id = edge.get("source", "")
            target_id = edge.get("target", "")
            if source_id.startswith("entity_") and target_id.startswith("entity_"):
                source_name = source_id.replace("entity_", "", 1)
                target_name = target_id.replace("entity_", "", 1)
                triples.append(TripleItem(
                    source_entity=source_name,
                    relation=edge.get("label", "RELATED_TO"),
                    target_entity=target_name,
                    description=edge.get("description", ""),
                    strength=edge.get("strength", 1.0),
                ))

        return triples

    # =========================================================================
    # Entity Collection Persistence (mem0 style)
    # =========================================================================

    async def _persist_entities_to_vector_store(
        self,
        entities: List[Entity],
        memory_id: str,
        user_id: str,
    ):
        """
        Persist extracted entities to the entity collection (mem0 style).

        - Embed entity names
        - Dedup against existing entities (similarity >= 0.95)
        - Merge linked_memory_ids for existing entities
        """
        if not entities:
            return

        # Deduplicate by name (case-insensitive)
        seen: Dict[str, Entity] = {}
        for e in entities:
            key = e.name.lower()
            if key not in seen:
                seen[key] = e

        unique_entities = list(seen.values())

        # Batch-check Redis cache for entity embeddings
        entity_names = [e.name for e in unique_entities]
        cached_embeddings: Dict[str, Optional[List[float]]] = {}
        if self.redis:
            cached_embeddings = self.redis.get_entity_embeddings_batch(entity_names)

        # Embed entity names (cache-first, use batch for uncached)
        entity_data: List[Dict[str, Any]] = []
        valid_vectors: List[List[float]] = []
        new_embeddings: Dict[str, List[float]] = {}  # to cache back

        # Separate cached vs uncached entities
        uncached_entities: List[Entity] = []
        cached_order: List[Entity] = []  # entities with cached vectors

        for e in unique_entities:
            vec = cached_embeddings.get(e.name)
            if vec is not None:
                cached_order.append(e)
                entity_data.append({
                    "name": e.name,
                    "type": e.type,
                    "description": e.description,
                    "linked_memory_ids": [memory_id],
                })
                valid_vectors.append(vec)
            else:
                uncached_entities.append(e)

        # Batch embed uncached entities
        if uncached_entities:
            try:
                names = [e.name for e in uncached_entities]
                batch_vecs = await run_sync(self.embedding_model.embed_batch, names)
                for e, vec in zip(uncached_entities, batch_vecs):
                    # Validate vector: must be List[float], not nested/corrupt
                    if (
                        not isinstance(vec, list)
                        or len(vec) == 0
                        or not isinstance(vec[0], (int, float))
                    ):
                        logger.warning(
                            "Invalid entity vector for '%s': type=%s, sample=%s — skipping",
                            e.name, type(vec).__name__, str(vec)[:80],
                        )
                        continue
                    new_embeddings[e.name] = vec
                    entity_data.append({
                        "name": e.name,
                        "type": e.type,
                        "description": e.description,
                        "linked_memory_ids": [memory_id],
                    })
                    valid_vectors.append(vec)
            except Exception as ex:
                logger.warning("Batch entity embedding failed: %s", ex)

        # Cache new embeddings back to Redis
        if new_embeddings and self.redis:
            self.redis.set_entity_embeddings_batch(new_embeddings)

        if entity_data and valid_vectors:
            try:
                await run_sync(
                    self.vector_store.add_entities_batch,
                    entities=entity_data,
                    vectors=valid_vectors,
                    user_id=user_id,
                )
            except Exception as e:
                logger.warning("Entity collection update failed: %s", e)

    def delete_all(self) -> Dict[str, int]:
        """Delete ALL memories from Neo4j, Qdrant, and Redis caches."""
        graph_result = self.graph_store.delete_all()
        deleted_vectors = self.vector_store.delete_all()

        # Flush Redis caches (idempotency, user identity, entity embeddings)
        deleted_redis_keys = 0
        if self.redis:
            deleted_redis_keys = self.redis.flush_memory_keys()

        # Clear in-memory caches
        self._user_identities.clear()

        logger.info(
            "Deleted all: graph=%s, vectors=%d, redis_keys=%d",
            graph_result, deleted_vectors, deleted_redis_keys,
        )
        return {
            "deleted_memories": graph_result.get("deleted_memories", 0),
            "deleted_entities": graph_result.get("deleted_entities", 0),
            "deleted_vectors": deleted_vectors,
            "deleted_redis_keys": deleted_redis_keys,
        }
