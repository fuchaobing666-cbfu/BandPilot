package com.example.bandbridge

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

/**
 * 拨号 / 发短信 / 双卡识别。
 *
 * 为什么用 TelecomManager.placeCall 而不是 ACTION_CALL：
 * placeCall 直接交给系统通话栈，不经过「后台启动 Activity」的限制，
 * 所以手环在手机息屏、锁屏时点一下也能拨出去；ACTION_CALL 走 startActivity，
 * 后台会被 BAL 静默吞掉（返回成功但不弹界面）。
 *
 * 双卡选卡：主键一律用 subscriptionId，不用卡槽。PhoneAccountHandle 的 id
 * 在不同机型上含义不一（AOSP 是 ICCID，部分 ROM 是 subId），所以按四级匹配：
 *   ① 反射 PhoneAccount#getSubscriptionId()  —— AOSP 设置页的映射方式
 *   ② handle.id 与 ICCID 完全相同
 *   ③ 运营商名唯一对上
 *   ④ 两侧数量一致时按顺序对应（最弱，探针里会标出来）
 * 匹配不上就不带 handle，让它走系统默认卡——能打出去比卡对更重要。
 */
object TelecomTools {
    private const val TAG = "BandBridge"

    /** 短信发送结果回执（服务里动态注册接收） */
    const val ACTION_SMS_SENT = "com.example.bandbridge.SMS_SENT"

    data class Sim(
        val subId: Int,
        val slot: Int,
        val label: String,
        val carrier: String,
        val isDefault: Boolean
    )

    fun has(ctx: Context, permission: String): Boolean =
        ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun canCall(ctx: Context) = has(ctx, Manifest.permission.CALL_PHONE)
    fun canSms(ctx: Context) = has(ctx, Manifest.permission.SEND_SMS)
    fun canContacts(ctx: Context) = has(ctx, Manifest.permission.READ_CONTACTS)

    private fun telecom(ctx: Context): TelecomManager? =
        try {
            ctx.getSystemService(TelecomManager::class.java)
        } catch (e: Throwable) {
            null
        }

    // ---------------- SIM ----------------

    fun sims(ctx: Context): List<Sim> {
        val out = ArrayList<Sim>()
        if (!has(ctx, Manifest.permission.READ_PHONE_STATE)) return out
        try {
            val sm = ctx.getSystemService(SubscriptionManager::class.java)
            val defaultSub = SubscriptionManager.getDefaultVoiceSubscriptionId()
            sm?.activeSubscriptionInfoList?.forEach { info ->
                val name = (info.displayName?.toString() ?: "").trim()
                    .ifEmpty { "卡" + (info.simSlotIndex + 1) }
                val carrier = (info.carrierName?.toString() ?: "").trim()
                out.add(
                    Sim(
                        subId = info.subscriptionId,
                        slot = info.simSlotIndex,
                        label = name,
                        carrier = carrier,
                        isDefault = info.subscriptionId == defaultSub
                    )
                )
            }
        } catch (e: Throwable) {
            AppLog.w(TAG, "list sims failed", e)
        }
        return out.sortedBy { it.slot }
    }

    private fun iccidOf(ctx: Context, subId: Int): String {
        return try {
            ctx.getSystemService(SubscriptionManager::class.java)
                ?.getActiveSubscriptionInfo(subId)?.iccId?.trim().orEmpty()
        } catch (e: Throwable) {
            ""
        }
    }

    // ---------------- PhoneAccount ----------------

    fun handles(ctx: Context): List<PhoneAccountHandle> = try {
        telecom(ctx)?.callCapablePhoneAccounts ?: emptyList()
    } catch (e: Throwable) {
        AppLog.w(TAG, "getCallCapablePhoneAccounts failed", e)
        emptyList()
    }

    /** 反射拿 PhoneAccount 的订阅 id；拿不到返回 -1（不同 ROM 可能直接抛隐藏 API 限制） */
    private fun accountSubId(ctx: Context, handle: PhoneAccountHandle): Int {
        return try {
            val account = telecom(ctx)?.getPhoneAccount(handle) ?: return -1
            val m = account.javaClass.getMethod("getSubscriptionId")
            (m.invoke(account) as? Int) ?: -1
        } catch (e: Throwable) {
            -1
        }
    }

    private fun accountLabel(ctx: Context, handle: PhoneAccountHandle): String = try {
        telecom(ctx)?.getPhoneAccount(handle)?.label?.toString().orEmpty()
    } catch (e: Throwable) {
        ""
    }

    /** 返回 (handle, 命中方式)；handle 为 null 表示交给系统默认卡 */
    fun resolve(ctx: Context, subId: Int): Pair<PhoneAccountHandle?, String> {
        if (subId <= 0) return Pair(null, "none")
        val hs = handles(ctx)
        if (hs.isEmpty()) return Pair(null, "no-handle")

        hs.forEach { h ->
            val id = accountSubId(ctx, h)
            if (id > 0 && id == subId) return Pair(h, "reflect")
        }

        val iccid = iccidOf(ctx, subId)
        if (iccid.isNotEmpty()) {
            hs.firstOrNull { it.id == iccid }?.let { return Pair(it, "iccid") }
        }

        val target = sims(ctx).firstOrNull { it.subId == subId }
        if (target != null) {
            val allSims = sims(ctx)
            val keys = listOf(target.carrier, target.label).filter { it.isNotEmpty() }
            for (key in keys) {
                val sameLabel = hs.filter { accountLabel(ctx, it) == key }
                val sameSim = allSims.filter { it.carrier == key || it.label == key }
                if (sameLabel.size == 1 && sameSim.size == 1) {
                    return Pair(sameLabel.first(), "label")
                }
            }
        }

        // 最后的顺序兜底：账户数与卡数一致时按槽位顺序对应
        val sims = sims(ctx)
        if (sims.size == hs.size) {
            val idx = sims.indexOfFirst { it.subId == subId }
            if (idx >= 0) return Pair(hs[idx], "order")
        }
        return Pair(null, "fallback-default")
    }

    // ---------------- 拨号 ----------------

    fun placeCall(ctx: Context, number: String, subId: Int): String {
        val num = number.trim()
        if (num.isEmpty()) return "error:call-no-number"
        if (!canCall(ctx)) return "error:call-perm"
        val tm = telecom(ctx) ?: return "error:call-no-service"

        val (handle, how) = resolve(ctx, subId)
        val extras = Bundle()
        if (handle != null) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)

        return try {
            tm.placeCall(Uri.fromParts("tel", num, null), extras)
            AppLog.i(TAG, "placeCall $num sim=$subId via=$how handle=${handle?.id ?: "default"}")
            "ok:call=dialing"
        } catch (e: Throwable) {
            AppLog.w(TAG, "placeCall failed, fallback to shell", e)
            dialViaShell(ctx, num, subId)
        }
    }

    /**
     * shell 兜底：shell uid 不受后台启动限制，`am start -a CALL` 必定弹通话界面。
     * 卡槽走小米/MTK 的老 extra（com.android.phone.extra.slot），只在 placeCall 抛错时才用。
     */
    fun dialViaShell(ctx: Context, number: String, subId: Int): String {
        val slot = sims(ctx).firstOrNull { it.subId == subId }?.slot ?: -1
        val escaped = Uri.encode(number)
        val slotArgs = if (slot >= 0) {
            "--ei com.android.phone.extra.slot $slot --ez com.android.phone.force.slot true"
        } else {
            ""
        }
        val r = ShellExecutor.exec("am start -a android.intent.action.CALL -d tel:$escaped $slotArgs")
        AppLog.i(TAG, "shell dial slot=$slot -> $r")
        return if (r.startsWith("ok:")) "ok:call=dialing" else "error:call-failed"
    }

    // ---------------- 短信 ----------------

    private fun smsManager(ctx: Context, subId: Int): SmsManager? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val base = ctx.getSystemService(SmsManager::class.java)
                if (subId > 0) base.createForSubscriptionId(subId) else base
            } else {
                if (subId > 0) SmsManager.getSmsManagerForSubscriptionId(subId) else SmsManager.getDefault()
            }
        } catch (e: Throwable) {
            AppLog.w(TAG, "sms manager failed sub=$subId", e)
            null
        }
    }

    /**
     * 发一条 SMS。返回值只是"已交给系统"，真正的结果由 ACTION_SMS_SENT 回执确认，
     * 手环先看到 ok:sms=queued，成功后 BridgeService 再补一条 ok:sms=sent。
     */
    fun sendSms(ctx: Context, number: String, text: String, subId: Int, requestCode: Int): String {
        val num = number.trim()
        val body = text.trim()
        if (num.isEmpty()) return "error:sms-no-number"
        if (body.isEmpty()) return "error:sms-empty"
        if (!canSms(ctx)) return "error:sms-perm"
        val sm = smsManager(ctx, subId) ?: return "error:sms-no-service"

        val sent = PendingIntent.getBroadcast(
            ctx,
            requestCode,
            Intent(ACTION_SMS_SENT)
                .setPackage(ctx.packageName)
                .putExtra("number", num)
                .putExtra("subId", subId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return try {
            val parts = sm.divideMessage(body)
            if (parts.size > 1) {
                sm.sendMultipartTextMessage(num, null, parts, arrayListOf(sent), null)
            } else {
                sm.sendTextMessage(num, null, body, sent, null)
            }
            AppLog.i(TAG, "sendSms $num sub=$subId parts=${parts.size} len=${body.length}")
            "ok:sms=queued"
        } catch (e: Throwable) {
            AppLog.w(TAG, "sendSms failed", e)
            "error:sms-failed"
        }
    }

    // ---------------- 探针 ----------------

    /** 一次性把双卡映射的全部线索打进日志，真机上跑一遍就能确定哪一级匹配在生效 */
    fun probe(ctx: Context): String {
        val sb = StringBuilder()
        sb.append("perm call=").append(canCall(ctx))
            .append(" sms=").append(canSms(ctx))
            .append(" contacts=").append(canContacts(ctx))
            .append(" phoneState=").append(has(ctx, Manifest.permission.READ_PHONE_STATE))
        sb.append("\n-- sims --")
        sims(ctx).forEach { s ->
            sb.append("\nsub=").append(s.subId)
                .append(" slot=").append(s.slot)
                .append(" label=").append(s.label)
                .append(" carrier=").append(s.carrier)
                .append(" def=").append(s.isDefault)
                .append(" iccid=").append(iccidOf(ctx, s.subId).take(6))
        }
        sb.append("\n-- accounts --")
        handles(ctx).forEach { h ->
            sb.append("\nid=").append(h.id)
                .append(" comp=").append(h.componentName.flattenToShortString())
                .append(" label=").append(accountLabel(ctx, h))
                .append(" reflectSub=").append(accountSubId(ctx, h))
        }
        sb.append("\n-- resolve --")
        sims(ctx).forEach { s ->
            val (h, how) = resolve(ctx, s.subId)
            sb.append("\nsub=").append(s.subId).append(" -> ").append(how)
                .append(" (").append(h?.id ?: "default").append(")")
        }
        val text = sb.toString()
        AppLog.i(TAG, "probe\n$text")
        return text
    }
}
