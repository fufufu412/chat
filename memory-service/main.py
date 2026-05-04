"""
Memory Service FastAPI Entry Point
"""
import logging
import os
from contextlib import asynccontextmanager
from pathlib import Path

from dotenv import load_dotenv
from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

# Load .env file
env_path = Path(__file__).parent / ".env"
load_dotenv(env_path)

from api.v1.router import api_router
from api.v2.endpoints import router as v2_add_router
from api.v2.search import router as v2_search_router
from config import config
from core.async_utils import shutdown_executor
from core.memory_store import MemoryStore
from core.v2.memory_store import V2MemoryStore
from dependencies import set_memory_store, set_v2_memory_store
from storage.graph_store import GraphStore
from storage.redis_store import RedisStore
from storage.vector_store import VectorStore

# Configure logging
logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s - %(name)s - %(levelname)s - %(message)s"
)
logger = logging.getLogger(__name__)


# Global instances (initialized on startup)
_memory_store: MemoryStore = None
_v2_memory_store: V2MemoryStore = None
_graph_store: GraphStore = None
_vector_store: VectorStore = None
_redis_store: RedisStore = None


@asynccontextmanager
async def lifespan(app: FastAPI):
    """Startup and shutdown events"""
    global _memory_store, _v2_memory_store, _graph_store, _vector_store, _redis_store

    # Startup
    logger.info("Initializing Memory Service...")

    # Initialize Redis cache
    _redis_store = RedisStore(
        host=config.REDIS_HOST,
        port=config.REDIS_PORT,
        password=config.REDIS_PASSWORD,
    )

    # Initialize stores
    _graph_store = GraphStore(
        uri=config.NEO4J_URI,
        user=config.NEO4J_USER,
        password=config.NEO4J_PASSWORD
    )

    _vector_store = VectorStore(
        host=config.QDRANT_HOST,
        port=config.QDRANT_PORT,
        embedding_dim=config.EMBEDDING_DIM,
        collection_name=config.QDRANT_COLLECTION_MEMORIES
    )

    # Initialize LLM client
    from llm.clients import OpenAIClient
    llm_client = OpenAIClient(
        api_key=config.LLM_API_KEY,
        base_url=config.LLM_BASE_URL,
        model=config.LLM_MODEL
    )

    # Initialize embedding model
    from llm.embeddings import VolcanoEmbedder
    embedding_model = VolcanoEmbedder(
        model=config.EMBEDDING_MODEL,
        api_key=config.ARK_API_KEY
    )

    # Initialize v1 MemoryStore (with entity resolution)
    _memory_store = MemoryStore(
        vector_store=_vector_store,
        graph_store=_graph_store,
        embedding_model=embedding_model,
        llm_client=llm_client,
        redis_store=_redis_store,
    )

    # Initialize v2 MemoryStore (ADD-Only, no entity resolution)
    from llm.extractor import EntityExtractor
    from llm.time_extractor import TimeExtractor
    
    entity_extractor = EntityExtractor(llm_client)
    time_extractor = TimeExtractor(llm_client)  # Pass llm_client for LLM fallback
    
    _v2_memory_store = V2MemoryStore(
        vector_store=_vector_store,
        graph_store=_graph_store,
        embedding_model=embedding_model,
        time_extractor=time_extractor,
        entity_extractor=entity_extractor,
        redis_store=_redis_store,
    )

    # Set global dependencies
    set_memory_store(_memory_store)
    set_v2_memory_store(_v2_memory_store)

    logger.info("Memory Service initialized successfully (v1 + v2 ADD-Only)")

    yield

    # Shutdown
    logger.info("Shutting down Memory Service...")
    if _graph_store:
        _graph_store.close()
    if _redis_store:
        _redis_store.close()
    
    # Shutdown thread pool executor
    shutdown_executor()
    logger.info("Thread pool executor shut down")


app = FastAPI(
    title="Memory Service",
    description="V3 Long-term Memory Service with LLM-driven decisions",
    version="1.0.0",
    lifespan=lifespan
)

# CORS
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

# Include API routers
app.include_router(api_router, prefix="/api/v1")
app.include_router(v2_add_router)  # v2 add router already has /api/v2/memory prefix
app.include_router(v2_search_router)  # v2 search router


@app.get("/health")
async def health():
    """Health check endpoint"""
    redis_ok = _redis_store.health_check() if _redis_store else False
    return {
        "status": "healthy",
        "service": "memory-service",
        "version": "1.1.0",
        "redis": "connected" if redis_ok else "disconnected",
    }


@app.get("/")
async def root():
    """Root endpoint"""
    return {
        "service": "Memory Service",
        "docs": "/docs",
        "health": "/health"
    }
