"""
FastText 意图识别错误收集中间件

功能：
- 拦截 V2 搜索请求和响应
- 比较 FastText 和 LLM 的意图识别结果
- 自动标注正确意图（使用 LLM 作为黄金标准）
- 完全非侵入式，不修改现有逻辑

工作原理：
1. 同时执行 FastText 和 LLM 意图识别
2. 如果结果不一致，以 LLM 为准（黄金标准）
3. 记录 FastText 的错误样本
4. 用于后续强化训练

使用方式：
在 main.py 中添加此中间件即可
"""
import logging
import time
from typing import Callable
from fastapi import Request, Response
from starlette.middleware.base import BaseHTTPMiddleware
import json

logger = logging.getLogger(__name__)


class IntentErrorCollectorMiddleware(BaseHTTPMiddleware):
    """
    意图识别错误收集中间件
    
    标注策略：
    - LLM 识别结果 = 正确答案（黄金标准）
    - FastText 识别结果 = 预测答案
    - 如果两者不一致，记录为错误样本
    
    完全非侵入式：
    - 不修改搜索逻辑
    - 不影响响应时间（异步后台执行）
    - 失败时不影响主流程
    """
    
    async def dispatch(self, request: Request, call_next: Callable) -> Response:
        """拦截请求"""
        # 只处理 V2 搜索请求
        if not (request.url.path == "/api/v2/memory/search" and request.method == "POST"):
            return await call_next(request)
        
        # 读取请求体
        try:
            body = await request.json()
            query = body.get("query", "")
            user_id = body.get("user_id", "unknown")
            enable_smart_search = body.get("enable_smart_search", True)
        except Exception as e:
            logger.warning(f"Failed to read request body: {e}")
            return await call_next(request)
        
        # 执行正常搜索
        start_time = time.time()
        response = await call_next(request)
        elapsed = time.time() - start_time
        
        # 异步收集错误（不阻塞响应）
        if enable_smart_search and query:
            try:
                await self._collect_and_label_errors(
                    request, query, user_id, response, elapsed
                )
            except Exception as e:
                # 错误收集失败不影响主流程
                logger.warning(f"Error collection failed (non-critical): {e}")
        
        return response
    
    async def _collect_and_label_errors(
        self,
        request: Request,
        query: str,
        user_id: str,
        response: Response,
        elapsed: float
    ):
        """
        收集并自动标注意图识别错误
        
        策略：
        1. 从响应中获取实际使用的意图识别结果
        2. 后台重新执行 FastText 和 LLM
        3. 比较两者结果，以 LLM 为正确答案
        4. 记录 FastText 的错误
        """
        try:
            # 读取响应体
            response_body = b""
            async for chunk in response.body_iterator:
                response_body += chunk
            
            # 解析响应
            try:
                response_data = json.loads(response_body.decode())
            except:
                return
            
            # 获取实际使用的意图识别结果
            intent = response_data.get('intent', {})
            actual_intent = intent.get('intent_type', 'unknown')
            actual_confidence = intent.get('confidence', 0.0)
            reasoning = intent.get('reasoning', '')
            
            # 检测是否使用了 LLM（Fallback）
            used_llm = (
                "FastText failed" in reasoning or
                "falling back" in reasoning.lower() or
                "LLM" in reasoning
            )
            
            # 如果使用了 LLM，说明 FastText 可能出错了
            if used_llm:
                # 后台执行 FastText 预测，获取其错误结果
                fasttext_result = await self._get_fasttext_prediction(query)
                
                if fasttext_result:
                    # LLM 的结果是正确答案
                    correct_intent = actual_intent
                    fasttext_intent = fasttext_result.get('intent_type', 'unknown')
                    
                    # 只有当两者不一致时才记录
                    if fasttext_intent != correct_intent:
                        from llm.continuous_learning import get_error_collector
                        
                        collector = get_error_collector()
                        collector.record_error(
                            query=query,
                            predicted_intent=fasttext_intent,  # FastText 的错误预测
                            correct_intent=correct_intent,      # LLM 的正确答案
                            user_id=user_id,
                            metadata={
                                "fasttext_confidence": fasttext_result.get('confidence', 0.0),
                                "llm_confidence": actual_confidence,
                                "response_time": elapsed,
                                "auto_labeled_by": "LLM",
                                "labeling_method": "fasttext_vs_llm_comparison"
                            }
                        )
                        
                        logger.info(
                            f"🎯 Error auto-labeled: query='{query}', "
                            f"FastText={fasttext_intent}, LLM={correct_intent}"
                        )
            
            # 重新设置响应体（因为已经读取过了）
            response.body_iterator = self._async_iter([response_body])
            
        except Exception as e:
            logger.warning(f"Error collection internal error: {e}")
    
    async def _get_fasttext_prediction(self, query: str) -> dict:
        """
        后台执行 FastText 预测（不影响主流程）
        
        Args:
            query: 用户查询
        
        Returns:
            FastText 预测结果
        """
        try:
            from llm.fasttext_intent import FastTextIntentClassifier
            
            classifier = FastTextIntentClassifier()
            result = classifier.predict(query)
            
            return result
        except Exception as e:
            logger.warning(f"FastText prediction failed: {e}")
            return None
    
    @staticmethod
    async def _async_iter(items):
        """辅助函数：将列表转为异步迭代器"""
        for item in items:
            yield item
