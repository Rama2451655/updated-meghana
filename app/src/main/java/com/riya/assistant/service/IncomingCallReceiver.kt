package com.riya.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.speech.tts.TextToSpeech
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import com.riya.assistant.core.model.AssistantState
import java.util.Locale

class IncomingCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        if (state != TelephonyManager.EXTRA_STATE_RINGING) return

        @Suppress("DEPRECATION")
        val rawNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
        val announcement = resolveAnnouncement(context, rawNumber)

        if (NexaOverlayService.canDrawOverlay(context)) {
            NexaOverlayService.showPopup(
                context = context,
                state = AssistantState.SPEAKING,
                headline = announcement,
                subText = "Say \"Meghna, answer call\" or \"Meghna, reject call\""
            )
        }

        val appCtx = context.applicationContext
        var ttsRef: TextToSpeech? = null
        ttsRef = TextToSpeech(appCtx) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsRef?.language = Locale.getDefault()
                ttsRef?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { ttsRef?.shutdown() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { ttsRef?.shutdown() }
                })
                ttsRef?.speak(announcement, TextToSpeech.QUEUE_FLUSH, null, "nexa_caller_announce")
            } else {
                ttsRef?.shutdown()
            }
        }
    }

    private fun resolveAnnouncement(context: Context, rawNumber: String): String {
        val clean = rawNumber.filter { it.isDigit() || it == '+' }
        if (clean.isBlank()) return "Incoming call."
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(clean))
            val name = context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim() else null
            }
            if (!name.isNullOrBlank()) return "Incoming call from $name."
        }
        return "Incoming call from ${clean.toCharArray().joinToString(" ")}."
    }
}
