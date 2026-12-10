package com.riya.assistant.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.riya.assistant.core.security.KeystoreCryptoManager
import com.riya.assistant.core.storage.SettingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class NexaBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val micOk = ContextCompat.checkSelfPermission(
                context, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!micOk) return
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val s = SettingsDataStore(context.applicationContext, KeystoreCryptoManager()).settingsFlow.first()
                    if (s.wakeWordEnabled) {
                        ContextCompat.startForegroundService(
                            context.applicationContext,
                            Intent(context.applicationContext, RiyaVoiceForegroundService::class.java)
                        )
                    }
                } catch (_: Exception) {
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
