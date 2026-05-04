"""
Configuration for Memory Service
"""
import os
from typing import Optional


class Config:
    # Neo4j
    NEO4J_URI: str = os.getenv("NEO4J_URI", "bolt://192.168.126.128:7687")
    NEO4J_USER: str = os.getenv("NEO4J_USER", "neo4j")
    NEO4J_PASSWORD: str = os.getenv("NEO4J_PASSWORD", "12345678")

    # Qdrant
    QDRANT_HOST: str = os.getenv("QDRANT_HOST", "192.168.126.128")
    QDRANT_PORT: int = int(os.getenv("QDRANT_PORT", "6333"))

    # Redis
    REDIS_HOST: str = os.getenv("REDIS_HOST", "192.168.126.128")
    REDIS_PORT: int = int(os.getenv("REDIS_PORT", "6379"))
    REDIS_PASSWORD: Optional[str] = os.getenv("REDIS_PASSWORD", None)

    # LLM
    LLM_API_KEY: Optional[str] = os.getenv("LLM_API_KEY")
    LLM_BASE_URL: Optional[str] = os.getenv("LLM_BASE_URL")
    LLM_MODEL: str = os.getenv("LLM_MODEL", "MinMax-M2.7")

    # Embedding (Volcano / Doubao)
    ARK_API_KEY: Optional[str] = os.getenv("ARK_API_KEY")
    EMBEDDING_MODEL: str = os.getenv("EMBEDDING_MODEL", "doubao-embedding-vision-251215")
    EMBEDDING_DIM: int = int(os.getenv("EMBEDDING_DIM", "2048"))

    # Service
    SERVICE_HOST: str = os.getenv("SERVICE_HOST", "0.0.0.0")
    SERVICE_PORT: int = int(os.getenv("SERVICE_PORT", "8000"))

    # Collection names
    QDRANT_COLLECTION_MEMORIES: str = "memories"
    QDRANT_COLLECTION_ENTITIES: str = "entities"


config = Config()
