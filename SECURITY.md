# 安全问题报告

中文 · [English](#english)

kbot 能读屏、注入输入、通过无线调试拿到 shell 权限，还能在局域网里开遥控服务。这些地方出问题，影响的是用户整台手机，所以请**不要在公开 issue 里报告安全漏洞**。

## 怎么报告

在本仓库的 **Security → Report a vulnerability** 里私下提交（GitHub 的私密漏洞报告）。请写清：

- kbot 版本、手机型号和 Android 版本；
- 问题是什么、怎么复现；
- 你认为的影响范围（例如：同一 Wi-Fi 里的人能否不配对就控制手机、别的 App 能否借用 kbot 的权限）。

我会尽快回复，修好并发布新版本后再公开细节。

## 特别关注的范围

- 无线调试配对和 shell 连接（`shell` 模块）；
- 电脑端遥控的局域网服务和配对鉴权（`remote` 模块）；
- 无障碍服务和对外暴露的组件（Activity、Service、Receiver）；
- 密钥的加密保存。

只修最新发布的版本。

---

## English

Please **do not report security vulnerabilities in public issues**. Use **Security → Report a vulnerability** in this repository (GitHub private vulnerability reporting) and include the kbot version, device and Android version, reproduction steps and the impact you expect. Areas of particular interest: wireless-debugging pairing and the shell connection (`shell`), the LAN remote service and its pairing (`remote`), the accessibility service and exported components, and key storage. Only the latest release receives fixes.
