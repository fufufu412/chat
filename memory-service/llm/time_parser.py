"""
Time Expression Parser - Uses LLM to parse natural language time expressions
"""
import json
import logging
from datetime import datetime, timezone
from typing import Any, Dict

logger = logging.getLogger(__name__)

TIME_PARSING_SYSTEM_PROMPT = """
你是一个时间表达式解析专家。你的任务是将自然语言时间表达式转换为标准的 ISO 8601 datetime 格式。

支持的时间表达式类型：

1. 相对时间：
   - "现在"、"当前" → 当前时间
   - "昨天"、"前天"、"上周"、"上个月"、"去年"
   - "3天前"、"2周前"、"半年前"、"一年前"
   - "最近"、"近期" → 7天前
   - "不久前" → 30天前

2. 绝对时间：
   - "2024年1月1日"、"2024-01-01"
   - "2024年初"、"2024年中"、"2024年底"
   - "2024年春天"、"2024年夏天"、"2024年秋天"、"2024年冬天"
   - "今年"、"去年"、"明年"

3. 模糊时间：
   - "很久以前" → 1年前
   - "很早之前" → 2年前
   - "过去" → 30天前

请返回 JSON 格式：
{
  "parsed_datetime": "ISO 8601 格式 (如 2024-01-01T00:00:00Z)",
  "confidence": 0.0-1.0 的置信度,
  "reasoning": "简要说明解析理由",
  "relative_description": "人类可读的相对时间描述 (如 '3个月前', '去年')"
}

规则：
1. 如果没有指定具体时间，默认使用当天的 00:00:00 UTC
2. 相对时间基于当前时间计算（当前时间：{current_time}）
3. 置信度：
   - 0.9-1.0: 明确的绝对时间（如 "2024-01-01"）
   - 0.7-0.9: 明确的相对时间（如 "3天前"）
   - 0.5-0.7: 模糊时间（如 "很久以前"）
   - <0.5: 无法解析或非常模糊
"""

TIME_PARSING_USER_TEMPLATE = """时间表达式：{time_expression}

请解析该时间表达式，返回 JSON 格式。"""


class TimeExpressionParser:
    """LLM-based time expression parser"""

    def __init__(self, llm_client):
        self.llm = llm_client

    def parse(self, time_expression: str) -> Dict[str, Any]:
        """
        Parse natural language time expression to ISO datetime.

        Args:
            time_expression: Natural language time expression

        Returns:
            Dict with:
            - parsed_datetime: ISO 8601 datetime string
            - confidence: Confidence score (0-1)
            - reasoning: LLM reasoning
            - relative_description: Human-readable description
        """
        try:
            current_time = datetime.now(timezone.utc).isoformat()
            system_prompt = TIME_PARSING_SYSTEM_PROMPT.format(current_time=current_time)
            user_prompt = TIME_PARSING_USER_TEMPLATE.format(time_expression=time_expression)

            response = self.llm.generate_response(
                messages=[
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt},
                ],
                response_format={"type": "json_object"},
            )

            # Extract JSON from response (handle markdown code blocks)
            json_str = response.strip()
            if json_str.startswith("```"):
                # Remove markdown code block
                lines = json_str.split("\n")
                json_lines = []
                for line in lines:
                    if line.strip().startswith("```"):
                        continue
                    json_lines.append(line)
                json_str = "\n".join(json_lines)
            
            # Parse JSON response
            parsed_data = json.loads(json_str)

            # Validate required fields
            if "parsed_datetime" not in parsed_data:
                logger.warning("Missing parsed_datetime in LLM response")
                return self._default_parse(time_expression)

            # Ensure all fields present
            parsed_data.setdefault("confidence", 0.5)
            parsed_data.setdefault("reasoning", "")
            parsed_data.setdefault("relative_description", "")
            parsed_data["original_expression"] = time_expression

            logger.info(
                f"Time parsed: '{time_expression}' → {parsed_data['parsed_datetime']} "
                f"(confidence={parsed_data['confidence']:.2f})"
            )

            return parsed_data

        except Exception as e:
            logger.error(f"Time parsing failed: {e}, falling back to default")
            return self._default_parse(time_expression)

    def _default_parse(self, time_expression: str) -> Dict[str, Any]:
        """Fallback parsing when LLM fails"""
        from datetime import timedelta

        now = datetime.now(timezone.utc)
        
        # Simple keyword-based parsing
        time_map = {
            "现在": (now, 1.0, "当前时间"),
            "当前": (now, 1.0, "当前时间"),
            "今天": (now.replace(hour=0, minute=0, second=0), 0.9, "今天"),
            "昨天": (now - timedelta(days=1), 0.9, "昨天"),
            "前天": (now - timedelta(days=2), 0.9, "前天"),
            "上周": (now - timedelta(weeks=1), 0.8, "1周前"),
            "上个月": (now - timedelta(days=30), 0.8, "1个月前"),
            "去年": (now.replace(year=now.year - 1), 0.8, "1年前"),
            "最近": (now - timedelta(days=7), 0.7, "7天前"),
            "近期": (now - timedelta(days=7), 0.7, "7天前"),
            "不久前": (now - timedelta(days=30), 0.6, "30天前"),
            "很久以前": (now - timedelta(days=365), 0.5, "1年前"),
            "很早之前": (now - timedelta(days=730), 0.5, "2年前"),
            "过去": (now - timedelta(days=30), 0.6, "30天前"),
        }

        for keyword, (dt, confidence, description) in time_map.items():
            if keyword in time_expression:
                return {
                    "parsed_datetime": dt.isoformat(),
                    "confidence": confidence,
                    "reasoning": f"Fallback: detected keyword '{keyword}'",
                    "relative_description": description,
                    "original_expression": time_expression,
                }

        # Default to now
        return {
            "parsed_datetime": now.isoformat(),
            "confidence": 0.3,
            "reasoning": "Fallback: could not parse, using current time",
            "relative_description": "当前时间",
            "original_expression": time_expression,
        }
