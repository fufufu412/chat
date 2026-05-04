"""
Core type definitions for Memory Service
"""
from datetime import datetime
from enum import Enum
from typing import Any, Dict, List, Optional
from pydantic import BaseModel, Field


class MemoryEvent(str, Enum):
    """LLM memory operation decisions"""
    ADD = "ADD"
    UPDATE = "UPDATE"
    DELETE = "DELETE"
    NOOP = "NONE"  # mem0 uses "NONE"


class ModalityType(str, Enum):
    """Memory modality types"""
    TEXT = "text"
    IMAGE = "image"
    AUDIO = "audio"


class TripleItem(BaseModel):
    """Extracted triple: (entity, relation, entity) from mem0 style"""
    source_entity: str
    relation: str
    target_entity: str
    source_type: str = "concept"
    target_type: str = "concept"
    description: str = ""
    strength: float = 1.0


class MemoryItem(BaseModel):
    """A single memory item"""
    id: str
    text: str
    event: MemoryEvent = MemoryEvent.ADD
    old_memory: Optional[str] = None  # Only for UPDATE events
    linked_memory_ids: List[str] = Field(default_factory=list)
    entities: List[Dict[str, Any]] = Field(default_factory=list)
    triples: List[TripleItem] = Field(default_factory=list)  # (entity, relation, entity) triples
    metadata: Dict[str, Any] = Field(default_factory=dict)


class ExtractedMemories(BaseModel):
    """LLM extraction result"""
    memories: List[MemoryItem]


class Entity(BaseModel):
    """Entity extracted from memory (GraphRAG style)"""
    name: str
    type: str  # person, organization, location, hobby, food, event, product, concept
    description: str = ""  # Entity description from GraphRAG extraction
    properties: Dict[str, Any] = Field(default_factory=dict)


class Relationship(BaseModel):
    """Relationship between entities (GraphRAG style: source → target with description)."""
    from_entity: str
    to_entity: str
    relation_type: str = "RELATED_TO"  # GraphRAG uses a single generic type; semantics in description
    description: str = ""  # Why source and target are related (natural language, from LLM)
    strength: float = 1.0  # Relationship strength score (1-10, from LLM)
    properties: Dict[str, Any] = Field(default_factory=dict)


class MemoryGraph(BaseModel):
    """Memory with its entity graph"""
    memory_id: str
    text: str
    entities: List[Entity] = Field(default_factory=list)
    relationships: List[Relationship] = Field(default_factory=list)
    metadata: Dict[str, Any] = Field(default_factory=dict)


class SearchResult(BaseModel):
    """Search result item"""
    memory_id: str
    text: str
    score: float
    metadata: Dict[str, Any] = Field(default_factory=dict)
    entities: List[Entity] = Field(default_factory=list)
    valid_from: Optional[str] = None
    valid_until: Optional[str] = None  # None = currently valid


class AddMemoryRequest(BaseModel):
    """Request to add a new memory"""
    user_id: str
    content: str
    modality: ModalityType = ModalityType.TEXT
    observation_date: Optional[str] = Field(
        default=None,
        description="Optional: when this memory was observed (ISO datetime). If not provided, will be extracted from content.",
    )
    metadata: Dict[str, Any] = Field(default_factory=dict)


class UpdateMemoryRequest(BaseModel):
    """Request to update an existing memory"""
    user_id: str
    memory_id: str
    new_content: str
    metadata: Dict[str, Any] = Field(default_factory=dict)


class SearchMemoryRequest(BaseModel):
    """Request to search memories"""
    user_id: str
    query: str
    limit: int = 10
    modality: ModalityType = ModalityType.TEXT
    current_only: bool = True  # Only return currently-valid memories
    as_of: Optional[str] = None  # ISO datetime: point-in-time query
    include_expired: bool = False  # Include expired/superseded memories


class GraphSearchRequest(BaseModel):
    """Request to search knowledge graph"""
    user_id: str
    query: str
    graph_type: str = "entities"  # entities, relationships, paths


class OperationResult(BaseModel):
    """Result of a memory operation"""
    success: bool
    memory_id: Optional[str] = None
    event: MemoryEvent = MemoryEvent.ADD
    message: str = ""
    affected_memories: List[str] = Field(default_factory=list)


class EntitySearchResult(BaseModel):
    """Entity search result for dedup and boost"""
    entity_name: str
    entity_type: str
    similarity: float
    linked_memory_ids: List[str] = Field(default_factory=list)
