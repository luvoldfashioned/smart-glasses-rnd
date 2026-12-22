# Smart Glasses Companion

W610 스마트안경 연동 시니어 한국어 음성 말벗 Android 앱 및 백엔드 서버 프로젝트입니다.

## 프로젝트 구조

- `mobile/android/`: Android 클라이언트 (Kotlin, Jetpack Compose, JDK 17, Gradle 8.13)
- `server/`: API 서버 (Python, FastAPI, Google GenAI SDK)

## 구현 기능

- W610 BLE 음성 수음 및 A2DP 재생, 개발자 설정에서 SCO 대체 경로 선택
- Android 포그라운드 서비스의 BLE 버튼 대기 및 재연결
- Gemini Live 한국어 음성 대화, 단기 토큰, 실시간 자막
- SQLite 대화 기록·요약·구조화 기억, 가족 메모와 요일별 루틴
- 보호자 관리 화면(메모, 안부·일정, 지난 이야기)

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
..\.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000
```

개발 검증 DB는 서버 실행 전 `SSUDAM_DB_PATH` 환경변수에 별도 SQLite 경로를 지정할 수 있습니다. 미지정 시 `server/ssudam.db`를 사용합니다.

### Gemini Live 연결 테스트

`server/.env`에 개발용 `GEMINI_API_KEY`를 설정하고 로컬 서버를 실행합니다.
USB로 연결한 Android 기기에 `adb -d reverse tcp:8000 tcp:8000`을 실행하고 디버그 앱에서 **연결 테스트**를 누릅니다.
Gemini에서 세션 준비 응답을 받으면 **Gemini Live 연결 성공**이 표시됩니다. 이 테스트는 음성을 전송하지 않습니다.
