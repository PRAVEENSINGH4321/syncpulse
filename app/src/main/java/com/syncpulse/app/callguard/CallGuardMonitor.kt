package com.syncpulse.app.callguard

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import com.syncpulse.app.PermissionHelper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Strict Phone Call Exclusion monitor for both Host and Client modes.
 *
 * Detects incoming/active cellular calls (RINGING / OFFHOOK via TelephonyCallback or PhoneStateListener),
 * VoIP/communication calls (via AudioManager.OnModeChangedListener + polling fallback),
 * and AudioFocus loss (client mode) so:
 * - Host immediately pauses outgoing capture/playback until the call ends.
 * - Client immediately mutes ONLY its own output, notifies the host ("Call Muted"),
 *   and resumes synced playback automatically when the call ends.
 */
class CallGuardMonitor(
    private val context: Context,
    private val onStateChanged: (isInterrupted: Boolean, reasonLabel: String) -> Unit
) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var callbackExecutor: ExecutorService? = null

    private val started = AtomicBoolean(false)
    private var manageAudioFocus = false

    @Volatile
    private var telephonyInCall = false

    @Volatile
    private var telephonyReason = ""

    @Volatile
    private var audioModeInCall = false

    @Volatile
    private var audioModeReason = ""

    @Volatile
    private var focusLost = false

    @Volatile
    private var lastReportedInterrupted = false

    @Volatile
    private var lastReportedReason = ""

    private var telephonyCallback: TelephonyCallback? = null

    @Suppress("DEPRECATION")
    private var legacyPhoneListener: PhoneStateListener? = null

    private var modeChangedListener: AudioManager.OnModeChangedListener? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusLost = true
                evaluateAndNotify()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Keep quiet on transient prompts during outdoor party playback
                focusLost = true
                evaluateAndNotify()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusLost = false
                evaluateAndNotify()
            }
        }
    }

    private val modePollRunnable = object : Runnable {
        override fun run() {
            if (!started.get()) return
            updateAudioMode(audioManager.mode)
            mainHandler.postDelayed(this, 1200L)
        }
    }

    val isInterrupted: Boolean
        get() = telephonyInCall || audioModeInCall || (manageAudioFocus && focusLost)

    fun start(requestAudioFocus: Boolean) {
        if (!started.compareAndSet(false, true)) return
        manageAudioFocus = requestAudioFocus
        if (callbackExecutor == null || callbackExecutor?.isShutdown == true) {
            callbackExecutor = Executors.newSingleThreadExecutor()
        }

        // Initial snapshot
        updateAudioMode(audioManager.mode)
        registerTelephonyMonitor()
        registerAudioModeMonitor()

        if (manageAudioFocus) {
            requestFocus()
        }
        evaluateAndNotify(force = true)
    }

    fun requestFocus(): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
            .build()
        audioFocusRequest = req
        val result = audioManager.requestAudioFocus(req)
        focusLost = result == AudioManager.AUDIOFOCUS_REQUEST_FAILED
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        mainHandler.removeCallbacks(modePollRunnable)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            unregisterApi31Listeners()
        } else {
            unregisterLegacyPhoneListener()
        }

        audioFocusRequest?.let { req ->
            try {
                audioManager.abandonAudioFocusRequest(req)
            } catch (_: Exception) {
            }
        }
        audioFocusRequest = null
        callbackExecutor?.shutdownNow()
        callbackExecutor = null
        telephonyInCall = false
        audioModeInCall = false
        focusLost = false
    }

    private fun registerTelephonyMonitor() {
        if (telephonyManager == null) return
        if (!PermissionHelper.hasPermission(context, Manifest.permission.READ_PHONE_STATE)) {
            // AudioManager mode listener + polling fallback still catches active cellular & VoIP calls
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerApi31Telephony()
            } else {
                registerLegacyPhoneListener()
            }
        } catch (_: SecurityException) {
            // Graceful fallback to AudioManager mode monitoring
        }
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerApi31Telephony() {
        val exec = callbackExecutor ?: return
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                handleCallState(state)
            }
        }
        telephonyCallback = cb
        telephonyManager?.registerTelephonyCallback(exec, cb)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun registerLegacyPhoneListener() {
        mainHandler.post {
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    handleCallState(state)
                }
            }
            legacyPhoneListener = listener
            telephonyManager?.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
        }
    }

    @Suppress("DEPRECATION")
    private fun unregisterLegacyPhoneListener() {
        legacyPhoneListener?.let { listener ->
            try {
                telephonyManager?.listen(listener, PhoneStateListener.LISTEN_NONE)
            } catch (_: Exception) {
            }
        }
        legacyPhoneListener = null
    }

    private fun registerAudioModeMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val exec = callbackExecutor ?: return
            val listener = AudioManager.OnModeChangedListener { mode ->
                updateAudioMode(mode)
            }
            modeChangedListener = listener
            try {
                audioManager.addOnModeChangedListener(exec, listener)
            } catch (_: Exception) {
                mainHandler.post(modePollRunnable)
            }
        } else {
            // Polling fallback only on API < 31 where OnModeChangedListener does not exist
            mainHandler.post(modePollRunnable)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterApi31Listeners() {
        telephonyCallback?.let { cb ->
            try {
                telephonyManager?.unregisterTelephonyCallback(cb)
            } catch (_: Exception) {
            }
        }
        telephonyCallback = null

        modeChangedListener?.let { listener ->
            try {
                audioManager.removeOnModeChangedListener(listener)
            } catch (_: Exception) {
            }
        }
        modeChangedListener = null
    }

    private fun handleCallState(state: Int) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                telephonyInCall = true
                telephonyReason = "Incoming call"
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                telephonyInCall = true
                telephonyReason = "Active phone call"
            }
            else -> {
                telephonyInCall = false
                telephonyReason = ""
            }
        }
        evaluateAndNotify()
    }

    private fun updateAudioMode(mode: Int) {
        when (mode) {
            AudioManager.MODE_RINGTONE -> {
                audioModeInCall = true
                audioModeReason = "Incoming call"
            }
            AudioManager.MODE_IN_CALL -> {
                audioModeInCall = true
                audioModeReason = "Active call"
            }
            AudioManager.MODE_IN_COMMUNICATION -> {
                audioModeInCall = true
                audioModeReason = "Voice / VoIP call"
            }
            else -> {
                audioModeInCall = false
                audioModeReason = ""
            }
        }
        evaluateAndNotify()
    }

    private fun evaluateAndNotify(force: Boolean = false) {
        val interrupted = isInterrupted
        val reason = when {
            telephonyInCall -> telephonyReason
            audioModeInCall -> audioModeReason
            manageAudioFocus && focusLost -> "Audio interrupted"
            else -> ""
        }
        if (force || interrupted != lastReportedInterrupted || reason != lastReportedReason) {
            lastReportedInterrupted = interrupted
            lastReportedReason = reason
            onStateChanged(interrupted, reason)
        }
    }
}
