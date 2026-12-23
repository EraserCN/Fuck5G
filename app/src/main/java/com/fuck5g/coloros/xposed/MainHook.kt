package com.fuck5g.coloros.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class MainHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            "com.fuck5g.coloros" -> hookSelf(lpparam)
            "com.android.systemui" -> SystemUIHook.hook(lpparam)
            "com.android.phone" -> PhoneHook.hook(lpparam)
        }
    }

    private fun hookSelf(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                XposedStatus::class.java.name,
                lpparam.classLoader,
                "isModuleActive",
                XC_MethodReplacement.returnConstant(true)
            )
        }.onFailure {
            XposedBridge.log("$TAG: failed to hook self: ${it.message}")
        }
    }

    companion object {
        const val TAG = "Fuck5G"
    }
}
