package io.github.mangi.eta.ui.model

import androidx.compose.runtime.Immutable

@Immutable
data class ConversationPaneUiState(
    val conversations: List<ConversationSummaryUi>,
    val selectedConversationId: String?,
    val searchQuery: String,
    val projects: List<ProjectSummaryUi> = emptyList(),
    val activeProjectId: String? = null,
)

@Immutable
data class ProjectSummaryUi(
    val id: String,
    val name: String,
    val workingDirLabel: String? = null,
    val hasInstructions: Boolean = false,
    val conversationCount: Int = 0,
)

@Immutable
data class ConversationSummaryUi(
    val id: String,
    val title: String,
    val preview: String,
    val timeLabel: String,
    val updatedAtMillis: Long = 0L,
    val mode: ConversationModeUi,
    val isPinned: Boolean = false,
    val isActiveRun: Boolean = false,
    val runStatus: String? = null,
    val characterName: String? = null,
    val characterAvatarPath: String? = null,
    val projectId: String? = null,
    val projectName: String? = null,
    /** 由远程控制发起的对话：列表项显示一枚不占垂直空间的「远程」徽章。 */
    val isRemoteOrigin: Boolean = false,
    /** 远程对话未读消息数：右下角红色数字徽章，进入对话后清零。 */
    val unreadCount: Int = 0,
)

@Immutable
enum class ConversationModeUi {
    Chat,
    PhoneAgent,
    Terminal,
    Automation,
}
