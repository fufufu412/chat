"""
Time Expression Extractor

Extracts temporal information from memory text using LLM.
Converts natural language time expressions to ISO datetime format.
"""
import logging
import re
from datetime import datetime, timedelta
from typing import Optional

from tenacity import retry, stop_after_attempt, wait_exponential, retry_if_exception_type

logger = logging.getLogger(__name__)

# ── Time extraction prompt ─────────────────────────────────────────────────────
TIME_EXTRACTION_SYSTEM_PROMPT = """\
你是一个时间信息提取专家。从文本中提取时间信息并转换为标准格式。

任务：
1. 识别文本中所有时间表达式（如"上个月"、"3月份"、"昨天"、"2024年初"等）
2. 将时间表达式转换为 ISO 8601 datetime 格式
3. 如果文本包含多个时间，选择最相关的那个（通常是描述事件发生的时间）
4. 如果文本没有明确时间信息，返回 null

当前时间: {current_time}

输出格式（JSON）：
{
  "has_time": true/false,
  "time_expression": "原始时间表达式",
  "parsed_datetime": "ISO datetime 或 null",
  "confidence": 0.0-1.0,
  "reasoning": "提取推理过程"
}

时间解析规则：
- "上个月" → 当前时间减去1个月
- "3月份" → 今年3月1日
- "昨天" → 当前时间减去1天
- "去年" → 当前时间减去1年
- "2024年初" → 2024-01-01
- 如果没有时间信息，has_time=false, parsed_datetime=null

示例 1：
文本: "摩尔上个月去了北京出差"
输出:
{
  "has_time": true,
  "time_expression": "上个月",
  "parsed_datetime": "2026-03-20T00:00:00",
  "confidence": 0.8,
  "reasoning": "文本包含明确的时间表达式'上个月'，相对于当前时间2026-04-20，上个月是2026年3月"
}

示例 2：
文本: "张三是一名软件工程师"
输出:
{
  "has_time": false,
  "time_expression": null,
  "parsed_datetime": null,
  "confidence": 0.0,
  "reasoning": "文本描述的是一个持续的状态，没有明确的时间信息"
}

示例 3：
文本: "摩尔在2025年12月参加了比赛"
输出:
{
  "has_time": true,
  "time_expression": "2025年12月",
  "parsed_datetime": "2025-12-01T00:00:00",
  "confidence": 1.0,
  "reasoning": "文本包含明确的绝对时间'2025年12月'"
}
"""

TIME_EXTRACTION_USER_TEMPLATE = """\
文本: {input_text}

请提取时间信息："""

# ── Batch time extraction prompt ─────────────────────────────────────────────
TIME_EXTRACTION_BATCH_TEMPLATE = """\
请批量提取以下 {count} 条文本中的时间信息。

当前时间: {current_time}

文本列表:
{input_texts}

请以 JSON 数组格式返回，每个元素对应一条文本的提取结果：
[
  {{
    "index": 0,
    "has_time": true/false,
    "time_expression": "原始时间表达式",
    "parsed_datetime": "ISO datetime 或 null",
    "confidence": 0.0-1.0,
    "reasoning": "提取推理过程"
  }},
  ...
]

时间解析规则：
- "上个月" → 当前时间减去1个月
- "3月份" → 今年3月1日
- "昨天" → 当前时间减去1天
- "去年" → 当前时间减去1年
- "2024年初" → 2024-01-01
- 如果没有时间信息，has_time=false, parsed_datetime=null"""


class TimeExtractor:
    """
    Extract time information from memory text using LLM.
    
    Returns:
        - has_time: whether time info was found
        - parsed_datetime: ISO datetime string or None
        - confidence: extraction confidence (0-1)
    """

    # Batch processing limits
    MAX_BATCH_SIZE = 20  # Maximum texts per batch
    MAX_BATCH_TOKENS = 8000  # Approximate token limit

    def __init__(self, llm_client):
        self.llm = llm_client
        # Compile time expression patterns for fast matching
        self.time_patterns = [
            r'昨天|今天|明天|前天|后天|大前天|大后天',
            r'上[个周月年]|下[个周月年]|这[个周月年]|本[周月年]',
            r'\d{4}年\d{1,2}月\d{0,2}日?',
            r'\d{1,2}月份?',
            r'去年|今年|明年|前年|后年|往年|来[年岁]',
            r'上[半一]?年|下[半一]?年',
            r'上半[年月]|下半[年月]',
            r'年初|年尾|年底|年头|年中',
            r'月初|月末|月底|月初|月中',
            r'周[一二三四五六日末]|星期[一二三四五六日]',
            r'刚刚|刚才|现在|目前|当前|此刻',
            r'最近|近[几半]?[天周月年]|前[几半]?[天周月年]',
            r'以前|以后|之前|之后|前后',
            r'凌晨|早上|早晨|上午|中午|下午|傍晚|晚上|深夜|半夜',
        ]
        self.compiled_patterns = [re.compile(p) for p in self.time_patterns]

    def _has_time_expression(self, text: str) -> bool:
        """Fast rule-based check for time expressions."""
        return any(p.search(text) for p in self.compiled_patterns)
    
    def _keyword_extract(self, text: str, current_time: datetime) -> dict:
        """Quick keyword-based time extraction for common patterns."""
        # Yesterday/Today/Tomorrow
        if '昨天' in text:
            dt = (current_time - timedelta(days=1)).replace(hour=0, minute=0, second=0)
            return {
                "has_time": True,
                "time_expression": "昨天",
                "parsed_datetime": dt.isoformat(),
                "confidence": 0.9,
                "reasoning": "Keyword match: 昨天"
            }
        if '今天' in text:
            dt = current_time.replace(hour=0, minute=0, second=0)
            return {
                "has_time": True,
                "time_expression": "今天",
                "parsed_datetime": dt.isoformat(),
                "confidence": 0.9,
                "reasoning": "Keyword match: 今天"
            }
        if '前天' in text:
            dt = (current_time - timedelta(days=2)).replace(hour=0, minute=0, second=0)
            return {
                "has_time": True,
                "time_expression": "前天",
                "parsed_datetime": dt.isoformat(),
                "confidence": 0.85,
                "reasoning": "Keyword match: 前天"
            }
        
        # Last week/month/year
        if '上周' in text:
            dt = (current_time - timedelta(weeks=1)).replace(hour=0, minute=0, second=0)
            return {
                "has_time": True,
                "time_expression": "上周",
                "parsed_datetime": dt.isoformat(),
                "confidence": 0.8,
                "reasoning": "Keyword match: 上周"
            }
        if '上个月' in text:
            # Approximate: 30 days ago
            dt = (current_time - timedelta(days=30)).replace(hour=0, minute=0, second=0)
            return {
                "has_time": True,
                "time_expression": "上个月",
                "parsed_datetime": dt.isoformat(),
                "confidence": 0.75,
                "reasoning": "Keyword match: 上个月"
            }
        if '去年' in text:
            dt = current_time.replace(year=current_time.year - 1, month=1, day=1)
            return {
                "has_time": True,
                "time_expression": "去年",
                "parsed_datetime": dt.isoformat(),
                "confidence": 0.8,
                "reasoning": "Keyword match: 去年"
            }
        
        return {
            "has_time": False,
            "time_expression": None,
            "parsed_datetime": None,
            "confidence": 0.0,
            "reasoning": "No keyword match"
        }
    
    def extract(
        self,
        text: str,
        current_time: Optional[datetime] = None,
    ) -> dict:
        """
        Extract time information from text.
        
        Args:
            text: Memory text to analyze
            current_time: Reference time (defaults to now)
            
        Returns:
            Dict with has_time, parsed_datetime, confidence, reasoning
        """
        if not text or not text.strip():
            return {
                "has_time": False,
                "time_expression": None,
                "parsed_datetime": None,
                "confidence": 0.0,
                "reasoning": "Empty text",
            }

        current_time = current_time or datetime.now()
        current_time_str = current_time.isoformat()

        try:
            # Build prompts
            system_prompt = TIME_EXTRACTION_SYSTEM_PROMPT.replace(
                "{current_time}", current_time_str
            )
            user_prompt = TIME_EXTRACTION_USER_TEMPLATE.replace(
                "{input_text}", text
            )

            # Call LLM
            response = self.llm.generate_response(
                messages=[
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt},
                ],
                response_format={"type": "json_object"},
            )

            # Parse JSON response
            import json
            
            # Handle Markdown code blocks
            json_str = response.strip()
            if json_str.startswith("```"):
                lines = json_str.split("\n")
                json_lines = []
                for line in lines:
                    if line.strip().startswith("```"):
                        continue
                    json_lines.append(line)
                json_str = "\n".join(json_lines)

            parsed_data = json.loads(json_str)

            # Validate required fields
            has_time = parsed_data.get("has_time", False)
            parsed_datetime = parsed_data.get("parsed_datetime")
            confidence = parsed_data.get("confidence", 0.0)
            reasoning = parsed_data.get("reasoning", "")
            time_expression = parsed_data.get("time_expression")

            # Validate parsed_datetime format
            if has_time and parsed_datetime:
                try:
                    # Try to parse and re-format to ensure valid ISO format
                    datetime.fromisoformat(parsed_datetime)
                except ValueError as e:
                    logger.warning(
                        "Invalid datetime format from LLM: %s (error: %s)",
                        parsed_datetime, e
                    )
                    has_time = False
                    parsed_datetime = None
                    confidence = 0.0

            return {
                "has_time": has_time,
                "time_expression": time_expression,
                "parsed_datetime": parsed_datetime,
                "confidence": confidence,
                "reasoning": reasoning,
            }

        except Exception as e:
            logger.error("Time extraction failed: %s", e)
            return {
                "has_time": False,
                "time_expression": None,
                "parsed_datetime": None,
                "confidence": 0.0,
                "reasoning": f"Error: {str(e)}",
            }

    def extract_with_fallback(
        self,
        text: str,
        current_time: Optional[datetime] = None,
    ) -> dict:
        """
        Extract time with keyword-based fallback if LLM fails.
        """
        result = self.extract(text, current_time)
        
        # If LLM failed or low confidence, try keyword matching
        if not result["has_time"] or result["confidence"] < 0.3:
            keyword_result = self._keyword_fallback(text, current_time)
            if keyword_result["has_time"]:
                logger.debug(
                    "Time extraction fallback succeeded for text[:50]='%s'",
                    text[:50]
                )
                return keyword_result

        return result

    def extract_batch(
        self,
        texts: list[str],
        current_time: Optional[datetime] = None,
    ) -> list[dict]:
        """
        Batch extract time information from multiple texts.
        
        Optimized strategy:
        1. Fast rule-based check: skip texts without time expressions
        2. Keyword extraction for common patterns (yesterday, today, etc.)
        3. LLM call only for texts with time expressions but no keyword match
        
        This is MUCH more efficient than calling LLM for all texts.
        
        Args:
            texts: List of memory texts to analyze
            current_time: Reference time (defaults to now)
            
        Returns:
            List of dicts with has_time, parsed_datetime, confidence, reasoning
        """
        if not texts:
            return []
        
        # Validate batch size
        if len(texts) > self.MAX_BATCH_SIZE:
            raise ValueError(
                f"Batch size {len(texts)} exceeds maximum {self.MAX_BATCH_SIZE}. "
                f"Please split into smaller batches."
            )
        
        current_time = current_time or datetime.now()
        
        # Step 1: Fast rule-based filtering
        texts_with_time = []
        texts_needing_llm = []
        results = [None] * len(texts)
        
        for idx, text in enumerate(texts):
            if not self._has_time_expression(text):
                # No time expression found, skip LLM
                results[idx] = {
                    "index": idx,
                    "has_time": False,
                    "time_expression": None,
                    "parsed_datetime": None,
                    "confidence": 0.0,
                    "reasoning": "Rule-based: no time expression detected"
                }
            else:
                # Has time expression, try keyword extraction first
                keyword_result = self._keyword_extract(text, current_time)
                if keyword_result["has_time"]:
                    # Keyword match successful
                    results[idx] = {
                        "index": idx,
                        **keyword_result
                    }
                else:
                    # Need LLM for complex time expressions
                    texts_needing_llm.append((idx, text))
        
        # Step 2: LLM extraction only for texts that need it
        if texts_needing_llm:
            logger.info(
                "Batch time extraction: %d texts total, %d skipped (no time), %d keyword matched, %d need LLM",
                len(texts),
                sum(1 for r in results if r and not r["has_time"]),
                sum(1 for r in results if r and r["has_time"]),
                len(texts_needing_llm)
            )
            
            try:
                # Call LLM with retry
                llm_results = self._batch_extract_with_retry(texts_needing_llm, current_time)
                
                # Map LLM results back to original indices
                for item in llm_results:
                    orig_idx = item.get("index", 0)
                    if orig_idx < len(texts_needing_llm):
                        actual_idx = texts_needing_llm[orig_idx][0]
                        
                        has_time = item.get("has_time", False)
                        parsed_datetime = item.get("parsed_datetime")
                        confidence = item.get("confidence", 0.0)
                        reasoning = item.get("reasoning", "")
                        time_expression = item.get("time_expression")
                        
                        # Validate datetime format
                        if has_time and parsed_datetime:
                            try:
                                datetime.fromisoformat(parsed_datetime)
                            except ValueError as e:
                                logger.warning(
                                    "Invalid datetime format from LLM: %s (error: %s)",
                                    parsed_datetime, e
                                )
                                has_time = False
                                parsed_datetime = None
                                confidence = 0.0
                        
                        results[actual_idx] = {
                            "index": actual_idx,
                            "has_time": has_time,
                            "time_expression": time_expression,
                            "parsed_datetime": parsed_datetime,
                            "confidence": confidence,
                            "reasoning": reasoning,
                        }
            except Exception as e:
                logger.error("Batch time extraction LLM failed: %s", e)
                raise  # Re-raise exception - no silent fallback
        
        # Fill any remaining None results
        for idx in range(len(texts)):
            if results[idx] is None:
                results[idx] = {
                    "index": idx,
                    "has_time": False,
                    "time_expression": None,
                    "parsed_datetime": None,
                    "confidence": 0.0,
                    "reasoning": "Default: no time info"
                }
        
        logger.info(
            "Batch time extraction completed: %d texts, %d with time info",
            len(texts),
            sum(1 for r in results if r["has_time"])
        )
        
        return results

    def _keyword_fallback(
        self,
        text: str,
        current_time: Optional[datetime] = None,
    ) -> dict:
        """Simple keyword-based time extraction fallback."""
        current_time = current_time or datetime.now()
        
        time_keywords = {
            "现在": (current_time, 0.9, "当前时间"),
            "当前": (current_time, 0.9, "当前时间"),
            "今天": (current_time.replace(hour=0, minute=0, second=0), 0.8, "今天"),
            "昨天": (current_time - timedelta(days=1), 0.8, "昨天"),
            "上周": (current_time - timedelta(weeks=1), 0.7, "1周前"),
            "上个月": (current_time - timedelta(days=30), 0.7, "1个月前"),
            "去年": (current_time.replace(year=current_time.year - 1), 0.7, "1年前"),
            "最近": (current_time - timedelta(days=7), 0.6, "7天前"),
        }

        for keyword, (dt, conf, desc) in time_keywords.items():
            if keyword in text:
                return {
                    "has_time": True,
                    "time_expression": keyword,
                    "parsed_datetime": dt.isoformat(),
                    "confidence": conf,
                    "reasoning": f"Fallback: detected keyword '{keyword}'",
                }

        return {
            "has_time": False,
            "time_expression": None,
            "parsed_datetime": None,
            "confidence": 0.0,
            "reasoning": "No time keywords found",
        }

    @retry(
        stop=stop_after_attempt(3),
        wait=wait_exponential(multiplier=1, min=2, max=10),
        retry=retry_if_exception_type(Exception),
        reraise=True
    )
    def _batch_extract_with_retry(
        self,
        texts_needing_llm: list,
        current_time: datetime,
    ) -> list:
        """
        Batch extract time with retry logic.
        
        Args:
            texts_needing_llm: List of (index, text) tuples
            current_time: Reference time
            
        Returns:
            List of parsed JSON results
            
        Raises:
            Exception: If all retries fail
        """
        import json
        
        # Build input texts with indices
        input_texts = "\n".join([
            f"[{i}] {text}" for i, (idx, text) in enumerate(texts_needing_llm)
        ])
        
        # Build prompt
        user_prompt = TIME_EXTRACTION_BATCH_TEMPLATE.format(
            count=len(texts_needing_llm),
            current_time=current_time.isoformat(),
            input_texts=input_texts
        )
        
        # Call LLM (ONE call for all texts needing LLM)
        response = self.llm.generate_response(
            messages=[
                {"role": "system", "content": TIME_EXTRACTION_SYSTEM_PROMPT.replace(
                    "{current_time}", current_time.isoformat()
                )},
                {"role": "user", "content": user_prompt},
            ],
            response_format={"type": "json_object"},
        )
        
        # Parse JSON response
        json_str = response.strip()
        if json_str.startswith("```"):
            lines = json_str.split("\n")
            json_lines = [l for l in lines if not l.strip().startswith("```")]
            json_str = "\n".join(json_lines)
        
        # Try to extract JSON from response
        try:
            parsed_array = json.loads(json_str)
            if isinstance(parsed_array, dict):
                # Try to find array in dict
                for key in ["results", "data", "items"]:
                    if key in parsed_array and isinstance(parsed_array[key], list):
                        parsed_array = parsed_array[key]
                        break
                else:
                    parsed_array = [parsed_array]
        except json.JSONDecodeError:
            # Try to extract JSON array with regex
            json_match = re.search(r'\[\s*\{.*\}\s*\]', json_str, re.DOTALL)
            if json_match:
                json_str = json_match.group(0)
                parsed_array = json.loads(json_str)
            else:
                raise ValueError(f"Cannot find JSON in LLM response: {json_str[:200]}")
        
        if not isinstance(parsed_array, list):
            raise ValueError(f"Expected JSON array, got {type(parsed_array)}")
        
        logger.info(
            "Batch time extraction LLM call successful: %d results",
            len(parsed_array)
        )
        
        return parsed_array
