"""
Memory Service CLI - Command-line Interface Tools

Provides two CLI modes:
1. Local mode (memory_cli.py): Direct database access, no HTTP required
2. HTTP mode: REST API client (if available)

Usage:
    # After installation (pip install -e .)
    memory --help
    memory add -u user_001 -c "I like coffee"
    
    # Without installation
    python -m cli.memory_cli --help
    python -m cli.memory_cli add -u user_001 -c "content"

Modules:
    - memory_cli: Local mode CLI (direct Python module calls)
    - example_memories.json: Sample data for batch operations
"""
__version__ = "1.0.0"
__title__ = "Memory Service CLI"
__description__ = "Command-line interface for memory management"

__all__ = [
    "memory_cli",
]
