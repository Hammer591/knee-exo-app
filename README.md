# KneeEXO Android

KneeEXO 膝关节外骨骼的 Android 台架调试工作台。支持 BLE 扫描、单设备连接与切换、大腿/腰部/电机/助力遥测、两组只读配置及系统诊断。不开启电机输出、不启动标定、不写参数；唯一的 GATT 写入是通知订阅所需的 CCCD。

## 项目结构

| 路径 | 内容 |
|---|---|
| [`android/`](android/) | 可直接用 Android Studio 打开的 Kotlin / Jetpack Compose 工程（含 Gradle Wrapper） |
| [`android/app/src/main/`](android/app/src/main/) | BLE 会话、ECP-V1 解码、页面、离线演示和必要资源 |
| [`android/app/src/test/`](android/app/src/test/) | 协议测试向量，以及解析、过期、分片、会话切换与演示单元测试 |
| [`docs/validation.md`](docs/validation.md) | 首版验证结果与待实机台架验收步骤 |

## 从源码构建

支持 Android 7.0（API 24）及以上。安装 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0，Android Studio 打开 `android/`。也可使用命令行（Windows 使用 `gradlew.bat`）：

```sh
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

调试 APK 生成于 `android/app/build/outputs/apk/debug/app-debug.apk`。完整构建说明、连接和离线演示步骤见 [`android/README.md`](android/README.md)。

真实 BLE 台架联调仍待实机验证；验收时必须固定外骨骼，并保持电机驱动断电或硬件输出禁能。固件、完整交接包、采集原始数据、截图和构建产物不纳入本源码仓库。
