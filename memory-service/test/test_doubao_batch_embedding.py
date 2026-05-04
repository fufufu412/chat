"""
测试 Doubao 多模态 Embedding 批量处理的返回格式
"""
import asyncio
import os
import json
from pathlib import Path
from dotenv import load_dotenv

# 加载 .env 文件
env_path = Path(__file__).parent.parent / ".env"
load_dotenv(env_path)

from volcenginesdkarkruntime import AsyncArk


async def test_batch_embedding_format():
    """测试批量 embedding 的返回格式"""
    
    # 获取 API Key
    api_key = os.environ.get("ARK_API_KEY")
    if not api_key:
        print("❌ 请设置 ARK_API_KEY 环境变量")
        return
    
    model = "doubao-embedding-vision-251215"
    
    print("=" * 80)
    print("测试 Doubao 多模态 Embedding 批量处理")
    print("=" * 80)
    
    # 构造批量输入数据
    # 注意：每个 item 是一个文档，可以包含文本和图片
    batch_inputs = [
        # 第 1 个文档：只有文本
        [{"type": "text", "text": "天很蓝，海很深"}],
        # 第 2 个文档：只有文本
        [{"type": "text", "text": "阳光明媚的沙滩"}],
        # 第 3 个文档：只有文本
        [{"type": "text", "text": "摩尔是一名软件工程师"}],
    ]
    
    print(f"\n📝 输入数据: {len(batch_inputs)} 个文档")
    for i, items in enumerate(batch_inputs):
        for item in items:
            if item["type"] == "text":
                print(f"  [{i}] 文本: {item['text'][:30]}...")
    
    # 调用批量 embedding
    print(f"\n🚀 调用批量 embedding API...")
    
    try:
        async with AsyncArk(max_retries=2) as client:
            # 批量创建异步任务
            batch_tasks = [
                asyncio.create_task(
                    client.multimodal_embeddings.create(
                        model=model,
                        input=items  # 每个 items 是一个文档
                    )
                )
                for items in batch_inputs
            ]
            
            # 等待所有任务完成
            batch_results = await asyncio.gather(*batch_tasks)
            
            print(f"\n✅ 批量处理完成，共生成 {len(batch_results)} 个结果")
            print("\n" + "=" * 80)
            print("分析返回格式")
            print("=" * 80)
            
            # 分析第一个结果的完整结构
            for idx, result in enumerate(batch_results):
                print(f"\n--- 结果 #{idx} ---")
                print(f"类型: {type(result)}")
                print(f"属性: {dir(result)}")
                
                # 尝试访问不同的属性
                if hasattr(result, 'data'):
                    print(f"\nresult.data 类型: {type(result.data)}")
                    print(f"result.data 内容: {result.data}")
                    
                    # 检查 data 的结构
                    data = result.data
                    if hasattr(data, '__iter__') and not isinstance(data, str):
                        data_list = list(data)
                        print(f"\ndata 是可迭代对象，长度: {len(data_list)}")
                        
                        if len(data_list) > 0:
                            first_item = data_list[0]
                            print(f"\n第一个元素类型: {type(first_item)}")
                            print(f"第一个元素属性: {[a for a in dir(first_item) if not a.startswith('_')]}")
                            
                            if hasattr(first_item, 'embedding'):
                                embedding = first_item.embedding
                                print(f"\n✅ 找到 embedding 属性")
                                print(f"embedding 类型: {type(embedding)}")
                                print(f"embedding 长度: {len(embedding)}")
                                print(f"embedding 前10维: {embedding[:10]}")
                            else:
                                print(f"\n第一个元素内容: {first_item}")
                    
                    # 尝试直接访问 embedding
                    if hasattr(data, 'embedding'):
                        print(f"\n✅ result.data.embedding 存在")
                        embedding = data.embedding
                        print(f"类型: {type(embedding)}")
                        print(f"长度: {len(embedding)}")
                
                # 尝试转换为字典
                if hasattr(result, '__dict__'):
                    print(f"\nresult.__dict__: {result.__dict__}")
                
                # 尝试序列化
                try:
                    result_dict = {
                        'usage': getattr(result, 'usage', None),
                        'model': getattr(result, 'model', None),
                    }
                    print(f"\n结果摘要: {json.dumps(result_dict, indent=2, default=str)}")
                except Exception as e:
                    print(f"\n序列化失败: {e}")
            
            # 测试直接传入列表（而非列表的列表）
            print("\n" + "=" * 80)
            print("测试 2: 直接传入文本列表（扁平结构）")
            print("=" * 80)
            
            flat_input = [
                {"type": "text", "text": "文本1"},
                {"type": "text", "text": "文本2"},
                {"type": "text", "text": "文本3"},
            ]
            
            try:
                result = await client.multimodal_embeddings.create(
                    model=model,
                    input=flat_input
                )
                print(f"\n✅ 扁平输入成功")
                print(f"结果类型: {type(result)}")
                print(f"result.data 类型: {type(result.data)}")
                print(f"result.data 长度: {len(list(result.data))}")
            except Exception as e:
                print(f"\n❌ 扁平输入失败: {e}")
            
    except Exception as e:
        print(f"\n❌ 批量处理失败: {e}")
        import traceback
        traceback.print_exc()


if __name__ == "__main__":
    asyncio.run(test_batch_embedding_format())
