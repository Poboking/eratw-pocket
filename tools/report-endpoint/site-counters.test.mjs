/**
 * 站点/玩家 D1 精确计数器回归测试（2026-12-18；2026-12-21 改为 D1 单一读面 + R2 账本 + 对账）。
 * 跑法：node tools/report-endpoint/site-counters.test.mjs
 *
 * 契约：R2 是不可变账本（player/ first_day、active/<day>/），D1 是唯一读面；
 * presence 写 D1 失败重试一次仍失败回 503；Cron 对账把账本里漏掉的 D1 行补回。
 */
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import worker from "./worker.js";

const MIGRATION = readFileSync(new URL("./migrations/0003_site_counters.sql", import.meta.url), "utf8");
const FUNNEL_MIGRATION = readFileSync(new URL("./migrations/0002_funnel_counts.sql", import.meta.url), "utf8");
const IDX_MIGRATION = readFileSync(new URL("./migrations/0004_site_active_id_index.sql", import.meta.url), "utf8");
const TOKEN = "test-report-token-never-printed";
let checks = 0;
function expect(cond, label) {
  if (!cond) throw new Error(`site-counters.test 失败：${label}（已过 ${checks} 项）`);
  checks += 1;
}

function makeD1() {
  const db = new DatabaseSync(":memory:");
  db.exec(MIGRATION);
  db.exec(FUNNEL_MIGRATION);
  let failAll = false;
  let batchFailuresLeft = 0;
  const prepare = (sql) => {
    const stmt = db.prepare(sql);
    let args = [];
    const api = {
      bind(...a) { args = a; return api; },
      async first() {
        if (failAll) throw new Error("d1 down");
        return stmt.get(...args) ?? null;
      },
      async all() {
        if (failAll) throw new Error("d1 down");
        return { results: stmt.all(...args) };
      },
      async run() {
        if (failAll) throw new Error("d1 down");
        const info = stmt.run(...args);
        return { success: true, meta: { changes: info.changes } };
      },
    };
    return api;
  };
  return {
    raw: db,
    prepare,
    setFail(flag) { failAll = flag; },
    setBatchFail(n) { batchFailuresLeft = n; },
    async batch(stmts) {
      if (failAll) throw new Error("d1 down");
      if (batchFailuresLeft > 0) {
        batchFailuresLeft -= 1;
        throw new Error("d1 batch down");
      }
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
  let failList = false;
  const r2 = {
    store, counters,
    setFailList(flag) { failList = !!flag; },
    async head(key) { counters.head += 1; return store.has(key) ? { key, size: store.get(key).size } : null; },
    async get(key) {
      counters.get += 1;
      const obj = store.get(key);
      if (!obj) return null;
      return {
        body: obj.body,
        size: obj.size,
        uploaded: obj.uploaded,
        text: async () => obj.body,
        json: async () => JSON.parse(obj.body),
      };
    },
    async put(key, value, opts) {
      counters.put += 1;
      const body = typeof value === "string" ? value : String(value);
      store.set(key, { body, size: new TextEncoder().encode(body).length, uploaded: new Date(), httpMetadata: opts?.httpMetadata || null });
    },
    async delete(key) {
      store.delete(key);
    },
    async list({ prefix = "", cursor, limit = 1000 } = {}) {
      counters.list += 1;
      if (failList) throw new Error("r2 list down");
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
const dayAgo = (n) => {
  const d = new Date(`${today}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() - n);
  return d.toISOString().slice(0, 10);
};
const origin = "https://37ng17fp2m9rvc3zot7.traesite.cn";

function makeEnv(db, bucket, kv = { get: async () => null, put: async () => {} }) {
  return { REPORT_TOKEN: TOKEN, REPORTS: kv, TELEMETRY: bucket, TELEMETRY_DB: db };
}

function presenceCall(env, id) {
  return worker.fetch(new Request("https://eratw.example/report", {
    method: "POST",
    headers: { "x-eratw-token": TOKEN, "x-eratw-report-name": `p-${id}.txt` },
    body: JSON.stringify({ kind: "player-presence", id }),
  }), env, {});
}

// 1. 触发器唯一键口径
{
  const db = makeD1();
  const run = (sql, ...args) => db.raw.prepare(sql).run(...args);
  run("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)", "a".repeat(64), "2026-12-10");
  run("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)", "a".repeat(64), "2026-12-10");
  run("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)", "2026-12-10", "a".repeat(64));
  run("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)", "2026-12-10", "a".repeat(64));
  run("INSERT OR IGNORE INTO site_visitors (id, first_day) VALUES (?, ?)", "v".repeat(32), "2026-12-10");
  run("INSERT OR IGNORE INTO site_visitors (id, first_day) VALUES (?, ?)", "v".repeat(32), "2026-12-10");
  run("INSERT OR IGNORE INTO site_downloaders (id, first_day) VALUES (?, ?)", "d".repeat(32), "2026-12-10");
  run("INSERT OR IGNORE INTO site_downloaders (id, first_day) VALUES (?, ?)", "d".repeat(32), "2026-12-10");
  const totals = Object.fromEntries(db.raw.prepare("SELECT key, value FROM site_totals").all().map((r) => [r.key, r.value]));
  const daily = db.raw.prepare("SELECT new_players, dau FROM site_daily WHERE day = ?").get("2026-12-10");
  expect(totals.players === 1 && totals.visitors === 1 && totals.downloaders === 1, "唯一键去重：玩家/访客/下载各只累加一次");
  expect(daily.new_players === 1 && daily.dau === 1, "日新增玩家与日活各只累加一次");
}

// 2. 心跳登记 + D1 单读面 + /site/hit + /site/stats
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const idA = "1".repeat(64);
  const idB = "2".repeat(64);
  const r1 = await presenceCall(env, idA);
  expect(r1.status === 200, "presence 正常 200");
  await presenceCall(env, idA);
  await presenceCall(env, idB);
  const totals = db.raw.prepare("SELECT value FROM site_totals WHERE key = 'players'").get();
  const daily = db.raw.prepare("SELECT new_players, dau FROM site_daily WHERE day = ?").get(today);
  expect(totals.value === 2 && daily.new_players === 2 && daily.dau === 2, "presence 重试不重复计数，D1 精确累计");

  r2.counters.list = 0;
  r2.counters.get = 0;
  const badge = await (await worker.fetch(new Request("https://eratw.example/players"), env, {})).json();
  const raw = await (await worker.fetch(new Request("https://eratw.example/players/raw"), env, {})).json();
  expect(badge.message === "2" && raw.players === 2 && raw.active_today === 2 && raw.truncated === false,
    "/players 与 /players/raw 走 D1 精确读数");
  expect(r2.counters.list === 0 && r2.counters.get === 0, "/players 单读 D1，不碰 R2");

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
    st.players.today_new_active === 2, "/site/stats D1 玩家口径一致（new_active 复用 new_players）");
  expect(st.players.days.length === 14 && st.players.days[13].day === today, "14 日曲线完整升序");
  expect(st.players.truncated === false && st.players.active_truncated === false && st.site.truncated === false,
    "D1 读面固定不截断字段形状不变");
  expect(st.players.retained_from === today, "retained_from 取最早有日活的 UTC 日");
  const todayRow = st.players.days[13];
  expect(todayRow.dau === todayRow.new_players && todayRow.new_active === todayRow.new_players,
    "窗口内每天 new_active === new_players（同一 batch 同源写入）");

  // D1 batch 第一次失败 → 同请求重试一次成功，presence 照常 200 且计数入库。
  const idC = "3".repeat(64);
  db.setBatchFail(1);
  const retryOk = await presenceCall(env, idC);
  expect(retryOk.status === 200, "D1 batch 抖动一次：同请求重试成功，presence 200");
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'players'").get().value === 3,
    "重试成功后 D1 玩家数补齐到 3");

  // D1 batch 连续两次失败 → 503，但 R2 账本已写；恢复后客户端重发即补齐。
  const idD = "4".repeat(64);
  db.setBatchFail(2);
  const failed = await presenceCall(env, idD);
  expect(failed.status === 503, "D1 连续两次失败：presence 如实回 503（客户端下个冷启/回前台重试）");
  expect(r2.store.has(`player/${idD}`) && r2.store.has(`active/${today}/${idD}`),
    "D1 失败时 R2 不可变账本已先写（对账依据不丢）");
  expect(!db.raw.prepare("SELECT 1 AS one FROM site_players WHERE id = ?").get(idD), "D1 暂无该玩家行");
  const rec = await presenceCall(env, idD);
  expect(rec.status === 200 && (await rec.json()).new === false, "D1 恢复后重发 200（R2 已存在 ⇒ new=false）");
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'players'").get().value === 4 &&
    db.raw.prepare("SELECT dau FROM site_daily WHERE day = ?").get(today).dau === 4,
    "重发后 D1 补齐到 4");

  // 老玩家的 first_day 取自 R2 账本 body，而不是“今天”：跨日重试不制造假新增。
  const idOld = "5".repeat(64);
  const oldFirstDay = dayAgo(5);
  r2.store.set(`player/${idOld}`, { body: oldFirstDay, size: 10, uploaded: new Date() });
  const oldPing = await presenceCall(env, idOld);
  expect(oldPing.status === 200 && (await oldPing.json()).new === false, "账本里已有对象 ⇒ new=false");
  expect(db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idOld)?.first_day === oldFirstDay,
    "老玩家 first_day 取账本 body 的真值，不写今天");
  expect(db.raw.prepare("SELECT new_players FROM site_daily WHERE day = ?").get(today).new_players === 4,
    "老玩家回访不抬高今日新增（today.new_players 仍为 4）");
}

// 3. D1 故障：读面按 R2 账本兜底；账本也读不到才降级 unknown / 503；绑定缺失仍 503
{
  const r2 = makeR2();
  const idFallback = "c".repeat(64);
  r2.store.set(`player/${idFallback}`, { body: today, size: 10, uploaded: new Date() });
  r2.store.set(`active/${today}/${idFallback}`, { body: "1", size: 1, uploaded: new Date() });
  const brokenDb = { prepare() { throw new Error("d1 down"); } };
  const brokenEnv = makeEnv(brokenDb, r2);
  r2.counters.list = 0;
  const badgeRes = await worker.fetch(new Request("https://eratw.example/players"), brokenEnv, {});
  const badge = await badgeRes.json();
  expect(badgeRes.status === 200 && badge.message === "1" && badge.color === "brightgreen" &&
    badge.cacheSeconds === 60, "D1 故障：/players 按 R2 账本兜底出真实数（短缓存）");
  const activeBadge = await (await worker.fetch(new Request("https://eratw.example/players?metric=active"), brokenEnv, {})).json();
  expect(activeBadge.label === "active today" && activeBadge.message === "1" && activeBadge.color === "blue",
    "D1 故障：active 徽章同样按账本兜底");
  const rawRes = await worker.fetch(new Request("https://eratw.example/players/raw"), brokenEnv, {});
  const raw = await rawRes.json();
  expect(rawRes.status === 200 && raw.players === 1 && raw.active_today === 1 && raw.truncated === false,
    "D1 故障：/players/raw 按账本兜底返回真实读数");
  expect(r2.counters.list > 0, "D1 故障时兜底会列举 R2 账本一次");

  // 账本也没有快照基线：/site/stats 不拿 0 冒充历史 -> 503
  const statsRes = await worker.fetch(new Request("https://eratw.example/site/stats"), brokenEnv, {});
  expect(statsRes.status === 503, "D1 故障且无 last-good 快照：/site/stats 如实 503");

  const r2NoList = makeR2();
  r2NoList.setFailList(true);
  const noListEnv = makeEnv(brokenDb, r2NoList);
  const noListBadge = await (await worker.fetch(new Request("https://eratw.example/players"), noListEnv, {})).json();
  expect(noListBadge.message === "unknown" && noListBadge.color === "lightgrey" && noListBadge.cacheSeconds === 60,
    "D1 与 R2 list 同时故障：徽章才降级 unknown");
  const noListRaw = await worker.fetch(new Request("https://eratw.example/players/raw"), noListEnv, {});
  expect(noListRaw.status === 503, "D1 与 R2 list 同时故障：raw 如实 503");

  const noDbEnv = { ...makeEnv(null, r2) };
  const noDbRaw = await worker.fetch(new Request("https://eratw.example/players/raw"), noDbEnv, {});
  expect(noDbRaw.status === 503, "TELEMETRY_DB 未绑定：raw 503");
  const noDbStats = await worker.fetch(new Request("https://eratw.example/site/stats"), noDbEnv, {});
  expect(noDbStats.status === 503, "TELEMETRY_DB 未绑定：/site/stats 503");
  const noDbPresence = await presenceCall(noDbEnv, "6".repeat(64));
  expect(noDbPresence.status === 503, "TELEMETRY_DB 未绑定：presence 503（不静默漏记）");
}

// 4. retained_from 之前的日子 dau / new_active 回 null，不能把 0 当真实读数
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const oldDay = dayAgo(10);
  const retDay = dayAgo(3);
  db.raw.prepare("INSERT INTO site_daily (day, new_players, dau) VALUES (?, ?, ?)").run(oldDay, 5, 0);
  db.raw.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)").run("a".repeat(64), retDay);
  db.raw.prepare("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)").run(retDay, "a".repeat(64));
  const st = await (await worker.fetch(new Request("https://eratw.example/site/stats"), env, {})).json();
  const oldEntry = st.players.days.find((d) => d.day === oldDay);
  const retEntry = st.players.days.find((d) => d.day === retDay);
  expect(oldEntry && oldEntry.new_players === 5 && oldEntry.dau === null && oldEntry.new_active === null,
    "retained_from 之前：new_players 保留，dau/new_active 回 null");
  expect(retEntry && retEntry.dau === 1 && retEntry.new_active === 1, "retained_from 当日起有真实日活");
  expect(st.players.retained_from === retDay, "retained_from 取首个 dau > 0 的 UTC 日");
  expect(st.players.peak_dau === 1 && st.players.peak_day === retDay, "峰值不把 pre-retention 的 0 算进去");
  const gapEntry = st.players.days.find((d) => d.day === today);
  expect(gapEntry && gapEntry.dau === 0 && gapEntry.new_players === 0 && gapEntry.new_active === 0,
    "retained_from 之后缺行的日子是真实 0，回 0 而非 null");
}

// 5. Cron 对账：账本有、D1 没有的行按账本补齐（含真实 first_day），重复跑幂等，只增不删
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const idToday = "7".repeat(64);
  const idYest = "8".repeat(64);
  const idOld = "9".repeat(64);
  const idDormant = "b".repeat(64);
  const yest = dayAgo(1);
  const oldBody = dayAgo(7);
  r2.store.set(`player/${idToday}`, { body: today, size: 10, uploaded: new Date() });
  r2.store.set(`active/${today}/${idToday}`, { body: "1", size: 1, uploaded: new Date() });
  r2.store.set(`player/${idYest}`, { body: dayAgo(5), size: 10, uploaded: new Date() });
  r2.store.set(`active/${yest}/${idYest}`, { body: "1", size: 1, uploaded: new Date() });
  r2.store.set(`player/${idOld}`, { body: oldBody, size: 10, uploaded: new Date() });
  r2.store.set(`active/${oldBody}/${idOld}`, { body: "1", size: 1, uploaded: new Date() });
  // 保留期内的 D1 丢行玩家：有 player/ 账本、无任何 active 键，只能靠 UTC0 的玩家总数对账补回。
  r2.store.set(`player/${idDormant}`, { body: yest, size: 10, uploaded: new Date() });
  const atHour = (h) => new Date(`${today}T${String(h).padStart(2, "0")}:17:00Z`).getTime();

  await worker.scheduled({ scheduledTime: atHour(5) }, env, {});
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'players'").get().value === 2,
    "每小时对账：今天+昨天的漏行补齐，玩家总数=2");
  expect(db.raw.prepare("SELECT dau FROM site_daily WHERE day = ?").get(today).dau === 1 &&
    db.raw.prepare("SELECT dau FROM site_daily WHERE day = ?").get(yest).dau === 1,
    "今天与昨天日活补齐为 1");
  expect(db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idYest)?.first_day === dayAgo(5),
    "昨天漏的活跃 id 用账本 body 的 first_day 入 site_players（不写成昨天）");
  expect(db.raw.prepare("SELECT new_players FROM site_daily WHERE day = ?").get(today).new_players === 1 &&
    db.raw.prepare("SELECT new_players FROM site_daily WHERE day = ?").get(yest).new_players === 0,
    "new_players 落在真实首登日：今天=1、昨天=0");
  expect(db.raw.prepare("SELECT 1 AS one FROM site_players WHERE id = ?").get(idOld) === undefined,
    "小时轮不跑玩家总数对账（idOld 仍缺）");
  expect(db.raw.prepare("SELECT 1 AS one FROM site_players WHERE id = ?").get(idDormant) === undefined,
    "没有 active 键的休眠丢行玩家小时轮碰不到，留给 UTC0 总数对账");

  await worker.scheduled({ scheduledTime: atHour(0) }, env, {});
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'players'").get().value === 4,
    "UTC 0 点轮：玩家总数差集补齐到 4（含休眠丢行玩家）");
  expect(db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idOld)?.first_day === oldBody,
    "缺失玩家按账本 body 恢复真实 first_day");
  expect(db.raw.prepare("SELECT new_players FROM site_daily WHERE day = ?").get(oldBody).new_players === 1 &&
    db.raw.prepare("SELECT dau FROM site_daily WHERE day = ?").get(oldBody).dau === 0,
    "首登日早于 retained_from：只补 new_players，不伪造部分日活");
  expect(!db.raw.prepare("SELECT 1 AS one FROM site_active WHERE day = ? AND id = ?").get(oldBody, idOld),
    "首登日早于 retained_from：不插入首日 site_active 行");
  const retainedNow = db.raw.prepare("SELECT MIN(day) AS d FROM site_daily WHERE dau > 0").get().d;
  expect(retainedNow === yest, "retained_from 不被 pre-retention 玩家的补齐往前拽");
  expect(db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idDormant)?.first_day === yest &&
    db.raw.prepare("SELECT 1 AS one FROM site_active WHERE day = ? AND id = ?").get(yest, idDormant),
  "首登日在 retained_from 之内：连带补回首日 site_active 行");
  expect(db.raw.prepare("SELECT new_players, dau FROM site_daily WHERE day = ?").get(yest).new_players === 1 &&
    db.raw.prepare("SELECT new_players, dau FROM site_daily WHERE day = ?").get(yest).dau === 2,
    "连带补齐的触发连累加：昨天 new_players=1、dau=2");

  const snapshot = () => JSON.stringify({
    totals: db.raw.prepare("SELECT key, value FROM site_totals ORDER BY key").all(),
    daily: db.raw.prepare("SELECT day, new_players, dau FROM site_daily ORDER BY day").all(),
    players: db.raw.prepare("SELECT id, first_day FROM site_players ORDER BY id").all(),
    active: db.raw.prepare("SELECT day, id FROM site_active ORDER BY day, id").all(),
  });
  const before = snapshot();
  await worker.scheduled({ scheduledTime: atHour(0) }, env, {});
  expect(snapshot() === before, "重复对账幂等：计数不翻倍、行不重复");

  // 只增不删：R2 账本键被删（模拟生命周期）导致 D1 多于 R2 时，对账不删 D1 行。
  r2.store.delete(`active/${today}/${idToday}`);
  await worker.scheduled({ scheduledTime: atHour(6) }, env, {});
  expect(snapshot() === before, "D1 多于 R2 时只告警不删，既有读数原样保留");
}

// 6. 防御性兜底：账本 body 损坏 / D1 缺行或值损坏，不拿 0 或今天冒充真相
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const fixedUploaded = new Date(`${dayAgo(4)}T12:00:00Z`);
  const todayNew = () =>
    (db.raw.prepare("SELECT new_players FROM site_daily WHERE day = ?").get(today) || { new_players: 0 }).new_players;

  // (a) body 损坏 + D1 已有 first_day ⇒ 优先沿用 D1 记录，不抬今日新增
  const idKnown = "c".repeat(64);
  const knownFirst = dayAgo(6);
  r2.store.set(`player/${idKnown}`, { body: "corrupted", size: 9, uploaded: fixedUploaded });
  db.raw.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)").run(idKnown, knownFirst);
  const knownPing = await presenceCall(env, idKnown);
  expect(knownPing.status === 200 && (await knownPing.json()).new === false,
    "账本 body 损坏但 D1 有记录：presence 仍 200 且不算新玩家");
  expect(db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idKnown).first_day === knownFirst,
    "损坏账本优先沿用 D1 已有 first_day");
  const knownAfter = db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idKnown).first_day;
  expect(knownAfter === knownFirst && todayNew() === 0, "已有老玩家的损坏账本不抬高今日新增");
  const activeKnown = db.raw.prepare("SELECT COUNT(*) AS n FROM site_active WHERE day = ? AND id = ?").get(today, idKnown).n;
  expect(activeKnown === 1 && db.raw.prepare("SELECT dau FROM site_daily WHERE day = ?").get(today).dau === 1,
    "破损账本的老玩家今日活跃照常计数");

  // (b) body 损坏 + D1 无记录 ⇒ 回退 R2 对象 uploaded 日期，首登日记在旧日
  const idFresh = "d".repeat(64);
  r2.store.set(`player/${idFresh}`, { body: "", size: 0, uploaded: fixedUploaded });
  const freshPing = await presenceCall(env, idFresh);
  expect(freshPing.status === 200 && (await freshPing.json()).new === false,
    "D1 无记录、账本 body 损坏：presence 仍 200，按老玩家处理");
  expect(db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idFresh)?.first_day === dayAgo(4),
    "损坏账本无 D1 记录时回退 R2 uploaded 日期（不是今天）");
  expect(db.raw.prepare("SELECT new_players FROM site_daily WHERE day = ?").get(dayAgo(4)).new_players === 1 &&
    todayNew() === 0, "兜底首登日的 new_players 记在 uploaded 旧日，不记今天");

  // (c) body 损坏且 D1 无记录、uploaded 也缺失 ⇒ 才回退调用方兜底日（不 500）
  const idGone = "e".repeat(64);
  r2.store.set(`player/${idGone}`, { body: "bad", size: 3, uploaded: undefined });
  const gonePing = await presenceCall(env, idGone);
  expect(gonePing.status === 200 &&
    db.raw.prepare("SELECT first_day FROM site_players WHERE id = ?").get(idGone)?.first_day === today,
  "三者皆无（D1 无记录、无 uploaded）才退回兜底日，不 500");

  // (d) site_totals 缺行 ⇒ /site/stats 如实 503，不拿 0 冒充
  const dbMissing = makeD1();
  dbMissing.raw.prepare("DELETE FROM site_totals WHERE key = 'players'").run();
  const missingRes = await worker.fetch(new Request("https://eratw.example/site/stats"), makeEnv(dbMissing, makeR2()), {});
  expect(missingRes.status === 503, "site_totals 缺必要计数行：/site/stats 如实 503");

  // (e) site_totals 值损坏（非数字文本）⇒ 徽章 unknown、raw 503、/site/stats 503
  const dbBadValue = makeD1();
  dbBadValue.raw.prepare("UPDATE site_totals SET value = 'oops' WHERE key = 'players'").run();
  const badBadge = await (await worker.fetch(
    new Request("https://eratw.example/players"), makeEnv(dbBadValue, makeR2()), {},
  )).json();
  expect(badBadge.message === "unknown" && badBadge.cacheSeconds === 60,
    "site_totals 值损坏：徽章降级 unknown（不显示 0）");
  const badRaw = await worker.fetch(new Request("https://eratw.example/players/raw"), makeEnv(dbBadValue, makeR2()), {});
  expect(badRaw.status === 503, "site_totals 值损坏：/players/raw 如实 503");
  const badStats = await worker.fetch(new Request("https://eratw.example/site/stats"), makeEnv(dbBadValue, makeR2()), {});
  expect(badStats.status === 503, "site_totals 值损坏：/site/stats 如实 503");
}

// 7. D1 故障时的 /site/stats R2 账本降级重建（保留快照历史 + 当日 R2 账本实时数）
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const idA = "a".repeat(64);
  const idB = "b".repeat(64);
  const idC = "c".repeat(64);
  const idOld = "d".repeat(64);
  await presenceCall(env, idA);
  await presenceCall(env, idB);
  await presenceCall(env, idC);
  const oldDay = dayAgo(2);
  db.raw.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)").run(idOld, oldDay);
  db.raw.prepare("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)").run(oldDay, idOld);
  r2.store.set(`player/${idOld}`, { body: oldDay, size: 10, uploaded: new Date(`${dayAgo(4)}T12:00:00Z`) });
  r2.store.set(`active/${oldDay}/${idOld}`, { body: "1", size: 1, uploaded: new Date() });
  const hit = (kind, id) => worker.fetch(new Request("https://eratw.example/site/hit", {
    method: "POST",
    headers: { Origin: origin, "content-type": "text/plain" },
    body: JSON.stringify({ kind, id }),
  }), env, {});
  const visitorId = "e".repeat(32);
  await hit("view", visitorId);
  await hit("download", visitorId);

  const primaryRes = await worker.fetch(new Request("https://eratw.example/site/stats"), env, {});
  const primary = await primaryRes.json();
  expect(primaryRes.status === 200 && primary.players.total === 4 && primary.players.today_new === 3 &&
    primary.players.today_active === 3 && primary.site.visitors === 1 && primary.site.downloaders === 1,
  "D1 健康：/site/stats 正常读数并落 last-good 基线");
  expect(r2.store.has("site/last-good-stats.json"), "D1 健康构建后写入 site/last-good-stats.json 快照");

  // 模拟断供窗内：新玩家只落 R2 账本（D1 写失败），然后 D1 整面不可读
  const idOffline = "f".repeat(64);
  r2.store.set(`player/${idOffline}`, { body: today, size: 10, uploaded: new Date() });
  r2.store.set(`active/${today}/${idOffline}`, { body: "1", size: 1, uploaded: new Date() });
  db.setFail(true);
  r2.counters.list = 0;
  const degradedRes = await worker.fetch(new Request("https://eratw.example/site/stats"), makeEnv(db, r2), {});
  const degraded = await degradedRes.json();
  expect(degradedRes.status === 200 && degraded.degraded === true,
    "D1 故障：/site/stats 用 R2 账本降级重建 200 且标 degraded");
  expect(degraded.players.total === 5 && degraded.players.today_new === 4 &&
    degraded.players.today_active === 4 && degraded.players.today_new_active === 4,
  "降级重建：玩家总数/今日新增/日活取 R2 账本实时数（含断供窗内新玩家）");
  expect(degraded.players.days.length === 14 &&
    degraded.players.days.find((d) => d.day === oldDay)?.new_players === 1 &&
    degraded.players.days.find((d) => d.day === oldDay)?.dau === 1,
  "降级重建：历史日新增/日活保留 last-good 基线，不被 uploaded 迁移日期污染");
  expect(degraded.site.visitors === 1 && degraded.site.downloaders === 1 &&
    degraded.site.today_views === 1 && degraded.site.today_downloads === 1,
  "降级重建：访客/下载人按 R2 去重键计数，今日浏览/下载取 rollup");
  expect(degraded.players.peak_dau === 4 && degraded.players.peak_day === today,
    "降级重建：峰值按重建后的日活更新");
  expect(degraded.players.truncated === false && degraded.players.active_truncated === false &&
    degraded.site.truncated === false, "降级重建：未截断时旗标如实为 false");

  const saved = JSON.parse(r2.store.get("site/last-good-stats.json").body);
  expect(saved.players.total === 4, "降级重建不覆写 last-good 基线快照");
  db.setFail(false);

  // 快照损坏时降级重建失败 -> 503（不拿 0 冒充历史）
  const r2Bad = makeR2();
  r2Bad.store.set(`player/${idA}`, { body: today, size: 10, uploaded: new Date() });
  r2Bad.store.set("site/last-good-stats.json", { body: "{bad json", size: 9, uploaded: new Date() });
  const badSnapRes = await worker.fetch(
    new Request("https://eratw.example/site/stats"),
    makeEnv({ prepare() { throw new Error("d1 down"); } }, r2Bad),
    {},
  );
  expect(badSnapRes.status === 503, "D1 故障且 last-good 快照损坏：/site/stats 如实 503");
}

// 8. 漏斗 D1 写失败暂存 R2；Cron 非 UTC0 轮回放并删除
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  db.setFail(true);
  const nowMs = new Date(`${today}T05:00:00Z`).getTime();
  const res = await worker.fetch(new Request("https://eratw.example/report", {
    method: "POST",
    headers: { "X-Eratw-Token": TOKEN },
    body: JSON.stringify({
      kind: "update-funnel",
      events: [
        { event: "check_started", at: nowMs },
        { event: "check_started", at: nowMs },
        { event: "assets_applied", at: nowMs, outcome: "success", kind: "block_delta" },
      ],
    }),
  }), env, {});
  expect(res.status === 200 && (await res.json()).counted === 0, "D1 故障：漏斗 best-effort 仍 200 counted=0");
  const pendingKeys = [...r2.store.keys()].filter((k) => k.startsWith("funnel-pending/"));
  expect(pendingKeys.length === 1, "D1 写失败：批次暂存到 R2 funnel-pending/");
  const pendingBody = JSON.parse(r2.store.get(pendingKeys[0]).body);
  expect(pendingBody.v === 1 && pendingBody.buckets.length === 2, "暂存对象保存聚合后的日+事件增量");

  db.setFail(false);
  const atHour = (h) => new Date(`${today}T${String(h).padStart(2, "0")}:17:00Z`).getTime();
  await worker.scheduled({ scheduledTime: atHour(5) }, env, {});
  const countRow = db.raw.prepare("SELECT count FROM funnel_counts WHERE day = ? AND name = 'check_started'").get(today);
  const blockRow = db.raw.prepare("SELECT count FROM funnel_counts WHERE day = ? AND name = 'assets_applied/block_delta'").get(today);
  expect(countRow && countRow.count === 2 && blockRow && blockRow.count === 1,
    "Cron 回放：暂存事件按日+事件名写回 D1 并原子累加");
  expect(![...r2.store.keys()].some((k) => k.startsWith("funnel-pending/")), "回放成功后删除暂存对象");
  await worker.scheduled({ scheduledTime: atHour(6) }, env, {});
  expect(db.raw.prepare("SELECT count FROM funnel_counts WHERE day = ? AND name = 'check_started'").get(today).count === 2,
    "重复 Cron 不重复回放已删除批次");

  // UTC0 轮不回放（预算让给玩家总数对账）
  db.setFail(true);
  await worker.fetch(new Request("https://eratw.example/report", {
    method: "POST",
    headers: { "X-Eratw-Token": TOKEN },
    body: JSON.stringify({ kind: "update-funnel", events: [{ event: "check_ok", at: nowMs }] }),
  }), env, {});
  db.setFail(false);
  await worker.scheduled({ scheduledTime: atHour(0) }, env, {});
  expect(!db.raw.prepare("SELECT count FROM funnel_counts WHERE day = ? AND name = 'check_ok'").get(today),
    "UTC0 轮跳过漏斗回放（让位玩家总数对账子请求预算）");
  await worker.scheduled({ scheduledTime: atHour(1) }, env, {});
  expect(db.raw.prepare("SELECT count FROM funnel_counts WHERE day = ? AND name = 'check_ok'").get(today)?.count === 1,
    "下一非 UTC0 轮补回放");
}

// 9. Cron 对账访客/下载人去重表（D1 best-effort 写失败后的差集补齐）
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const v1 = "1".repeat(32);
  const v2 = "2".repeat(32);
  const d1 = "3".repeat(32);
  r2.store.set(`site/visitor/${v1}`, { body: dayAgo(1), size: 10, uploaded: new Date() });
  r2.store.set(`site/visitor/${v2}`, { body: today, size: 10, uploaded: new Date() });
  r2.store.set(`site/download/${d1}`, { body: dayAgo(2), size: 10, uploaded: new Date() });
  const atHour = (h) => new Date(`${today}T${String(h).padStart(2, "0")}:17:00Z`).getTime();
  await worker.scheduled({ scheduledTime: atHour(5) }, env, {});
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'visitors'").get().value === 2 &&
    db.raw.prepare("SELECT value FROM site_totals WHERE key = 'downloaders'").get().value === 1,
  "Cron 对账：R2 site/visitor|download 账本缺失的 D1 行补齐并触发计数");
  expect(db.raw.prepare("SELECT first_day FROM site_visitors WHERE id = ?").get(v1)?.first_day === dayAgo(1) &&
    db.raw.prepare("SELECT first_day FROM site_downloaders WHERE id = ?").get(d1)?.first_day === dayAgo(2),
  "补齐时保留账本 body 的首次日期");
  await worker.scheduled({ scheduledTime: atHour(6) }, env, {});
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'visitors'").get().value === 2,
    "重复对账幂等不翻倍");

  // D1 多于 R2（例如生命周期/人为删除）：只告警不删
  r2.store.delete(`site/visitor/${v1}`);
  await worker.scheduled({ scheduledTime: atHour(7) }, env, {});
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'visitors'").get().value === 2,
    "D1 多于 R2 时只告警不删除既有读数");
}

// 10. 0004 索引迁移可重复执行且索引存在；Cron 自检可在缺失时补建
{
  const db = makeD1();
  db.raw.exec(IDX_MIGRATION);
  db.raw.exec(IDX_MIGRATION);
  const idx = db.raw.prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'idx_site_active_id'").get();
  expect(idx && idx.name === "idx_site_active_id", "0004 迁移创建 idx_site_active_id 且可重复执行");

  const dbAuto = makeD1();
  const beforeIdx = dbAuto.raw.prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'idx_site_active_id'").get();
  expect(!beforeIdx, "0003 基线不含 idx_site_active_id");
  const atHour = (h) => new Date(`${today}T${String(h).padStart(2, "0")}:17:00Z`).getTime();
  await worker.scheduled({ scheduledTime: atHour(5) }, makeEnv(dbAuto, makeR2()), {});
  const autoIdx = dbAuto.raw.prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'idx_site_active_id'").get();
  expect(autoIdx && autoIdx.name === "idx_site_active_id", "Cron 自检在索引缺失时自动补建");
}

// 11. 活跃/玩家补齐跨轮 pending：超过单轮 R2 get 预算不丢玩家总数
{
  const db = makeD1();
  const r2 = makeR2();
  const env = makeEnv(db, r2);
  const ids = [];
  for (let i = 1; i <= 22; i++) {
    const id = String(i).padStart(64, "0");
    ids.push(id);
    r2.store.set(`player/${id}`, { body: today, size: 10, uploaded: new Date() });
    r2.store.set(`active/${today}/${id}`, { body: "1", size: 1, uploaded: new Date() });
  }
  const atHour = (h) => new Date(`${today}T${String(h).padStart(2, "0")}:17:00Z`).getTime();
  await worker.scheduled({ scheduledTime: atHour(5) }, env, {});
  expect(db.raw.prepare("SELECT dau FROM site_daily WHERE day = ?").get(today).dau === 22,
    "活跃补齐不受 R2 get 预算限制（site_active 批量补全 22）");
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'players'").get().value === 20,
    "新玩家超过单轮 get 预算时先补 20 个，余下写入 pending 标记");
  expect(r2.store.has("meta/reconcile-players-pending"), "未补齐玩家写 pending 标记");
  await worker.scheduled({ scheduledTime: atHour(6) }, env, {});
  expect(db.raw.prepare("SELECT value FROM site_totals WHERE key = 'players'").get().value === 22 &&
    db.raw.prepare("SELECT new_players FROM site_daily WHERE day = ?").get(today).new_players === 22,
  "下一轮按 pending 标记补齐剩余玩家（总数/今日新增=22）");
  expect(!r2.store.has("meta/reconcile-players-pending"), "补齐后删除 pending 标记");
}

console.log(`site-counters.test 通过 ${checks} checks`);