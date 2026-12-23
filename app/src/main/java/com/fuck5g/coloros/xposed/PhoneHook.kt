package com.fuck5g.coloros.xposed

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Hooks com.android.phone so our module can toggle 5G instantaneously via TelephonyManager
 * with PHONE_UID privileges (no su shell spawn required per tap).
 */
object PhoneHook {

    const val ACTION_QUERY_5G = "com.fuck5g.coloros.ACTION_QUERY_5G"
    const val ACTION_SET_5G = "com.fuck5g.coloros.ACTION_SET_5G"
    const val EXTRA_SUB_ID = "sub_id"
    const val EXTRA_ENABLE_5G = "enable_5g"
    const val EXTRA_RESULT_ENABLED = "result_enabled"
    const val EXTRA_RESULT_OK = "result_ok"
    const val EXTRA_RESULT_MASK = "result_mask"

    private const val REASON_USER = 0
    private const val BITMASK_NR = 1L shl 19 // TelephonyManager.NETWORK_TYPE_BITMASK_NR

    @Volatile
    private var receiverRegistered = false

    fun hook(lpparam: XC_LoadPackage.LoadPackageParam) {
        XposedBridge.log("${MainHook.TAG}: hooking com.android.phone")
        runCatching {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Context ?: return
                        if (app.packageName == "com.android.phone") {
                            registerReceiverOnce(app)
                        }
                    }
                }
            )
        }.onFailure {
            XposedBridge.log("${MainHook.TAG}: failed to hook Application.onCreate in phone: ${it.message}")
        }
    }

    private fun registerReceiverOnce(context: Context) {
        if (receiverRegistered) return
        synchronized(this) {
            if (receiverRegistered) return
            val filter = IntentFilter().apply {
                addAction(ACTION_QUERY_5G)
                addAction(ACTION_SET_5G)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val subId = intent.getIntExtra(
                        EXTRA_SUB_ID,
                        SubscriptionManager.getDefaultDataSubscriptionId()
                    )
                    if (!SubscriptionManager.isValidSubscriptionId(subId)) {
                        setResultExtras(Bundle().apply { putBoolean(EXTRA_RESULT_OK, false) })
                        return
                    }

                    val tm = ctx.getSystemService(TelephonyManager::class.java)
                        ?.createForSubscriptionId(subId)
                    if (tm == null) {
                        setResultExtras(Bundle().apply { putBoolean(EXTRA_RESULT_OK, false) })
                        return
                    }

                    when (intent.action) {
                        ACTION_QUERY_5G -> {
                            val mask = getAllowedNetworkTypes(tm)
                            val enabled = mask != -1L && (mask and BITMASK_NR) != 0L
                            setResultExtras(Bundle().apply {
                                putBoolean(EXTRA_RESULT_OK, mask != -1L)
                                putBoolean(EXTRA_RESULT_ENABLED, enabled)
                                putLong(EXTRA_RESULT_MASK, mask)
                            })
                        }

                        ACTION_SET_5G -> {
                            val enable = intent.getBooleanExtra(EXTRA_ENABLE_5G, true)
                            val currentMask = getAllowedNetworkTypes(tm)
                            val baseMask = if (currentMask > 0L) currentMask else DEFAULT_BASE_MASK
                            val newMask = if (enable) {
                                baseMask or BITMASK_NR
                            } else {
                                baseMask and BITMASK_NR.inv()
                            }
                            val ok = setAllowedNetworkTypes(tm, newMask)
                            setResultExtras(Bundle().apply {
                                putBoolean(EXTRA_RESULT_OK, ok)
                                putBoolean(EXTRA_RESULT_ENABLED, enable)
                                putLong(EXTRA_RESULT_MASK, newMask)
                            })
                        }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            receiverRegistered = true
            XposedBridge.log("${MainHook.TAG}: registered 5G bridge receiver in com.android.phone")
        }
    }

    private fun getAllowedNetworkTypes(tm: TelephonyManager): Long {
        return runCatching {
            val method = TelephonyManager::class.java.getMethod(
                "getAllowedNetworkTypesForReason",
                Int::class.javaPrimitiveType
            )
            method.invoke(tm, REASON_USER) as Long
        }.getOrElse {
            XposedBridge.log("${MainHook.TAG}: getAllowedNetworkTypesForReason error: ${it.message}")
            -1L
        }
    }

    private fun setAllowedNetworkTypes(tm: TelephonyManager, mask: Long): Boolean {
        return runCatching {
            val method = TelephonyManager::class.java.getMethod(
                "setAllowedNetworkTypesForReason",
                Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType
            )
            method.invoke(tm, REASON_USER, mask)
            true
        }.getOrElse {
            XposedBridge.log("${MainHook.TAG}: setAllowedNetworkTypesForReason error: ${it.message}")
            false
        }
    }

    // Fallback mask covering GSM/WCDMA/LTE/NR if current mask cannot be read
    private const val DEFAULT_BASE_MASK =
        (1L shl 0) or // GPRS
        (1L shl 1) or // EDGE
        (1L shl 2) or // UMTS
        (1L shl 7) or // HSDPA
        (1L shl 8) or // HSUPA
        (1L shl 9) or // HSPA
        (1L shl 12) or // LTE
        (1L shl 14) or // HSPAP
        (1L shl 18) or // LTE_CA
        (1L shl 19)   // NR
}
