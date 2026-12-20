CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  pc_online INTEGER NOT NULL DEFAULT 0,
  pc_last_checked_at INTEGER NOT NULL DEFAULT 0,
  esp_last_seen_at INTEGER NOT NULL DEFAULT 0,
  esp_mode TEXT,
  esp_ip TEXT,
  esp_rssi INTEGER,
  pending_command_id TEXT,
  pending_action TEXT,
  pending_requested_at INTEGER,
  last_command_at INTEGER,
  last_command_action TEXT,
  last_command_result TEXT,
  updated_at INTEGER NOT NULL DEFAULT 0
);
