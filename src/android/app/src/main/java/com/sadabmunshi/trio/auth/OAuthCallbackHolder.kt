package com.sadabmunshi.trio.auth

import java.util.concurrent.atomic.AtomicReference

/** OAuth data received from a `trio://oauth/callback` deep link. */
data class OAuthCallbackPayload(
    val code: String?,
    val state: String?,
    val error: String?,
)

/**
 * Process-local handoff for the callback route. OAuth/login code can consume
 * the latest result when it is ready; no callback values are persisted.
 */
object OAuthCallbackHolder {
    private val pending = AtomicReference<OAuthCallbackPayload?>(null)

    fun publish(callback: OAuthCallbackPayload) {
        pending.set(callback)
    }

    fun peek(): OAuthCallbackPayload? = pending.get()

    fun consume(): OAuthCallbackPayload? = pending.getAndSet(null)
}
