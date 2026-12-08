# 阅书 Reader

一个本地优先的多格式阅读器，三端同源、各自独立实现：

| 端 | 技术栈 | 目录 | 当前版本 |
| --- | --- | --- | --- |
| Android | Kotlin + Jetpack Compose + Room | `android/` | v2.0.0 |
| Windows 桌面 | Electron + 原生 JS | `desktop/` | v2.0.0 |
| 网页便携版 | 同上，独立分支 | `web/` | v1.9.4（停止开发） |

支持 EPUB（自研解析）、PDF、TXT、MD；书架 / 书签 / 笔记 / 目录、六档阅读背景、RSS 订阅与分类（手动 / 打开补刷 / 每天定时）、AI 翻译、语音朗读、劝学提醒与阅读勋章。

## 下载

三端安装包在仓库的 [Releases](https://github.com/UbearILie/yueshu-reader/releases) 页面下载：

- `YueShuReader-Desktop-v2.0.0-Setup.exe`：Windows 桌面安装包
- `YueShuReader-Android-v2.0.0.apk`：Android 安装包
- `YueShuReader-Web-v1.9.4-portable.zip`：网页便携版（已停止开发），解压后用 Chrome / Edge 打开

## 目录结构

```
android/   Gradle 工程（app/src 为全部 Kotlin 源码与资源）
desktop/   Electron 主进程 + 渲染层（src/ 内 index.html / js / res / vendor）
web/       便携版渲染层与启动脚本，保留其独立的 CSP 与注入逻辑
```

三端解析思路同源，但交互按端重做：Android 是 Metro 风格底栏单手操作，桌面是侧栏 + 命令面板 + 专注阅读，两者视觉语言不要求一致。

## 构建

**Android**：JDK 17、Android SDK（minSdk 26 / targetSdk 35）、Gradle 8.9。复制 `android/local.properties.example` 为 `android/local.properties` 并填 `sdk.dir`，或用 `ANDROID_HOME` 环境变量，然后 `./gradlew assembleRelease`。仓库使用腾讯云 Maven 镜像加速依赖解析。

**桌面 / 网页**：Electron 33，`desktop/` 下 `npm install` 后即可运行。桌面端需 Windows（用到托盘、开机自启、`app://local` 协议）。

## 签名与凭据（重要）

release 签名配置在 `android/app/build.gradle.kts`，密钥文件 `android/keystore/reader.jks` **不在仓库内**，由本地维护。当前构建脚本中保留了本地开发用的弱口令，**本仓库是单人私有仓库**；在没有密钥文件的情况下，仅凭口令无法签发可覆盖安装的 APK。

> 若将来要把仓库转为公开、添加协作者或用于生产分发，**必须先把口令移出构建脚本**（改读 `local.properties` 或环境变量），并重新生成签名密钥。已有 APK 使用同一密钥签名，换密钥会导致用户无法覆盖安装。

## 数据

用户数据（书籍文件、封面、`library.json`、书签、笔记、RSS 文章、翻译与朗读缓存）全部存在各自的数据目录，**一律不进版本控制**。桌面端 `library.json` 顶层结构保持稳定，新增偏好走 localStorage / 独立轻量存储。

## 其它

- 预置订阅源只是一组公开的 RSS / Atom 地址，不含账号、密钥或用户行为数据。
- 发行包（APK / Windows 安装包 / 网页便携包）走 Release 附件或本地留存，不写入 Git 历史。
- 本仓库仅收录源码与构建配置，不含设计提案、工作日志与内部说明文档。
