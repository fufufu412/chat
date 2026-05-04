"""
验证大规模训练的 FastText 模型
"""
import sys
import os

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from llm.fasttext_intent import FastTextIntentClassifier


def test_large_model():
    """测试大规模训练的模型"""
    
    # 加载大模型
    model_path = "models/intent_classifier_large.bin"
    
    if not os.path.exists(model_path):
        print(f"❌ 模型不存在: {model_path}")
        print("请先运行: python test/generate_large_training_data.py")
        return
    
    print("="*80)
    print("FastText 大规模模型验证")
    print("="*80)
    
    # 临时修改模型路径
    import llm.fasttext_intent as ft_module
    original_path = ft_module.FastTextIntentClassifier._default_model_path(ft_module.FastTextIntentClassifier(None))
    
    classifier = FastTextIntentClassifier(model_path)
    
    test_cases = [
        # Semantic 查询
        ("张三的工作是什么", "semantic"),
        ("李四的电话号码", "semantic"),
        ("王五住在哪里", "semantic"),
        ("张三的学历", "semantic"),
        ("李四的爱好", "semantic"),
        ("张三的朋友有哪些", "semantic"),  # 边界情况
        ("张三的社交圈", "semantic"),
        
        # Multi-hop 查询
        ("张三怎么认识李四", "multi-hop"),
        ("张三和李四什么关系", "multi-hop"),
        ("张三的朋友的朋友", "multi-hop"),
        ("张三的共同朋友", "multi-hop"),
        ("张三和李四的间接关系", "multi-hop"),
        ("张三通过谁认识李四", "multi-hop"),
        ("张三的朋友介绍李四给他", "multi-hop"),
    ]
    
    print(f"\n🧪 测试 {len(test_cases)} 个查询:\n")
    
    correct = 0
    total = len(test_cases)
    
    for query, expected in test_cases:
        result = classifier.predict(query)
        predicted = result['intent_type']
        confidence = result['confidence']
        reasoning = result.get('reasoning', '')
        
        is_correct = (predicted == expected)
        if is_correct:
            correct += 1
        
        status = "✅" if is_correct else "❌"
        print(f"{status} '{query}'")
        print(f"   预期: {expected:12s} | 预测: {predicted:12s} | 置信度: {confidence:.3f}")
        if not is_correct:
            print(f"   推理: {reasoning}")
        print()
    
    accuracy = correct / total * 100
    
    print("="*80)
    print(f"📊 测试结果: {accuracy:.1f}% ({correct}/{total})")
    print("="*80)
    
    if accuracy >= 95:
        print("\n✅ 模型优秀，可以直接使用！")
    elif accuracy >= 90:
        print("\n✅ 模型良好，建议继续优化")
    else:
        print("\n⚠️  模型需要更多训练数据")
    
    print()


if __name__ == "__main__":
    test_large_model()
