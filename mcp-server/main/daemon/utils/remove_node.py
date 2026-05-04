import requests

def remove_node(client_id):
    """从在线设备列表中移除指定节点"""
    url = f"http://localhost:8080/online-nodes/{client_id}"
    
    try:
        response = requests.delete(url, timeout=5)
        
        if response.status_code == 200:
            result = response.json()
            print(f"✅ 成功注销设备：{client_id}")
            print(f"   消息：{result.get('message', '')}")
            print(f"   时间：{result.get('timestamp', '')}")
            return True
        elif response.status_code == 404:
            print(f"⚠️  设备 {client_id} 不存在或未找到")
            return False
        else:
            print(f"❌ 请求失败，状态码：{response.status_code}")
            print(f"   响应：{response.text}")
            return False
    
    except requests.exceptions.ConnectionError:
        print("❌ 无法连接到 MQTT 状态守护进程")
        print("   请确保守护进程已启动：python main/daemon/nodeStatusDaemonService.py")
        return False
    except Exception as e:
        print(f"❌ 发生错误：{str(e)}")
        return False

def list_nodes():
    """列出所有在线设备"""
    url = "http://localhost:8080/online-nodes"
    
    try:
        response = requests.get(url, timeout=5)
        
        if response.status_code == 200:
            data = response.json()
            total = data.get('total', 0)
            devices = data.get('devices', [])
            
            print(f"\n📊 当前在线设备数：{total}")
            if devices:
                print("\n在线设备列表:")
                for i, device in enumerate(devices, 1):
                    print(f"  {i}. 设备 ID: {device.get('client_id', 'N/A')}")
                    print(f"     状态：{device.get('status', 'N/A')}")
                    print(f"     最后活跃：{device.get('last_active', 'N/A')}")
                    print(f"     更新时间：{device.get('update_time', 'N/A')}")
                    if device.get('offline_reason'):
                        print(f"     离线原因：{device.get('offline_reason')}")
                    print()
            else:
                print("  暂无在线设备")
            return True
        else:
            print(f"❌ 请求失败，状态码：{response.status_code}")
            return False
    
    except requests.exceptions.ConnectionError:
        print("❌ 无法连接到 MQTT 状态守护进程")
        return False
    except Exception as e:
        print(f"❌ 发生错误：{str(e)}")
        return False

if __name__ == "__main__":
    print("=" * 60)
    print("MQTT 设备节点管理工具")
    print("=" * 60)
    
    # 先列出所有在线设备
    list_nodes()
    
    # 询问是否要删除特定节点
    print("\n操作选项:")
    print("1. 删除指定节点")
    print("2. 退出")
    
    choice = input("\n请选择操作 (1/2): ").strip()
    
    if choice == "1":
        client_id = input("请输入要删除的设备 ID: ").strip()
        if client_id:
            remove_node(client_id)
            print("\n刷新设备列表...")
            list_nodes()
        else:
            print("❌ 设备 ID 不能为空")
    elif choice == "2":
        print("退出")
    else:
        print("❌ 无效的选择")
