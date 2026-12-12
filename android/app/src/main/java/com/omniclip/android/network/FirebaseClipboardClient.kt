package com.omniclip.android.network

import com.omniclip.android.crypto.ClipboardPayload
import com.omniclip.android.data.ConnectionStatus
import com.omniclip.android.data.FirebaseEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.min

class FirebaseClipboardClient {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val putClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    // Firebase RTDB sends keep-alive events roughly every 30s; 90s detects dead sockets cleanly.
    private val sseClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun putClipboard(
        baseUrl: String,
        authSecret: String,
        payload: ClipboardPayload
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = FirebaseEndpoint.buildLatestJsonUrl(baseUrl, authSecret)
            val bodyString = json.encodeToString(payload)
            val request = Request.Builder()
                .url(endpoint)
                .put(bodyString.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            putClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string()?.take(200).orEmpty()
                    throw IOException("HTTP ${response.code}: $errorBody")
                }
            }
        }
    }

    suspend fun streamClipboard(
        baseUrl: String,
        authSecret: String,
        onStatus: (ConnectionStatus, String, String?) -> Unit,
        onPayload: suspend (ClipboardPayload) -> Unit
    ) {
        val endpoint = FirebaseEndpoint.buildLatestJsonUrl(baseUrl, authSecret)
        var backoffMs = INITIAL_BACKOFF_MS

        while (currentCoroutineContext().isActive) {
            onStatus(ConnectionStatus.CONNECTING, "Connecting to Firebase SSE...", null)
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()

                withContext(Dispatchers.IO) {
                    val call = sseClient.newCall(request)
                    val cancellationHandle = currentCoroutineContext()[kotlinx.coroutines.Job]
                        ?.invokeOnCompletion { call.cancel() }
                    try {
                        call.execute().use { response ->
                            if (!response.isSuccessful) {
                                val err = response.body?.string()?.take(180).orEmpty()
                                throw IOException("SSE HTTP ${response.code} $err")
                            }

                            val source = response.body?.source()
                                ?: throw IOException("Empty SSE response body")

                            backoffMs = INITIAL_BACKOFF_MS
                            onStatus(ConnectionStatus.CONNECTED, "Live SSE connected", null)

                            var eventName = ""
                            val dataBuffer = StringBuilder()

                            while (currentCoroutineContext().isActive) {
                                val line = source.readUtf8Line() ?: break
                                when {
                                    line.isEmpty() -> {
                                        if (eventName.isNotEmpty() || dataBuffer.isNotEmpty()) {
                                            val rawData = dataBuffer.toString().trim()
                                            val dispatchedEvent = eventName
                                            eventName = ""
                                            dataBuffer.clear()

                                            when (dispatchedEvent) {
                                                "put", "patch" -> {
                                                    parseFirebaseSsePayload(rawData)?.let { payload ->
                                                        onPayload(payload)
                                                    }
                                                }
                                                "cancel", "auth_revoked" -> {
                                                    throw IOException("Firebase stream $dispatchedEvent")
                                                }
                                                "keep-alive" -> Unit
                                            }
                                        }
                                    }
                                    line.startsWith("event:") -> {
                                        eventName = line.removePrefix("event:").trim()
                                    }
                                    line.startsWith("data:") -> {
                                        if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                                        dataBuffer.append(line.removePrefix("data:").trimStart())
                                    }
                                }
                            }
                        }
                    } finally {
                        cancellationHandle?.dispose()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = t.message ?: t::class.simpleName.orEmpty()
                onStatus(
                    ConnectionStatus.ERROR,
                    "Reconnecting in ${backoffMs / 1000}s...",
                    msg
                )
            }

            if (!currentCoroutineContext().isActive) break
            delay(backoffMs)
            backoffMs = min(backoffMs * 2, MAX_BACKOFF_MS)
        }
    }

    internal fun parseFirebaseSsePayload(rawData: String): ClipboardPayload? {
        if (rawData.isEmpty() || rawData == "null") return null
        val root = runCatching { json.parseToJsonElement(rawData).jsonObject }.getOrNull()
            ?: return null
        val innerData = root["data"] ?: return null
        if (innerData !is JsonObject) return null
        val requiredKeys = listOf("cipher", "iv", "sender", "ts")
        if (!requiredKeys.all { innerData.containsKey(it) }) return null
        return runCatching {
            json.decodeFromJsonElement<ClipboardPayload>(innerData)
        }.getOrNull()
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
    }
}
