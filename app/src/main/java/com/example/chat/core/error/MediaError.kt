package com.example.chat.core.error

sealed class MediaError(cause: Throwable? = null) : RuntimeException(cause) {
    sealed class TTS(cause: Throwable? = null) : MediaError(cause) {
        class NotConfigured(cause: Throwable? = null) : TTS(cause)
        class ServiceUnavailable(cause: Throwable? = null) : TTS(cause)
        class Cancelled(cause: Throwable? = null) : TTS(cause)
    }
    sealed class Recording(cause: Throwable? = null) : MediaError(cause) {
        class PermissionDenied(cause: Throwable? = null) : Recording(cause)
        class NoMic(cause: Throwable? = null) : Recording(cause)
        class Interrupted(cause: Throwable? = null) : Recording(cause)
    }
    sealed class ASR(cause: Throwable? = null) : MediaError(cause) {
        class NotConfigured(cause: Throwable? = null) : ASR(cause)
        class NetworkFailed(cause: Throwable? = null) : ASR(cause)
        class NoSpeech(cause: Throwable? = null) : ASR(cause)
        class Cancelled(cause: Throwable? = null) : ASR(cause)
    }
}
