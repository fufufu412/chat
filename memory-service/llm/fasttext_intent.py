"""
FastText-based Intent Classifier

Lightweight alternative to LLM intent recognition.
Provides fast (< 10ms) intent classification with good accuracy.
"""
import logging
import os
import json
from typing import Dict, Any, List, Optional
from pathlib import Path

logger = logging.getLogger(__name__)


class FastTextIntentClassifier:
    """
    FastText-based intent classifier for search queries.
    
    Labels:
    - __label__semantic: Simple attribute/fact queries
    - __label__multi-hop: Relationship path queries
    - __label__both: Queries that need both semantic and multi-hop
    
    Features extracted:
    - Source entity (e.g., "张三")
    - Target entity (e.g., "李四")
    - Hop count (estimated)
    """
    
    def __init__(self, model_path: Optional[str] = None):
        """
        Initialize FastText classifier.
        
        Args:
            model_path: Path to trained FastText model (.bin file)
        """
        self.model = None
        self.model_path = model_path or self._default_model_path()
        
        # Load model if exists
        if os.path.exists(self.model_path):
            self._load_model()
        else:
            logger.warning(f"FastText model not found at {self.model_path}")
            logger.info("Will use rule-based fallback until model is trained")
    
    def _default_model_path(self) -> str:
        """Get default model path"""
        return str(Path(__file__).parent.parent / "models" / "intent_classifier.bin")
    
    def _load_model(self):
        """Load trained FastText model"""
        try:
            # Try fasttext-wheel first (Windows compatible)
            try:
                import fasttext
            except ImportError:
                import fasttext_wheel as fasttext
            
            self.model = fasttext.load_model(self.model_path)
            logger.info(f"FastText model loaded from {self.model_path}")
        except ImportError:
            logger.error("fasttext not installed. Run: pip install fasttext-wheel")
            self.model = None
        except Exception as e:
            logger.error(f"Failed to load FastText model: {e}")
            self.model = None
    
    def predict(self, query: str) -> Dict[str, Any]:
        """
        Predict intent for a query.
        
        Strategy: Rules first (high precision), then FastText (high coverage).
        
        Args:
            query: User's search query
            
        Returns:
            Dict with intent information (same format as LLM recognizer)
        """
        # Step 1: Try rule-based matching first (high precision)
        rule_result = self._rule_based_predict(query)
        
        # If rule has high confidence (>= 0.80), use it directly
        if rule_result["confidence"] >= 0.80:
            logger.debug(f"Rule-based match (high confidence {rule_result['confidence']:.2f}): {rule_result['intent_type']}")
            return rule_result
        
        # Step 2: Try FastText model (for cases not covered by rules)
        if self.model:
            try:
                # Fix NumPy 2.0 compatibility issue
                import numpy as np
                
                labels, probabilities = self.model.predict(query, k=1)
                
                # Handle NumPy array conversion
                if hasattr(labels, '__iter__'):
                    intent_type = str(labels[0]).replace('__label__', '')
                else:
                    intent_type = str(labels).replace('__label__', '')
                
                if hasattr(probabilities, '__iter__'):
                    confidence = float(probabilities[0])
                else:
                    confidence = float(probabilities)
                
                # If FastText confidence is higher than rule, use FastText
                if confidence > rule_result["confidence"]:
                    source_entity = self._extract_source_entity(query)
                    target_entity = self._extract_target_entity(query)
                    hops = self._estimate_hops(query, intent_type)
                    
                    return {
                        "intent_type": intent_type,
                        "source_entity": source_entity,
                        "target_entity": target_entity,
                        "hops": hops,
                        "confidence": confidence,
                        "reasoning": f"FastText classification: {intent_type} (confidence: {confidence:.2f})"
                    }
            except Exception as e:
                logger.warning(f"FastText prediction failed: {e}, using rule-based result")
        
        # Step 3: Fallback to rule-based result
        return rule_result
    
    def _rule_based_predict(self, query: str) -> Dict[str, Any]:
        """
        Rule-based intent prediction (fallback).
        
        Simple heuristic rules for intent classification.
        """
        import re
        
        # Multi-hop keywords (only 2+ hops, 1-hop uses semantic search)
        multi_hop_patterns = [
            # Explicit 2+ hop patterns
            (r'朋友的朋友', 'multi-hop', 0.95),
            (r'同事的朋友', 'multi-hop', 0.90),
            (r'同学的朋友', 'multi-hop', 0.90),
            (r'几层关系', 'multi-hop', 0.85),
            (r'间接关系', 'multi-hop', 0.85),
            (r'通过.*认识', 'multi-hop', 0.90),
            (r'的路径', 'multi-hop', 0.90),  # "到李四的路径"
            (r'共同朋友', 'multi-hop', 0.90),
            (r'朋友圈.*认识', 'multi-hop', 0.85),
            (r'朋友.*介绍.*认识', 'multi-hop', 0.90),
            (r'介绍.*认识', 'multi-hop', 0.85),
            (r'朋友.*介绍', 'multi-hop', 0.85),
            (r'朋友.*认识.*吗', 'multi-hop', 0.85),
            # 1-hop patterns (use semantic search instead)
            (r'怎么认识', 'semantic', 0.85),  # 1-hop: direct relationship
            (r'什么关系', 'semantic', 0.90),  # 1-hop: direct relationship (high confidence to avoid FastText override)
        ]
        
        for pattern, intent, conf in multi_hop_patterns:
            if re.search(pattern, query):
                source = self._extract_source_entity(query)
                target = self._extract_target_entity(query)
                return {
                    "intent_type": intent,
                    "source_entity": source,
                    "target_entity": target,
                    "hops": 3,  # Use max hops to allow longer path exploration
                    "confidence": conf,
                    "reasoning": f"Rule-based: matched pattern '{pattern}'"
                }
        
        # Default to semantic
        source = self._extract_source_entity(query)
        return {
            "intent_type": "semantic",
            "source_entity": source,
            "target_entity": None,
            "hops": 0,
            "confidence": 0.6,
            "reasoning": "Rule-based: no multi-hop patterns detected"
        }
    
    def _extract_source_entity(self, query: str) -> Optional[str]:
        """Extract source entity (person name) from query"""
        import re
        
        # For "A和B什么关系" pattern, extract A
        match = re.match(r'^(.+?)[和与跟]', query)
        if match:
            entity = match.group(1).strip()
            if entity and entity not in ['这个', '那个', '什么']:
                return entity
        
        # Common patterns for person names
        patterns = [
            r'^(.+?)的',  # "张三的..."
            r'^(.+?)怎么',  # "张三怎么..."
            r'^(.+?)什么',  # "张三什么..."
            r'^(.+?)是谁',  # "张三是谁"
        ]
        
        for pattern in patterns:
            match = re.match(pattern, query)
            if match:
                entity = match.group(1).strip()
                # Filter out common non-entity words
                if entity and len(entity) > 0 and entity not in ['这个', '那个', '什么']:
                    return entity
        
        return None
    
    def _extract_target_entity(self, query: str) -> Optional[str]:
        """Extract target entity from query"""
        import re
        
        # Patterns for target entity
        patterns = [
            r'认识(.+?)[的，。！？]?$',  # "认识李四"
            r'和(.+?)什么关系',  # "和李四什么关系"
            r'到(.+?)的路径',  # "到李四的路径"
        ]
        
        for pattern in patterns:
            match = re.search(pattern, query)
            if match:
                entity = match.group(1).strip()
                if entity and len(entity) > 0:
                    return entity
        
        return None
    
    def _estimate_hops(self, query: str, intent_type: str) -> int:
        """Estimate number of hops"""
        import re
        
        if intent_type != 'multi-hop':
            return 0
        
        # Count relationship indicators
        friend_count = len(re.findall(r'朋友', query))
        relation_count = len(re.findall(r'关系', query))
        
        if friend_count >= 2 or '朋友的朋友' in query:
            return 3  # Allow up to 3 hops for complex relationships
        elif relation_count > 0:
            return 3  # Allow up to 3 hops for relationship queries
        else:
            return 2  # Default to 2 hops for simple relationship queries
    
    def train(self, training_data_path: str, output_path: str = None):
        """
        Train FastText model on labeled data.
        
        Args:
            training_data_path: Path to training data file
                Format: Each line is "__label__<intent> <query text>"
            output_path: Path to save trained model
        """
        try:
            # Try fasttext-wheel first (Windows compatible)
            try:
                import fasttext
            except ImportError:
                import fasttext_wheel as fasttext
        except ImportError:
            logger.error("fasttext not installed. Run: pip install fasttext-wheel")
            return
        
        if not os.path.exists(training_data_path):
            logger.error(f"Training data not found: {training_data_path}")
            return
        
        output_path = output_path or self.model_path
        
        logger.info(f"Training FastText model on {training_data_path}")
        
        # Train model
        model = fasttext.train_supervised(
            input=training_data_path,
            lr=0.5,
            epoch=25,
            wordNgrams=2,
            dim=50,
            loss='softmax'
        )
        
        # Save model
        os.makedirs(os.path.dirname(output_path), exist_ok=True)
        model.save_model(output_path)
        logger.info(f"Model saved to {output_path}")
        
        # Evaluate
        n_samples, precision, recall = model.test(training_data_path)
        f1 = 2 * precision * recall / (precision + recall) if (precision + recall) > 0 else 0
        logger.info(f"Training results: precision={precision:.3f}, recall={recall:.3f}, f1={f1:.3f}")
        
        # Reload model
        self.model = model


# ── Training Data Generator ────────────────────────────────────────────────

def generate_training_data(output_path: str):
    """
    Generate training data for intent classification.
    
    Creates a labeled dataset for training FastText model.
    """
    training_data = [
        # Semantic queries (attribute/fact queries)
        "__label__semantic 张三的工作是什么",
        "__label__semantic 张三住在哪里",
        "__label__semantic 张三的爱好",
        "__label__semantic 张三喜欢什么",
        "__label__semantic 张三的年龄",
        "__label__semantic 张三的电话",
        "__label__semantic 张三的邮箱",
        "__label__semantic 张三的公司",
        "__label__semantic 张三的职位",
        "__label__semantic 张三的专业",
        "__label__semantic 李四的工作",
        "__label__semantic 李四的爱好",
        "__label__semantic 王五住在哪里",
        "__label__semantic 张三的生日",
        "__label__semantic 张三的学历",
        
        # Multi-hop queries (relationship path queries)
        "__label__multi-hop 张三怎么认识李四",
        "__label__multi-hop 张三和李四什么关系",
        "__label__multi-hop 张三的朋友的朋友是谁",
        "__label__multi-hop 张三的同事的朋友",
        "__label__multi-hop 张三的同学的朋友",
        "__label__multi-hop 张三通过谁认识李四",
        "__label__multi-hop 张三到李四的路径",
        "__label__multi-hop 张三和李四有几层关系",
        "__label__multi-hop 张三和李四的间接关系",
        "__label__multi-hop 张三怎么认识王五的",
        "__label__multi-hop 李四和张三是通过什么关系认识的",
        "__label__multi-hop 张三的朋友认识李四吗",
        
        # More semantic examples
        "__label__semantic 张三擅长什么",
        "__label__semantic 张三的特长",
        "__label__semantic 张三会什么语言",
        "__label__semantic 张三的工作经验",
        "__label__semantic 张三的教育背景",
        "__label__semantic 李四的联系方式",
        "__label__semantic 王五的职位",
        "__label__semantic 张三的项目经验",
        "__label__semantic 张三的技能",
        "__label__semantic 张三的成就",
        
        # More multi-hop examples
        "__label__multi-hop 张三的朋友圈里谁认识李四",
        "__label__multi-hop 张三和李四之间的共同朋友",
        "__label__multi-hop 张三怎么通过朋友认识李四",
        "__label__multi-hop 张三的朋友介绍李四给他认识",
        "__label__multi-hop 张三和李四是朋友的朋友吗",
    ]
    
    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    
    with open(output_path, 'w', encoding='utf-8') as f:
        for line in training_data:
            f.write(line + '\n')
    
    logger.info(f"Generated {len(training_data)} training samples to {output_path}")
    return len(training_data)


# ── CLI Interface ──────────────────────────────────────────────────────────

if __name__ == "__main__":
    import argparse
    
    parser = argparse.ArgumentParser(description="FastText Intent Classifier")
    parser.add_argument("--train", action="store_true", help="Train model")
    parser.add_argument("--data", type=str, help="Training data path")
    parser.add_argument("--model", type=str, help="Model path")
    parser.add_argument("--predict", type=str, help="Predict intent for query")
    
    args = parser.parse_args()
    
    if args.train:
        # Generate training data
        data_path = args.data or "models/intent_training_data.txt"
        model_path = args.model or "models/intent_classifier.bin"
        
        n_samples = generate_training_data(data_path)
        print(f"✅ Generated {n_samples} training samples")
        
        # Train model
        classifier = FastTextIntentClassifier()
        classifier.train(data_path, model_path)
        print(f"✅ Model trained and saved to {model_path}")
    
    elif args.predict:
        classifier = FastTextIntentClassifier(args.model)
        result = classifier.predict(args.predict)
        print(json.dumps(result, indent=2, ensure_ascii=False))
    
    else:
        print("Usage:")
        print("  python fasttext_intent.py --train                  # Train model")
        print("  python fasttext_intent.py --predict 'query text'   # Predict intent")
