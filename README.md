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
$env:SSUDAM_AUTH_MODE = "local"  # 로컬 개발 전용 PowerShell에서만 사용
..\.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000
```

개발 검증 DB는 서버 실행 전 `SSUDAM_DB_PATH` 환경변수에 별도 SQLite 경로를 지정할 수 있습니다. 미지정 시 `server/ssudam.db`를 사용합니다.

PostgreSQL 개발 시험 시 `SSUDAM_DATABASE_URL`에 PostgreSQL 연결 문자열을 지정합니다. 함수에 명시적인 SQLite 경로를 전달하면 해당 파일을 사용합니다. PostgreSQL 스키마는 첫 저장 호출 시 생성됩니다. 기존 SQLite 데이터 복사는 별도 작업입니다.

인증 모드가 없거나 잘못되면 `/health`를 포함한 요청에 503을 반환합니다. 인증 없는 `local`은 외부에 노출하지 마세요. Cloud Run이나 Supabase 인증 설정이 있거나 `SSUDAM_REQUIRE_AUTH`가 비어 있지 않으면 로컬 모드를 차단합니다. 배포 시 `SSUDAM_REQUIRE_AUTH=1`을 유지합니다.

PostgreSQL 통합 시험은 폐기 가능한 별도 DB의 연결 문자열을 `SSUDAM_TEST_POSTGRES_URL`에 설정하고 `pytest server/test_postgres.py server/test_family_access.py`로 실행합니다.

### 가족 인증 개발 모드

서버에 `SSUDAM_AUTH_MODE=supabase`, `SSUDAM_DATABASE_URL`, `SSUDAM_SUPABASE_URL`, `SSUDAM_SUPABASE_PUBLISHABLE_KEY`를 설정합니다. API 요청은 Supabase 로그인 세션의 `Authorization: Bearer <access_token>`을 사용합니다. 접속할 수 있는 가족이 여럿이면 `X-Family-ID`에 가족 UUID를 전달합니다.

운영자가 먼저 Supabase 사용자 UUID와 가족 UUID를 연결합니다. 같은 가족의 돌봄 참여자에게는 같은 가족 UUID를 지정합니다.

```sh
python server/family_access.py <supabase-user-uuid> <family-uuid>
```

연결 정보는 `ssudam_access.memberships`에 저장되며, 운영자가 해당 행을 제거하면 다음 요청부터 접근이 거절됩니다. 가족마다 별도 PostgreSQL 스키마를 사용하고 처음 접근할 때 테이블이 생성됩니다. 이 단계에서는 연결된 구성원에게 동일 가족 API 권한을 부여합니다. Android 앱은 동일한 Supabase 프로젝트로 로그인하고 모든 쓰담 API에 액세스 토큰을 전달합니다. 세부 역할 권한과 여러 가족 중 선택하는 앱 화면은 후속 작업입니다.


### Cloud Run 시연 환경

Cloud Run은 `server/`를 빌드 컨텍스트로 사용합니다. `Dockerfile`은 컨테이너 포트에 FastAPI를 바인딩합니다. 업로드 목록과 이미지 복사 목록에는 런타임 코드와 의존성만 포함됩니다.

Supabase의 IPv4 세션 풀러 URI에 인증서 검증을 적용해 PostgreSQL에 연결합니다. 시연 계정의 가족 연결을 클라우드 DB에 먼저 등록합니다. Cloud Run 서비스에 `SSUDAM_AUTH_MODE=supabase`, Supabase 프로젝트 URL과 공개 키를 지정하고, `SSUDAM_DATABASE_URL`과 `GEMINI_API_KEY`는 Secret Manager에서 주입합니다. Cloud Run에서 인증 모드가 빠지면 API가 요청을 거절합니다.

배포 후 `/health` 200, 토큰 없이 기록 조회 401, `/logs` 404를 확인합니다. 이후 Android 시험 앱의 `SSUDAM_ANDROID_SERVER_URL`에 서비스 HTTPS 주소를 지정해 빌드합니다. 폰에서 USB를 뽑고 로그인·메모 등록·안경 대화·기록 조회를 순서대로 확인합니다.

### Android 로그인 실기 시험

Android 빌드 환경에 `SSUDAM_SUPABASE_URL`, `SSUDAM_SUPABASE_PUBLISHABLE_KEY`, `SSUDAM_ANDROID_SERVER_URL`을 지정한 뒤 `:app:assembleDebug`를 실행합니다. 인증이 설정된 디버그 빌드는 앱 표시 이름을 **쓰담**으로 유지하되 `.authcheck` 패키지 접미사로 기존 로컬 디버그 앱과 분리 설치됩니다. 예시로 서버를 PC의 8018 포트에 띄울 때 앱 URL을 `http://localhost:8018`로 지정하고 USB 연결 후 `adb reverse tcp:8018 tcp:8018`을 실행합니다. Android에는 공개 키만 넣습니다.

서버에 가족 연결을 등록한 시험 계정으로 로그인해 보호자 메모의 등록 및 조회를 확인합니다. 보호자 관리에서 로그아웃한 뒤 같은 가족의 다른 계정으로 로그인해 메모가 보이는지 확인하고, 다른 가족 계정에서는 보이지 않는지 확인합니다. 앱은 로그인 세션을 메모리에 보관하고 프로세스를 다시 시작하면 로그인 화면을 표시합니다.

### Android 릴리스 서명 빌드 (Play AAB / 보안 점검 APK)

릴리스 빌드(`:app:bundleRelease`, `:app:assembleRelease`)는 `com.example.*` 패키지명, 평문 HTTP 서버 주소, 인증 설정 누락, 서명키 누락을 빌드 시점에 차단합니다. 서명키(`.jks`)와 비밀번호는 저장소에 커밋하지 않고 환경변수로 주입합니다.

```powershell
$env:SSUDAM_ANDROID_APP_ID = "your.company.package.ssudam"
$env:SSUDAM_ANDROID_VERSION_CODE = "1"
$env:SSUDAM_ANDROID_VERSION_NAME = "0.1.0"
$env:SSUDAM_ANDROID_SERVER_URL = "https://your-backend.example.com"
$env:SSUDAM_SUPABASE_URL = "https://your-auth.example.com"
$env:SSUDAM_SUPABASE_PUBLISHABLE_KEY = "sb_publishable_..."
$env:SSUDAM_RELEASE_STORE_FILE = "C:\path\to\upload-keystore.jks"
$env:SSUDAM_RELEASE_STORE_PASSWORD = "..."
$env:SSUDAM_RELEASE_KEY_ALIAS = "upload"
$env:SSUDAM_RELEASE_KEY_PASSWORD = "..."

cd mobile/android
.\gradlew.bat :app:bundleRelease :app:assembleRelease
```

### Gemini Live 연결 테스트

`server/.env`에 개발용 `GEMINI_API_KEY`를 설정하고 로컬 서버를 실행합니다.
USB로 연결한 Android 기기에 `adb -d reverse tcp:8000 tcp:8000`을 실행하고 디버그 앱에서 **연결 테스트**를 누릅니다.
Gemini에서 세션 준비 응답을 받으면 **Gemini Live 연결 성공**이 표시됩니다. 이 테스트는 음성을 전송하지 않습니다.
