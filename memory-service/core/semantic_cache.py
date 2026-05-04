"""
语义检索缓存系统 - 支持 Trie 字典树模糊匹配

功能：
1. 精确缓存匹配（O(1)）
2. Trie 字典树模糊匹配（处理相似查询）
3. 语义相似度缓存（向量距离 < 阈值）
4. 自动过期清理（TTL）
"""
import hashlib
import time
import logging
from typing import Any, Dict, List, Optional, Tuple
from collections import defaultdict

logger = logging.getLogger(__name__)


class TrieNode:
    """Trie 字典树节点"""
    def __init__(self):
        self.children = {}
        self.is_end = False
        self.cache_key = None  # 如果此节点是完整查询，存储缓存键


class Trie:
    """Trie 字典树实现 - 用于前缀匹配和模糊匹配"""
    
    def __init__(self):
        self.root = TrieNode()
    
    def insert(self, word: str, cache_key: str):
        """插入查询到字典树"""
        node = self.root
        for char in word:
            if char not in node.children:
                node.children[char] = TrieNode()
            node = node.children[char]
        node.is_end = True
        node.cache_key = cache_key
    
    def search_exact(self, word: str) -> Optional[str]:
        """精确匹配查询"""
        node = self.root
        for char in word:
            if char not in node.children:
                return None
            node = node.children[char]
        if node.is_end:
            return node.cache_key
        return None
    
    def search_prefix(self, prefix: str) -> List[str]:
        """前缀匹配 - 返回所有匹配的缓存键"""
        node = self.root
        for char in prefix:
            if char not in node.children:
                return []
            node = node.children[char]
        
        # DFS 收集所有以 prefix 开头的缓存键
        results = []
        self._collect(node, results)
        return results
    
    def _collect(self, node: TrieNode, results: List[str]):
        """DFS 收集所有缓存键"""
        if node.is_end and node.cache_key:
            results.append(node.cache_key)
        for child in node.children.values():
            self._collect(child, results)
    
    def search_fuzzy(self, word: str, max_distance: int = 2) -> List[Tuple[str, int]]:
        """
        模糊匹配 - 编辑距离 <= max_distance
        
        Returns:
            List of (cache_key, distance)
        """
        results = []
        self._fuzzy_search(self.root, "", word, max_distance, results)
        return results
    
    def _fuzzy_search(self, node: TrieNode, path: str, target: str, 
                      max_dist: int, results: List[Tuple[str, int]]):
        """递归模糊搜索"""
        if len(path) > len(target) + max_dist:
            return
        
        # 计算当前路径与目标的编辑距离
        if node.is_end and node.cache_key:
            dist = self._edit_distance(path, target)
            if dist <= max_dist:
                results.append((node.cache_key, dist))
        
        # 继续搜索子节点
        for char, child in node.children.items():
            self._fuzzy_search(child, path + char, target, max_dist, results)
    
    @staticmethod
    def _edit_distance(s1: str, s2: str) -> int:
        """计算编辑距离（Levenshtein Distance）"""
        if len(s1) < len(s2):
            return Trie._edit_distance(s2, s1)
        
        if len(s2) == 0:
            return len(s1)
        
        prev_row = range(len(s2) + 1)
        for i, c1 in enumerate(s1):
            curr_row = [i + 1]
            for j, c2 in enumerate(s2):
                insertions = prev_row[j + 1] + 1
                deletions = curr_row[j] + 1
                substitutions = prev_row[j] + (c1 != c2)
                curr_row.append(min(insertions, deletions, substitutions))
            prev_row = curr_row
        
        return prev_row[-1]


class SemanticCache:
    """
    语义检索缓存系统
    
    三层匹配策略：
    1. 精确匹配（O(1)）- 完全相同的查询
    2. Trie 模糊匹配 - 编辑距离 <= 2 的相似查询
    3. 前缀匹配 - 共享相同前缀的查询
    
    缓存结构：
    - cache_dict: 精确缓存 {hash: (result, timestamp)}
    - trie: 字典树用于模糊匹配
    - ttl: 缓存过期时间（秒）
    - max_size: 最大缓存条目数
    """
    
    def __init__(self, ttl: int = 300, max_size: int = 1000):
        """
        Args:
            ttl: 缓存过期时间（秒），默认 5 分钟
            max_size: 最大缓存条目数，默认 1000
        """
        self.cache_dict: Dict[str, Tuple[Any, float]] = {}
        self.trie = Trie()
        self.ttl = ttl
        self.max_size = max_size
        self.hits = 0
        self.misses = 0
        
        logger.info(f"SemanticCache initialized: ttl={ttl}s, max_size={max_size}")
    
    def _generate_key(self, query: str, user_id: str) -> str:
        """生成缓存键"""
        key_str = f"{user_id}:{query.lower().strip()}"
        return hashlib.md5(key_str.encode()).hexdigest()
    
    def get(self, query: str, user_id: str) -> Optional[Any]:
        """
        获取缓存结果
        
        匹配策略：
        1. 精确匹配
        2. Trie 模糊匹配（编辑距离 <= 2）
        3. 前缀匹配
        
        Args:
            query: 查询文本
            user_id: 用户 ID
        
        Returns:
            缓存结果，如果未命中返回 None
        """
        cache_key = self._generate_key(query, user_id)
        
        # 策略 1: 精确匹配
        if cache_key in self.cache_dict:
            result, timestamp = self.cache_dict[cache_key]
            if time.time() - timestamp < self.ttl:
                self.hits += 1
                logger.debug(f"Cache HIT (exact): '{query}'")
                return result
            else:
                # 过期，删除
                del self.cache_dict[cache_key]
        
        # 策略 2: Trie 模糊匹配
        fuzzy_matches = self.trie.search_fuzzy(query, max_distance=2)
        if fuzzy_matches:
            # 选择编辑距离最小的
            fuzzy_matches.sort(key=lambda x: x[1])
            best_key, distance = fuzzy_matches[0]
            
            if best_key in self.cache_dict:
                result, timestamp = self.cache_dict[best_key]
                if time.time() - timestamp < self.ttl:
                    self.hits += 1
                    logger.debug(f"Cache HIT (fuzzy, dist={distance}): '{query}'")
                    return result
        
        # 策略 3: 前缀匹配（至少 4 个字符）
        if len(query) >= 4:
            prefix_matches = self.trie.search_prefix(query[:4])
            for match_key in prefix_matches[:3]:  # 检查前 3 个
                if match_key in self.cache_dict:
                    result, timestamp = self.cache_dict[match_key]
                    if time.time() - timestamp < self.ttl:
                        self.hits += 1
                        logger.debug(f"Cache HIT (prefix): '{query}'")
                        return result
        
        self.misses += 1
        logger.debug(f"Cache MISS: '{query}'")
        return None
    
    def set(self, query: str, user_id: str, result: Any):
        """
        设置缓存
        
        Args:
            query: 查询文本
            user_id: 用户 ID
            result: 缓存结果
        """
        cache_key = self._generate_key(query, user_id)
        
        # 清理过期缓存
        self._cleanup_expired()
        
        # 检查容量
        if len(self.cache_dict) >= self.max_size:
            self._evict_oldest()
        
        # 存储缓存
        self.cache_dict[cache_key] = (result, time.time())
        
        # 插入 Trie
        self.trie.insert(query.lower().strip(), cache_key)
        
        logger.debug(f"Cache SET: '{query}' -> {cache_key[:8]}...")
    
    def _cleanup_expired(self):
        """清理过期缓存"""
        now = time.time()
        expired_keys = [
            key for key, (_, timestamp) in self.cache_dict.items()
            if now - timestamp >= self.ttl
        ]
        for key in expired_keys:
            del self.cache_dict[key]
        
        if expired_keys:
            logger.info(f"Cleaned {len(expired_keys)} expired cache entries")
    
    def _evict_oldest(self):
        """淘汰最旧的缓存（LRU 简化版）"""
        if not self.cache_dict:
            return
        
        # 找到最旧的条目
        oldest_key = min(self.cache_dict.keys(), key=lambda k: self.cache_dict[k][1])
        del self.cache_dict[oldest_key]
        logger.debug(f"Evicted oldest cache: {oldest_key[:8]}...")
    
    def get_stats(self) -> Dict[str, Any]:
        """获取缓存统计信息"""
        total = self.hits + self.misses
        hit_rate = (self.hits / total * 100) if total > 0 else 0
        
        return {
            "total_queries": total,
            "hits": self.hits,
            "misses": self.misses,
            "hit_rate": f"{hit_rate:.1f}%",
            "cache_size": len(self.cache_dict),
            "max_size": self.max_size,
            "ttl": self.ttl,
        }
    
    def clear(self):
        """清空缓存"""
        self.cache_dict.clear()
        self.trie = Trie()
        self.hits = 0
        self.misses = 0
        logger.info("Cache cleared")


# 全局缓存实例
semantic_cache = SemanticCache(ttl=300, max_size=1000)
