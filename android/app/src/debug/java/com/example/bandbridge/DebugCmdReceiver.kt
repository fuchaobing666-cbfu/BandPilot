package com.example.bandbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 仅 debug 包存在：用 adb broadcast 触发开关/状态，便于真机验证；release 不包含 */
class DebugCmdReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.getStringExtra("action") ?: return
        val i = Intent(context, BridgeService::class.java)
            .setAction("DEBUG_CMD")
            .putExtra("action", action)
        context.startForegroundService(i)
    }
}
