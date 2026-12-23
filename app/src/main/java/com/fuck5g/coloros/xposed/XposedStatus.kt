package com.fuck5g.coloros.xposed

import androidx.annotation.Keep

@Keep
object XposedStatus {
    @JvmStatic
    fun isModuleActive(): Boolean = false
}
