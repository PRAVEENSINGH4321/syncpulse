package com.syncpulse.app.audio.capture

sealed class CaptureStatus {
    data object Idle : CaptureStatus()
    data object Capturing : CaptureStatus()
    data object PausedForCall : CaptureStatus()
    data class DrmOrSilence(val message: String) : CaptureStatus()
    data class Error(val message: String) : CaptureStatus()
}
