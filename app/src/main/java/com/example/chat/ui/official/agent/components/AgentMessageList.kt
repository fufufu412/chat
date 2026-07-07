package com.example.chat.ui.official.agent.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.infra.cag.AgentType
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.theme.AgentColors
import java.util.concurrent.TimeUnit

@Composable
internal fun MessageList(
    blocks: List<MessageBlock>,
    agentType: AgentType?,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    LaunchedEffect(blocks.size) {
        if (blocks.isNotEmpty()) {
            listState.animateScrollToItem(blocks.size - 1)
        }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable { focusManager.clearFocus() },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(
                items = blocks,
                key = { _, block -> block.id },
                contentType = { _, block -> block::class.simpleName ?: "unknown" },
            ) { index, block ->
                if (shouldShowTimestamp(blocks, index)) {
                    TimestampLabel(block.timestamp)
                }
                MessageBlockRow(block, agentType)
            }
        }
    }
}

private fun shouldShowTimestamp(blocks: List<MessageBlock>, index: Int): Boolean {
    if (index <= 0) return false
    val current = blocks[index]
    val previous = blocks[index - 1]
    return current.timestamp - previous.timestamp > TimeUnit.MINUTES.toMillis(5)
}

@Composable
private fun TimestampLabel(timestamp: Long) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = AgentColors.SurfaceVariant.copy(alpha = 0.6f),
        ) {
            Text(
                text = formatTime(timestamp),
                fontSize = 10.sp,
                color = AgentColors.TextHint,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
internal fun MessageBlockRow(block: MessageBlock, agentType: AgentType?) {
    when (block) {
        is MessageBlock.User -> UserBubble(block.text)
        is MessageBlock.Thinking -> ThinkingBubble(block, agentType)
        is MessageBlock.Output -> OutputBubble(block, agentType)
        is MessageBlock.ToolCall -> ToolCallBubble(block, agentType)
        is MessageBlock.Progress -> ProgressBubble(block)
        is MessageBlock.TaskStatus -> TaskStatusBubble(block)
    }
}
