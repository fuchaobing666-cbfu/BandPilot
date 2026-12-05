package com.example.bandbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机 / 应用升级 后重新拉起 BridgeService。
 *
 * BOOT_COMPLETED 属 Android 8+ 隐式广播豁免名单；
 * MY_PACKAGE_REPLACED 只发给本包，清单注册同样有效。
 * 注意：USER_PRESENT 不在豁免名单，targetSdk 35 下静态注册收不到，故不注册。
 * 用户主动"强行停止"后系统不会投递这些广播，只能靠用户再次打开应用。
 */
class BootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BandBridge/Boot"
    }

    override fun onReceive(context: Context, intent: Intent) {
        AppLog.i(TAG, "onReceive action=${intent.action}")
        BridgeService.ensureRunning(context.applicationContext)

        // 白名单命令含 waitFor，丢到后台线程执行
        Thread { BridgeService.applyKeepAliveWhitelist(context.applicationContext) }.start()
    }
}
