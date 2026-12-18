# 参与贡献

欢迎 issue 和 pull request。

## 授权

提交贡献即表示你同意按 GPL-3.0-only 授权你的贡献。请只提交你有权提交的内容。名称和标识见 [BRANDING.md](BRANDING.md)。

## 构建与验证

依赖和步骤见 [README.md](README.md)。提交前请运行：

```powershell
pwsh -File desktop\build.ps1 -Test
pwsh -File qa\check.ps1
```

改动安卓端时请说明在哪些系统版本上真机测试过。

## 隐私

- 不要提交密钥、签名文件（`keys/`）、构建产物、日志、截图或个人路径。
- issue 中不要贴配对码、令牌或真实 IP。
- 安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。
- 不接受加入统计、广告或云端上传的改动。