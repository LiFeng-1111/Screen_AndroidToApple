# 贡献指南

欢迎 issue 和 PR。

## 开发环境

- JDK 17
- Android SDK Platform 34 / Build-Tools 34.0.0
- Gradle Wrapper（无需单独安装）

```bash
./gradlew assembleDebug
```

## 提交前

1. 确认 `./gradlew assembleDebug` 通过；
2. 修改 `assets/index.html` 后，用 `node --check` 校验脚本；
3. 不要提交 `build/`、`.gradle/`、`local.properties`；
4. 新增日志请沿用 `Log2.i(...)`，便于用户导出排查。

## 代码约定

- Java 源码统一 UTF-8；
- 网络相关改动请同时在日志里留下可诊断的信息（帧数、客户端数、断开原因）；
- 涉及 iOS 兼容性的改动（WebCodecs、证书、MSE）请在 PR 描述里写清验证方式与系统版本。

## 已知方向

- 音频回传（AudioPlaybackCapture → WebAudio）
- 多接收端
- 自动重连与码率自适应
- 更友好的首次引导（自动检测后台白名单状态）
