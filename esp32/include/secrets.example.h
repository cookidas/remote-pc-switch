#pragma once

// ============================================================================
// Copy this file to `esp32/include/secrets.h` and fill in your real values.
// `secrets.h` is ignored by Git so your Wi-Fi password and API token stay safe.
// ============================================================================

// --- 1. U+ 공유기 2.4GHz Wi-Fi 설정 (ESP32-WROOM-32는 2.4GHz만 지원) ---
#define WIFI_SSID             "YOUR_2.4GHZ_WIFI_SSID"
#define WIFI_PASSWORD         "YOUR_WIFI_PASSWORD"

// --- 2. Cloudflare Worker API 설정 ---
// 끝에 슬래시(/) 없이 입력하세요. 예: "https://remote-pc-switch.myname.workers.dev"
#define WORKER_BASE_URL       "https://remote-pc-switch.YOUR_SUBDOMAIN.workers.dev"
// `npx wrangler secret put DEVICE_API_TOKEN` 으로 등록한 ESP32 전용 토큰
#define DEVICE_API_TOKEN      "CHANGE_ME_DEVICE_API_TOKEN"
#define DEVICE_ID             "main-pc"
#define DEVICE_NAME           "My PC"

// --- 3. 동작 모드 선택 (켜기 방식 & 상태 감지 방식을 독립적으로 선택 가능) ---
#define WAKE_MODE_WOL         1   // 네트워크 WOL 매직 패킷 (추가 부품 없음, 유선 LAN 필요)
#define WAKE_MODE_GPIO        2   // F_PANEL PWR_SW (PC817 포토커플러 또는 릴레이 필수!)

#define STATUS_MODE_PING      1   // 내부망 ICMP Ping 체크 (Windows 방화벽 Ping 허용 필요)
#define STATUS_MODE_TCP       2   // 내부망 TCP 포트 체크 (예: 445 또는 3389)
#define STATUS_MODE_GPIO      3   // F_PANEL PWR_LED 감지 (PC817 포토커플러 필수!)

// 처음 보드 도착 직후 배선 없이 테스트할 때는 WOL + PING 추천,
// 연장 전원 버튼(PC817/릴레이) 연결 후에는 GPIO + GPIO 로 변경하세요!
#define WAKE_MODE             WAKE_MODE_WOL
#define STATUS_MODE           STATUS_MODE_PING

// --- 4. F_PANEL 하드웨어 핀 설정 (WAKE_MODE_GPIO / STATUS_MODE_GPIO 사용 시) ---
// 주의: 메인보드 PWR_SW / PWR_LED 에 ESP32 핀을 절대 직결하지 말고
// 반드시 PC817 포토커플러 또는 릴레이 모듈을 통해 전기적으로 절연하세요.
#define PIN_PWR_SW            26      // 출력 핀 (부팅 글리치 없는 안전 핀)
#define PIN_PWR_SW_ACTIVE_LOW false   // PC817/Active-High 릴레이: false, Active-Low 릴레이 모듈: true
#define PWR_SW_PULSE_MS       500     // PC 켜기용 짧게 누르기 (0.5초)
#define PWR_SW_SHUTDOWN_MS    1000    // PC 정상 종료용 누르기 (1.0초)
#define PWR_SW_FORCE_OFF_MS   5500    // 강제 종료용 길게 누르기 (5.5초)

#define PIN_PWR_LED_SENSE     27      // 입력 핀 (INPUT_PULLUP 사용)
#define PIN_PWR_LED_ACTIVE_LOW true   // PC817 연결 시 PC 켜짐 = LOW(true)

#define PIN_STATUS_LED        2       // ESP32-WROOM-32 온보드 파란 LED

// --- 5. 네트워크 WOL / Ping 설정 (WAKE_MODE_WOL 또는 STATUS_MODE_PING/TCP 사용 시) ---
// PC의 유선 LAN MAC 주소 (cmd에서 `getmac /v` 로 확인)
static const uint8_t TARGET_MAC[6] = {0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF};
// U+ 공유기 기본 대역은 보통 192.168.219.255 (모르면 255.255.255.255)
#define WOL_BROADCAST_IP      "192.168.219.255"
#define WOL_PORT              9

// U+ 공유기에서 고정 할당한 PC 내부 IP
#define PC_IP_ADDR            "192.168.219.100"
// STATUS_MODE_TCP 선택 시 확인할 포트 (Windows SMB: 445, 원격데스크톱: 3389)
#define PC_TCP_CHECK_PORT     445

// --- 6. 보안 / 폴링 세부 옵션 ---
// 기본값 false 유지 권장 (ca_certs.h 의 Root CA로 Cloudflare TLS 인증서 검증)
#define TLS_INSECURE_SKIP_VERIFY false
#define DEFAULT_POLL_INTERVAL_MS 5000
