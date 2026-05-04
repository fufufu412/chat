"""
Redis Cache Layer for Memory Service

Provides:
1. Content-hash idempotency  — prevent duplicate memory creation
2. User identity cache       — persist pronoun resolution across restarts
3. Entity embedding cache    — avoid re-embedding the same entity names
4. Generic key-value cache   — TTL-based expiration
"""
import json
import logging
from typing import Any, Dict, List, Optional

import redis

logger = logging.getLogger(__name__)

# Key prefix namespaces
_PREFIX_IDEM = "mem:idem:"        # idempotency: {user_id}:{content_hash} → memory_id
_PREFIX_USER = "mem:user:"        # user identity: {user_id} → display name
_PREFIX_ENTITY_EMB = "mem:eemb:"  # entity embedding: {entity_name_lower} → json(vector)

# Default TTLs (seconds)
TTL_IDEMPOTENCY = 86400 * 7    # 7 days — same content within a week is duplicate
TTL_USER_IDENTITY = 86400 * 30  # 30 days
TTL_ENTITY_EMBEDDING = 86400 * 7  # 7 days


class RedisStore:
    """Thin wrapper around redis-py with typed helpers for memory-service caching."""

    def __init__(
        self,
        host: str = "127.0.0.1",
        port: int = 6379,
        password: Optional[str] = None,
        db: int = 0,
        decode_responses: bool = True,
    ):
        self.client = redis.Redis(
            host=host,
            port=port,
            password=password,
            db=db,
            decode_responses=decode_responses,
            socket_connect_timeout=5,
            socket_timeout=5,
            retry_on_timeout=True,
        )
        # Verify connectivity (non-fatal)
        try:
            self.client.ping()
            logger.info("Redis connected: %s:%s db=%s", host, port, db)
        except redis.ConnectionError as e:
            logger.warning("Redis connection failed (will retry lazily): %s", e)

    # =========================================================================
    # Idempotency — content-hash dedup
    # =========================================================================

    def check_idempotency(self, user_id: str, content_hash: str) -> Optional[str]:
        """Return existing memory_id if content was already processed, else None."""
        key = f"{_PREFIX_IDEM}{user_id}:{content_hash}"
        try:
            return self.client.get(key)
        except Exception as e:
            logger.debug("Redis idempotency check failed: %s", e)
            return None

    def set_idempotency(self, user_id: str, content_hash: str, memory_id: str):
        """Mark content as processed (with TTL)."""
        key = f"{_PREFIX_IDEM}{user_id}:{content_hash}"
        try:
            self.client.setex(key, TTL_IDEMPOTENCY, memory_id)
        except Exception as e:
            logger.debug("Redis idempotency set failed: %s", e)

    # =========================================================================
    # User identity cache
    # =========================================================================

    def get_user_identity(self, user_id: str) -> Optional[str]:
        """Get cached display name for a user."""
        try:
            return self.client.get(f"{_PREFIX_USER}{user_id}")
        except Exception as e:
            logger.debug("Redis user identity get failed: %s", e)
            return None

    def set_user_identity(self, user_id: str, display_name: str):
        """Cache user display name."""
        try:
            self.client.setex(f"{_PREFIX_USER}{user_id}", TTL_USER_IDENTITY, display_name)
        except Exception as e:
            logger.debug("Redis user identity set failed: %s", e)

    # =========================================================================
    # Entity embedding cache
    # =========================================================================

    def get_entity_embedding(self, entity_name: str) -> Optional[List[float]]:
        """Get cached embedding for an entity name."""
        key = f"{_PREFIX_ENTITY_EMB}{entity_name.lower()}"
        try:
            raw = self.client.get(key)
            if raw:
                return json.loads(raw)
        except Exception as e:
            logger.debug("Redis entity embedding get failed: %s", e)
        return None

    def set_entity_embedding(self, entity_name: str, vector: List[float]):
        """Cache entity name embedding."""
        key = f"{_PREFIX_ENTITY_EMB}{entity_name.lower()}"
        try:
            self.client.setex(key, TTL_ENTITY_EMBEDDING, json.dumps(vector))
        except Exception as e:
            logger.debug("Redis entity embedding set failed: %s", e)

    def get_entity_embeddings_batch(
        self, entity_names: List[str]
    ) -> Dict[str, Optional[List[float]]]:
        """Batch get entity embeddings. Returns {name: vector_or_None}."""
        result: Dict[str, Optional[List[float]]] = {}
        if not entity_names:
            return result
        try:
            keys = [f"{_PREFIX_ENTITY_EMB}{n.lower()}" for n in entity_names]
            raw_values = self.client.mget(keys)
            for name, raw in zip(entity_names, raw_values):
                if raw:
                    result[name] = json.loads(raw)
                else:
                    result[name] = None
        except Exception as e:
            logger.debug("Redis batch entity embedding get failed: %s", e)
            for name in entity_names:
                result[name] = None
        return result

    def set_entity_embeddings_batch(
        self, embeddings: Dict[str, List[float]]
    ):
        """Batch set entity embeddings."""
        if not embeddings:
            return
        try:
            pipe = self.client.pipeline(transaction=False)
            for name, vector in embeddings.items():
                key = f"{_PREFIX_ENTITY_EMB}{name.lower()}"
                pipe.setex(key, TTL_ENTITY_EMBEDDING, json.dumps(vector))
            pipe.execute()
        except Exception as e:
            logger.debug("Redis batch entity embedding set failed: %s", e)

    # =========================================================================
    # Generic helpers
    # =========================================================================

    def flush_memory_keys(self) -> int:
        """Delete all memory-service keys (mem:idem:*, mem:user:*, mem:eemb:*).

        Uses SCAN to avoid blocking Redis with a single KEYS command.
        Returns the total number of keys deleted.
        """
        prefixes = [_PREFIX_IDEM, _PREFIX_USER, _PREFIX_ENTITY_EMB]
        total_deleted = 0
        try:
            for prefix in prefixes:
                cursor = 0
                while True:
                    cursor, keys = self.client.scan(
                        cursor=cursor, match=f"{prefix}*", count=200
                    )
                    if keys:
                        self.client.delete(*keys)
                        total_deleted += len(keys)
                    if cursor == 0:
                        break
            logger.info("Flushed %d memory-service Redis keys", total_deleted)
        except Exception as e:
            logger.warning("Redis flush_memory_keys failed: %s", e)
        return total_deleted

    def health_check(self) -> bool:
        """Check Redis connectivity."""
        try:
            return self.client.ping()
        except Exception:
            return False

    def close(self):
        """Close the Redis connection pool gracefully."""
        try:
            self.client.close()
            logger.info("Redis connection closed")
        except Exception as e:
            logger.debug("Redis close failed: %s", e)
