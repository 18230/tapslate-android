# 截屏翻译 · Android

[screen-translator](https://github.com/18230/screen-translator)（macOS）的安卓原生版。点按悬浮球，扫描翻译整个屏幕，调用百度图片翻译，译图原位覆盖显示。Kotlin + Android 原生 View，无第三方运行时依赖，无自建服务器。

## 使用

1. 在[百度翻译开放平台](https://api.fanyi.baidu.com/product/22)开通**图片翻译**，在应用里填写 **APP ID 和密钥**，选择目标语言（简中 / 繁中 / 英 / 日 / 韩，原文自动识别）。
2. 点 **开启悬浮翻译**：授予“显示在其他应用上层”权限，并允许屏幕录制（选择“整个屏幕”）。
3. 屏幕边缘出现“译”悬浮球（可拖动，自动贴边）。在任意应用里点按它，直接对整个屏幕扫描翻译（扫描动画），翻译中可点“取消”或按返回键取消。
4. 译图覆盖在原位置：**按住查看原图**，松开恢复；点 **×** 关闭。译图显示时再点悬浮球、按返回键或侧滑返回都会关闭译图（不会重新翻译）；之后再点才会翻译新画面。
5. 通知栏常驻“悬浮翻译已开启”，可一键关闭。

只上传框选区域；截图和译图只在内存中，不写入存储。凭据用 Android Keystore 中的 AES-GCM 密钥加密保存，并排除在云备份之外。

## 扩展翻译平台

平台层是可插拔的：

- `translate/TranslationProvider.kt`：`ImageTranslationProvider` 接口。每个平台声明自己的 `configFields`（设置页自动生成输入框，`secret = true` 的字段带显示/隐藏切换）、支持的目标语言（通用语言码，平台内部映射）和图片限制 `ImageConstraints`（最小/最大边、宽高比、字节上限，裁剪补白与压缩自动适配）。
- `translate/ProviderRegistry.kt`：注册平台。新增平台 = 实现接口 + 加进列表，设置页会出现平台选择。
- 每个平台的凭据按 `providerId.fieldKey` 分开加密保存，切换平台不会互相覆盖。

当前内置：`translate/baidu/`（百度图片翻译 V1，`https://fanyi-api.baidu.com/api/trans/sdk/picture`，`version=3`、`paste=1`，签名 `md5(appid + md5(imageBytes) + salt + cuid + mac + secret)`，与 macOS 版一致）。

## 实现要点

- 屏幕捕获：MediaProjection + 常驻 VirtualDisplay/ImageReader（Android 14+ 每次授权只能建一个虚拟屏），点悬浮球时先隐藏悬浮球、等待新帧再取图，画面冻结后框选。屏幕旋转时自动调整。
- 图片处理：与 macOS 版相同——最短边 ≥30px、最长边 ≤4096px、宽高比 ≤3:1、小于 4 MB；窄选区对称补白，展示前去掉补白。
- 错误：百度错误码给出中文提示（凭据、频率、额度、无法识别），不显示服务器回显和凭据。

## 构建

需要 JDK 17+、Android SDK（compileSdk 36）、Gradle 9。

```sh
gradle :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
gradle :app:testDebugUnitTest      # 签名算法与请求协议测试（与 macOS 版同一组校验值）
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release 签名配置放在仓库外：`~/.screentranslator/keystore.properties`（storeFile / storePassword / keyAlias / keyPassword）。

最低 Android 8.0（API 26）。
