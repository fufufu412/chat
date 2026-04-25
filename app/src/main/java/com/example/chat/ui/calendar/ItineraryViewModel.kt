package com.example.chat.ui.calendar

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chat.infra.scheduler.EventEngine
import com.example.chat.infra.scheduler.ItineraryDao
import com.example.chat.infra.scheduler.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.SyncResult
import com.example.chat.infra.scheduler.model.ScheduleItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * ViewModel for Itinerary upload and management
 *
 * TODO: 重构回调模式为 Flow
 * getItinerary() 和 deleteItinerary() 使用回调模式，与其他 ViewModel 不一致
 * 应该改为返回 Flow<List<ScheduleItem>> 和 Flow<Boolean>
 * 需要同步更新调用方代码
 */
@HiltViewModel
class ItineraryViewModel @Inject constructor(
    private val eventEngine: EventEngine,
    private val itineraryDao: ItineraryDao,
    private val roleManager: com.example.chat.core.role.RoleManager
) : ViewModel() {

    private val _selectedDate = MutableLiveData<LocalDate>(LocalDate.now())
    val selectedDate: LiveData<LocalDate> = _selectedDate

    private val _selectedRoleId = MutableLiveData<String?>(null)
    val selectedRoleId: LiveData<String?> = _selectedRoleId

    private val _uploadState = MutableLiveData<UploadState>(UploadState.Idle)
    val uploadState: LiveData<UploadState> = _uploadState

    private val _parsedItems = MutableLiveData<List<ScheduleItem>>(emptyList())
    val parsedItems: LiveData<List<ScheduleItem>> = _parsedItems

    private val _syncResult = MutableLiveData<SyncResult?>()
    val syncResult: LiveData<SyncResult?> = _syncResult

    /**
     * 获取所有可用的AI角色列表（排除公众号）
     */
    fun getAvailableRoles(): List<com.example.chat.core.role.BotRole> {
        return roleManager.listRoles().filter { !it.isOfficialAccount }
    }

    /**
     * 获取当前选中的角色ID（排除公众号）
     */
    fun getCurrentRoleId(): String? {
        val activeRole = roleManager.getActiveRole()
        return _selectedRoleId.value ?: if (activeRole != null && !activeRole.isOfficialAccount) {
            activeRole.id
        } else {
            roleManager.listRoles().firstOrNull { !it.isOfficialAccount }?.id
        }
    }

    /**
     * 设置选中的角色
     */
    fun setSelectedRole(roleId: String) {
        _selectedRoleId.value = roleId
    }

    /**
     * Set selected date for itinerary
     */
    fun setSelectedDate(date: LocalDate) {
        _selectedDate.value = date
    }

    /**
     * Upload and parse itinerary
     * @param rawText Raw itinerary description from user
     * @param roleId AI角色ID（可选）
     */
    fun uploadItinerary(rawText: String, roleId: String? = null) {
        val date = _selectedDate.value ?: LocalDate.now()
        val effectiveRoleId = roleId ?: _selectedRoleId.value ?: roleManager.getActiveRole()?.id

        viewModelScope.launch {
            _uploadState.value = UploadState.Loading

            try {
                // 调用EventEngine解析并创建任务
                val result = eventEngine.syncItinerary(rawText, date, effectiveRoleId)
                _syncResult.value = result

                if (result.success) {
                    // 获取解析出的items用于预览
                    val itinerary = itineraryDao.getByDate(date.format(DateTimeFormatter.ISO_LOCAL_DATE))
                    if (itinerary != null) {
                        val items = com.example.chat.infra.scheduler.ScheduleItemJsonConverter
                            .toScheduleItems(itinerary.scheduleItemsJson)
                        _parsedItems.value = items
                    }
                    _uploadState.value = UploadState.Success(result)
                } else {
                    _uploadState.value = UploadState.Error(result.error ?: "解析失败")
                }
            } catch (e: Exception) {
                _uploadState.value = UploadState.Error(e.message ?: "未知错误")
            }
        }
    }

    /**
     * Get existing itinerary for a date
     */
    fun getItinerary(date: LocalDate, callback: (List<ScheduleItem>?) -> Unit) {
        viewModelScope.launch {
            val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
            val itinerary = itineraryDao.getByDate(dateStr)
            if (itinerary != null) {
                val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                callback(items)
            } else {
                callback(null)
            }
        }
    }

    /**
     * Delete itinerary for a date
     */
    fun deleteItinerary(date: LocalDate, callback: (Boolean) -> Unit) {
        viewModelScope.launch {
            val result = eventEngine.deleteItinerary(date)
            callback(result)
        }
    }

    /**
     * Reset upload state
     */
    fun resetState() {
        _uploadState.value = UploadState.Idle
        _syncResult.value = null
    }
}

/**
 * Upload state sealed class
 */
sealed class UploadState {
    data object Idle : UploadState()
    data object Loading : UploadState()
    data class Success(val result: SyncResult) : UploadState()
    data class Error(val message: String) : UploadState()
}
