package com.example.bandbridge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 采集手机状态并打包成 JSON，供 BridgeService 推送到手环。
 *
 * 状态项：电量 / 充电状态 / 媒体音量 / 铃声音量 / 亮度 / WiFi SSID + 信号
 * 所有项都做了异常保护和权限降级，单项失败不影响其它项。
 */
class StatusCollector(private val context: Context) {

    companion object {
        private const val TAG = "BandBridge"
    }

    /**
     * 手电筒真实状态：CameraManager 没有公开的 getTorchMode，改读相机服务日志。
     * 读不到时退回动作后的本地状态，避免机型差异导致按钮永远不亮。
     */
    fun readTorchState(): Boolean {
        // 刚切换的 1.5s 内以动作结果为准；相机服务日志通常还没写完
        if (System.currentTimeMillis() - PhoneState.torchUpdatedAt < 1500L) {
            return PhoneState.torchOn
        }
        return try {
            val out = ShellExecutor.exec(
                "dumpsys media.camera | grep 'Torch for camera id' | head -n 1"
            )
            val m = Regex("turned (on|off)").find(out)
            if (m != null) {
                val on = m.groupValues[1] == "on"
                PhoneState.torchOn = on
                on
            } else {
                PhoneState.torchOn
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "readTorchState failed", e)
            PhoneState.torchOn
        }
    }

    fun collect(): JSONObject {
        val json = JSONObject()
        json.put("tag", "status")
        json.put("ts", System.currentTimeMillis())
        json.put("battery", collectBattery())
        json.put("volume", collectVolume())
        json.put("brightness", collectBrightness())
        json.put("wifi", collectWifi())
        json.put("airplane", isAirplaneOn())
        json.put("torch", readTorchState())
        json.put("hotspot", isHotspotOn())
        json.put("wifiOn", isWifiOn())
        json.put("dataOn", isDataEnabled())
        json.put("btOn", isBtOn())
        json.put("screenOn", isScreenOn())
        val record = ScreenTools.stateJson()
        json.put("recording", record.optBoolean("recording"))
        json.put("recordSeconds", record.optInt("recordSeconds"))
        json.put("recordPath", record.optString("recordPath"))
        json.put("cellular", collectCellular())
        return json
    }

    /** 屏幕是否亮着（isInteractive：息屏/锁屏后为 false） */
    fun isScreenOn(): Boolean {
        return try {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        } catch (e: Exception) {
            true
        }
    }

    /**
     * 多卡状态：每张已激活 SIM 的运营商、信号等级（0-4）、dBm、该卡数据是否开启。
     * 需要 READ_PHONE_STATE；拿不到权限时返回 no-permission，不伪造数据。
     */
    private fun collectCellular(): JSONObject {
        val out = JSONObject()
        try {
            out.put("dataOn", isDataEnabled())
            val granted = context.checkSelfPermission(
                Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                out.put("error", "no-permission")
                out.put("sims", JSONArray())
                return out
            }

            val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE)
                as SubscriptionManager
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val infos = try {
                sm.activeSubscriptionInfoList
            } catch (e: Exception) {
                AppLog.w(TAG, "activeSubscriptionInfoList failed", e)
                null
            } ?: emptyList()

            val arr = JSONArray()
            infos.forEach { info ->
                try {
                    val slot = info.simSlotIndex + 1
                    val subTm = tm.createForSubscriptionId(info.subscriptionId)
                    val ss = try { subTm.signalStrength } catch (e: Exception) { null }
                    // 格数：优先用 miuiLevel（见下），拿不到才退回 dBm 自算
                    // getCellSignalStrengths() 是公开 API（API 29+）；单数的
                    // getCellSignalStrength() 是 hidden API，反射必失败（表现为 dbm 恒 -999）
                    val sigCells = try {
                        if (Build.VERSION.SDK_INT >= 29) ss?.cellSignalStrengths else null
                    } catch (e: Exception) {
                        null
                    }
                    val sigCell = sigCells?.firstOrNull { it.dbm > -200 }
                    val rawDbm = try { sigCell?.dbm ?: -999 } catch (e: Exception) { -999 }
                    val dbm = if (rawDbm > -200) rawDbm else -999
                    val levelByDbm = when {
                        dbm >= -85 -> 4
                        dbm >= -95 -> 3
                        dbm >= -105 -> 2
                        dbm >= -115 -> 1
                        dbm > -200 -> 0
                        else -> -1
                    }
                    val level = if (levelByDbm >= 0) levelByDbm else (ss?.level ?: -1)
                    // HyperOS 状态栏画格子用的是 miuiLevel，它在 CellSignalStrengthNr/Lte 这些单元对象上
                    // （dumpsys 可见 `CellSignalStrengthNr:{ ... miuiLevel = 4 ... }`），SignalStrength 本身没有。
                    // 真机实测 -92dBm 给 4 格，而 AOSP level=1、按 dBm 自算=3，所以必须优先取它。
                    // getMiuiLevel 是小米加的方法，不在 AOSP hiddenapi 名单里，普通应用可反射（framework.jar 里已确认存在）。
                    val miuiLevel = try {
                        val target: Any? = sigCell ?: ss
                        val m = target?.javaClass?.getMethod("getMiuiLevel")
                        m?.isAccessible = true
                        (m?.invoke(target) as? Int) ?: -1
                    } catch (e: Throwable) {
                        -1
                    }
                    val shownLevel = if (miuiLevel >= 0) minOf(miuiLevel, 4) else level
                    // 常驻诊断：格数对不上时先看这行（miui=-1 说明反射没通，落回自算）
                    AppLog.i(TAG, "sim slot=$slot dbm=$dbm aosp=${ss?.level} miui=$miuiLevel shown=$shownLevel")
                    val carrier = info.carrierName?.toString()
                        ?: info.displayName?.toString()
                        ?: "SIM$slot"
                    val data = try { subTm.isDataEnabled } catch (e: Exception) { false }
                    arr.put(
                        JSONObject()
                            .put("slot", slot)
                            .put("subId", info.subscriptionId)
                            .put("carrier", carrier)
                            .put("level", shownLevel)
                            .put("dbm", dbm)
                            .put("data", data)
                    )
                } catch (e: Exception) {
                    AppLog.w(TAG, "collect sim failed", e)
                }
            }
            out.put("sims", arr)
            out.put("count", arr.length())
            // 当前承载流量的那张卡；双卡时手环靠它高亮，并在点击未激活卡时切换过去
            val dataSub = try {
                SubscriptionManager.getDefaultDataSubscriptionId()
            } catch (e: Exception) {
                -1
            }
            out.put("dataSub", dataSub)
            // 双卡排查用：手环高亮靠 dataSub==sims[].subId，取不到就会两行都不亮
            AppLog.i(TAG, "cellular sims=${arr.length()} dataSub=$dataSub dataOn=${out.optBoolean("dataOn")}")
        } catch (e: Exception) {
            AppLog.w(TAG, "collectCellular failed", e)
            out.put("error", e.message ?: "unknown")
            out.put("sims", JSONArray())
        }
        return out
    }

    /** 蓝牙是否开着（飞行模式下我们用 cmd bluetooth_manager enable 强行保住） */
    fun isBtOn(): Boolean {
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
            bm.adapter?.isEnabled == true
        } catch (e: Throwable) {
            try {
                Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0) == 1
            } catch (e2: Exception) {
                false
            }
        }
    }

    fun isWifiOn(): Boolean {
        return try {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
        } catch (e: Exception) {
            false
        }
    }

    /** 移动数据开关状态（双卡时取默认卡；飞行模式下射频关闭，不能沿用飞行前的开关值） */
    fun isDataEnabled(): Boolean {
        if (isAirplaneOn()) return false
        return try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager
            tm.isDataEnabled
        } catch (e: Exception) {
            try {
                Settings.Global.getInt(context.contentResolver, "mobile_data", 0) == 1
            } catch (e2: Exception) {
                false
            }
        }
    }

    private fun isAirplaneOn(): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0
            ) == 1
        } catch (e: Exception) {
            false
        }
    }

    /** 热点状态：优先看 WiFi 的 SoftApManager 数量；结果缓存 20s，避免每次采样都起 shell */
    private fun isHotspotOn(): Boolean {
        val now = System.currentTimeMillis()
        if (now - PhoneState.hotspotCheckedAt < 20_000L) return PhoneState.hotspotOn
        return try {
            val on = readHotspotState()
            PhoneState.hotspotOn = on
            PhoneState.hotspotCheckedAt = now
            on
        } catch (e: Exception) {
            AppLog.w(TAG, "isHotspotOn failed", e)
            PhoneState.hotspotOn
        }
    }

    /** 强制读一次真实状态，供开关动作判断方向；不要用 20s 缓存，否则会“点反向” */
    fun isHotspotOnFresh(): Boolean {
        PhoneState.hotspotCheckedAt = 0L
        return isHotspotOn()
    }

    private fun readHotspotState(): Boolean {
        // HyperOS 的 dumpsys wifi 里有 "Wifi Soft AP state is: true/false"，这是 WiFi 热点本身；
        // 不能只看 tethering 的 Upstream wanted——USB 网络共享也会让它为 true，导致热点按钮点反向。
        val wifi = ShellExecutor.exec("dumpsys wifi | grep -m1 'Wifi Soft AP state is'")
        val wifiState = Regex("Wifi Soft AP state is: (true|false)").find(wifi)
            ?.groupValues?.get(1)
        if (wifiState != null) return wifiState == "true"
        val tether = ShellExecutor.exec("dumpsys tethering | grep -m1 'ap0 - TetheredState'")
        return tether.startsWith("ok:") && tether.contains("ap0 - TetheredState")
    }

    private fun collectBattery(): JSONObject {
        return try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val batteryIntent = context.registerReceiver(null, filter)
            if (batteryIntent == null) {
                JSONObject().put("error", "no battery intent")
            } else {
                val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val plugged = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                val status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val percent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
                val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING

                JSONObject()
                    .put("percent", percent)
                    .put("charging", charging)
                    .put("plugged", plugged)
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "collectBattery failed", e)
            JSONObject().put("error", e.message ?: "unknown")
        }
    }

    private fun collectVolume(): JSONObject {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val music = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val musicMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val ring = am.getStreamVolume(AudioManager.STREAM_RING)
            val ringMax = am.getStreamMaxVolume(AudioManager.STREAM_RING)
            val ringerMode = when (am.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> "normal"
            }

            JSONObject()
                .put("music", music)
                .put("musicMax", musicMax)
                .put("ring", ring)
                .put("ringMax", ringMax)
                .put("mode", ringerMode)
        } catch (e: Exception) {
            AppLog.w(TAG, "collectVolume failed", e)
            JSONObject().put("error", e.message ?: "unknown")
        }
    }

    private fun collectBrightness(): JSONObject {
        return try {
            val value = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                -1
            )
            val mode = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            JSONObject()
                .put("value", value)
                .put("max", 255)
                .put("auto", mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
        } catch (e: Exception) {
            AppLog.w(TAG, "collectBrightness failed", e)
            JSONObject().put("error", e.message ?: "unknown")
        }
    }

    private fun collectWifi(): JSONObject {
        return try {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            // 不要再用 WifiInfo.networkId 判断连接：Android 13+ 对普通应用会返回 -1（被脱敏）
            var connected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val info = wm.connectionInfo
            var rssi = if (connected && info != null) info.rssi else -1
            var ssid = if (connected && info != null) info.ssid else null
            if (ssid == "<unknown ssid>" || ssid.isNullOrBlank()) ssid = null

            // 手机可能同时连着 WiFi 和蜂窝，但默认网络是蜂窝；此时 activeNetwork 不是 WiFi，
            // 只看 ConnectivityManager 会把“WiFi 已连接”误判成未连接。cmd wifi status 才是准的。
            val on = wm.isWifiEnabled
            if (on) {
                val r = ShellExecutor.exec("cmd wifi status")
                if (r.startsWith("ok:")) {
                    val text = r.removePrefix("ok:")
                    val m = Regex("Wifi is connected to \"([^\"]+)\"").find(text)
                    connected = m != null
                    if (m != null) ssid = m.groupValues[1]
                    // 只在当前连接的 WifiInfo 行里取 RSSI，避免匹配到扫描列表里的其他 AP
                    val infoLine = text.lineSequence().firstOrNull { it.contains("WifiInfo:") }
                    val rm = Regex("RSSI: (-?\\d+)").find(infoLine ?: "")
                    if (rm != null) rssi = rm.groupValues[1].toInt()
                }
            }
            if (!connected) {
                rssi = -1
                ssid = null
            }
            if (ssid == "<unknown ssid>" || ssid.isNullOrBlank()) ssid = null

            val signalLevel = if (connected && rssi > -100) {
                WifiManager.calculateSignalLevel(rssi, 5) // 0..4，和 UI 的 /4 对齐
            } else -1

            JSONObject()
                .put("on", on)
                .put("connected", connected)
                .put("signal", signalLevel)
                .put("rssi", rssi)
                .put("ssid", if (connected) (ssid?.trim('"') ?: "unknown") else "")
        } catch (e: Exception) {
            AppLog.w(TAG, "collectWifi failed", e)
            JSONObject().put("error", e.message ?: "unknown")
        }
    }

    private fun hasLocationPermission(): Boolean {
        return context.checkSelfPermission(
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }
}


