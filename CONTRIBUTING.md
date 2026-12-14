# 参与贡献

中文 · [English](#english)

欢迎提 issue 和 PR。

## 编译和检查

需要 JDK 17 和 Android SDK（compileSdk 见 `app/build.gradle.kts`）。

```bash
./scripts/check.sh
```

它会跑全部单元测试并打出 debug 包。PR 合并前必须通过，CI 也会跑同一个脚本。

模块划分和数据流见 [ARCHITECTURE.md](ARCHITECTURE.md)。

## 提 PR

- 一个 PR 只做一件事；改动大的功能先开 issue 讨论。
- 修 bug 请带一个能重现它的测试，加功能请带测试。
- 跟着现有代码的风格和命名走，不要顺手重构无关的地方。
- 提交说明写清楚改了什么、为什么，中文或英文都可以。
- 不要提交密钥、签名文件或 `local.properties`。
- 只提交你有权提交的代码：不要从许可证不兼容的项目里复制代码。你提交的代码按本仓库的 [Apache-2.0](LICENSE) 许可证发布。

## 报告问题

用 issue 模板，写清 kbot 版本、手机型号、Android 版本和复现步骤。**贴日志前把 API Key 和个人信息去掉。** 安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。

---

## English

Issues and pull requests are welcome. You need JDK 17 and the Android SDK; run `./scripts/check.sh` (all unit tests plus a debug build) before opening a PR — CI runs the same script. See [ARCHITECTURE.md](ARCHITECTURE.md) for the module layout. Keep each PR focused, add tests, follow the existing style, never commit keys, signing files or `local.properties`, and only submit code you have the right to contribute; contributions are licensed under [Apache-2.0](LICENSE). Remove API keys and personal data from logs. Report security issues privately as described in [SECURITY.md](SECURITY.md).
