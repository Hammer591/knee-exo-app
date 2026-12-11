# KneeEXO Android 1.2 · 台架版

KneeEXO 膝关节外骨骼的 Android 台架调试工作台。包名 `com.kneeexo.app`，版本 `1.2`（versionCode `3`），支持 Android 7.0（API 24）及以上。

- 支持 BLE 扫描、单设备连接与切换、实时遥测、VBUS、配置读取和不访问 BLE 的离线演示。
- 配套台架固件支持 Idle／助力模式请求，以 STM32 确认的实际模式为准。手机助力会话失联后由设备请求 Idle，重连不会自动恢复助力。
- 支持在新鲜、无保护告警的确认 Idle 下编辑上升窗口的起止相位。按配置 revision 提交，收到 ACK 后回读两组核实。下降和其他未开放字段保持只读；旧固件保持兼容只读。

**仅供无人穿戴、机械固定、驱动断电或硬件输出禁能的台架。** 真实 BLE、STM32 握手和物理输出尚未联调验收；不要将此版本用于穿戴或生产。

## 从源码构建

安装 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0，用 Android Studio 打开 `android/`，或运行：

```sh
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Windows 使用 `gradlew.bat`。APK 生成于 `android/app/build/outputs/apk/debug/app-debug.apk`。升级时必须使用与旧版相同的签名；签名不一致时需先备份所需数据，再卸载旧 APK。

## 文档

- [构建、安装、连接与离线演示](android/README.md)
- [V2 BLE 台架协议](docs/ble-runtime-control.md)
- [V2 构建和测试结果](docs/validation-v2.md) · [待实机验收清单](docs/bench-checklist.md)
- [V1 历史验证记录](docs/validation.md)

本仓库仅包含 Android 源码、所需资源与文档。固件、发布镜像、完整交接包、采集原始数据与构建产物独立交付。
