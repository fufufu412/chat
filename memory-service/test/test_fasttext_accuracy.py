"""
FastText 规则回退系统准确率测试

测试规则回退系统的意图识别准确率，包括：
1. 语义查询（semantic）识别准确率
2. 多跳查询（multi-hop）识别准确率
3. 总体准确率
4. 混淆矩阵
5. 详细错误分析
"""
import sys
import os
from typing import Dict, List, Tuple
from collections import defaultdict

# Fix Windows console encoding
if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

# Add parent directory to path
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from llm.fasttext_intent import FastTextIntentClassifier


class AccuracyTester:
    """准确率测试器"""
    
    def __init__(self):
        self.classifier = FastTextIntentClassifier()
        self.test_cases = self._load_test_cases()
        
    def _load_test_cases(self) -> List[Dict]:
        """加载测试用例"""
        return [
            # ── Semantic 查询（属性/事实查询）──
            {"query": "张三的工作是什么", "expected": "semantic", "category": "工作查询"},
            {"query": "张三住在哪里", "expected": "semantic", "category": "地址查询"},
            {"query": "张三的爱好", "expected": "semantic", "category": "爱好查询"},
            {"query": "张三喜欢什么", "expected": "semantic", "category": "偏好查询"},
            {"query": "张三的年龄", "expected": "semantic", "category": "基本信息"},
            {"query": "张三的电话", "expected": "semantic", "category": "联系方式"},
            {"query": "张三的邮箱", "expected": "semantic", "category": "联系方式"},
            {"query": "张三的公司", "expected": "semantic", "category": "工作查询"},
            {"query": "张三的职位", "expected": "semantic", "category": "工作查询"},
            {"query": "张三的专业", "expected": "semantic", "category": "教育背景"},
            {"query": "李四的工作", "expected": "semantic", "category": "工作查询"},
            {"query": "李四的爱好", "expected": "semantic", "category": "爱好查询"},
            {"query": "王五住在哪里", "expected": "semantic", "category": "地址查询"},
            {"query": "张三的生日", "expected": "semantic", "category": "基本信息"},
            {"query": "张三的学历", "expected": "semantic", "category": "教育背景"},
            {"query": "张三擅长什么", "expected": "semantic", "category": "技能查询"},
            {"query": "张三的特长", "expected": "semantic", "category": "技能查询"},
            {"query": "张三会什么语言", "expected": "semantic", "category": "技能查询"},
            {"query": "张三的工作经验", "expected": "semantic", "category": "工作查询"},
            {"query": "张三的教育背景", "expected": "semantic", "category": "教育背景"},
            {"query": "李四的联系方式", "expected": "semantic", "category": "联系方式"},
            {"query": "王五的职位", "expected": "semantic", "category": "工作查询"},
            {"query": "张三的项目经验", "expected": "semantic", "category": "工作查询"},
            {"query": "张三的技能", "expected": "semantic", "category": "技能查询"},
            {"query": "张三的成就", "expected": "semantic", "category": "基本信息"},
            
            # ── Multi-hop 查询（关系路径查询）──
            {"query": "张三怎么认识李四", "expected": "multi-hop", "category": "认识路径"},
            {"query": "张三和李四什么关系", "expected": "multi-hop", "category": "关系查询"},
            {"query": "张三的朋友的朋友是谁", "expected": "multi-hop", "category": "多跳关系"},
            {"query": "张三的同事的朋友", "expected": "multi-hop", "category": "多跳关系"},
            {"query": "张三的同学的朋友", "expected": "multi-hop", "category": "多跳关系"},
            {"query": "张三通过谁认识李四", "expected": "multi-hop", "category": "认识路径"},
            {"query": "张三到李四的路径", "expected": "multi-hop", "category": "路径查询"},
            {"query": "张三和李四有几层关系", "expected": "multi-hop", "category": "关系查询"},
            {"query": "张三和李四的间接关系", "expected": "multi-hop", "category": "关系查询"},
            {"query": "张三怎么认识王五的", "expected": "multi-hop", "category": "认识路径"},
            {"query": "李四和张三是通过什么关系认识的", "expected": "multi-hop", "category": "认识路径"},
            {"query": "张三的朋友认识李四吗", "expected": "multi-hop", "category": "多跳关系"},
            {"query": "张三的朋友圈里谁认识李四", "expected": "multi-hop", "category": "多跳关系"},
            {"query": "张三和李四之间的共同朋友", "expected": "multi-hop", "category": "多跳关系"},
            {"query": "张三怎么通过朋友认识李四", "expected": "multi-hop", "category": "认识路径"},
            {"query": "张三的朋友介绍李四给他认识", "expected": "multi-hop", "category": "认识路径"},
            {"query": "张三和李四是朋友的朋友吗", "expected": "multi-hop", "category": "多跳关系"},
            
            # ── 边界案例（容易混淆的查询）──
            {"query": "张三的朋友是谁", "expected": "semantic", "category": "边界-直接关系"},
            {"query": "张三的同事有哪些", "expected": "semantic", "category": "边界-直接关系"},
            {"query": "张三认识谁", "expected": "semantic", "category": "边界-直接关系"},
            {"query": "张三的朋友圈", "expected": "semantic", "category": "边界-直接关系"},
        ]
    
    def run_test(self) -> Dict:
        """运行完整测试"""
        results = {
            "total": 0,
            "correct": 0,
            "incorrect": 0,
            "by_category": defaultdict(lambda: {"total": 0, "correct": 0}),
            "by_expected": defaultdict(lambda: {"total": 0, "correct": 0}),
            "confusion_matrix": defaultdict(lambda: defaultdict(int)),
            "errors": [],
            "details": []
        }
        
        print("="*80)
        print("FastText 规则回退系统 - 准确率测试")
        print("="*80)
        print(f"\n测试用例总数: {len(self.test_cases)}")
        print(f"Semantic 查询: {sum(1 for tc in self.test_cases if tc['expected'] == 'semantic')}")
        print(f"Multi-hop 查询: {sum(1 for tc in self.test_cases if tc['expected'] == 'multi-hop')}")
        print()
        
        # 逐个测试
        for i, test_case in enumerate(self.test_cases, 1):
            query = test_case["query"]
            expected = test_case["expected"]
            category = test_case["category"]
            
            # 预测
            result = self.classifier.predict(query)
            predicted = result["intent_type"]
            confidence = result["confidence"]
            
            # 判断是否正确
            is_correct = (predicted == expected)
            
            # 更新统计
            results["total"] += 1
            if is_correct:
                results["correct"] += 1
            else:
                results["incorrect"] += 1
                results["errors"].append({
                    "query": query,
                    "expected": expected,
                    "predicted": predicted,
                    "confidence": confidence,
                    "category": category,
                    "reasoning": result.get("reasoning", "")
                })
            
            # 按类别统计
            results["by_category"][category]["total"] += 1
            if is_correct:
                results["by_category"][category]["correct"] += 1
            
            # 按预期标签统计
            results["by_expected"][expected]["total"] += 1
            if is_correct:
                results["by_expected"][expected]["correct"] += 1
            
            # 混淆矩阵
            results["confusion_matrix"][expected][predicted] += 1
            
            # 详细结果
            results["details"].append({
                "query": query,
                "expected": expected,
                "predicted": predicted,
                "correct": is_correct,
                "confidence": confidence,
                "category": category
            })
            
            # 打印进度
            status = "✅" if is_correct else "❌"
            print(f"{i:3d}. {status} '{query}'")
            print(f"     预期: {expected:12s} | 预测: {predicted:12s} | 置信度: {confidence:.2f} | 类别: {category}")
            if not is_correct:
                print(f"     推理: {result.get('reasoning', '')}")
            print()
        
        return results
    
    def print_summary(self, results: Dict):
        """打印测试总结"""
        print("\n" + "="*80)
        print("测试总结")
        print("="*80)
        
        # 总体准确率
        accuracy = results["correct"] / results["total"] * 100 if results["total"] > 0 else 0
        print(f"\n📊 总体准确率: {accuracy:.1f}% ({results['correct']}/{results['total']})")
        print(f"   正确: {results['correct']}")
        print(f"   错误: {results['incorrect']}")
        
        # 按预期标签统计
        print(f"\n📊 按意图类型统计:")
        for intent_type in ["semantic", "multi-hop"]:
            stats = results["by_expected"][intent_type]
            if stats["total"] > 0:
                acc = stats["correct"] / stats["total"] * 100
                print(f"   {intent_type:12s}: {acc:.1f}% ({stats['correct']}/{stats['total']})")
        
        # 按类别统计
        print(f"\n📊 按查询类别统计:")
        categories = sorted(results["by_category"].keys())
        print(f"   {'类别':<20} {'准确率':<10} {'正确/总数':<15}")
        print(f"   {'-'*20} {'-'*10} {'-'*15}")
        for category in categories:
            stats = results["by_category"][category]
            acc = stats["correct"] / stats["total"] * 100
            print(f"   {category:<20} {acc:>6.1f}%   {stats['correct']:>3d}/{stats['total']:<3d}")
        
        # 混淆矩阵
        print(f"\n📊 混淆矩阵:")
        header = "预期\\预测"
        print(f"   {header:<15} {'semantic':<15} {'multi-hop':<15}")
        print(f"   {'-'*15} {'-'*15} {'-'*15}")
        for expected in ["semantic", "multi-hop"]:
            print(f"   {expected:<15}", end="")
            for predicted in ["semantic", "multi-hop"]:
                count = results["confusion_matrix"][expected][predicted]
                print(f" {count:<15}", end="")
            print()
        
        # 错误分析
        if results["errors"]:
            print(f"\n❌ 错误分析 ({len(results['errors'])} 个错误):")
            print(f"   {'查询':<40} {'预期':<12} {'预测':<12} {'类别':<15}")
            print(f"   {'-'*40} {'-'*12} {'-'*12} {'-'*15}")
            for error in results["errors"]:
                print(f"   {error['query']:<40} {error['expected']:<12} {error['predicted']:<12} {error['category']:<15}")
            
            # 错误类型统计
            error_types = defaultdict(int)
            for error in results["errors"]:
                key = f"{error['expected']} → {error['predicted']}"
                error_types[key] += 1
            
            print(f"\n   错误类型分布:")
            for error_type, count in sorted(error_types.items(), key=lambda x: -x[1]):
                print(f"   - {error_type}: {count} 次")
        
        # 建议
        print(f"\n💡 优化建议:")
        if accuracy >= 95:
            print(f"   ✅ 准确率优秀（≥95%），可以直接投入使用")
        elif accuracy >= 90:
            print(f"   ✅ 准确率良好（≥90%），建议扩展规则库")
        elif accuracy >= 85:
            print(f"   ⚠️  准确率可接受（≥85%），建议:")
            print(f"      - 分析错误案例，添加新规则")
            print(f"      - 考虑混合方案（规则 + LLM）")
        else:
            print(f"   ❌ 准确率较低（<85%），建议:")
            print(f"      - 重新设计规则系统")
            print(f"      - 使用 LLM 作为主要方案")
            print(f"      - 收集更多训练数据")
        
        print()


def main():
    """主函数"""
    tester = AccuracyTester()
    results = tester.run_test()
    tester.print_summary(results)
    
    return results


if __name__ == "__main__":
    main()
