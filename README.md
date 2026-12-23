# PocketApp-android

**PocketAI (ESP32-S3) 的 Android 手机端协同大脑**。

将云端 API 与网络、STT 语音识别、TTS 语音合成、持久化多轮对话记忆以及原生 Android 手机控制工具调用全部迁移至手机端；当 ESP32-S3 连上手机热点或同一局域网 Wi-Fi 时自动发现并无缝接管，断开时 ESP32 自动回退独立模式。

## 核心能力
- **零配置自动发现与无缝衔接（PocketLink v1）**：同时监听 ESP32 的 UDP 信标（`:8766`，直达手机热点网关 IP）与 mDNS（`_pocketai._tcp`），自动建立 WebSocket（`:8765/ws`）流式语音通道，支持语音打断（Barge-in）与前台服务后台保活。
- **多云端 AI 通道 + 本地保底**：
  - **STT**：火山引擎豆包语音 Flash ASR / Groq Whisper / OpenAI Whisper。
  - **LLM（原生 Function Calling 多轮工具循环）**：火山方舟 Ark / Google Gemini / OpenAI 兼容接口。
  - **TTS（输出 16 kHz PCM 流回 ESP32 扬声器并同步字幕）**：火山引擎 TTS V3 & V1 / Gemini TTS / OpenAI TTS / Android 系统离线 TTS 自动兜底。
- **持久化对话记忆**：自动保存在本地 `pocket_memory.json`，支持在 App 内查看完整对话与工具调用记录并一键清空。
- **原生 Android 手机控制（无需 ADB / 无需 Root）**：
  - 内置 `PocketAccessibilityService` 无障碍服务，提供 11 个 AI 工具：`open_app`、`get_screen_elements`、`click_element`、`click_xy`、`swipe_screen`、`input_text`、`press_navigation`、`open_url`、`dial_phone`、`set_volume`、`set_alarm`。

## 快速开始
1. 使用 **Android Studio**（JDK 17+）打开本项目并构建安装到 Android 8.0+ 手机。
2. 打开 **PocketApp → 设置**，填写你的火山引擎 / Gemini / Groq / OpenAI 密钥（只配任意一家即可使用；TTS 未配云端会自动用手机系统 TTS）。
3. 打开 **PocketApp → 手机控制**，一键跳转系统无障碍设置，启用 **「PocketAI 手机控制服务」**。
4. 开启手机个人热点（或与 ESP32 连入同一 2.4 GHz Wi-Fi），给刷入最新 `dev` 固件的 [PocketAI](https://github.com/henryzcode/PocketAI) 通电——几秒内顶部状态灯变绿，小智屏幕显示「手机已连」，直接语音对话或让小智操作手机即可。

## 协议文档
详见 [docs/POCKETLINK_PROTOCOL.md](docs/POCKETLINK_PROTOCOL.md)。
