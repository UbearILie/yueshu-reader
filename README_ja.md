# YueShu Reader（閲書 Reader）

| 言語 | ドキュメント |
| --- | --- |
| [简体中文](README.md) | 中国語 |
| [English](README_en.md) | 英語 |
| [Español](README_es.md) | スペイン語 |
| [日本語](README_ja.md) | 現在のドキュメント |
| [한국어](README_ko.md) | 韓国語 |
| [Français](README_fr.md) | フランス語 |

ローカル優先のマルチフォーマット閲覧器で、共通設計から三つのプラットフォームを個別に実装しています：

| プラットフォーム | 技術スタック | ディレクトリ | バージョン |
| --- | --- | --- | --- |
| Android | Kotlin + Jetpack Compose + Room | `android/` | v3.2.0 |
| Windows デスクトップ（64 ビット） | Electron + ネイティブ JS | `desktop/` | v3.2.0 |
| Windows デスクトップ（32 ビット） | 同上、別インストーラー | `desktop/` | v3.2.0（32 ビット） |
| Web ポータブル | 同上、別ブランチ | `web/` | v1.9.4（開発停止） |

二つのデスクトップ版は同じソースを共有し機能は同一で、実行時アーキテクチャのみが異なります。**AppId とインストール先が独立しており、同時にインストール・並行更新できます**。

EPUB（自作パーサー）、PDF、TXT、MD に対応。書棚 / ブックリスト（1 冊を複数リストに所属、表紙・メモ・手動並び替え）/ ブックマーク / メモ / 目次、6 種類の読書背景、RSS 購読とマルチカテゴリ分類（表紙・メモ・並び替え、手動 / 開いて更新 / 毎日定期）、AI 翻訳、音声読み上げ、学習リマインダーと読書バッジを備えます。

## ダウンロード

各プラットフォームのインストーラーは [Releases](https://github.com/UbearILie/yueshu-reader/releases) ページで配布しています：

- `YueShuReader-Desktop-v3.2.0-Setup.exe`：Windows インストーラー（64 ビット、推奨）
- `YueShuReader-Desktop-v3.2.0-Setup-x86.exe`：Windows インストーラー（32 ビット、32 ビット環境や古いマシン用。64 ビット版と共存可能）
- `YueShuReader-Android-v3.2.0.apk`：Android インストーラー
- `YueShuReader-Web-v1.9.4-portable.zip`：Web ポータブル版（開発停止）、解凍して Chrome / Edge で開く

> 二つのデスクトップ版は別ディレクトリ（「YueShu Reader」と「YueShu Reader 32位」）にインストールされ、互いに上書きせずデータを分離します。アーキテクチャが不明なら 32 ビット版を入れてください。64 ビット Windows でも動作します。

## ディレクトリ構造

```
android/   Gradle プロジェクト（app/src に全 Kotlin ソースとリソース）
desktop/   Electron メインプロセス + レンダラー（src/ に index.html / js / res / vendor）
web/       ポータブル版レンダラーと起動スクリプト、独自の CSP と注入処理を保持
```

三端で解析アプローチは共通し、操作はプラットフォームごとに作り直しています。Android とデスクトップは Windows Phone 8/10 の Metro スタイルを採用：大きな Pivot タイトル（書棚 / 購読 / 設定）、表紙や記事画像いっぱいのライブタイル（Flip / Cycle、設定でオン・オフ可能）、直角・影なし、WP 標準 20 色から選べる単一アクセントカラー。デスクトップにはコマンドパレットとフォーカス読書も搭載。

## ビルド

**Android**：JDK 17、Android SDK（minSdk 26 / targetSdk 35）、Gradle 8.9。`android/local.properties.example` を `android/local.properties` にコピーして `sdk.dir` を設定するか、環境変数 `ANDROID_HOME` を使い、`./gradlew assembleRelease` を実行。依存解決には Tencent Cloud Maven ミラーを使用します。

**デスクトップ / Web**：Electron 33。`desktop/` で `npm install` 後、実行できます。デスクトップは Windows が必要（トレイ、自動起動、`app://local` プロトコルを使用）。

## 署名と認証情報（重要）

release 署名設定は `android/app/build.gradle.kts` にあります。署名キー `android/keystore/reader.jks` は**リポジトリに含まれず**、ローカルで管理されます。パスワードもビルドスクリプトから外され、環境変数または `android/local.properties` から読み取ります（`android/local.properties.example` を参照）。キーファイルがなければ、パスワードだけでは既存インストールを上書きする APK は作れません。

> 自分で release をビルドするには、自前のキーファイルを用意し、`READER_STORE_PASSWORD` / `READER_KEY_PASSWORD` 環境変数を設定するか、`android/local.properties` に `reader.storePassword` / `reader.keyPassword` を書いてください。既存 APK は同じキーで署名されているため、キーを変えるとユーザーが上書き更新できなくなります。

## データ

ユーザーデータ（書籍ファイル、表紙、`library.json`、ブックマーク、メモ、RSS 記事、翻訳と読み上げのキャッシュ）は各プラットフォームのデータディレクトリに保存され、**バージョン管理には入りません**。デスクトップの `library.json` トップレベル構造は安定しており、新しい設定は localStorage / 軽量な個別ストレージへ入ります。

## その他

- プリセットの購読元は公開 RSS / Atom URL の集合だけで、アカウント・鍵・ユーザー行動データは含まれません。
- 配布パッケージ（APK / Windows インストーラー / Web ポータブル zip）は Release 添付またはローカル保管で、Git 履歴には書き込みません。
- このリポジトリにはソースとビルド設定のみを含み、設計提案・作業ログ・内部ドキュメントは含みません。

## ライセンス

MIT
