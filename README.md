# 随传 PocketLink

在 Windows 电脑和安卓手机之间互传文字、截图和文件的个人工具。双方需在同一局域网，或处于彼此可达的兼容私网地址（RFC 1918 私网，或 RFC 6598 的 100.64.0.0/10，例如 Tailscale IPv4）。点对点直连，无需云端中转服务器。

版本：0.6.0（个人测试版，未在应用商店发布）。

## 功能

- Windows 端（WinForms）：聊天流式收发记录、文件夹视图、文件预览，Ctrl+Alt+V 发送剪贴板，支持拖放和托盘。
- 安卓端：扫码配对、收发文件与文字、自动保存，并在保存后回执电脑。
- 配对：电脑显示二维码或配对长码，包含局域网地址、端口、证书指纹和随机令牌。连接使用 TLS，并校验证书指纹，请求使用 Bearer 鉴权。
- 撤回：电脑可以撤回手机尚未回执的发件。协议见 [PROTOCOL.md](PROTOCOL.md)。

## 目录

- `desktop/`：Windows 端源码（C# 5，.NET Framework 4.8）、构建脚本、自测（`SelfTest.cs`、`UiTest.cs`）。
- `android/`：安卓端 Java 源码、`AndroidManifest.xml` 和 `res/` 资源。
- `qa/`：电脑端与安卓客户端逻辑的本机回环互通测试。
- `build.ps1`：构建并签名安卓 APK（无参数）。

## 构建依赖

仓库不包含任何二进制依赖，需要自行下载，并放到下列相对路径：

| 依赖 | 版本 | 放置位置 |
| --- | --- | --- |
| .NET Framework 4.8（自带 csc.exe） | Windows 内置 | 系统目录 |
| Windows 10/11 SDK（需要 `Windows.winmd`，用于 PDF 预览） | 10.x | 默认安装位置 |
| BouncyCastle.Cryptography（`lib\net461`） | 2.6.2 | `vendor\BouncyCastle.Cryptography.dll`、`vendor\LICENSE.md` |
| JDK | 17 | `toolchain\jdk-17*\` |
| Android build-tools（`aapt2.exe`、`zipalign.exe`、`lib\d8.jar`、`lib\apksigner.jar`、`core-lambda-stubs.jar`） | 35 系列 | `toolchain\android-15\`（脚本固定使用此目录名） |
| Android 平台 `android.jar` | API 35 | `toolchain\android-35\android.jar` |
| ZXing core | 3.5.3 | `toolchain\zxing.jar` |
| JSON-java / org.json（只有 qa 测试需要） | 20250517（已测试） | `toolchain\qa-json.jar` |

## 构建步骤

在仓库根目录使用 PowerShell 7 运行：

```powershell
# Windows 端，输出 release\windows\随传.exe；加 -Test 会运行协议自测和无窗口界面测试
pwsh -File desktop\build.ps1 -Test

# 安卓端，输出 release\PocketLink.apk
pwsh -File build.ps1

# 电脑端与安卓客户端逻辑的本机回环互通测试（默认 current 模式）
pwsh -File qa\check.ps1
```

首次构建安卓端时，脚本会在 `keys\` 下生成本机签名密钥和随机密码。请妥善保管这个目录，不要提交它（`.gitignore` 已排除）。用不同密钥签名的 APK 不能覆盖安装。

`qa\check.ps1` 的默认 `current` 模式只需要本仓库源码和上表依赖（含 `toolchain\qa-json.jar`）。`-Mode legacy-client` 和 `-Mode legacy-server` 用于旧版兼容测试，需要 0.4.2 兼容快照 `build\verified-0.4.2`，仓库中没有提供。

## 限制

- 只接受私网或 100.64.0.0/10 地址的连接，不支持公网直连。电脑需要允许入站连接。
- 安卓 9（API 28）及以上。
- 安卓后台运行、真机落盘和回执联动依赖设备环境，作者只做了有限测试。
- 没有回执不代表手机没有保存。撤回只保证手机之后不能再领取，不会删除已经保存到手机的副本。
- 这是个人项目，不提供安全审计和支持承诺。

## 第三方致谢

- [Bouncy Castle](https://www.bouncycastle.org/) C# 版（BouncyCastle.Cryptography 2.6.2），MIT 风格许可证。
- [ZXing](https://github.com/zxing/zxing) Core 3.5.3，Apache License 2.0。
- 二维码编码器 `desktop/Qr.cs` 参考 Nayuki 的 QR Code generator 设计。
- [JSON-java (org.json)](https://github.com/stleary/JSON-java) 20250517，只在 qa 测试中使用。
- Android SDK 与 OpenJDK 工具链。

声明全文见 [NOTICE](NOTICE)。本仓库不分发上述二进制依赖。

## 许可

Copyright (C) 2026 ZhaMiao-Dev

SPDX-License-Identifier: GPL-3.0-only

本程序是自由软件：你可以按自由软件基金会发布的 GNU 通用公共许可证第 3 版（仅第 3 版）再分发和修改它。本程序按原样提供，不提供任何担保，包括适销性和特定用途适用性的默示担保。全文见 [LICENSE](LICENSE)。

源码及随附的图标等素材都按 GPL-3.0-only 授权。“随传”“PocketLink”名称和标识的品牌权利单独保留，不授予冒充官方的权利，也不对 GPL 附加分发限制，见 [BRANDING.md](BRANDING.md)。

## 其他文档

- [第三方声明](NOTICE)
- [隐私说明](PRIVACY.md)
- [安全策略](SECURITY.md)
- [更新记录](CHANGELOG.md)
- [参与贡献](CONTRIBUTING.md)
- [通信协议](PROTOCOL.md)