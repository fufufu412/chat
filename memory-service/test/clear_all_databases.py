"""Clear ALL data from Neo4j, Qdrant, and Redis"""
import requests
from neo4j import GraphDatabase
from qdrant_client import QdrantClient
import redis

# Configuration
NEO4J_URI = "bolt://192.168.126.128:7687"
NEO4J_USER = "neo4j"
NEO4J_PASSWORD = "12345678"

QDRANT_URL = "http://192.168.126.128:6333"

REDIS_HOST = "192.168.126.128"
REDIS_PORT = 6379
REDIS_DB = 0
REDIS_PASSWORD = "123456"

def clear_neo4j():
    """Clear all data from Neo4j"""
    print("\n" + "="*60)
    print("清空 Neo4j 图数据库...")
    print("="*60)
    
    driver = GraphDatabase.driver(NEO4J_URI, auth=(NEO4J_USER, NEO4J_PASSWORD))
    
    with driver.session() as session:
        # Delete all relationships first
        result = session.run("MATCH ()-[r]->() DELETE r")
        print(f"✅ 删除所有关系")
        
        # Delete all nodes
        result = session.run("MATCH (n) DELETE n")
        print(f"✅ 删除所有节点")
    
    driver.close()
    print("✅ Neo4j 清空完成!")

def clear_qdrant():
    """Clear all collections in Qdrant"""
    print("\n" + "="*60)
    print("清空 Qdrant 向量数据库...")
    print("="*60)
    
    client = QdrantClient(url=QDRANT_URL)
    
    # Get all collections
    collections = client.get_collections().collections
    
    for collection in collections:
        collection_name = collection.name
        print(f"  删除集合: {collection_name}")
        client.delete_collection(collection_name=collection_name)
        print(f"  ✅ 已删除")
    
    print("✅ Qdrant 清空完成!")

def clear_redis():
    """Clear all data from Redis"""
    print("\n" + "="*60)
    print("清空 Redis 缓存...")
    print("="*60)
    
    r = redis.Redis(host=REDIS_HOST, port=REDIS_PORT, db=REDIS_DB, password=REDIS_PASSWORD)
    
    # Flush all keys in current database
    keys_count = r.dbsize()
    print(f"  当前数据库键数量: {keys_count}")
    
    r.flushdb()
    print(f"✅ 已清空当前数据库 (DB {REDIS_DB})")
    
    print("✅ Redis 清空完成!")

if __name__ == "__main__":
    print("\n" + "="*60)
    print("⚠️  警告: 这将清空所有数据库的所有数据!")
    print("="*60)
    
    try:
        clear_neo4j()
        clear_qdrant()
        clear_redis()
        
        print("\n" + "="*60)
        print("✅ 所有数据库已清空!")
        print("="*60)
        
    except Exception as e:
        print(f"\n❌ 清空失败: {e}")
        import traceback
        traceback.print_exc()
