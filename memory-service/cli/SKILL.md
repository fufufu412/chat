---
name: >-
  memory-service-cli
description: >-
  Command-line interface for Memory Service - A CLI harness for managing long-term memories with vector search, knowledge graphs, and intelligent retrieval....
---

# memory-service-cli

A CLI harness for **Memory Service** - add, search, and manage long-term memories from the command line.

## Installation

This CLI is installed as part of the memory-service package:

```bash
cd memory-service
pip install -e .
```

**After installation, use the `memory` command:**

```bash
memory --help
memory add -u user_001 -c "I like Sichuan food"
memory search -u user_001 -q "my profession"
```

**Prerequisites:**
- Python 3.10+
- Neo4j database running
- Qdrant vector database running
- Redis cache running
- .env file configured with database credentials


## Usage

### Basic Commands

```bash
# Show help
memory --help

# Add a single memory
memory add -u user_001 -c "I like Sichuan food"

# Search memories
memory search -u user_001 -q "my food preferences"

# View database statistics
memory stats

# Batch add memories from JSON file
memory batch-add -f memories.json
```

### Direct Module Execution

```bash
# Without installation
python -m cli.memory_cli --help
python -m cli.memory_cli add -u user_001 -c "I live in Shanghai"
```


## Command Groups


### Memory Operations

Memory management: add, batch-add.

| Command | Description |
|---------|-------------|
| `add` | Add a single memory with optional metadata and observation date |
| `batch-add` | Batch add multiple memories from a JSON file |


### Search

Intelligent search with semantic understanding.

| Command | Description |
|---------|-------------|
| `search` | Semantic search with entity extraction and time decay |


### System

Database and system management.

| Command | Description |
|---------|-------------|
| `stats` | View database statistics (vectors, memories, entities) |
| `clear` | Clear all data from all databases (DANGEROUS!) |



## Examples


### Add a Single Memory

Add a memory with automatic entity and time extraction.

```bash
# Basic memory
memory add -u user_001 -c "I like Sichuan food"

# With observation date
memory add -u user_001 -c "I went to Beijing last month" -d "2026-03-15"

# With metadata
memory add -u user_001 -c "I work as a software engineer" -m '{"source": "profile"}'

# Pretty-print JSON output
memory add -u user_001 -c "I play basketball weekly" --pretty
```


### Search Memories

Semantic search with fusion scoring.

```bash
# Basic search
memory search -u user_001 -q "what do I like to eat"

# Limit results
memory search -u user_001 -q "my profession" -l 5

# Pretty-print JSON output
memory search -u user_001 -q "my hobbies" --pretty
```


### Batch Add Memories

Add multiple memories from a JSON file.

```bash
# Create memories.json
cat > memories.json << EOF
{
  "memories": [
    {"user_id": "user_001", "content": "I like spicy food"},
    {"user_id": "user_001", "content": "I live in Shanghai"},
    {"user_id": "user_001", "content": "I am a software engineer"},
    {"user_id": "user_002", "content": "I prefer Japanese cuisine"}
  ]
}
EOF

# Batch add
memory batch-add -f memories.json

# With JSON output
memory batch-add -f memories.json --pretty
```


### View Database Statistics

Check the current state of all databases.

```bash
memory stats
```

Output:
```
[INIT] Initializing storage layer...
[OK] Storage layer initialized
[STATS] Database statistics:
  Vectors: 15
  Memories: 12
  Entities: 8
```


### Clear All Data

⚠️ **WARNING**: This operation is irreversible!

```bash
memory clear
# You will be prompted for confirmation
```


## Output Formats

All commands support dual output modes:

- **Human-readable** (default): Formatted text with status prefixes
- **Machine-readable** (`--pretty` flag): Structured JSON for programmatic use

```bash
# Human output (default)
memory add -u user_001 -c "I like coffee"

# JSON output for agents
memory add -u user_001 -c "I like coffee" --pretty
```

**Status Prefixes:**
- `[INIT]` - Initialization messages
- `[OK]` - Success messages
- `[ERROR]` - Error messages
- `[WARN]` - Warning messages
- `[STATS]` - Statistics
- `[SEARCH]` - Search information
- `[RESULTS]` - Search results
- `[ID]` - Memory ID
- `[EVENT]` - Event type (ADD, UPDATE, DELETE)
- `[CLEAR]` - Data clearing operations


## For AI Agents

When using this CLI programmatically:

1. **Always use `--pretty` flag** for parseable JSON output
2. **Check return codes** - 0 for success, 1 for errors
3. **Parse stderr** for initialization and status messages
4. **Parse stdout** for structured results (when using `--pretty`)
5. **Use absolute paths** for all file operations (batch-add)
6. **Verify outputs exist** after add operations
7. **Initialize once** - the CLI caches database connections

### Example: Programmatic Usage

```python
import subprocess
import json

# Add memory
result = subprocess.run(
    ["memory", "add", "-u", "user_001", "-c", "I like coffee", "--pretty"],
    capture_output=True,
    text=True
)

if result.returncode == 0:
    # Parse JSON output from stdout
    output = json.loads(result.stdout)
    print(f"Memory ID: {output['memory_id']}")
else:
    # Check stderr for errors
    print(f"Error: {result.stderr}")
```


## Architecture

### Local Mode vs HTTP Mode

This CLI operates in **local mode** (direct Python module calls):

- **No HTTP service required** - directly connects to databases
- **Faster execution** - no network overhead
- **Suitable for scripting** - ideal for batch processing and automation
- **Single command**: `memory` (previously `memory-local`)


### Database Components

| Component | Technology | Purpose |
|-----------|-----------|---------|
| Vector Store | Qdrant | Semantic search with embeddings |
| Graph Store | Neo4j | Knowledge graph (entities & relationships) |
| Cache | Redis | Idempotency, identity caching |


### Memory Pipeline

```
User Input
  ↓
Pronoun Resolution (我 → actual name)
  ↓
Entity Extraction (LLM)
  ↓
Time Extraction (rule-based + LLM fallback)
  ↓
Embedding (Volcano ARK)
  ↓
Store to Qdrant + Neo4j
  ↓
Return Memory ID
```


## State Management

The CLI maintains:

- **Connection caching**: Database connections are reused within a single command
- **No persistent state**: Each command invocation is independent
- **Auto-cleanup**: Connections are properly closed after each operation


## Error Handling

Common errors and solutions:

| Error | Cause | Solution |
|-------|-------|----------|
| `[ERROR] Initialization failed` | Database not running | Start Neo4j, Qdrant, Redis |
| `[ERROR] Connection refused` | Wrong credentials | Check .env file |
| `[ERROR] Metadata must be valid JSON` | Invalid JSON format | Use proper JSON syntax |
| `[ERROR] JSON file must contain 'memories' field` | Wrong file format | Use correct structure |


## More Information

- Full documentation: See README.md in memory-service
- API documentation: See API.md in memory-service
- CLI usage guide: See docs/CLI_USAGE.md in memory-service
- Configuration: See .env.example in memory-service


## Version

1.0.0
