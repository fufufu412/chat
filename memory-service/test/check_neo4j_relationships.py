"""检查 Neo4j 数据库中的关系链"""
from neo4j import GraphDatabase
import os
from dotenv import load_dotenv

load_dotenv()

NEO4J_URI = os.getenv("NEO4J_URI", "bolt://localhost:7687")
NEO4J_USER = os.getenv("NEO4J_USER", "neo4j")
NEO4J_PASSWORD = os.getenv("NEO4J_PASSWORD", "password")

def check_relationships():
    """检查所有关系"""
    uri = NEO4J_URI
    auth = (NEO4J_USER, NEO4J_PASSWORD)
    
    print("="*80)
    print("检查 Neo4j 关系链")
    print("="*80)
    
    with GraphDatabase.driver(uri, auth=auth) as driver:
        with driver.session() as session:
            # 1. 查看所有实体
            print("\n📊 所有实体:")
            result = session.run("""
                MATCH (e:Entity)
                RETURN e.name AS name, e.type AS type
                ORDER BY e.name
            """)
            entities = [dict(r) for r in result]
            for e in entities:
                print(f"  - {e['name']} ({e['type']})")
            
            # 2. 查看所有关系
            print(f"\n🔗 所有关系 ({len(entities)} 个实体):")
            result = session.run("""
                MATCH (e1:Entity)-[r:RELATED_TO]->(e2:Entity)
                WHERE r.valid_until IS NULL
                RETURN e1.name AS from_entity, e2.name AS to_entity, 
                       r.description AS description
                ORDER BY e1.name, e2.name
            """)
            relationships = [dict(r) for r in result]
            for rel in relationships:
                desc = rel['description'] or 'N/A'
                print(f"  {rel['from_entity']} → {rel['to_entity']}: {desc}")
            
            # 3. 检查张三的关系链
            print("\n🔍 张三的关系链:")
            result = session.run("""
                MATCH path = (start:Entity {name: '张三'})-[:RELATED_TO*1..3]->(end:Entity)
                WHERE ALL(r IN relationships(path) WHERE r.valid_until IS NULL)
                RETURN path,
                       [n IN nodes(path) | n.name] AS entities,
                       [r IN relationships(path) | r.description] AS descriptions,
                       length(path) AS hop_count
                ORDER BY hop_count ASC
                LIMIT 20
            """)
            paths = [dict(r) for r in result]
            
            if paths:
                print(f"  找到 {len(paths)} 条路径:")
                for p in paths[:10]:
                    entities = p['entities']
                    descriptions = p['descriptions']
                    hop = p['hop_count']
                    print(f"    {hop}跳: {' → '.join(entities)}")
                    if descriptions:
                        print(f"         关系: {' → '.join([d or 'N/A' for d in descriptions])}")
            else:
                print("  ⚠️  未找到任何路径")
            
            # 4. 检查李四的关系
            print("\n🔍 李四的关系:")
            result = session.run("""
                MATCH (e1:Entity {name: '李四'})-[r:RELATED_TO]->(e2:Entity)
                WHERE r.valid_until IS NULL
                RETURN e2.name AS to_entity, r.description AS description
            """)
            li4_rels = [dict(r) for r in result]
            if li4_rels:
                for rel in li4_rels:
                    desc = rel['description'] or 'N/A'
                    print(f"  李四 → {rel['to_entity']}: {desc}")
            else:
                print("  ⚠️  李四没有关系")

if __name__ == "__main__":
    check_relationships()
