package com.sadabmunshi.trio.data.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.room.InvalidationTracker
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.auth.ProfileAndConfigRepository
import com.sadabmunshi.trio.data.db.AppDatabase
import com.sadabmunshi.trio.data.db.ChatSessionEntity
import com.sadabmunshi.trio.data.db.MessageEntity
import com.sadabmunshi.trio.logging.RemoteErrorLogReporter
import com.sadabmunshi.trio.network.NetworkHttp
import com.sadabmunshi.trio.util.EncryptedPrefsFactory
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** UI-safe status for the opt-in, encrypted-client-state chat sync. */
data class ChatCloudSyncState(
    val userId: String? = null,
    val enabled: Boolean = false,
    val syncing: Boolean = false,
    val lastSyncedAt: Long? = null,
    val chatsSynced: Int = 0,
    val messagesSynced: Int = 0,
    val message: String? = null,
    val failed: Boolean = false,
)

/**
 * Local-primary, authenticated PostgREST sync for chat titles and transcripts.
 * Cloud writes are guarded by the dedicated server-side `chat_sync_enabled` consent;
 * per-row SHA-256 baselines and deletion manifests are kept in fail-closed
 * encrypted preferences and never uploaded.
 */
class ChatCloudSyncRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val dao = AppDatabase.getInstance(appContext).chatDao()
    private val preferences: SharedPreferences = EncryptedPrefsFactory.secureCreate(
        appContext,
        PREFS_FILE,
    )
    private val projectEndpoint: HttpUrl? = runCatching {
        ProfileAndConfigRepository.validateProjectUrl(BuildConfig.SUPABASE_URL)
    }.getOrNull()
    private val publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
    private val syncMutex = Mutex()
    private val autoSyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val autoSyncLock = Any()
    private var autoSyncJob: Job? = null
    private val mutableState = MutableStateFlow(ChatCloudSyncState())

    val state: StateFlow<ChatCloudSyncState> = mutableState.asStateFlow()

    fun setConsentState(userId: String, enabled: Boolean) {
        val previousAt = runCatching { preferences.getLong(lastSyncKey(userId), 0L) }
            .getOrDefault(0L)
            .takeIf { it > 0L }
        mutableState.update { current ->
            val sameUser = current.userId == userId
            current.copy(
                userId = userId,
                enabled = enabled,
                syncing = sameUser && enabled && current.syncing,
                lastSyncedAt = previousAt,
                chatsSynced = if (sameUser) current.chatsSynced else 0,
                messagesSynced = if (sameUser) current.messagesSynced else 0,
                message = when {
                    !enabled -> "Cloud chat sync is off. Existing cloud data is retained."
                    sameUser -> current.message
                    else -> "Ready to sync chats."
                },
                failed = false,
            )
        }
    }

    /** Start immediate sync plus debounced Room invalidation watching while opted in. */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun startAutoSync(userId: String, accessToken: String) {
        synchronized(autoSyncLock) {
            autoSyncJob?.cancel()
            autoSyncJob = autoSyncScope.launch {
                setConsentState(userId, enabled = true)
                syncNow(userId, accessToken)
                if (!mutableState.value.enabled) return@launch
                var lastAttemptAt = System.currentTimeMillis()
                callbackFlow<Set<String>> {
                    val invalidationTracker = AppDatabase.getInstance(appContext).invalidationTracker
                    val observer = object : InvalidationTracker.Observer("sessions", "messages") {
                        override fun onInvalidated(tables: Set<String>) {
                            trySend(tables)
                        }
                    }
                    invalidationTracker.addObserver(observer)
                    awaitClose { invalidationTracker.removeObserver(observer) }
                }
                    .debounce(AUTO_SYNC_DEBOUNCE_MS)
                    .collect { _: Set<String> ->
                        val waitMs = (AUTO_SYNC_MIN_INTERVAL_MS - (System.currentTimeMillis() - lastAttemptAt))
                            .coerceAtLeast(0L)
                        if (waitMs > 0L) delay(waitMs)
                        if (!isActive) return@collect
                        syncNow(userId, accessToken)
                        lastAttemptAt = System.currentTimeMillis()
                        if (!mutableState.value.enabled) this@launch.cancel()
                    }
            }
        }
    }

    /** Stop future sync work immediately; cloud rows remain available to the owner. */
    fun stopAutoSync(userId: String) {
        synchronized(autoSyncLock) {
            // Only one authenticated account can own this process-wide watcher.
            // A session switch must stop the old user's job as well as disabling
            // the new user's state.
            autoSyncJob?.cancel()
            autoSyncJob = null
            setConsentState(userId, enabled = false)
        }
    }

    /**
     * Sync only after the authenticated profile itself confirms opt-in. Errors
     * surface as sanitized UI state and a minimal `app_logs` entry; no transcript,
     * prompt, token, exception body, or credential is written to diagnostics.
     */
    suspend fun syncNow(userId: String, accessToken: String) {
        syncMutex.withLock {
            val previousAt = runCatching { preferences.getLong(lastSyncKey(userId), 0L) }
                .getOrDefault(0L)
                .takeIf { it > 0L }
            mutableState.update {
                it.copy(userId = userId, syncing = true, lastSyncedAt = previousAt, failed = false, message = "Syncing chats…")
            }
            try {
                withContext(Dispatchers.IO) {
                    requireConfigured()
                    ProfileAndConfigRepository.requireUserId(userId)
                    ProfileAndConfigRepository.requireAccessToken(accessToken)
                    if (!isRemoteSyncEnabled(userId, accessToken)) {
                        mutableState.update {
                            it.copy(enabled = false, syncing = false, message = "Cloud chat sync is off. Existing cloud data is retained.", failed = false)
                        }
                        return@withContext
                    }
                    mutableState.update { it.copy(enabled = true) }
                    val snapshot = synchronizeRows(userId, accessToken)
                    val now = System.currentTimeMillis()
                    val encoded = encodeSnapshot(snapshot)
                    check(
                        preferences.edit()
                            .putString(snapshotKey(userId), encoded)
                            .putLong(lastSyncKey(userId), now)
                            .commit(),
                    ) { "Encrypted sync metadata could not be saved" }
                    mutableState.update {
                        it.copy(
                            userId = userId,
                            enabled = true,
                            syncing = false,
                            lastSyncedAt = now,
                            chatsSynced = snapshot.chats.size,
                            messagesSynced = snapshot.messages.size,
                            message = "Chats are up to date.",
                            failed = false,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                mutableState.update { it.copy(syncing = false) }
                throw cancelled
            } catch (_: Exception) {
                RemoteErrorLogReporter.report(
                    context = appContext,
                    mode = "sync",
                    errorSummary = "Cloud chat sync failed. Check your connection and try again.",
                )
                mutableState.update {
                    it.copy(
                        userId = userId,
                        syncing = false,
                        message = "Cloud chat sync failed. Check your connection and try again.",
                        failed = true,
                    )
                }
            }
        }
    }

    private suspend fun synchronizeRows(userId: String, accessToken: String): SyncSnapshot {
        val localChats = dao.listSessions()
            .asSequence()
            .filter { it.parentSessionId == null }
            .associateByTo(linkedMapOf()) { it.id }
        val remoteChats = fetchChats(userId, accessToken)
            .associateByTo(linkedMapOf()) { it.localId }
        val previous = readSnapshot(userId)
        val pendingChatUpserts = mutableListOf<JSONObject>()
        val remoteChatDeletes = mutableListOf<String>()
        val restoredChatLocalIds = mutableSetOf<String>()

        if (localChats.size > MAX_SYNC_ROWS || remoteChats.size > MAX_SYNC_ROWS) {
            throw SyncFailure("The chat count is above the safe sync limit.")
        }
        val chatIds = (previous.chats.keys + localChats.keys + remoteChats.keys).toSortedSet()
        for (localId in chatIds) {
            val local = localChats[localId]
            val remote = remoteChats[localId]
            if (localId in previous.chats) {
                when {
                    local == null && remote != null -> {
                        remoteChatDeletes += remote.id
                        remoteChats.remove(localId)
                    }
                    local != null && remote == null -> {
                        // A remote chat delete must not discard edits made on
                        // this device since its last successful sync. A changed
                        // title or any changed/new local message resurrects the
                        // chat; otherwise the remote deletion is applied.
                        val hasUnsyncedMessages = dao.loadMessages(local.id).any { message ->
                            previous.messages[message.id] != hashMessage(message)
                        }
                        if (previous.chats[localId] != hashChat(local) || hasUnsyncedMessages) {
                            val remoteId = deterministicRemoteId("chat", localId)
                            pendingChatUpserts += chatUpsertRow(userId, local, remoteId)
                            remoteChats[localId] = RemoteChat(
                                id = remoteId,
                                localId = localId,
                                title = local.title,
                                createdAt = local.createdAt,
                                updatedAt = System.currentTimeMillis(),
                            )
                            restoredChatLocalIds += localId
                        } else {
                            dao.deleteSession(local.id)
                            localChats.remove(localId)
                        }
                    }
                }
            }
        }
        deleteRemoteRows("chats", userId, accessToken, remoteChatDeletes)

        val nextChats = linkedMapOf<String, String>()
        for (localId in chatIds) {
            val local = localChats[localId]
            val remote = remoteChats[localId]
            if (local == null && remote == null) continue
            val localHash = local?.let(::hashChat)
            val remoteHash = remote?.let(::hashChat)
            val previousHash = previous.chats[localId]
            val useLocal = when {
                local == null -> false
                remote == null -> true
                localHash == remoteHash -> true
                previousHash == null -> local.updatedAt >= remote.updatedAt
                localHash == previousHash && remoteHash != previousHash -> false
                remoteHash == previousHash && localHash != previousHash -> true
                local.updatedAt >= remote.updatedAt -> true
                else -> false
            }
            if (local != null && remote != null && localHash != remoteHash) {
                if (useLocal) {
                    pendingChatUpserts += chatUpsertRow(userId, local, remote.id)
                    remoteChats[localId] = remote.copy(
                        title = local.title,
                        createdAt = local.createdAt,
                        updatedAt = System.currentTimeMillis(),
                    )
                } else {
                    localChats[localId] = applyRemoteChat(remote, local)
                }
            } else if (local != null && remote == null) {
                pendingChatUpserts += chatUpsertRow(userId, local, deterministicRemoteId("chat", localId))
                remoteChats[localId] = RemoteChat(
                    id = deterministicRemoteId("chat", localId),
                    localId = localId,
                    title = local.title,
                    createdAt = local.createdAt,
                    updatedAt = System.currentTimeMillis(),
                )
            } else if (local == null && remote != null) {
                val inserted = insertRemoteChat(remote)
                localChats[localId] = inserted
            }
            val mergedLocal = localChats[localId]
            val mergedRemote = remoteChats[localId]
            nextChats[localId] = when {
                mergedLocal != null -> hashChat(mergedLocal)
                mergedRemote != null -> hashChat(mergedRemote)
                else -> continue
            }
        }
        upsertRows("chats", accessToken, pendingChatUpserts)

        val localMessages = linkedMapOf<String, MessageEntity>()
        for (session in localChats.values) {
            dao.loadMessages(session.id).forEach { message -> localMessages[message.id] = message }
        }
        val remoteChatIds = remoteChats.values.associateBy { it.id }
        val remoteMessages = fetchMessages(userId, accessToken)
            .asSequence()
            .filter { it.chatId in remoteChatIds }
            .associateByTo(linkedMapOf()) { it.localId }
        if (localMessages.size > MAX_SYNC_ROWS || remoteMessages.size > MAX_SYNC_ROWS) {
            throw SyncFailure("The message count is above the safe sync limit.")
        }

        val messageIds = (previous.messages.keys + localMessages.keys + remoteMessages.keys).toSortedSet()
        val pendingMessageUpserts = mutableListOf<JSONObject>()
        val remoteMessageDeletes = mutableListOf<String>()
        val changedSessionIds = mutableSetOf<String>()
        for (localId in messageIds) {
            val local = localMessages[localId]
            val remote = remoteMessages[localId]
            if (localId in previous.messages) {
                when {
                    local == null && remote != null -> {
                        remoteMessageDeletes += remote.id
                        remoteMessages.remove(localId)
                    }
                    local != null && remote == null -> {
                        val localChanged = previous.messages[localId] != hashMessage(local)
                        if (local.sessionId !in restoredChatLocalIds && !localChanged) {
                            dao.deleteMessage(local.id)
                            changedSessionIds += local.sessionId
                            localMessages.remove(localId)
                        }
                    }
                }
            }
        }
        deleteRemoteRows("messages", userId, accessToken, remoteMessageDeletes)

        val nextMessages = linkedMapOf<String, String>()
        for (localId in messageIds) {
            val local = localMessages[localId]
            val remote = remoteMessages[localId]
            if (local == null && remote == null) continue
            val localHash = local?.let(::hashMessage)
            val remoteHash = remote?.let(::hashMessage)
            val previousHash = previous.messages[localId]
            val remoteIsUsable = remote?.let { it.chatId in remoteChatIds } == true
            val useLocal = when {
                local == null || !remoteIsUsable -> false
                remote == null -> true
                localHash == remoteHash -> true
                previousHash == null -> local.updatedAtOrCreated >= remote.updatedAt
                localHash == previousHash && remoteHash != previousHash -> false
                remoteHash == previousHash && localHash != previousHash -> true
                local.updatedAtOrCreated >= remote.updatedAt -> true
                else -> false
            }
            if (local != null && remote != null && !remoteIsUsable) {
                dao.deleteMessage(local.id)
                changedSessionIds += local.sessionId
                localMessages.remove(localId)
                continue
            }
            if (local != null && remote != null && localHash != remoteHash) {
                if (useLocal) {
                    val cloudChat = remoteChatIds[remote.chatId]
                        ?: throw SyncFailure("A chat mapping is missing for one of the messages.")
                    pendingMessageUpserts += messageUpsertRow(userId, local, remote.id, cloudChat.id)
                    remoteMessages[localId] = remote.copy(
                        role = local.role,
                        content = local.partsJson,
                        createdAt = local.createdAt,
                        sortOrder = local.sortOrder,
                        updatedAt = System.currentTimeMillis(),
                    )
                } else {
                    localMessages[localId] = applyRemoteMessage(remote, local)
                    changedSessionIds += local.sessionId
                }
            } else if (local != null && remote == null) {
                val remoteChat = remoteChats.values.firstOrNull { it.localId == local.sessionId }
                    ?: continue
                pendingMessageUpserts += messageUpsertRow(
                    userId,
                    local,
                    deterministicRemoteId("message", localId),
                    remoteChat.id,
                )
                remoteMessages[localId] = RemoteMessage(
                    id = deterministicRemoteId("message", localId),
                    localId = localId,
                    chatId = remoteChat.id,
                    role = local.role,
                    content = local.partsJson,
                    createdAt = local.createdAt,
                    updatedAt = System.currentTimeMillis(),
                    sortOrder = local.sortOrder,
                )
            } else if (local == null && remote != null && remoteIsUsable) {
                val chat = remoteChatIds[remote.chatId] ?: continue
                val sessionId = localChats[chat.localId]?.id ?: chat.localId
                val inserted = insertRemoteMessage(remote, sessionId)
                changedSessionIds += sessionId
                localMessages[localId] = inserted
            }
            val mergedLocal = localMessages[localId]
            val mergedRemote = remoteMessages[localId]
            nextMessages[localId] = when {
                mergedLocal != null -> hashMessage(mergedLocal)
                mergedRemote != null -> hashMessage(mergedRemote)
                else -> continue
            }
        }
        upsertRows("messages", accessToken, pendingMessageUpserts)

        // Refresh previews only for sessions that received remote messages; repeated
        // no-op syncs must not invalidate the sessions table again.
        for (sessionId in changedSessionIds) {
            val latest = dao.loadMessages(sessionId).lastOrNull() ?: continue
            val preview = com.sadabmunshi.trio.data.repository.ChatRepository.extractTextPreview(latest.partsJson)
            if (!preview.isNullOrBlank()) {
                dao.updateLastMessage(sessionId, preview, System.currentTimeMillis())
            }
        }
        return SyncSnapshot(nextChats, nextMessages)
    }

    private suspend fun fetchChats(userId: String, accessToken: String): List<RemoteChat> =
        fetchPages("chats", userId, accessToken, "id,local_id,title,created_at,updated_at") { rows ->
            buildList {
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    val id = row.optString("id").takeIf(String::isNotBlank) ?: continue
                    val localId = row.optString("local_id").takeIf(String::isNotBlank) ?: id
                    val createdAt = parseTimestamp(row.optString("created_at"), 0L)
                    add(
                        RemoteChat(
                            id = id,
                            localId = localId,
                            title = row.optStringOrNull("title"),
                            createdAt = createdAt,
                            updatedAt = parseTimestamp(row.optString("updated_at"), createdAt),
                        ),
                    )
                }
            }
        }

    private suspend fun fetchMessages(userId: String, accessToken: String): List<RemoteMessage> =
        fetchPages("messages", userId, accessToken, "id,local_id,chat_id,role,content,created_at,updated_at,sort_order") { rows ->
            buildList {
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    val id = row.optString("id").takeIf(String::isNotBlank) ?: continue
                    val chatId = row.optString("chat_id").takeIf(String::isNotBlank) ?: continue
                    val localId = row.optString("local_id").takeIf(String::isNotBlank) ?: id
                    val createdAt = parseTimestamp(row.optString("created_at"), 0L)
                    val content = row.opt("content") ?: JSONArray()
                    add(
                        RemoteMessage(
                            id = id,
                            localId = localId,
                            chatId = chatId,
                            role = row.optString("role", "assistant").ifBlank { "assistant" },
                            content = normalizeParts(content),
                            createdAt = createdAt,
                            updatedAt = parseTimestamp(row.optString("updated_at"), createdAt),
                            sortOrder = row.optInt("sort_order", 0),
                        ),
                    )
                }
            }
        }

    private suspend fun <T> fetchPages(
        table: String,
        userId: String,
        accessToken: String,
        select: String,
        parse: (JSONArray) -> List<T>,
    ): List<T> = withContext(Dispatchers.IO) {
        val output = ArrayList<T>()
        var offset = 0
        while (true) {
            val url = restUrl(table).newBuilder()
                .addQueryParameter("select", select)
                .addQueryParameter("user_id", "eq.$userId")
                .addQueryParameter("order", "id.asc")
                .addQueryParameter("limit", PAGE_SIZE.toString())
                .build()
            val request = authorizedRequest(url, accessToken)
                .header("Range-Unit", "items")
                .header("Range", "$offset-${offset + PAGE_SIZE - 1}")
                .get()
                .build()
            val body = execute(request)
            val page = parse(JSONArray(body))
            output += page
            if (output.size > MAX_SYNC_ROWS) throw SyncFailure("The row count is above the safe sync limit.")
            if (page.size < PAGE_SIZE) break
            offset += PAGE_SIZE
        }
        output
    }

    private fun chatUpsertRow(userId: String, chat: ChatSessionEntity, remoteId: String): JSONObject =
        JSONObject()
            .put("id", remoteId)
            .put("user_id", userId)
            .put("local_id", chat.id)
            .put("title", chat.title ?: JSONObject.NULL)
            .put("created_at", formatTimestamp(chat.createdAt))

    private fun messageUpsertRow(
        userId: String,
        message: MessageEntity,
        remoteId: String,
        remoteChatId: String,
    ): JSONObject = JSONObject()
        .put("id", remoteId)
        .put("user_id", userId)
        .put("local_id", message.id)
        .put("chat_id", remoteChatId)
        .put("role", message.role)
        .put("content", parseJsonValue(message.partsJson))
        .put("created_at", formatTimestamp(message.createdAt))
        .put("sort_order", message.sortOrder)

    private suspend fun upsertRows(table: String, accessToken: String, rows: List<JSONObject>) {
        if (rows.isEmpty()) return
        var batch = mutableListOf<JSONObject>()
        var bytes = 2
        suspend fun flush() {
            if (batch.isEmpty()) return
            val url = restUrl(table).newBuilder()
                .addQueryParameter("on_conflict", "user_id,local_id")
                .build()
            val body = JSONArray(batch).toString()
                .toRequestBody(ProfileAndConfigRepository.JSON_MEDIA_TYPE)
            val request = authorizedRequest(url, accessToken)
                .header("Content-Type", ProfileAndConfigRepository.JSON_MEDIA_TYPE.toString())
                .header("Prefer", "resolution=merge-duplicates,return=minimal")
                .post(body)
                .build()
            execute(request)
            batch = mutableListOf()
            bytes = 2
        }
        for (row in rows) {
            val rowBytes = row.toString().toByteArray(Charsets.UTF_8).size + 1
            if (rowBytes > MAX_UPSERT_BATCH_BYTES) throw SyncFailure("A chat row exceeded its safe upload limit.")
            if (batch.isNotEmpty() && (batch.size >= UPSERT_BATCH_SIZE || bytes + rowBytes > MAX_UPSERT_BATCH_BYTES)) {
                flush()
            }
            batch += row
            bytes += rowBytes
        }
        flush()
    }

    private suspend fun insertRemoteChat(remote: RemoteChat): ChatSessionEntity {
        val session = ChatSessionEntity(
            id = remote.localId,
            title = remote.title,
            modelId = CLOUD_RESTORED_MODEL_ID,
            createdAt = remote.createdAt,
            updatedAt = remote.updatedAt,
        )
        dao.insertSession(session)
        return session
    }

    private suspend fun applyRemoteChat(remote: RemoteChat, local: ChatSessionEntity): ChatSessionEntity {
        val updated = local.copy(
            title = remote.title,
            createdAt = remote.createdAt,
            updatedAt = remote.updatedAt,
        )
        if (dao.updateSessionRow(updated) == 0) dao.insertSession(updated)
        return updated
    }

    private suspend fun insertRemoteMessage(
        remote: RemoteMessage,
        sessionId: String,
    ): MessageEntity {
        val message = MessageEntity(
            id = remote.localId,
            sessionId = sessionId,
            role = remote.role,
            partsJson = remote.content,
            createdAt = remote.createdAt,
            sortOrder = remote.sortOrder,
            updatedAt = remote.updatedAt,
        )
        dao.insertMessage(message)
        return message
    }

    private suspend fun applyRemoteMessage(remote: RemoteMessage, local: MessageEntity): MessageEntity {
        val updated = local.copy(
            role = remote.role,
            partsJson = remote.content,
            createdAt = remote.createdAt,
            updatedAt = remote.updatedAt,
            sortOrder = remote.sortOrder,
        )
        dao.insertMessage(updated)
        return updated
    }

    private suspend fun deleteRemoteRows(
        table: String,
        userId: String,
        accessToken: String,
        remoteIds: List<String>,
    ) {
        for (ids in remoteIds.distinct().chunked(DELETE_BATCH_SIZE)) {
            if (ids.any { !UUID_PATTERN.matches(it) }) throw SyncFailure("A remote row ID was invalid.")
            val url = restUrl(table).newBuilder()
                .addQueryParameter("user_id", "eq.$userId")
                .addQueryParameter("id", "in.(${ids.joinToString(",")})")
                .build()
            execute(authorizedRequest(url, accessToken).delete().build())
        }
    }

    private suspend fun isRemoteSyncEnabled(userId: String, accessToken: String): Boolean {
        val url = restUrl("user_profiles").newBuilder()
            .addQueryParameter("select", "chat_sync_enabled")
            .addQueryParameter("user_id", "eq.$userId")
            .build()
        val request = authorizedRequest(url, accessToken).get().build()
        val rows = JSONArray(execute(request))
        return rows.length() > 0 && rows.optJSONObject(0)?.optBoolean("chat_sync_enabled", false) == true
    }

    private fun readSnapshot(userId: String): SyncSnapshot {
        val stored = try {
            preferences.getString(snapshotKey(userId), null)
        } catch (_: Exception) {
            throw SyncFailure("Encrypted sync metadata could not be read.")
        } ?: return SyncSnapshot()
        if (stored.length > MAX_SNAPSHOT_CHARS) {
            throw SyncFailure("Encrypted sync metadata exceeded its safe storage limit.")
        }
        return try {
            val root = JSONObject(stored)
            val chats = root.optJSONObject("chats")
                ?: throw SyncFailure("Encrypted sync metadata is incomplete.")
            val messages = root.optJSONObject("messages")
                ?: throw SyncFailure("Encrypted sync metadata is incomplete.")
            val chatHashes = chats.toStringMap()
            val messageHashes = messages.toStringMap()
            if (chatHashes.size > MAX_SYNC_ROWS || messageHashes.size > MAX_SYNC_ROWS) {
                throw SyncFailure("Encrypted sync metadata exceeded its safe row limit.")
            }
            SyncSnapshot(chats = chatHashes, messages = messageHashes)
        } catch (failure: SyncFailure) {
            throw failure
        } catch (_: Exception) {
            throw SyncFailure("Encrypted sync metadata could not be read.")
        }
    }

    private fun encodeSnapshot(snapshot: SyncSnapshot): String {
        val chats = JSONObject()
        snapshot.chats.toSortedMap().forEach { (id, hash) -> chats.put(id, hash) }
        val messages = JSONObject()
        snapshot.messages.toSortedMap().forEach { (id, hash) -> messages.put(id, hash) }
        val encoded = JSONObject().put("chats", chats).put("messages", messages).toString()
        if (encoded.length > MAX_SNAPSHOT_CHARS) throw SyncFailure("Encrypted sync metadata exceeded its safe storage limit.")
        return encoded
    }

    private val MessageEntity.updatedAtOrCreated: Long
        get() = updatedAt ?: createdAt

    private fun hashChat(chat: ChatSessionEntity): String = sha256(
        "chat|${chat.title.orEmpty()}|${chat.createdAt}",
    )

    private fun hashChat(chat: RemoteChat): String = sha256(
        "chat|${chat.title.orEmpty()}|${chat.createdAt}",
    )

    private fun hashMessage(message: MessageEntity): String = sha256(
        "message|${message.role}|${message.createdAt}|${message.sortOrder}|${canonicalJson(message.partsJson)}",
    )

    private fun hashMessage(message: RemoteMessage): String = sha256(
        "message|${message.role}|${message.createdAt}|${message.sortOrder}|${canonicalJson(message.content)}",
    )

    private fun deterministicRemoteId(kind: String, localId: String): String =
        UUID.nameUUIDFromBytes("trio-cloud:$kind:$localId".toByteArray(Charsets.UTF_8)).toString()

    private fun canonicalJson(raw: String): String = runCatching {
        canonicalValue(JSONTokener(raw).nextValue())
    }.getOrElse { raw }

    private fun canonicalValue(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(
            prefix = "{",
            postfix = "}",
            separator = ",",
        ) { key -> "${JSONObject.quote(key)}:${canonicalValue(value.opt(key))}" }
        is JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]", separator = ",") {
            canonicalValue(value.opt(it))
        }
        JSONObject.NULL, null -> "null"
        else -> value.toString()
    }

    private fun normalizeParts(value: Any): String = when (value) {
        is JSONArray -> value.toString()
        is JSONObject -> JSONArray().put(value).toString()
        JSONObject.NULL -> JSONArray().toString()
        else -> JSONArray().put(JSONObject().put("type", "text").put("value", value.toString())).toString()
    }

    private fun parseJsonValue(raw: String): Any = runCatching {
        JSONTokener(raw).nextValue()
    }.getOrElse {
        JSONArray().put(JSONObject().put("type", "text").put("value", raw))
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun parseTimestamp(value: String, fallback: Long): Long =
        runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(fallback)

    private fun formatTimestamp(epochMs: Long): String = Instant.ofEpochMilli(epochMs).toString()

    private fun restUrl(table: String): HttpUrl {
        val endpoint = projectEndpoint ?: throw SyncFailure("Supabase is not configured for chat sync.")
        return endpoint.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(table)
            .build()
    }

    private fun authorizedRequest(url: HttpUrl, accessToken: String): Request.Builder = Request.Builder()
        .url(url)
        .header("apikey", publishableKey)
        .header("Authorization", "Bearer $accessToken")
        .header("Accept", "application/json")

    private fun execute(request: Request): String = httpClient.newCall(request).execute().use { response ->
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) throw SyncHttpFailure(response.code)
        if (body.toByteArray(Charsets.UTF_8).size > MAX_RESPONSE_BYTES) {
            throw SyncFailure("A sync response exceeded its safe size limit.")
        }
        body
    }

    private fun requireConfigured() {
        if (projectEndpoint == null || publishableKey.isBlank()) throw SyncFailure("Supabase is not configured for chat sync.")
    }

    private class SyncFailure(message: String) : IOException(message)
    private class SyncHttpFailure(val statusCode: Int) : IOException("Chat sync HTTP $statusCode")

    private data class RemoteChat(
        val id: String,
        val localId: String,
        val title: String?,
        val createdAt: Long,
        val updatedAt: Long,
    )

    private data class RemoteMessage(
        val id: String,
        val localId: String,
        val chatId: String,
        val role: String,
        val content: String,
        val createdAt: Long,
        val updatedAt: Long,
        val sortOrder: Int,
    )

    private data class SyncSnapshot(
        val chats: Map<String, String> = emptyMap(),
        val messages: Map<String, String> = emptyMap(),
    )

    private val httpClient: OkHttpClient by lazy {
        NetworkHttp.client(
            NetworkHttp.DEFAULT_TAG,
            OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build(),
        )
    }

    companion object {
        private const val PREFS_FILE = "trio_chat_sync_state"
        private const val PAGE_SIZE = 250
        private const val UPSERT_BATCH_SIZE = 50
        private const val DELETE_BATCH_SIZE = 100
        private const val MAX_UPSERT_BATCH_BYTES = 1_500_000
        private const val MAX_SYNC_ROWS = 20_000
        private const val MAX_RESPONSE_BYTES = 2_500_000
        private const val MAX_SNAPSHOT_CHARS = 4_000_000
        private const val AUTO_SYNC_DEBOUNCE_MS = 1_500L
        private const val AUTO_SYNC_MIN_INTERVAL_MS = 15_000L
        private const val CLOUD_RESTORED_MODEL_ID = "cloud-sync"
        private const val SNAPSHOT_PREFIX = "sync_snapshot:"
        private const val LAST_SYNC_PREFIX = "last_sync_at:"
        private val UUID_PATTERN = Regex("^[0-9a-fA-F-]{36}$")
        private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")

        private val singletonLock = Any()

        @Volatile
        private var singleton: ChatCloudSyncRepository? = null

        fun get(context: Context): ChatCloudSyncRepository {
            singleton?.let { return it }
            return synchronized(singletonLock) {
                singleton ?: ChatCloudSyncRepository(context.applicationContext).also { singleton = it }
            }
        }

        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

        private fun snapshotKey(userId: String) = "$SNAPSHOT_PREFIX$userId"
        private fun lastSyncKey(userId: String) = "$LAST_SYNC_PREFIX$userId"

        private fun JSONObject?.toStringMap(): Map<String, String> {
            val obj = this ?: throw SyncFailure("Encrypted sync metadata is incomplete.")
            val out = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.opt(key)
                if (key.isBlank() || value !is String || !SHA256_PATTERN.matches(value)) {
                    throw SyncFailure("Encrypted sync metadata contains an invalid baseline.")
                }
                out[key] = value
            }
            return out
        }

        private fun JSONObject.optStringOrNull(name: String): String? =
            if (!has(name) || isNull(name)) null else optString(name).takeIf(String::isNotBlank)
    }
}
