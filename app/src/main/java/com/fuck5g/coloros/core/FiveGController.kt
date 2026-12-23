package com.fuck5g.coloros.core

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.telephony.SubscriptionManager
import com.fuck5g.coloros.xposed.PhoneHook
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Controls 5G (NR) state for the active default data SIM.
 *
 * Strategy:
 * 1. Prefer the LSPosed com.android.phone ordered-broadcast bridge (instant, no su spawn).
 * 2. Fall back to root shell (`su -c`) using `cmd phone` and ColorOS settings if needed.
 */
object FiveGController {

    private const val BITMASK_NR = 1L shl 19
    // Matches ColorOS 16 full radio capability mask (916479 = 0b11011111101111111111)
    private const val DEFAULT_BASE_MASK = 916479L

    data class FiveGState(
        val success: Boolean,
        val enabled: Boolean,
        val subId: Int,
        val viaXposed: Boolean,
        val error: String? = null
    )

    private val callbackThread by lazy {
        HandlerThread("Fuck5G-Bridge").apply { start() }
    }
    private val callbackHandler by lazy { Handler(callbackThread.looper) }

    fun getDefaultDataSubId(): Int {
        return SubscriptionManager.getDefaultDataSubscriptionId()
    }

    fun query5GState(context: Context): FiveGState {
        val subId = getDefaultDataSubId()
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            return FiveGState(
                success = false,
                enabled = false,
                subId = subId,
                viaXposed = false,
                error = "未检测到有效的数据卡 (SIM)"
            )
        }

        // 1. Try LSPosed PhoneHook bridge
        val xposedResult = sendPhoneBridgeBroadcast(
            context = context,
            action = PhoneHook.ACTION_QUERY_5G,
            subId = subId,
            enable5G = null
        )
        if (xposedResult != null && xposedResult.getBoolean(PhoneHook.EXTRA_RESULT_OK, false)) {
            return FiveGState(
                success = true,
                enabled = xposedResult.getBoolean(PhoneHook.EXTRA_RESULT_ENABLED, true),
                subId = subId,
                viaXposed = true
            )
        }

        // 2. Fallback to root shell
        val rootMask = queryMaskViaRoot(subId)
        if (rootMask != null) {
            return FiveGState(
                success = true,
                enabled = (rootMask and BITMASK_NR) != 0L,
                subId = subId,
                viaXposed = false
            )
        }

        return FiveGState(
            success = false,
            enabled = false,
            subId = subId,
            viaXposed = false,
            error = "需要激活 LSPosed (电话服务作用域) 或授予 Root 权限"
        )
    }

    fun set5GEnabled(context: Context, enable: Boolean): FiveGState {
        val subId = getDefaultDataSubId()
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            return FiveGState(
                success = false,
                enabled = false,
                subId = subId,
                viaXposed = false,
                error = "未检测到有效的数据卡 (SIM)"
            )
        }

        // 1. Try LSPosed PhoneHook bridge
        val xposedResult = sendPhoneBridgeBroadcast(
            context = context,
            action = PhoneHook.ACTION_SET_5G,
            subId = subId,
            enable5G = enable
        )
        if (xposedResult != null && xposedResult.getBoolean(PhoneHook.EXTRA_RESULT_OK, false)) {
            return FiveGState(
                success = true,
                enabled = enable,
                subId = subId,
                viaXposed = true
            )
        }

        // 2. Fallback to root shell
        val rootOk = set5GViaRoot(subId, enable)
        return if (rootOk) {
            FiveGState(
                success = true,
                enabled = enable,
                subId = subId,
                viaXposed = false
            )
        } else {
            FiveGState(
                success = false,
                enabled = !enable,
                subId = subId,
                viaXposed = false,
                error = "切换失败：请检查 LSPosed 电话服务作用域或 Root 权限"
            )
        }
    }

    fun hasRootAccess(): Boolean {
        return runCatching {
            val process = ProcessBuilder("su", "-c", "id").start()
            val finished = process.waitFor(2, TimeUnit.SECONDS)
            finished && process.exitValue() == 0
        }.getOrDefault(false)
    }

    data class SafeModeState(
        val active: Boolean,
        val reason: String? = null
    )

    fun restartSystemUI(): Boolean {
        return execSu("killall com.android.systemui || pkill -f com.android.systemui") != null
    }

    fun execRootCommand(command: String): Boolean {
        return execSu(command) != null
    }

    fun querySafeMode(): SafeModeState {
        val paths = listOf(
            "/data/user_de/0/com.android.systemui/${com.fuck5g.coloros.xposed.SystemUIHook.GUARD_FILE_NAME}",
            "/data/data/com.android.systemui/${com.fuck5g.coloros.xposed.SystemUIHook.GUARD_FILE_NAME}"
        )
        for (path in paths) {
            val content = execSu("cat '$path' 2>/dev/null") ?: continue
            if (content.contains("safe_mode=true")) {
                val reason = content.lines()
                    .firstOrNull { it.startsWith("last_error=") }
                    ?.substringAfter("last_error=")
                return SafeModeState(active = true, reason = reason)
            }
        }
        return SafeModeState(active = false)
    }

    fun clearSafeMode(): Boolean {
        val file = com.fuck5g.coloros.xposed.SystemUIHook.GUARD_FILE_NAME
        val cmd = "rm -f '/data/user_de/0/com.android.systemui/$file' '/data/data/com.android.systemui/$file'"
        return execSu(cmd) != null
    }

    private fun sendPhoneBridgeBroadcast(
        context: Context,
        action: String,
        subId: Int,
        enable5G: Boolean?
    ): Bundle? {
        val latch = CountDownLatch(1)
        var resultBundle: Bundle? = null

        val intent = Intent(action).apply {
            setPackage("com.android.phone")
            putExtra(PhoneHook.EXTRA_SUB_ID, subId)
            if (enable5G != null) {
                putExtra(PhoneHook.EXTRA_ENABLE_5G, enable5G)
            }
        }

        val resultReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                resultBundle = getResultExtras(false)
                latch.countDown()
            }
        }

        return runCatching {
            context.sendOrderedBroadcast(
                intent,
                null,
                resultReceiver,
                callbackHandler,
                Activity.RESULT_OK,
                null,
                null
            )
            latch.await(1200, TimeUnit.MILLISECONDS)
            resultBundle
        }.getOrNull()
    }

    private fun getSlotIndex(subId: Int): Int {
        val slot = SubscriptionManager.getSlotIndex(subId)
        return if (slot >= 0) slot else 0
    }

    private fun queryMaskViaRoot(subId: Int): Long? {
        val slotIndex = getSlotIndex(subId)
        val output = execSu("cmd phone get-allowed-network-types-for-users -s $slotIndex")
            ?: return null

        if (output.contains("No valid subscription", ignoreCase = true)) {
            return null
        }

        // ColorOS 16 outputs pipe-separated names: "GPRS|EDGE|...|LTE_CA|NR"
        if (output.contains("|")) {
            val tokens = output.split("|").map { it.trim().uppercase() }
            val hasNr = tokens.contains("NR")
            return if (hasNr) DEFAULT_BASE_MASK else (DEFAULT_BASE_MASK and BITMASK_NR.inv())
        }

        // Fallback if a ROM outputs hex/decimal mask
        val hexMatch = Regex("0x([0-9a-fA-F]+)").find(output)
        if (hexMatch != null) {
            return hexMatch.groupValues[1].toLongOrNull(16)
        }
        val decMatch = Regex("\\b(\\d{4,})\\b").find(output)
        if (decMatch != null) {
            return decMatch.groupValues[1].toLongOrNull()
        }
        return null
    }

    private fun set5GViaRoot(subId: Int, enable: Boolean): Boolean {
        val slotIndex = getSlotIndex(subId)
        val currentMask = queryMaskViaRoot(subId) ?: DEFAULT_BASE_MASK
        val newMask = if (enable) {
            currentMask or BITMASK_NR
        } else {
            currentMask and BITMASK_NR.inv()
        }
        val binaryMask = java.lang.Long.toBinaryString(newMask)
        val oplusFlag = if (enable) "1" else "0"

        val cmd = "cmd phone set-allowed-network-types-for-users -s $slotIndex $binaryMask && " +
            "settings put global 5g_mode_on $oplusFlag"
        return execSu(cmd) != null
    }

    private fun execSu(command: String): String? {
        return runCatching {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return null
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            if (process.exitValue() == 0) output else null
        }.getOrNull()
    }
}
