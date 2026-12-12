package com.omniclip.android.cast

import com.omniclip.android.crypto.OmniCrypto
import com.omniclip.android.data.FirebaseEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.min

sealed interface CastSignalEvent {
    data class Answer(val signal: SessionDescriptionSignal) : CastSignalEvent
    data class RemoteCandidate(val signal: IceCandidateSignal) : CastSignalEvent
    data class StopRequested(val sessionId: String) : CastSignalEvent
}

class CastSignalingClient {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val sseClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun clearCastSession(baseUrl: String, authSecret: String): Result<Unit> =
        putRawJson(baseUrl, authSecret, "cast.json", "null")

    suspend fun publishOffer(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        offer: SessionDescriptionSignal
    ): Result<Unit> {
        val plainJson = json.encodeToString(offer)
        val encrypted = OmniCrypto.encrypt(plainJson, passphrase)
        val envelope = EncryptedSignalEnvelope(
            cipher = encrypted.cipherBase64,
            iv = encrypted.ivBase64,
            sender = SENDER_ANDROID,
            sessionId = offer.sessionId,
            ts = System.currentTimeMillis()
        )
        return putRawJson(baseUrl, authSecret, "cast/offer.json", json.encodeToString(envelope))
    }

    suspend fun publishIceCandidate(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        candidate: IceCandidateSignal
    ): Result<Unit> {
        val plainJson = json.encodeToString(candidate)
        val encrypted = OmniCrypto.encrypt(plainJson, passphrase)
        val envelope = EncryptedSignalEnvelope(
            cipher = encrypted.cipherBase64,
            iv = encrypted.ivBase64,
            sender = SENDER_ANDROID,
            sessionId = candidate.sessionId,
            ts = System.currentTimeMillis()
        )
        return postRawJson(
            baseUrl,
            authSecret,
            "cast/candidates/android.json",
            json.encodeToString(envelope)
        )
    }

    suspend fun publishStopControl(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        sessionId: String
    ): Result<Unit> {
        val control = CastControlSignal(action = "stop", sessionId = sessionId)
        val encrypted = OmniCrypto.encrypt(json.encodeToString(control), passphrase)
        val envelope = EncryptedSignalEnvelope(
            cipher = encrypted.cipherBase64,
            iv = encrypted.ivBase64,
            sender = SENDER_ANDROID,
            sessionId = sessionId,
            ts = System.currentTimeMillis()
        )
        return putRawJson(baseUrl, authSecret, "cast/control.json", json.encodeToString(envelope))
    }

    suspend fun streamMacSignals(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        sessionId: String,
        onEvent: suspend (CastSignalEvent) -> Unit
    ) {
        val endpoint = FirebaseEndpoint.buildPathUrl(baseUrl, "cast.json", authSecret)
        var backoffMs = 1_000L

        while (currentCoroutineContext().isActive) {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()

                withContext(Dispatchers.IO) {
                    val call = sseClient.newCall(request)
                    val cancelHandle = currentCoroutineContext()[Job]
                        ?.invokeOnCompletion { call.cancel() }
                    try {
                        call.execute().use { response ->
                            if (!response.isSuccessful) {
                                throw IOException("Cast SSE HTTP ${response.code}")
                            }
                            val source = response.body?.source()
                                ?: throw IOException("Empty cast SSE body")
                            backoffMs = 1_000L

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

                                            if (dispatchedEvent == "put" || dispatchedEvent == "patch") {
                                                parseCastSseEvents(rawData, passphrase, sessionId)
                                                    .forEach { onEvent(it) }
                                            } else if (dispatchedEvent == "cancel" || dispatchedEvent == "auth_revoked") {
                                                throw IOException("Cast stream $dispatchedEvent")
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
                        cancelHandle?.dispose()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Retry cast signaling SSE with backoff.
            }

            if (!currentCoroutineContext().isActive) break
            delay(backoffMs)
            backoffMs = min(backoffMs * 2, 15_000L)
        }
    }

    private fun parseCastSseEvents(
        rawData: String,
        passphrase: String,
        sessionId: String
    ): List<CastSignalEvent> {
        if (rawData.isEmpty() || rawData == "null") return emptyList()
        val root = runCatching { json.parseToJsonElement(rawData).jsonObject }.getOrNull()
            ?: return emptyList()
        val path = root["path"]?.jsonPrimitive?.content ?: return emptyList()
        val dataNode = root["data"] ?: return emptyList()
        if (dataNode is JsonNull) return emptyList()

        val events = mutableListOf<CastSignalEvent>()

        when {
            path == "/" && dataNode is JsonObject -> {
                (dataNode["answer"] as? JsonObject)?.let { answerObj ->
                    decodeEnvelope<SessionDescriptionSignal>(answerObj, passphrase, sessionId, "macos")
                        ?.let { events.add(CastSignalEvent.Answer(it)) }
                }
                val candidatesObj = dataNode["candidates"] as? JsonObject
                val macCandidates = candidatesObj?.get("macos") as? JsonObject
                macCandidates?.values?.forEach { elem ->
                    (elem as? JsonObject)?.let { candObj ->
                        decodeEnvelope<IceCandidateSignal>(candObj, passphrase, sessionId, "macos")
                            ?.let { events.add(CastSignalEvent.RemoteCandidate(it)) }
                    }
                }
                (dataNode["control"] as? JsonObject)?.let { ctrlObj ->
                    decodeEnvelope<CastControlSignal>(ctrlObj, passphrase, sessionId, "macos")
                        ?.takeIf { it.action == "stop" }
                        ?.let { events.add(CastSignalEvent.StopRequested(it.sessionId)) }
                }
            }
            path == "/answer" && dataNode is JsonObject -> {
                decodeEnvelope<SessionDescriptionSignal>(dataNode, passphrase, sessionId, "macos")
                    ?.let { events.add(CastSignalEvent.Answer(it)) }
            }
            path.startsWith("/candidates/macos/") && dataNode is JsonObject -> {
                decodeEnvelope<IceCandidateSignal>(dataNode, passphrase, sessionId, "macos")
                    ?.let { events.add(CastSignalEvent.RemoteCandidate(it)) }
            }
            path == "/candidates/macos" && dataNode is JsonObject -> {
                dataNode.values.forEach { elem ->
                    (elem as? JsonObject)?.let { candObj ->
                        decodeEnvelope<IceCandidateSignal>(candObj, passphrase, sessionId, "macos")
                            ?.let { events.add(CastSignalEvent.RemoteCandidate(it)) }
                    }
                }
            }
            path == "/control" && dataNode is JsonObject -> {
                decodeEnvelope<CastControlSignal>(dataNode, passphrase, sessionId, "macos")
                    ?.takeIf { it.action == "stop" }
                    ?.let { events.add(CastSignalEvent.StopRequested(it.sessionId)) }
            }
        }
        return events
    }

    private inline fun <reified T> decodeEnvelope(
        obj: JsonObject,
        passphrase: String,
        expectedSessionId: String,
        expectedSender: String
    ): T? {
        val env = runCatching { json.decodeFromJsonElement<EncryptedSignalEnvelope>(obj) }.getOrNull()
            ?: return null
        if (env.sender != expectedSender || env.sessionId != expectedSessionId) return null
        val plain = runCatching { OmniCrypto.decrypt(env.cipher, env.iv, passphrase) }.getOrNull()
            ?: return null
        return runCatching { json.decodeFromString<T>(plain) }.getOrNull()
    }

    private suspend fun putRawJson(
        baseUrl: String,
        authSecret: String,
        relativePath: String,
        bodyString: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = FirebaseEndpoint.buildPathUrl(baseUrl, relativePath, authSecret)
            val request = Request.Builder()
                .url(endpoint)
                .put(bodyString.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}: ${resp.body?.string()?.take(160).orEmpty()}")
                }
            }
        }
    }

    private suspend fun postRawJson(
        baseUrl: String,
        authSecret: String,
        relativePath: String,
        bodyString: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = FirebaseEndpoint.buildPathUrl(baseUrl, relativePath, authSecret)
            val request = Request.Builder()
                .url(endpoint)
                .post(bodyString.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}: ${resp.body?.string()?.take(160).orEmpty()}")
                }
            }
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val SENDER_ANDROID = "android"
    }
}
