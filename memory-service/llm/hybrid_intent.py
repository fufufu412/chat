"""
混合意图分类器

结合 FastText 模型和规则回退的优势：
1. FastText 模型：处理常见查询模式
2. 规则回退：处理边界情况和复杂模式
3. 置信度阈值：低置信度时使用规则
"""
import logging
import os
from typing import Dict, Any, Optional
from pathlib import Path

logger = logging.getLogger(__name__)


class HybridIntentClassifier:
    """
    混合意图分类器
    
    策略：
    1. 先用规则匹配（高准确率）
    2. 规则未匹配时用 FastText（高覆盖）
    3. FastText 失败时用默认规则
    """
    
    def __init__(self, fasttext_model_path: Optional[str] = None):
        """
        初始化混合分类器
        
        Args:
            fasttext_model_path: FastText 模型路径
        """
        self.fasttext_model_path = fasttext_model_path or self._default_model_path()
        self.fasttext_classifier = None
        
        # 加载 FastText 模型
        if os.path.exists(self.fasttext_model_path):
            try:
                from llm.fasttext_intent import FastTextIntentClassifier
                self.fasttext_classifier = FastTextIntentClassifier(self.fasttext_model_path)
                logger.info(f"FastText model loaded: {self.fasttext_model_path}")
            except Exception as e:
                logger.warning(f"Failed to load FastText model: {e}")
                self.fasttext_classifier = None
    
    def _default_model_path(self) -> str:
        """获取默认模型路径"""
        return str(Path(__file__).parent.parent / "models" / "intent_classifier_large.bin")
    
    def predict(self, query: str) -> Dict[str, Any]:
        """
        预测查询意图
        
        Args:
            query: 用户查询
            
        Returns:
            意图信息字典
        """
        # 策略 1: 先用规则匹配（高准确率）
        rule_result = self._rule_based_predict(query)
        
        # 如果规则明确匹配，直接返回
        if rule_result['confidence'] >= 0.80:
            logger.debug(f"Rule matched: {rule_result['intent_type']} ({rule_result['confidence']:.2f})")
            return rule_result
        
        # 策略 2: 规则置信度低，尝试 FastText
        if self.fasttext_classifier:
            try:
                fasttext_result = self.fasttext_classifier.predict(query)
                
                # FastText 置信度高，使用 FastText
                if fasttext_result['confidence'] >= 0.85:
                    logger.debug(f"FastText matched: {fasttext_result['intent_type']} ({fasttext_result['confidence']:.2f})")
                    return fasttext_result
                
                # 两者置信度都低，使用规则（更安全）
                logger.debug(f"Both low confidence, using rule: {rule_result['intent_type']}")
                return rule_result
                
            except Exception as e:
                logger.warning(f"FastText failed, using rule: {e}")
                return rule_result
        
        # 策略 3: FastText 不可用，使用规则
        return rule_result
    
    def _rule_based_predict(self, query: str) -> Dict[str, Any]:
        """
        基于规则的意图预测
        
        高优先级规则（置信度 >= 0.80）
        """
        import re
        
        # Multi-hop 关键词（高置信度）
        multi_hop_patterns = [
            (r'怎么认识', 'multi-hop', 0.95),
            (r'什么关系', 'multi-hop', 0.90),
            (r'朋友的朋友', 'multi-hop', 0.95),
            (r'同事的朋友', 'multi-hop', 0.90),
            (r'同学的朋友', 'multi-hop', 0.90),
            (r'几层关系', 'multi-hop', 0.90),
            (r'间接关系', 'multi-hop', 0.85),
            (r'通过.*认识', 'multi-hop', 0.90),
            (r'的路径', 'multi-hop', 0.90),
            (r'共同朋友', 'multi-hop', 0.90),
            (r'朋友圈.*认识', 'multi-hop', 0.90),
            (r'朋友.*介绍.*认识', 'multi-hop', 0.90),
            (r'介绍.*认识', 'multi-hop', 0.85),
            (r'朋友.*认识.*吗', 'multi-hop', 0.85),
        ]
        
        for pattern, intent, conf in multi_hop_patterns:
            if re.search(pattern, query):
                source = self._extract_source_entity(query)
                target = self._extract_target_entity(query)
                return {
                    "intent_type": intent,
                    "source_entity": source,
                    "target_entity": target,
                    "hops": self._estimate_hops(query, intent),
                    "confidence": conf,
                    "reasoning": f"Rule-based (high confidence): matched pattern '{pattern}'"
                }
        
        # 默认 semantic（中等置信度）
        source = self._extract_source_entity(query)
        return {
            "intent_type": "semantic",
            "source_entity": source,
            "target_entity": None,
            "hops": 0,
            "confidence": 0.70,  # 中等置信度，触发 FastText
            "reasoning": "Rule-based (medium confidence): no multi-hop patterns detected"
        }
    
    def _extract_source_entity(self, query: str) -> Optional[str]:
        """提取源实体"""
        import re
        
        patterns = [
            r'^(.+?)的',
            r'^(.+?)怎么',
            r'^(.+?)什么',
            r'^(.+?)是谁',
        ]
        
        for pattern in patterns:
            match = re.match(pattern, query)
            if match:
                entity = match.group(1).strip()
                if entity and len(entity) > 0 and entity not in ['这个', '那个', '什么']:
                    return entity
        
        return None
    
    def _extract_target_entity(self, query: str) -> Optional[str]:
        """提取目标实体"""
        import re
        
        patterns = [
            r'认识(.+?)[的，。！？]?$',
            r'和(.+?)什么关系',
            r'到(.+?)的路径',
        ]
        
        for pattern in patterns:
            match = re.search(pattern, query)
            if match:
                entity = match.group(1).strip()
                if entity and len(entity) > 0:
                    return entity
        
        return None
    
    def _estimate_hops(self, query: str, intent_type: str) -> int:
        """估计跳数"""
        import re
        
        if intent_type != 'multi-hop':
            return 0
        
        friend_count = len(re.findall(r'朋友', query))
        relation_count = len(re.findall(r'关系', query))
        
        if friend_count >= 2 or '朋友的朋友' in query:
            return 2
        elif relation_count > 0:
            return 2
        else:
            return 1


if __name__ == "__main__":
    # 测试混合分类器
    classifier = HybridIntentClassifier()
    
    test_queries = [
        ("张三的工作是什么", "semantic"),
        ("张三怎么认识李四", "multi-hop"),
        ("张三的朋友有哪些", "semantic"),
        ("张三的朋友的朋友", "multi-hop"),
        ("张三的共同朋友", "multi-hop"),
        ("张三的朋友介绍李四给他", "multi-hop"),
    ]
    
    print("="*80)
    print("混合意图分类器测试")
    print("="*80)
    
    correct = 0
    total = len(test_queries)
    
    for query, expected in test_queries:
        result = classifier.predict(query)
        predicted = result['intent_type']
        confidence = result['confidence']
        reasoning = result.get('reasoning', '')
        
        is_correct = (predicted == expected)
        if is_correct:
            correct += 1
        
        status = "✅" if is_correct else "❌"
        print(f"\n{status} '{query}'")
        print(f"   预期: {expected:12s} | 预测: {predicted:12s} | 置信度: {confidence:.3f}")
        print(f"   推理: {reasoning}")
    
    accuracy = correct / total * 100
    print(f"\n{'='*80}")
    print(f"📊 测试结果: {accuracy:.1f}% ({correct}/{total})")
    print(f"{'='*80}")
