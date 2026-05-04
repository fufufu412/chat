"""Test the new batch embedding with concurrency and retry"""
import sys
import os
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from dotenv import load_dotenv
load_dotenv()

from llm.embeddings import VolcanoEmbedder
import time


def test_batch_embedding():
    """Test batch embedding with 5 texts"""
    
    embedder = VolcanoEmbedder()
    
    texts = [
        "摩尔是一名软件工程师",
        "摩尔正在开发记忆管理系统",
        "由纪是摩尔的朋友",
        "由纪昨天和摩尔讨论了技术",
        "摩尔和由纪经常交流"
    ]
    
    print("=" * 80)
    print("测试: 分批并发 Embedding (5个文本)")
    print("=" * 80)
    
    start_time = time.time()
    
    try:
        vectors = embedder.embed_batch(texts)
        
        elapsed = time.time() - start_time
        
        print(f"\n成功! 耗时: {elapsed:.2f}s")
        print(f"返回向量数: {len(vectors)}")
        print(f"预期向量数: {len(texts)}")
        
        # 验证每个向量
        for idx, vector in enumerate(vectors):
            print(f"\n向量 [{idx}]:")
            print(f"  维度: {len(vector)}")
            print(f"  前5个值: {vector[:5]}")
        
        if len(vectors) == len(texts):
            print(f"\n完美匹配! 所有 {len(texts)} 个文本都获得了独立的 embedding")
        else:
            print(f"\n警告: 向量数量不匹配!")
        
    except Exception as e:
        elapsed = time.time() - start_time
        print(f"\n失败! 耗时: {elapsed:.2f}s")
        print(f"错误: {e}")
        import traceback
        traceback.print_exc()
    
    print("\n" + "=" * 80)


if __name__ == "__main__":
    test_batch_embedding()
