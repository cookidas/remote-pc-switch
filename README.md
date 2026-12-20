# Remote PC Switch (ESP32 + Cloudflare Workers + Android)

LG U+ 대여 공유기의 **외부 관리 포트를 완전히 닫은 상태**에서, 외부 스마트폰 앱(또는 홈 화면 위젯) 버튼 한 번으로 집 안 PC의 전원을 켜고 상태를 확인할 수 있는 원격 전원 프로젝트입니다.

## 전체 구조 및 보안 설계

```text
[안드로이드 앱 / 홈 위젯]
        │  HTTPS + APP_API_TOKEN (Bearer)
        ▼
[Cloudflare Workers + D1 SQLite (완전 무료, 카드 불필요)]
        ▲
        │  HTTPS 아웃바운드 폴링 (5초 간격, Root CA 검증)
        │  + DEVICE_API_TOKEN (별도 토큰)
[ESP32-WROOM-32 (집 내부망 2.4GHz Wi-Fi)]
   ├─ 모드 A (WOL): 내부망 UDP 매직 패킷 + Ping/TCP 상태 확인
   └─ 모드 B (F_PANEL): 연장 전원 버튼(PWR_SW) + PWR_LED 절연 감지
```

- **공유기 포트 개방 0개**: U+ 공유기 외부 접속(원격 관리) 및 포트포워딩을 모두 끌 수 있습니다.
- **토큰 분리**: 앱용(`APP_API_TOKEN`)과 ESP32용(`DEVICE_API_TOKEN`) 토큰이 분리되어 있으며, SHA-256 상수 시간 비교로 검증합니다.
- **오작동 방지**:
  - 명령 60초 TTL 만료: ESP32가 오프라인이었다가 나중에 켜져도 과거 명령이 뒤늦게 실행되지 않습니다.
  - `PWR_SW` 인터락: `F_PANEL` 모드에서 PC가 이미 켜져 있으면 "PC 켜기"를 눌러도 전원 버튼을 누르지 않고 안전하게 무시합니다.
  - 부팅 글리치 방지: ESP32 재부팅 시 `PIN_PWR_SW`를 비활성 상태로 먼저 고정해 의도치 않은 전원 켜짐을 막습니다.

---

## 폴더 구성

- `worker/` — Cloudflare Workers API (TypeScript + D1 + Vitest 단위 테스트)
- `esp32/` — `ESP32-WROOM-32` PlatformIO 펌웨어 (WOL 모드 & F_PANEL GPIO 모드 모두 지원)
- `android/` — 안드로이드 앱 (Kotlin + Jetpack Compose + 홈 화면 위젯)
- `.github/workflows/build-android.yml` — Android Studio 없이 GitHub에서 자동 APK 빌드

---

## Step 0. U+ 공유기 정리 (보안 강화)

1. U+ 공유기 관리 페이지(`192.168.219.1`) 접속
2. 기존에 열어두었던 **외부 접속 / 원격 관리 포트 비활성화**
3. (WOL 모드를 먼저 테스트할 경우) PC의 내부 IP를 고정 할당(`DHCP 고정 할당`)하고, PC BIOS/Windows에서 WOL 및 Ping 응답 허용

---

## Step 1. Cloudflare Workers + D1 무료 배포

> 카드 등록이나 개인 도메인 없이 [dash.cloudflare.com](https://dash.cloudflare.com) 무료 계정만으로 진행 가능합니다.

PowerShell에서 `worker` 폴더로 이동 후 실행:

```powershell
cd "E:\Project\U+ WOL app\worker"
npm install

# 1. Cloudflare 브라우저 로그인
npx wrangler login

# 2. 무료 D1 데이터베이스 생성 (출력되는 database_id를 복사)
npx wrangler d1 create uplus-wol-db
```

1. `worker/wrangler.toml`의 `REPLACE_WITH_YOUR_D1_DATABASE_ID`를 방금 발급된 `database_id`로 교체합니다.
2. 원격 D1 테이블을 초기화하고 보안 토큰 2개를 등록합니다:

```powershell
# 테이블 생성
npm run db:init:remote

# 랜덤 토큰 2개 생성 예시 (PowerShell)
-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 40 | ForEach-Object {[char]$_})
-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 40 | ForEach-Object {[char]$_})

# 생성한 서로 다른 토큰 2개를 Cloudflare Secret으로 등록 (메모해 두세요!)
npx wrangler secret put APP_API_TOKEN
npx wrangler secret put DEVICE_API_TOKEN

# 배포! (출력되는 https://uplus-wol-worker.xxx.workers.dev 주소 메모)
npm run deploy
```

정상 배포 확인:
```powershell
curl https://uplus-wol-worker.본인서브도메인.workers.dev/api/health
```

---

## Step 2. ESP32-WROOM-32 (CP2102) 펌웨어 업로드

### 2-1. 드라이버 및 도구 설치
1. **CP2102 USB 드라이버**: Windows에서 자동 인식되지 않으면 Silicon Labs의 `CP210x Universal Windows Driver` 설치
2. **VS Code**에서 **PlatformIO IDE** 확장 설치
3. VS Code로 `E:\Project\U+ WOL app\esp32` 폴더 열기

### 2-2. 설정 파일 작성
1. `esp32/include/secrets.example.h`를 복사해 `esp32/include/secrets.h` 생성 (Git에 올라가지 않음)
2. 아래 항목 입력:
   - `WIFI_SSID`, `WIFI_PASSWORD` (반드시 **2.4GHz** 와이파이)
   - `WORKER_BASE_URL` (Step 1에서 받은 `https://...workers.dev` 주소)
   - `DEVICE_API_TOKEN` (Step 1에서 등록한 ESP32용 토큰)
   - `WAKE_MODE` / `STATUS_MODE` 선택:
     - **배선 없이 바로 테스트**: `WAKE_MODE_WOL` + `STATUS_MODE_PING` (PC의 MAC 주소와 내부 IP 입력)
     - **연장 전원 버튼 연결 후**: `WAKE_MODE_GPIO` + `STATUS_MODE_GPIO`

### 2-3. 업로드
- **데이터 전송 가능한 USB-C 케이블**로 ESP32를 PC에 연결
- PlatformIO 하단 바에서 **Upload (→)** 클릭 후 **Serial Monitor (플러그 아이콘, 115200 baud)**에서 `[WiFi] Connected!` 로그 확인

---

## Step 3. 연장 전원 버튼(`F_PANEL`) 안전 절연 배선 가이드

> ⚠️ **절대 ESP32 GPIO 핀을 PC 메인보드 `PWR_SW` / `PWR_LED`에 직접 연결하지 마세요!**
> 반드시 **PC817 포토커플러 2개**(또는 릴레이 1개 + PC817 1개)로 전기적 절연을 해야 메인보드와 ESP32를 안전하게 보호할 수 있습니다.

### 3-1. PC817 2채널 절연 모듈 + 2핀 Y분배 케이블 전체 배선도

```text
                        [ PC817 2채널 절연 모듈 ]
                   (※ 실물 도착 후 노란 점퍼 용도 확인!)

  ┌────────────────── CH1 : PC 전원 켜기 (ESP32 → PC) ──────────────────┐
  │                                                                     │
  │  ESP32 GPIO 26 ──▶ [ IN1 (+) ]  ──빛(절연)──▶  [ V1 / OUT1 (+) ] ──┼──▶ Y케이블1 ──▶ PWR_SW (+)
  │  ESP32 GND     ──▶ [ IN1 (-) ]                 [ G1 (-)        ] ──┼──▶ (연장선)  ──▶ PWR_SW (-)
  │                                                                     │
  └─────────────────────────────────────────────────────────────────────┘

  ┌────────────────── CH2 : PC 상태 감지 (PC → ESP32) ──────────────────┐
  │                                                                     │
  │  PWR_LED (+) ──▶ Y케이블2 ──▶ [ IN2 (+) ]  ──빛(절연)──▶  [ V2 / OUT2 (+) ] ──▶ ESP32 GPIO 27
  │  PWR_LED (-) ──▶ (연장선) ──▶ [ IN2 (-) ]                 [ G2 (-)        ] ──▶ ESP32 GND
  │                                                                     │
  └─────────────────────────────────────────────────────────────────────┘

  ESP32 USB-C ◀── 5V 스마트폰 충전기 (또는 PC 상시전원 USB)
```

#### 연결 및 테스트 팁
- **Y분배 케이블 1번 (`PWR_SW`)**: 암(Female) 쪽을 메인보드 쪽 연장선에 연결하고, 수(Male) 2갈래 중 한쪽은 기존 연장 버튼에, 나머지 한쪽을 모듈 **CH1 출력(`V1`, `G1`)**에 연결합니다.
  - PC 켜기 신호를 보냈는데 반응이 없으면 **CH1 출력의 두 선(`+`/`-`)만 서로 바꿔** 꽂아보세요.
- **Y분배 케이블 2번 (`PWR_LED`)**: 암(Female) 쪽을 메인보드 쪽 연장선에 연결하고, 수(Male) 2갈래 중 한쪽은 기존 연장 버튼 LED에, 나머지 한쪽을 모듈 **CH2 입력(`IN2+`, `IN2-`)**에 연결합니다.
  - PC를 켰을 때 모듈 CH2 입력측 표시 LED가 켜지지 않으면 ① `+`/`-` 선을 바꿔 꽂아보고, ② 그래도 안 켜지면 `PWR_LED` 전압이 모듈 기준(3.6V)보다 낮기 때문이므로 PC 뒷면 USB 포트(전원 꺼질 때 같이 꺼지는 포트)의 **5V/GND**를 `CH2 입력`에 연결하세요.
- **노란 점퍼 캡**: 입력 GND와 출력 GND를 묶는(공통 접지) 점퍼라면 **완전 절연을 위해 2개 모두 뽑아두고 사용**합니다.

### 3-2. PC817 낱개 소자(4핀) + 330Ω 저항 직접 배선 시 (대안)

- **전원 켜기 (`PWR_SW` → `GPIO 26`)** (`PIN_PWR_SW_ACTIVE_LOW false`):
  ```text
  ESP32 GPIO 26 ──[ 330Ω ]──▶ PC817 #1 Pin 1 (Anode +)
  ESP32 GND     ─────────────▶ PC817 #1 Pin 2 (Cathode -)
  연장선 PWR_SW (+) ─────────▶ PC817 #1 Pin 4 (Collector)
  연장선 PWR_SW (-) ─────────▶ PC817 #1 Pin 3 (Emitter)
  ```
- **전원 상태 감지 (`PWR_LED` → `GPIO 27`)** (`PIN_PWR_LED_ACTIVE_LOW true`):
  ```text
  연장선 PWR_LED (+) ──[ 220~330Ω ]──▶ PC817 #2 Pin 1 (Anode +)
  연장선 PWR_LED (-) ────────────────▶ PC817 #2 Pin 2 (Cathode -)
  ESP32 GPIO 27 (INPUT_PULLUP) ──────▶ PC817 #2 Pin 4 (Collector)
  ESP32 GND                    ──────▶ PC817 #2 Pin 3 (Emitter)
  ```

---

## Step 4. 안드로이드 앱 빌드 및 홈 화면 위젯 설정

### 방법 A: GitHub Actions로 자동 APK 빌드 (Android Studio 설치 불필요)
1. 이 폴더를 본인 GitHub 저장소(Private 추천)에 push합니다.
2. GitHub 저장소 → **Actions** 탭 → **Build Remote PC Switch APK & Test Worker** 실행 완료 대기
3. 하단 **Artifacts**에서 `remote-pc-switch-debug-apk` 다운로드 → 스마트폰에 `app-debug.apk` 설치

### 방법 B: Android Studio에서 직접 빌드
1. Android Studio로 `E:\Project\U+ WOL app\android` 폴더 열기
2. 휴대폰 USB 디버깅 연결 후 **Run** 또는 **Build → Build APK(s)** 실행

### 앱 초기 설정 & 위젯 추가
1. 앱 실행 후 우측 상단 톱니바퀴(설정)에서 입력:
   - **Worker URL**: `https://uplus-wol-worker.xxx.workers.dev`
   - **APP_API_TOKEN**: Step 1에서 등록한 앱 전용 토큰
   - **Device ID**: `main-pc`
2. 안드로이드 홈 화면 빈 공간을 길게 눌러 **위젯 → Remote PC Switch 위젯** 추가
3. 이후에는 공유기 로그인이나 보안 코드 입력 없이 위젯의 **`켜기`** 버튼 한 번으로 바로 PC를 켤 수 있습니다.
