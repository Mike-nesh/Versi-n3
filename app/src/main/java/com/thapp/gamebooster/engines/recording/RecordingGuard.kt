package com.thapp.gamebooster.engines.recording

import com.thapp.gamebooster.R

import android.content.Context
import android.media.AudioManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class RecordingStatus(
    val activeAudioRecordingDetected: Boolean,
    val protectedRecorderPackages: Set<String>,
    val note: String,
)

@Singleton
class RecordingGuard @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun inspectScreenRecording(): RecordingStatus {
        val audioManager = context.getSystemService(AudioManager::class.java)
        val activeConfigs = try {
            audioManager?.activeRecordingConfigurations.orEmpty()
        } catch (_: Exception) { emptyList() }

        val isRecording = activeConfigs.isNotEmpty()

        return RecordingStatus(
            activeAudioRecordingDetected = isRecording,
            protectedRecorderPackages = KNOWN_RECORDER_PACKAGES,
            note = if (isRecording) {
                context.getString(R.string.device_message_active_recording_detected_channels_1_s_32,
                    (activeConfigs.size).toString()) +
                        context.getString(R.string
                            .device_message_capture_processes_will_be_protected_to_avoid_interrupti_33)
            } else {
                context.getString(R.string.device_message_no_active_microphone_or_internal_audio_capture_was_dete_34)
            },
        )
    }

    fun isProtectedRecorderPackage(packageName: String): Boolean {
        val normalized = packageName.trim().lowercase()
        if (normalized in KNOWN_RECORDER_PACKAGES) return true
        return RECORDER_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    companion object {
        private val RECORDER_KEYWORDS = listOf(
            "screenrecorder",
            "screen.recorder",
            "screencast",
            "streamlabs",
            "azscreenrecorder",
            "vidma",
            "mobizen",
            "du.recorder",
            "glip",
        )

        val KNOWN_RECORDER_PACKAGES: Set<String> = setOf(
            "com.miui.screenrecorder",
            "com.samsung.android.app.smartcapture",
            "com.oneplus.screenrecord",
            "com.oplus.screenrecorder",
            "com.motorola.screenshare",
            "com.hecorat.screenrecorder.free",
            "com.duapps.recorder",
            "com.rsupport.mvagent",
            "tv.twitch.android.app",
            "com.prism.live",
        )
    }
}
