# YueShu Reader（열서 리더）

| 언어 | 문서 |
| --- | --- |
| [简体中文](README.md) | 중국어 |
| [English](README_en.md) | 영어 |
| [Español](README_es.md) | 스페인어 |
| [日本語](README_ja.md) | 일어 |
| [한국어](README_ko.md) | 현재 문서 |
| [Français](README_fr.md) | 프랑스어 |

로컬 우선의 멀티 포맷 리더로, 공통 설계에서 세 플랫폼을 각각 독립 구현했습니다:

| 플랫폼 | 기술 스택 | 디렉터리 | 버전 |
| --- | --- | --- | --- |
| Android | Kotlin + Jetpack Compose + Room | `android/` | v3.2.0 |
| Windows 데스크톱 (64비트) | Electron + 네이티브 JS | `desktop/` | v3.2.0 |
| Windows 데스크톱 (32비트) | 동일, 별도 설치 프로그램 | `desktop/` | v3.2.0 (32비트) |
| 웹 포터블 | 동일, 별도 브랜치 | `web/` | v1.9.4 (개발 중단) |

두 데스크톱 버전은 같은 소스를 공유하고 기능이 동일하며, 실행 아키텍처만 다릅니다. **AppId와 설치 디렉터리가 독립적이라 동시에 설치하고 병렬로 업데이트할 수 있습니다**.

EPUB(자체 파서), PDF, TXT, MD 지원. 책장 / 책 목록(한 책을 여러 목록에 소속, 표지·메모·수동 정렬) / 북마크 / 메모 / 목차, 6가지 읽기 배경, RSS 구독 및 다중 분류 컬렉션(표지·메모·정렬, 수동 / 열어서 갱신 / 매일 예약), AI 번역, 음성 읽기, 학습 알림과 독서 배지를 제공합니다.

## 다운로드

각 플랫폼 설치 프로그램은 [Releases](https://github.com/UbearILie/yueshu-reader/releases) 페이지에서 배포합니다:

- `YueShuReader-Desktop-v3.2.0-Setup.exe`: Windows 설치 프로그램 (64비트, 권장)
- `YueShuReader-Desktop-v3.2.0-Setup-x86.exe`: Windows 설치 프로그램 (32비트, 32비트 시스템이나 구형 기기용. 64비트 버전과 공존 가능)
- `YueShuReader-Android-v3.2.0.apk`: Android 설치 프로그램
- `YueShuReader-Web-v1.9.4-portable.zip`: 웹 포터블 버전(개발 중단), 압축 해제 후 Chrome / Edge로 열기

> 두 데스크톱 버전은 서로 다른 디렉터리(「YueShu Reader」와 「YueShu Reader 32位」)에 설치되어 서로 덮어쓰지 않고 데이터를 분리합니다. 시스템 아키텍처를 모르면 32비트 버전을 설치하세요. 64비트 Windows에서도 정상 작동합니다.

## 디렉터리 구조

```
android/   Gradle 프로젝트 (app/src에 모든 Kotlin 소스와 리소스)
desktop/   Electron 메인 프로세스 + 렌더러 (src/에 index.html / js / res / vendor)
web/       포터블 렌더러와 실행 스크립트, 자체 CSP와 주입 로직 유지
```

세 플랫폼은 파싱 접근법을 공유하며 상호작용은 플랫폼별로 새로 만들었습니다. Android와 데스크톱 모두 Windows Phone 8/10 Metro 스타일을 사용합니다: 큰 Pivot 제목(책장 / 구독 / 설정), 표지와 기사 이미지가 가득한 라이브 타일(Flip / Cycle, 설정에서 켜고 끄기), 직각, 그림자 없음, WP 표준 20색에서 고르는 단일 강조색. 데스크톱에는 명령 팔레트와 집중 읽기가 더해집니다.

## 빌드

**Android**: JDK 17, Android SDK (minSdk 26 / targetSdk 35), Gradle 8.9. `android/local.properties.example`을 `android/local.properties`로 복사해 `sdk.dir`을 채우거나 환경 변수 `ANDROID_HOME`을 사용한 뒤 `./gradlew assembleRelease`를 실행하세요. 의존성 해결에는 Tencent Cloud Maven 미러를 사용합니다.

**데스크톱 / 웹**: Electron 33. `desktop/`에서 `npm install` 후 실행 가능합니다. 데스크톱은 Windows가 필요합니다(트레이, 자동 시작, `app://local` 프로토콜 사용).

## 서명 및 자격 증명 (중요)

release 서명 설정은 `android/app/build.gradle.kts`에 있습니다. 서명 키 `android/keystore/reader.jks`는 **저장소에 없고** 로컬에서 관리합니다. 비밀번호도 빌드 스크립트에서 제거해 환경 변수 또는 `android/local.properties`에서 읽습니다(`android/local.properties.example` 참조). 키 파일이 없으면 비밀번호만으로는 기존 설치를 덮어쓰는 APK를 만들 수 없습니다.

> 직접 release를 빌드하려면 자체 키 파일을 준비하고 `READER_STORE_PASSWORD` / `READER_KEY_PASSWORD` 환경 변수를 설정하거나 `android/local.properties`에 `reader.storePassword` / `reader.keyPassword`를 적으세요. 기존 APK는 같은 키로 서명되었으므로 키를 바꾸면 사용자가 덮어쓰기 업데이트를 할 수 없습니다.

## 데이터

사용자 데이터(책 파일, 표지, `library.json`, 북마크, 메모, RSS 기사, 번역 및 읽기 캐시)는 각 플랫폼의 데이터 디렉터리에 저장되며 **버전 관리에 절대 포함되지 않습니다**. 데스크톱 `library.json` 최상위 구조는 안정적으로 유지하고, 새 설정은 localStorage / 독립 경량 저장소로 들어갑니다.

## 기타

- 프리셋 구독 원본은 공개 RSS / Atom URL 집합일 뿐, 계정·키·사용자 행동 데이터가 없습니다.
- 배포 패키지(APK / Windows 설치 프로그램 / 웹 포터블 zip)는 Release 첨부 파일이나 로컬 보관이며 Git 기록에 쓰지 않습니다.
- 이 저장소는 소스와 빌드 설정만 포함하며, 설계 제안·작업 로그·내부 문서는 포함하지 않습니다.

## 라이선스

MIT
