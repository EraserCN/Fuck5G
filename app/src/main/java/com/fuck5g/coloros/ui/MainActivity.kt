package com.fuck5g.coloros.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.fuck5g.coloros.R
import com.fuck5g.coloros.core.FiveGController
import com.fuck5g.coloros.metro.MetroAuto5GManager
import com.fuck5g.coloros.tile.FiveGTileService
import com.fuck5g.coloros.xposed.XposedStatus
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var tvXposedStatus: TextView
    private lateinit var tvRootStatus: TextView
    private lateinit var tvFiveGStatus: TextView
    private lateinit var tvSafeModeStatus: TextView
    private lateinit var tvMetroStatus: TextView
    private lateinit var btnToggle5G: MaterialButton
    private lateinit var btnAddTile: MaterialButton
    private lateinit var btnRestartSystemUI: MaterialButton
    private lateinit var btnExitSafeMode: MaterialButton
    private lateinit var switchMetroAuto5G: MaterialSwitch
    private lateinit var btnSimEnterMetro: MaterialButton
    private lateinit var btnSimExitMetro: MaterialButton

    private var lastKnown5GEnabled: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvXposedStatus = findViewById(R.id.tvXposedStatus)
        tvRootStatus = findViewById(R.id.tvRootStatus)
        tvFiveGStatus = findViewById(R.id.tvFiveGStatus)
        tvSafeModeStatus = findViewById(R.id.tvSafeModeStatus)
        tvMetroStatus = findViewById(R.id.tvMetroStatus)
        btnToggle5G = findViewById(R.id.btnToggle5G)
        btnAddTile = findViewById(R.id.btnAddTile)
        btnRestartSystemUI = findViewById(R.id.btnRestartSystemUI)
        btnExitSafeMode = findViewById(R.id.btnExitSafeMode)
        switchMetroAuto5G = findViewById(R.id.switchMetroAuto5G)
        btnSimEnterMetro = findViewById(R.id.btnSimEnterMetro)
        btnSimExitMetro = findViewById(R.id.btnSimExitMetro)

        btnToggle5G.setOnClickListener { toggle5G() }
        btnAddTile.setOnClickListener { requestAddTile() }
        btnRestartSystemUI.setOnClickListener { restartSystemUI() }
        btnExitSafeMode.setOnClickListener { exitSafeMode() }

        switchMetroAuto5G.setOnCheckedChangeListener { _, isChecked ->
            onMetroSwitchChanged(isChecked)
        }
        btnSimEnterMetro.setOnClickListener {
            MetroAuto5GManager.simulateEnterMetro(this) { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        }
        btnSimExitMetro.setOnClickListener {
            MetroAuto5GManager.simulateExitMetro(this) { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshStatus() {
        val xposedActive = XposedStatus.isModuleActive()
        tvXposedStatus.text = if (xposedActive) {
            "LSPosed 模块状态：已激活"
        } else {
            "LSPosed 模块状态：未激活（仍可使用 Root 磁贴模式）"
        }

        executor.execute {
            val hasRoot = FiveGController.hasRootAccess()
            val state = FiveGController.query5GState(this)
            val safeMode = if (hasRoot) FiveGController.querySafeMode() else FiveGController.SafeModeState(false)
            runOnUiThread {
                val active = XposedStatus.isModuleActive() || state.viaXposed
                tvXposedStatus.text = if (active) {
                    "LSPosed 模块状态：已激活（静态作用域）"
                } else {
                    "LSPosed 模块状态：未激活（仍可使用 Root 磁贴模式）"
                }

                tvRootStatus.text = if (hasRoot) {
                    "Root (su) 权限：已授权"
                } else {
                    "Root (su) 权限：未授权"
                }

                if (state.success) {
                    lastKnown5GEnabled = state.enabled
                    val channel = if (state.viaXposed) "LSPosed 电话服务" else "Root Shell"
                    tvFiveGStatus.text = "当前 5G 状态：${if (state.enabled) "已开启 (5G)" else "已关闭 (仅4G)"}  [subId=${state.subId}, $channel]"
                } else {
                    tvFiveGStatus.text = "当前 5G 状态：无法读取（${state.error ?: "未知错误"}）"
                }

                if (safeMode.active) {
                    tvSafeModeStatus.text = "安全模式：已触发（已取消 SystemUI Hook，原因：${safeMode.reason ?: "重复闪退"}）"
                    btnExitSafeMode.visibility = View.VISIBLE
                } else {
                    tvSafeModeStatus.text = "安全模式：正常（防闪退保护运行中）"
                    btnExitSafeMode.visibility = View.GONE
                }

                updateMetroUiState()
            }
        }
    }

    private fun updateMetroUiState() {
        val enabled = MetroAuto5GManager.isEnabled(this)
        val listenerGranted = MetroAuto5GManager.isNotificationListenerEnabled(this)
        val inMetro = MetroAuto5GManager.isInMetro(this)
        val lastEvent = MetroAuto5GManager.getLastEvent(this)

        switchMetroAuto5G.setOnCheckedChangeListener(null)
        switchMetroAuto5G.isChecked = enabled
        switchMetroAuto5G.setOnCheckedChangeListener { _, isChecked ->
            onMetroSwitchChanged(isChecked)
        }

        val listenerText = if (listenerGranted) "通知/流体云监听：已授权" else "通知/流体云监听：未授权"
        val metroStateText = if (inMetro) "当前状态：地铁中" else "当前状态：常规"
        tvMetroStatus.text = "$listenerText · $metroStateText\n最近事件：$lastEvent"
    }

    private fun onMetroSwitchChanged(isChecked: Boolean) {
        MetroAuto5GManager.setEnabled(this, isChecked)
        if (!isChecked) {
            updateMetroUiState()
            return
        }
        if (MetroAuto5GManager.isNotificationListenerEnabled(this)) {
            updateMetroUiState()
            return
        }
        executor.execute {
            val granted = MetroAuto5GManager.grantNotificationListenerViaRoot(this)
            runOnUiThread {
                if (granted && MetroAuto5GManager.isNotificationListenerEnabled(this)) {
                    Toast.makeText(this, "已自动授予流体云通知监听权限", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "请在系统设置中开启「Fuck5G 流体云地铁监听」通知使用权", Toast.LENGTH_LONG).show()
                    runCatching {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                }
                updateMetroUiState()
            }
        }
    }

    private fun toggle5G() {
        btnToggle5G.isEnabled = false
        executor.execute {
            val current = FiveGController.query5GState(this)
            val target = if (current.success) !current.enabled else !lastKnown5GEnabled
            val result = FiveGController.set5GEnabled(this, target)
            if (result.success) {
                FiveGTileService.requestSync(this)
            }
            runOnUiThread {
                btnToggle5G.isEnabled = true
                if (result.success) {
                    lastKnown5GEnabled = result.enabled
                    Toast.makeText(
                        this,
                        if (result.enabled) "已开启 5G" else "已关闭 5G（切换为 4G）",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        this,
                        result.error ?: getString(R.string.tile_toggle_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
                refreshStatus()
            }
        }
    }

    private fun requestAddTile() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, "请从下拉控制中心点击「编辑」手动添加「5G 开关」", Toast.LENGTH_LONG).show()
            return
        }
        val statusBarManager = getSystemService(StatusBarManager::class.java)
        if (statusBarManager == null) {
            Toast.makeText(this, "无法获取 StatusBarManager", Toast.LENGTH_SHORT).show()
            return
        }
        statusBarManager.requestAddTileService(
            ComponentName(this, FiveGTileService::class.java),
            getString(R.string.tile_label_5g),
            Icon.createWithResource(this, R.drawable.ic_5g_tile),
            mainExecutor
        ) { resultCode ->
            val msg = when (resultCode) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已添加到下拉控制中心"
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "「5G 开关」已在控制中心中"
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "已取消添加"
                else -> "请求完成 (code=$resultCode)"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun restartSystemUI() {
        btnRestartSystemUI.isEnabled = false
        executor.execute {
            val ok = FiveGController.restartSystemUI()
            runOnUiThread {
                btnRestartSystemUI.isEnabled = true
                Toast.makeText(
                    this,
                    if (ok) "正在重启 SystemUI..." else "重启失败，请检查 Root (su) 权限",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun exitSafeMode() {
        btnExitSafeMode.isEnabled = false
        executor.execute {
            val cleared = FiveGController.clearSafeMode()
            if (cleared) {
                FiveGController.restartSystemUI()
            }
            runOnUiThread {
                btnExitSafeMode.isEnabled = true
                Toast.makeText(
                    this,
                    if (cleared) "已退出安全模式并重启 SystemUI" else "退出失败，请检查 Root 权限",
                    Toast.LENGTH_SHORT
                ).show()
                refreshStatus()
            }
        }
    }
}
