package com.riya.assistant.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.KeyEvent

class NexaMediaNotificationListener : NotificationListenerService() {

    enum class MediaResult { SESSION, MEDIA_KEY, NO_PLAYER }

    companion object {
        @Volatile
        var pausedByNexa: Boolean = false

        fun resumeIfPausedByNexa(context: Context): Boolean {
            if (!pausedByNexa) return false
            pausedByNexa = false
            val res = dispatchMediaAction(context, "play")
            return res != MediaResult.NO_PLAYER
        }

        /** Canonical commands: next, previous, play, pause, toggle. */
        fun dispatchMediaAction(context: Context, command: String): MediaResult {
            val keyCode = when (command) {
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            }

            // 1) Direct session control (needs Notification Access). Works for Spotify,
            //    YT Music, Chrome/YouTube, any app that publishes a MediaSession.
            val viaSession = runCatching {
                val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val component = ComponentName(context, NexaMediaNotificationListener::class.java)
                val controllers = msm.getActiveSessions(component)
                val target = pickTarget(controllers, command) ?: return@runCatching false
                val tc = target.transportControls
                val playing = target.playbackState?.state == PlaybackState.STATE_PLAYING
                when (command) {
                    "next" -> tc.skipToNext()
                    "previous" -> tc.skipToPrevious()
                    "pause" -> tc.pause()
                    "play" -> tc.play()
                    else -> if (playing) tc.pause() else tc.play()
                }
                true
            }.getOrDefault(false)
            if (viaSession) return MediaResult.SESSION

            // 2) Fallback: system media key (no permission needed). Only claim success
            //    if something is audibly playing, or we were asked to start playback.
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val canStart = command == "play" || command == "toggle"
            if (!canStart && !am.isMusicActive) return MediaResult.NO_PLAYER
            val sent = runCatching {
                val now = SystemClock.uptimeMillis()
                am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
                am.dispatchMediaKeyEvent(KeyEvent(now, now + 20, KeyEvent.ACTION_UP, keyCode, 0))
                true
            }.getOrDefault(false)
            return if (sent) MediaResult.MEDIA_KEY else MediaResult.NO_PLAYER
        }

        private fun pickTarget(controllers: List<MediaController>, command: String): MediaController? {
            if (controllers.isEmpty()) return null
            fun state(c: MediaController) = c.playbackState?.state
            fun supports(c: MediaController): Boolean {
                val actions = c.playbackState?.actions ?: return true
                val flag = when (command) {
                    "next" -> PlaybackState.ACTION_SKIP_TO_NEXT
                    "previous" -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    else -> return true
                }
                return actions == 0L || (actions and flag) != 0L
            }
            val playing = controllers.filter { state(it) == PlaybackState.STATE_PLAYING }
            return when (command) {
                "next", "previous" ->
                    playing.firstOrNull { supports(it) } ?: playing.firstOrNull()
                "pause" -> playing.firstOrNull()
                // play / toggle: prefer the playing one, then the most recent paused one.
                else -> playing.firstOrNull()
                    ?: controllers.firstOrNull { state(it) == PlaybackState.STATE_PAUSED }
                    ?: controllers.firstOrNull()
            }
        }

        fun isNotificationAccessEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?: return false
            return flat.split(":").any {
                ComponentName.unflattenFromString(it)?.packageName == context.packageName
            }
        }

        fun openNotificationAccessSettings(context: Context) {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
