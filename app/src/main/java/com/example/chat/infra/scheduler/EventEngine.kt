package com.example.chat.infra.scheduler

import android.util.Log
import com.example.chat.infra.scheduler.model.*
import com.example.chat.infra.scheduler.model.Action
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
    private val gson: Gson
) {
    private val tag = "EventEngine"

    /**
     * 同步行程
     * 接收用户行程输入，解析，创建/更新/删除任务
     *
     * @param rawItinerary 用户输入的行程（自然语言/表单/ICS等）
     * @param date 行程日期
     * @return 同步结果
     */
    suspend fun syncItinerary(rawItinerary: String, date: LocalDate): SyncResult = withContext(Dispatchers.IO) {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        Log.d(tag, "Syncing itinerary for date: $dateStr, text length: ${rawItinerary.length}")

        // 1. 获取该日期的旧行程
        val oldItinerary = itineraryDao.getByDate(dateStr)

        // 2. 解析新行程
        val newItems = itineraryParser.parse(rawItinerary, date)

        if (newItems.isEmpty()) {
            Log.w(tag, "No valid items parsed from itinerary")
            return@withContext SyncResult(added = 0, removed = 0, error = "无法解析行程")
        }

        // 3. 取消旧任务
        var removedCount = 0
        if (oldItinerary != null) {
            val oldItems = ScheduleItemJsonConverter.toScheduleItems(oldItinerary.scheduleItemsJson)
            oldItems.forEach { item ->
                triggerDispatcher.cancel(
                    createTimeTrigger(item.id, item.datetime)
                )
                removedCount++
            }
        }

        // 4. 创建新任务
        var addedCount = 0
        newItems.forEach { item ->
            createAndScheduleTask(item)
            addedCount++
        }

        // 5. 保存行程记录
        val itineraryEntity = ItineraryEntity(
            id = oldItinerary?.id ?: java.util.UUID.randomUUID().toString(),
            date = dateStr,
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
     */
    private fun createAndScheduleTask(item: ScheduleItem) {
        val taskId = item.id

        // 1. 创建触发器
        val trigger = createTimeTrigger(taskId, item.datetime)

        // 2. 构建Action列表
        val actions = buildActions(item)

        // 3. 创建执行ID（用于幂等）
        val executionId = ItineraryTask.generateExecutionId()

        // 4. 创建ItineraryTask（存储在内存或DB，取决于实现复杂度）
        // 目前简化为直接调度触发器 + 存储ScheduleItem
        // 后续可扩展为完整的ItineraryTask持久化

        // 5. 分发触发器
        triggerDispatcher.dispatch(trigger)

        Log.d(tag, "Task created and scheduled: id=$taskId, datetime=${item.datetime}")
    }

    /**
     * 创建时间触发器
     */
    private fun createTimeTrigger(taskId: String, datetime: java.time.LocalDateTime): Trigger {
        val timestamp = datetime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        return Trigger(
            id = java.util.UUID.randomUUID().toString(),
            type = Trigger.Type.TIME,
            config = TriggerConfig.TimeConfig(datetime = timestamp),
            taskId = taskId
        )
    }

    /**
     * 构建Action列表
     */
    private fun buildActions(item: ScheduleItem): List<Action> {
        val actions = mutableListOf<Action>()

        // Action 0: LLM查询（主任务）
        actions.add(
            Action.LLMQuery(
                promptTemplate = "提醒事项：{{activity}}\n时间：{{time}}\n地点：{{location}}",
                variables = mapOf(
                    "activity" to item.activity,
                    "time" to item.datetime.format(DateTimeFormatter.ofPattern("HH:mm")),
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
                title = item.activity,
                content = buildString {
                    append(item.datetime.format(DateTimeFormatter.ofPattern("HH:mm")))
                    append(" - ")
                    append(item.activity)
                    item.location?.let { append(" @ $it") }
                }
            )
        )

        return actions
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
            triggerDispatcher.cancel(createTimeTrigger(item.id, item.datetime))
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
