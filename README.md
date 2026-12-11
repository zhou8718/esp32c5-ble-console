# ESP32-C5 BLE 控制台

面向 **ESP32-C5** 的双频 Wi-Fi 安全测试固件 + Android 控制端。固件通过 **BLE** 暴露完整的命令行协议，手机 App 负责扫描、目标管理、攻击控制、诊断与日志；不依赖 Wi-Fi 热点或网页。

> ⚠️ **仅限授权测试**：本项目的主动攻击功能（deauth / Beacon 泛洪 / 热点）会中断或干扰无线网络。请仅在你拥有或已获得明确书面授权的网络与设备上使用。未经授权使用可能违反当地法律法规，后果由使用者自行承担。

## 组成

| 目录 | 内容 |
| --- | --- |
| `firmware/` | ESP-IDF 固件（ESP32-C5，4MB flash） |
| `android/legacy/` | 早期 Java View 版 App（v5.0，可直接用 SDK 工具链构建） |
| `android/glass/` | Kotlin + Jetpack Compose 版 App（Liquid Glass 界面，使用 [Backdrop](https://github.com/Kyant0/AndroidLiquidGlass)） |
| `docs/` | 界面设计稿 |

## 固件功能

- 2.4G / 5G 扫描，AP 列表流式上报
- 客户端发现（全信道 / 指定信道），从 beacon 学习 BSSID→SSID
- 目标客户端、BSSID 列表（带 SSID、信道），NVS 持久化
- 攻击模式：Deauth（reason 1/2/3/7 轮换 + disassoc）、EAPOL-Logoff
- 发送策略：广播、定向、定向+广播同发、对全部已发现客户端定向
- 按信道聚合，减少跳频损耗；信道调谐回读校验
- PMF/RSN 检查（`rsn`）
- 被动 Deauth 检测（事件流上报）
- Beacon 泛洪（AP 接口，指定信道）
- 设备热点（SoftAP）
- 诊断：芯片温度、堆、运行时间、发射功率、断连守护、重启
- BLE 协议 v2：请求带 id，回复回显 id；状态 1Hz 推送

## Android（Compose 版）

- Liquid Glass 界面，真实的 `drawBackdrop` + `blur` + `lens` 效果
- 底部玻璃导航可拖动：位置弹簧跟随、按速度拉伸、高度压缩、松手惯性回弹
- 设备扫描 / 手机 Wi-Fi 扫描（校验后加入）/ 客户端发现
- 同 SSID 分组：全部加入、一键攻击（自动跳过 PMF 的 BSSID）
- AP 操作菜单：设为目标、加入、检查 PMF、复制、广播攻击
- 频段筛选、信道选择、扫描汇总
- Beacon 泛洪、热点、Deauth 检测、功率/守护、CSV 导出
- 日志筛选/复制、前台服务保活、崩溃记录
- 亮暗双主题，切换不断连

## 硬件

- ESP32-C5（双频 Wi-Fi 6 + BLE 5）
- 4MB flash（当前固件约 1.3MB，单 app 分区）
- USB Type-C（USB-Serial/JTAG 或 UART 桥）

## 构建

### 固件

需要 ESP-IDF v6.1：

```bash
cd firmware
idf.py set-target esp32c5
idf.py build
idf.py -p COMx flash monitor
```

### Compose App

需要 JDK 17、Android SDK 36：

```bash
cd android/glass
gradle :app:assembleDebug
```

依赖版本：Gradle 8.14 / AGP 8.13.0 / Kotlin 2.4.10 / Compose 1.10.3 / Backdrop 1.0.6。

### 旧版 Java App

```powershell
cd android/legacy
powershell -File build.ps1
```

## BLE 协议速览

- Service `6e400001-b5a3-f393-e0a9-e50e24dcca9e`
- RX（写）`...0002`，TX（通知）`...0003`
- 请求：`@<id> <command>\n`
- 回复：JSON，带 `"id":<id>`
- 事件：`{"ev":"st"}` 状态、`{"ev":"bs"/"b"}` BSSID、`{"ev":"ap"}` 扫描流、`{"ev":"sta"}` 客户端流、`{"ev":"deauth"}` 检测、`{"ev":"warn"}` 告警

常用命令：`scan [full]`、`stations [ch]`、`target <mac>`、`bssid <mac> [ch] [ssid]`、`mode deauth|eapol`、`bcast/mix/allsta on|off`、`start [sec]`、`stop`、`rsn <mac> <ch>`、`beacon start <ch> auto <n>`、`ap on|off`、`detect on|off`、`txp <0-80>`、`guard on|off`。

## 致谢

- 固件基于 [14790897/esp32c5-deauth](https://github.com/14790897/esp32c5-deauth)（MIT）修改与扩展
- Liquid Glass 效果使用 [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（Apache-2.0）

## License

MIT，见 [LICENSE](LICENSE)。
