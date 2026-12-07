# KneeEXO Android · 台架工作台

KneeEXO 膝关节外骨骼的首版 Android 只读客户端。实机模式面向 M2AB ECP-V1 固件，也可使用 M2C Bench 的兼容只读特征。App 不向设备写入参数、不启动标定、不控制电机；唯一的 GATT 写入是通知订阅所需的 CCCD。真实台架测试须保持驱动断电或硬件输出禁能。

## 安装与打开

- 调试 APK：构建后使用 `app/build/outputs/apk/debug/app-debug.apk`。支持 **Android 7.0（API 24）及以上**。在 Android 手机打开 APK 并按系统提示允许该来源安装，或用 ADB：
  ```sh
  adb install -r app/build/outputs/apk/debug/app-debug.apk
  adb shell am start -n com.kneeexo.app/.MainActivity
  ```
- **实机**：首页「扫描 / 切换设备」或底部「设备」 → 扫描并选择设备。Android 12+ 授予附近设备权限；Android 7–11 扫描需要精准位置权限及系统定位开关。App 不采集位置。若 M2C Bench 出现配对提示，按系统流程输入固件 Monitor 上显示的当次配对码。
- **无硬件**：首页进入「运行与标定」，打开「演示模式」。可分别查看模拟遥测、两组配置、故障、过期、连接恢复和 A/B 切换；所有页面顶部持续标注「演示模式」。退出演示不会自动扫描或连接实机。
- 「配置」仅显示同时读回且与活动 revision 一致的两组值。历史或过期的计数与实时值分开显示。若连接上了但无新鲜遥测，先检查 ESP32 与 STM32 链路，而不是反复配对。

## 可复现构建

Android Studio 打开本目录；Gradle JDK 选择 **JDK 17**。SDK Manager 安装 **Android SDK Platform 35** 及 **Build Tools 35.0.0**。Gradle Wrapper 为 8.9，Android Gradle Plugin 为 8.7.3，Kotlin 为 2.0.21。首次构建需要访问 Google Maven、Maven Central 和 Gradle 分发地址。`ANDROID_HOME` 需指向 SDK（或由 Android Studio 创建本机 `local.properties`）。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Windows：`gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`。构建输出为 `app/build/outputs/apk/debug/app-debug.apk`。这是调试签名，不用于应用商店发布；不同机器上的 debug keystore 不同，同包名且签名不一致时需卸载旧测试 APK 再装。

## 代码与数据约定

| 目录/文件 | 职责 |
|---|---|
| `app/src/main/java/com/kneeexo/app/ble/` | M1 扫描过滤、单活动 GATT、切换中断与会话隔离、串行发现/读取/订阅、有限自动重连 |
| `…/core/` | ECP-V1 解码、按特征重组、掩码与有限值校验、本地单调时钟新鲜度、原子配置配对 |
| `…/ui/` | Compose 首页、设备、实时遥测、配置、诊断及标定展示；内置两张交接包照片 |
| `…/DemoConsole.kt` | 独立离线演示源，不引用 Bluetooth，也不依赖真实设备 |
| `app/src/test/` | 协议测例、交接向量/nRF Connect 证据、会话切换与演示场景测试 |

- 接受 M1 广播，连接后通过 ECP 服务确认兼容性；只识别已确定的基础特征。M2AB、M2C Bench 无应用层整机 ID，扫描地址只用于当前 App 会话内选择、重连，不跨重启持久化。未来整机 ID、昵称和扩展状态特征待与固件负责人约定。
- 真实设备的 BLE 连接、遥测是否有效、整机运行与标定能力独立展示。旧设备不根据 `assist_enabled` 猜测整机状态，更不会把模拟状态套到实机上。
- 大 MTU（≥103）订阅五组；较小 MTU 只订阅 System Status 与当前遥测分组，切页时先取消旧分组。处理链路静默的应用层窗口为快速流 1.2 s、System 2.5 s；固件状态明确报告过期时无需等待上述超时。不同特征独立收包，不把不同序号的数据当作一个同步采样。
- 前台扫描最长 12 秒，离开本页 App 到后台停止扫描并暂停自动重连，不启动后台服务。前台意外断连最多自动重连三次（退避 1 / 2.5 / 5 秒）；也可手动重连。切机时清空之前的特征快照、分片、配置和待执行操作，忽略旧会话回调。
- App 不需要互联网权限，不上传数据，也不做 100 Hz 录制；全量录制继续使用交接包提供的 ESP32 USB 工具。

验收范围及上台架前检查见 [验收记录](../docs/validation.md)。协议与台架基线在交接包的 `Code/ECP_V1_Protocol.md`、`Code/Android_App_Development_Guide.md` 和 `Code/M2AB_Test_Report.md`；本工程未修改固件或冻结算法。
