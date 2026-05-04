"""
Neo4j Graph Store

Handles all graph operations for memories and entities:
  ADD    — Create Memory + Entity nodes + LINKED_TO edges + Entity-Entity edges
  UPDATE — Update Memory text + rebuild entity links
  DELETE — DETACH DELETE Memory + cleanup orphaned entities

Security note: Neo4j relationship-type identifiers are sanitised before being
embedded in Cypher queries to prevent injection.  Relationship descriptions and
strengths are stored as edge properties rather than as the type identifier.
"""
import logging
import re
import time
from datetime import datetime, timezone
from functools import lru_cache
from typing import Any, Dict, List, Optional, Tuple

from neo4j import GraphDatabase

from core.types import Entity, MemoryEvent, Relationship

logger = logging.getLogger(__name__)


# ── Cypher helpers ─────────────────────────────────────────────────────────────

_SAFE_REL_RE = re.compile(r"^[A-Z][A-Z0-9_]{0,59}$")

# GraphRAG uses a single relationship type; semantics in edge properties.
RELATION_TYPE = "RELATED_TO"


# ── GraphStore ─────────────────────────────────────────────────────────────────

class GraphStore:
    """Neo4j-backed graph storage for memories and entity knowledge."""

    def __init__(self, uri: str, user: str, password: str):
        self.driver = GraphDatabase.driver(uri, auth=(user, password))
        self._ensure_constraints()
        
        # Path query cache: (source, target, max_hops, user_id) -> paths
        self._path_cache: Dict[str, list] = {}
        self._cache_ttl = 300  # 5 minutes TTL
        self._cache_timestamps: Dict[str, float] = {}
        logger.info("GraphStore initialized with path caching")

    def close(self):
        self.driver.close()
    
    def _get_cache_key(self, source_entity: str, user_id: str, max_hops: int, target_entity: Optional[str] = None) -> str:
        """Generate cache key for path query."""
        return f"{source_entity}:{user_id}:{max_hops}:{target_entity or 'ALL'}"
    
    def _get_cached_paths(self, cache_key: str) -> Optional[list]:
        """Get cached paths if not expired."""
        if cache_key in self._path_cache:
            timestamp = self._cache_timestamps.get(cache_key, 0)
            if time.time() - timestamp < self._cache_ttl:
                logger.debug(f"Cache hit for {cache_key}")
                return self._path_cache[cache_key]
            else:
                # Expired, remove from cache
                logger.debug(f"Cache expired for {cache_key}")
                del self._path_cache[cache_key]
                del self._cache_timestamps[cache_key]
        return None
    
    def _cache_paths(self, cache_key: str, paths: list):
        """Cache paths with timestamp."""
        self._path_cache[cache_key] = paths
        self._cache_timestamps[cache_key] = time.time()
        logger.debug(f"Cached {len(paths)} paths for {cache_key}")
    
    def clear_cache(self):
        """Clear all cached paths."""
        self._path_cache.clear()
        self._cache_timestamps.clear()
        logger.info("Path cache cleared")

    def _ensure_constraints(self):
        """Create constraints and indexes (idempotent)."""
        statements = [
            "CREATE CONSTRAINT memory_id_constraint IF NOT EXISTS FOR (m:Memory) REQUIRE m.id IS UNIQUE",
            "CREATE INDEX memory_user_id IF NOT EXISTS FOR (m:Memory) ON (m.user_id)",
            "CREATE INDEX entity_name IF NOT EXISTS FOR (e:Entity) ON (e.name)",
            # Unique constraint on Entity name+type (prevent duplicate entity nodes)
            "CREATE CONSTRAINT entity_name_type_unique IF NOT EXISTS FOR (e:Entity) REQUIRE (e.name, e.type) IS UNIQUE",
            # Composite index for faster path queries
            "CREATE INDEX entity_name_type IF NOT EXISTS FOR (e:Entity) ON (e.name, e.type)",
        ]
        with self.driver.session() as session:
            for stmt in statements:
                try:
                    session.run(stmt)
                    logger.debug("Schema statement OK: %s", stmt[:60])
                except Exception as e:
                    if "already" in str(e).lower():
                        logger.debug("Already exists: %s", stmt[:40])
                    else:
                        logger.warning("Schema statement failed: %s → %s", stmt[:40], e)

    # =========================================================================
    # ADD
    # =========================================================================

    def add_memory(
        self,
        memory_id: str,
        user_id: str,
        text: str,
        entities: List[Entity],
        relationships: List[Relationship],
        metadata: Dict[str, Any],
    ) -> str:
        """
        Create a Memory node, its linked Entity nodes, and Entity→Entity edges.

        Entity descriptions are stored as node properties.
        Relationship descriptions and strengths are stored as edge properties.
        
        If metadata contains 'valid_from', it will be used instead of current time.
        """
        # Use provided valid_from or default to current time
        valid_from = metadata.get("valid_from")
        if valid_from:
            # Convert ISO string to Neo4j datetime format
            # Neo4j accepts ISO 8601 format directly
            valid_from_cypher = f"datetime('{valid_from}')"
        else:
            valid_from_cypher = "datetime()"
        
        with self.driver.session() as session:
            # ── Create Memory node + LINKED_TO edges to entities ─────────────
            session.run(
                f"""
                CREATE (m:Memory {{
                    id:           $memory_id,
                    user_id:      $user_id,
                    text:         $text,
                    created_at:   datetime(),
                    updated_at:   datetime(),
                    valid_from:   {valid_from_cypher},
                    hash:         $hash,
                    entity_names: $entity_names
                }})
                WITH m
                UNWIND $entities AS ent
                MERGE (e:Entity {{name: ent.name, type: ent.type}})
                ON CREATE SET e.description = ent.description,
                              e.created_at  = datetime()
                ON MATCH  SET e.description = CASE
                                WHEN ent.description <> '' THEN ent.description
                                ELSE e.description
                              END
                CREATE (m)-[:LINKED_TO {{linked_at: datetime()}}]->(e)
                """,
                memory_id=memory_id,
                user_id=user_id,
                text=text,
                hash=metadata.get("hash", ""),
                entity_names=metadata.get("entity_names", []),
                entities=[
                    {"name": e.name, "type": e.type, "description": e.description or ""}
                    for e in entities
                ],
            )

            # ── Create Entity→Entity edges (with temporal tracking) ──────────
            for rel in relationships:
                session.run(
                    f"""
                    MATCH (e1:Entity {{name: $from_name}})
                    MATCH (e2:Entity {{name: $to_name}})
                    MERGE (e1)-[r:{RELATION_TYPE}]->(e2)
                    ON CREATE SET r.description = $description,
                                  r.strength    = $strength,
                                  r.created_at  = datetime(),
                                  r.valid_from  = datetime(),
                                  r.source_memory = $memory_id
                    ON MATCH  SET r.description = $description,
                                  r.strength    = $strength,
                                  r.source_memory = $memory_id
                    """,
                    from_name=rel.from_entity,
                    to_name=rel.to_entity,
                    description=rel.description or "",
                    strength=rel.strength,
                    memory_id=memory_id,
                )

        logger.info(
            "ADD memory %s | %d entities | %d relationships",
            memory_id, len(entities), len(relationships),
        )
        return memory_id

    # =========================================================================
    # UPDATE
    # =========================================================================

    def update_memory(
        self,
        memory_id: str,
        new_text: str,
        entities: List[Entity],
        relationships: List[Relationship],
        metadata: Optional[Dict[str, Any]] = None,
    ) -> bool:
        """
        Update Memory text, remove old entity links, and create new ones.
        """
        metadata = metadata or {}
        with self.driver.session() as session:
            # Update Memory node
            result = session.run(
                """
                MATCH (m:Memory {id: $memory_id})
                SET m.text         = $new_text,
                    m.updated_at   = datetime(),
                    m.hash         = $hash,
                    m.entity_names = $entity_names
                RETURN m.id AS id
                """,
                memory_id=memory_id,
                new_text=new_text,
                hash=metadata.get("hash", ""),
                entity_names=metadata.get("entity_names", []),
            )
            if result.single() is None:
                logger.warning("UPDATE: memory %s not found", memory_id)
                return False

            # Remove old LINKED_TO edges
            session.run(
                "MATCH (m:Memory {id: $mid})-[r:LINKED_TO]->(:Entity) DELETE r",
                mid=memory_id,
            )

            # Create new entity nodes + LINKED_TO edges
            if entities:
                session.run(
                    """
                    UNWIND $entities AS ent
                    MATCH (m:Memory {id: $mid})
                    MERGE (e:Entity {name: ent.name, type: ent.type})
                    ON CREATE SET e.description = ent.description,
                                  e.created_at  = datetime()
                    ON MATCH  SET e.description = CASE
                                    WHEN ent.description <> '' THEN ent.description
                                    ELSE e.description
                                  END
                    CREATE (m)-[:LINKED_TO {linked_at: datetime()}]->(e)
                    """,
                    mid=memory_id,
                    entities=[
                        {"name": e.name, "type": e.type, "description": e.description or ""}
                        for e in entities
                    ],
                )

            # Rebuild Entity→Entity edges
            for rel in relationships:
                # Create/update edge (idempotent)
                session.run(
                    f"""
                    MATCH (e1:Entity {{name: $from_name}})
                    MATCH (e2:Entity {{name: $to_name}})
                    MERGE (e1)-[r:{RELATION_TYPE}]->(e2)
                    ON CREATE SET r.description = $description,
                                  r.strength    = $strength,
                                  r.created_at  = datetime(),
                                  r.valid_from  = datetime(),
                                  r.source_memory = $memory_id
                    ON MATCH  SET r.description = $description,
                                  r.strength    = $strength,
                                  r.source_memory = $memory_id
                    """,
                    from_name=rel.from_entity,
                    to_name=rel.to_entity,
                    description=rel.description or "",
                    strength=rel.strength,
                    memory_id=memory_id,
                )

        logger.info("UPDATE memory %s", memory_id)
        return True

    # =========================================================================
    # DELETE
    # =========================================================================

    def delete_memory(self, memory_id: str) -> bool:
        """
        Delete a Memory node and clean up now-orphaned Entity nodes.
        """
        with self.driver.session() as session:
            # Collect linked entities before deletion
            result = session.run(
                """
                MATCH (m:Memory {id: $mid})-[:LINKED_TO]->(e:Entity)
                RETURN e.name AS name, e.type AS type
                """,
                mid=memory_id,
            )
            linked = [(r["name"], r["type"]) for r in result]

            # Delete Memory (DETACH removes all edges from/to it)
            session.run(
                "MATCH (m:Memory {id: $mid}) DETACH DELETE m",
                mid=memory_id,
            )

            # Clean up orphaned entities (no remaining LINKED_TO edges)
            for name, etype in linked:
                session.run(
                    """
                    MATCH (e:Entity {name: $name, type: $type})
                    WHERE NOT ()-[:LINKED_TO]->(e)
                    DETACH DELETE e
                    """,
                    name=name,
                    type=etype,
                )

        logger.info("DELETE memory %s", memory_id)
        return True

    def delete_memories_by_user(self, user_id: str) -> int:
        with self.driver.session() as session:
            result = session.run(
                "MATCH (m:Memory {user_id: $uid}) DETACH DELETE m RETURN count(m) AS n",
                uid=user_id,
            )
            count = result.single()["n"]
            logger.info("Deleted %d memories for user %s", count, user_id)
            return count

    def expire_memory(self, memory_id: str) -> bool:
        """
        Soft-expire a Memory: set valid_until = now.
        The Memory node stays in the graph for temporal queries but is
        no longer considered "current".
        Also expires RELATED_TO edges that were *only* linked through this memory.
        """
        with self.driver.session() as session:
            result = session.run(
                """
                MATCH (m:Memory {id: $mid})
                WHERE m.valid_until IS NULL
                SET m.valid_until = datetime(),
                    m.updated_at  = datetime()
                RETURN m.id AS id
                """,
                mid=memory_id,
            )
            record = result.single()
            if not record:
                logger.warning("expire_memory: %s not found or already expired", memory_id)
                return False

            # Expire RELATED_TO edges that *only* belong to this memory
            # (i.e. no other current Memory links to the same pair of entities)
            session.run(
                f"""
                MATCH (m:Memory {{id: $mid}})-[:LINKED_TO]->(e1:Entity)
                MATCH (e1)-[r:{RELATION_TYPE}]->(e2:Entity)
                WHERE r.valid_until IS NULL
                AND NOT EXISTS {{
                    MATCH (m2:Memory)-[:LINKED_TO]->(e1)
                    WHERE m2.id <> $mid AND m2.valid_until IS NULL
                }}
                SET r.valid_until = datetime()
                """,
                mid=memory_id,
            )

        logger.info("EXPIRE memory %s (soft-delete)", memory_id)
        return True

    # =========================================================================
    # QUERIES
    # =========================================================================

    def get_memory(self, memory_id: str) -> Optional[Dict[str, Any]]:
        """Retrieve a Memory with its linked Entities (including temporal fields)."""
        with self.driver.session() as session:
            result = session.run(
                """
                MATCH (m:Memory {id: $mid})
                OPTIONAL MATCH (m)-[:LINKED_TO]->(e:Entity)
                WITH m, collect({name: e.name, type: e.type, description: e.description}) AS entities
                RETURN m.id          AS id,
                       m.text        AS text,
                       m.user_id     AS user_id,
                       m.created_at  AS created_at,
                       m.updated_at  AS updated_at,
                       m.valid_from  AS valid_from,
                       m.valid_until AS valid_until,
                       m.hash        AS hash,
                       m.entity_names AS entity_names,
                       entities
                """,
                mid=memory_id,
            )
            record = result.single()
            if not record:
                return None
            d = dict(record)
            # Convert Neo4j datetime to ISO strings for JSON serialization
            for key in ("created_at", "updated_at", "valid_from", "valid_until"):
                if d.get(key) is not None:
                    d[key] = str(d[key])
            return d

    def get_entities_for_memory(self, memory_id: str) -> List[Entity]:
        with self.driver.session() as session:
            result = session.run(
                """
                MATCH (m:Memory {id: $mid})-[:LINKED_TO]->(e:Entity)
                RETURN e.name AS name, e.type AS type, e.description AS description
                """,
                mid=memory_id,
            )
            return [
                Entity(
                    name=r["name"],
                    type=r["type"],
                    description=r["description"] or "",
                )
                for r in result
            ]

    def get_relationships_for_memory(self, memory_id: str) -> List[Dict[str, Any]]:
        """Return all Entity→Entity relationships linked to a specific Memory."""
        with self.driver.session() as session:
            result = session.run(
                f"""
                MATCH (m:Memory {{id: $mid}})-[:LINKED_TO]->(e1:Entity)
                MATCH (e1)-[r:{RELATION_TYPE}]->(e2:Entity)
                RETURN e1.name AS from_entity, e2.name AS to_entity,
                       type(r) AS relation_type,
                       r.description AS description,
                       r.strength AS strength
                """,
                mid=memory_id,
            )
            return [dict(r) for r in result]

    def search_by_entity(
        self,
        entity_name: str,
        user_id: str,
        entity_type: Optional[str] = None,
    ) -> List[Dict[str, Any]]:
        """Find memories linked to a specific entity."""
        with self.driver.session() as session:
            if entity_type:
                result = session.run(
                    """
                    MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->
                          (e:Entity {name: $name, type: $type})
                    RETURN m.id AS id, m.text AS text, m.created_at AS created_at,
                           e.name AS entity_name, e.type AS entity_type
                    """,
                    uid=user_id, name=entity_name, type=entity_type,
                )
            else:
                result = session.run(
                    """
                    MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->
                          (e:Entity {name: $name})
                    RETURN m.id AS id, m.text AS text, m.created_at AS created_at,
                           e.name AS entity_name, e.type AS entity_type
                    """,
                    uid=user_id, name=entity_name,
                )
            return [dict(r) for r in result]

    def search_by_relationship(
        self,
        entity1: str,
        entity2: str,
        user_id: str,
    ) -> List[Dict[str, Any]]:
        """Find memories that contributed to a specific entity-entity edge."""
        with self.driver.session() as session:
            result = session.run(
                f"""
                MATCH (m:Memory {{user_id: $uid}})-[:LINKED_TO]->(e1:Entity {{name: $e1}})
                MATCH (e1)-[r:{RELATION_TYPE}]->(e2:Entity {{name: $e2}})
                RETURN m.id AS id, m.text AS text,
                       e1.name AS from_entity, type(r) AS relation,
                       e2.name AS to_entity,
                       r.description AS rel_description, r.strength AS rel_strength
                """,
                uid=user_id, e1=entity1, e2=entity2,
            )
            return [dict(r) for r in result]

    def get_user_stats(self, user_id: str) -> Dict[str, int]:
        with self.driver.session() as session:
            result = session.run(
                """
                MATCH (m:Memory {user_id: $uid})
                OPTIONAL MATCH (m)-[:LINKED_TO]->(e:Entity)
                RETURN count(DISTINCT m) AS memory_count,
                       count(DISTINCT e) AS entity_count
                """,
                uid=user_id,
            )
            record = result.single()
            return dict(record) if record else {"memory_count": 0, "entity_count": 0}

    def get_graph_data(self, user_id: str, limit: int = 100) -> Dict[str, Any]:
        """
        Return all nodes and edges for a user's knowledge graph
        (for visualisation in the React frontend).
        """
        nodes: List[Dict[str, Any]] = []
        edges: List[Dict[str, Any]] = []
        node_ids: set = set()

        with self.driver.session() as session:
            # Memory → Entity edges
            result = session.run(
                """
                MATCH (m:Memory {user_id: $uid})
                OPTIONAL MATCH (m)-[r:LINKED_TO]->(e:Entity)
                RETURN m.id AS memory_id, m.text AS memory_text,
                       m.created_at AS memory_created,
                       e.name AS entity_name, e.type AS entity_type,
                       e.description AS entity_description,
                       e.created_at AS entity_created
                LIMIT $limit
                """,
                uid=user_id, limit=limit,
            )

            for rec in result:
                mid = rec.get("memory_id")
                mtext = rec.get("memory_text") or ""
                if mid and mid not in node_ids:
                    node_ids.add(mid)
                    nodes.append({
                        "id": mid,
                        "label": (mtext[:30] + "…") if len(mtext) > 30 else mtext,
                        "type": "memory",
                        "data": {
                            "text": mtext,
                            "created_at": str(rec.get("memory_created", "")),
                        },
                    })

                ename = rec.get("entity_name")
                if ename:
                    eid = f"entity_{ename}"
                    if eid not in node_ids:
                        node_ids.add(eid)
                        nodes.append({
                            "id": eid,
                            "label": ename,
                            "type": rec.get("entity_type", "entity"),
                            "data": {
                                "name": ename,
                                "entity_type": rec.get("entity_type", "unknown"),
                                "description": rec.get("entity_description") or "",
                                "created_at": str(rec.get("entity_created", "")),
                            },
                        })

                    if mid:
                        edges.append({
                            "id": f"edge_{mid}_{ename}",
                            "source": mid,
                            "target": eid,
                            "label": "LINKED_TO",
                            "type": "linked_to",
                        })

            # Entity → Entity edges (with description and strength)
            ent_result = session.run(
                """
                MATCH (e1:Entity)-[r]->(e2:Entity)
                WHERE NOT type(r) = 'LINKED_TO'
                AND EXISTS {
                    MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->(e1)
                }
                RETURN DISTINCT e1.name AS from_entity, e2.name AS to_entity,
                       type(r) AS rel_type,
                       r.description AS rel_description,
                       r.strength    AS rel_strength
                """,
                uid=user_id,
            )
            for rec in ent_result:
                fn = rec.get("from_entity")
                tn = rec.get("to_entity")
                rt = rec.get("rel_type", "RELATED_TO")
                if fn and tn:
                    edges.append({
                        "id": f"edge_{fn}_{tn}_{rt}",
                        "source": f"entity_{fn}",
                        "target": f"entity_{tn}",
                        "label": rt,
                        "type": rt.lower(),
                        "data": {
                            "description": rec.get("rel_description") or "",
                            "strength": rec.get("rel_strength") or 1.0,
                        },
                    })

        return {"nodes": nodes, "edges": edges}

    def get_all_users(self) -> List[Dict[str, Any]]:
        """Return all users with aggregate memory and entity counts."""
        with self.driver.session() as session:
            result = session.run(
                """
                MATCH (m:Memory)
                OPTIONAL MATCH (m)-[:LINKED_TO]->(e:Entity)
                WITH m.user_id AS user_id,
                     count(DISTINCT m) AS memory_count,
                     count(DISTINCT e) AS entity_count,
                     collect(DISTINCT CASE WHEN e.type = 'person' THEN e.name END) AS persons
                RETURN user_id, memory_count, entity_count,
                       [p IN persons WHERE p IS NOT NULL] AS person_names
                ORDER BY memory_count DESC
                """
            )
            return [dict(r) for r in result]

    def delete_all(self) -> Dict[str, int]:
        """Delete ALL memories and entities from the graph."""
        with self.driver.session() as session:
            m_result = session.run(
                "MATCH (m:Memory) DETACH DELETE m RETURN count(m) AS n"
            )
            deleted_memories = m_result.single()["n"]

            e_result = session.run(
                "MATCH (e:Entity) DETACH DELETE e RETURN count(e) AS n"
            )
            deleted_entities = e_result.single()["n"]

        logger.info(
            "delete_all: %d memories, %d entities", deleted_memories, deleted_entities
        )
        return {"deleted_memories": deleted_memories, "deleted_entities": deleted_entities}

    # =========================================================================
    # Entity Resolution — merge duplicate entities
    # =========================================================================

    def merge_entities(
        self,
        source_name: str,
        target_name: str,
    ) -> bool:
        """
        Merge entity `source_name` INTO `target_name`.

        - Redirect all LINKED_TO edges from source to target
        - Redirect all RELATED_TO edges from/to source to target
        - Delete source entity node
        - Preserves target's description (richer node wins)

        Returns True if merge was performed.
        """
        try:
            with self.driver.session() as session:
                # 1. Redirect LINKED_TO: Memory→source  →  Memory→target
                session.run(
                    """
                    MATCH (m:Memory)-[old:LINKED_TO]->(src:Entity {name: $src_name})
                    MATCH (tgt:Entity {name: $tgt_name})
                    WHERE NOT (m)-[:LINKED_TO]->(tgt)
                    CREATE (m)-[:LINKED_TO {linked_at: datetime()}]->(tgt)
                    DELETE old
                    """,
                    src_name=source_name,
                    tgt_name=target_name,
                )
                # Delete any remaining duplicate LINKED_TO (if already existed)
                session.run(
                    """
                    MATCH (:Memory)-[old:LINKED_TO]->(src:Entity {name: $src_name})
                    DELETE old
                    """,
                    src_name=source_name,
                )

                # 2. Redirect outgoing RELATED_TO: source→X  →  target→X
                session.run(
                    f"""
                    MATCH (src:Entity {{name: $src_name}})-[old:{RELATION_TYPE}]->(other:Entity)
                    MATCH (tgt:Entity {{name: $tgt_name}})
                    WHERE other.name <> $tgt_name
                    MERGE (tgt)-[r:{RELATION_TYPE}]->(other)
                    ON CREATE SET r.description = old.description,
                                  r.strength = old.strength,
                                  r.created_at = datetime()
                    DELETE old
                    """,
                    src_name=source_name,
                    tgt_name=target_name,
                )

                # 3. Redirect incoming RELATED_TO: X→source  →  X→target
                session.run(
                    f"""
                    MATCH (other:Entity)-[old:{RELATION_TYPE}]->(src:Entity {{name: $src_name}})
                    MATCH (tgt:Entity {{name: $tgt_name}})
                    WHERE other.name <> $tgt_name
                    MERGE (other)-[r:{RELATION_TYPE}]->(tgt)
                    ON CREATE SET r.description = old.description,
                                  r.strength = old.strength,
                                  r.created_at = datetime()
                    DELETE old
                    """,
                    src_name=source_name,
                    tgt_name=target_name,
                )

                # 4. Delete source entity node (now fully disconnected)
                session.run(
                    "MATCH (src:Entity {name: $src_name}) DETACH DELETE src",
                    src_name=source_name,
                )

                # 5. Update entity_names arrays on affected Memory nodes
                session.run(
                    """
                    MATCH (m:Memory)
                    WHERE $src_name IN m.entity_names
                    SET m.entity_names = [x IN m.entity_names WHERE x <> $src_name] + 
                        CASE WHEN $tgt_name IN m.entity_names THEN [] ELSE [$tgt_name] END
                    """,
                    src_name=source_name,
                    tgt_name=target_name,
                )

            logger.info(
                "MERGE entity '%s' → '%s'", source_name, target_name
            )
            return True
        except Exception as e:
            logger.error(
                "Entity merge failed '%s' → '%s': %s",
                source_name, target_name, e,
            )
            return False

    # =========================================================================
    # Maintenance
    # =========================================================================

    def cleanup_orphaned_entities(self) -> int:
        """Remove Entity nodes that are no longer linked to any Memory."""
        with self.driver.session() as session:
            result = session.run(
                """
                MATCH (e:Entity)
                WHERE NOT ()-[:LINKED_TO]->(e)
                DETACH DELETE e
                RETURN count(e) AS n
                """
            )
            count = result.single()["n"]
            logger.info("Cleaned up %d orphaned entities", count)
            return count

    # =========================================================================
    # Temporal queries
    # =========================================================================

    def get_memory_history(
        self,
        user_id: str,
        limit: int = 50,
        include_current: bool = True,
        include_expired: bool = True,
    ) -> List[Dict[str, Any]]:
        """
        Return temporal timeline of all memories for a user.
        Ordered by valid_from descending (newest first).
        """
        clauses = ["MATCH (m:Memory {user_id: $uid})"]
        if include_current and not include_expired:
            clauses.append("WHERE m.valid_until IS NULL")
        elif include_expired and not include_current:
            clauses.append("WHERE m.valid_until IS NOT NULL")
        # else: both → no WHERE

        cypher = "\n".join(clauses) + """
            RETURN m.id          AS id,
                   m.text        AS text,
                   m.user_id     AS user_id,
                   m.created_at  AS created_at,
                   m.valid_from  AS valid_from,
                   m.valid_until AS valid_until
            ORDER BY m.valid_from DESC
            LIMIT $limit
        """

        with self.driver.session() as session:
            result = session.run(cypher, uid=user_id, limit=limit)
            rows = []
            for r in result:
                d = dict(r)
                for key in ("created_at", "valid_from", "valid_until"):
                    if d.get(key) is not None:
                        d[key] = str(d[key])
                rows.append(d)
            return rows

    def get_memories_as_of(
        self,
        user_id: str,
        as_of_iso: str,
        limit: int = 50,
    ) -> List[Dict[str, Any]]:
        """
        Point-in-time query: return memories that were valid at a specific datetime.
        A memory is valid at time T if  valid_from <= T  AND  (valid_until IS NULL OR valid_until > T).
        """
        cypher = """
            MATCH (m:Memory {user_id: $uid})
            WHERE m.valid_from <= datetime($as_of)
              AND (m.valid_until IS NULL OR m.valid_until > datetime($as_of))
            RETURN m.id          AS id,
                   m.text        AS text,
                   m.valid_from  AS valid_from,
                   m.valid_until AS valid_until
            ORDER BY m.valid_from DESC
            LIMIT $limit
        """
        with self.driver.session() as session:
            result = session.run(cypher, uid=user_id, as_of=as_of_iso, limit=limit)
            rows = []
            for r in result:
                d = dict(r)
                for key in ("valid_from", "valid_until"):
                    if d.get(key) is not None:
                        d[key] = str(d[key])
                rows.append(d)
            return rows

    def get_entity_timeline(
        self,
        entity_name: str,
        user_id: str,
    ) -> List[Dict[str, Any]]:
        """
        Return temporal history of all facts about a specific entity.
        Shows how knowledge about this entity evolved over time.
        """
        cypher = """
            MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->(e:Entity {name: $ename})
            RETURN m.id          AS memory_id,
                   m.text        AS text,
                   m.valid_from  AS valid_from,
                   m.valid_until AS valid_until,
                   CASE WHEN m.valid_until IS NULL THEN true ELSE false END AS is_current
            ORDER BY m.valid_from ASC
        """
        with self.driver.session() as session:
            result = session.run(cypher, uid=user_id, ename=entity_name)
            rows = []
            for r in result:
                d = dict(r)
                for key in ("valid_from", "valid_until"):
                    if d.get(key) is not None:
                        d[key] = str(d[key])
                rows.append(d)
            return rows

    # =========================================================================
    # Multi-hop Queries
    # =========================================================================

    def get_multi_hop_paths(
        self,
        source_entity: str,
        user_id: str,
        max_hops: int = 2,
        target_entity: Optional[str] = None,
    ) -> List[Dict[str, Any]]:
        """
        Find multi-hop paths between entities in the knowledge graph.
        
        Optimizations:
        1. Use BFS instead of variable-length pattern matching
        2. Batch query supporting memories in single Cypher call
        3. Add relationship strength filtering
        4. Cache frequently accessed paths (5 min TTL)

        Args:
            source_entity: Starting entity name
            user_id: User ID to filter by
            max_hops: Maximum number of hops (default 2 for "friend of friend")
            target_entity: Optional target entity (if None, returns all reachable entities)

        Returns:
            List of paths, each containing:
            - entities: List of entity names in the path
            - relationships: List of relationship descriptions
            - length: Number of hops
            - memories: List of memory IDs that support this path
        """
        # Validate input
        if not source_entity:
            return []
        
        # Limit max_hops to prevent path explosion
        max_hops = min(max_hops, 3)
        
        # Check cache first
        cache_key = self._get_cache_key(source_entity, user_id, max_hops, target_entity)
        cached_paths = self._get_cached_paths(cache_key)
        if cached_paths is not None:
            return cached_paths
        
        # Execute query based on whether target is specified
        if target_entity:
            # Optimized: Find specific path between source and target
            # Use separate queries for each hop level (more reliable than OPTIONAL MATCH)
            
            with self.driver.session() as session:
                # Try 1-hop first
                cypher_1hop = f"""
                    MATCH (start:Entity {{name: $source}})-[r1:RELATED_TO]->(end:Entity {{name: $target}})
                    WHERE r1.valid_until IS NULL
                    AND EXISTS {{
                        MATCH (m:Memory {{user_id: $uid}})-[:LINKED_TO]->(start)
                    }}
                    RETURN 
                        [start.name, end.name] AS entities,
                        [r1.description] AS descriptions,
                        1 AS hop_count
                    LIMIT 5
                """
                
                result = session.run(cypher_1hop, source=source_entity, target=target_entity, uid=user_id)
                paths_1hop = []
                for r in result:
                    paths_1hop.append({
                        "entities": r["entities"],
                        "relationships": r["descriptions"],
                        "length": r["hop_count"],
                    })
                
                # If found 1-hop, return it
                if paths_1hop:
                    # Batch query memories for 1-hop paths
                    for path in paths_1hop:
                        try:
                            memories = self._batch_query_path_memories(path["entities"], user_id)
                            path["memories"] = memories
                        except Exception as e:
                            logger.warning(f"Failed to query path memories: {e}")
                            path["memories"] = []
                    return paths_1hop
                
                # Try 2-hop if no 1-hop found
                if max_hops >= 2:
                    cypher_2hop = f"""
                        MATCH (start:Entity {{name: $source}})-[r1:RELATED_TO]->(mid:Entity)-[r2:RELATED_TO]->(end:Entity {{name: $target}})
                        WHERE r1.valid_until IS NULL AND r2.valid_until IS NULL
                        AND mid <> start AND mid <> end
                        AND EXISTS {{
                            MATCH (m:Memory {{user_id: $uid}})-[:LINKED_TO]->(start)
                        }}
                        RETURN 
                            [start.name, mid.name, end.name] AS entities,
                            [r1.description, r2.description] AS descriptions,
                            2 AS hop_count
                        LIMIT 10
                    """
                    
                    result = session.run(cypher_2hop, source=source_entity, target=target_entity, uid=user_id)
                    paths_2hop = []
                    for r in result:
                        path = {
                            "entities": r["entities"],
                            "relationships": r["descriptions"],
                            "length": r["hop_count"],
                        }
                        try:
                            memories = self._batch_query_path_memories(path["entities"], user_id)
                            path["memories"] = memories
                        except Exception as e:
                            logger.warning(f"Failed to query path memories: {e}")
                            path["memories"] = []
                        paths_2hop.append(path)
                    
                    if paths_2hop:
                        return paths_2hop
                
                # Try 3-hop if no 1-hop or 2-hop found
                if max_hops >= 3:
                    cypher_3hop = f"""
                        MATCH (start:Entity {{name: $source}})-[r1:RELATED_TO]->(mid1:Entity)-[r2:RELATED_TO]->(mid2:Entity)-[r3:RELATED_TO]->(end:Entity {{name: $target}})
                        WHERE r1.valid_until IS NULL AND r2.valid_until IS NULL AND r3.valid_until IS NULL
                        AND mid1 <> start AND mid1 <> end
                        AND mid2 <> start AND mid2 <> end AND mid2 <> mid1
                        AND EXISTS {{
                            MATCH (m:Memory {{user_id: $uid}})-[:LINKED_TO]->(start)
                        }}
                        RETURN 
                            [start.name, mid1.name, mid2.name, end.name] AS entities,
                            [r1.description, r2.description, r3.description] AS descriptions,
                            3 AS hop_count
                        LIMIT 10
                    """
                    
                    result = session.run(cypher_3hop, source=source_entity, target=target_entity, uid=user_id)
                    paths_3hop = []
                    for r in result:
                        path = {
                            "entities": r["entities"],
                            "relationships": r["descriptions"],
                            "length": r["hop_count"],
                        }
                        try:
                            memories = self._batch_query_path_memories(path["entities"], user_id)
                            path["memories"] = memories
                        except Exception as e:
                            logger.warning(f"Failed to query path memories: {e}")
                            path["memories"] = []
                        paths_3hop.append(path)
                    
                    return paths_3hop
                
                # Cache the result (empty list if no paths found)
                self._cache_paths(cache_key, [])
                return []
        else:
            # Optimized: Find all reachable entities using BFS
            # Execute separate queries for each hop level
            
            with self.driver.session() as session:
                all_paths = []
                
                # Level 1: Direct neighbors
                cypher_1hop = f"""
                    MATCH (start:Entity {{name: $source}})-[r1:RELATED_TO]->(e1:Entity)
                    WHERE r1.valid_until IS NULL AND e1 <> start
                    AND EXISTS {{
                        MATCH (m:Memory {{user_id: $uid}})-[:LINKED_TO]->(start)
                    }}
                    RETURN 
                        [start.name, e1.name] AS entities,
                        [r1.description] AS descriptions,
                        1 AS hop_count
                    LIMIT 50
                """
                
                result = session.run(cypher_1hop, source=source_entity, uid=user_id)
                for r in result:
                    path = {
                        "entities": r["entities"],
                        "relationships": r["descriptions"],
                        "length": r["hop_count"],
                    }
                    try:
                        memories = self._batch_query_path_memories(path["entities"], user_id)
                        path["memories"] = memories
                    except Exception as e:
                        logger.warning(f"Failed to query path memories: {e}")
                        path["memories"] = []
                    all_paths.append(path)
                
                # Level 2: 2-hop neighbors
                if max_hops >= 2:
                    cypher_2hop = f"""
                        MATCH (start:Entity {{name: $source}})-[r1:RELATED_TO]->(e1:Entity)-[r2:RELATED_TO]->(e2:Entity)
                        WHERE r1.valid_until IS NULL AND r2.valid_until IS NULL
                        AND e1 <> start AND e2 <> start AND e2 <> e1
                        AND EXISTS {{
                            MATCH (m:Memory {{user_id: $uid}})-[:LINKED_TO]->(start)
                        }}
                        RETURN 
                            [start.name, e1.name, e2.name] AS entities,
                            [r1.description, r2.description] AS descriptions,
                            2 AS hop_count
                        LIMIT 100
                    """
                    
                    result = session.run(cypher_2hop, source=source_entity, uid=user_id)
                    for r in result:
                        path = {
                            "entities": r["entities"],
                            "relationships": r["descriptions"],
                            "length": r["hop_count"],
                        }
                        try:
                            memories = self._batch_query_path_memories(path["entities"], user_id)
                            path["memories"] = memories
                        except Exception as e:
                            logger.warning(f"Failed to query path memories: {e}")
                            path["memories"] = []
                        all_paths.append(path)
                
                # Level 3: 3-hop neighbors
                if max_hops >= 3:
                    cypher_3hop = f"""
                        MATCH (start:Entity {{name: $source}})-[r1:RELATED_TO]->(e1:Entity)-[r2:RELATED_TO]->(e2:Entity)-[r3:RELATED_TO]->(e3:Entity)
                        WHERE r1.valid_until IS NULL AND r2.valid_until IS NULL AND r3.valid_until IS NULL
                        AND e1 <> start AND e2 <> start AND e3 <> start
                        AND e2 <> e1 AND e3 <> e1 AND e3 <> e2
                        AND EXISTS {{
                            MATCH (m:Memory {{user_id: $uid}})-[:LINKED_TO]->(start)
                        }}
                        RETURN 
                            [start.name, e1.name, e2.name, e3.name] AS entities,
                            [r1.description, r2.description, r3.description] AS descriptions,
                            3 AS hop_count
                        LIMIT 100
                    """
                    
                    result = session.run(cypher_3hop, source=source_entity, uid=user_id)
                    for r in result:
                        path = {
                            "entities": r["entities"],
                            "relationships": r["descriptions"],
                            "length": r["hop_count"],
                        }
                        try:
                            memories = self._batch_query_path_memories(path["entities"], user_id)
                            path["memories"] = memories
                        except Exception as e:
                            logger.warning(f"Failed to query path memories: {e}")
                            path["memories"] = []
                        all_paths.append(path)
                
                # Sort by hop count and limit
                all_paths.sort(key=lambda x: (x["length"], x["entities"][-1]))
                result_paths = all_paths[:100]
                
                # Cache the result
                self._cache_paths(cache_key, result_paths)
                return result_paths
    
    def _batch_query_path_memories(
        self,
        entities: List[str],
        user_id: str,
    ) -> List[str]:
        """
        Batch query all supporting memories for a path in single Cypher call.
        
        Instead of N separate queries, use a single query with UNWIND.
        """
        if len(entities) < 2:
            return []
        
        # Build edge pairs
        edge_pairs = []
        for i in range(len(entities) - 1):
            edge_pairs.append({"from": entities[i], "to": entities[i + 1]})
        
        cypher = """
            UNWIND $pairs AS pair
            MATCH (e1:Entity {name: pair.from})-[r:RELATED_TO]->(e2:Entity {name: pair.to})
            MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->(e1)
            WHERE r.valid_until IS NULL
            RETURN DISTINCT m.id AS memory_id
        """
        
        with self.driver.session() as session:
            result = session.run(cypher, pairs=edge_pairs, uid=user_id)
            return [r["memory_id"] for r in result]
