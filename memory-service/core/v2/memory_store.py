"""
V2 Memory Store - ADD-Only Mode (Mem0 v3 style)

This is a simplified, high-performance memory store that:
1. Only ADDs memories (no UPDATE/DELETE during write)
2. Skips entity resolution (faster)
3. Uses hybrid search for deduplication at retrieval time
4. Uses pronoun resolution for better entity extraction
"""
import logging
import re
import uuid
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

from core.async_utils import run_sync
from core.types import (
    Entity,
    MemoryEvent,
    OperationResult,
    Relationship,
)

logger = logging.getLogger(__name__)


class V2MemoryStore:
    """
    ADD-Only memory store for high-performance writes.
    
    Inspired by Mem0 v3 architecture:
    - Single-pass extraction (1 LLM call)
    - No entity resolution during write
    - All memories are ADDed (no UPDATE/DELETE)
    - Deduplication happens at retrieval time via hybrid search
    """
    
    def __init__(
        self,
        vector_store,
        graph_store,
        embedding_model,
        time_extractor,
        entity_extractor,
        redis_store=None,
    ):
        self.vector_store = vector_store
        self.graph_store = graph_store
        self.embedding_model = embedding_model
        self.time_extractor = time_extractor
        self.entity_extractor = entity_extractor
        self.redis = redis_store
        
        # User identity cache for pronoun resolution
        self._user_identities: Dict[str, str] = {}
    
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
            # Query Neo4j for person entities linked to this user's memories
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
                    # Filter out pronouns and generic names
                    if name not in {
                        "我", "你", "他", "她", "它",
                        "Person", "Speaker", "User", "Someone",
                    }:
                        self._user_identities[user_id] = name
                        if self.redis:
                            self.redis.set_user_identity(user_id, name)
                        logger.debug("Found user identity: %s", name)
                        return name
        except Exception as e:
            logger.debug("Could not query user identity: %s", e)
    
        # Fallback to user_id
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
        
    async def add_memory_batch(
        self,
        memories: List[Dict[str, Any]],
    ) -> List[OperationResult]:
        """
        ADD-Only batch memory addition (Mem0 v3 style).
        
        Flow:
          1. Batch extract time information (rule-based, fast)
          2. Batch embed all memories (concurrent)
          3. Batch extract entities (SINGLE LLM call for all)
          4. Store to Qdrant + Neo4j (ADD only, no resolution)
          5. DONE! (no entity resolution step)
        
        Args:
            memories: List of memory dicts with keys:
                - user_id: str
                - content: str
                - metadata: Optional[Dict]
                
        Returns:
            List of OperationResult for each memory
        """
        logger.info("V2 ADD-Only batch: processing %d memories", len(memories))
        
        # Step 1: Pronoun resolution (replace "我" with user's name)
        # This is crucial for entity extraction quality
        contents_for_extraction = []
        for mem in memories:
            resolved_content, _ = self._resolve_pronouns(
                mem["content"], 
                mem["user_id"]
            )
            contents_for_extraction.append(resolved_content)
        
        # Step 2: Batch extract time (rule-based, very fast)
        # Run in thread pool to avoid blocking event loop
        time_results = await run_sync(
            self.time_extractor.extract_batch,
            contents_for_extraction
        )
        
        # Step 3: Batch extract entities (SINGLE LLM call!)
        try:
            all_entities, all_relationships = await self.entity_extractor.extract_batch(contents_for_extraction)
        except Exception as e:
            logger.error(f"V2 batch entity extraction failed: {e}")
            raise  # Re-raise exception - no silent fallback
        
        # Step 4: Batch embed all memories (concurrent)
        # Use original content for embedding (not resolved)
        original_contents = [mem["content"] for mem in memories]
        try:
            # Run blocking embedding in thread pool
            all_vectors = await run_sync(
                self.embedding_model.embed_batch, 
                original_contents
            )
        except Exception as e:
            logger.error(f"V2 batch embedding failed: {e}")
            return [
                OperationResult(success=False, message=f"Embedding failed: {e}")
                for _ in memories
            ]
        
        # Step 4: Store all memories (can be parallelized)
        results = []
        for idx, mem in enumerate(memories):
            try:
                result = await self._store_single_memory(
                    memory=mem,
                    entities=all_entities[idx],
                    relationships=all_relationships[idx],
                    vector=all_vectors[idx],
                    time_info=time_results[idx],
                )
                results.append(result)
            except Exception as e:
                logger.error(f"V2 batch memory {idx} failed: {e}")
                results.append(
                    OperationResult(
                        success=False,
                        message=f"ADD failed: {e}"
                    )
                )
        
        success_count = sum(1 for r in results if r.success)
        logger.info(
            "V2 ADD-Only batch completed: %d/%d successful",
            success_count, len(memories)
        )
        
        return results
    
    async def _store_single_memory(
        self,
        memory: Dict[str, Any],
        entities: list,
        relationships: list,
        vector: list,
        time_info: dict,
    ) -> OperationResult:
        """
        Store a single memory (already extracted).
        
        This is called after batch extraction.
        """
        user_id = memory["user_id"]
        content = memory["content"]
        metadata = memory.get("metadata")
        observation_date = time_info.get("parsed_datetime")
        
        # Generate memory ID
        memory_id = str(uuid.uuid4())
        
        # Prepare metadata
        mem_metadata = dict(metadata or {})
        mem_metadata["entity_names"] = [e.name for e in entities]
        mem_metadata["created_at"] = datetime.now(timezone.utc).isoformat()
        if observation_date:
            mem_metadata["valid_from"] = observation_date
        
        # Store to Qdrant (blocking, run in thread pool)
        await run_sync(
            self.vector_store.add,
            memory_id=memory_id,
            text=content,
            vector=vector,
            metadata=mem_metadata,
            user_id=user_id
        )
        
        # Store to Neo4j (ADD only, no entity resolution, run in thread pool)
        await run_sync(
            self.graph_store.add_memory,
            memory_id=memory_id,
            user_id=user_id,
            text=content,
            entities=entities,
            relationships=relationships,
            metadata=mem_metadata
        )
        
        logger.info(f"V2 ADD-Only: Memory {memory_id[:8]} stored successfully")
        
        return OperationResult(
            success=True,
            memory_id=memory_id,
            event=MemoryEvent.ADD,  # Always ADD
            message="Memory added (ADD-Only mode)"
        )
    
    async def _add_single_memory(
        self,
        memory: Dict[str, Any],
    ) -> OperationResult:
        """
        ADD a single memory without entity resolution.
        
        This is the core ADD-Only operation.
        """
        user_id = memory["user_id"]
        content = memory["content"]
        metadata = memory.get("metadata")
        
        # Step 1: Extract time (fast rule-based)
        time_info = self.time_extractor.extract_with_fallback(content)
        observation_date = time_info.get("parsed_datetime")
        
        # Step 2: Embed content
        try:
            vector = self.embedding_model.embed(content)
        except Exception as e:
            logger.error(f"V2 embedding failed: {e}")
            return OperationResult(
                success=False,
                message=f"Embedding failed: {e}"
            )
        
        # Step 3: Extract entities (single LLM call, no resolution)
        try:
            entities, relationships = await self.entity_extractor.extract(content)
        except Exception as e:
            logger.warning(f"V2 entity extraction failed (non-fatal): {e}")
            entities = []
            relationships = []
        
        # Step 4: Store to databases (ADD only)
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
            logger.error(f"V2 Qdrant storage failed: {e}")
            return OperationResult(
                success=False,
                message=f"Qdrant storage failed: {e}"
            )
        
        # Store to Neo4j (ADD only, no entity resolution)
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
            logger.error(f"V2 Neo4j storage failed: {e}")
            return OperationResult(
                success=False,
                message=f"Neo4j storage failed: {e}"
            )
        
        logger.info(f"V2 ADD-Only: Memory {memory_id[:8]} stored successfully")
        
        return OperationResult(
            success=True,
            memory_id=memory_id,
            event=MemoryEvent.ADD,  # Always ADD
            message="Memory added (ADD-Only mode)"
        )
    
    async def add_memory(
        self,
        user_id: str,
        content: str,
        metadata: Optional[Dict[str, Any]] = None,
        observation_date: Optional[str] = None,
    ) -> OperationResult:
        """
        ADD a single memory (convenience method).
        
        This wraps _add_single_memory with a simpler interface.
        """
        memory = {
            "user_id": user_id,
            "content": content,
            "metadata": metadata,
        }
        
        # If observation_date is provided, skip time extraction
        if observation_date:
            metadata = metadata or {}
            metadata["valid_from"] = observation_date
        
        result = await self._add_single_memory(memory)
        return result
