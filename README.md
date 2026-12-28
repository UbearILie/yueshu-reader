# 阅书 Reader

| 语言 | 说明 |
| --- | --- |
| [简体中文](README.md) | 当前文档 |
| [English](README_en.md) | English |
| [Español](README_es.md) | 西班牙语 |
| [日本語](README_ja.md) | 日语 |
| [한국어](README_ko.md) | 韩语 |
| [Français](README_fr.md) | 法语 |

一个本地优先的多格式阅读器，三端同源、各自独立实现：

| 端 | 技术栈 | 目录 | 当前版本 |
| --- | --- | --- | --- |
| Android | Kotlin + Jetpack Compose + Room | `android/` | v3.2.0 |
| Windows 桌面（64 位） | Electron + 原生 JS | `desktop/` | v3.2.0 |
| Windows 桌面（32 位） | 同上，独立安装包 | `desktop/` | v3.2.0（32位） |
| 网页便携版 | 同上，独立分支 | `web/` | v1.9.4（停止开发） |

两个桌面版共用同一套源码、功能一致，仅运行时架构不同；**独立 AppId 与安装目录，可同时安装、并行更新**。

支持 EPUB（自研解析）、PDF、TXT、MD；书架 / 书单（一书多书单，封面/简介/排序）/ 书签 / 笔记 / 目录、六档阅读背景、RSS 订阅与分类（多分类归属、封面/简介/排序，手动 / 打开补刷 / 每天定时）、AI 翻译、语音朗读、劝学提醒与阅读勋章。

## 下载

三端安装包在仓库的 [Releases](https://github.com/UbearILie/yueshu-reader/releases) 页面下载：

- `YueShuReader-Desktop-v3.2.0-Setup.exe`：Windows 桌面安装包（64 位，推荐）
- `YueShuReader-Desktop-v3.2.0-Setup-x86.exe`：Windows 桌面安装包（32 位，用于 32 位系统或旧机器；可与 64 位版共存）
- `YueShuReader-Android-v3.2.0.apk`：Android 安装包
- `YueShuReader-Web-v1.9.4-portable.zip`：网页便携版（已停止开发），解压后用 Chrome / Edge 打开

> 两个桌面版安装到不同目录（「阅书 Reader」与「阅书 Reader 32位」），互不覆盖，数据各自独立。不确定系统位数时装 32 位版即可，它在 64 位 Windows 上也能正常运行。

## 目录结构

```
android/   Gradle 工程（app/src 为全部 Kotlin 源码与资源）
desktop/   Electron 主进程 + 渲染层（src/ 内 index.html / js / res / vendor）
web/       便携版渲染层与启动脚本，保留其独立的 CSP 与注入逻辑
```

三端解析思路同源，交互按端重做：Android 与桌面都采用 Windows Phone 8 / 10 的 Metro 风格——Pivot 大字导航（书架 / 订阅 / 设置）、封面与头图满铺的动态磁贴（Flip 翻面、Cycle 轮播，可在设置里开关）、纯色直角无阴影、单一强调色（WP 标准 20 色可选）；桌面端另有命令面板与专注阅读。

## 构建

**Android**：JDK 17、Android SDK（minSdk 26 / targetSdk 35）、Gradle 8.9。复制 `android/local.properties.example` 为 `android/local.properties` 并填 `sdk.dir`，或用 `ANDROID_HOME` 环境变量，然后 `./gradlew assembleRelease`。仓库使用腾讯云 Maven 镜像加速依赖解析。

**桌面 / 网页**：Electron 33，`desktop/` 下 `npm install` 后即可运行。桌面端需 Windows（用到托盘、开机自启、`app://local` 协议）。

## 签名与凭据（重要）

release 签名配置在 `android/app/build.gradle.kts`。签名密钥 `android/keystore/reader.jks` **不在仓库内**，由本地单独保管；口令也已从构建脚本移出，改为从环境变量或 `android/local.properties` 读取（见 `android/local.properties.example`）。没有密钥文件，仅凭口令无法签发可覆盖安装的 APK。

> 要自行构建 release 版，先自备密钥文件，再设置 `READER_STORE_PASSWORD` / `READER_KEY_PASSWORD` 环境变量，或在 `android/local.properties` 里写 `reader.storePassword` / `reader.keyPassword`。已有 APK 使用同一密钥签名，换密钥会导致用户无法覆盖安装。

## 数据

用户数据（书籍文件、封面、`library.json`、书签、笔记、RSS 文章、翻译与朗读缓存）全部存在各自的数据目录，**一律不进版本控制**。桌面端 `library.json` 顶层结构保持稳定，新增偏好走 localStorage / 独立轻量存储。

## 其它

- 预置订阅源只是一组公开的 RSS / Atom 地址，不含账号、密钥或用户行为数据。
- 发行包（APK / Windows 安装包 / 网页便携包）走 Release 附件或本地留存，不写入 Git 历史。
- 本仓库仅收录源码与构建配置，不含设计提案、工作日志与内部说明文档。

## 许可

MIT
