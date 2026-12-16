package com.sadabmunshi.trio.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** OAuth data received from a `trio://oauth/callback` deep link. */
data class OAuthCallbackPayload(
    val code: String?,
    val state: String?,
    val error: String?,
)

/**
 * Process-local handoff for the callback route. The callback is deliberately
 * not persisted here; connector OAuth keeps only its signed, expiring state in
 * fail-closed encrypted preferences and consumes this payload in the UI.
 */
object OAuthCallbackHolder {
    private val pending = MutableStateFlow<OAuthCallbackPayload?>(null)
    val callbacks: StateFlow<OAuthCallbackPayload?> = pending.asStateFlow()

    @Synchronized
    fun publish(callback: OAuthCallbackPayload) {
        pending.value = callback
    }

    fun peek(): OAuthCallbackPayload? = pending.value

    @Synchronized
    fun consume(): OAuthCallbackPayload? {
        val callback = pending.value ?: return null
        pending.value = null
        return callback
    }

    /** Consume only if the event is still current, so collectors cannot eat a newer callback. */
    @Synchronized
    fun consumeIfCurrent(callback: OAuthCallbackPayload): Boolean {
        if (pending.value != callback) return false
        pending.value = null
        return true
    }
}
