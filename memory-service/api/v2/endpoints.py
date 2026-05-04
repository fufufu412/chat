"""
V2 API Endpoints - ADD-Only Memory Operations

These endpoints implement Mem0 v3 style ADD-Only memory management:
- Fast writes (no entity resolution)
- Hybrid search for retrieval-time deduplication
- Always returns ADD event
"""
import logging
from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field

from core.types import OperationResult
from dependencies import get_v2_memory_store

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/v2/memory", tags=["v2-memory"])


# ── Request/Response Models ─────────────────────────────────────────────────

class AddMemoryRequest(BaseModel):
    """Request to add a single memory (ADD-Only)"""
    user_id: str
    content: str
    metadata: Optional[Dict[str, Any]] = Field(default_factory=dict)
    observation_date: Optional[str] = Field(
        default=None,
        description="Optional: when this memory was observed (ISO datetime)"
    )


class AddMemoryBatchRequest(BaseModel):
    """Request to add multiple memories in batch (ADD-Only)"""
    memories: List[Dict[str, Any]] = Field(
        ...,
        description="List of memory objects with user_id, content, metadata"
    )


class AddMemoryResponse(BaseModel):
    """Response for ADD-Only memory operation"""
    success: bool
    memory_id: Optional[str] = None
    event: str = "ADD"  # Always ADD in v2
    message: str


class AddMemoryBatchResponse(BaseModel):
    """Response for batch ADD-Only operation"""
    total: int
    success_count: int
    failed_count: int
    overall_success: bool
    results: List[AddMemoryResponse]
    total_time_seconds: Optional[float] = None


# ── Endpoints ───────────────────────────────────────────────────────────────

@router.post("/add", response_model=AddMemoryResponse)
async def add_memory(
    request: AddMemoryRequest,
    store=Depends(get_v2_memory_store),
):
    """
    ADD a single memory (ADD-Only mode).
    
    This endpoint:
    - Extracts entities and time information
    - Stores to Qdrant + Neo4j
    - Skips entity resolution (fast)
    - Always returns ADD event
    """
    try:
        result = await store.add_memory(
            user_id=request.user_id,
            content=request.content,
            metadata=request.metadata,
            observation_date=request.observation_date,
        )
        
        return AddMemoryResponse(
            success=result.success,
            memory_id=result.memory_id,
            event=result.event.value if hasattr(result.event, 'value') else str(result.event),
            message=result.message,
        )
    except Exception as e:
        logger.error(f"V2 add_memory failed: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.post("/add-batch", response_model=AddMemoryBatchResponse)
async def add_memory_batch(
    request: AddMemoryBatchRequest,
    store=Depends(get_v2_memory_store),
):
    """
    ADD multiple memories in batch (ADD-Only mode).
    
    This endpoint:
    - Processes all memories in a single batch
    - Extracts entities using batch LLM call
    - Stores all memories without entity resolution
    - Returns results for each memory
    
    Expected memory format:
    ```json
    {
      "memories": [
        {
          "user_id": "user_001",
          "content": "我喜欢吃川菜",
          "metadata": {"source": "chat"}
        },
        {
          "user_id": "user_002",
          "content": "我住在上海",
          "metadata": {"source": "profile"}
        }
      ]
    }
    ```
    """
    import time
    
    try:
        start_time = time.time()
        
        results = await store.add_memory_batch(request.memories)
        
        elapsed = time.time() - start_time
        
        success_count = sum(1 for r in results if r.success)
        failed_count = len(results) - success_count
        
        return AddMemoryBatchResponse(
            total=len(results),
            success_count=success_count,
            failed_count=failed_count,
            overall_success=failed_count == 0,
            results=[
                AddMemoryResponse(
                    success=r.success,
                    memory_id=r.memory_id,
                    event=r.event.value if hasattr(r.event, 'value') else str(r.event),
                    message=r.message,
                )
                for r in results
            ],
            total_time_seconds=elapsed,
        )
    except Exception as e:
        logger.error(f"V2 add_memory_batch failed: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.get("/health")
async def health_check():
    """Health check for v2 API"""
    return {
        "status": "healthy",
        "version": "v2",
        "mode": "ADD-Only",
        "description": "Mem0 v3 style memory management"
    }
