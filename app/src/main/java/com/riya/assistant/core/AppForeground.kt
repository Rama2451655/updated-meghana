package com.riya.assistant.core

/** True while Nexa's own UI is on screen (set from MainActivity onStart/onStop). */
object AppForeground {
    @Volatile
    var visible: Boolean = false
}
