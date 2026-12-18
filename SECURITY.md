# 安全策略

## 支持的版本

只维护最新版本（当前 0.6.0）。

## 报告漏洞

请通过 GitHub 私密漏洞报告提交：<https://github.com/ZhaMiao-Dev/PocketLink/security/advisories/new>

请不要在 issue、讨论区、pull request 或提交中公开漏洞细节或利用方法。

本项目由个人维护，不承诺响应时限。

## 安全设计范围

- 连接只接受私网地址（RFC 1918）和 100.64.0.0/10，需要配对码中的证书指纹和令牌。
- 撤回只能阻止之后的领取，不能删除手机上已保存的副本。