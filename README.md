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
copy .env.example .env
uvicorn main:app --reload --port 8000
```
