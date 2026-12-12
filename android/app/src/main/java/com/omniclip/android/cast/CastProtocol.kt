package com.omniclip.android.cast

import kotlinx.serialization.Serializable

@Serializable
data class EncryptedSignalEnvelope(
    val cipher: String,
    val iv: String,
    val sender: String,
    val sessionId: String,
    val ts: Long
)

@Serializable
data class SessionDescriptionSignal(
    val type: String,
    val sdp: String,
    val sessionId: String
)

@Serializable
data class IceCandidateSignal(
    val sdpMid: String,
    val sdpMLineIndex: Int,
    val candidate: String,
    val sessionId: String
)

@Serializable
data class CastControlSignal(
    val action: String,
    val sessionId: String
)

@Serializable
data class RemoteInputCommand(
    val kind: String,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val x1: Double = 0.0,
    val y1: Double = 0.0,
    val x2: Double = 0.0,
    val y2: Double = 0.0,
    val dx: Double = 0.0,
    val dy: Double = 0.0,
    val durationMs: Long = 180L,
    val action: String = ""
)
