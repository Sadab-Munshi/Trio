package com.sadabmunshi.trio.ui.chat

// [T-android-split-chat] Small UI-state toggle methods extracted from
// ChatViewModel as extension functions (verbatim): tool-detail sheet,
// browser sheet, memory sheet, attachment list. The 4 backing state fields
// were flipped private->internal. No logic change.

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.lazy.LazyListState
import com.sadabmunshi.trio.agent.Level
import com.sadabmunshi.trio.agent.ToolLoopDetector
import com.sadabmunshi.trio.browser.BrowserActionInput
import com.sadabmunshi.trio.browser.BrowserTabPool
import com.sadabmunshi.trio.data.db.MessageEntity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Extension
import com.sadabmunshi.trio.data.BPETokenizer
import com.sadabmunshi.trio.data.ContextOffload
import com.sadabmunshi.trio.data.ContextPolicy
import com.sadabmunshi.trio.logging.AppLogger
import com.sadabmunshi.trio.data.FileMentionIndex
import com.sadabmunshi.trio.data.db.CompactMarkerEntity
import com.sadabmunshi.trio.data.model.AgentContentPart
import com.sadabmunshi.trio.data.model.AgentToolDefinition
import com.sadabmunshi.trio.data.model.LLMMessage
import com.sadabmunshi.trio.data.model.LLMModel
import com.sadabmunshi.trio.data.model.LLMStreamChunk
import com.sadabmunshi.trio.data.model.LLMUsage
import com.sadabmunshi.trio.data.model.ModelGroup
import com.sadabmunshi.trio.data.model.ThinkingLevel
import com.sadabmunshi.trio.R
import com.sadabmunshi.trio.data.repository.ChatRepository
import com.sadabmunshi.trio.data.repository.MemoryRepository
import com.sadabmunshi.trio.data.repository.ProviderRepository
import com.sadabmunshi.trio.provider.ImageBudget
import com.sadabmunshi.trio.provider.LLMProvider
import com.sadabmunshi.trio.provider.ProviderFactory
import com.sadabmunshi.trio.sandbox.ExecutionCoordinator
import com.sadabmunshi.trio.terminal.TrioOpenUrlBroker
import com.sadabmunshi.trio.terminal.TrioUrlMarker
import com.sadabmunshi.trio.tools.AgentTools
import com.sadabmunshi.trio.tools.FileEditTool
import com.sadabmunshi.trio.tools.FileReadTool
import com.sadabmunshi.trio.tools.FileWriteTool
import com.sadabmunshi.trio.tools.MemoryTools
import com.sadabmunshi.trio.tools.ReadImageTool
import com.sadabmunshi.trio.tools.ToolExecutionResult
import com.sadabmunshi.trio.offload.OffloadPermissionManager
import com.sadabmunshi.trio.service.SessionActivityTracker
import com.sadabmunshi.trio.service.SessionConcurrencyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal fun ChatViewModel.openToolDetail(toolBlockId: String) {
    _selectedToolDetailId.value = toolBlockId
}

internal fun ChatViewModel.closeToolDetail() {
    _selectedToolDetailId.value = null
}

internal fun ChatViewModel.toggleBrowserSheet() {
    val opening = !_showBrowserSheet.value
    if (opening) browserTabPool.ensureTabForUI()
    _showBrowserSheet.value = opening
}

internal fun ChatViewModel.dismissBrowserSheet() {
    _showBrowserSheet.value = false
}

/**
 * Open the session browser sheet, focused on the tab whose URL matches
 * [url]. If no pool tab currently has that URL, a new tab is created and
 * loaded. Used by the tool-call preview's globe button so the agent's
 * existing browser_use page is reused when available instead of spawning
 * a duplicate tab.
 */
internal fun ChatViewModel.openBrowserSheetForUrl(url: String) {
    if (url.isBlank()) {
        browserTabPool.ensureTabForUI()
    } else {
        browserTabPool.selectOrCreateTabForURL(url)
    }
    _showBrowserSheet.value = true
}

internal fun ChatViewModel.toggleMemorySheet() {
    _showMemorySheet.value = !_showMemorySheet.value
}

internal fun ChatViewModel.dismissMemorySheet() {
    _showMemorySheet.value = false
}

internal fun ChatViewModel.addAttachment(attachment: InputAttachment) {
    _attachments.value = _attachments.value + attachment
}

/** [FEAT-261112-07] Ask the chat page to focus the composer (see [AddToChatInput]). */
internal fun ChatViewModel.requestComposerFocus() {
    _composerFocusRequested.value = true
}

internal fun ChatViewModel.ackComposerFocus() {
    _composerFocusRequested.value = false
}

internal fun ChatViewModel.removeAttachment(id: String) {
    val removed = _attachments.value.filter { it.id == id }
    _attachments.value = _attachments.value.filter { it.id != id }
    // [FIX-261121-09] The user took the chip out: a shared file waiting in
    // the inbox for it has no other owner. Only this explicit removal
    // releases a file - clearAttachments() also runs when the attachments
    // have just moved into a send or a queued prompt.
    com.sadabmunshi.trio.share.ShareInbox.release(removed.map { it.uri }, context.filesDir, context.cacheDir)
}

internal fun ChatViewModel.clearAttachments() {
    _attachments.value = emptyList()
}
