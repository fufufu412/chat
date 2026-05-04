"""
Entity and Relationship Extractor
GraphRAG-style (entity, relation, entity) triplet extraction for Neo4j knowledge graph

References:
- graphrag/packages/graphrag/graphrag/index/operations/extract_graph/graph_extractor.py
- graphrag/packages/graphrag/graphrag/prompts/index/extract_graph.py
"""
import logging
import re
from typing import Any, Dict, List, Optional, Tuple

from core.types import Entity, Relationship

logger = logging.getLogger(__name__)

# ── GraphRAG-compatible delimiters ─────────────────────────────────────────────
TUPLE_DELIMITER = "<|>"
RECORD_DELIMITER = "##"
COMPLETION_DELIMITER = "<|COMPLETE|>"

# ── Entity types for personal memory domain ────────────────────────────────────
DEFAULT_ENTITY_TYPES = [
    "person", "organization", "location", "hobby",
    "food", "event", "product", "concept", "pet", "work"
]

# ── GraphRAG approach: unified RELATED_TO ─────────────────────────────────────
# GraphRAG does NOT use typed relationships.  All semantic meaning is carried
# by the edge's `description` and `strength` properties.  We follow that design.
DEFAULT_RELATION_TYPE = "RELATED_TO"


# ── Extraction prompt (GraphRAG-style) ─────────────────────────────────────────
# System prompt: instructions + examples (no user-specific data)
ENTITY_EXTRACTION_SYSTEM_PROMPT = """\
-Goal-
Given a memory text, identify all entities and their relationships.

-Steps-
1. Identify all entities. For each identified entity, extract:
- entity_name: Name of the entity, capitalized
- entity_type: One of [{entity_types}]
- entity_description: Comprehensive description of the entity's attributes and activities
Format each entity as ("entity"{tuple_delimiter}<entity_name>{tuple_delimiter}<entity_type>{tuple_delimiter}<entity_description>)

2. From the entities identified in step 1, identify all pairs of (source_entity, target_entity) that are *clearly related*.
For each pair, extract:
- source_entity: name of the source entity (as identified in step 1)
- target_entity: name of the target entity (as identified in step 1)
- relationship_description: explanation of why the entities are related
- relationship_strength: a numeric score 1-10 indicating relationship strength
Format each relationship as ("relationship"{tuple_delimiter}<source_entity>{tuple_delimiter}<target_entity>{tuple_delimiter}<relationship_description>{tuple_delimiter}<relationship_strength>)

3. Return output as a single list of all entities and relationships identified. Use **{record_delimiter}** as the list delimiter.

4. When finished, output {completion_delimiter}

######################
-Examples-
######################
Example 1:
Text: 摩尔在深圳工作，他是一名软件工程师，喜欢打篮球。
######################
Output:
("entity"{tuple_delimiter}摩尔{tuple_delimiter}person{tuple_delimiter}摩尔是一名软件工程师，在深圳工作，喜欢打篮球)
{record_delimiter}
("entity"{tuple_delimiter}深圳{tuple_delimiter}location{tuple_delimiter}深圳是摩尔工作的城市)
{record_delimiter}
("entity"{tuple_delimiter}篮球{tuple_delimiter}hobby{tuple_delimiter}篮球是摩尔的爱好)
{record_delimiter}
("relationship"{tuple_delimiter}摩尔{tuple_delimiter}深圳{tuple_delimiter}摩尔在深圳工作{tuple_delimiter}8)
{record_delimiter}
("relationship"{tuple_delimiter}摩尔{tuple_delimiter}篮球{tuple_delimiter}摩尔喜欢打篮球{tuple_delimiter}7)
{completion_delimiter}

######################
Example 2:
Text: Alice works at Google as a product manager and lives in San Francisco.
######################
Output:
("entity"{tuple_delimiter}Alice{tuple_delimiter}person{tuple_delimiter}Alice is a product manager at Google living in San Francisco)
{record_delimiter}
("entity"{tuple_delimiter}Google{tuple_delimiter}organization{tuple_delimiter}Google is the company where Alice works)
{record_delimiter}
("entity"{tuple_delimiter}San Francisco{tuple_delimiter}location{tuple_delimiter}San Francisco is the city where Alice lives)
{record_delimiter}
("relationship"{tuple_delimiter}Alice{tuple_delimiter}Google{tuple_delimiter}Alice is employed as a product manager at Google{tuple_delimiter}9)
{record_delimiter}
("relationship"{tuple_delimiter}Alice{tuple_delimiter}San Francisco{tuple_delimiter}Alice lives in San Francisco{tuple_delimiter}8)
{completion_delimiter}
""".format(
    entity_types=", ".join(DEFAULT_ENTITY_TYPES),
    tuple_delimiter=TUPLE_DELIMITER,
    record_delimiter=RECORD_DELIMITER,
    completion_delimiter=COMPLETION_DELIMITER,
)

# User prompt template: only the actual input text
ENTITY_EXTRACTION_USER_TEMPLATE = """\
######################
-Real Data-
######################
Text: {input_text}
######################
Output:"""

CONTINUE_PROMPT = (
    "MANY entities and relationships were missed in the last extraction. "
    "Add them below using the same format:\n"
)

LOOP_PROMPT = (
    "It appears some entities or relationships may still be missing. "
    "Answer Y if there are still items to add, or N if done. Single letter only:\n"
)


class EntityExtractor:
    """
    Extract (entity, relation, entity) triplets from memory text for Neo4j graph.

    Follows GraphRAG's GraphExtractor pattern:
    - Structured tuple output ("entity"|…) and ("relationship"|…)
    - Gleaning passes to capture missed entities
    - Returns Entity and Relationship objects with full metadata
    """

    def __init__(self, llm_client, max_gleanings: int = 1):
        self.llm = llm_client
        self.max_gleanings = max_gleanings

    async def extract(
        self,
        text: str,
        entity_types: Optional[List[str]] = None
    ) -> Tuple[List[Entity], List[Relationship]]:
        """
        Extract entities and relationships from memory text.

        Args:
            text: Memory text to analyse.
            entity_types: Optional whitelist of entity types to keep.

        Returns:
            (entities, relationships) — fully populated with description/strength.
        """
        if not text or not text.strip():
            return [], []

        try:
            user_prompt = ENTITY_EXTRACTION_USER_TEMPLATE.replace("{input_text}", text)

            # First-pass extraction — system + user (MiniMax requires user msg)
            response = self.llm.generate_response(
                messages=[
                    {"role": "system", "content": ENTITY_EXTRACTION_SYSTEM_PROMPT},
                    {"role": "user", "content": user_prompt},
                ],
                response_format={"type": "text"},
            )

            # Gleaning passes (follow GraphRAG's loop pattern)
            messages = [
                {"role": "system", "content": ENTITY_EXTRACTION_SYSTEM_PROMPT},
                {"role": "user", "content": user_prompt},
                {"role": "assistant", "content": response},
            ]
            for i in range(self.max_gleanings):
                messages.append({"role": "user", "content": CONTINUE_PROMPT})
                cont = self.llm.generate_response(
                    messages=messages,
                    response_format={"type": "text"},
                )
                messages.append({"role": "assistant", "content": cont})
                response += "\n" + cont

                if i < self.max_gleanings - 1:
                    messages.append({"role": "user", "content": LOOP_PROMPT})
                    loop_ans = self.llm.generate_response(
                        messages=messages,
                        response_format={"type": "text"},
                    )
                    if loop_ans.strip().upper() != "Y":
                        break
                    messages.append({"role": "assistant", "content": loop_ans})

            entities, relationships = self._parse_structured_output(response, text)

            # Filter by entity types if specified
            if entity_types:
                entities = [e for e in entities if e.type in entity_types]
                allowed = {e.name for e in entities}
                relationships = [
                    r for r in relationships
                    if r.from_entity in allowed and r.to_entity in allowed
                ]

            logger.debug(
                "Extracted %d entities, %d relationships from text[:50]='%s'",
                len(entities), len(relationships), text[:50]
            )
            return entities, relationships

        except Exception as e:
            logger.error("Entity extraction failed: %s", e)
            return [], []

    def _clean_response(self, response: str) -> str:
        """Strip thinking tags and whitespace from LLM response."""
        # Remove <think>…</think> blocks (DeepSeek / MiniMax reasoning models)
        response = re.sub(r"<think>.*?</think>", "", response, flags=re.DOTALL)
        response = re.sub(r"<think>", "", response)
        # Remove stray › characters sometimes appended by certain models
        response = response.replace("›", "")
        return response.strip()

    def _parse_structured_output(
        self,
        response: str,
        original_text: str,
    ) -> Tuple[List[Entity], List[Relationship]]:
        """
        Parse GraphRAG-style structured output into Entity and Relationship objects.

        Format:
            ("entity"<|>name<|>type<|>description)
            ("relationship"<|>from<|>to<|>description<|>strength)
        """
        entities: List[Entity] = []
        relationships: List[Relationship] = []

        response = self._clean_response(response)

        records = [r.strip() for r in response.split(RECORD_DELIMITER)]

        for raw_record in records:
            record = raw_record.strip()
            # Skip empty records and completion markers
            if not record or record.startswith(COMPLETION_DELIMITER) or record == "<|COMPLETE|>":
                continue

            # Strip surrounding parentheses
            if record.startswith("("):
                record = record[1:]
            if record.endswith(")"):
                record = record[:-1]

            parts = record.split(TUPLE_DELIMITER)
            if len(parts) < 2:
                continue

            record_type = parts[0].strip().strip('"').strip("'").lower()

            # ── Entity ───────────────────────────────────────────────────────
            if record_type == "entity" and len(parts) >= 4:
                name = parts[1].strip()
                entity_type = parts[2].strip().lower()
                description = parts[3].strip() if len(parts) > 3 else ""
                if name and entity_type:
                    entities.append(Entity(
                        name=name,
                        type=entity_type,
                        description=description,
                    ))

            # ── Relationship ─────────────────────────────────────────────────
            elif record_type == "relationship" and len(parts) >= 5:
                from_entity = parts[1].strip()
                to_entity = parts[2].strip()
                description = parts[3].strip()
                try:
                    strength = float(parts[4].strip())
                except (ValueError, IndexError):
                    strength = 1.0

                if from_entity and to_entity and from_entity != to_entity:
                    relationships.append(Relationship(
                        from_entity=from_entity,
                        to_entity=to_entity,
                        relation_type=DEFAULT_RELATION_TYPE,
                        description=description,
                        strength=strength,
                    ))

        # ── Deduplicate entities by name (keep first occurrence) ─────────────
        seen: Dict[str, Entity] = {}
        for e in entities:
            key = e.name.lower()
            if key not in seen:
                seen[key] = e
        entities = list(seen.values())

        # ── Deduplicate relationships (same from/to/type → keep highest strength) ─
        rel_seen: Dict[Tuple[str, str, str], Relationship] = {}
        for r in relationships:
            key = (r.from_entity.lower(), r.to_entity.lower(), r.relation_type)
            if key not in rel_seen or r.strength > rel_seen[key].strength:
                rel_seen[key] = r
        relationships = list(rel_seen.values())

        return entities, relationships

    async def extract_batch(
        self,
        texts: List[str],
    ) -> Tuple[List[List[Entity]], List[List[Relationship]]]:
        """
        Extract entities/relationships from multiple texts in ONE LLM call.
        
        This is the ONLY correct way to batch process - never call extract()
        in a loop as that violates the batch processing principle.
        
        Args:
            texts: List of memory texts to analyse
            
        Returns:
            (all_entities, all_relationships) where each is a list of lists,
            one per input text
        """
        if not texts:
            return [], []
        
        # Build batch input with explicit indices
        input_texts = "\n".join([
            f"[{i}] {text}" for i, text in enumerate(texts)
        ])
        
        # Build batch prompt
        batch_prompt = f"""-Goal-
Given {len(texts)} memory texts, identify all entities and relationships for EACH text.

-Steps-
1. For EACH text (identified by its index [0], [1], etc.), identify all entities and their relationships.
2. For each entity, extract:
   - entity_name: Name of the entity, capitalized
   - entity_type: One of [{', '.join(DEFAULT_ENTITY_TYPES)}]
   - entity_description: Comprehensive description
   Format: ("entity"{{"index": 0, "name": "...", "type": "...", "description": "..."}})

3. For each relationship, extract:
   - source_entity: name of source entity
   - target_entity: name of target entity  
   - relationship_description: explanation
   - relationship_strength: numeric score 1-10
   Format: ("relationship"{{"index": 0, "from": "...", "to": "...", "description": "...", "strength": 8}})

4. The "index" field MUST match the text index from the input.

######################
-Input Texts-
######################
{input_texts}

######################
-Output-
Return ALL entities and relationships for all texts in JSON array format:
{{
  "results": [
    {{
      "index": 0,
      "entities": [
        {{"name": "...", "type": "...", "description": "..."}}
      ],
      "relationships": [
        {{"from": "...", "to": "...", "description": "...", "strength": 8}}
      ]
    }},
    ...
  ]
}}"""
        
        try:
            # ONE LLM call for all texts
            response = self.llm.generate_response(
                messages=[
                    {"role": "user", "content": batch_prompt},
                ],
                response_format={"type": "json_object"},
            )
            
            # Parse JSON response
            import json
            json_str = response.strip()
            if json_str.startswith("```"):
                lines = json_str.split("\n")
                json_lines = [l for l in lines if not l.strip().startswith("```")]
                json_str = "\n".join(json_lines)
            
            data = json.loads(json_str)
            
            # Organize results by index
            all_entities = [[] for _ in range(len(texts))]
            all_relationships = [[] for _ in range(len(texts))]
            
            for item in data.get("results", []):
                idx = item.get("index", 0)
                if idx >= len(texts):
                    continue
                
                # Parse entities
                for ent in item.get("entities", []):
                    all_entities[idx].append(Entity(
                        name=ent["name"],
                        type=ent["type"].lower(),
                        description=ent.get("description", "")
                    ))
                
                # Parse relationships
                for rel in item.get("relationships", []):
                    all_relationships[idx].append(Relationship(
                        from_entity=rel["from"],
                        to_entity=rel["to"],
                        relation_type=DEFAULT_RELATION_TYPE,
                        description=rel.get("description", ""),
                        strength=float(rel.get("strength", 1.0))
                    ))
            
            logger.info(
                "Batch entity extraction completed: %d texts, %d entities, %d relationships",
                len(texts),
                sum(len(e) for e in all_entities),
                sum(len(r) for r in all_relationships)
            )
            
            return all_entities, all_relationships
            
        except Exception as e:
            logger.error("Batch entity extraction failed: %s", e)
            # Return empty results for each text
            return [[] for _ in texts], [[] for _ in texts]

    def extract_simple(self, text: str) -> List[Entity]:
        """
        Regex-based fallback entity extraction (no LLM required).
        Returns capitalized noun phrases as 'concept' entities.
        """
        entities: List[Entity] = []
        seen: set = set()

        for word in re.findall(r"\b[A-Z\u4e00-\u9fff][A-Za-z\u4e00-\u9fff]+(?:\s+[A-Z\u4e00-\u9fff][A-Za-z\u4e00-\u9fff]+)*\b", text):
            if word in seen or len(word) <= 1:
                continue
            seen.add(word)
            etype = "concept"
            if any(kw in word for kw in ["公司", "集团", "研究院", "University", "Corp", "Inc"]):
                etype = "organization"
            elif any(kw in word for kw in ["北京", "上海", "深圳", "广州", "杭州", "成都",
                                            "Beijing", "Shanghai", "New York", "London"]):
                etype = "location"
            entities.append(Entity(name=word, type=etype, description=""))

        return entities
