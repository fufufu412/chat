"""
FastAPI Dependencies - Shared dependencies to avoid circular imports
"""
from core.memory_store import MemoryStore
from core.v2.memory_store import V2MemoryStore

# Global memory store instances
_memory_store: MemoryStore = None
_v2_memory_store: V2MemoryStore = None


def set_memory_store(store: MemoryStore):
    """Set the global memory store instance (v1)"""
    global _memory_store
    _memory_store = store


def set_v2_memory_store(store: V2MemoryStore):
    """Set the global v2 memory store instance (ADD-Only)"""
    global _v2_memory_store
    _v2_memory_store = store


async def get_memory_store() -> MemoryStore:
    """Dependency to get v1 memory store instance"""
    return _memory_store


async def get_v2_memory_store() -> V2MemoryStore:
    """Dependency to get v2 memory store instance (ADD-Only mode)"""
    return _v2_memory_store
