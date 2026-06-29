package com.example.chat.ui.official.agent

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.chat.ui.official.agent.components.AgentChatScreen
import com.example.chat.ui.official.agent.service.AgentEventService
import com.example.chat.ui.official.agent.theme.AgentTheme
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 启动事件服务（幂等）
        eventService.start()

        setContent {
            AgentTheme {
                val activeSession by eventService.activeSession.collectAsStateWithLifecycle()
                val messages by eventService.messages.collectAsStateWithLifecycle()
                val connection by eventService.connection.collectAsStateWithLifecycle()
                val permissions by eventService.permissions.collectAsStateWithLifecycle()
                val sessions by eventService.sessions.collectAsStateWithLifecycle()
                val ctx = LocalContext.current
                val owner = this

                AgentChatScreen(
                    sessions = sessions,
                    activeSession = activeSession,
                    messages = messages,
                    connection = connection,
                    permissions = permissions,
                    onBackClick = { finish() },
                    onCreateSession = { eventService.createSession(it) },
                    onSelectSession = { eventService.setActiveSession(it) },
                    onSendPrompt = { text ->
                        owner.lifecycleScope.launch { eventService.sendPrompt(text) }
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
}
