"""
Search Intent Recognizer - Uses LLM to detect multi-hop query intent
"""
import json
import logging
from typing import Any, Dict, Optional

logger = logging.getLogger(__name__)

INTENT_RECOGNITION_SYSTEM_PROMPT = """
你是一个搜索意图识别专家。你的任务是分析用户的自然语言查询，判断是否包含多跳关系查询意图。

多跳查询特征：
- 询问实体之间的关系链（如"小明的朋友的朋友"）
- 询问通过中间实体到达目标的路径（如"摩尔怎么认识小红"）
- 使用关系链词汇（朋友、同事、同学、室友、认识、通过...等）
- 询问间接关系（如"A和B是什么关系"、"A和B之间有联系吗"）

非多跳查询特征：
- 直接询问实体属性（如"摩尔喜欢什么"、"小明在哪里工作"）
- 简单的事实查询（如"张三的爱好"）
- 语义匹配查询（如"谁喜欢打篮球"）

请分析查询并返回 JSON 格式：
{
  "intent_type": "semantic" | "multi-hop" | "both",
  "source_entity": "识别的起始实体（如果是多跳）",
  "target_entity": "识别的目标实体（如果是多跳，可选）",
  "hops": 推断的跳数（1-5），
  "confidence": 0.0-1.0 的置信度,
  "reasoning": "简要说明判断理由"
}

规则：
1. intent_type:
   - "multi-hop": 明确的关系链查询（如"朋友的朋友"）
   - "both": 既包含关系链又包含属性查询
   - "semantic": 普通的语义搜索

2. 跳数推断：
   - "朋友" = 1 跳
   - "朋友的朋友" = 2 跳
   - "朋友的同事的同学" = 3 跳
   - 以此类推

3. 实体提取：
   - source_entity: 查询的起点人物/实体
   - target_entity: 如果明确指定了终点，则提取；否则为 null

4. 置信度：
   - 0.9-1.0: 非常明确的多跳查询
   - 0.7-0.9: 较明确的多跳查询
   - 0.5-0.7: 可能是多跳查询
   - <0.5: 不太可能是多跳查询
"""

INTENT_RECOGNITION_USER_TEMPLATE = """查询：{query}

请分析该查询的意图，返回 JSON 格式。"""


class IntentRecognizer:
    """LLM-based search intent recognizer"""

    def __init__(self, llm_client):
        self.llm = llm_client

    def recognize(self, query: str) -> Dict[str, Any]:
        """
        Recognize search intent from user query.

        Args:
            query: User's natural language query

        Returns:
            Dict with intent information:
            - intent_type: "semantic", "multi-hop", or "both"
            - source_entity: Extracted source entity
            - target_entity: Extracted target entity (optional)
            - hops: Detected hop count
            - confidence: Confidence score (0-1)
            - reasoning: LLM reasoning
        """
        try:
            user_prompt = INTENT_RECOGNITION_USER_TEMPLATE.format(query=query)

            response = self.llm.generate_response(
                messages=[
                    {"role": "system", "content": INTENT_RECOGNITION_SYSTEM_PROMPT},
                    {"role": "user", "content": user_prompt},
                ],
                response_format={"type": "json_object"},
            )

            # Parse JSON response
            intent_data = json.loads(response)

            # Validate required fields
            if "intent_type" not in intent_data:
                logger.warning("Missing intent_type in LLM response, defaulting to semantic")
                return self._default_intent(query)

            # Ensure all fields present
            intent_data.setdefault("source_entity", None)
            intent_data.setdefault("target_entity", None)
            intent_data.setdefault("hops", 2)
            intent_data.setdefault("confidence", 0.5)
            intent_data.setdefault("reasoning", "")

            logger.info(
                f"Intent recognized: type={intent_data['intent_type']}, "
                f"source={intent_data['source_entity']}, hops={intent_data['hops']}, "
                f"confidence={intent_data['confidence']:.2f}"
            )

            return intent_data

        except Exception as e:
            logger.error(f"Intent recognition failed: {e}, falling back to semantic")
            return self._default_intent(query)

    def _default_intent(self, query: str) -> Dict[str, Any]:
        """Fallback intent when LLM fails"""
        # Simple heuristic: check for multi-hop keywords
        multihop_keywords = [
            "朋友的朋友", "同事的朋友", "同学的朋友",
            "朋友的朋友的朋友", "怎么认识", "什么关系",
            "通过.*认识", "间接关系", "几层关系"
        ]

        import re
        for keyword in multihop_keywords:
            if re.search(keyword, query):
                return {
                    "intent_type": "multi-hop",
                    "source_entity": None,
                    "target_entity": None,
                    "hops": 2,
                    "confidence": 0.6,
                    "reasoning": "Fallback: detected multi-hop keywords"
                }

        return {
            "intent_type": "semantic",
            "source_entity": None,
            "target_entity": None,
            "hops": 0,
            "confidence": 0.5,
            "reasoning": "Fallback: no multi-hop keywords detected"
        }
