export interface Env {
  DB: D1Database;
  APP_API_TOKEN: string;
  DEVICE_API_TOKEN: string;
  DEFAULT_DEVICE_ID?: string;
  DEFAULT_DEVICE_NAME?: string;
  ESP_OFFLINE_TIMEOUT_MS?: string;
  WAKE_TTL_MS?: string;
  ESP_POLL_INTERVAL_MS?: string;
  ESP_HEARTBEAT_WRITE_MS?: string;
}

export type CommandAction = "wake" | "shutdown" | "force_off";

export interface DeviceRow {
  id: string;
  name: string;
  pc_online: number;
  pc_last_checked_at: number;
  esp_last_seen_at: number;
  esp_mode: string | null;
  esp_ip: string | null;
  esp_rssi: number | null;
  pending_command_id: string | null;
  pending_action: string | null;
  pending_requested_at: number | null;
  last_command_at: number | null;
  last_command_action: string | null;
  last_command_result: string | null;
  updated_at: number;
}

const VALID_ACTIONS = new Set<CommandAction>(["wake", "shutdown", "force_off"]);
const DEVICE_ID_REGEX = /^[a-zA-Z0-9_-]{1,64}$/;

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
}

function parsePositiveInt(value: string | undefined, fallback: number): number {
  if (!value) return fallback;
  const parsed = Number.parseInt(value, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback;
}

function sanitizeDeviceId(raw: unknown, fallback: string): string | null {
  if (raw === undefined || raw === null || raw === "") {
    return fallback;
  }
  if (typeof raw !== "string" || !DEVICE_ID_REGEX.test(raw)) {
    return null;
  }
  return raw;
}

async function timingSafeTokenEqual(provided: string, expected: string): Promise<boolean> {
  if (!expected) return false;
  const encoder = new TextEncoder();
  const [hashA, hashB] = await Promise.all([
    crypto.subtle.digest("SHA-256", encoder.encode(provided)),
    crypto.subtle.digest("SHA-256", encoder.encode(expected)),
  ]);
  const bytesA = new Uint8Array(hashA);
  const bytesB = new Uint8Array(hashB);
  let diff = 0;
  for (let i = 0; i < bytesA.length; i++) {
    diff |= bytesA[i] ^ bytesB[i];
  }
  return diff === 0;
}

async function authorizeBearer(request: Request, expectedToken: string | undefined): Promise<boolean> {
  if (!expectedToken || expectedToken.trim().length < 8) {
    return false;
  }
  const auth = request.headers.get("Authorization");
  if (!auth || !auth.startsWith("Bearer ")) {
    return false;
  }
  const provided = auth.slice("Bearer ".length).trim();
  if (!provided) return false;
  return timingSafeTokenEqual(provided, expectedToken);
}

async function readJsonBody<T extends Record<string, unknown>>(request: Request): Promise<T | null> {
  const contentLength = request.headers.get("Content-Length");
  if (contentLength === "0") {
    return {} as T;
  }
  const text = await request.text();
  if (!text.trim()) {
    return {} as T;
  }
  try {
    const parsed = JSON.parse(text);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as T;
    }
    return null;
  } catch {
    return null;
  }
}

async function getDevice(db: D1Database, deviceId: string): Promise<DeviceRow | null> {
  return db.prepare("SELECT * FROM devices WHERE id = ?").bind(deviceId).first<DeviceRow>();
}

function getConfig(env: Env) {
  return {
    defaultDeviceId: env.DEFAULT_DEVICE_ID || "main-pc",
    defaultDeviceName: env.DEFAULT_DEVICE_NAME || "My PC",
    espOfflineTimeoutMs: parsePositiveInt(env.ESP_OFFLINE_TIMEOUT_MS, 30_000),
    wakeTtlMs: parsePositiveInt(env.WAKE_TTL_MS, 60_000),
    espPollIntervalMs: parsePositiveInt(env.ESP_POLL_INTERVAL_MS, 5_000),
    espHeartbeatWriteMs: parsePositiveInt(env.ESP_HEARTBEAT_WRITE_MS, 10_000),
  };
}

async function handleStatus(request: Request, env: Env, now: number): Promise<Response> {
  if (!(await authorizeBearer(request, env.APP_API_TOKEN))) {
    return json({ ok: false, error: "unauthorized" }, 401);
  }

  const cfg = getConfig(env);
  const url = new URL(request.url);
  const deviceId = sanitizeDeviceId(url.searchParams.get("deviceId"), cfg.defaultDeviceId);
  if (!deviceId) {
    return json({ ok: false, error: "invalid_device_id" }, 400);
  }

  const row = await getDevice(env.DB, deviceId);
  if (!row) {
    return json({
      ok: true,
      deviceId,
      name: cfg.defaultDeviceName,
      pcOnline: false,
      espOnline: false,
      espMode: null,
      espRssi: null,
      espIp: null,
      espLastSeenAt: 0,
      pcLastCheckedAt: 0,
      pendingCommand: null,
      lastCommandAt: null,
      lastCommandAction: null,
      lastCommandResult: null,
      serverTime: now,
    });
  }

  const espOnline = row.esp_last_seen_at > 0 && now - row.esp_last_seen_at <= cfg.espOfflineTimeoutMs;
  const hasValidPending =
    Boolean(row.pending_command_id) &&
    Boolean(row.pending_action) &&
    row.pending_requested_at !== null &&
    now - row.pending_requested_at <= cfg.wakeTtlMs;

  return json({
    ok: true,
    deviceId: row.id,
    name: row.name,
    pcOnline: row.pc_online === 1,
    espOnline,
    espMode: row.esp_mode,
    espRssi: row.esp_rssi,
    espIp: row.esp_ip,
    espLastSeenAt: row.esp_last_seen_at,
    pcLastCheckedAt: row.pc_last_checked_at,
    pendingCommand: hasValidPending
      ? {
          id: row.pending_command_id,
          action: row.pending_action,
          requestedAt: row.pending_requested_at,
          expiresAt: (row.pending_requested_at ?? now) + cfg.wakeTtlMs,
        }
      : null,
    lastCommandAt: row.last_command_at,
    lastCommandAction: row.last_command_action,
    lastCommandResult: row.last_command_result,
    serverTime: now,
  });
}

async function handleQueueCommand(
  request: Request,
  env: Env,
  now: number,
  forcedAction?: CommandAction,
): Promise<Response> {
  if (!(await authorizeBearer(request, env.APP_API_TOKEN))) {
    return json({ ok: false, error: "unauthorized" }, 401);
  }

  const body = await readJsonBody<{ deviceId?: string; action?: string }>(request);
  if (!body) {
    return json({ ok: false, error: "invalid_json" }, 400);
  }

  const cfg = getConfig(env);
  const deviceId = sanitizeDeviceId(body.deviceId, cfg.defaultDeviceId);
  if (!deviceId) {
    return json({ ok: false, error: "invalid_device_id" }, 400);
  }

  const rawAction = forcedAction ?? body.action ?? "wake";
  if (typeof rawAction !== "string" || !VALID_ACTIONS.has(rawAction as CommandAction)) {
    return json({ ok: false, error: "invalid_action" }, 400);
  }
  const action = rawAction as CommandAction;

  const existing = await getDevice(env.DB, deviceId);
  const commandId = crypto.randomUUID();

  if (!existing) {
    await env.DB.prepare(
      `INSERT INTO devices (
        id, name, pc_online, pc_last_checked_at, esp_last_seen_at,
        pending_command_id, pending_action, pending_requested_at, updated_at
      ) VALUES (?, ?, 0, 0, 0, ?, ?, ?, ?)`,
    )
      .bind(deviceId, cfg.defaultDeviceName, commandId, action, now, now)
      .run();
  } else {
    await env.DB.prepare(
      `UPDATE devices
       SET pending_command_id = ?, pending_action = ?, pending_requested_at = ?, updated_at = ?
       WHERE id = ?`,
    )
      .bind(commandId, action, now, now, deviceId)
      .run();
  }

  const espOnline =
    existing !== null &&
    existing.esp_last_seen_at > 0 &&
    now - existing.esp_last_seen_at <= cfg.espOfflineTimeoutMs;

  return json(
    {
      ok: true,
      deviceId,
      commandId,
      action,
      espOnline,
      pcOnline: existing ? existing.pc_online === 1 : false,
      expiresAt: now + cfg.wakeTtlMs,
      serverTime: now,
    },
    202,
  );
}

async function handleEspPoll(request: Request, env: Env, now: number): Promise<Response> {
  if (!(await authorizeBearer(request, env.DEVICE_API_TOKEN))) {
    return json({ ok: false, error: "unauthorized" }, 401);
  }

  const body = await readJsonBody<{
    deviceId?: string;
    name?: string;
    pcOnline?: boolean;
    mode?: string;
    rssi?: number;
    ip?: string;
  }>(request);

  if (!body) {
    return json({ ok: false, error: "invalid_json" }, 400);
  }

  const cfg = getConfig(env);
  const deviceId = sanitizeDeviceId(body.deviceId, cfg.defaultDeviceId);
  if (!deviceId) {
    return json({ ok: false, error: "invalid_device_id" }, 400);
  }

  const pcOnlineInt = body.pcOnline === true ? 1 : 0;
  const espMode = typeof body.mode === "string" ? body.mode.slice(0, 32) : null;
  const espIp = typeof body.ip === "string" ? body.ip.slice(0, 45) : null;
  const espRssi =
    typeof body.rssi === "number" && Number.isFinite(body.rssi) ? Math.round(body.rssi) : null;
  const deviceName =
    typeof body.name === "string" && body.name.trim().length > 0
      ? body.name.trim().slice(0, 64)
      : cfg.defaultDeviceName;

  const existing = await getDevice(env.DB, deviceId);

  if (!existing) {
    await env.DB.prepare(
      `INSERT INTO devices (
        id, name, pc_online, pc_last_checked_at, esp_last_seen_at,
        esp_mode, esp_ip, esp_rssi, updated_at
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind(deviceId, deviceName, pcOnlineInt, now, now, espMode, espIp, espRssi, now)
      .run();

    return json({
      ok: true,
      command: null,
      pollIntervalMs: cfg.espPollIntervalMs,
      serverTime: now,
    });
  }

  const hasPending = Boolean(existing.pending_command_id && existing.pending_action);
  const pendingExpired =
    hasPending &&
    (existing.pending_requested_at === null || now - existing.pending_requested_at > cfg.wakeTtlMs);
  const validPending = hasPending && !pendingExpired;

  const commandToDispatch = validPending
    ? {
        id: existing.pending_command_id as string,
        action: existing.pending_action as CommandAction,
      }
    : null;

  const stateChanged =
    existing.pc_online !== pcOnlineInt ||
    (espMode !== null && existing.esp_mode !== espMode) ||
    (espIp !== null && existing.esp_ip !== espIp);
  const heartbeatDue = now - existing.esp_last_seen_at >= cfg.espHeartbeatWriteMs;

  if (validPending || pendingExpired) {
    const expiredResult = pendingExpired ? "expired" : existing.last_command_result;
    const expiredAction = pendingExpired ? existing.pending_action : existing.last_command_action;
    const expiredAt = pendingExpired ? now : existing.last_command_at;

    await env.DB.prepare(
      `UPDATE devices
       SET pc_online = ?,
           pc_last_checked_at = ?,
           esp_last_seen_at = ?,
           esp_mode = COALESCE(?, esp_mode),
           esp_ip = COALESCE(?, esp_ip),
           esp_rssi = COALESCE(?, esp_rssi),
           pending_command_id = NULL,
           pending_action = NULL,
           pending_requested_at = NULL,
           last_command_at = ?,
           last_command_action = ?,
           last_command_result = ?,
           updated_at = ?
       WHERE id = ?`,
    )
      .bind(
        pcOnlineInt,
        now,
        now,
        espMode,
        espIp,
        espRssi,
        expiredAt,
        expiredAction,
        expiredResult,
        now,
        deviceId,
      )
      .run();
  } else if (stateChanged || heartbeatDue) {
    await env.DB.prepare(
      `UPDATE devices
       SET pc_online = ?,
           pc_last_checked_at = ?,
           esp_last_seen_at = ?,
           esp_mode = COALESCE(?, esp_mode),
           esp_ip = COALESCE(?, esp_ip),
           esp_rssi = COALESCE(?, esp_rssi),
           updated_at = ?
       WHERE id = ?`,
    )
      .bind(pcOnlineInt, now, now, espMode, espIp, espRssi, now, deviceId)
      .run();
  }

  return json({
    ok: true,
    command: commandToDispatch,
    pollIntervalMs: cfg.espPollIntervalMs,
    serverTime: now,
  });
}

async function handleEspAck(request: Request, env: Env, now: number): Promise<Response> {
  if (!(await authorizeBearer(request, env.DEVICE_API_TOKEN))) {
    return json({ ok: false, error: "unauthorized" }, 401);
  }

  const body = await readJsonBody<{
    deviceId?: string;
    commandId?: string;
    action?: string;
    success?: boolean;
    status?: string;
    message?: string;
    pcOnline?: boolean;
  }>(request);

  if (!body) {
    return json({ ok: false, error: "invalid_json" }, 400);
  }

  const cfg = getConfig(env);
  const deviceId = sanitizeDeviceId(body.deviceId, cfg.defaultDeviceId);
  if (!deviceId) {
    return json({ ok: false, error: "invalid_device_id" }, 400);
  }

  const action =
    typeof body.action === "string" && VALID_ACTIONS.has(body.action as CommandAction)
      ? body.action
      : "wake";

  let resultText = "ok";
  if (typeof body.status === "string" && body.status.trim()) {
    resultText = body.status.trim().slice(0, 64);
  } else if (body.success === false) {
    resultText = "error";
  }
  if (typeof body.message === "string" && body.message.trim()) {
    resultText = `${resultText}: ${body.message.trim()}`.slice(0, 160);
  }

  const existing = await getDevice(env.DB, deviceId);
  const pcOnlineInt =
    typeof body.pcOnline === "boolean"
      ? body.pcOnline
        ? 1
        : 0
      : existing
        ? existing.pc_online
        : 0;

  if (!existing) {
    await env.DB.prepare(
      `INSERT INTO devices (
        id, name, pc_online, pc_last_checked_at, esp_last_seen_at,
        last_command_at, last_command_action, last_command_result, updated_at
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind(deviceId, cfg.defaultDeviceName, pcOnlineInt, now, now, now, action, resultText, now)
      .run();
  } else {
    await env.DB.prepare(
      `UPDATE devices
       SET pc_online = ?,
           esp_last_seen_at = ?,
           last_command_at = ?,
           last_command_action = ?,
           last_command_result = ?,
           updated_at = ?
       WHERE id = ?`,
    )
      .bind(pcOnlineInt, now, now, action, resultText, now, deviceId)
      .run();
  }

  return json({ ok: true, serverTime: now });
}

export async function handleRequest(
  request: Request,
  env: Env,
  now: number = Date.now(),
): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  const method = request.method.toUpperCase();

  if (method === "GET" && path === "/api/health") {
    return json({ ok: true, service: "remote-pc-switch", serverTime: now });
  }

  if (method === "GET" && path === "/api/status") {
    return handleStatus(request, env, now);
  }

  if (method === "POST" && path === "/api/wake") {
    return handleQueueCommand(request, env, now, "wake");
  }

  if (method === "POST" && path === "/api/command") {
    return handleQueueCommand(request, env, now);
  }

  if (method === "POST" && path === "/api/esp/poll") {
    return handleEspPoll(request, env, now);
  }

  if (method === "POST" && path === "/api/esp/ack") {
    return handleEspAck(request, env, now);
  }

  return json({ ok: false, error: "not_found" }, 404);
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    return handleRequest(request, env);
  },
};
