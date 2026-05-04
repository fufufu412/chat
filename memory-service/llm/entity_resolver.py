"""
LLM-assisted Entity Resolution

Resolves whether a newly extracted entity refers to the same real-world concept
as an existing entity in the knowledge graph.

Examples of resolutions:
  "Alice" + "Alice Chen"          → SAME (merge)
  "我们的CTO" + "Alice"           → SAME (if context supports)
  "北京" + "Beijing"              → SAME
  "Apple(company)" + "Apple(fruit)" → DIFFERENT

Flow (called during add_memory):
  1. For each newly extracted entity, find top-N candidates from Neo4j
  2. Batch LLM call: "are these the same entity?"
  3. If YES → merge in Neo4j (redirect edges, delete duplicate node)
"""
import json
import logging
import re
from typing import Any, Dict, List, Optional, Tuple

from core.types import Entity

logger = logging.getLogger(__name__)

# ── System prompt for entity resolution ─────────────────────────────────────

ENTITY_RESOLUTION_SYSTEM_PROMPT = """\
You are an entity resolution expert. Given a NEW entity and a list of EXISTING \
entities from a knowledge graph, determine which existing entities refer to the \
same real-world object/person/concept as the new entity.

Rules:
1. Two entities are the SAME if they refer to the same real-world person, place, \
   organization, or concept — even if they use different names, abbreviations, \
   translations, or nicknames.
2. Context matters: "苹果" (Apple) could be a fruit or a company. Use the entity \
   type and description to disambiguate.
3. Only merge when you are CONFIDENT. If uncertain, mark as DIFFERENT.
4. **CRITICAL**: If the entities have different names (e.g. "Alice" vs "Bob", \
   "张三" vs "李四"), they are DIFFERENT people unless there is explicit evidence \
   that they are aliases/nicknames of the same person. Same name patterns like \
   "小明" / "小红" / "张三" / "李四" are common Chinese placeholder names — they \
   are NEVER the same person.

You MUST respond in valid JSON with this exact structure:
{
  "resolutions": [
    {
      "existing_entity": "<name of the existing entity>",
      "decision": "SAME" | "DIFFERENT",
      "confidence": <float 0.0-1.0>,
      "reason": "<brief explanation>"
    }
  ]
}
"""

ENTITY_RESOLUTION_USER_TEMPLATE = """\
## New Entity
- Name: {new_name}
- Type: {new_type}
- Description: {new_description}

## Existing Candidate Entities
{candidates_json}

For each existing candidate, decide if it refers to the SAME real-world entity as the new one.
Only output JSON, no extra text.
"""

# Confidence threshold — only merge when LLM is very confident
MERGE_CONFIDENCE_THRESHOLD = 0.85


class EntityResolver:
    """LLM-assisted entity resolution for knowledge graph deduplication."""

    def __init__(self, llm_client, merge_threshold: float = MERGE_CONFIDENCE_THRESHOLD):
        self.llm = llm_client
        self.merge_threshold = merge_threshold
        # Cache for user entities: {user_id: {entity_name: entity_dict}}
        self._entity_cache: Dict[str, Dict[str, Dict[str, Any]]] = {}
        self._cache_ttl = 300  # 5 minutes

    async def resolve(
        self,
        new_entity: Entity,
        candidates: List[Dict[str, Any]],
    ) -> Optional[Dict[str, Any]]:
        """
        Determine if new_entity matches any candidate entity.

        Args:
            new_entity: The newly extracted entity.
            candidates: List of existing entity dicts from Neo4j,
                        each with keys: name, type, description.

        Returns:
            The matched candidate dict if a merge is warranted, else None.
        """
        if not candidates:
            return None

        # Quick exact-match short-circuit (case-insensitive)
        for c in candidates:
            if c.get("name", "").lower() == new_entity.name.lower():
                return c  # Already the same node — Neo4j MERGE handles this

        # Build prompt
        candidates_json = json.dumps(
            [
                {
                    "name": c.get("name", ""),
                    "type": c.get("type", ""),
                    "description": c.get("description", ""),
                }
                for c in candidates
            ],
            ensure_ascii=False,
            indent=2,
        )

        user_prompt = ENTITY_RESOLUTION_USER_TEMPLATE.format(
            new_name=new_entity.name,
            new_type=new_entity.type,
            new_description=new_entity.description or "",
            candidates_json=candidates_json,
        )

        try:
            response = self.llm.generate_response(
                messages=[
                    {"role": "system", "content": ENTITY_RESOLUTION_SYSTEM_PROMPT},
                    {"role": "user", "content": user_prompt},
                ],
                response_format={"type": "json_object"},
            )

            parsed = self._parse_response(response)
            if not parsed:
                return None

            # Find best SAME match above threshold
            best_match = None
            best_confidence = 0.0

            for resolution in parsed:
                if (
                    resolution.get("decision") == "SAME"
                    and resolution.get("confidence", 0) >= self.merge_threshold
                    and resolution.get("confidence", 0) > best_confidence
                ):
                    best_confidence = resolution["confidence"]
                    existing_name = resolution.get("existing_entity", "")
                    # Find the original candidate dict
                    for c in candidates:
                        if c.get("name", "") == existing_name:
                            best_match = c
                            break

            if best_match:
                logger.info(
                    "Entity resolved: '%s' → '%s' (confidence=%.2f)",
                    new_entity.name,
                    best_match.get("name"),
                    best_confidence,
                )

            return best_match

        except Exception as e:
            logger.warning("Entity resolution LLM call failed: %s", e)
            return None

    async def preload_user_entities(
        self,
        graph_store,
        user_id: str,
        force_refresh: bool = False,
    ) -> Dict[str, Dict[str, Any]]:
        """
        Preload all entities for a user into cache.
        
        This avoids repeated Neo4j queries during batch resolution.
        """
        import time
        
        # Check cache
        if not force_refresh and user_id in self._entity_cache:
            return self._entity_cache[user_id]
        
        try:
            with graph_store.driver.session() as session:
                result = session.run(
                    """
                    MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->(e:Entity)
                    RETURN DISTINCT e.name AS name, e.type AS type,
                           e.description AS description
                    ORDER BY e.name
                    """,
                    uid=user_id,
                )
                entities = {r["name"]: dict(r) for r in result}
                
                # Update cache
                self._entity_cache[user_id] = entities
                logger.debug(
                    "Preloaded %d entities for user %s",
                    len(entities), user_id
                )
                
                return entities
        except Exception as e:
            logger.warning("Failed to preload entities for user %s: %s", user_id, e)
            return {}
    
    def clear_cache(self, user_id: Optional[str] = None):
        """Clear entity cache."""
        if user_id:
            self._entity_cache.pop(user_id, None)
        else:
            self._entity_cache.clear()
    
    async def resolve_batch(
        self,
        new_entities: List[Entity],
        graph_store,
        user_id: str,
    ) -> Dict[str, Optional[str]]:
        """
        Batch resolve entities using cached entities and two-tier strategy:

        1. **Rule-based for named entities** (person, location, org):
           Only merge when names are substrings of each other.

        2. **LLM for ambiguous/concept entities**:
           Delegate to LLM only when needed.
        
        Uses preloaded entity cache to avoid repeated Neo4j queries.
        """
        result: Dict[str, Optional[str]] = {}
        batch_names = {e.name.lower() for e in new_entities}
        
        # Preload entities from cache (or load from Neo4j if not cached)
        cached_entities = await self.preload_user_entities(graph_store, user_id)

        for entity in new_entities:
            if len(entity.name) <= 1:
                result[entity.name] = None
                continue

            # Use cached entities instead of querying Neo4j
            candidates = list(cached_entities.values())
            if not candidates:
                result[entity.name] = None
                continue

            # Filter: exact match, same-batch, and type-based rules
            valid_candidates = self._filter_candidates(
                entity, candidates, batch_names
            )

            if not valid_candidates:
                result[entity.name] = None
                continue

            # For named entities (person/location/org), only use rule-based match
            if entity.type.lower() in ("person", "location", "organization"):
                match = self._rule_based_match(entity, valid_candidates)
            else:
                # For concepts/roles/events, use LLM
                match = await self.resolve(entity, valid_candidates)

            result[entity.name] = match.get("name") if match else None

        return result

    # ── Candidate filtering ────────────────────────────────────────────────

    def _filter_candidates(
        self,
        entity: Entity,
        candidates: List[Dict[str, Any]],
        batch_names: set,
    ) -> List[Dict[str, Any]]:
        """Remove candidates that cannot possibly match."""
        # 1. Exact match (Neo4j MERGE handles these, skip)
        non_exact = [
            c for c in candidates
            if c.get("name", "").lower() != entity.name.lower()
        ]

        # 2. Same-batch entities (same memory → different people)
        non_batch = [
            c for c in non_exact
            if c.get("name", "").lower() not in batch_names
        ]

        # 3. Named entities with completely different names → no match possible
        if entity.type.lower() in ("person", "location", "organization"):
            return [
                c for c in non_batch
                if self._names_compatible(entity.name, c.get("name", ""))
            ]

        return non_batch

    @staticmethod
    def _names_compatible(a: str, b: str) -> bool:
        """
        Two named entities can only match if one name contains the other.
        This handles aliases, abbreviations, and full-name variants.
        """
        a_lower, b_lower = a.lower(), b.lower()
        if a_lower == b_lower:
            return True
        return a_lower in b_lower or b_lower in a_lower

    # ── Rule-based matching for named entities ─────────────────────────────

    @staticmethod
    def _rule_based_match(
        entity: Entity,
        candidates: List[Dict[str, Any]],
    ) -> Optional[Dict[str, Any]]:
        """
        Deterministic matching for named entities.

        Returns the candidate whose name is a substring/superset match.
        Prefers the shortest name (most specific) when multiple match.
        """
        e_name = entity.name.lower()
        matches = [
            c for c in candidates
            if e_name in c.get("name", "").lower()
            or c.get("name", "").lower() in e_name
        ]

        if not matches:
            return None

        # Prefer shortest match (most specific name)
        return min(matches, key=lambda c: len(c.get("name", "")))

    def _get_candidates(
        self,
        graph_store,
        entity: Entity,
        user_id: str,
        limit: int = 10,
    ) -> List[Dict[str, Any]]:
        """Get candidate entities from Neo4j for resolution comparison."""
        try:
            with graph_store.driver.session() as session:
                # First try same type, then broaden
                result = session.run(
                    """
                    MATCH (m:Memory {user_id: $uid})-[:LINKED_TO]->(e:Entity)
                    WHERE e.name <> $name
                    RETURN DISTINCT e.name AS name, e.type AS type,
                           e.description AS description
                    ORDER BY
                        CASE WHEN e.type = $etype THEN 0 ELSE 1 END,
                        e.name
                    LIMIT $limit
                    """,
                    uid=user_id,
                    name=entity.name,
                    etype=entity.type,
                    limit=limit,
                )
                return [dict(r) for r in result]
        except Exception as e:
            logger.warning("Failed to get entity candidates: %s", e)
            return []

    def _parse_response(self, response: str) -> Optional[List[Dict[str, Any]]]:
        """Parse LLM JSON response into resolutions list."""
        try:
            # Clean thinking tags
            clean = re.sub(r"<think>.*?</think>", "", response, flags=re.DOTALL)
            clean = clean.strip()

            # Try to parse JSON
            data = json.loads(clean)
            resolutions = data.get("resolutions", [])
            if isinstance(resolutions, list):
                return resolutions
        except (json.JSONDecodeError, AttributeError) as e:
            logger.debug("Entity resolution JSON parse failed: %s", e)

        return None
