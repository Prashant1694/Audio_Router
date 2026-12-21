package com.audiorouter.call

import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/* Suspend wrappers for WebRTC's callback-style SDP calls. */

suspend fun PeerConnection.createOfferAwait(constraints: MediaConstraints = MediaConstraints()): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createOffer(createObserver(cont), constraints)
    }

suspend fun PeerConnection.createAnswerAwait(constraints: MediaConstraints = MediaConstraints()): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createAnswer(createObserver(cont), constraints)
    }

suspend fun PeerConnection.setLocalAwait(description: SessionDescription) =
    suspendCancellableCoroutine { cont -> setLocalDescription(setObserver(cont), description) }

suspend fun PeerConnection.setRemoteAwait(description: SessionDescription) =
    suspendCancellableCoroutine { cont -> setRemoteDescription(setObserver(cont), description) }

private fun createObserver(cont: kotlinx.coroutines.CancellableContinuation<SessionDescription>) = object : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) {
        if (cont.isActive) cont.resume(description)
    }

    override fun onCreateFailure(error: String?) {
        if (cont.isActive) cont.resumeWithException(IllegalStateException("WebRTC: $error"))
    }

    override fun onSetSuccess() = Unit
    override fun onSetFailure(error: String?) = Unit
}

private fun setObserver(cont: kotlinx.coroutines.CancellableContinuation<Unit>) = object : SdpObserver {
    override fun onSetSuccess() {
        if (cont.isActive) cont.resume(Unit)
    }

    override fun onSetFailure(error: String?) {
        if (cont.isActive) cont.resumeWithException(IllegalStateException("WebRTC: $error"))
    }

    override fun onCreateSuccess(description: SessionDescription?) = Unit
    override fun onCreateFailure(error: String?) = Unit
}
