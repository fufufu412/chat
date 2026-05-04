"""检查 Item #0 的元组结构"""
import asyncio
from volcenginesdkarkruntime import AsyncArk


async def check_item0():
    import os
    from dotenv import load_dotenv
    
    load_dotenv()
    client = AsyncArk(api_key=os.getenv('ARK_API_KEY'))
    model = "doubao-embedding-vision-251215"

    texts = [
        "摩尔是一名软件工程师",
        "摩尔正在开发记忆管理系统",
        "由纪是摩尔的朋友",
        "由纪昨天和摩尔讨论了技术",
        "摩尔和由纪经常交流"
    ]

    batch_input = [
        {"type": "text", "text": text}
        for text in texts
    ]

    result = await client.multimodal_embeddings.create(
        model=model,
        input=batch_input
    )

    print(f"data 长度: {len(list(result.data))}\n")

    # 重新获取 data（因为 result.data 只能迭代一次）
    result2 = await client.multimodal_embeddings.create(
        model=model,
        input=batch_input
    )

    data_list = list(result2.data)

    # 检查 Item #0
    item0 = data_list[0]
    print(f"Item #0 类型: {type(item0)}")
    print(f"Item #0 长度: {len(item0)}")
    print(f"\nItem #0 的内容:")

    for idx, sub_item in enumerate(item0):
        print(f"\n  子项 [{idx}]:")
        print(f"    类型: {type(sub_item)}")

        if isinstance(sub_item, str):
            print(f"    内容: {sub_item}")
        elif isinstance(sub_item, list):
            print(f"    这是 embedding 向量!")
            print(f"    向量维度: {len(sub_item)}")
            print(f"    前5个值: {sub_item[:5]}")
            # 检查是否是嵌套列表（多个向量）
            if len(sub_item) > 0 and isinstance(sub_item[0], list):
                print(f"    嵌套列表！包含 {len(sub_item)} 个向量")
            else:
                print(f"    单个向量，维度 {len(sub_item)}")
        elif hasattr(sub_item, 'embedding'):
            print(f"    ✅ 有 embedding 属性")
            print(f"    embedding 维度: {len(sub_item.embedding)}")
            print(f"    前5个值: {sub_item.embedding[:5]}")
        elif isinstance(sub_item, tuple):
            print(f"    内容: {sub_item}")
        else:
            print(f"    属性: {[a for a in dir(sub_item) if not a.startswith('_')]}")
    
    print("\n" + "="*80)
    print("结论: Item #0 的结构是:")
    print(f"  Item #0 = ('{item0[0]}', [embedding vector])")
    print(f"  向量维度: {len(item0[1])}")
    print(f"  所以可以从中解析出 1 个 embedding 向量")
    print("="*80)


asyncio.run(check_item0())
