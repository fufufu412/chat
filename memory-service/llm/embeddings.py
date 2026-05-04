"""
Embedding Model implementations
"""
import logging
import os
from typing import Any, Dict, List, Optional, Union

logger = logging.getLogger(__name__)


class BaseEmbedder:
    """Base embedding model interface"""

    def embed(self, text: str) -> List[float]:
        """Embed a single text"""
        raise NotImplementedError

    def embed_batch(self, texts: List[str]) -> List[List[float]]:
        """Embed multiple texts"""
        raise NotImplementedError


class OpenAIEmbedder(BaseEmbedder):
    """OpenAI embedding model"""

    def __init__(
        self,
        model: str = "text-embedding-3-small",
        api_key: Optional[str] = None,
        dimensions: int = 1536
    ):
        self.model = model
        self.dimensions = dimensions

        try:
            from openai import OpenAI
            self.client = OpenAI(api_key=api_key)
        except ImportError:
            logger.warning("OpenAI SDK not installed")
            self.client = None

    def embed(self, text: str) -> List[float]:
        """Embed a single text"""
        if self.client is None:
            return self._mock_embedding(self.dimensions)

        try:
            response = self.client.embeddings.create(
                model=self.model,
                input=text,
                dimensions=self.dimensions
            )
            return response.data[0].embedding
        except Exception as e:
            logger.error(f"Embedding error: {e}")
            raise

    def embed_batch(self, texts: List[str]) -> List[List[float]]:
        """Embed multiple texts"""
        if self.client is None:
            return [self._mock_embedding(self.dimensions) for _ in texts]

        try:
            response = self.client.embeddings.create(
                model=self.model,
                input=texts,
                dimensions=self.dimensions
            )
            return [item.embedding for item in response.data]
        except Exception as e:
            logger.error(f"Batch embedding error: {e}")
            raise

    @staticmethod
    def _mock_embedding(dimensions: int) -> List[float]:
        """Generate a mock embedding for testing"""
        import random
        return [random.random() for _ in range(dimensions)]


class VolcanoEmbedder(BaseEmbedder):
    """Volcano Engine (doubao) multimodal embedding model"""

    def __init__(
        self,
        model: str = "doubao-embedding-vision-251215",
        api_key: Optional[str] = None
    ):
        self.model = model
        self.api_key = api_key or os.environ.get("ARK_API_KEY")

        try:
            from volcenginesdkarkruntime import Ark
            self.client = Ark()
        except ImportError:
            logger.warning("Volcano SDK not installed")
            self.client = None

    def embed(self, text: str) -> List[float]:
        """Embed a single text"""
        if self.client is None:
            return self._mock_embedding(2048)

        try:
            response = self.client.multimodal_embeddings.create(
                model=self.model,
                input=[{"type": "text", "text": text}]
            )
            # response.data is a MultimodalEmbedding object with .data list inside
            data = response.data
            if hasattr(data, 'embedding'):
                return data.embedding
            elif hasattr(data, '__iter__') and not isinstance(data, str):
                items = list(data)
                if items and hasattr(items[0], 'embedding'):
                    return items[0].embedding
                elif items:
                    return list(items[0])
            return list(data)
        except Exception as e:
            logger.error(f"Volcano embedding error: {e}")
            raise

    def _embed_single_with_retry(self, text: str) -> List[float]:
        """Embed a single text with retry logic for 429 errors.
        
        Args:
            text: Text to embed
            
        Returns:
            Embedding vector
        """
        from tenacity import retry, stop_after_attempt, wait_exponential, retry_if_exception_type
        import httpx
        
        @retry(
            stop=stop_after_attempt(3),
            wait=wait_exponential(multiplier=1, min=2, max=10),
            retry=retry_if_exception_type((httpx.HTTPStatusError, Exception)),
            reraise=True
        )
        def _embed():
            response = self.client.multimodal_embeddings.create(
                model=self.model,
                input=[{"type": "text", "text": text}]
            )
            
            # Parse response: Item #0 is ("embedding", [vector])
            data_list = list(response.data)
            if data_list:
                item0 = data_list[0]
                if isinstance(item0, tuple) and len(item0) == 2:
                    # Structure: ("embedding", [vector])
                    return item0[1]
                elif hasattr(item0, 'embedding'):
                    return item0.embedding
                elif isinstance(item0, list):
                    return item0
            
            raise ValueError(f"Failed to parse embedding response")
        
        return _embed()
    
    def embed_batch(self, texts: List[str]) -> List[List[float]]:
        """Embed multiple texts with batching and concurrency.
        
        Strategy:
        - Split texts into batches of 5
        - Use ThreadPoolExecutor for concurrent API calls
        - Retry on 429 errors with exponential backoff
        
        Args:
            texts: List of text strings to embed
            
        Returns:
            List of embedding vectors, one per input text
        """
        if self.client is None:
            return [self._mock_embedding(2048) for _ in texts]
        
        if not texts:
            return []
        
        # Configuration
        BATCH_SIZE = 5  # Number of concurrent requests per batch
        MAX_WORKERS = 5  # ThreadPoolExecutor workers
        
        all_embeddings = [None] * len(texts)
        
        # Process in batches
        for batch_start in range(0, len(texts), BATCH_SIZE):
            batch_end = min(batch_start + BATCH_SIZE, len(texts))
            batch_indices = range(batch_start, batch_end)
            batch_texts = [texts[i] for i in batch_indices]
            
            logger.info(
                "Processing batch %d-%d (%d texts)",
                batch_start, batch_end - 1, len(batch_texts)
            )
            
            # Concurrent embedding within batch
            from concurrent.futures import ThreadPoolExecutor, as_completed
            
            with ThreadPoolExecutor(max_workers=MAX_WORKERS) as executor:
                # Submit all tasks
                future_to_idx = {
                    executor.submit(self._embed_single_with_retry, text): idx
                    for idx, text in zip(batch_indices, batch_texts)
                }
                
                # Collect results
                for future in as_completed(future_to_idx):
                    idx = future_to_idx[future]
                    try:
                        embedding = future.result()
                        all_embeddings[idx] = embedding
                    except Exception as e:
                        logger.error(f"Failed to embed text at index {idx}: {e}")
                        raise
        
        logger.info(
            "Batch embedded %d texts successfully",
            len(all_embeddings)
        )
        
        return all_embeddings

    def embed_image(self, image_url: str) -> List[float]:
        """Embed an image URL"""
        if self.client is None:
            return self._mock_embedding(2048)

        try:
            response = self.client.multimodal_embeddings.create(
                model=self.model,
                input=[{"type": "image_url", "image_url": {"url": image_url}}]
            )
            if hasattr(response.data[0], 'embedding'):
                return response.data[0].embedding
            return list(response.data[0])
        except Exception as e:
            logger.error(f"Volcano image embedding error: {e}")
            raise

    def embed_text_image(self, text: str, image_url: str) -> List[float]:
        """Embed text + image together"""
        if self.client is None:
            return self._mock_embedding(2048)

        try:
            response = self.client.multimodal_embeddings.create(
                model=self.model,
                input=[
                    {"type": "text", "text": text},
                    {"type": "image_url", "image_url": {"url": image_url}}
                ]
            )
            # Return combined embedding (average of both)
            embeddings = []
            for item in response.data:
                if hasattr(item, 'embedding'):
                    embeddings.append(item.embedding)
                else:
                    embeddings.append(list(item))

            if len(embeddings) == 2:
                return [(e1 + e2) / 2 for e1, e2 in zip(embeddings[0], embeddings[1])]
            return embeddings[0]
        except Exception as e:
            logger.error(f"Volcano text+image embedding error: {e}")
            raise

    @staticmethod
    def _mock_embedding(dimensions: int) -> List[float]:
        """Generate a mock embedding for testing"""
        import random
        return [random.random() for _ in range(dimensions)]


class LocalEmbedder(BaseEmbedder):
    """Local embedding model (Nomic, etc.)"""

    def __init__(
        self,
        base_url: str = "http://localhost:11434/v1",
        model: str = "nomic-embed-text"
    ):
        self.base_url = base_url
        self.model = model

        try:
            from openai import OpenAI
            self.client = OpenAI(base_url=base_url, api_key="not-needed")
        except ImportError:
            self.client = None

    def embed(self, text: str) -> List[float]:
        """Embed a single text"""
        if self.client is None:
            return OpenAIEmbedder._mock_embedding(768)

        try:
            response = self.client.embeddings.create(
                model=self.model,
                input=text
            )
            return response.data[0].embedding
        except Exception as e:
            logger.error(f"Local embedding error: {e}")
            raise

    def embed_batch(self, texts: List[str]) -> List[List[float]]:
        """Embed multiple texts"""
        if self.client is None:
            return [OpenAIEmbedder._mock_embedding(768) for _ in texts]

        try:
            response = self.client.embeddings.create(
                model=self.model,
                input=texts
            )
            return [item.embedding for item in response.data]
        except Exception as e:
            logger.error(f"Local batch embedding error: {e}")
            raise


# Default embedder - use Volcano for multimodal
DefaultEmbedder = VolcanoEmbedder
