# ESP32-C5 BLE 控制台

面向 **ESP32-C5** 的双频 Wi-Fi 安全测试固件 + Android 控制端。固件通过 **BLE** 暴露完整的命令行协议，手机 App 负责扫描、目标管理、攻击控制、诊断与日志；不依赖 Wi-Fi 热点或网页。

> ⚠️ **仅限授权测试**：本项目的主动攻击功能（deauth / Beacon 泛洪 / 热点）会中断或干扰无线网络。请仅在你拥有或已获得明确书面授权的网络与设备上使用。未经授权使用可能违反当地法律法规，后果由使用者自行承担。

## 目录

| 目录 | 内容 |
| --- | --- |
| `firmware/` | ESP-IDF 固件（ESP32-C5，4MB flash） |
| `android/legacy/` | Android 控制端（Java View，含已构建 APK） |
| `docs/` | 界面设计稿、硬件照片 |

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

## Android App

- 设备扫描 / 手机 Wi-Fi 扫描（设备校验后加入）/ 客户端发现
- 同 SSID 分组：全部加入、一键攻击（自动跳过 PMF 的 BSSID）
- AP 操作菜单：设为目标、加入、检查 PMF、复制、广播攻击
- 频段筛选、信道选择、扫描汇总与进度
- Beacon 泛洪、热点、Deauth 检测、功率/守护
- CSV 导出、日志筛选/复制、前台服务保活、崩溃记录
- 亮暗双主题、底部导航、风险提示

### 已构建 APK

- 文件：`android/legacy/c5-console.apk`
- 版本：5.0（versionCode 25），minSdk 26 / targetSdk 36
- 签名：Android Debug（仅供测试安装）
- SHA-256：`7C128327D1915F53DEF89AB5844164E72EE2223FB55F679D216FC658C2D15EBA`

## 硬件

本项目在 **NiceMCU ESP32-C5 开发板**上验证（见下图）。

![NiceMCU ESP32-C5 开发板](docs/hardware/niceMcu-esp32c5.jpg)

| 项目 | 说明 |
| --- | --- |
| 模组 | ESP32-C5（丝印 `HF4` / `U0WDQ3X2`），双频 Wi-Fi 6（2.4 / 5 GHz）+ BLE 5 |
| Flash | 4 MB（esptool 识别为 4MB，固件按 4MB 单 app 分区构建） |
| 供电 / 下载 | USB-C（ESP32-C5 内置 USB-Serial/JTAG） |
| 按键 | 板载 BOOT / RST 两个轻触按键 |
| 天线 | IPEX（U.FL）外置天线座，可接 2.4/5G 天线 |
| 扩展 | 两侧排针/半孔引出 GPIO，丝印含 IO、RST、3V3、5V |

说明：

- 该板没有板载 RGB / WS2812 灯，因此固件不包含灯效控制。
- 开发板通常还有一颗硬连 3.3V 的电源指示灯，插电常亮，软件不可控。
- 天线接口为 IPEX，实际测试时请接好对应频段天线，否则 5G 距离会明显变差。
- 板子丝印与元件布局以实际批次为准，上图为本项目使用的实物。

## 构建

### 固件

需要 ESP-IDF v6.1：

```bash
cd firmware
idf.py set-target esp32c5
idf.py build
idf.py -p COMx flash monitor
```

### Android App

需要 JDK 17、Android SDK 36（build-tools 36.1.0）：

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

## License

MIT，见 [LICENSE](LICENSE)。
