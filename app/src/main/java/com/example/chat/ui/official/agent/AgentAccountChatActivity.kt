package com.example.chat.ui.official.agent

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.chat.core.media.MediaController
import com.example.chat.ui.official.agent.components.AgentChatScreen
import com.example.chat.ui.official.agent.service.AgentEventService
import com.example.chat.ui.official.agent.theme.AgentTheme
import com.example.chat.infra.mqtt.MqttConnectionState
import com.example.chat.infra.mqtt.MqttManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Agent 智能体公众号入口 Activity
 *
 * 模式参考 FitnessAccountChatActivity：FragmentActivity + Compose + @AndroidEntryPoint + 注入 Service。
 */
@AndroidEntryPoint
class AgentAccountChatActivity : FragmentActivity() {

    @Inject
    lateinit var eventService: AgentEventService

    @Inject
    lateinit var mqttManager: MqttManager

    @Inject
    lateinit var mediaController: MediaController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 启动事件服务（幂等）
        eventService.start()

        // 初始化媒体控制器
        mediaController.initialize()
        mediaController.observeMediaStates(lifecycleScope)

        setContent {
            AgentTheme {
                val activeSession by eventService.activeSession.collectAsStateWithLifecycle()
                val messages by eventService.messages.collectAsStateWithLifecycle()
                val connection by eventService.connection.collectAsStateWithLifecycle()
                val permissions by eventService.permissions.collectAsStateWithLifecycle()
                val sessions by eventService.sessions.collectAsStateWithLifecycle()
                val settings by eventService.settings.collectAsStateWithLifecycle()
                val currentModel by eventService.currentModel.collectAsStateWithLifecycle()
                val mqttState by mqttManager.connectionState.collectAsStateWithLifecycle()
                val mqttInfo by mqttManager.connectionInfo.collectAsStateWithLifecycle()
                val mqttConnected = mqttState == MqttConnectionState.CONNECTED
                val owner = this

                AgentChatScreen(
                    sessions = sessions,
                    activeSession = activeSession,
                    messages = messages,
                    connection = connection,
                    permissions = permissions,
                    settings = settings,
                    currentModel = currentModel,
                    mediaController = mediaController,
                    mqttConnected = mqttConnected,
                    mqttInfo = mqttInfo,
                    onBackClick = { finish() },
                    onCreateSession = { agentType, workingDir -> eventService.createSession(agentType, workingDir) },
                    onSelectSession = { eventService.setActiveSession(it) },
                    onDeleteSession = { eventService.deleteSession(it) },
                    onSendPrompt = { text, permissionMode ->
                        owner.lifecycleScope.launch { eventService.sendPrompt(text, permissionMode) }
                    },
                    onCancelTask = {
                        owner.lifecycleScope.launch { eventService.cancelCurrentTask() }
                    },
                    onReplyPermission = { permission, granted ->
                        eventService.replyPermission(permission, granted)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaController.release()
    }
}
