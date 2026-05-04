"""
API Schemas - Pydantic models for request/response
"""
from typing import Any, Dict, List, Optional
from pydantic import BaseModel, Field


class AddMemoryRequest(BaseModel):
    """Request to add a new memory"""
    user_id: str = Field(..., description="User identifier")
    content: str = Field(..., description="Memory content text")
    observation_date: Optional[str] = Field(
        default=None,
        description="Optional: when this memory was observed (ISO datetime). If not provided, will be extracted from content.",
    )
    metadata: Optional[Dict[str, Any]] = Field(default=None, description="Optional metadata")


class AddMemoryResponse(BaseModel):
    """Response after adding memory"""
    success: bool
    memory_id: Optional[str] = None
    event: str = "ADD"
    message: str = ""


class BatchMemoryItem(BaseModel):
    """Single memory item in batch request"""
    user_id: str = Field(..., description="User identifier")
    content: str = Field(..., description="Memory content text")
    observation_date: Optional[str] = Field(
        default=None,
        description="Optional: when this memory was observed (ISO datetime)",
    )
    metadata: Optional[Dict[str, Any]] = Field(default=None, description="Optional metadata")


class BatchAddMemoryRequest(BaseModel):
    """Request to add multiple memories in batch"""
    memories: List[BatchMemoryItem] = Field(
        ...,
        min_items=1,
        max_items=100,
        description="List of memories to add (1-100 items)"
    )


class BatchAddMemoryResult(BaseModel):
    """Result for a single memory in batch operation"""
    index: int = Field(..., description="Index in the original request")
    user_id: str = Field(..., description="User identifier")
    success: bool
    memory_id: Optional[str] = None
    message: str = ""


class BatchAddMemoryResponse(BaseModel):
    """Response after batch adding memories"""
    success: bool
    total: int = Field(..., description="Total number of memories requested")
    success_count: int = Field(..., description="Number of successfully added memories")
    failed_count: int = Field(..., description="Number of failed memories")
    results: List[BatchAddMemoryResult] = Field(default_factory=list)


class UpdateMemoryRequest(BaseModel):
    """Request to update a memory"""
    user_id: str = Field(..., description="User identifier")
    memory_id: str = Field(..., description="Memory ID to update")
    new_content: str = Field(..., description="New memory content")


class UpdateMemoryResponse(BaseModel):
    """Response after updating memory"""
    success: bool
    memory_id: Optional[str] = None
    event: str  # ADD, UPDATE, DELETE, NOOP
    message: str = ""
    old_memory: Optional[str] = None


class DeleteMemoryRequest(BaseModel):
    """Request to delete a memory"""
    user_id: str = Field(..., description="User identifier")
    memory_id: str = Field(..., description="Memory ID to delete")


class DeleteMemoryResponse(BaseModel):
    """Response after deleting memory"""
    success: bool
    memory_id: Optional[str] = None
    message: str = ""


class SearchRequest(BaseModel):
    """Request to search memories"""
    user_id: str = Field(..., description="User identifier")
    query: str = Field(..., description="Search query")
    limit: int = Field(default=10, ge=1, le=100, description="Max results")
    current_only: bool = Field(default=True, description="Only return currently-valid memories")
    as_of: Optional[str] = Field(default=None, description="ISO datetime for point-in-time query")
    include_expired: bool = Field(default=False, description="Include expired/superseded memories")


class SearchResultItem(BaseModel):
    """Single search result"""
    memory_id: str
    text: str
    score: float
    entities: List[Dict[str, str]] = Field(default_factory=list)
    valid_from: Optional[str] = None
    valid_until: Optional[str] = None  # None = currently valid


class SearchResponse(BaseModel):
    """Search response"""
    success: bool
    results: List[SearchResultItem] = Field(default_factory=list)
    total: int = 0


class TripleSearchRequest(BaseModel):
    """Request to search by (entity → entity) edge"""
    user_id: str = Field(..., description="User identifier")
    source_entity: str = Field(..., description="Source entity name")
    target_entity: str = Field(default="", description="Target entity name (optional)")


class TripleItem(BaseModel):
    """A single (entity, relation, entity) triple"""
    source_entity: str
    relation: str
    target_entity: str
    description: str = ""
    strength: float = 1.0


class GraphSearchRequest(BaseModel):
    """Request to search knowledge graph"""
    user_id: str = Field(..., description="User identifier")
    query: str = Field(..., description="Graph query")
    graph_type: str = Field(default="entities", description="entities, relationships, paths")


class GraphSearchResponse(BaseModel):
    """Graph search response"""
    success: bool
    entities: List[Dict[str, Any]] = Field(default_factory=list)
    relationships: List[Dict[str, Any]] = Field(default_factory=list)
    triples: List[TripleItem] = Field(default_factory=list)
    message: str = ""


class UserStatsResponse(BaseModel):
    """User memory statistics"""
    success: bool
    memory_count: int = 0
    entity_count: int = 0


class MemoryHistoryItem(BaseModel):
    """A single entry in a memory's temporal history"""
    memory_id: str
    text: str
    event: str  # ADD, UPDATE, DELETE (soft)
    valid_from: Optional[str] = None
    valid_until: Optional[str] = None
    is_current: bool = True


class MemoryHistoryResponse(BaseModel):
    """Timeline of memory changes for a user"""
    success: bool
    user_id: str
    history: List[MemoryHistoryItem] = Field(default_factory=list)
    total: int = 0


class HealthResponse(BaseModel):
    """Health check response"""
    status: str = "healthy"
    neo4j: str = "connected"
    qdrant: str = "connected"
    version: str = "2.0.0"


class MultiHopSearchRequest(BaseModel):
    """Request for multi-hop entity relationship search"""
    user_id: str = Field(..., description="User identifier")
    source_entity: str = Field(..., description="Starting entity name")
    target_entity: Optional[str] = Field(default=None, description="Optional target entity (if None, returns all reachable)")
    max_hops: int = Field(default=2, ge=1, le=5, description="Maximum number of hops (default 2 for 'friend of friend')")


class MultiHopPathItem(BaseModel):
    """A single multi-hop path between entities"""
    entities: List[str] = Field(..., description="Entity names in the path")
    relationships: List[str] = Field(default_factory=list, description="Relationship descriptions")
    length: int = Field(..., description="Number of hops")
    memories: List[str] = Field(default_factory=list, description="Supporting memory IDs")


class MultiHopSearchResponse(BaseModel):
    """Multi-hop search response"""
    success: bool
    paths: List[MultiHopPathItem] = Field(default_factory=list)
    total: int = 0
    source_entity: str = ""
    target_entity: Optional[str] = None


class SmartSearchRequest(BaseModel):
    """Request for smart search with LLM intent recognition"""
    user_id: str = Field(..., description="User identifier")
    query: str = Field(..., description="Search query (natural language)")
    limit: int = Field(default=10, ge=1, le=100, description="Max results for semantic search")
    max_hops: int = Field(default=2, ge=1, le=5, description="Max hops for multi-hop detection")


class SearchIntent(BaseModel):
    """Detected search intent"""
    intent_type: str = Field(..., description="Intent type: 'semantic', 'multi-hop', or 'both'")
    source_entity: Optional[str] = Field(default=None, description="Extracted source entity for multi-hop")
    target_entity: Optional[str] = Field(default=None, description="Extracted target entity for multi-hop")
    hops: int = Field(default=2, description="Detected hop count")
    confidence: float = Field(default=0.0, description="Intent detection confidence (0-1)")
    reasoning: str = Field(default="", description="LLM reasoning for intent detection")


class SmartSearchResponse(BaseModel):
    """Smart search response with intent detection results"""
    success: bool
    intent: SearchIntent
    semantic_results: List[SearchResultItem] = Field(default_factory=list, description="Semantic search results (always returned)")
    multi_hop_paths: List[MultiHopPathItem] = Field(default_factory=list, description="Multi-hop paths (if intent detected)")
    semantic_total: int = 0
    multi_hop_total: int = 0


class SmartAsOfSearchRequest(BaseModel):
    """Request for smart as-of time search with natural language time parsing"""
    user_id: str = Field(..., description="User identifier")
    time_expression: str = Field(..., description="Natural language time expression (e.g. '上个月', '2024年初', '半年前')")
    query: Optional[str] = Field(default=None, description="Optional search query (if None, returns all memories at that time)")
    limit: int = Field(default=50, ge=1, le=200, description="Max results")


class TimeParsingIntent(BaseModel):
    """Parsed time expression intent"""
    original_expression: str = Field(..., description="Original time expression")
    parsed_datetime: str = Field(..., description="Parsed ISO datetime string")
    confidence: float = Field(default=0.0, description="Parsing confidence (0-1)")
    reasoning: str = Field(default="", description="LLM reasoning for time parsing")
    relative_description: str = Field(default="", description="Human-readable relative time description")


class SmartAsOfSearchResponse(BaseModel):
    """Smart as-of search response with time parsing"""
    success: bool
    time_intent: TimeParsingIntent
    as_of_datetime: str = Field(..., description="The actual datetime used for query")
    results: List[Dict[str, Any]] = Field(default_factory=list, description="Memories valid at the specified time")
    total: int = 0
    has_query: bool = Field(default=False, description="Whether a semantic query was also provided")
