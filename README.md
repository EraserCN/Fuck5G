# Fuck5G — ColorOS 16 / 17 下拉控制中心 5G 快捷开关模块

针对 **ColorOS 16 / ColorOS 17**（OPPO / 一加 / 真我）开发的 **LSPosed 模块 + 原生快捷开关（TileService）**，用于在下拉控制中心强制显示 5G 开关，支持一键实时切换 5G / 4G（仅 LTE），无需进入设置或开发者选项。

## 实现原理

1. **SystemUI Hook (`SystemUIHook.kt`)**：
   - Hook `com.android.systemui` 中的 Oplus/AOSP 5G Tile（`FiveGTile` / `OplusFiveGTile` / `FiveGServiceTile`）强制返回 `isAvailable() == true`。
   - Hook `OplusQSTileHost` / `QSTileHost` 的 `loadTileSpecs` 与 `onTuningChanged`，在首次加载时自动将本模块的 `FiveGTileService` 注入控制中心磁贴列表。
2. **电话服务 Hook (`PhoneHook.kt`)**：
   - Hook `com.android.phone`，通过有序广播桥接直接在电话进程（`PHONE_UID`）调用 `TelephonyManager.setAllowedNetworkTypesForReason(USER, mask)` 添加或移除 `NETWORK_TYPE_BITMASK_NR`（`1L << 19`），实现毫秒级实时开关 5G，无需每次点击都拉起 `su`。
3. **内置快捷磁贴 (`FiveGTileService.kt`)**：
   - 注册标准 Android `TileService`，即使系统 OTA 改动导致原生 5G Tile 类名变化，依然可以在下拉控制中心稳定显示「5G 开关」。
   - 若未激活 LSPosed 的电话服务作用域，会自动回退到 Root (`su -c cmd phone ...`) 模式执行切换。
4. **地铁流体云自动控 5G (`FluidCloudListenerService.kt` / `MetroAuto5GManager.kt`)**：
   - 基于系统 `NotificationListenerService` 被动监听 ColorOS 17 流体云（`com.oplus.pantanal.ums` 智慧数据服务、`com.coloros.sceneservice`、`com.oplus.travelengine`、高德/百度地图融合导航等）的地铁报站通知，平时零轮询、不耗电。
   - **进地铁自动关 5G**：检测到地铁流体云胶囊出现且当前处于 5G 开启状态时，自动切至 4G 并记录由地铁模式触发，同时同步刷新控制中心磁贴。
   - **出地铁自动开 5G**：地铁胶囊消失并经过 **20 秒防抖延迟**后自动恢复 5G；若进站前 5G 本身已被用户手动关闭，出站时不会强行打开。
   - 主界面内置 **「模拟进地铁 / 模拟出地铁」** 测试按钮，未在地铁站时也可随时验证完整状态机。
5. **SystemUI 闪退保护（安全模式）**：
   - 监测到 SystemUI 60 秒内连续重启 ≥ 4 次或 90 秒内连续未捕获异常 ≥ 2 次时，自动进入安全模式并取消全部 SystemUI Hook；可在 App 主界面一键退出安全模式并恢复。

## 安装与使用

1. 编译或安装 APK（LSPosed 已配置静态作用域：`com.android.systemui`、`com.android.phone`）。
2. 打开 **LSPosed 管理器**，启用 **Fuck5G** 模块并重启手机（或使用 App 内「Root 重启 SystemUI」立即查看控制中心效果）。
3. 下拉控制中心即可看到 **5G 开关**（也可打开 App 点击「一键添加到下拉控制中心」或从控制中心「编辑」中拖入）。
4. 如需使用 **地铁模式**，在 App 内打开 **「监听流体云：进地铁自动关 5G / 出地铁自动开 5G」** 开关即可（已 Root 设备会自动授予通知监听权限）。

## 编译说明

- 使用 **Android Studio** 打开本项目根目录，Sync 后直接运行或 `Build APK(s)`。
- 或使用命令行（需本地已安装 JDK 17 与 Gradle 8.11+）：
  ```bash
  gradle assembleDebug
  ```
- 本仓库亦附带 `.github/workflows/build.yml`，推送至 GitHub 后可通过 GitHub Actions 自动构建并下载 `Fuck5G-debug-apk`。
