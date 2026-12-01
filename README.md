# Smart Glasses Companion

W610 스마트안경 연동 시니어 한국어 음성 말벗 Android 앱 및 백엔드 서버 프로젝트입니다.

## 프로젝트 구조

- `mobile/android/`: Android 클라이언트 (Kotlin, Jetpack Compose, JDK 17, Gradle 8.13)
- `server/`: API 서버 (Python, FastAPI, Google GenAI SDK)

## 실행 방법

### Android 앱

```powershell
cd mobile/android
.\gradlew.bat :app:installDebug
```

### 백엔드 서버

```powershell
cd server
if (!(Test-Path .env)) { Copy-Item .env.example .env }
uvicorn main:app --reload --port 8000
```

### Gemini Live 연결 테스트

`server/.env`에 개발용 `GEMINI_API_KEY`를 설정하고 로컬 서버를 실행합니다.
USB로 연결한 Android 기기에 `adb -d reverse tcp:8000 tcp:8000`을 실행하고 디버그 앱에서 **연결 테스트**를 누릅니다.
Gemini에서 세션 준비 응답을 받으면 **Gemini Live 연결 성공**이 표시됩니다. 이 테스트는 음성을 전송하지 않습니다.
