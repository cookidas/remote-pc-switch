#include <Arduino.h>
#include <ArduinoJson.h>
#include <HTTPClient.h>
#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <WiFiUdp.h>
#include <esp_idf_version.h>
#include <esp_task_wdt.h>
#include <time.h>

#if __has_include("secrets.h")
#include "secrets.h"
#else
#error "Missing esp32/include/secrets.h! Copy secrets.example.h to secrets.h and fill in your credentials."
#endif

#include "ca_certs.h"

#if STATUS_MODE == STATUS_MODE_PING
#include <lwip/inet.h>
#include <lwip/ip_addr.h>
#include <ping/ping_sock.h>
#endif

#ifndef PWR_SW_SHUTDOWN_MS
#define PWR_SW_SHUTDOWN_MS 1000
#endif

namespace {

constexpr uint32_t WDT_TIMEOUT_SEC = 30;
constexpr uint32_t HTTP_TIMEOUT_MS = 8000;
constexpr uint32_t WIFI_RETRY_INTERVAL_MS = 5000;

WiFiUDP gUdp;
uint32_t gPollIntervalMs = DEFAULT_POLL_INTERVAL_MS;
uint32_t gLastPollMs = 0;
uint32_t gLastWifiAttemptMs = 0;
bool gTimeSynced = false;

const char* getModeLabel() {
#if WAKE_MODE == WAKE_MODE_GPIO && STATUS_MODE == STATUS_MODE_GPIO
  return "gpio";
#elif WAKE_MODE == WAKE_MODE_GPIO
  return "gpio_wake";
#elif STATUS_MODE == STATUS_MODE_GPIO
  return "wol_led";
#else
  return "wol";
#endif
}

void setPowerSwitchState(bool pressed) {
  const int activeLevel = PIN_PWR_SW_ACTIVE_LOW ? LOW : HIGH;
  const int inactiveLevel = PIN_PWR_SW_ACTIVE_LOW ? HIGH : LOW;
  digitalWrite(PIN_PWR_SW, pressed ? activeLevel : inactiveLevel);
}

void blinkLed(uint8_t times, uint16_t onMs = 60, uint16_t offMs = 60) {
  for (uint8_t i = 0; i < times; i++) {
    digitalWrite(PIN_STATUS_LED, HIGH);
    delay(onMs);
    digitalWrite(PIN_STATUS_LED, LOW);
    if (i + 1 < times) {
      delay(offMs);
    }
  }
}

void initWatchdog() {
#if ESP_IDF_VERSION_MAJOR >= 5
  esp_task_wdt_config_t wdtConfig = {
      .timeout_ms = WDT_TIMEOUT_SEC * 1000,
      .idle_core_mask = 0,
      .trigger_panic = true,
  };
  esp_task_wdt_deinit();
  esp_task_wdt_init(&wdtConfig);
  esp_task_wdt_add(nullptr);
#else
  esp_task_wdt_init(WDT_TIMEOUT_SEC, true);
  esp_task_wdt_add(nullptr);
#endif
}

void syncNtpTime() {
  if (gTimeSynced) return;
  configTime(9 * 3600, 0, "pool.ntp.org", "time.cloudflare.com", "time.google.com");
  Serial.print("[NTP] Syncing time");
  const uint32_t start = millis();
  while (millis() - start < 10000) {
    esp_task_wdt_reset();
    time_t now = time(nullptr);
    if (now > 1700000000) {
      gTimeSynced = true;
      Serial.println(" OK");
      return;
    }
    Serial.print(".");
    delay(250);
  }
  Serial.println(" timeout (will retry later)");
}

void ensureWifiConnected() {
  if (WiFi.status() == WL_CONNECTED) {
    if (!gTimeSynced) {
      syncNtpTime();
    }
    return;
  }

  const uint32_t now = millis();
  if (gLastWifiAttemptMs != 0 && now - gLastWifiAttemptMs < WIFI_RETRY_INTERVAL_MS) {
    return;
  }
  gLastWifiAttemptMs = now;

  Serial.printf("[WiFi] Connecting to %s ...\n", WIFI_SSID);
  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(true);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  const uint32_t start = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - start < 12000) {
    esp_task_wdt_reset();
    delay(250);
  }

  if (WiFi.status() == WL_CONNECTED) {
    Serial.printf("[WiFi] Connected! IP=%s RSSI=%d dBm\n",
                  WiFi.localIP().toString().c_str(),
                  WiFi.RSSI());
    blinkLed(2, 80, 80);
    syncNtpTime();
  } else {
    Serial.println("[WiFi] Connect failed, will retry...");
  }
}

#if STATUS_MODE == STATUS_MODE_PING
struct PingContext {
  volatile bool replied = false;
  volatile bool done = false;
};

void onPingSuccess(esp_ping_handle_t hdl, void* args) {
  auto* ctx = static_cast<PingContext*>(args);
  ctx->replied = true;
}

void onPingEnd(esp_ping_handle_t hdl, void* args) {
  auto* ctx = static_cast<PingContext*>(args);
  ctx->done = true;
}

bool checkPcViaPing() {
  ip_addr_t targetAddr;
  memset(&targetAddr, 0, sizeof(targetAddr));
  if (!ipaddr_aton(PC_IP_ADDR, &targetAddr)) {
    Serial.printf("[PING] Invalid PC_IP_ADDR: %s\n", PC_IP_ADDR);
    return false;
  }
  IP_SET_TYPE_VAL(targetAddr, IPADDR_TYPE_V4);

  PingContext ctx;
  esp_ping_config_t config = ESP_PING_DEFAULT_CONFIG();
  config.target_addr = targetAddr;
  config.count = 2;
  config.interval_ms = 250;
  config.timeout_ms = 800;

  esp_ping_callbacks_t cbs = {};
  cbs.on_ping_success = onPingSuccess;
  cbs.on_ping_end = onPingEnd;
  cbs.cb_args = &ctx;

  esp_ping_handle_t pingHandle = nullptr;
  if (esp_ping_new_session(&config, &cbs, &pingHandle) != ESP_OK) {
    return false;
  }

  esp_ping_start(pingHandle);
  const uint32_t start = millis();
  while (!ctx.done && millis() - start < 2500) {
    esp_task_wdt_reset();
    delay(20);
  }
  esp_ping_stop(pingHandle);
  esp_ping_delete_session(pingHandle);
  return ctx.replied;
}
#endif

#if STATUS_MODE == STATUS_MODE_TCP
bool checkPcViaTcp() {
  WiFiClient probe;
  const bool connected = probe.connect(PC_IP_ADDR, PC_TCP_CHECK_PORT, 900);
  if (connected) {
    probe.stop();
  }
  return connected;
}
#endif

#if STATUS_MODE == STATUS_MODE_GPIO
bool checkPcViaGpioLed() {
  // Majority vote over 5 samples (100ms) to filter electrical noise
  int onVotes = 0;
  const int activeLevel = PIN_PWR_LED_ACTIVE_LOW ? LOW : HIGH;
  for (int i = 0; i < 5; i++) {
    if (digitalRead(PIN_PWR_LED_SENSE) == activeLevel) {
      onVotes++;
    }
    delay(20);
  }
  return onVotes >= 3;
}
#endif

bool isPcOnline() {
#if STATUS_MODE == STATUS_MODE_GPIO
  return checkPcViaGpioLed();
#elif STATUS_MODE == STATUS_MODE_TCP
  return checkPcViaTcp();
#else
  return checkPcViaPing();
#endif
}

bool sendWolMagicPacket() {
  uint8_t packet[102];
  memset(packet, 0xFF, 6);
  for (int i = 0; i < 16; i++) {
    memcpy(packet + 6 + (i * 6), TARGET_MAC, 6);
  }

  IPAddress broadcastIp;
  if (!broadcastIp.fromString(WOL_BROADCAST_IP)) {
    broadcastIp = IPAddress(255, 255, 255, 255);
  }

  bool anySent = false;
  for (int attempt = 0; attempt < 3; attempt++) {
    if (gUdp.beginPacket(broadcastIp, WOL_PORT)) {
      const size_t written = gUdp.write(packet, sizeof(packet));
      if (gUdp.endPacket() && written == sizeof(packet)) {
        anySent = true;
      }
    }
    delay(40);
  }
  Serial.printf("[WOL] Magic packet broadcast to %s:%d -> %s\n",
                broadcastIp.toString().c_str(),
                WOL_PORT,
                anySent ? "OK" : "FAILED");
  return anySent;
}

void pulsePowerSwitch(uint32_t durationMs) {
  Serial.printf("[GPIO] Pulsing PWR_SW (GPIO%d) for %lu ms\n",
                PIN_PWR_SW,
                static_cast<unsigned long>(durationMs));
  setPowerSwitchState(true);
  const uint32_t start = millis();
  while (millis() - start < durationMs) {
    esp_task_wdt_reset();
    delay(25);
  }
  setPowerSwitchState(false);
  Serial.println("[GPIO] PWR_SW released");
}

void configureTlsClient(WiFiClientSecure& client) {
#if TLS_INSECURE_SKIP_VERIFY
  client.setInsecure();
#else
  client.setCACert(CLOUDFLARE_ROOT_CA_BUNDLE);
#endif
}

bool postJson(const String& path, const String& payload, String& responseBody, int& statusCode) {
  WiFiClientSecure tlsClient;
  configureTlsClient(tlsClient);

  HTTPClient http;
  const String fullUrl = String(WORKER_BASE_URL) + path;
  if (!http.begin(tlsClient, fullUrl)) {
    Serial.printf("[HTTP] begin() failed for %s\n", fullUrl.c_str());
    statusCode = -1;
    return false;
  }

  http.setTimeout(HTTP_TIMEOUT_MS);
  http.addHeader("Content-Type", "application/json");
  http.addHeader("Authorization", String("Bearer ") + DEVICE_API_TOKEN);

  statusCode = http.POST(payload);
  if (statusCode > 0) {
    responseBody = http.getString();
  } else {
    Serial.printf("[HTTP] POST %s failed: %s\n", path.c_str(), http.errorToString(statusCode).c_str());
  }
  http.end();
  return statusCode >= 200 && statusCode < 300;
}

void sendAck(const String& commandId,
             const String& action,
             bool success,
             const String& status,
             const String& message,
             bool pcOnline) {
  JsonDocument doc;
  doc["deviceId"] = DEVICE_ID;
  doc["commandId"] = commandId;
  doc["action"] = action;
  doc["success"] = success;
  doc["status"] = status;
  if (message.length() > 0) {
    doc["message"] = message;
  }
  doc["pcOnline"] = pcOnline;

  String body;
  serializeJson(doc, body);

  String resp;
  int code = 0;
  if (postJson("/api/esp/ack", body, resp, code)) {
    Serial.printf("[ACK] Reported status=%s (HTTP %d)\n", status.c_str(), code);
  } else {
    Serial.printf("[ACK] Failed to report status=%s (HTTP %d)\n", status.c_str(), code);
  }
}

void executeCommand(const String& commandId, const String& action, bool currentPcOnline) {
  Serial.printf("[CMD] Executing id=%s action=%s (pcOnline=%s)\n",
                commandId.c_str(),
                action.c_str(),
                currentPcOnline ? "true" : "false");

  blinkLed(3, 50, 50);

#if WAKE_MODE == WAKE_MODE_GPIO
  if (action == "wake") {
    // Safety interlock: NEVER pulse PWR_SW if PC is already ON!
    if (currentPcOnline) {
      Serial.println("[SAFE] PC is already ON; skipping PWR_SW pulse to prevent shutdown.");
      sendAck(commandId, action, true, "skipped_already_on", "PC is already ON", true);
      return;
    }
    pulsePowerSwitch(PWR_SW_PULSE_MS);
    delay(400);
    const bool afterOnline = isPcOnline();
    sendAck(commandId, action, true, "pulsed_pwr_sw", "", afterOnline);
    return;
  }

  if (action == "shutdown") {
    // Safety interlock: NEVER pulse PWR_SW for shutdown if PC is already OFF!
    if (!currentPcOnline) {
      Serial.println("[SAFE] PC is already OFF; skipping shutdown pulse to prevent power-on.");
      sendAck(commandId, action, true, "skipped_already_off", "PC is already OFF", false);
      return;
    }
    pulsePowerSwitch(PWR_SW_SHUTDOWN_MS);
    delay(400);
    const bool afterOnline = isPcOnline();
    sendAck(commandId, action, true, "shutdown_pwr_sw", "", afterOnline);
    return;
  }

  if (action == "force_off") {
    // Safety interlock: skip force_off if PC is already OFF
    if (!currentPcOnline) {
      Serial.println("[SAFE] PC is already OFF; skipping force_off pulse.");
      sendAck(commandId, action, true, "skipped_already_off", "PC is already OFF", false);
      return;
    }
    pulsePowerSwitch(PWR_SW_FORCE_OFF_MS);
    delay(500);
    const bool afterOnline = isPcOnline();
    sendAck(commandId, action, true, "forced_off_pwr_sw", "", afterOnline);
    return;
  }

  sendAck(commandId, action, false, "unknown_action", action, currentPcOnline);
#else
  if (action == "wake") {
    const bool ok = sendWolMagicPacket();
    sendAck(commandId,
            action,
            ok,
            ok ? "sent_wol" : "wol_failed",
            ok ? "" : "UDP broadcast failed",
            currentPcOnline);
    return;
  }

  if (action == "shutdown" || action == "force_off") {
    sendAck(commandId,
            action,
            false,
            "unsupported_in_wol_mode",
            "Switch WAKE_MODE to WAKE_MODE_GPIO for power off",
            currentPcOnline);
    return;
  }

  sendAck(commandId, action, false, "unknown_action", action, currentPcOnline);
#endif
}

void pollWorker() {
  static int lastLoggedPcState = -1;
  const bool pcOnline = isPcOnline();
  if (lastLoggedPcState != (pcOnline ? 1 : 0)) {
    lastLoggedPcState = pcOnline ? 1 : 0;
    Serial.printf("[STATE] PC is now %s (%s)\n", pcOnline ? "ONLINE" : "OFFLINE", PC_IP_ADDR);
  }

  JsonDocument reqDoc;
  reqDoc["deviceId"] = DEVICE_ID;
  reqDoc["name"] = DEVICE_NAME;
  reqDoc["pcOnline"] = pcOnline;
  reqDoc["mode"] = getModeLabel();
  reqDoc["rssi"] = WiFi.RSSI();
  reqDoc["ip"] = WiFi.localIP().toString();

  String payload;
  serializeJson(reqDoc, payload);

  String respBody;
  int statusCode = 0;
  if (!postJson("/api/esp/poll", payload, respBody, statusCode)) {
    return;
  }

  JsonDocument respDoc;
  const DeserializationError err = deserializeJson(respDoc, respBody);
  if (err) {
    Serial.printf("[POLL] JSON parse error: %s\n", err.c_str());
    return;
  }

  if (respDoc["pollIntervalMs"].is<uint32_t>()) {
    const uint32_t nextInterval = respDoc["pollIntervalMs"].as<uint32_t>();
    if (nextInterval >= 2000 && nextInterval <= 60000) {
      gPollIntervalMs = nextInterval;
    }
  }

  if (!respDoc["command"].isNull()) {
    const String cmdId = respDoc["command"]["id"] | "";
    const String action = respDoc["command"]["action"] | "wake";
    if (cmdId.length() > 0) {
      executeCommand(cmdId, action, pcOnline);
    }
  }
}

}  // namespace

void setup() {
  // CRITICAL: Set PWR_SW to inactive BEFORE configuring pin as OUTPUT
  // so an ESP32 reboot/power outage never triggers the PC power button.
  setPowerSwitchState(false);
  pinMode(PIN_PWR_SW, OUTPUT);
  setPowerSwitchState(false);

  pinMode(PIN_PWR_LED_SENSE, INPUT_PULLUP);
  pinMode(PIN_STATUS_LED, OUTPUT);
  digitalWrite(PIN_STATUS_LED, LOW);

  Serial.begin(115200);
  delay(300);
  Serial.println();
  Serial.println("=== Remote PC Switch (ESP32) ===");
  Serial.printf("Device ID: %s | Mode: %s\n", DEVICE_ID, getModeLabel());

  initWatchdog();
  ensureWifiConnected();
}

void loop() {
  esp_task_wdt_reset();
  ensureWifiConnected();

  if (WiFi.status() == WL_CONNECTED) {
    const uint32_t now = millis();
    if (gLastPollMs == 0 || now - gLastPollMs >= gPollIntervalMs) {
      gLastPollMs = now;
      pollWorker();
    }
  }

  delay(100);
}
