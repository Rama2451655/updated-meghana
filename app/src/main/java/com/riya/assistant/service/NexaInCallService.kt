package com.riya.assistant.service

import android.os.Build
import android.telecom.Call
import android.telecom.InCallService

class NexaInCallService : InCallService() {

    companion object {
        @Volatile
        var instance: NexaInCallService? = null
            private set

        @Volatile
        var ringingCall: Call? = null
            private set
    }

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            if (state == Call.STATE_RINGING) {
                ringingCall = call
            } else if (ringingCall === call) {
                ringingCall = null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        if (call.state == Call.STATE_RINGING) {
            ringingCall = call
        }
        call.registerCallback(callCallback)
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callCallback)
        if (ringingCall === call) {
            ringingCall = null
        }
        super.onCallRemoved(call)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        ringingCall = null
        super.onDestroy()
    }

    fun answerRingingCallNow(): Boolean {
        val target = ringingCall ?: calls.firstOrNull { it.state == Call.STATE_RINGING } ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                target.answer(0)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun rejectRingingCallNow(): Boolean {
        val target = ringingCall ?: calls.firstOrNull { it.state == Call.STATE_RINGING } ?: return false
        return runCatching {
            target.reject(false, null)
            true
        }.getOrDefault(false)
    }
}
