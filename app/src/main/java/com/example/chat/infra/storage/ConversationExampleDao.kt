package com.example.chat.infra.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Delete

/**
 * 对话示例数据访问对象
 */
@Dao
interface ConversationExampleDao {

    /**
     * 插入示例
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(example: ConversationExampleEntity)

    /**
     * 批量插入示例
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(examples: List<ConversationExampleEntity>)

    /**
     * 更新示例
     */
    @Update
    suspend fun update(example: ConversationExampleEntity)

    /**
     * 删除示例
     */
    @Delete
    suspend fun delete(example: ConversationExampleEntity)

    /**
     * 根据 ID 删除示例
     */
    @Query("DELETE FROM conversation_examples WHERE id = :id")
    suspend fun deleteById(id: String)

    /**
     * 删除角色的所有示例
     */
    @Query("DELETE FROM conversation_examples WHERE roleId = :roleId")
    suspend fun deleteByRoleId(roleId: String)

    /**
     * 根据 ID 获取示例
     */
    @Query("SELECT * FROM conversation_examples WHERE id = :id")
    suspend fun getById(id: String): ConversationExampleEntity?

    /**
     * 获取角色的所有示例
     */
    @Query("SELECT * FROM conversation_examples WHERE roleId = :roleId ORDER BY priority ASC")
    suspend fun getByRoleId(roleId: String): List<ConversationExampleEntity>

    /**
     * 获取角色的示例（限制数量）
     */
    @Query("SELECT * FROM conversation_examples WHERE roleId = :roleId ORDER BY priority ASC LIMIT :limit")
    suspend fun getByRoleId(roleId: String, limit: Int): List<ConversationExampleEntity>

    /**
     * 获取角色的内置示例
     */
    @Query("SELECT * FROM conversation_examples WHERE roleId = :roleId AND source = 'BUILTIN' ORDER BY priority ASC")
    suspend fun getBuiltinExamples(roleId: String): List<ConversationExampleEntity>

    /**
     * 获取角色的用户自定义示例
     */
    @Query("SELECT * FROM conversation_examples WHERE roleId = :roleId AND source = 'USER_DEFINED' ORDER BY priority ASC")
    suspend fun getUserDefinedExamples(roleId: String): List<ConversationExampleEntity>

    /**
     * 获取所有示例
     */
    @Query("SELECT * FROM conversation_examples ORDER BY roleId, priority ASC")
    suspend fun getAll(): List<ConversationExampleEntity>

    /**
     * 统计角色的示例数量
     */
    @Query("SELECT COUNT(*) FROM conversation_examples WHERE roleId = :roleId")
    suspend fun countByRoleId(roleId: String): Int

    /**
     * 检查示例是否存在
     */
    @Query("SELECT EXISTS(SELECT 1 FROM conversation_examples WHERE id = :id)")
    suspend fun exists(id: String): Boolean
}
