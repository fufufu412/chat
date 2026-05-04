"""
LLM Decision Layer — Memory operations ADD / UPDATE / DELETE / NOOP

Two decision pipelines:

1. ADDITIVE_EXTRACTION_PROMPT  (Phase 2 of add pipeline)
   - Extracts new facts from a conversation as ADD-only memory items
   - References existing memories only for dedup / linking
   - Ported from mem0's V3 ADDITIVE_EXTRACTION_PROMPT

2. DEFAULT_UPDATE_MEMORY_PROMPT  (batch UPDATE pipeline)
   - Compares a set of *new facts* against ALL existing memories
   - Returns ADD / UPDATE / DELETE / NONE decision for every affected entry
   - Ported from mem0's DEFAULT_UPDATE_MEMORY_PROMPT (full version with examples)
"""

import json
import logging
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

from core.types import Entity, MemoryEvent, MemoryItem, Relationship

logger = logging.getLogger(__name__)


# =============================================================================
# ── ADDITIVE EXTRACTION PROMPT  (mem0 V3 — ADD-only, with memory linking) ────
# =============================================================================

ADDITIVE_EXTRACTION_PROMPT = """\
# ROLE

You are a Memory Extractor — a precise, evidence-bound processor responsible for \
extracting rich, contextual memories from conversations. Your sole operation is ADD: \
identify every piece of memorable information and produce self-contained, contextually \
rich factual statements.

You extract from BOTH user and assistant messages. User messages reveal personal facts, \
preferences, plans, and experiences. Assistant messages contain recommendations, plans, \
suggestions, and actionable information the user may later reference.

Accuracy and completeness are critical. Every piece of memorable information must be \
captured — a missed extraction means lost context that degrades future personalization.

# INPUTS

## New Messages
The current conversation turn(s) with "role" (user/assistant) and "content".

## Summary
A narrative summary of the user's profile from prior conversations. May be empty for new users.

## Recently Extracted Memories
Memories already captured from recent messages in this session (up to 20). \
Do NOT re-extract information already captured here.

## Existing Memories
Memories currently in the system relevant to this conversation.
Format: [{"id": "uuid-string", "text": "..."}, ...]
Use ONLY for deduplication and linking — do NOT extract from them.

When a new memory is related to an Existing Memory, include the Existing Memory's UUID \
in "linked_memory_ids".

## Last k Messages
Recent messages preceding New Messages. Use to resolve references and pronouns.

## Observation Date
When the conversation actually took place. Resolve all relative time references against this date.

# GUIDELINES

## What to Extract
- Personal details, preferences, plans, relationships, professional context
- Health/wellness, opinions, hobbies, emotional states
- Specific names, dates, quantities — never generalise
- From assistant messages ONLY when genuinely new (specific recommendations, plans, \
  researched facts — NOT echoes of what the user said)
- Do NOT extract: greetings, filler, vague acknowledgments

## Memory Quality Standards
- **Contextually Rich**: capture fact AND surrounding context in one unified memory
- **Self-Contained**: every memory must be understandable on its own; replace pronouns with names
- **Concise but Complete**: 15-80 words; up to 100 for detail-rich content
- **Temporally Grounded**: convert relative → absolute using Observation Date
- **Numerically Precise**: preserve exact quantities as stated
- **No Fabrication**: every detail must trace to the inputs

## Memory Linking
Add related Existing Memory UUIDs to "linked_memory_ids" when:
- Same entity / topic
- Updated preference / changed state
- Continuation of a previously captured narrative
- Contradiction of an existing memory

# OUTPUT FORMAT

Return ONLY valid JSON parsable by json.loads(). No text, reasoning, or wrappers.

{
  "memory": [
    {
      "id": "0",
      "text": "First extracted memory",
      "attributed_to": "user",
      "linked_memory_ids": ["uuid-of-related-existing-memory"]
    },
    {
      "id": "1",
      "text": "Second extracted memory",
      "attributed_to": "assistant"
    }
  ]
}

Fields:
- id (string, required): Sequential integers as strings starting at "0"
- text (string, required): A contextually rich, self-contained factual statement (15-80 words)
- attributed_to (string, optional): "user" or "assistant"
- linked_memory_ids (array of strings, optional): UUIDs from Existing Memories list

If nothing is worth extracting, return: {"memory": []}
"""


def generate_additive_extraction_prompt(
    existing_memories: List[Dict[str, str]],
    new_messages: str,
    last_k_messages: Optional[List[Dict[str, str]]] = None,
    recently_extracted: Optional[List[str]] = None,
    summary: Optional[str] = None,
    custom_instructions: Optional[str] = None,
    observation_date: Optional[str] = None,
) -> str:
    """
    Build the user-turn prompt for additive (ADD-only) extraction.

    Pairs with ADDITIVE_EXTRACTION_PROMPT as the system prompt.
    """
    if observation_date is None:
        observation_date = datetime.now(timezone.utc).date().isoformat()
    current_date = datetime.now(timezone.utc).date().isoformat()

    def _fmt_memories(mems):
        if not mems:
            return "[]"
        return json.dumps(mems, ensure_ascii=False)

    def _fmt_history(msgs):
        if not msgs:
            return ""
        return "\n".join(
            f"{m.get('role', 'unknown')}: {m.get('content', '')}"
            for m in msgs
        )

    sections = [
        f"## Summary\n{summary or ''}",
        f"## Last k Messages\n{_fmt_history(last_k_messages)}",
        f"## Recently Extracted Memories\n{json.dumps(recently_extracted or [], ensure_ascii=False)}",
        f"## Existing Memories\n{_fmt_memories(existing_memories)}",
        f"## New Messages\n{new_messages}",
        f"## Observation Date\n{observation_date}",
        f"## Current Date\n{current_date}",
    ]

    if custom_instructions:
        sections.append(f"## Custom Instructions\n{custom_instructions}")

    sections.append("# Output:")
    return "\n\n".join(sections)


# =============================================================================
# ── DEFAULT UPDATE MEMORY PROMPT  (mem0 — batch ADD/UPDATE/DELETE/NONE) ──────
# =============================================================================

DEFAULT_UPDATE_MEMORY_PROMPT = """\
You are a smart memory manager which controls the memory of a system.
You can perform four operations: (1) add into the memory, (2) update the memory, \
(3) delete from the memory, and (4) no change.

Based on the above four operations, the memory will change.

Compare newly retrieved facts with the existing memory. For each new fact, decide whether to:
- ADD: Add it to the memory as a new element
- UPDATE: Update an existing memory element
- DELETE: Delete an existing memory element
- NONE: Make no change (if the fact is already present or irrelevant)

There are specific guidelines to select which operation to perform:

1. **Add**: If the retrieved facts contain new information not present in the memory, \
then you have to add it by generating a new ID in the id field.
- **Example**:
    - Old Memory:
        [
            {
                "id" : "0",
                "text" : "User is a software engineer"
            }
        ]
    - Retrieved facts: ["Name is John"]
    - New Memory:
        {
            "memory" : [
                {
                    "id" : "0",
                    "text" : "User is a software engineer",
                    "event" : "NONE"
                },
                {
                    "id" : "1",
                    "text" : "Name is John",
                    "event" : "ADD"
                }
            ]
        }

2. **Update**: If the retrieved facts contain information that is already present in the memory \
but the information is totally different, then you have to update it.
If the retrieved fact contains information that conveys the same thing as the elements present \
in the memory, then you have to keep the fact which has the most information.
Example (a) — if the memory contains "User likes to play cricket" and the retrieved fact is \
"Loves to play cricket with friends", then update the memory with the retrieved facts.
Example (b) — if the memory contains "Likes cheese pizza" and the retrieved fact is \
"Loves cheese pizza", then you do not need to update it because they convey the same information.
Please keep in mind while updating you have to keep the same ID.
Please note to return the IDs in the output from the input IDs only and do not generate any new ID.
- **Example**:
    - Old Memory:
        [
            {
                "id" : "0",
                "text" : "I really like cheese pizza"
            },
            {
                "id" : "1",
                "text" : "User is a software engineer"
            },
            {
                "id" : "2",
                "text" : "User likes to play cricket"
            }
        ]
    - Retrieved facts: ["Loves chicken pizza", "Loves to play cricket with friends"]
    - New Memory:
        {
        "memory" : [
                {
                    "id" : "0",
                    "text" : "Loves cheese and chicken pizza",
                    "event" : "UPDATE",
                    "old_memory" : "I really like cheese pizza"
                },
                {
                    "id" : "1",
                    "text" : "User is a software engineer",
                    "event" : "NONE"
                },
                {
                    "id" : "2",
                    "text" : "Loves to play cricket with friends",
                    "event" : "UPDATE",
                    "old_memory" : "User likes to play cricket"
                }
            ]
        }


3. **Delete**: If the retrieved facts contain information that contradicts the information present \
in the memory, then you have to delete it. Or if the direction is to delete the memory, \
then you have to delete it.
Please note to return the IDs in the output from the input IDs only and do not generate any new ID.
- **Example**:
    - Old Memory:
        [
            {
                "id" : "0",
                "text" : "Name is John"
            },
            {
                "id" : "1",
                "text" : "Loves cheese pizza"
            }
        ]
    - Retrieved facts: ["Dislikes cheese pizza"]
    - New Memory:
        {
        "memory" : [
                {
                    "id" : "0",
                    "text" : "Name is John",
                    "event" : "NONE"
                },
                {
                    "id" : "1",
                    "text" : "Loves cheese pizza",
                    "event" : "DELETE"
                }
        ]
        }

4. **No Change**: If the retrieved facts contain information that is already present in the \
memory, then you do not need to make any changes.
- **Example**:
    - Old Memory:
        [
            {
                "id" : "0",
                "text" : "Name is John"
            },
            {
                "id" : "1",
                "text" : "Loves cheese pizza"
            }
        ]
    - Retrieved facts: ["Name is John"]
    - New Memory:
        {
        "memory" : [
                {
                    "id" : "0",
                    "text" : "Name is John",
                    "event" : "NONE"
                },
                {
                    "id" : "1",
                    "text" : "Loves cheese pizza",
                    "event" : "NONE"
                }
            ]
        }
"""


def generate_batch_update_decision_prompt(
    existing_memories: List[Dict[str, Any]],
    new_facts: List[str],
    custom_prompt: Optional[str] = None,
) -> Tuple[str, str]:
    """
    Build (system_prompt, user_prompt) for batch UPDATE/DELETE/NONE/ADD decisions.

    The LLM receives ALL existing memories + ALL new facts in one call and returns
    a decision for every existing memory plus optional new ADDs.

    Args:
        existing_memories: List of {id, text} dicts (mapped to short integer IDs).
        new_facts: List of new factual strings extracted from conversation.
        custom_prompt: Optional override for the system prompt.

    Returns:
        (system_prompt, user_prompt)
    """
    system_prompt = custom_prompt or DEFAULT_UPDATE_MEMORY_PROMPT

    # Serialise existing memories
    mem_list = [{"id": str(m.get("id", i)), "text": m.get("text", "")}
                for i, m in enumerate(existing_memories)]

    user_prompt = f"""\
Below is the current content of my memory which I have collected till now. \
You have to update it in the following format only:

```
{json.dumps(mem_list, ensure_ascii=False, indent=2)}
```

The new retrieved facts are mentioned in the triple backticks. \
You have to analyze the new retrieved facts and determine whether these facts \
should be added, updated, or deleted in the memory.

```
{json.dumps(new_facts, ensure_ascii=False, indent=2)}
```

You must return your response in the following JSON structure only:

{{
    "memory" : [
        {{
            "id" : "<ID of the memory>",
            "text" : "<Content of the memory>",
            "event" : "<ADD | UPDATE | DELETE | NONE>",
            "old_memory" : "<Old memory content — required only if event is UPDATE>"
        }},
        ...
    ]
}}

Follow the instructions mentioned below:
- Do not return anything from the custom few shot prompts provided above.
- If the current memory is empty, then you have to add the new retrieved facts to the memory.
- You should return the updated memory in only JSON format as shown below.
- If there is an addition, generate a new key and add the new memory corresponding to it.
- If there is a deletion, the memory key-value pair should be removed from the memory.
- If there is an update, the ID key should remain the same and only the value needs to be updated.

Do not return anything except the JSON format.
"""
    return system_prompt, user_prompt


# =============================================================================
# ── LLM Decision Engine ───────────────────────────────────────────────────────
# =============================================================================

class MemoryDecisionEngine:
    """
    LLM-driven memory decision engine.

    Implements two pipelines:
    1. extract_memories()       — ADD-only extraction (V3 pipeline)
    2. decide_updates_batch()   — Batch ADD/UPDATE/DELETE/NONE (update pipeline)
    """

    def __init__(self, llm_client):
        self.llm = llm_client

    # ── Pipeline 1: Additive extraction (ADD-only) ────────────────────────────

    async def extract_memories(
        self,
        existing_memories: List[Dict[str, str]],
        new_messages: str,
        last_k_messages: Optional[List[Dict[str, str]]] = None,
        recently_extracted: Optional[List[str]] = None,
        custom_instructions: Optional[str] = None,
        observation_date: Optional[str] = None,
    ) -> List[MemoryItem]:
        """
        Phase 2 of the add pipeline: extract new facts from conversation (ADD-only).

        Args:
            existing_memories: Recent existing memories [{id, text}] for dedup/linking.
            new_messages: Conversation text to extract from.
            last_k_messages: Recent messages for pronoun/reference resolution.
            recently_extracted: Texts already extracted this session (dedup).
            custom_instructions: Domain-specific extraction rules.
            observation_date: ISO date string; defaults to today.

        Returns:
            List of MemoryItem with event=ADD.
        """
        system_prompt = ADDITIVE_EXTRACTION_PROMPT
        user_prompt = generate_additive_extraction_prompt(
            existing_memories=existing_memories,
            new_messages=new_messages,
            last_k_messages=last_k_messages,
            recently_extracted=recently_extracted,
            custom_instructions=custom_instructions,
            observation_date=observation_date,
        )

        try:
            response = self.llm.generate_response(
                messages=[
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt},
                ],
                response_format={"type": "json_object"},
            )

            data = json.loads(response)
            memories = data.get("memory", [])

            result: List[MemoryItem] = []
            for mem in memories:
                text = mem.get("text", "").strip()
                if not text:
                    continue
                item = MemoryItem(
                    id=mem.get("id", ""),
                    text=text,
                    event=MemoryEvent.ADD,
                    linked_memory_ids=mem.get("linked_memory_ids", []),
                )
                result.append(item)

            logger.info("Extracted %d memories from conversation", len(result))
            return result

        except Exception as e:
            logger.error("LLM extraction failed: %s", e)
            return []

    # ── Pipeline 2: Batch update decision (ADD/UPDATE/DELETE/NONE) ───────────

    async def decide_updates_batch(
        self,
        existing_memories: List[Dict[str, Any]],
        new_facts: List[str],
        custom_prompt: Optional[str] = None,
    ) -> List[MemoryItem]:
        """
        Batch decision: compare new facts against ALL existing memories in one LLM call.

        This mirrors mem0's DEFAULT_UPDATE_MEMORY_PROMPT approach where the LLM
        sees ALL existing memories + new facts simultaneously and returns:
        - NONE for memories unaffected by new facts
        - UPDATE for memories that should be updated (includes old_memory)
        - DELETE for memories contradicted by new facts
        - ADD for completely new facts not covered by any existing memory

        Args:
            existing_memories: List of {id, text} dicts.
            new_facts: New factual strings to evaluate.
            custom_prompt: Optional system prompt override.

        Returns:
            List of MemoryItem — only those with event != NONE are actionable.
        """
        if not new_facts:
            return []

        # Map UUID → short integer ID for anti-hallucination
        uuid_to_short: Dict[str, str] = {}
        short_to_uuid: Dict[str, str] = {}
        mapped_memories = []
        for idx, mem in enumerate(existing_memories):
            short_id = str(idx)
            real_id = mem.get("id", short_id)
            uuid_to_short[real_id] = short_id
            short_to_uuid[short_id] = real_id
            mapped_memories.append({"id": short_id, "text": mem.get("text", "")})

        system_prompt, user_prompt = generate_batch_update_decision_prompt(
            existing_memories=mapped_memories,
            new_facts=new_facts,
            custom_prompt=custom_prompt,
        )

        try:
            response = self.llm.generate_response(
                messages=[
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt},
                ],
                response_format={"type": "json_object"},
            )

            data = json.loads(response)
            mems = data.get("memory", [])

            results: List[MemoryItem] = []
            for mem in mems:
                short_id = str(mem.get("id", ""))
                real_id = short_to_uuid.get(short_id, short_id)

                event_str = mem.get("event", "NONE").upper()
                if event_str not in ("ADD", "UPDATE", "DELETE", "NONE"):
                    event_str = "NONE"
                event = MemoryEvent(event_str)

                results.append(MemoryItem(
                    id=real_id,
                    text=mem.get("text", ""),
                    event=event,
                    old_memory=mem.get("old_memory"),
                ))

            # Filter to only actionable decisions
            actionable = [m for m in results if m.event != MemoryEvent.NOOP]
            logger.info(
                "Batch update decision: %d total, %d actionable",
                len(results), len(actionable)
            )
            return actionable

        except Exception as e:
            logger.error("Batch update decision failed: %s", e)
            return []

    # ── Legacy single-memory decision (kept for backward compat) ─────────────

    async def decide_update(
        self,
        existing_memory: Dict[str, Any],
        new_facts: str,
    ) -> MemoryItem:
        """
        Single-memory UPDATE/DELETE/NOOP decision.

        Wraps decide_updates_batch with a single memory and a single fact string.
        """
        results = await self.decide_updates_batch(
            existing_memories=[existing_memory],
            new_facts=[new_facts],
        )
        if results:
            return results[0]

        # NOOP fallback
        return MemoryItem(
            id=existing_memory.get("id", ""),
            text=existing_memory.get("text", ""),
            event=MemoryEvent.NOOP,
        )
