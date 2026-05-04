"""
Test concurrent requests - verify that long-running requests don't block others
"""
import asyncio
import time
import aiohttp


async def test_concurrent_requests():
    """测试并发请求是否会被阻塞"""
    
    print("=" * 80)
    print("测试：并发请求非阻塞验证")
    print("=" * 80)
    
    base_url = "http://localhost:8080"
    
    async with aiohttp.ClientSession() as session:
        # 步骤 1：启动一个长耗时请求（批量添加 10 条记忆）
        print("\n📤 步骤 1：启动长耗时请求（批量添加 10 条记忆）")
        
        add_task = asyncio.create_task(
            session.post(
                f"{base_url}/api/v2/memory/add-batch",
                json={
                    "memories": [
                        {
                            "user_id": "test_user",
                            "content": f"这是测试记忆 {i}，用于验证非阻塞功能",
                            "metadata": {"source": "test", "index": i}
                        }
                        for i in range(10)
                    ]
                }
            )
        )
        
        # 步骤 2：等待 2 秒后发送健康检查请求
        print("⏳ 等待 2 秒...")
        await asyncio.sleep(2)
        
        print("\n📡 步骤 2：发送健康检查请求（应该立即响应）")
        start_time = time.time()
        
        try:
            async with session.get(f"{base_url}/health") as resp:
                health_data = await resp.json()
                elapsed = time.time() - start_time
                
                print(f"✅ 健康检查完成，耗时: {elapsed:.3f} 秒")
                print(f"📊 响应数据: {health_data}")
                
                if elapsed < 2.0:
                    print("✅ PASS: 健康检查立即响应，未被阻塞！")
                else:
                    print(f"❌ FAIL: 健康检查被阻塞了 {elapsed:.2f} 秒！")
        except Exception as e:
            print(f"❌ 健康检查失败: {e}")
        
        # 步骤 3：再发送一个搜索请求
        print("\n🔍 步骤 3：发送搜索请求（也应该快速响应）")
        start_time = time.time()
        
        try:
            async with session.get(
                f"{base_url}/api/v2/memory/search",
                params={
                    "user_id": "test_user",
                    "query": "测试记忆",
                    "top_k": 5,
                    "enable_fusion": "false"  # 修复：布尔值需要转换为字符串
                }
            ) as resp:
                search_data = await resp.json()
                elapsed = time.time() - start_time
                
                print(f"✅ 搜索完成，耗时: {elapsed:.3f} 秒")
                print(f"📊 返回结果数: {len(search_data.get('results', []))}")
                
                if elapsed < 5.0:
                    print("✅ PASS: 搜索请求快速响应！")
                else:
                    print(f"❌ FAIL: 搜索请求耗时过长: {elapsed:.2f} 秒")
        except Exception as e:
            print(f"❌ 搜索失败: {e}")
        
        # 步骤 4：等待批量添加完成
        print("\n⏳ 步骤 4：等待批量添加请求完成...")
        try:
            add_resp = await add_task
            add_data = await add_resp.json()
            
            print(f"✅ 批量添加完成")
            print(f"📊 总数: {add_data.get('total', 0)}")
            print(f"📊 成功: {add_data.get('success_count', 0)}")
            print(f"📊 失败: {add_data.get('failed_count', 0)}")
            print(f"📊 耗时: {add_data.get('total_time_seconds', 0):.2f} 秒")
        except Exception as e:
            print(f"❌ 批量添加失败: {e}")
    
    print("\n" + "=" * 80)
    print("✅ 测试完成！")
    print("=" * 80)


async def test_multiple_concurrent_requests():
    """测试多个并发请求"""
    
    print("\n" + "=" * 80)
    print("测试：多个并发请求")
    print("=" * 80)
    
    base_url = "http://localhost:8080"
    
    async with aiohttp.ClientSession() as session:
        # 同时启动多个请求
        tasks = []
        
        # 请求 1：批量添加
        print("\n📤 启动批量添加请求...")
        task1 = asyncio.create_task(
            session.post(
                f"{base_url}/api/v2/memory/add-batch",
                json={
                    "memories": [
                        {
                            "user_id": "concurrent_test",
                            "content": f"并发测试记忆 {i}",
                        }
                        for i in range(5)
                    ]
                }
            )
        )
        tasks.append(("批量添加", task1))
        
        # 请求 2-5：健康检查
        for i in range(4):
            print(f"📡 启动健康检查请求 {i+1}...")
            task = asyncio.create_task(
                session.get(f"{base_url}/health")
            )
            tasks.append((f"健康检查 {i+1}", task))
        
        # 等待所有请求完成
        print("\n⏳ 等待所有请求完成...\n")
        
        for name, task in tasks:
            try:
                start = time.time()
                resp = await task
                data = await resp.json()
                elapsed = time.time() - start
                
                if "health" in name.lower():
                    print(f"✅ {name}: {elapsed:.3f}s - {data.get('status', 'unknown')}")
                else:
                    print(f"✅ {name}: {elapsed:.3f}s - 成功={data.get('success_count', 0)}/{data.get('total', 0)}")
            except Exception as e:
                print(f"❌ {name} 失败: {e}")
    
    print("\n" + "=" * 80)
    print("✅ 多并发测试完成！")
    print("=" * 80)


async def main():
    """运行所有测试"""
    
    print("\n" + "🚀" * 40)
    print("FastAPI 非阻塞功能测试")
    print("🚀" * 40)
    
    # 测试 1：基本并发测试
    await test_concurrent_requests()
    
    # 测试 2：多并发请求测试
    await test_multiple_concurrent_requests()
    
    print("\n" + "🎉" * 40)
    print("所有测试完成！")
    print("🎉" * 40)


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        print("\n\n⚠️  测试被用户中断")
    except Exception as e:
        print(f"\n\n❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()
