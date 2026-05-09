package com.example.chat.core.task

import com.example.chat.core.role.BotRole
import com.example.chat.infra.storage.TaskRuleEntity
import com.example.chat.infra.storage.TriggerType
import com.example.chat.infra.storage.ActionType
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Configuration for creating/updating a task rule
 */
data class TaskRuleConfig(
    val roleId: String,
    val name: String,
    val description: String,
    val triggerType: TriggerType,
    val triggerConfig: String,
    val actionType: ActionType,
    val actionConfig: String,
    val isRecurring: Boolean = true  // 是否重复执行，默认true
)

/**
 * Task execution result
 */
sealed class TaskResult {
    data class Success(val message: String, val botMessageId: String?) : TaskResult()
    data class Failure(val error: String) : TaskResult()
}

/**
 * Interface for task rule management
 */
interface TaskRuleManager {
    fun getAllRules(): Flow<List<TaskRuleEntity>>
    fun getEnabledRules(): Flow<List<TaskRuleEntity>>
    suspend fun getEnabledRulesOnce(): List<TaskRuleEntity>
    suspend fun getRuleById(id: String): TaskRuleEntity?
    suspend fun createRule(config: TaskRuleConfig): TaskRuleEntity
    suspend fun updateRule(id: String, config: TaskRuleConfig): TaskRuleEntity?
    suspend fun deleteRule(id: String): Boolean
    suspend fun setRuleEnabled(id: String, enabled: Boolean)
    suspend fun executeTask(rule: TaskRuleEntity): TaskResult
    suspend fun updateTriggerTimes(ruleId: String, lastTriggered: Long, nextTrigger: Long?)
    suspend fun recordFailure(ruleId: String, error: String)
}

/**
 * Default implementation of TaskRuleManager
 */
@Singleton
class DefaultTaskRuleManager @Inject constructor(
    private val taskRuleDao: com.example.chat.infra.storage.TaskRuleDao,
    private val roleManager: com.example.chat.core.role.RoleManager,
    private val taskExecutor: TaskExecutor,
    private val gson: Gson
) : TaskRuleManager {

    override fun getAllRules(): Flow<List<TaskRuleEntity>> = taskRuleDao.getAllRules()

    override fun getEnabledRules(): Flow<List<TaskRuleEntity>> = taskRuleDao.getEnabledRules()

    override suspend fun getEnabledRulesOnce(): List<TaskRuleEntity> = taskRuleDao.getEnabledRulesOnce()

    override suspend fun getRuleById(id: String): TaskRuleEntity? = taskRuleDao.getRuleById(id)

    override suspend fun createRule(config: TaskRuleConfig): TaskRuleEntity {
        val rule = TaskRuleEntity(
            id = UUID.randomUUID().toString(),
            roleId = config.roleId,
            name = config.name,
            description = config.description,
            triggerType = config.triggerType.name,
            triggerConfig = config.triggerConfig,
            actionType = config.actionType.name,
            actionConfig = config.actionConfig,
            isEnabled = true,
            isRecurring = config.isRecurring,
            createdAt = System.currentTimeMillis()
        )
        taskRuleDao.insertRule(rule)
        return rule
    }

    override suspend fun updateRule(id: String, config: TaskRuleConfig): TaskRuleEntity? {
        val existing = taskRuleDao.getRuleById(id) ?: return null
        val updated = existing.copy(
            roleId = config.roleId,
            name = config.name,
            description = config.description,
            triggerType = config.triggerType.name,
            triggerConfig = config.triggerConfig,
            actionType = config.actionType.name,
            actionConfig = config.actionConfig,
            isRecurring = config.isRecurring
        )
        taskRuleDao.updateRule(updated)
        return updated
    }

    override suspend fun deleteRule(id: String): Boolean {
        val rule = taskRuleDao.getRuleById(id) ?: return false
        taskRuleDao.deleteRule(rule)
        return true
    }

    override suspend fun setRuleEnabled(id: String, enabled: Boolean) {
        taskRuleDao.setEnabled(id, enabled)
    }

    override suspend fun executeTask(rule: TaskRuleEntity): TaskResult {
        return taskExecutor.execute(rule)
    }

    override suspend fun updateTriggerTimes(ruleId: String, lastTriggered: Long, nextTrigger: Long?) {
        taskRuleDao.updateTriggerTimes(ruleId, lastTriggered, nextTrigger)
    }

    override suspend fun recordFailure(ruleId: String, error: String) {
        taskRuleDao.recordFailure(ruleId, error)
    }
}
