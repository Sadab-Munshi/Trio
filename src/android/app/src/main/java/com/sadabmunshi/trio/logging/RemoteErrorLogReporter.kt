package com.sadabmunshi.trio.logging

import android.content.Context
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.auth.TrioAuthRepository
import com.sadabmunshi.trio.network.NetworkHttp
import io.github.jan.supabase.auth.status.SessionStatus
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** Best-effort, privacy-minimal writes to the owner/admin-visible `app_logs` table. */
object RemoteErrorLogReporter {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val client: OkHttpClient by lazy {
        NetworkHttp.client(
            NetworkHttp.DEFAULT_TAG,
            OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build(),
        )
    }

    /** Never sends exception messages, provider bodies, prompt text, or credentials. */
    fun report(
        context: Context,
        mode: String,
        errorSummary: String,
        modelUsed: String? = null,
        connectorUsed: String? = null,
        status: String = "error",
    ) {
        val endpoint = BuildConfig.SUPABASE_URL.trim().trimEnd('/').toHttpUrlOrNull()
            ?.takeIf { it.isHttps } ?: return
        val publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim().takeIf(String::isNotBlank) ?: return
        val auth = runCatching { TrioAuthRepository.get(context.applicationContext) }.getOrNull() ?: return
        val session = (auth.sessionStatus.value as? SessionStatus.Authenticated)?.session ?: return
        val userId = session.user?.id?.takeIf(String::isNotBlank) ?: return
        val accessToken = session.accessToken.takeIf(String::isNotBlank) ?: return

        val cleanSummary = errorSummary
            .filter { it == '\n' || it == '\t' || it.code >= 0x20 && it.code != 0x7f }
            .take(500)
            .ifBlank { "Remote operation failed." }
        val payload = JSONObject()
            .put("user_id", userId)
            .put("app_version", BuildConfig.VERSION_NAME.take(64))
            .put("mode", mode.filter { it.isLetterOrDigit() }.take(32))
            .put("model_used", modelUsed?.take(128))
            .put("connector_used", connectorUsed?.take(128))
            .put("status", status.filter { it.isLetterOrDigit() }.take(32))
            .put("error_summary", cleanSummary)
            .toString()
        val url = endpoint.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment("app_logs")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Type", jsonMediaType.toString())
            .header("Prefer", "return=minimal")
            .post(payload.toRequestBody(jsonMediaType))
            .build()
        runCatching {
            client.newCall(request).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) = Unit
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.close()
                }
            })
        }
    }
}
