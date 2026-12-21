# 随传 PocketLink

[中文](README.md) | [English](README.en.md)

在 Windows 电脑和安卓手机之间互传文字、截图和文件的个人工具。点对点直连，无云端中转。双方需在同一局域网，或处于彼此可达的兼容私网地址（RFC 1918，或 RFC 6598 的 100.64.0.0/10，例如 Tailscale IPv4）。

当前版本：Windows 0.6.0，安卓 0.6.1（个人测试版，未在应用商店发布）。

**下载（v0.6.1）：** [Windows 0.6.0 zip](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Windows-0.6.0.zip) · [安卓 0.6.1 APK](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Android-0.6.1.apk) · [SHA256SUMS.txt](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/SHA256SUMS.txt)

![Windows 聊天界面（模拟数据）](docs/windows-chat-demo.png)
![Windows 主文件夹预览（模拟数据）](docs/windows-files-demo.png)

> 图中展示了 Windows 端的消息和文件预览，内容均为[模拟数据](docs/README.md)。

## 下载与安装

在 [Releases v0.6.1](https://github.com/ZhaMiao-Dev/PocketLink/releases/tag/v0.6.1) 下载：

- [`PocketLink-Windows-0.6.0.zip`](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Windows-0.6.0.zip)：便携版，解压后运行 `随传.exe`，无需安装。
- [`PocketLink-Android-0.6.1.apk`](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Android-0.6.1.apk)：安卓 9（API 28）及以上，需允许安装未知来源应用。
- [`SHA256SUMS.txt`](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/SHA256SUMS.txt)：校验用，`Get-FileHash <文件> -Algorithm SHA256` 后比对。

## 配对与使用示例

1. 电脑运行 `随传.exe`，点击“配对手机”，显示二维码或配对长码。
2. 手机打开随传，扫码（或粘贴长码）完成配对。配对信息含局域网地址、端口、证书指纹和随机令牌，请勿外泄。
3. 电脑端输入文字按 Enter 发送，或拖入文件、粘贴截图，或按 Ctrl+Alt+V 发送剪贴板。
4. 手机端发送的内容出现在电脑聊天流和主文件夹中，可预览。

## 隐私与限制

- 连接使用 TLS 并校验证书指纹，请求使用 Bearer 令牌；随传不提供云端中转，组网软件的转发方式取决于其配置。详见 [PRIVACY.md](PRIVACY.md)、[SECURITY.md](SECURITY.md)。
- 只接受私网或 100.64.0.0/10 地址，不支持公网直连。电脑需允许入站连接。
- 后台运行、落盘和回执依赖设备环境，作者只做了有限测试。个人项目，不提供安全审计和支持承诺。

## 回执与撤回

手机保存后向电脑回执，电脑显示“手机已保存”。没有回执不代表手机没有保存。电脑可撤回手机尚未回执的发件，撤回只保证手机之后不能再领取，不会删除手机上已保存的副本。协议见 [PROTOCOL.md](PROTOCOL.md)。

## 0.6.1 更新

手机开着 VPN 时，Wi-Fi 恢复后，安卓端会尝试通过同一局域网的 Wi-Fi 直连已配对的电脑。系统的 VPN 策略可能会限制直连。Windows 端无变更，仍为 0.6.0。详见 [CHANGELOG.md](CHANGELOG.md)。

## 构建

源码仓库不含第三方依赖（BouncyCastle、ZXing 等），需自备并放到相对路径；发行包已内置 BouncyCastle（Windows）与 ZXing（安卓）。

| 依赖 | 版本 | 放置位置 |
| --- | --- | --- |
| .NET Framework 4.8（csc.exe） | Windows 内置 | 系统目录 |
| Windows 10/11 SDK（`Windows.winmd`） | 10.x | 默认安装位置 |
| BouncyCastle.Cryptography（`lib\net461`） | 2.6.2 | `vendor\BouncyCastle.Cryptography.dll`、`vendor\LICENSE.md` |
| JDK | 17 | `toolchain\jdk-17*\` |
| Android build-tools | 35 系列 | `toolchain\android-15\` |
| `android.jar` | API 35 | `toolchain\android-35\android.jar` |
| ZXing core | 3.5.3 | `toolchain\zxing.jar` |
| org.json（仅 qa） | 20250517 | `toolchain\qa-json.jar` |

```powershell
pwsh -File desktop\build.ps1 -Test   # Windows 端，输出 release\windows\随传.exe，含自测和界面测试
pwsh -File build.ps1                 # 安卓 APK，输出 release\PocketLink.apk
# 路由策略回归测试（纯 Java）见 qa\LanRoutePolicyTest.md
pwsh -File qa\check.ps1              # 本机回环互通测试
```

首次构建安卓端会在 `keys\` 生成签名密钥，请自行保管，不要提交。不同密钥签名的 APK 不能覆盖安装。`-Mode legacy-*` 需要仓库未提供的 0.4.2 快照。

## 维护

[路由回归测试](qa/LanRoutePolicyTest.md)覆盖网络切换、冷却和候选网络筛选。个人维护，不承诺响应时间。欢迎 Issue，贡献见 [CONTRIBUTING.md](CONTRIBUTING.md)，安全问题见 [SECURITY.md](SECURITY.md)。

## 许可证

GPL-3.0-only，全文见 [LICENSE](LICENSE)，第三方声明见 [NOTICE](NOTICE)。Copyright (C) 2026 ZhaMiao-Dev。本程序不提供任何担保。项目名称与标识的使用见[品牌说明](BRANDING.md)。