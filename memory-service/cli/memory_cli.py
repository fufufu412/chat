"""
Memory Service CLI - Local Mode (Direct Python Module Calls, No HTTP Required)

Features:
- Direct calls to Memory Store core logic
- No HTTP service startup needed
- Suitable for scripting, batch processing, offline usage

Usage:
    python -m cli.memory_cli_local add -u user_001 -c "I like Sichuan food"
    python -m cli.memory_cli_local search -u user_001 -q "my profession"
    python -m cli.memory_cli_local batch-add -f memories.json
"""
import click
import asyncio
import json
import sys
import os
from datetime import datetime

# 添加项目根目录到 Python 路径
project_root = os.path.dirname(os.path.dirname(__file__))
sys.path.insert(0, project_root)


# ── 工具函数 ────────────────────────────────────────────────────────────────

def print_json(data, indent=2):
    """Pretty print JSON"""
    click.echo(json.dumps(data, indent=indent, ensure_ascii=False))


def format_time(seconds):
    """Format time duration"""
    if seconds < 1:
        return f"{seconds*1000:.0f}ms"
    return f"{seconds:.2f}s"


def run_async(coro):
    """Run async function"""
    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)
    try:
        return loop.run_until_complete(coro)
    finally:
        loop.close()


# ── 初始化 Memory Store ─────────────────────────────────────────────────────

_memory_store_cache = {}

def get_memory_store(use_v1=False):
    """
    Initialize Memory Store (local mode, no HTTP required)

    Args:
        use_v1: If True, return V1 MemoryStore (with search capability)
                If False, return V2 MemoryStore (ADD-Only)
    """
    # Use cache to avoid re-initialization
    cache_key = 'v1_store' if use_v1 else 'v2_store'
    if cache_key in _memory_store_cache:
        return _memory_store_cache[cache_key]

    try:
        click.echo("[INIT] Initializing storage layer...", err=True)

        # Load environment variables
        from pathlib import Path
        from dotenv import load_dotenv
        env_path = Path(project_root) / ".env"
        load_dotenv(env_path)

        # Import config
        from config import config

        # Suppress Redis deprecation warnings
        import warnings
        warnings.filterwarnings('ignore', message='.*retry_on_timeout.*')

        # Initialize Redis
        from storage.redis_store import RedisStore
        redis_store = RedisStore(
            host=config.REDIS_HOST,
            port=config.REDIS_PORT,
            password=config.REDIS_PASSWORD,
        )

        # Initialize Graph Store (Neo4j)
        from storage.graph_store import GraphStore
        graph_store = GraphStore(
            uri=config.NEO4J_URI,
            user=config.NEO4J_USER,
            password=config.NEO4J_PASSWORD
        )

        # Initialize Vector Store (Qdrant)
        from storage.vector_store import VectorStore
        vector_store = VectorStore(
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

        # Initialize Embedding model
        from llm.embeddings import VolcanoEmbedder
        embedding_model = VolcanoEmbedder(
            model=config.EMBEDDING_MODEL,
            api_key=config.ARK_API_KEY
        )

        # Initialize entity and time extractors
        from llm.extractor import EntityExtractor
        from llm.time_extractor import TimeExtractor

        entity_extractor = EntityExtractor(llm_client)
        time_extractor = TimeExtractor(llm_client)

        if use_v1:
            # Create V1 Memory Store (with search capability)
            from core.memory_store import MemoryStore
            store = MemoryStore(
                vector_store=vector_store,
                graph_store=graph_store,
                embedding_model=embedding_model,
                llm_client=llm_client,
                redis_store=redis_store,
            )
            cache_key = 'v1_store'
        else:
            # Create V2 Memory Store (ADD-Only)
            from core.v2.memory_store import V2MemoryStore
            store = V2MemoryStore(
                vector_store=vector_store,
                graph_store=graph_store,
                embedding_model=embedding_model,
                time_extractor=time_extractor,
                entity_extractor=entity_extractor,
                redis_store=redis_store,
            )
            cache_key = 'v2_store'

        # Cache stores
        _memory_store_cache[cache_key] = store
        _memory_store_cache['redis'] = redis_store
        _memory_store_cache['graph'] = graph_store
        _memory_store_cache['vector'] = vector_store

        click.echo("[OK] Storage layer initialized", err=True)

        return store

    except Exception as e:
        click.echo(f"[ERROR] Initialization failed: {str(e)}", err=True)
        import traceback
        click.echo(traceback.format_exc(), err=True)
        raise SystemExit(1)


def cleanup_stores():
    """Clean up resources"""
    if 'redis' in _memory_store_cache:
        try:
            _memory_store_cache['redis'].close()
        except:
            pass
    if 'graph' in _memory_store_cache:
        try:
            _memory_store_cache['graph'].close()
        except:
            pass


# ── CLI 命令组 ─────────────────────────────────────────────────────────────

@click.group()
@click.version_option(version="1.0.0", prog_name="memory-cli-local")
def cli():
    """Memory Service CLI (Local Mode) - Direct Python Module Calls

    No HTTP service required, operates directly on databases.

    Examples:
        python -m cli.memory_cli_local add -u user_001 -c "I like Sichuan food"
        python -m cli.memory_cli_local search -u user_001 -q "my profession"
        python -m cli.memory_cli_local batch-add -f memories.json
        python -m cli.memory_cli_local stats
    """
    pass


# ── 记忆管理命令 ───────────────────────────────────────────────────────────

@cli.command()
@click.option('--user-id', '-u', required=True, help='User ID')
@click.option('--content', '-c', required=True, help='Memory content')
@click.option('--metadata', '-m', default=None, help='Metadata as JSON string')
@click.option('--observation-date', '-d', default=None, help='Observation date (ISO format)')
@click.option('--pretty', is_flag=True, help='Pretty-print JSON output')
def add(user_id, content, metadata, observation_date, pretty):
    """Add a single memory (local mode)

    Examples:
        python -m cli.memory_cli_local add -u user_001 -c "I like Sichuan food"
        python -m cli.memory_cli_local add -u user_001 -c "I went to Beijing last month" -d "2026-03-15"
    """
    try:
        # Parse metadata
        meta_dict = {}
        if metadata:
            try:
                meta_dict = json.loads(metadata)
            except json.JSONDecodeError:
                click.echo("[ERROR] Metadata must be valid JSON", err=True)
                raise SystemExit(1)

        # Initialize store
        store = get_memory_store()

        # Execute add
        start_time = datetime.now()

        result = run_async(
            store.add_memory(
                user_id=user_id,
                content=content,
                metadata=meta_dict,
                observation_date=observation_date
            )
        )

        elapsed = (datetime.now() - start_time).total_seconds()

        # Output results
        click.echo(f"[OK] Memory added successfully (elapsed: {format_time(elapsed)})")
        click.echo(f"[ID] Memory ID: {result.memory_id}")
        click.echo(f"[EVENT] Event type: {result.event}")

        if pretty:
            click.echo()
            print_json({
                "success": result.success,
                "memory_id": result.memory_id,
                "event": str(result.event),
                "message": result.message
            })

        # 清理资源
        cleanup_stores()

    except SystemExit:
        raise
    except Exception as e:
        click.echo(f"❌ 错误：{str(e)}", err=True)
        import traceback
        click.echo(traceback.format_exc(), err=True)
        cleanup_stores()
        raise SystemExit(1)


@cli.command('batch-add')
@click.option('--file', '-f', required=True, type=click.Path(exists=True), help='Path to JSON file')
@click.option('--pretty', is_flag=True, help='Pretty-print JSON output')
def batch_add(file, pretty):
    """Batch add memories (local mode)

    JSON file format:
    {
        "memories": [
            {"user_id": "user_001", "content": "I like Sichuan food"},
            {"user_id": "user_001", "content": "I live in Shanghai"}
        ]
    }

    Example:
        python -m cli.memory_cli_local batch-add -f memories.json
    """
    try:
        # Read file
        with open(file, 'r', encoding='utf-8') as f:
            data = json.load(f)

        if 'memories' not in data:
            click.echo("[ERROR] JSON file must contain 'memories' field", err=True)
            raise SystemExit(1)

        # Initialize store
        store = get_memory_store()

        # Execute batch add
        start_time = datetime.now()

        results = run_async(
            store.add_memory_batch(data['memories'])
        )

        elapsed = (datetime.now() - start_time).total_seconds()

        # Statistics
        success_count = sum(1 for r in results if r.success)
        failed_count = len(results) - success_count

        click.echo(f"[OK] Batch add completed (elapsed: {format_time(elapsed)})")
        click.echo(f"[STATS] Total: {len(results)} | Success: {success_count} | Failed: {failed_count}")

        if failed_count > 0:
            click.echo(f"\n[WARN] Failed memories:")
            for r in results:
                if not r.success:
                    click.echo(f"  - {r.message}")

        if pretty:
            click.echo()
            print_json({
                "total": len(results),
                "success_count": success_count,
                "failed_count": failed_count,
                "total_time_seconds": elapsed
            })

        # 清理资源
        cleanup_stores()

    except SystemExit:
        raise
    except Exception as e:
        click.echo(f"❌ 错误：{str(e)}", err=True)
        import traceback
        click.echo(traceback.format_exc(), err=True)
        cleanup_stores()
        raise SystemExit(1)


# ── 搜索命令 ────────────────────────────────────────────────────────────────

@cli.command()
@click.option('--user-id', '-u', required=True, help='User ID')
@click.option('--query', '-q', required=True, help='Search query')
@click.option('--limit', '-l', default=10, help='Number of results (default: 10)')
@click.option('--pretty', is_flag=True, help='Pretty-print JSON output')
def search(user_id, query, limit, pretty):
    """Semantic search (local mode)

    Examples:
        python -m cli.memory_cli_local search -u user_001 -q "my profession"
        python -m cli.memory_cli_local search -u user_001 -q "how did Zhang San meet Li Si" -l 5
    """
    try:
        # Initialize store (V1 has search capability)
        store = get_memory_store(use_v1=True)

        # Execute search
        start_time = datetime.now()

        results = run_async(
            store.search_memories(
                user_id=user_id,
                query=query,
                limit=limit,
                current_only=True
            )
        )

        elapsed = (datetime.now() - start_time).total_seconds()

        # Output results
        click.echo(f"[SEARCH] Search completed (elapsed: {format_time(elapsed)}, results: {len(results)})")

        if results:
            click.echo(f"\n[RESULTS] Search results:")
            for i, result in enumerate(results, 1):
                score = result.score
                text = result.text
                click.echo(f"  {i}. [{score:.4f}] {text}")

                # Show entities
                if hasattr(result, 'entities') and result.entities:
                    entities = [e.name for e in result.entities[:3]]
                    click.echo(f"     Entities: {', '.join(entities)}")

                # Show time info
                if hasattr(result, 'valid_from') and result.valid_from:
                    click.echo(f"     Time: {result.valid_from}")
        else:
            click.echo("  (no results)")

        if pretty:
            click.echo()
            print_json({
                "total": len(results),
                "results": [
                    {
                        "memory_id": r.memory_id,
                        "text": r.text,
                        "score": r.score,
                        "entities": [{"name": e.name, "type": e.type} for e in r.entities] if hasattr(r, 'entities') else [],
                        "valid_from": r.valid_from if hasattr(r, 'valid_from') else None
                    }
                    for r in results
                ]
            })

        # 清理资源
        cleanup_stores()

    except SystemExit:
        raise
    except Exception as e:
        click.echo(f"❌ 错误：{str(e)}", err=True)
        import traceback
        click.echo(traceback.format_exc(), err=True)
        cleanup_stores()
        raise SystemExit(1)


# ── 系统命令 ───────────────────────────────────────────────────────────────

@cli.command()
def stats():
    """View database statistics (local mode)"""
    try:
        store = get_memory_store()

        click.echo("[STATS] Database statistics:")

        # Qdrant stats
        try:
            vector_store = _memory_store_cache.get('vector')
            if vector_store:
                collection_info = vector_store.client.get_collection(
                    vector_store.collection_name
                )
                points_count = collection_info.points_count if hasattr(collection_info, 'points_count') else 0
                click.echo(f"  Vectors: {points_count}")
            else:
                click.echo(f"  Vectors: N/A")
        except Exception as e:
            click.echo(f"  Vectors: unavailable ({str(e)})")

        # Neo4j stats
        try:
            graph_store = _memory_store_cache.get('graph')
            if graph_store:
                with graph_store.driver.session() as session:
                    # Count memories
                    memory_result = session.run("MATCH (m:Memory) RETURN count(m) as count")
                    memory_count = memory_result.single()["count"]

                    # Count entities
                    entity_result = session.run("MATCH (e:Entity) RETURN count(e) as count")
                    entity_count = entity_result.single()["count"]

                    click.echo(f"  Memories: {memory_count}")
                    click.echo(f"  Entities: {entity_count}")
            else:
                click.echo(f"  Memories/Entities: N/A")
        except Exception as e:
            click.echo(f"  Memories/Entities: unavailable ({str(e)})")

        # 清理资源
        cleanup_stores()

    except SystemExit:
        raise
    except Exception as e:
        click.echo(f"[ERROR] {str(e)}", err=True)
        import traceback
        click.echo(traceback.format_exc(), err=True)
        cleanup_stores()
        raise SystemExit(1)


@cli.command()
def clear():
    """Clear all data (DANGEROUS!)"""
    if not click.confirm('[WARN] Are you sure you want to clear all data? This cannot be undone!'):
        click.echo("Cancelled")
        return

    try:
        store = get_memory_store()

        click.echo("[CLEAR] Clearing data...")

        # Clear Neo4j
        with store.graph_store.driver.session() as session:
            session.run("MATCH (n) DETACH DELETE n")
        click.echo("  [OK] Neo4j cleared")

        # Clear Qdrant
        store.vector_store.client.delete_collection(
            store.vector_store.collection_name
        )
        store.vector_store._ensure_collection()
        click.echo("  [OK] Qdrant cleared")

        # Clear Redis
        store.redis_store.client.flushdb()
        click.echo("  [OK] Redis cleared")

        click.echo("\n[OK] All data cleared")

        # 清理资源
        cleanup_stores()

    except SystemExit:
        raise
    except Exception as e:
        click.echo(f"❌ 错误：{str(e)}", err=True)
        import traceback
        click.echo(traceback.format_exc(), err=True)
        cleanup_stores()
        raise SystemExit(1)


# ── 启动 CLI ───────────────────────────────────────────────────────────────

if __name__ == '__main__':
    cli()
