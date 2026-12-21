/**
 * 站点/玩家 D1 精确计数器回归测试（2026-12-18）。
 * 跑法：node tools/report-endpoint/site-counters.test.mjs
 *
 * 风险：触发器/唯一键口径漂移会导致玩家数、日活、访客数重复计数或 /players 与 /site/stats 静默截断。
 */
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import worker from "./worker.js";

const MIGRATION = readFileSync(new URL("./migrations/0003_site_counters.sql", import.meta.url), "utf8");
const TOKEN = "test-report-token-never-printed";
let checks = 0;
let last = "";
function expect(cond, label) {
  last = label;
  if (!cond) throw new Error(`site-counters.test 失败：${label}（已过 ${checks} 项）`);
  checks += 1;
}

function makeD1() {
  const db = new DatabaseSync(":memory:");
  db.exec(MIGRATION);
  const prepare = (sql) => {
    const stmt = db.prepare(sql);
    let args = [];
    const api = {
      bind(...a) { args = a; return api; },
      async first() { return stmt.get(...args) ?? null; },
      async all() { return { results: stmt.all(...args) }; },
      async run() { const info = stmt.run(...args); return { success: true, meta: { changes: info.changes } }; },
    };
    return api;
  };
  return {
    prepare,
    async batch(stmts) {
      db.exec("BEGIN");
      try {
        for (const s of stmts) await s.run();
        db.exec("COMMIT");
      } catch (err) {
        try { db.exec("ROLLBACK"); } catch { /* 已回滚 */ }
        throw err;
      }
    },
  };
}

function makeR2() {
  const store = new Map();
  const counters = { list: 0, head: 0, get: 0, put: 0 };
  const r2 = {
    store, counters,
    async head(key) { counters.head += 1; return store.has(key) ? { key, size: store.get(key).size } : null; },
    async get(key) {
      counters.get += 1;
      const obj = store.get(key);
      if (!obj) return null;
      return {
        body: obj.body,
        size: obj.size,
        text: async () => obj.body,
        json: async () => JSON.parse(obj.body),
      };
    },
    async put(key, value, opts) {
      counters.put += 1;
      const body = typeof value === "string" ? value : String(value);
      store.set(key, { body, size: new TextEncoder().encode(body).length, uploaded: new Date(), httpMetadata: opts?.httpMetadata || null });
    },
    async list({ prefix = "", cursor, limit = 1000 } = {}) {
      counters.list += 1;
      const all = [...store.entries()].filter(([k]) => k.startsWith(prefix))
        .map(([key, v]) => ({ key, size: v.size, uploaded: v.uploaded }));
      const from = cursor ? Number(cursor) : 0;
      const slice = all.slice(from, from + limit);
      const truncated = from + limit < all.length;
      return { objects: slice, truncated, cursor: truncated ? String(from + limit) : undefined, delimitedPrefixes: [] };
    },
  };
  return r2;
}

const today = new Date().toISOString().slice(0, 10);
const origin = "https://37ng17fp2m9rvc3zot7.traesite.cn";

function makeEnv(db, bucket, kv = { get: async () => null, put: async () => {} }) {
  return { REPORT_TOKEN: TOKEN, REPORTS: kv, TELEMETRY: bucket, TELEMETRY_DB: db };
}

// 1. 触发器唯一键口径
{
  const db = makeD1();
  const run = (sql, ...args) => db.prepare(sql).bind(...args).run();
  await run("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)", "a".repeat(64), "2026-12-10");
  await run("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)", "a".repeat(64), "2026-12-10");
  await run("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)", "2026-12-10", "a".repeat(64));
  await run("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)", "2026-12-10", "a".repeat(64));
  await run("INSERT OR IGNORE INTO site_visitors (id, first_day) VALUES (?, ?)", "v".repeat(32), "2026-12-10");
  await run("INSERT OR IGNORE INTO site_visitors (id, first_day) VALUES (?, ?)", "v".repeat(32), "2026-12-10");
  await run("INSERT OR IGNORE INTO site_downloaders (id, first_day) VALUES (?, ?)", "d".repeat(32), "2026-12-10");
  await run("INSERT OR IGNORE INTO site_downloaders (id, first_day) VALUES (?, ?)", "d".repeat(32), "2026-12-10");
  const totals = Object.fromEntries((await db.prepare("SELECT key, value FROM site_totals").all()).results.map((r) => [r.key, r.value]));
  const daily = await db.prepare("SELECT new_players, dau FROM site_daily WHERE day = ?").bind("2026-12-10").first();
  expect(totals.players === 1 && totals.visitors === 1 && totals.downloaders === 1, "唯一键去重：玩家/访客/下载各只累加一次");
  expect(daily.new_players === 1 && daily.dau === 1, "日新增玩家与日活各只累加一次");
}

// 2. 心跳登记 + /players D1 快路径 + /site/hit + /site/stats + D1 故障回退
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const presence = async (id) => worker.fetch(new Request("https://eratw.example/report", {
    method: "POST",
    headers: { "x-eratw-token": TOKEN, "x-eratw-report-name": `p-${id}.txt` },
    body: JSON.stringify({ kind: "player-presence", id }),
  }), env, {});
  const idA = "1".repeat(64);
  const idB = "2".repeat(64);
  const r1 = await presence(idA);
  expect(r1.status === 200, "presence 正常 200");
  await presence(idA);
  await presence(idB);
  const totals = await db.prepare("SELECT value FROM site_totals WHERE key = 'players'").first();
  const daily = await db.prepare("SELECT new_players, dau FROM site_daily WHERE day = ?").bind(today).first();
  expect(totals.value === 2 && daily.new_players === 2 && daily.dau === 2, "presence 重试不重复计数，D1 精确累计");

  r2.counters.list = 0;
  const badge = await (await worker.fetch(new Request("https://eratw.example/players"), env, {})).json();
  const raw = await (await worker.fetch(new Request("https://eratw.example/players/raw"), env, {})).json();
  expect(badge.message === "2" && raw.players === 2 && raw.active_today === 2 && raw.truncated === false,
    "/players 与 /players/raw 走 D1 精确读数");
  expect(r2.counters.list === 0, "/players D1 路径不发 R2 list");

  const hit = (kind, id) => worker.fetch(new Request("https://eratw.example/site/hit", {
    method: "POST",
    headers: { Origin: origin, "content-type": "text/plain" },
    body: JSON.stringify({ kind, id }),
  }), env, {});
  await hit("view", "a".repeat(32));
  await hit("view", "a".repeat(32));
  await hit("view", "b".repeat(32));
  await hit("download", "a".repeat(32));
  await hit("download", "a".repeat(32));
  const st = await (await worker.fetch(new Request("https://eratw.example/site/stats"), env, {})).json();
  expect(st.site.visitors === 2 && st.site.downloaders === 1, "site/hit 累计访客/下载人 D1 去重精确");
  expect(st.site.today_views === 2 && st.site.today_downloads === 1, "today views/downloads 仍来自 rollup");
  expect(st.players.total === 2 && st.players.today_new === 2 && st.players.today_active === 2 &&
    st.players.today_new_active === 2, "/site/stats D1 玩家口径一致");
  expect(st.players.days.length === 14 && st.players.days[13].day === today, "14 日曲线完整升序");
  expect(st.players.truncated === false && st.players.active_truncated === false && st.site.truncated === false,
    "D1 路径不产生静默截断标记");
  expect(st.players.retained_from === today, "retained_from 取最早有日活的 UTC 日");

  // D1 故障：/players 与 /site/stats 回退 R2 不 500
  const brokenDb = { prepare() { throw new Error("d1 down"); } };
  r2.store.set(`player/${"c".repeat(64)}`, { body: today, size: 10, uploaded: new Date() });
  r2.store.set(`active/${today}/${"c".repeat(64)}`, { body: "1", size: 1, uploaded: new Date() });
  const brokenEnv = makeEnv(brokenDb, r2);
  const fallbackBadge = await worker.fetch(new Request("https://eratw.example/players/raw"), brokenEnv, {});
  const fallbackRaw = await fallbackBadge.json();
  expect(fallbackBadge.status === 200 && fallbackRaw.players === 3, "D1 故障时 /players 回退 R2 列举");
  const fallbackStats = await worker.fetch(new Request("https://eratw.example/site/stats"), brokenEnv, {});
  const fallbackStatsBody = await fallbackStats.json();
  expect(fallbackStats.status === 200 && fallbackStatsBody.players.total === 3, "D1 故障时 /site/stats 回退 R2");
}

console.log(`site-counters.test 通过 ${checks} checks`);