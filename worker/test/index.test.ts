import { describe, expect, it } from "vitest";
import { handleRequest, type DeviceRow, type Env } from "../src/index";

class FakeD1Database {
  rows = new Map<string, DeviceRow>();
  writeCount = 0;
  readCount = 0;

  prepare(query: string) {
    const db = this;
    return {
      _params: [] as unknown[],
      bind(...params: unknown[]) {
        this._params = params;
        return this;
      },
      async first<T>() {
        db.readCount++;
        if (query.startsWith("SELECT * FROM devices WHERE id = ?")) {
          const id = this._params[0] as string;
          const row = db.rows.get(id);
          return (row ? { ...row } : null) as T | null;
        }
        throw new Error(`Unsupported query in first(): ${query}`);
      },
      async run() {
        db.writeCount++;
        const p = this._params;

        if (query.startsWith("INSERT INTO devices")) {
          if (query.includes("pending_command_id")) {
            const [id, name, pendingId, pendingAction, pendingAt, updatedAt] = p as [
              string,
              string,
              string,
              string,
              number,
              number,
            ];
            db.rows.set(id, {
              id,
              name,
              pc_online: 0,
              pc_last_checked_at: 0,
              esp_last_seen_at: 0,
              esp_mode: null,
              esp_ip: null,
              esp_rssi: null,
              pending_command_id: pendingId,
              pending_action: pendingAction,
              pending_requested_at: pendingAt,
              last_command_at: null,
              last_command_action: null,
              last_command_result: null,
              updated_at: updatedAt,
            });
          } else if (query.includes("last_command_at")) {
            const [id, name, pcOnline, pcChecked, espSeen, lastAt, lastAction, lastResult, updatedAt] = p as [
              string,
              string,
              number,
              number,
              number,
              number,
              string,
              string,
              number,
            ];
            db.rows.set(id, {
              id,
              name,
              pc_online: pcOnline,
              pc_last_checked_at: pcChecked,
              esp_last_seen_at: espSeen,
              esp_mode: null,
              esp_ip: null,
              esp_rssi: null,
              pending_command_id: null,
              pending_action: null,
              pending_requested_at: null,
              last_command_at: lastAt,
              last_command_action: lastAction,
              last_command_result: lastResult,
              updated_at: updatedAt,
            });
          } else {
            const [id, name, pcOnline, pcChecked, espSeen, espMode, espIp, espRssi, updatedAt] = p as [
              string,
              string,
              number,
              number,
              number,
              string | null,
              string | null,
              number | null,
              number,
            ];
            db.rows.set(id, {
              id,
              name,
              pc_online: pcOnline,
              pc_last_checked_at: pcChecked,
              esp_last_seen_at: espSeen,
              esp_mode: espMode,
              esp_ip: espIp,
              esp_rssi: espRssi,
              pending_command_id: null,
              pending_action: null,
              pending_requested_at: null,
              last_command_at: null,
              last_command_action: null,
              last_command_result: null,
              updated_at: updatedAt,
            });
          }
          return { success: true };
        }

        if (query.startsWith("UPDATE devices")) {
          if (query.includes("pending_command_id = ?")) {
            const [pendingId, pendingAction, pendingAt, updatedAt, id] = p as [
              string,
              string,
              number,
              number,
              string,
            ];
            const row = db.rows.get(id)!;
            row.pending_command_id = pendingId;
            row.pending_action = pendingAction;
            row.pending_requested_at = pendingAt;
            row.updated_at = updatedAt;
          } else if (query.includes("pending_command_id = NULL")) {
            const [
              pcOnline,
              pcChecked,
              espSeen,
              espMode,
              espIp,
              espRssi,
              lastAt,
              lastAction,
              lastResult,
              updatedAt,
              id,
            ] = p as [
              number,
              number,
              number,
              string | null,
              string | null,
              number | null,
              number | null,
              string | null,
              string | null,
              number,
              string,
            ];
            const row = db.rows.get(id)!;
            row.pc_online = pcOnline;
            row.pc_last_checked_at = pcChecked;
            row.esp_last_seen_at = espSeen;
            row.esp_mode = espMode ?? row.esp_mode;
            row.esp_ip = espIp ?? row.esp_ip;
            row.esp_rssi = espRssi ?? row.esp_rssi;
            row.pending_command_id = null;
            row.pending_action = null;
            row.pending_requested_at = null;
            row.last_command_at = lastAt;
            row.last_command_action = lastAction;
            row.last_command_result = lastResult;
            row.updated_at = updatedAt;
          } else if (query.includes("last_command_result = ?")) {
            const [pcOnline, espSeen, lastAt, lastAction, lastResult, updatedAt, id] = p as [
              number,
              number,
              number,
              string,
              string,
              number,
              string,
            ];
            const row = db.rows.get(id)!;
            row.pc_online = pcOnline;
            row.esp_last_seen_at = espSeen;
            row.last_command_at = lastAt;
            row.last_command_action = lastAction;
            row.last_command_result = lastResult;
            row.updated_at = updatedAt;
          } else {
            const [pcOnline, pcChecked, espSeen, espMode, espIp, espRssi, updatedAt, id] = p as [
              number,
              number,
              number,
              string | null,
              string | null,
              number | null,
              number,
              string,
            ];
            const row = db.rows.get(id)!;
            row.pc_online = pcOnline;
            row.pc_last_checked_at = pcChecked;
            row.esp_last_seen_at = espSeen;
            row.esp_mode = espMode ?? row.esp_mode;
            row.esp_ip = espIp ?? row.esp_ip;
            row.esp_rssi = espRssi ?? row.esp_rssi;
            row.updated_at = updatedAt;
          }
          return { success: true };
        }

        throw new Error(`Unsupported query in run(): ${query}`);
      },
    };
  }
}

function makeEnv(db: FakeD1Database): Env {
  return {
    DB: db as unknown as D1Database,
    APP_API_TOKEN: "app-secret-token-1234567890",
    DEVICE_API_TOKEN: "esp-secret-token-0987654321",
    DEFAULT_DEVICE_ID: "main-pc",
    DEFAULT_DEVICE_NAME: "My PC",
    ESP_OFFLINE_TIMEOUT_MS: "30000",
    WAKE_TTL_MS: "60000",
    ESP_POLL_INTERVAL_MS: "5000",
    ESP_HEARTBEAT_WRITE_MS: "10000",
  };
}

function makeReq(path: string, method = "GET", token?: string, body?: unknown): Request {
  const headers: Record<string, string> = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  return new Request(`https://example.workers.dev${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
}

describe("remote-pc-switch worker API", () => {
  it("allows unauthenticated health check", async () => {
    const db = new FakeD1Database();
    const res = await handleRequest(makeReq("/api/health"), makeEnv(db), 1000);
    expect(res.status).toBe(200);
    const data = await res.json();
    expect(data).toMatchObject({ ok: true, service: "remote-pc-switch" });
  });

  it("enforces separate tokens for app and ESP32 endpoints", async () => {
    const db = new FakeD1Database();
    const env = makeEnv(db);

    expect((await handleRequest(makeReq("/api/status"), env, 1000)).status).toBe(401);
    expect(
      (await handleRequest(makeReq("/api/status", "GET", env.DEVICE_API_TOKEN), env, 1000)).status,
    ).toBe(401);
    expect(
      (await handleRequest(makeReq("/api/esp/poll", "POST", env.APP_API_TOKEN, {}), env, 1000))
        .status,
    ).toBe(401);
    expect(
      (await handleRequest(makeReq("/api/wake", "POST", env.DEVICE_API_TOKEN, {}), env, 1000))
        .status,
    ).toBe(401);
  });

  it("runs complete poll -> wake -> dispatch once -> ack -> status lifecycle", async () => {
    const db = new FakeD1Database();
    const env = makeEnv(db);
    let now = 1_000_000;

    // 1. ESP32 initial poll reports PC OFF
    let res = await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, {
        pcOnline: false,
        mode: "gpio",
        rssi: -52,
        ip: "192.168.219.120",
      }),
      env,
      now,
    );
    expect(res.status).toBe(200);
    expect(await res.json()).toMatchObject({ ok: true, command: null, pollIntervalMs: 5000 });

    // 2. App checks status
    now += 2000;
    res = await handleRequest(makeReq("/api/status", "GET", env.APP_API_TOKEN), env, now);
    expect(await res.json()).toMatchObject({
      ok: true,
      pcOnline: false,
      espOnline: true,
      espMode: "gpio",
      pendingCommand: null,
    });

    // 3. App requests wake
    now += 1000;
    res = await handleRequest(makeReq("/api/wake", "POST", env.APP_API_TOKEN, {}), env, now);
    expect(res.status).toBe(202);
    const wakeData = (await res.json()) as { commandId: string; action: string };
    expect(wakeData.action).toBe("wake");

    // 4. ESP32 polls and receives command ONCE
    now += 3000;
    res = await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: false, mode: "gpio" }),
      env,
      now,
    );
    expect(await res.json()).toMatchObject({
      ok: true,
      command: { id: wakeData.commandId, action: "wake" },
    });

    // 5. Next poll should NOT re-dispatch the same command
    now += 5000;
    res = await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: false, mode: "gpio" }),
      env,
      now,
    );
    expect(await res.json()).toMatchObject({ ok: true, command: null });

    // 6. ESP32 sends ACK and reports PC ON
    now += 1000;
    res = await handleRequest(
      makeReq("/api/esp/ack", "POST", env.DEVICE_API_TOKEN, {
        commandId: wakeData.commandId,
        action: "wake",
        success: true,
        status: "pulsed_pwr_sw",
        pcOnline: true,
      }),
      env,
      now,
    );
    expect(res.status).toBe(200);

    // 7. App sees PC ON and last command result
    res = await handleRequest(makeReq("/api/status", "GET", env.APP_API_TOKEN), env, now + 500);
    expect(await res.json()).toMatchObject({
      ok: true,
      pcOnline: true,
      espOnline: true,
      lastCommandAction: "wake",
      lastCommandResult: "pulsed_pwr_sw",
    });
  });

  it("expires stale wake commands after WAKE_TTL_MS so offline ESP32 will not randomly boot PC later", async () => {
    const db = new FakeD1Database();
    const env = makeEnv(db);
    let now = 2_000_000;

    await handleRequest(makeReq("/api/wake", "POST", env.APP_API_TOKEN, {}), env, now);

    // ESP32 comes back 2 minutes later (> 60s TTL)
    now += 120_000;
    const pollRes = await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: false, mode: "wol" }),
      env,
      now,
    );
    expect(await pollRes.json()).toMatchObject({ ok: true, command: null });

    const statusRes = await handleRequest(
      makeReq("/api/status", "GET", env.APP_API_TOKEN),
      env,
      now + 1000,
    );
    expect(await statusRes.json()).toMatchObject({
      pendingCommand: null,
      lastCommandResult: "expired",
    });
  });

  it("throttles redundant D1 writes when state is unchanged within ESP_HEARTBEAT_WRITE_MS", async () => {
    const db = new FakeD1Database();
    const env = makeEnv(db);
    let now = 3_000_000;

    // Initial insert = 1 write
    await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: false, mode: "wol" }),
      env,
      now,
    );
    expect(db.writeCount).toBe(1);

    // 5 seconds later, unchanged -> 0 additional writes
    now += 5000;
    await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: false, mode: "wol" }),
      env,
      now,
    );
    expect(db.writeCount).toBe(1);

    // 10 seconds since last write -> heartbeat write fires
    now += 5000;
    await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: false, mode: "wol" }),
      env,
      now,
    );
    expect(db.writeCount).toBe(2);

    // State change after only 2s -> immediate write
    now += 2000;
    await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: true, mode: "wol" }),
      env,
      now,
    );
    expect(db.writeCount).toBe(3);
  });

  it("marks ESP32 offline when heartbeat exceeds ESP_OFFLINE_TIMEOUT_MS", async () => {
    const db = new FakeD1Database();
    const env = makeEnv(db);
    const t0 = 4_000_000;

    await handleRequest(
      makeReq("/api/esp/poll", "POST", env.DEVICE_API_TOKEN, { pcOnline: false }),
      env,
      t0,
    );

    const statusRes = await handleRequest(
      makeReq("/api/status", "GET", env.APP_API_TOKEN),
      env,
      t0 + 31_000,
    );
    expect(await statusRes.json()).toMatchObject({ espOnline: false });
  });

  it("supports shutdown and force_off commands and rejects unknown actions", async () => {
    const db = new FakeD1Database();
    const env = makeEnv(db);

    const badRes = await handleRequest(
      makeReq("/api/command", "POST", env.APP_API_TOKEN, { action: "explode" }),
      env,
      5_000_000,
    );
    expect(badRes.status).toBe(400);

    const shutdownRes = await handleRequest(
      makeReq("/api/command", "POST", env.APP_API_TOKEN, { action: "shutdown" }),
      env,
      5_000_000,
    );
    expect(shutdownRes.status).toBe(202);
    expect(await shutdownRes.json()).toMatchObject({ ok: true, action: "shutdown" });

    const okRes = await handleRequest(
      makeReq("/api/command", "POST", env.APP_API_TOKEN, { action: "force_off" }),
      env,
      5_000_500,
    );
    expect(okRes.status).toBe(202);
    expect(await okRes.json()).toMatchObject({ ok: true, action: "force_off" });
  });
});
