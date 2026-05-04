"""Qdrant Vector Store - Memory and entity embeddings with BM25 sparse vectors

Supports:
- Memory collection: stores memory text embeddings with metadata
- Entity collection: stores entity embeddings for dedup and search boost (mem0 style)
- Temporal fields: valid_from / valid_until for time-aware memory
"""
import logging
import math
import re
from collections import Counter
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

import jieba
from qdrant_client import QdrantClient
from qdrant_client.http import models
from qdrant_client.http.exceptions import UnexpectedResponse

logger = logging.getLogger(__name__)

# Chinese stopwords (common function words / particles)
_ZH_STOPWORDS = {
    "的", "了", "在", "是", "我", "有", "和", "就", "不", "人", "都", "一", "一个",
    "上", "也", "很", "到", "说", "要", "去", "你", "会", "着", "没有", "看",
    "好", "自己", "这", "他", "她", "它", "什么", "那", "里", "只", "时", "大",
    "可以", "就是", "还", "以", "为", "这个", "对", "中", "了解", "其",
}

# English stopwords
_EN_STOPWORDS = {
    'a', 'an', 'the', 'is', 'are', 'was', 'were', 'be', 'been', 'being',
    'have', 'has', 'had', 'do', 'does', 'did', 'will', 'would', 'could',
    'should', 'may', 'might', 'must', 'shall', 'can', 'need', 'to', 'of',
    'in', 'for', 'on', 'with', 'at', 'by', 'from', 'as', 'into', 'through',
}


def lemmatize_for_bm25(text: str) -> str:
    """Tokenize text for BM25 matching - supports both Chinese (jieba) and English."""
    text = text.lower()
    tokens: List[str] = []

    # Chinese characters present → use jieba
    if re.search(r'[\u4e00-\u9fff]', text):
        for word in jieba.cut_for_search(text):
            w = word.strip()
            if len(w) >= 1 and w not in _ZH_STOPWORDS and not re.fullmatch(r'\s+', w):
                tokens.append(w)

    # English / numeric tokens
    for tok in re.findall(r'\b[a-z0-9]+\b', text):
        if len(tok) > 1 and tok not in _EN_STOPWORDS:
            tokens.append(tok)

    return " ".join(tokens)


class BM25:
    """Simple BM25 implementation for sparse vector generation"""

    def __init__(self, k1: float = 1.5, b: float = 0.75):
        self.k1 = k1
        self.b = b
        self.avgdl = 0
        self.doc_freqs = {}
        self.idf = {}
        self.sorted_terms = []

    def fit(self, corpus: List[str]):
        """Build BM25 index from corpus of lemmatized texts"""
        doc_count = len(corpus)
        doc_freqs = {}
        doc_lengths = []

        for text in corpus:
            tokens = text.split()
            doc_lengths.append(len(tokens))
            frequencies = Counter(tokens)
            for word, freq in frequencies.items():
                doc_freqs[word] = doc_freqs.get(word, 0) + 1

        self.avgdl = sum(doc_lengths) / doc_count if doc_count > 0 else 0
        self.sorted_terms = sorted(doc_freqs.keys())

        self.idf = {}
        for word, freq in doc_freqs.items():
            self.idf[word] = math.log((doc_count - freq + 0.5) / (freq + 0.5) + 1)

    def get_sparse_vector(self, text: str) -> Tuple[List[int], List[float]]:
        """Get BM25 sparse vector for a text"""
        words = text.split()
        word_freq = Counter(words)
        doc_len = len(words)

        indices = []
        values = []

        for word, freq in word_freq.items():
            if word in self.idf:
                idf = self.idf[word]
                numerator = freq * (self.k1 + 1)
                denominator = freq + self.k1 * (1 - self.b + self.b * doc_len / self.avgdl) if self.avgdl > 0 else freq
                score = idf * numerator / denominator if denominator > 0 else 0
                idx = self.sorted_terms.index(word)
                indices.append(idx)
                values.append(score)

        return indices, values

    def score(self, query_lemmatized: str, doc_lemmatized: str) -> float:
        """Compute proper BM25 score between a query and a document.

        Unlike get_sparse_vector (which builds index-value pairs for Qdrant),
        this method returns the *actual* BM25 relevance score::

            BM25(Q, D) = Σ_{t ∈ Q∩D}  IDF(t) × TF(t,D)×(k1+1) / (TF(t,D) + k1×(1−b+b×|D|/avgdl))
        """
        if not self.idf or not query_lemmatized or not doc_lemmatized:
            return 0.0

        query_terms = set(query_lemmatized.split())
        doc_words = doc_lemmatized.split()
        if not doc_words:
            return 0.0

        doc_freq = Counter(doc_words)
        doc_len = len(doc_words)

        total = 0.0
        for term in query_terms:
            if term not in self.idf or term not in doc_freq:
                continue
            idf = self.idf[term]
            tf = doc_freq[term]
            numerator = tf * (self.k1 + 1)
            denominator = (
                tf + self.k1 * (1 - self.b + self.b * doc_len / self.avgdl)
                if self.avgdl > 0
                else tf
            )
            total += idf * numerator / denominator if denominator > 0 else 0
        return total


class VectorStore:
    """Qdrant vector storage for memories and entities"""

    ENTITY_SIMILARITY_THRESHOLD = 0.95  # mem0-style dedup threshold
    ENTITY_BOOST_WEIGHT = 0.5  # mem0-style entity boost weight

    def __init__(
        self,
        host: str,
        port: int,
        embedding_dim: int = 1536,
        collection_name: str = "memories",
        entity_collection_name: str = "entities"
    ):
        self.client = QdrantClient(host=host, port=port)
        self.embedding_dim = embedding_dim
        self.collection_name = collection_name
        self.entity_collection_name = entity_collection_name
        self.bm25 = BM25()
        self._bm25_fitted = False
        self._bm25_corpus: List[str] = []  # accumulated lemmatised texts
        self._ensure_collection()
        self._ensure_entity_collection()
        # Warm BM25 index from existing memories
        self._warmup_bm25()

    def _ensure_collection(self):
        """Create memory collection if not exists"""
        try:
            self.client.get_collection(self.collection_name)
        except (UnexpectedResponse, Exception):
            self.client.create_collection(
                collection_name=self.collection_name,
                vectors_config={
                    "": models.VectorParams(
                        size=self.embedding_dim,
                        distance=models.Distance.COSINE
                    )
                },
                sparse_vectors_config={
                    "text": models.SparseVectorParams(
                        index=models.SparseIndexParams(on_disk=False)
                    )
                }
            )
            logger.info(f"Created collection {self.collection_name}")

    def _warmup_bm25(self):
        """Fit BM25 on existing memories at startup (idempotent)."""
        try:
            corpus: List[str] = []
            offset = None
            while True:
                points, offset = self.client.scroll(
                    collection_name=self.collection_name,
                    limit=256,
                    offset=offset,
                    with_payload=True,
                    with_vectors=False,
                )
                for p in points:
                    lem = (p.payload or {}).get("text_lemmatized", "")
                    if lem:
                        corpus.append(lem)
                if offset is None:
                    break
            if corpus:
                self._bm25_corpus = corpus
                self.bm25.fit(corpus)
                self._bm25_fitted = True
                logger.info("BM25 warmup: fitted on %d documents", len(corpus))
            else:
                logger.info("BM25 warmup: no existing documents, will fit on first add")
        except Exception as e:
            logger.warning("BM25 warmup failed (non-fatal): %s", e)

    def _incremental_bm25_refit(self, new_lemmatized: str):
        """Add a document to the BM25 corpus and re-fit.

        Re-fitting is O(N) but the corpus is small for personal memory
        (typically a few thousand docs). For larger scale, consider batching.
        """
        if new_lemmatized:
            self._bm25_corpus.append(new_lemmatized)
        if self._bm25_corpus:
            self.bm25.fit(self._bm25_corpus)
            self._bm25_fitted = True

    def _ensure_entity_collection(self):
        """Create entity collection if not exists (mem0 style: {collection}_entities)"""
        try:
            self.client.get_collection(self.entity_collection_name)
        except (UnexpectedResponse, Exception):
            self.client.create_collection(
                collection_name=self.entity_collection_name,
                vectors_config={
                    "": models.VectorParams(
                        size=self.embedding_dim,
                        distance=models.Distance.COSINE
                    )
                }
            )
            logger.info(f"Created entity collection {self.entity_collection_name}")

    # =========================================================================
    # Memory Collection Operations
    # =========================================================================

    def add(
        self,
        memory_id: str,
        text: str,
        vector: List[float],
        user_id: str,
        metadata: Dict[str, Any]
    ) -> bool:
        """Add a memory vector with metadata (sets valid_from = now, valid_until = None)"""
        self._ensure_collection()

        text_lemmatized = lemmatize_for_bm25(text)
        now_iso = datetime.now(timezone.utc).isoformat()

        payload = {
            "data": text,
            "text_lemmatized": text_lemmatized,
            "hash": metadata.get("hash", ""),
            "created_at": metadata.get("created_at", now_iso),
            "user_id": user_id,
            "entity_names": metadata.get("entity_names", []),
            "valid_from": metadata.get("valid_from", now_iso),
            "valid_until": metadata.get("valid_until", None),  # None = currently valid
        }

        for key, value in metadata.items():
            if key not in ("data", "text_lemmatized", "hash", "created_at", "user_id", "entity_names", "valid_from", "valid_until"):
                payload[key] = value

        # Get sparse vector for BM25
        if self._bm25_fitted:
            indices, values = self.bm25.get_sparse_vector(text_lemmatized)
        else:
            indices, values = [], []

        point = models.PointStruct(
            id=memory_id,
            vector={"": vector, "text": models.SparseVector(indices=indices, values=values)} if indices and values else {"": vector},
            payload=payload
        )

        self.client.upsert(
            collection_name=self.collection_name,
            points=[point]
        )
        # Incrementally update BM25 index
        self._incremental_bm25_refit(text_lemmatized)
        logger.debug(f"Added memory {memory_id}")
        return True

    def update(
        self,
        memory_id: str,
        text: str,
        vector: List[float],
        metadata: Optional[Dict[str, Any]] = None
    ) -> bool:
        """Update a memory vector"""
        if metadata is None:
            metadata = {}

        text_lemmatized = lemmatize_for_bm25(text)

        payload = {
            "data": text,
            "text_lemmatized": text_lemmatized,
            "hash": metadata.get("hash", ""),
            "created_at": metadata.get("created_at", ""),
            "user_id": metadata.get("user_id", ""),
            "entity_names": metadata.get("entity_names", []),
        }

        for key, value in metadata.items():
            if key not in ("data", "text_lemmatized", "hash", "created_at", "user_id", "entity_names"):
                payload[key] = value

        if self._bm25_fitted:
            indices, values = self.bm25.get_sparse_vector(text_lemmatized)
        else:
            indices, values = [], []

        point = models.PointStruct(
            id=memory_id,
            vector={"": vector, "text": models.SparseVector(indices=indices, values=values)} if indices and values else {"": vector},
            payload=payload
        )

        self.client.upsert(
            collection_name=self.collection_name,
            points=[point]
        )
        # Incrementally update BM25 index
        self._incremental_bm25_refit(text_lemmatized)
        logger.debug(f"Updated memory {memory_id}")
        return True

    def delete(self, memory_id: str) -> bool:
        """Hard-delete a memory vector (permanent removal)"""
        self.client.delete(
            collection_name=self.collection_name,
            points_selector=models.PointIdsList(points=[memory_id])
        )
        logger.debug(f"Deleted memory {memory_id}")
        return True

    def expire(self, memory_id: str) -> bool:
        """
        Soft-expire a memory: set valid_until = now in Qdrant payload.
        The point remains in the collection for temporal queries
        but is excluded from default current-only searches.
        """
        try:
            now_iso = datetime.now(timezone.utc).isoformat()
            self.client.set_payload(
                collection_name=self.collection_name,
                payload={"valid_until": now_iso},
                points=models.PointIdsList(points=[memory_id]),
            )
            logger.info("EXPIRE memory %s in Qdrant (valid_until=%s)", memory_id, now_iso)
            return True
        except Exception as e:
            logger.error("Failed to expire memory %s in Qdrant: %s", memory_id, e)
            return False

    def get(self, memory_id: str) -> Optional[Dict[str, Any]]:
        """Get a memory by ID"""
        results = self.client.retrieve(
            collection_name=self.collection_name,
            ids=[memory_id]
        )
        if results:
            point = results[0]
            return {"id": point.id, "vector": point.vector, "payload": point.payload}
        return None

    def search(
        self,
        query_vector: List[float],
        user_id: str,
        top_k: int = 10,
        score_threshold: float = 0.0,
        current_only: bool = True,
    ) -> List[Dict[str, Any]]:
        """Search memories by vector similarity (default: current only)"""
        try:
            must_conditions = [
                models.FieldCondition(
                    key="user_id",
                    match=models.MatchValue(value=user_id)
                )
            ]
            if current_only:
                must_conditions.append(
                    models.IsNullCondition(
                        is_null=models.PayloadField(key="valid_until")
                    )
                )
            query_filter = models.Filter(must=must_conditions)
            results = self.client.query_points(
                collection_name=self.collection_name,
                query=query_vector,
                query_filter=query_filter,
                limit=top_k
            )
            return [{"id": r.id, "score": r.score, "payload": r.payload} for r in results.points]
        except Exception as e:
            logger.error(f"Search failed: {e}")
            return []

    def search_hybrid(
        self,
        query_text: str,
        query_vector: List[float],
        user_id: str,
        limit: int = 10,
        boost_entities: Optional[Dict[str, float]] = None,
        current_only: bool = True,
    ) -> List[Dict[str, Any]]:
        """Multi-signal hybrid search: Semantic + BM25 (sigmoid) + Entity Boost.

        Scoring pipeline with **dynamic selection**:
          1. Dense vector search → semantic candidates with cosine scores [0, 1]
          2. BM25 scoring on each candidate → raw score → sigmoid normalized [0, 1]
          3. Entity boost (pre-computed by caller, capped at ENTITY_BOOST_WEIGHT)
          4. Combined = (semantic + bm25_norm + entity_boost) / max_possible
          5. Dynamic selection: filter score > 0.1, take top 80%, cap at limit

        By default only returns currently-valid memories (valid_until IS NULL).
        Set current_only=False to include expired memories.
        """
        from core.scoring import get_bm25_params, normalize_bm25, score_and_rank

        try:
            # ── Build Qdrant filter ──
            must_conditions = [
                models.FieldCondition(
                    key="user_id",
                    match=models.MatchValue(value=user_id)
                )
            ]
            if current_only:
                must_conditions.append(
                    models.IsNullCondition(
                        is_null=models.PayloadField(key="valid_until")
                    )
                )
            query_filter = models.Filter(must=must_conditions)

            # ── Step 1: Dense-only search → semantic candidates ──
            semantic_results = self.client.query_points(
                collection_name=self.collection_name,
                query=query_vector,
                query_filter=query_filter,
                limit=limit * 3,  # over-fetch for BM25 re-ranking headroom
            )

            candidates = [
                {"id": str(r.id), "score": r.score, "payload": r.payload or {}}
                for r in semantic_results.points
            ]

            if not candidates:
                return []

            # ── Step 2: Compute BM25 scores for each candidate ──
            bm25_scores: Dict[str, float] = {}
            if self._bm25_fitted:
                query_lemmatized = lemmatize_for_bm25(query_text)
                if query_lemmatized:
                    midpoint, steepness = get_bm25_params(
                        query_text, lemmatized=query_lemmatized
                    )
                    for c in candidates:
                        doc_lem = c["payload"].get("text_lemmatized", "")
                        if doc_lem:
                            raw = self.bm25.score(query_lemmatized, doc_lem)
                            if raw > 0:
                                bm25_scores[str(c["id"])] = normalize_bm25(
                                    raw, midpoint, steepness
                                )
                    logger.debug(
                        "BM25 scored %d/%d candidates (query tokens=%d)",
                        len(bm25_scores), len(candidates),
                        len(query_lemmatized.split()),
                    )

            # ── Step 3: Multi-signal fusion via score_and_rank ──
            entity_boosts = boost_entities or {}

            ranked = score_and_rank(
                semantic_results=candidates,
                bm25_scores=bm25_scores,
                entity_boosts=entity_boosts,
                limit=limit,
            )

            return ranked

        except Exception as e:
            logger.error(f"Hybrid search failed: {e}")
            return []

    def list_by_user(self, user_id: str, limit: int = 100) -> List[Dict[str, Any]]:
        """List all memories for a user"""
        results, _ = self.client.scroll(
            collection_name=self.collection_name,
            scroll_filter=models.Filter(
                must=[
                    models.FieldCondition(
                        key="user_id",
                        match=models.MatchValue(value=user_id)
                    )
                ]
            ),
            limit=limit
        )
        return [{"id": r.id, "payload": r.payload} for r in results]

    # =========================================================================
    # Entity Collection Operations (mem0 style)
    # =========================================================================

    def add_entity(
        self,
        entity_name: str,
        entity_type: str,
        vector: List[float],
        user_id: str,
        linked_memory_ids: List[str],
        description: str = ""
    ) -> str:
        """
        Add or update an entity in the entity collection.

        If a similar entity (similarity >= threshold) already exists, merge linked_memory_ids.
        Otherwise create a new entity record.

        Returns:
            entity_id (UUID string)
        """
        import uuid
        entity_id = str(uuid.uuid4())

        # Search for existing similar entity
        existing = self.search_entity(vector, user_id, top_k=1)
        if existing and existing[0]["score"] >= self.ENTITY_SIMILARITY_THRESHOLD:
            # Merge: append new memory_ids to existing entity
            existing_entity = existing[0]
            existing_ids = existing_entity.get("payload", {}).get("linked_memory_ids", [])
            merged_ids = list(set(existing_ids + linked_memory_ids))

            # Update existing entity
            self.client.upsert(
                collection_name=self.entity_collection_name,
                points=[models.PointStruct(
                    id=existing_entity["id"],
                    vector={"": vector},
                    payload={
                        "entity_name": existing_entity.get("payload", {}).get("entity_name", entity_name),
                        "entity_type": existing_entity.get("payload", {}).get("entity_type", entity_type),
                        "linked_memory_ids": merged_ids,
                        "user_id": user_id,
                        "description": description
                    }
                )]
            )
            return existing_entity["id"]

        # Create new entity
        self.client.upsert(
            collection_name=self.entity_collection_name,
            points=[models.PointStruct(
                id=entity_id,
                vector={"": vector},
                payload={
                    "entity_name": entity_name,
                    "entity_type": entity_type,
                    "linked_memory_ids": linked_memory_ids,
                    "user_id": user_id,
                    "description": description
                }
            )]
        )
        logger.debug(f"Added entity {entity_name} ({entity_type})")
        return entity_id

    def add_entities_batch(
        self,
        entities: List[Dict[str, Any]],
        vectors: List[List[float]],
        user_id: str
    ) -> List[str]:
        """
        Batch add entities with dedup (mem0 style Phase 7).

        Args:
            entities: List of {name, type, description, linked_memory_ids}
            vectors: Corresponding embedding vectors
            user_id: User identifier

        Returns:
            List of entity IDs
        """
        import uuid

        if not entities:
            return []

        # Search for existing entities in batch
        existing_map = {}  # index -> existing entity info
        for i, (entity, vector) in enumerate(zip(entities, vectors)):
            existing = self.search_entity(vector, user_id, top_k=1)
            if existing and existing[0]["score"] >= self.ENTITY_SIMILARITY_THRESHOLD:
                existing_map[i] = existing[0]

        # Build upsert points
        points = []
        entity_ids = []

        for i, (entity, vector) in enumerate(zip(entities, vectors)):
            if i in existing_map:
                # Merge with existing entity
                existing_entity = existing_map[i]
                existing_ids = existing_entity.get("payload", {}).get("linked_memory_ids", [])
                new_ids = entity.get("linked_memory_ids", [])
                merged_ids = list(set(existing_ids + new_ids))

                points.append(models.PointStruct(
                    id=existing_entity["id"],
                    vector={"": vector},
                    payload={
                        "entity_name": existing_entity.get("payload", {}).get("entity_name", entity["name"]),
                        "entity_type": existing_entity.get("payload", {}).get("entity_type", entity["type"]),
                        "linked_memory_ids": merged_ids,
                        "user_id": user_id,
                        "description": entity.get("description", "")
                    }
                ))
                entity_ids.append(existing_entity["id"])
            else:
                # Create new entity
                eid = str(uuid.uuid4())
                points.append(models.PointStruct(
                    id=eid,
                    vector={"": vector},
                    payload={
                        "entity_name": entity["name"],
                        "entity_type": entity["type"],
                        "linked_memory_ids": entity.get("linked_memory_ids", []),
                        "user_id": user_id,
                        "description": entity.get("description", "")
                    }
                ))
                entity_ids.append(eid)

        # Batch upsert
        if points:
            self.client.upsert(
                collection_name=self.entity_collection_name,
                points=points
            )
            logger.info(f"Upserted {len(points)} entities for user {user_id}")

        return entity_ids

    def search_entity(
        self,
        query_vector: List[float],
        user_id: str,
        top_k: int = 5,
        score_threshold: float = 0.5
    ) -> List[Dict[str, Any]]:
        """Search entities by vector similarity"""
        try:
            query_filter = models.Filter(
                must=[
                    models.FieldCondition(
                        key="user_id",
                        match=models.MatchValue(value=user_id)
                    )
                ]
            )
            results = self.client.query_points(
                collection_name=self.entity_collection_name,
                query=query_vector,
                query_filter=query_filter,
                limit=top_k,
                score_threshold=score_threshold
            )
            return [{"id": r.id, "score": r.score, "payload": r.payload} for r in results.points]
        except Exception as e:
            logger.debug(f"Entity search failed: {e}")
            return []

    def get_entity_boosts(
        self,
        query_text: str,
        query_vector: List[float],
        user_id: str,
        top_k: int = 5
    ) -> Dict[str, float]:
        """
        Calculate entity boosts for search enhancement (mem0 style).

        For each matched entity, compute boost = similarity * ENTITY_BOOST_WEIGHT * memory_count_weight

        Returns:
            Dict mapping memory_id -> boost score
        """
        entity_results = self.search_entity(query_vector, user_id, top_k=top_k, score_threshold=0.5)

        memory_boosts: Dict[str, float] = {}
        for er in entity_results:
            payload = er.get("payload", {})
            similarity = er.get("score", 0.0)
            linked_ids = payload.get("linked_memory_ids", [])

            if not linked_ids:
                continue

            # Memory count weight: more linked memories = smaller per-memory boost (decay)
            memory_count_weight = 1.0 / (1.0 + len(linked_ids) * 0.1)

            per_memory_boost = similarity * self.ENTITY_BOOST_WEIGHT * memory_count_weight

            for mid in linked_ids:
                memory_boosts[mid] = memory_boosts.get(mid, 0.0) + per_memory_boost

        return memory_boosts

    def remove_memory_from_entities(self, memory_id: str, user_id: str):
        """Remove a memory_id from all entity records (for delete operations)"""
        try:
            # Find all entities linked to this memory
            results, _ = self.client.scroll(
                collection_name=self.entity_collection_name,
                scroll_filter=models.Filter(
                    must=[
                        models.FieldCondition(
                            key="user_id",
                            match=models.MatchValue(value=user_id)
                        )
                    ]
                ),
                limit=100
            )

            for point in results:
                payload = point.payload or {}
                linked_ids = payload.get("linked_memory_ids", [])
                if memory_id in linked_ids:
                    new_ids = [mid for mid in linked_ids if mid != memory_id]
                    if new_ids:
                        # Update with removed memory_id
                        self.client.upsert(
                            collection_name=self.entity_collection_name,
                            points=[models.PointStruct(
                                id=point.id,
                                vector=point.vector.get("", []) if point.vector else [],
                                payload={**payload, "linked_memory_ids": new_ids}
                            )]
                        )
                    else:
                        # No more linked memories -> delete entity
                        self.client.delete(
                            collection_name=self.entity_collection_name,
                            points_selector=models.PointIdsList(points=[point.id])
                        )
        except Exception as e:
            logger.error(f"Failed to remove memory {memory_id} from entities: {e}")

    # =========================================================================
    # Utility Operations
    # =========================================================================

    def count(self, user_id: Optional[str] = None) -> int:
        """Count memories (optionally filtered by user_id)."""
        if user_id:
            # Use count API with filter for accurate count
            result = self.client.count(
                collection_name=self.collection_name,
                count_filter=models.Filter(
                    must=[models.FieldCondition(key="user_id", match=models.MatchValue(value=user_id))]
                ),
                exact=True,
            )
            return result.count
        else:
            return self.client.get_collection(self.collection_name).points_count

    def delete_all(self) -> int:
        """Delete all vectors from both memory and entity collections"""
        deleted = 0
        for collection_name in [self.collection_name, self.entity_collection_name]:
            try:
                self.client.delete_collection(collection_name)
                deleted += 1
            except Exception as e:
                logger.warning(f"Failed to delete collection {collection_name}: {e}")

        # Reset BM25 state
        self._bm25_corpus.clear()
        self._bm25_fitted = False
        self.bm25 = BM25()

        # Recreate collections
        self._ensure_collection()
        self._ensure_entity_collection()
        return deleted
