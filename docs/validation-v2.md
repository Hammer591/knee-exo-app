# KneeEXO Android 1.2 · 构建与验证

| 检查 | 实际结果 |
|---|---|
| `:app:assembleDebug` | 通过；生成 `com.kneeexo.app` 1.2（versionCode 3），minSdk 24，targetSdk 35；APK 经 `apksigner` 验证。 |
| `:app:testDebugUnitTest` | 29 项通过；包括旧协议/VBUS、会话隔离、模式等待/超时、参数校验、ACK 丢失及回读不一致。 |
| `:app:lintDebug` | 通过；0 错误，1 条 V1 已有的 `DataExtractionRules` 警告。 |
| 配套 ESP32 台架分支 | 独立交付的 `bench/android-v2`（`b12445d`）；ESP-IDF 5.5.6 ESP32-S3 交叉构建通过。Runtime/事务主机单测在默认、`-O2 -ffast-math`、ASan/UBSan 下通过。STM32 和原镜像保持不变。 |

Android 构建环境：Temurin 17、Gradle 8.9、AGP 8.7.3、Kotlin 2.0.21、Android SDK Platform 35 与 Build Tools 35.0.0。见 [构建入口](../android/README.md)。

未在手机或物理台架上运行。小屏显示、旧固件实机兼容、BLE MTU 边界、STM32 模式确认与失联回 Idle、真实参数 ACK/回读、VBUS、UART/CAN 电流和 USB 并行录制均按 [台架验收清单](bench-checklist.md) 待验证。旧固件全量历史回放所需的 V1.6 参考源码和校准数据未随交接包提供。
