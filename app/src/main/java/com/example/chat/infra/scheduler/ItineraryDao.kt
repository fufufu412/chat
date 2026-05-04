package com.example.chat.infra.scheduler

import androidx.room.*
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow

/**
 * 行程DAO - 用于持久化行程记录
 * 存储用户上传的原始行程和解析后的ScheduleItem列表
 */
@Dao
interface ItineraryDao {
    @Query("SELECT * FROM itineraries WHERE date = :date AND roleId = :roleId LIMIT 1")
    suspend fun getByDateAndRole(date: String, roleId: String): ItineraryEntity?

    @Query("SELECT * FROM itineraries WHERE date = :date LIMIT 1")
    suspend fun getByDate(date: String): ItineraryEntity?

    @Query("SELECT * FROM itineraries ORDER BY date DESC")
    fun getAllItineraries(): Flow<List<ItineraryEntity>>

    @Query("SELECT * FROM itineraries WHERE date >= :startDate AND date <= :endDate ORDER BY date ASC")
    suspend fun getByDateRange(startDate: String, endDate: String): List<ItineraryEntity>

    @Query("SELECT * FROM itineraries ORDER BY date DESC")
    suspend fun getAllItinerariesOnce(): List<ItineraryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(itinerary: ItineraryEntity)

    @Update
    suspend fun update(itinerary: ItineraryEntity)

    @Delete
    suspend fun delete(itinerary: ItineraryEntity)

    @Query("DELETE FROM itineraries WHERE date = :date")
    suspend fun deleteByDate(date: String)

    @Query("DELETE FROM itineraries WHERE date >= :startDate AND date <= :endDate")
    suspend fun deleteByDateRange(startDate: String, endDate: String)
}

/**
 * 行程实体
 */
@Entity(tableName = "itineraries")
data class ItineraryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "date") val date: String,  // yyyy-MM-dd
    @ColumnInfo(name = "roleId") val roleId: String,  // 关联的AI角色ID
    @ColumnInfo(name = "rawText") val rawText: String,  // 原始输入
    @ColumnInfo(name = "scheduleItemsJson") val scheduleItemsJson: String,  // JSON序列化的ScheduleItem列表
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updatedAt") val updatedAt: Long = System.currentTimeMillis()
)

/**
 * ScheduleItem列表的JSON序列化工具
 */
object ScheduleItemJsonConverter {
    private val gson = Gson()

    // 自定义LocalDateTime适配器
    private val localDateTimeAdapter = object : com.google.gson.TypeAdapter<java.time.LocalDateTime>() {
        private val formatter = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME

        override fun write(out: com.google.gson.stream.JsonWriter, value: java.time.LocalDateTime?) {
            if (value == null) {
                out.nullValue()
            } else {
                out.value(value.format(formatter))
            }
        }

        override fun read(`in`: com.google.gson.stream.JsonReader): java.time.LocalDateTime? {
            val value = `in`.nextString()
            if (value.isNullOrBlank()) return null
            return try {
                java.time.LocalDateTime.parse(value, formatter)
            } catch (e: Exception) {
                null
            }
        }
    }

    private val gsonWithAdapter: Gson by lazy {
        GsonBuilder()
            .registerTypeAdapter(java.time.LocalDateTime::class.java, localDateTimeAdapter)
            .create()
    }

    fun fromScheduleItems(items: List<com.example.chat.infra.scheduler.model.ScheduleItem>): String {
        return gsonWithAdapter.toJson(items)
    }

    fun toScheduleItems(json: String): List<com.example.chat.infra.scheduler.model.ScheduleItem> {
        return try {
            val type = object : TypeToken<List<com.example.chat.infra.scheduler.model.ScheduleItem>>() {}.type
            gsonWithAdapter.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }
}
