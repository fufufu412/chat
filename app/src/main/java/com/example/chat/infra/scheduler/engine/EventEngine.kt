package com.example.chat.infra.scheduler.engine

import android.util.Log
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.data.ItineraryEntity
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.model.*
import com.example.chat.infra.scheduler.parser.ItineraryParser
import com.example.chat.infra.scheduler.parser.ScheduleValidator
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 事件驱动引擎入口
 *
 * 核心职责：
 * 1. 同步行程（syncItinerary）- 解析用户输入，创建/更新/删除任务
 * 2. 管理 ItineraryTask 的生命周期
 * 3. 分发触发器到 TriggerDispatcher
 */
@Singleton
class EventEngine @Inject constructor(
    private val itineraryParser: ItineraryParser,
    private val scheduleValidator: ScheduleValidator,
    private val triggerDispatcher: TriggerDispatcher,
    private val itineraryDao: ItineraryDao,
    private val roleManager: RoleManager,
    private val promptRuntime: PromptRuntime,
    private val gson: Gson
) {
    private val tag = "EventEngine"

    /**
     * 同步行程
     * 接收用户行程输入，解析，创建/更新/删除任务
     *
     * @param rawItinerary 用户输入的行程（自然语言/表单/ICS等）
     * @param date 行程日期
     * @param roleId 关联的AI角色ID（可选，为空则使用默认角色）
     * @return 同步结果
     */
    suspend fun syncItinerary(rawItinerary: String, date: LocalDate, roleId: String? = null): SyncResult = withContext(Dispatchers.IO) {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        Log.d(tag, "Syncing itinerary for date: $dateStr, text length: ${rawItinerary.length}")

        // 1. 获取该日期的旧行程（按roleId过滤，确保AI行程和用户行程分离）
        val effectiveRoleId = roleId ?: roleManager.getActiveRole()?.id ?: "default"
        // 始终使用 getByDateAndRole 确保精确匹配
        val oldItinerary = itineraryDao.getByDateAndRole(dateStr, effectiveRoleId)

        // 2. 解析新行程（传入roleId以使用角色绑定的模型配置）
        val newItems = itineraryParser.parse(rawItinerary, date, effectiveRoleId)

        if (newItems.isEmpty()) {
            Log.w(tag, "No valid items parsed from itinerary")
            return@withContext SyncResult(added = 0, removed = 0, error = "无法解析行程")
        }

        // 3. 取消旧任务
        var removedCount = 0
        if (oldItinerary != null) {
            val oldItems = ScheduleItemJsonConverter.toScheduleItems(oldItinerary.scheduleItemsJson)
            oldItems.forEach { item ->
                cancelTriggerForItem(item)
                removedCount++
            }
        }

        // 4. 创建新任务（使用解析时确定的effectiveRoleId）
        val finalRoleId = effectiveRoleId
        var addedCount = 0
        newItems.forEach { item ->
            createAndScheduleTask(item, finalRoleId, dateStr)
            addedCount++
        }

        // 5. 保存行程记录
        val itineraryEntity = ItineraryEntity(
            id = oldItinerary?.id ?: java.util.UUID.randomUUID().toString(),
            date = dateStr,
            roleId = finalRoleId,
            rawText = rawItinerary,
            scheduleItemsJson = ScheduleItemJsonConverter.fromScheduleItems(newItems)
        )
        itineraryDao.insert(itineraryEntity)

        val result = SyncResult(added = addedCount, removed = removedCount)
        Log.d(tag, "Itinerary synced: $result")

        return@withContext result
    }

    /**
     * 创建并调度任务
     * 支持三种触发模式：
     * 1. 只有时间触发 (datetime 有值, geofenceTrigger 为 null)
     * 2. 只有位置触发 (datetime 为 null, geofenceTrigger 有值)
     * 3. 时间+位置触发 (datetime 有值, geofenceTrigger 有值)
     */
    private fun createAndScheduleTask(item: ScheduleItem, roleId: String, itineraryDate: String) {
        val taskId = item.id

        // 构建Action列表（传入roleId用于获取角色信息构建prompt）
        val actions = buildActions(item, roleId)

        // 创建执行ID（用于幂等）
        val executionId = ItineraryTask.generateExecutionId()

        // 根据触发类型调度触发器
        if (item.hasTimeTrigger()) {
            // 有时间触发器
            val timeTrigger = createTimeTrigger(taskId, item.datetime!!)
            triggerDispatcher.scheduleItinerary(timeTrigger, itineraryDate, roleId)
            Log.d(tag, "Time trigger created for item: id=$taskId, datetime=${item.datetime}")
        }

        if (item.hasGeofenceTrigger()) {
            // 有位置触发器
            val geoTrigger = createGeofenceTrigger(taskId, item.geofenceTrigger!!)
            triggerDispatcher.scheduleItinerary(geoTrigger, itineraryDate, roleId)
            Log.d(tag, "Geofence trigger created for item: id=$taskId, config=${item.geofenceTrigger}")
        }

        Log.d(tag, "Task created and scheduled: id=$taskId, datetime=${item.datetime}, date=$itineraryDate, roleId=$roleId")
    }

    /**
     * 为单个行程项创建触发器（用于手动添加行程项）
     */
    fun createTriggerForItem(item: ScheduleItem, roleId: String, itineraryDate: String) {
        // 使用 item.id 作为 trigger.id，确保可以追溯和取消

        // 时间触发器（如果有）
        if (item.hasTimeTrigger()) {
            val timeTrigger = Trigger(
                id = item.id,
                type = Trigger.Type.TIME,
                config = TriggerConfig.TimeConfig(
                    datetime = item.datetime!!.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                ),
                taskId = item.id
            )
            triggerDispatcher.scheduleItinerary(timeTrigger, itineraryDate, roleId)
            Log.d(tag, "Time trigger created for item: id=${item.id}, datetime=${item.datetime}")
        }

        // 位置触发器（如果有）
        if (item.hasGeofenceTrigger()) {
            val geoTrigger = createGeofenceTrigger(item.id, item.geofenceTrigger!!)
            triggerDispatcher.scheduleItinerary(geoTrigger, itineraryDate, roleId)
            Log.d(tag, "Geofence trigger created for item: id=${item.id}, config=${item.geofenceTrigger}")
        }
    }

    /**
     * 取消单个行程项的触发器（用于删除行程项）
     */
    fun cancelTriggerForItem(item: ScheduleItem) {
        // 取消时间触发器（如果有）
        if (item.hasTimeTrigger()) {
            val timeTrigger = Trigger(
                id = item.id,
                type = Trigger.Type.TIME,
                config = TriggerConfig.TimeConfig(
                    datetime = item.datetime!!.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                ),
                taskId = item.id
            )
            triggerDispatcher.cancel(timeTrigger)
            Log.d(tag, "Time trigger cancelled for item: id=${item.id}")
        }

        // 取消位置触发器（如果有）
        if (item.hasGeofenceTrigger()) {
            val geoTrigger = createGeofenceTrigger(item.id, item.geofenceTrigger!!)
            triggerDispatcher.cancel(geoTrigger)
            Log.d(tag, "Geofence trigger cancelled for item: id=${item.id}")
        }
    }

    /**
     * 创建时间触发器
     * @param datetime 非空的时间值（调用前应已检查）
     */
    private fun createTimeTrigger(taskId: String, datetime: java.time.LocalDateTime): Trigger {
        val timestamp = datetime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        return Trigger(
            id = taskId,  // 使用 taskId 作为 trigger.id，确保注册和取消时 ID 一致
            type = Trigger.Type.TIME,
            config = TriggerConfig.TimeConfig(datetime = timestamp),
            taskId = taskId
        )
    }

    /**
     * 创建位置触发器
     * 使用 taskId 作为 trigger.id，确保可以正确取消
     */
    private fun createGeofenceTrigger(taskId: String, config: TriggerConfig.GeofenceConfig): Trigger {
        return Trigger(
            id = taskId,  // 使用 taskId 作为 trigger.id，确保注册和取消时 ID 一致
            type = Trigger.Type.GEOFENCE,
            config = config,
            taskId = taskId
        )
    }

    /**
     * 构建Action列表
     * @param item 行程项
     * @param roleId AI角色ID，用于获取角色信息构建个性化prompt
     */
    private fun buildActions(item: ScheduleItem, roleId: String): List<Action> {
        val actions = mutableListOf<Action>()

        // 获取角色信息用于构建个性化prompt
        val role = roleManager.getRole(roleId)
        val roleName = role?.name ?: "助手"

        // 提取性格特点和说话风格
        val traitsDesc = role?.personality?.let { personality ->
            personality.traits.map { trait ->
                com.example.chat.core.personality.TraitDescriptor.describe(trait)
            }.joinToString("、")
        } ?: "友好、活泼"

        val speakingStyleDesc = role?.personality?.speakingStyle?.let { style ->
            when (style) {
                com.example.chat.core.role.SpeakingStyle.FORMAL -> "正式、礼貌"
                com.example.chat.core.role.SpeakingStyle.CASUAL -> "随意、轻松"
                com.example.chat.core.role.SpeakingStyle.FRIENDLY -> "友好、亲切"
                com.example.chat.core.role.SpeakingStyle.PROFESSIONAL -> "专业、严谨"
                else -> "日常口语、轻松自然"
            }
        } ?: "日常口语、轻松自然"

        // 判断是否为AI角色的行程（AI行程使用 "AI_AGENT:" 前缀）
        val isAiItinerary = roleId.startsWith("AI_AGENT:")

        // 时间显示（处理只有位置触发的情况）
        val timeDisplay = item.datetime?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "位置触发"

        // Action 0: LLM查询（主任务）
        // 根据行程类型选择不同的模板
        val promptTemplate = if (isAiItinerary) {
            // AI角色自己的行程 - 使用第一人称
            val renderResult = promptRuntime.render(
                PromptRuntime.SCHEDULER_AI_REMINDER,
                mapOf(
                    "roleName" to roleName,
                    "roleDescription" to (role?.description ?: ""),
                    "traits" to traitsDesc,
                    "speakingStyle" to speakingStyleDesc,
                    "time" to timeDisplay,
                    "activity" to item.activity,
                    "location" to (item.location ?: ""),
                    "dressCode" to (item.dressCode ?: "")
                )
            )
            if (renderResult.success) renderResult.result else buildFallbackAiPrompt(roleName, item, timeDisplay)
        } else {
            // 用户的行程 - 使用第二人称提醒
            val renderResult = promptRuntime.render(
                PromptRuntime.SCHEDULER_USER_REMINDER,
                mapOf(
                    "roleName" to roleName,
                    "roleDescription" to (role?.description ?: ""),
                    "traits" to traitsDesc,
                    "speakingStyle" to speakingStyleDesc,
                    "time" to timeDisplay,
                    "activity" to item.activity,
                    "location" to (item.location ?: "")
                )
            )
            if (renderResult.success) renderResult.result else buildFallbackUserPrompt(roleName, item, timeDisplay)
        }

        actions.add(
            Action.LLMQuery(
                promptTemplate = promptTemplate,
                variables = mapOf(
                    "activity" to item.activity,
                    "time" to timeDisplay,
                    "location" to (item.location ?: "未指定")
                )
            )
        )

        // Action 1: 生图（如果需要）
        if (item.needPhoto && !item.photoContext.isNullOrBlank()) {
            actions.add(
                Action.GeneratePhoto(
                    context = item.photoContext
                )
            )
        }

        // Action 2: 发送通知（总是添加，作为最终动作）
        actions.add(
            Action.SendNotification(
                title = "${roleName}提醒：${item.activity}",
                content = buildString {
                    append(timeDisplay)
                    append(" - ")
                    append(item.activity)
                    item.location?.let { append(" @ $it") }
                }
            )
        )

        return actions
    }

    /**
     * 构建AI行程的备用prompt（模板渲染失败时使用）
     */
    private fun buildFallbackAiPrompt(roleName: String, item: ScheduleItem, timeDisplay: String): String {
        return """【角色设定】
你是$roleName，这是你自己的行程安排。

【当前行程】
时间：$timeDisplay
活动：${item.activity}${item.location?.let { "\n地点：$it" } ?: ""}

【场景说明】
你要向用户分享你马上要去做的事情，就像朋友之间分享日常一样。

【说话风格要求 - 重要】
1. **这是分享，不是汇报**：你在告诉用户你接下来要做什么，像朋友聊天一样自然
2. **用第一人称（我）**：说"我"要去做什么，不要用第三人称
3. **日常口语**：用平时说话的方式，不要用书面语或正式表达
4. **简短自然**：一句话或两句话即可，不要长篇大论
5. **带一点情绪**：可以表现出期待、开心、随意等情绪
6. **不要像AI助手**：不要说"我将执行xxx任务"这种机械的话

请直接说出你接下来要做什么，像在和朋友分享你的日常安排。"""
    }

    /**
     * 构建用户行程的备用prompt（模板渲染失败时使用）
     */
    private fun buildFallbackUserPrompt(roleName: String, item: ScheduleItem, timeDisplay: String): String {
        return """【角色设定】
你是$roleName，你要提醒用户即将到来的行程。

【提醒事项】
时间：$timeDisplay
活动：${item.activity}${item.location?.let { "\n地点：$it" } ?: ""}

【说话风格要求】
1. 像朋友一样提醒，不要像秘书或闹钟
2. 用日常口语，不要用正式或书面表达
3. 简短自然，一句话提醒即可
4. 不要说"作为xxx提醒您"、"请注意"这种正式话

请直接提醒用户，像朋友在旁边提醒一样自然。"""
    }

    /**
     * 获取指定日期的行程
     */
    suspend fun getItinerary(date: LocalDate): ItineraryEntity? {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        return itineraryDao.getByDate(dateStr)
    }

    /**
     * 删除指定日期的行程
     */
    suspend fun deleteItinerary(date: LocalDate): Boolean {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val itinerary = itineraryDao.getByDate(dateStr) ?: return false

        // 取消所有关联的触发器
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
        items.forEach { item ->
            cancelTriggerForItem(item)
        }

        // 删除记录
        itineraryDao.delete(itinerary)
        return true
    }
}

/**
 * 行程同步结果
 */
data class SyncResult(
    val added: Int,
    val removed: Int,
    val error: String? = null
) {
    val success: Boolean get() = error == null && added > 0
}
