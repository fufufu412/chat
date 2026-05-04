"""
LLM Client implementations
"""
import logging
import os
from typing import Any, Dict, List, Optional
import json

logger = logging.getLogger(__name__)


class BaseLLMClient:
    """Base LLM client interface"""

    def generate_response(
        self,
        messages: List[Dict[str, str]],
        response_format: Optional[Dict[str, Any]] = None
    ) -> str:
        """Generate LLM response"""
        raise NotImplementedError


class OpenAIClient(BaseLLMClient):
    """OpenAI-compatible LLM client"""

    def __init__(
        self,
        api_key: Optional[str] = None,
        base_url: Optional[str] = None,
        model: str = "gpt-4o-mini"
    ):
        self.api_key = api_key or os.getenv("OPENAI_API_KEY", "dummy-key")
        self.base_url = base_url or os.getenv("LLM_BASE_URL", "https://api.openai.com/v1")
        self.model = model

        try:
            from openai import OpenAI
            self.client = OpenAI(api_key=self.api_key, base_url=self.base_url)
        except ImportError:
            logger.warning("OpenAI SDK not installed, using mock client")
            self.client = None

    def generate_response(
        self,
        messages: List[Dict[str, str]],
        response_format: Optional[Dict[str, Any]] = None
    ) -> str:
        """Generate response using OpenAI API"""
        if self.client is None:
            return self._mock_response(messages)

        try:
            logger.info(f"LLM request - model: {self.model}, base_url: {self.base_url}")

            # Build request kwargs
            kwargs = {
                "model": self.model,
                "messages": messages,
                "temperature": 0.1
            }

            # Add response_format if provided
            if response_format:
                kwargs["response_format"] = response_format

            response = self.client.chat.completions.create(**kwargs)
            content = response.choices[0].message.content

            # MiniMax reasoning models wrap output in <think>...</think>
            import re
            # Strip <think>…</think> blocks
            clean = re.sub(r"<think>.*?</think>", "", content, flags=re.DOTALL)
            clean = re.sub(r"<think>", "", clean)  # unclosed tag fallback
            clean = clean.strip()

            # Only extract JSON when caller explicitly expects JSON output
            if response_format and response_format.get("type") == "json_object":
                json_match = re.search(r'\{[\s\S]*\}', clean or content)
                if json_match:
                    return json_match.group(0)

            return clean or content
        except Exception as e:
            logger.error(f"OpenAI API error: {e}")
            raise

    def _mock_response(self, messages: List[Dict[str, str]]) -> str:
        """Mock response for testing without API key"""
        last_message = messages[-1]["content"] if messages else ""

        # Simple mock - just echo back relevant parts
        if "extract" in last_message.lower():
            return json.dumps({
                "memory": [
                    {
                        "id": "0",
                        "text": "Mock extracted memory from: " + last_message[:50],
                        "event": "ADD",
                        "linked_memory_ids": []
                    }
                ]
            })
        elif "update" in last_message.lower() or "delete" in last_message.lower():
            return json.dumps({
                "memory": [
                    {
                        "id": "0",
                        "text": last_message[:50],
                        "event": "NOOP"
                    }
                ]
            })
        return json.dumps({"memory": []})


class AnthropicClient(BaseLLMClient):
    """Anthropic Claude client"""

    def __init__(
        self,
        api_key: str,
        model: str = "claude-sonnet-4-20250514"
    ):
        self.api_key = api_key
        self.model = model

        try:
            from anthropic import Anthropic
            self.client = Anthropic(api_key=api_key)
        except ImportError:
            logger.warning("Anthropic SDK not installed, using mock client")
            self.client = None

    def generate_response(
        self,
        messages: List[Dict[str, str]],
        response_format: Optional[Dict[str, Any]] = None
    ) -> str:
        """Generate response using Anthropic API"""
        if self.client is None:
            return self._mock_response(messages)

        try:
            response = self.client.messages.create(
                model=self.model,
                max_tokens=1024,
                messages=messages
            )
            return response.content[0].text
        except Exception as e:
            logger.error(f"Anthropic API error: {e}")
            raise

    def _mock_response(self, messages: List[Dict[str, str]]) -> str:
        """Mock response for testing"""
        return json.dumps({"memory": []})


class LocalLLMClient(BaseLLMClient):
    """Local LLM client (Ollama, LM Studio, etc.)"""

    def __init__(
        self,
        base_url: str = "http://localhost:11434/v1",
        model: str = "llama3"
    ):
        self.base_url = base_url
        self.model = model

        try:
            from openai import OpenAI
            self.client = OpenAI(base_url=base_url, api_key="not-needed")
        except ImportError:
            self.client = None

    def generate_response(
        self,
        messages: List[Dict[str, str]],
        response_format: Optional[Dict[str, Any]] = None
    ) -> str:
        """Generate response using local LLM"""
        if self.client is None:
            return json.dumps({"memory": []})

        try:
            response = self.client.chat.completions.create(
                model=self.model,
                messages=messages,
                temperature=0.1
            )
            return response.choices[0].message.content
        except Exception as e:
            logger.error(f"Local LLM error: {e}")
            raise
