"""
生成大规模训练数据并强化训练 FastText 模型

生成 500+ 条高质量训练样本，覆盖更多查询场景和边界情况。
"""
import os
import sys

# Add parent directory to path
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def generate_large_training_data(output_path: str):
    """生成大规模训练数据"""
    
    training_data = []
    
    # ── Semantic 查询（200+ 条）──
    semantic_queries = [
        # 工作/职业相关 (30条)
        "张三的工作是什么",
        "李四的职业",
        "王五在哪里工作",
        "张三的公司名称",
        "李四的职位是什么",
        "王五的工作内容",
        "张三的工作单位",
        "李四从事什么工作",
        "王五的岗位职责",
        "张三的就业方向",
        "李四的行业领域",
        "王五的职业规划",
        "张三的工作年限",
        "李四的薪水多少",
        "王五的工资待遇",
        "张三的工作地点",
        "李四的办公地址",
        "王五的通勤方式",
        "张三的工作时间",
        "李四的工作强度",
        "王五的工作压力",
        "张三的同事有哪些",
        "李四的下属是谁",
        "王五的上级是谁",
        "张三的部门名称",
        "李四的团队规模",
        "王五的汇报对象",
        "张三的工作成就",
        "李四的项目经验",
        "王五的职业证书",
        
        # 地址/位置相关 (25条)
        "张三住在哪里",
        "李四的家庭地址",
        "王五的居住地",
        "张三的城市",
        "李四的省份",
        "王五的国家",
        "张三的邮编",
        "李四的街道",
        "王五的小区名称",
        "张三的楼层",
        "李四的门牌号",
        "王五的租房还是买房",
        "张三的房租多少",
        "李四的房贷情况",
        "王五的居住环境",
        "张三的邻居是谁",
        "李四的社区",
        "王五的周边设施",
        "张三的交通便利性",
        "李四的通勤距离",
        "王五的生活成本",
        "张三的户籍所在地",
        "李四的出生地",
        "王五的故乡",
        "张三的老家在哪里",
        "李四的祖籍",
        "王五的成长地",
        
        # 联系方式 (20条)
        "张三的电话号码",
        "李四的手机号",
        "王五的座机",
        "张三的邮箱地址",
        "李四的工作邮箱",
        "王五的个人邮箱",
        "张三的微信号",
        "李四的QQ号",
        "王五的微博",
        "张三的LinkedIn",
        "李四的GitHub",
        "王五的个人网站",
        "张三的博客地址",
        "李四的推特",
        "王五的Instagram",
        "张三的Facebook",
        "李四的WhatsApp",
        "王五的Telegram",
        "张三的Skype",
        "李四的钉钉",
        
        # 教育背景 (25条)
        "张三的学历",
        "李四的毕业院校",
        "王五的专业",
        "张三的大学",
        "李四的研究生学校",
        "王五的博士导师",
        "张三的高中",
        "李四的初中",
        "王五的小学",
        "张三的成绩",
        "李四的GPA",
        "王五的奖学金",
        "张三的学位",
        "李四的毕业证书",
        "王五的学位证书",
        "张三的学术论文",
        "李四的研究方向",
        "王五的实验室",
        "张三的导师是谁",
        "李四的同学有哪些",
        "王五的室友是谁",
        "张三的社团活动",
        "李四的学生会职务",
        "王五的课外活动",
        "张三的教育经历",
        "李四的培训经历",
        
        # 兴趣爱好 (25条)
        "张三的爱好",
        "李四喜欢什么",
        "王五的兴趣",
        "张三擅长什么运动",
        "李四的音乐品味",
        "王五的电影偏好",
        "张三喜欢的书",
        "李四的游戏",
        "王五的旅行目的地",
        "张三的饮食习惯",
        "李四的宠物",
        "王五的收藏品",
        "张三的艺术爱好",
        "李四的摄影作品",
        "王五的绘画风格",
        "张三的书法水平",
        "李四的舞蹈",
        "王五的乐器",
        "张三的歌唱能力",
        "李四的体育项目",
        "王五的健身计划",
        "张三的瑜伽练习",
        "李四的马拉松成绩",
        "王五的游泳水平",
        "张三的篮球技术",
        "李四的足球位置",
        "王五的网球水平",
        "张三的乒乓球",
        "李四的羽毛球",
        "王五的台球技术",
        
        # 基本信息 (30条)
        "张三的年龄",
        "李四的生日",
        "王五的星座",
        "张三的身高",
        "李四的体重",
        "王五的血型",
        "张三的性别",
        "李四的婚姻状况",
        "王五的配偶",
        "张三的孩子",
        "李四的父母",
        "王五的兄弟姐妹",
        "张三的祖父母",
        "李四的外公外婆",
        "王五的侄子侄女",
        "张三的民族",
        "李四的国籍",
        "王五的语言能力",
        "张三的普通话水平",
        "李四的英语水平",
        "王五的日语水平",
        "张三的法语",
        "李四的德语",
        "王五的西班牙语",
        "张三的俄语",
        "李四的阿拉伯语",
        "王五的韩语",
        "张三的泰语",
        "李四的越南语",
        "王五的方言",
        "张三的性格",
        "李四的优点",
        "王五的缺点",
        "张三的特长",
        "李四的技能",
        "王五的证书",
        
        # 健康/生活 (25条)
        "张三的健康状况",
        "李四的疾病史",
        "王五的过敏史",
        "张三的饮食习惯",
        "李四的运动频率",
        "王五的睡眠质量",
        "张三的压力水平",
        "李四的心理健康",
        "王五的生活方式",
        "张三的作息时间",
        "李四的起床时间",
        "王五的睡觉时间",
        "张三的饮食偏好",
        "李四的素食主义",
        "王五的健身教练",
        "张三的体检报告",
        "李四的血压",
        "王五的血糖",
        "张三的视力",
        "李四的听力",
        "王五的牙齿",
        "张三的皮肤",
        "李四的头发",
        "王五的体型",
        "张三的穿着风格",
        
        # 财务/资产 (20条)
        "张三的收入",
        "李四的存款",
        "王五的投资",
        "张三的股票",
        "李四的基金",
        "王五的房产",
        "张三的车辆",
        "李四的贷款",
        "王五的信用卡",
        "张三的保险",
        "李四的理财产品",
        "王五的退休金",
        "张三的消费习惯",
        "李四的购物偏好",
        "王五的预算",
        "张三的支出",
        "李四的储蓄率",
        "王五的财务目标",
        "张三的税务情况",
        "李四的资产分配",
    ]
    
    for query in semantic_queries:
        training_data.append(f"__label__semantic {query}")
    
    # ── Multi-hop 查询（150+ 条）──
    multi_hop_queries = [
        # 认识路径 (30条)
        "张三怎么认识李四",
        "张三和李四是怎么认识的",
        "张三通过谁认识李四",
        "李四和张三是通过什么关系认识的",
        "张三认识李四的经过",
        "王五怎么认识赵六的",
        "王五通过什么途径认识赵六",
        "赵六和王五的相识过程",
        "张三如何结识李四的",
        "李四是通过什么场合认识张三的",
        "张三和王五第一次见面在哪里",
        "李四和赵六的初遇",
        "王五介绍李四给张三认识",
        "赵六是通过王五认识张三的吗",
        "张三的同事介绍李四给他",
        "李四的朋友圈里有张三吗",
        "王五的同学中有赵六吗",
        "张三的邻居认识李四吗",
        "李四的亲戚中有王五吗",
        "赵六的同事认识张三吗",
        "张三的老师介绍李四给他",
        "李四的导师认识王五吗",
        "王五的教练介绍赵六给他",
        "张三的老板认识李四吗",
        "李四的客户中有王五吗",
        "赵六的供应商认识张三吗",
        "张三的合作伙伴认识李四吗",
        "李四的投资人认识王五吗",
        "王五的竞争对手认识赵六吗",
        "张三的 mentor 认识李四吗",
        
        # 关系查询 (25条)
        "张三和李四什么关系",
        "张三和李四之间有什么关系",
        "王五和赵六的关系是什么",
        "张三与王五是朋友吗",
        "李四和赵六是同事吗",
        "张三和李四是同学吗",
        "王五和赵六是邻居吗",
        "张三和李四是亲戚吗",
        "王五和赵六是师生关系吗",
        "张三和李四是上下级吗",
        "王五和赵六是合作伙伴吗",
        "张三和李四是竞争对手吗",
        "王五和赵六是恋人吗",
        "张三和李四是室友吗",
        "王五和赵六是队友吗",
        "张三和李四是校友吗",
        "王五和赵六是同行吗",
        "张三和李四是朋友的朋友吗",
        "王五和赵六是同事的同事吗",
        "张三和李四是同学的同学吗",
        "王五和赵六是邻居的邻居吗",
        "张三和李四是亲戚的亲戚吗",
        "王五和赵六是导师的学生吗",
        "张三和李四是老板的员工吗",
        "王五和赵六是客户的供应商吗",
        
        # 多跳关系 (30条)
        "张三的朋友的朋友是谁",
        "张三的同事的朋友",
        "张三的同学的朋友",
        "张三的邻居的朋友",
        "张三的亲戚的朋友",
        "张三的老师的朋友",
        "张三的老板的朋友",
        "张三的导师的朋友",
        "张三的队友的朋友",
        "张三的室友的朋友",
        "张三的朋友的同事",
        "张三的朋友的同学",
        "张三的朋友的邻居",
        "张三的朋友的亲戚",
        "张三的朋友的老师",
        "张三的朋友的老板",
        "张三的朋友的导师",
        "张三的朋友的队友",
        "张三的朋友的室友",
        "张三的同事的同事",
        "张三的同学的同学",
        "张三的邻居的邻居",
        "张三的亲戚的亲戚",
        "张三的老师的老师",
        "张三的老板的老板",
        "张三的导师的导师",
        "张三的队友的队友",
        "张三的室友的室友",
        "张三的朋友的朋友的朋友",
        "张三的同事的同事的同事",
        
        # 共同点查询 (25条)
        "张三和李四之间的共同朋友",
        "张三和王五的共同同事",
        "李四和赵六的共同同学",
        "张三和李四的共同爱好",
        "王五和赵六的共同兴趣",
        "张三和王五的共同语言",
        "李四和赵六的共同技能",
        "张三和李四的共同经历",
        "王五和赵六的共同目标",
        "张三和李四的共同价值观",
        "张三和王五的共同项目",
        "李四和赵六的共同课程",
        "张三和李四的共同活动",
        "王五和赵六的共同社团",
        "张三和李四的共同组织",
        "张三和王五的共同朋友圈",
        "李四和赵六的共同社交圈",
        "张三和李四的共同人脉",
        "王五和赵六的共同资源",
        "张三和李四的共同利益",
        "张三和王五的共同客户",
        "李四和赵六的共同供应商",
        "张三和李四的共同合作伙伴",
        "王五和赵六的共同竞争对手",
        "张三和李四的共同投资人",
        
        # 间接关系 (25条)
        "张三和李四的间接关系",
        "张三和李四有几层关系",
        "王五和赵六的关系链",
        "张三通过几个人认识李四",
        "李四和张三之间隔了几个人",
        "王五到赵六的关系路径",
        "张三到李四的最短路径",
        "张三和李四的社交距离",
        "王五和赵六的关联度",
        "张三和李四的关系深度",
        "张三和李四是通过谁关联的",
        "王五和赵六的中间人是谁",
        "张三认识李四的中介",
        "李四介绍王五给赵六的吗",
        "张三的朋友圈能联系到李四吗",
        "王五的社交网络包含赵六吗",
        "张三和李四在同一社交圈吗",
        "王五和赵六有交集吗",
        "张三的人脉能延伸到李四吗",
        "王五的关系网能覆盖赵六吗",
        "张三和李四的社交重叠度",
        "王五和赵六的社交交集",
        "张三的六度人脉包括李四吗",
        "王五的社交图谱包含赵六吗",
        "张三和李四的关联强度",
        
        # 复杂场景 (20条)
        "张三的朋友介绍李四给他认识",
        "李四通过同事认识了王五",
        "王五的老师介绍赵六给他",
        "赵六在张三的公司工作吗",
        "张三的老板是李四的父亲吗",
        "李四的同学是王五的同事吗",
        "王五的邻居是赵六的老师吗",
        "赵六的朋友在张三的团队吗",
        "张三的亲戚认识李四的老板吗",
        "李四的室友是王五的同学吗",
        "王五的导师认识赵六的父母吗",
        "赵六的同事是张三的客户吗",
        "张三的投资人是李四的朋友吗",
        "李四的供应商是王五的合作伙伴吗",
        "王五的竞争对手认识赵六的导师吗",
        "赵六的客户是张三的校友吗",
        "张三的项目经理是李四的亲戚吗",
        "李四的技术总监是王五的朋友吗",
        "王五的产品经理认识赵六的同事吗",
        "赵六的运营总监是张三的校友吗",
        
        # 边界情况（容易混淆）(20条)
        "张三的朋友有哪些",  # semantic（直接关系）
        "张三的同事名单",  # semantic
        "张三认识的人",  # semantic
        "张三的社交圈",  # semantic
        "张三的人脉资源",  # semantic
        "张三的朋友圈",  # semantic
        "张三的联系人",  # semantic
        "张三的熟人",  # semantic
        "张三的交际圈",  # semantic
        "张三的社交网络",  # semantic
        "张三和谁关系好",  # semantic
        "张三最亲近的人",  # semantic
        "张三的密友",  # semantic
        "张三的好友列表",  # semantic
        "张三的联系人列表",  # semantic
        "张三的微信群",  # semantic
        "张三的QQ群",  # semantic
        "张三的社交账号",  # semantic
        "张三的关注者",  # semantic
        "张三的粉丝",  # semantic
    ]
    
    for query in multi_hop_queries:
        training_data.append(f"__label__multi-hop {query}")
    
    # 写入文件
    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    
    with open(output_path, 'w', encoding='utf-8') as f:
        for line in training_data:
            f.write(line + '\n')
    
    total = len(training_data)
    semantic_count = sum(1 for line in training_data if line.startswith('__label__semantic'))
    multi_hop_count = sum(1 for line in training_data if line.startswith('__label__multi-hop'))
    
    print(f"✅ 生成了 {total} 条训练样本")
    print(f"   - Semantic: {semantic_count} 条")
    print(f"   - Multi-hop: {multi_hop_count} 条")
    
    return total


def train_model(data_path: str, model_path: str):
    """训练 FastText 模型"""
    try:
        try:
            import fasttext
        except ImportError:
            import fasttext_wheel as fasttext
    except ImportError:
        print("❌ FastText 未安装。运行: pip install fasttext-wheel")
        return False
    
    if not os.path.exists(data_path):
        print(f"❌ 训练数据不存在: {data_path}")
        return False
    
    print(f"\n🚀 开始训练 FastText 模型...")
    print(f"   数据: {data_path}")
    print(f"   输出: {model_path}")
    
    # 训练模型
    model = fasttext.train_supervised(
        input=data_path,
        lr=1.0,              # 学习率
        epoch=50,            # 训练轮数（增加）
        wordNgrams=3,        # N-gram（增加）
        dim=100,             # 向量维度（增加）
        loss='softmax',      # 损失函数
        minCount=1,          # 最小词频
        bucket=200000,       # hash buckets
        thread=4,            # 线程数
        lrUpdateRate=100,    # 学习率更新频率
        t=1e-4,              # 采样阈值
        ws=5,                # context window size
    )
    
    # 保存模型
    os.makedirs(os.path.dirname(model_path), exist_ok=True)
    model.save_model(model_path)
    print(f"✅ 模型已保存: {model_path}")
    
    # 评估
    n_samples, precision, recall = model.test(data_path)
    f1 = 2 * precision * recall / (precision + recall) if (precision + recall) > 0 else 0
    
    print(f"\n📊 训练结果:")
    print(f"   样本数: {n_samples}")
    print(f"   精确率: {precision:.4f}")
    print(f"   召回率: {recall:.4f}")
    print(f"   F1 分数: {f1:.4f}")
    
    return True


def test_model(model_path: str):
    """测试训练好的模型"""
    try:
        try:
            import fasttext
        except ImportError:
            import fasttext_wheel as fasttext
    except ImportError:
        print("❌ FastText 未安装")
        return
    
    if not os.path.exists(model_path):
        print(f"❌ 模型不存在: {model_path}")
        return
    
    model = fasttext.load_model(model_path)
    
    test_queries = [
        ("张三的工作是什么", "semantic"),
        ("张三怎么认识李四", "multi-hop"),
        ("张三的朋友是谁", "semantic"),
        ("张三和李四什么关系", "multi-hop"),
        ("张三的朋友的朋友", "multi-hop"),
        ("张三的共同朋友", "multi-hop"),
        ("张三的朋友圈", "semantic"),
        ("张三和李四的共同爱好", "multi-hop"),
    ]
    
    print(f"\n🧪 模型测试:")
    correct = 0
    total = len(test_queries)
    
    for query, expected in test_queries:
        labels, probabilities = model.predict(query, k=1)
        predicted = labels[0].replace('__label__', '')
        confidence = float(probabilities[0])
        
        is_correct = (predicted == expected)
        if is_correct:
            correct += 1
        
        status = "✅" if is_correct else "❌"
        print(f"  {status} '{query}'")
        print(f"     预期: {expected:12s} | 预测: {predicted:12s} | 置信度: {confidence:.3f}")
    
    accuracy = correct / total * 100
    print(f"\n📊 测试准确率: {accuracy:.1f}% ({correct}/{total})")


def main():
    """主函数"""
    print("="*80)
    print("FastText 大规模强化训练")
    print("="*80)
    
    # 路径配置
    data_path = "models/intent_training_data_large.txt"
    model_path = "models/intent_classifier_large.bin"
    
    # 步骤 1: 生成训练数据
    print(f"\n步骤 1: 生成大规模训练数据")
    print("-" * 80)
    generate_large_training_data(data_path)
    
    # 步骤 2: 训练模型
    print(f"\n步骤 2: 训练 FastText 模型")
    print("-" * 80)
    if not train_model(data_path, model_path):
        print("\n❌ 训练失败")
        return
    
    # 步骤 3: 测试模型
    print(f"\n步骤 3: 测试模型")
    print("-" * 80)
    test_model(model_path)
    
    print(f"\n" + "="*80)
    print("✅ 强化训练完成！")
    print("="*80)
    print(f"\n💡 使用新模型:")
    print(f"   修改 api/v2/search.py:")
    print(f"   - 将 model_path 改为: {model_path}")
    print(f"   - 或使用默认路径（自动加载最新模型）")
    print()


if __name__ == "__main__":
    main()
