"""
Memory Service - Long-term Memory Management System

A FastAPI-based memory service with:
- Vector search (Qdrant)
- Knowledge graph (Neo4j)
- Semantic caching with Trie fuzzy matching
- FastText intent recognition
- Continuous learning system

Modules:
    - config: Application configuration and settings
    - dependencies: FastAPI dependency injection
    - main: FastAPI application entry point
    - api: REST API endpoints (v1, v2, continuous_learning)
    - core: Core business logic (memory_store, scoring, semantic_cache)
    - storage: Database connectors (vector_store, graph_store, redis_store)
    - llm: LLM clients and utilities (embeddings, extractor, intent recognition)
    - cli: Command-line interface tools
    - middleware: FastAPI middlewares (error collector)

Usage:
    from config import config
    from core.memory_store import MemoryStore
    from storage.vector_store import VectorStore
    from llm.embeddings import VolcanoEmbedder
"""

# Package metadata
__title__ = "Memory Service"
__version__ = "1.0.0"
__description__ = "Long-term Memory Management System with Vector Search and Knowledge Graph"
__author__ = "Memory Service Team"

# Explicit exports for better IDE support
# These imports help static analyzers understand the module structure
__all__ = [
    # Configuration
    "config",
    "dependencies",
    
    # Core modules
    "core",
    "storage",
    "llm",
    "api",
    "cli",
    "middleware",
]

# Note: Actual imports should be done in application code, not here.
# This file exists primarily for:
# 1. Marking this directory as a Python package
# 2. Providing IDE hints for static analysis
# 3. Documenting the module structure