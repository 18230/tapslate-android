# Tapslate · Android

点按悬浮球，整屏翻译，译文原位覆盖显示。Kotlin + Android 原生 View，无自建服务器。

## 使用

1. 在设置里填写大模型服务（OpenAI 兼容接口）：接口地址、API Key、模型名，选择目标语言（35 种，原文自动识别）。
2. 点 **开启悬浮翻译**：授予“显示在其他应用上层”权限，并允许屏幕录制（选择“整个屏幕”）。
3. 屏幕边缘出现悬浮球（可拖动，自动贴边）。在任意应用里点按它，对整个屏幕扫描翻译；翻译中可点“取消”或按返回键取消。
4. 译文覆盖在原位置：**按住查看原图**，松开恢复；点 **×**、再点悬浮球、按返回键或侧滑返回都会关闭。

截图和译图只在内存中，不写入存储。凭据用 Android Keystore 中的 AES-GCM 密钥加密保存，并排除在云备份之外。正式版不内置任何接口地址或密钥。

## 翻译流程（`translate/llm/`）

- `OcrEngine`：ML Kit 本地识字（中/日/韩/拉丁）。识别不了的文字（俄、泰、阿拉伯、希伯来、希腊、印地等）由 `Garble` 判定后改走像素分行（`PixelRows`），交给模型看图读取。
- `LayoutGrouper`：把换行的句子合成段落，整屏一次请求，带上下文。
- `LlmClient`：OpenAI 兼容接口，返回按编号的 JSON；看图模式把各行切条拼成一张带编号的图。
- `OverlayRenderer`：取原文背景色和文字色，按原字形高度定字号，译文更长时缩小以放进原位置，同类行字号统一，不遮挡图标。

## 构建

需要 JDK 17+、Android SDK（compileSdk 36）、Gradle 9。

```sh
gradle :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug 版会从 `~/.screentranslator/llm.properties`（baseUrl / apiKey / model，仓库外）预填测试用的接口，Release 版不包含。Release 签名配置同样放在仓库外：`~/.screentranslator/keystore.properties`。

最低 Android 8.0（API 26）。
