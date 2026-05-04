"""
测试 Doubao 多模态 Embedding 的详细返回结构
"""
import asyncio
import os
from pathlib import Path
from dotenv import load_dotenv

# 加载 .env 文件
env_path = Path(__file__).parent.parent / ".env"
load_dotenv(env_path)

from volcenginesdkarkruntime import AsyncArk


async def test_embedding_structure():
    """测试 embedding 的详细结构"""
    
    api_key = os.environ.get("ARK_API_KEY")
    if not api_key:
        print("❌ 请设置 ARK_API_KEY 环境变量")
        return
    
    model = "doubao-embedding-vision-251215"
    
    print("=" * 80)
    print("测试 1: 5 个独立文本的批量 embedding")
    print("=" * 80)
    
    # 5 个文本
    texts = [
        "摩尔是一名软件工程师",
        "摩尔正在开发记忆管理系统",
        "由纪是摩尔的朋友",
        "由纪昨天和摩尔讨论了技术",
        "摩尔和由纪经常交流"
    ]
    
    print(f"\n输入: {len(texts)} 个文本")
    for i, text in enumerate(texts):
        print(f"  [{i}] {text}")
    
    try:
        async with AsyncArk(max_retries=2) as client:
            # 扁平输入
            batch_input = [
                {"type": "text", "text": text}
                for text in texts
            ]
            
            print(f"\n🚀 调用 API...")
            result = await client.multimodal_embeddings.create(
                model=model,
                input=batch_input
            )
            
            print(f"\n✅ API 调用成功")
            print(f"\nresult 类型: {type(result)}")
            print(f"result 属性: {[a for a in dir(result) if not a.startswith('_')]}")
            
            # 检查 data
            print(f"\n--- 分析 result.data ---")
            print(f"data 类型: {type(result.data)}")
            print(f"data 属性: {[a for a in dir(result.data) if not a.startswith('_')]}")
            
            # 尝试迭代
            if hasattr(result.data, '__iter__'):
                data_list = list(result.data)
                print(f"\ndata 可迭代，长度: {len(data_list)}")
                
                for idx, item in enumerate(data_list):
                    print(f"\n=== Item #{idx} ===")
                    print(f"类型: {type(item)}")
                    print(f"属性: {[a for a in dir(item) if not a.startswith('_')]}")
                    
                    if hasattr(item, 'embedding'):
                        print(f"✅ 有 embedding 属性")
                        print(f"embedding 长度: {len(item.embedding)}")
                        print(f"embedding 前5维: {item.embedding[:5]}")
                    else:
                        print(f"内容: {item}")
            
            # 检查 usage
            print(f"\n--- Usage 信息 ---")
            if hasattr(result, 'usage'):
                print(f"usage: {result.usage}")
                if hasattr(result.usage, 'prompt_tokens'):
                    print(f"prompt_tokens: {result.usage.prompt_tokens}")
                if hasattr(result.usage, 'total_tokens'):
                    print(f"total_tokens: {result.usage.total_tokens}")
            
    except Exception as e:
        print(f"\n❌ 失败: {e}")
        import traceback
        traceback.print_exc()
    
    print("\n" + "=" * 80)
    print("测试 2: 单个文本的 embedding（对比）")
    print("=" * 80)
    
    try:
        async with AsyncArk(max_retries=2) as client:
            single_input = [{"type": "text", "text": "摩尔是一名软件工程师"}]
            
            result = await client.multimodal_embeddings.create(
                model=model,
                input=single_input
            )
            
            print(f"\n✅ 单个文本 embedding 成功")
            print(f"data 长度: {len(list(result.data))}")
            
            for idx, item in enumerate(result.data):
                print(f"\nItem #{idx}:")
                if hasattr(item, 'embedding'):
                    print(f"  embedding 长度: {len(item.embedding)}")
    
    except Exception as e:
        print(f"\n❌ 失败: {e}")


if __name__ == "__main__":
    asyncio.run(test_embedding_structure())
