/**
 * tools/report-endpoint/worker.js 的本地对拍与行为自证（node，**不部署**）。
 *
 * 跑法（本机 开发机 B，仓库根 = eratw-android）：
 *
 *     node tools/report-endpoint/worker.test.mjs
 *
 * 为什么手写桩而不引 miniflare：本仓没有 node_modules，也不给这条 lane 引新依赖；
 * 被测行为只用 KV 的 get/put/list 三个面（含数组批量 get）与 R2 的 get/head/put/list，桩够真。
 * 两个桩的形状差异是本波的重点：KV list 回 keys/list_complete，R2 list 回 objects/truncated。
 *
 * 五件事分开自证：
 * 1. **指纹对拍**：fingerprint-fixtures.json 的 expect.fp 由 devtools/triage_reports.py 算，
 *    这里拿它去 GET /sample/<整串指纹> —— 只有 worker 算出同一个全串才可能命中，两侧口径一致才算绿；
 *    顺带比签名码 / 版本位 / 机型码 / 类型码 / 退化位（从 occ 键名与 /stats 回包里读）。
 * 2. **去重行为**：同一份内容重复 POST 不再各占一条正文、计数要长、无身份的退化报告不许跨时刻并。
 * 3. **聚合读数与不丢报告**：/stats 的账（occurrences = incidents + duplicate_uploads）、
 *    /reindex 幂等、KV 写正文失败时回 5xx（让 App 侧留文件重发）。
 * 4. **匿名玩家数**（第 8 节）：登记写 R2 不可变账本（player/ + active/）与 D1 计数器、
 *    坏 id 一律 400、徽章免令牌且回包里一个 id 都没有、读面单读 D1（0 次 R2 list）、
 *    漏斗批不许被新分流吞掉；全程 KV 计数器不涨，证明统计面确实零 KV 占用。
 * 5. **额度与故障隔离**（第 9 节）：KV 绑定整个不在、KV 全抛错、R2 写/list 抛错、D1 故障，
 *    逐条证明 /updates 仍照常吐 APK；玩家登记失败回 503 可重试、徽章降级成短缓存 unknown、
 *    /players/raw 与 /site/stats 如实 503（不回退 R2 列举）。
 * 6. **第三方内容故障 m 码**（第 11 节，TP-FAULT C 路）：类型码/label、签名盐只加在 m 上，
 *    老类型签名码逐字节钉基线；m 独立计数不进脚本运行报错桶；writeLabel 的 nosig 跳过不变。
 * 7. **口上资源标签与评价**（第 13 节，P9-1/P9-2，DESIGN.md §22）：内存 D1/R2 桩覆盖
 *    标签差量/幂等/拒绝、评价幂等/越权/正文校验/编辑退回/删除清 body/举报阈值/限频 429、
 *    管理令牌、开关、Cron 快照（计数/仅 published/空库/超限保留/contentType）与既有接口回归。
 */

import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";
import worker, { kindCodeOf, KIND_LABELS, KOJO_FEEDBACK_SCHEMA, KOJO_TAG_INDEX, normalizeKojoReviewBody } from "./worker.js";

const HERE = dirname(fileURLToPath(import.meta.url));
const TOKEN = "test-token-never-printed";
const FIXTURES = JSON.parse(readFileSync(join(HERE, "fingerprint-fixtures.json"), "utf-8"));
const SITE_MIGRATION = readFileSync(join(HERE, "migrations/0003_site_counters.sql"), "utf-8");

let checks = 0;
let lastLabel = "(还没跑第一条)";

function expect(condition, label) {
  lastLabel = label;
  if (!condition) throw new Error(`worker.test 失败：${label}`);
  checks += 1;
}

/** 相邻两次上传必须落在不同毫秒上，否则同内容的 occ 键会撞（桩不带真时钟，测试自己隔开）。 */
const tick = () => new Promise((resolve) => setTimeout(resolve, 3));

/** KV 桩：键名排序即字典序；list 支持 prefix/limit/cursor；get 支持一次传数组（批量）。 */
function makeKv() {
  const store = new Map();
  let failBodyPut = false;
  // 把 KV 整个判死（get/put/list 全抛）：模拟免费档额度打满或绑定本身故障。
  // 玩家统计与更新两面都不该被它拖下水，第 9 节逐条钉。
  let failAll = false;
  // 批量 get 的真实形状不止一种（见 worker.js 的 readLabels），五形都能摆：
  // plain = {键: 字符串}（桩原本只有这一形，所以它从没抓到线上那枚 bug）；
  // wrapped = {键: {value, metadata}}；map = 真 workerd 给的那一形；entries = 条目数组；
  // throws = 批量形态整个不支持（这时才该走逐键补）。
  let bulkShape = "plain";
  // put/list 都计数：第 8 节要证「玩家登记与徽章读取一次 KV 都不碰」。
  const counters = { bulk: 0, single: 0, list: 0, put: 0 };
  return {
    store,
    counters,
    setFailBodyPut(flag) {
      failBodyPut = flag;
    },
    setFailAll(flag) {
      failAll = flag;
    },
    setBulkShape(shape) {
      if (!["plain", "wrapped", "throws", "map", "entries"].includes(shape)) {
        throw new Error(`桩：不认识的形式 ${shape}`);
      }
      bulkShape = shape;
    },
    async get(key) {
      if (failAll) throw new Error("桩：KV 整个挂掉或当日额度打满");
      if (Array.isArray(key)) {
        counters.bulk += 1;
        if (bulkShape === "throws") throw new Error("桩：批量 get 不支持");
        const out = {};
        for (const one of key) {
          if (!store.has(one)) continue;
          out[one] = bulkShape === "wrapped" ? { value: store.get(one), metadata: null } : store.get(one);
        }
        if (bulkShape === "map") return new Map(Object.entries(out));
        if (bulkShape === "entries") return Object.entries(out);
        return out;
      }
      if (String(key).startsWith("lbl/")) counters.single += 1;
      return store.has(key) ? store.get(key) : null;
    },
    async put(key, value, options) {
      counters.put += 1;
      if (failAll) throw new Error("桩：KV 整个挂掉或当日写额度打满");
      if (failBodyPut && key.startsWith("eratw/")) throw new Error("桩：KV 写正文失败");
      store.set(key, typeof value === "string" ? value : String(value));
    },
    async list({ prefix, limit, cursor } = {}) {
      counters.list += 1;
      if (failAll) throw new Error("桩：KV 整个挂掉或当日 list 额度打满");
      const names = [...store.keys()].filter((k) => !prefix || k.startsWith(prefix)).sort();
      const from = cursor === undefined ? 0 : Number(cursor);
      const size = limit === undefined ? 1000 : limit;
      const page = names.slice(from, from + size);
      const complete = from + size >= names.length;
      return {
        keys: page.map((name) => ({ name })),
        list_complete: complete,
        cursor: complete ? undefined : String(from + size),
      };
    },
  };
}

/**
 * R2 桩：head/put/get/list，形状照真 workerd 的 R2Bucket —— **list 回 objects/truncated/cursor**，
 * 与 KV 的 keys/list_complete/cursor 不同；这条差异正是本波 KV→R2 迁移要钉住的地方。
 * store 里同时放 demo.apk（更新产物）与 player/ active/（统计内部对象）：同桶、不同前缀。
 */
function makeR2() {
  const store = new Map([["demo.apk", { body: "0123456789", size: 10 }]]);
  const counters = { head: 0, put: 0, list: 0, get: 0 };
  const putCalls = [];
  const putOptions = [];
  let failPut = false;
  let failList = false;
  return {
    store,
    counters,
    putCalls,
    putOptions,
    setFailPut(flag) { failPut = flag; },
    setFailList(flag) { failList = flag; },
    async head(key) {
      counters.head += 1;
      const obj = store.get(key);
      return obj ? { key, size: obj.size } : null;
    },
    async put(key, value, options) {
      counters.put += 1;
      putCalls.push(key);
      putOptions.push({ key, options });
      if (failPut) throw new Error("桩：R2 写入失败");
      const body = typeof value === "string" ? value : String(value);
      store.set(key, {
        body,
        size: body.length,
        uploaded: new Date(),
        httpMetadata: options?.httpMetadata || null,
      });
      return { key, size: body.length };
    },
    async delete(key) {
      store.delete(key);
    },
    async get(key, opts) {
      counters.get += 1;
      const obj = store.get(key);
      if (!obj) return null;
      const offset = opts?.range?.offset ?? 0;
      if (offset >= obj.size) throw new Error("桩：Range 起点越界");
      const length = opts?.range?.length ?? obj.size - offset;
      return {
        body: obj.body.slice(offset, offset + length),
        size: obj.size,
        uploaded: obj.uploaded,
        range: { offset, length, size: obj.size },
        text: async () => obj.body.slice(offset, offset + length),
      };
    },
    async list({ prefix, limit, cursor, delimiter } = {}) {
      counters.list += 1;
      if (failList) throw new Error("桩：R2 list 失败");
      const names = [...store.keys()].filter((k) => !prefix || k.startsWith(prefix)).sort();
      // delimiter 形态：返回直接子前缀列表 + 该层对象；分页只作用于对象，够本仓测试用。
      let delimitedPrefixes = [];
      let candidates = names;
      if (delimiter) {
        const prefixes = new Set();
        const direct = [];
        for (const name of names) {
          const rest = name.slice(prefix ? prefix.length : 0);
          const at = rest.indexOf(delimiter);
          if (at >= 0) prefixes.add(`${prefix || ""}${rest.slice(0, at + delimiter.length)}`);
          else direct.push(name);
        }
        delimitedPrefixes = [...prefixes].sort();
        candidates = direct;
      }
      const from = cursor === undefined ? 0 : Number(cursor);
      const size = limit === undefined ? 1000 : limit;
      const page = candidates.slice(from, from + size);
      const truncated = from + size < candidates.length;
      return {
        objects: page.map((name) => ({
          key: name,
          size: store.get(name).size,
          uploaded: store.get(name).uploaded,
        })),
        truncated,
        cursor: truncated ? String(from + size) : undefined,
        delimitedPrefixes,
      };
    },
  };
}

function makeEnv(kv, bucket = makeR2(), db = null) {
  return {
    REPORT_TOKEN: TOKEN,
    REPORTS: kv,
    TELEMETRY: bucket,
    TELEMETRY_DB: db,
    __r2: bucket,
  };
}

/**
 * 站点计数器 D1 真桩（node:sqlite + 0003 迁移）：site_players / site_active / site_daily /
 * site_totals / site_visitors / site_downloaders 与触发器都按生产 SQL 执行；setFail 模拟 D1 不可用。
 */
function makeSiteD1() {
  const db = new DatabaseSync(":memory:");
  db.exec(SITE_MIGRATION);
  let fail = false;
  const prepare = (sql) => {
    const stmt = db.prepare(sql);
    let args = [];
    const api = {
      bind(...a) { args = a; return api; },
      async first() { if (fail) throw new Error("桩：site D1 不可用"); return stmt.get(...args) ?? null; },
      async all() { if (fail) throw new Error("桩：site D1 不可用"); return { results: stmt.all(...args) }; },
      async run() {
        if (fail) throw new Error("桩：site D1 不可用");
        const info = stmt.run(...args);
        return { success: true, meta: { changes: info.changes } };
      },
    };
    return api;
  };
  return {
    raw: db,
    prepare,
    setFail(flag) { fail = flag; },
    async batch(stmts) {
      if (fail) throw new Error("桩：site D1 不可用");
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

/**
 * D1 桩：内存表 + 最小 SQL 执行器，只实现 worker.js 反馈面用到的语句形状。
 * 真 D1 走 prepare().bind().first()/all()/run() 与 db.batch([...])，桩同形；
 * 不引 npm 依赖，CLI 本机没有 D1 运行时。
 */
function makeD1() {
  const tables = {
    tag_votes: [],
    tag_counts: [],
    reviews: [],
    review_reports: [],
    rate_limits: [],
    tag_rate_windows: [],
    meta: [],
    funnel_counts: [],
  };
  const calls = [];
  let failAll = false;

  function norm(sql) {
    return sql.replace(/\s+/g, " ").trim().toLowerCase();
  }

  function execute(sql, params) {
    const s = norm(sql);
    calls.push(s);
    if (failAll) throw new Error("桩：D1 整个不可用");
    const p = params || [];

    if (s.startsWith("select")) {
      if (s.includes("from meta")) {
        const row = tables.meta.find((r) => r.key === p[0]);
        return row ? [row] : [];
      }
      if (s.includes("from tag_votes")) {
        return tables.tag_votes.filter((r) => r.user_key === p[0] && r.target_key === p[1]);
      }
      if (s.includes("from tag_counts")) {
        if (s.includes("where n > 0")) return tables.tag_counts.filter((r) => Number(r.n) > 0);
        return tables.tag_counts.slice();
      }
      if (s.includes("from review_reports")) {
        if (s.includes("count(*) as n") && s.includes("reporter_key")) {
          return [{ n: tables.review_reports.filter((r) => r.reporter_key === p[0] && r.created_at >= p[1]).length }];
        }
        if (s.includes("count(*) as n")) {
          return [{ n: tables.review_reports.filter((r) => r.review_id === p[0]).length }];
        }
        if (s.includes("select 1 as one")) {
          const row = tables.review_reports.find((r) => r.review_id === p[0] && r.reporter_key === p[1]);
          return row ? [{ one: 1 }] : [];
        }
      }
      if (s.includes("from rate_limits")) {
        const row = tables.rate_limits.find((r) => r.user_key === p[0]);
        return row ? [row] : [];
      }
      if (s.includes("from tag_rate_windows")) {
        const row = tables.tag_rate_windows.find((r) => r.user_key === p[0] && r.window_minute === p[1]);
        return row ? [row] : [];
      }
      if (s.includes("from funnel_counts")) {
        return tables.funnel_counts.slice().sort((a, b) =>
          a.day < b.day ? -1 : a.day > b.day ? 1 : a.name < b.name ? -1 : a.name > b.name ? 1 : 0);
      }
      if (s.includes("from reviews")) {
        if (s.includes("group by target_key")) {
          const map = new Map();
          for (const r of tables.reviews.filter((r) => r.status === "published")) {
            map.set(r.target_key, (map.get(r.target_key) || 0) + 1);
          }
          return [...map.entries()].map(([target_key, n]) => ({ target_key, n }));
        }
        if (s.includes("count(*) as n") && s.includes("from reviews") && s.includes("status = 'pending'")) {
          return [{ n: tables.reviews.filter((r) => r.status === "pending").length }];
        }
        if (s.includes("status = 'pending'") && s.includes("order by created_at asc")) {
          const limit = Number(p[0]) || 200;
          const offset = Number(p[1]) || 0;
          return tables.reviews.filter((r) => r.status === "pending")
            .sort((a, b) => a.created_at - b.created_at || (a.id < b.id ? -1 : 1))
            .slice(offset, offset + limit);
        }
        if (s.includes("status = 'published'")) {
          // 窗口函数查询桩不实现 ROW_NUMBER：返回全部 published，由 worker JS 侧 slice(0,5) 兜底。
          return tables.reviews.filter((r) => r.status === "published")
            .sort((a, b) => b.created_at - a.created_at || (a.id < b.id ? 1 : -1));
        }
        if (s.includes("id = ? or client_event_id = ?")) {
          const row = tables.reviews.find((r) => r.id === p[0] || r.client_event_id === p[1]);
          return row ? [row] : [];
        }
        if (s.includes("where id = ?")) {
          const row = tables.reviews.find((r) => r.id === p[0]);
          return row ? [row] : [];
        }
      }
      throw new Error(`桩：未实现的 SELECT：${s.slice(0, 120)}`);
    }

    if (s.startsWith("insert into funnel_counts")) {
      const [day, name, add] = p;
      const row = tables.funnel_counts.find((r) => r.day === day && r.name === name);
      if (row) row.count = Number(row.count) + Number(add);
      else tables.funnel_counts.push({ day, name, count: Number(add) });
      return { success: true, meta: { changes: 1 } };
    }
    if (s.startsWith("insert into tag_votes") || s.startsWith("insert or ignore into tag_votes")) {
      if (!tables.tag_votes.some((r) => r.user_key === p[0] && r.target_key === p[1] && r.tag_id === p[2])) {
        tables.tag_votes.push({ user_key: p[0], target_key: p[1], tag_id: p[2], updated_at: p[3] });
      }
      return { success: true };
    }
    if (s.startsWith("insert into tag_counts") && s.includes("select")) {
      // 标签整组覆盖后的重算：以 tag_votes 为真相重建该 target 计数（模拟单 batch 事务）。
      const target = p[0];
      tables.tag_counts = tables.tag_counts.filter((r) => r.target_key !== target);
      const counts = new Map();
      for (const v of tables.tag_votes.filter((r) => r.target_key === target)) {
        counts.set(v.tag_id, (counts.get(v.tag_id) || 0) + 1);
      }
      for (const [tag_id, n] of counts) tables.tag_counts.push({ target_key: target, tag_id, n });
      return { success: true, meta: { changes: counts.size } };
    }
    if (s.startsWith("insert into tag_counts")) {
      const [target_key, tag_id] = p;
      const delta = s.includes("n - 1") ? -1 : 1;
      const row = tables.tag_counts.find((r) => r.target_key === target_key && r.tag_id === tag_id);
      if (row) row.n = Math.max(0, Number(row.n) + delta);
      else tables.tag_counts.push({ target_key, tag_id, n: delta < 0 ? 0 : 1 });
      return { success: true };
    }
    if (s.startsWith("insert into reviews")) {
      if (tables.reviews.some((r) => r.id === p[0] || r.client_event_id === p[4])) {
        throw new Error("桩：reviews 唯一约束冲突");
      }
      tables.reviews.push({
        id: p[0], user_key: p[1], target_key: p[2], body: p[3], status: "pending",
        client_event_id: p[4], created_at: p[5], updated_at: p[6], moderation_note: null,
      });
      return { success: true };
    }
    if (s.startsWith("insert into review_reports")) {
      if (tables.review_reports.some((r) => r.review_id === p[0] && r.reporter_key === p[1])) {
        throw new Error("桩：review_reports 唯一约束冲突");
      }
      // 原子限频条件插入：SELECT ... WHERE 当日计数 < 上限；changes=0 表示被限频。
      if (s.includes("select") && s.includes("where")) {
        const reporter = p[4];
        const dayStart = p[5];
        const limit = p[6];
        const used = tables.review_reports.filter((r) => r.reporter_key === reporter && r.created_at >= dayStart).length;
        if (used >= limit) return { success: true, meta: { changes: 0 } };
      }
      tables.review_reports.push({
        id: tables.review_reports.length + 1, review_id: p[0], reporter_key: p[1],
        reason: p[2], created_at: p[3],
      });
      return { success: true, meta: { changes: 1 } };
    }
    if (s.startsWith("insert into rate_limits")) {
      const [user_key, window_day, last_action_at] = p;
      const row = tables.rate_limits.find((r) => r.user_key === user_key);
      let dayCount;
      if (row) {
        dayCount = row.window_day === window_day ? Number(row.day_count) + 1 : 1;
        row.day_count = dayCount;
        row.window_day = window_day;
        row.last_action_at = last_action_at;
      } else {
        dayCount = 1;
        tables.rate_limits.push({ user_key, window_day, day_count: 1, last_action_at });
      }
      return s.includes("returning day_count") ? [{ day_count: dayCount }] : { success: true };
    }
    if (s.startsWith("insert into tag_rate_windows")) {
      const [user_key, window_minute, updated_at] = p;
      const row = tables.tag_rate_windows.find((r) => r.user_key === user_key && r.window_minute === window_minute);
      let count;
      if (row) { count = row.count + 1; row.count = count; row.updated_at = updated_at; }
      else { count = 1; tables.tag_rate_windows.push({ user_key, window_minute, count: 1, updated_at }); }
      return s.includes("returning count") ? [{ count }] : { success: true };
    }

    if (s.startsWith("update reviews")) {
      if (s.includes("status = 'deleted'")) {
        const row = tables.reviews.find((r) => r.id === p[1] && r.user_key === p[2]);
        if (row) { row.status = "deleted"; row.body = ""; row.updated_at = p[0]; }
        return { success: true };
      }
      if (s.includes("status = 'hidden'")) {
        const row = tables.reviews.find((r) => r.id === p[1]);
        if (row && (row.status === "pending" || row.status === "published")) {
          row.status = "hidden"; row.updated_at = p[0];
        }
        return { success: true };
      }
      if (s.includes("moderation_note")) {
        // 新 SQL 参数顺序：status, note, updated_at, statusForCase, id
        const id = p[4] !== undefined ? p[4] : p[3];
        const row = tables.reviews.find((r) => r.id === id);
        if (row) {
          row.status = p[0]; row.moderation_note = p[1]; row.updated_at = p[2];
          if (p[3] === "deleted") row.body = "";
        }
        return { success: true, meta: { changes: row ? 1 : 0 } };
      }
      const row = tables.reviews.find((r) => r.id === p[2] && r.user_key === p[3]);
      if (row) { row.body = p[0]; row.status = "pending"; row.updated_at = p[1]; }
      return { success: true };
    }

    if (s.startsWith("delete from tag_votes")) {
      const before = tables.tag_votes.length;
      tables.tag_votes = tables.tag_votes.filter((r) => {
        if (r.user_key !== p[0] || r.target_key !== p[1]) return true;
        if (p.length >= 3 && p[2] !== undefined) return r.tag_id !== p[2];
        return false; // 仅 user+target 两参：清空该用户在本 target 的全部票
      });
      return { success: true, changes: before - tables.tag_votes.length };
    }
    if (s.startsWith("delete from tag_counts")) {
      const before = tables.tag_counts.length;
      tables.tag_counts = tables.tag_counts.filter((r) => r.target_key !== p[0]);
      return { success: true, changes: before - tables.tag_counts.length };
    }

    throw new Error(`桩：未实现的 SQL：${s.slice(0, 120)}`);
  }

  function makeStmt(sql) {
    let params = [];
    const stmt = {
      bind(...args) { params = args; return stmt; },
      async first() { return execute(sql, params)[0] || null; },
      async all() { return { results: execute(sql, params) }; },
      async run() { return execute(sql, params); },
    };
    return stmt;
  }

  return {
    tables,
    calls,
    setFailAll(flag) { failAll = flag; },
    prepare(sql) { return makeStmt(sql); },
    async batch(stmts) {
      const out = [];
      for (const stmt of stmts) out.push(await stmt.run());
      return out;
    },
  };
}

async function postReport(kv, body, name, bucket, db = null) {
  await tick();
  const request = new Request("https://eratw.example/report", {
    method: "POST",
    headers: {
      "X-Eratw-Token": TOKEN,
      "X-Eratw-Report-Name": name || "eratw-report-20261104-000000.txt",
    },
    body,
  });
  return worker.fetch(request, makeEnv(kv, bucket, db), {});
}

async function getRaw(kv, path, bucket, db = null) {
  const response = await worker.fetch(new Request(`https://eratw.example${path}`), makeEnv(kv, bucket, db), {});
  const text = await response.text();
  return { response, text, json: text.startsWith("{") ? JSON.parse(text) : null };
}

function bodyOf(caseName) {
  const item = FIXTURES.cases.find((c) => c.name === caseName);
  if (!item) throw new Error(`夹具里没有 ${caseName}`);
  return item;
}

const rawKeys = (kv) => [...kv.store.keys()].filter((k) => k.startsWith("eratw/"));
const occKeys = (kv) => [...kv.store.keys()].filter((k) => k.startsWith("occ/"));
const idxKeys = (kv) => [...kv.store.keys()].filter((k) => k.startsWith("idx/"));
const labelKeys = (kv) => [...kv.store.keys()].filter((k) => k.startsWith("lbl/"));

/** occ 键尾段：毫秒-类型码-退化位-版本位-机型码-签名码（键形是 occ/<指纹>/<尾段>）。 */
function occTail(key) {
  const tail = key.split("/")[2].split("-");
  return {
    ms: tail[0],
    kindCode: tail[1],
    degraded: tail[2],
    versionSlug: tail[3],
    deviceCode: tail[4],
    sigCode: tail[5],
  };
}

async function main() {
  // ---- 1. 鉴权与验真：老行为不许变（App 侧只认 2xx，其它码会引发补发风暴）----
  const gate = makeKv();
  const badToken = await worker.fetch(
    new Request("https://eratw.example/report", {
      method: "POST",
      headers: { "X-Eratw-Token": "nope" },
      body: "x",
    }),
    makeEnv(gate),
    {}
  );
  expect(badToken.status === 403, "令牌不符回 403");
  expect(rawKeys(gate).length === 0, "鉴权失败不写入");
  const noMarker = await postReport(gate, "随便一段文本，不是报告", "eratw-report-x.txt");
  expect(noMarker.status === 400 && rawKeys(gate).length === 0, "没有报告标记的一律拒收（验真标记）");
  const emptyBody = await postReport(gate, "", "eratw-report-x.txt");
  expect(emptyBody.status === 400, "空 body 拒收");

  // ---- 2. 指纹对拍 + 首传/重复判定：按夹具顺序全量灌一遍 ----
  const kv = makeKv();
  const seenFp = new Set();
  const primaryBody = new Map();
  for (const item of FIXTURES.cases) {
    const response = await postReport(kv, item.body, `eratw-${item.name}.txt`);
    const firstTime = !seenFp.has(item.expect.fp);
    expect(response.status === 204, `${item.name} 上传回 204`);
    expect(response.headers.get("X-Eratw-Duplicate") === (firstTime ? "0" : "1"),
      `${item.name} 的重复判定与 Python 侧指纹分组一致`);
    expect(response.headers.get("X-Eratw-Fingerprint") === item.expect.fp.slice(0, 8),
      `${item.name} 指纹前 8 位与 Python 侧一致`);
    if (firstTime) {
      seenFp.add(item.expect.fp);
      primaryBody.set(item.expect.fp, item.body);
    }
    const sample = await getRaw(kv, `/sample/${item.expect.fp}?token=${TOKEN}`);
    expect(sample.response.status === 200, `${item.name} 整串 fp 能取回正文（两侧 sha256 同值）`);
    expect(sample.text === primaryBody.get(item.expect.fp),
      `${item.name} 样张 = 该指纹的首份正文（变体不再各存一份）`);
  }
  const totalCases = FIXTURES.cases.length;
  const uniqueFp = seenFp.size;
  expect(occKeys(kv).length === totalCases, "每次上传各留一条 occ 计数");
  expect(rawKeys(kv).length === uniqueFp, `正文只 ${uniqueFp} 份（夹具 ${totalCases} 份，重复的没占新键）`);
  expect(idxKeys(kv).length === uniqueFp, "idx 与正文一一对应");

  // 标签取的形状自证（2026-11-05 线上事故）：回填 676 份后 `GET /stats` 的 51 簇 label 全 null，
  // 而 `wrangler kv key list --prefix lbl/` 数出 45 把键在。上一段 183 项为什么没抓到它：
  // 桩的批量 get 只会回 `{键: 字符串}` 这一形，而真运行时给的形状不止一种。
  // 三形（plain / wrapped / throws）都必须读得出簇标签，读不出＝判读面瞎。
  async function expectLabelShape(mode) {
    const shapedKv = makeKv();
    shapedKv.setBulkShape(mode);
    await postReport(shapedKv, bodyOf("step-limit-legacy").body, `eratw-report-20261104-shape-${mode}.txt`);
    // 只量 /stats 这一发：POST 时 writeLabel 本来就要单键 get 一次「这把标签在不在」。
    shapedKv.counters.single = 0;
    const shapeStats = await getRaw(shapedKv, `/stats?token=${TOKEN}`);
    expect(shapeStats.response.status === 200, `${mode} 形下 /stats 仍要 200`);
    expect(
      !!shapeStats.json.signatures.find((s) => s.label && s.label.script === "HSV_TO_RGB 行166"),
      `批量 get 的 ${mode} 形也要读得出簇标签（读不出＝/stats 等于没有这张表）`,
    );
    expect(shapeStats.json.signatures.length === 1, `${mode} 形下簇数与签名码不许漂`);
    // 认得批量那一形时就不该再逐键补（那是子请求额度里的白烧）；只有一形都不认时才补。
    if (mode === "throws") {
      expect(shapedKv.counters.single >= 1, `${mode} 形下必须退到逐键补，否则整表没有标签`);
    } else {
      expect(shapedKv.counters.single === 0, `${mode} 形下批量那一发就该命中，不许逐键补`);
    }
  }
  await expectLabelShape("plain");
  await expectLabelShape("wrapped");
  await expectLabelShape("map");
  await expectLabelShape("entries");
  await expectLabelShape("throws");

  // 真 workerd 的批量 get 回的是 Map（2026-11-05 线上探针实测：bulk_is_map: true、size: 51、
  // Object.keys() 为空）。这一形单独钉一遍，别被 `{键: 值}` 那一形掩盖过去。
  const mapKv = makeKv();
  mapKv.setBulkShape("map");
  await postReport(mapKv, bodyOf("step-limit-legacy").body, "eratw-report-20261104-workerd-map.txt");
  const mapStats = await getRaw(mapKv, `/stats?token=${TOKEN}`);
  expect(mapStats.json.signatures[0].label.script === "HSV_TO_RGB 行166", "Map 形（线上那一形）标签读得出");
  expect(mapKv.counters.bulk === 1, "Map 形只烧一发批量子请求");

  // 真没有 lbl 键时（旧正文没写标签）：label 如实为 null，不许编造，也不许把 /stats 打成错。
  const noLabelKv = makeKv();
  noLabelKv.setBulkShape("wrapped");
  await postReport(noLabelKv, bodyOf("step-limit-legacy").body, "eratw-report-20261104-nolabel.txt");
  for (const stale of [...noLabelKv.store.keys()]) if (stale.startsWith("lbl/")) noLabelKv.store.delete(stale);
  const noLabelStats = await getRaw(noLabelKv, `/stats?token=${TOKEN}`);
  expect(noLabelStats.response.status === 200, "没有 lbl 键时 /stats 仍要 200");
  expect(
    noLabelStats.json.signatures.every((s) => s.label === null),
    "没有 lbl 键 ⇒ 簇标签如实为 null（逐键补取也不许无中生有）",
  );
  expect(noLabelStats.json.signatures.length === 1, "没有 lbl 键不影响簇数");

  // 夹具声明的每一对（同 fp / 不同 fp）必须与端点算出来的一致
  for (const pair of FIXTURES.pairs) {
    const a = bodyOf(pair.a).expect;
    const b = bodyOf(pair.b).expect;
    expect((a.fp === b.fp) === pair.expect_same_fp, `夹具 pairs：${pair.a} vs ${pair.b} —— ${pair.why}`);
  }

  // occ 键名里的聚合维度必须与 Python 侧同一支（签名码 / 版本位 / 机型码 / 类型码 / 退化位）
  for (const item of FIXTURES.cases) {
    const key = occKeys(kv).find((k) => k.startsWith(`occ/${item.expect.fp}/`));
    expect(!!key, `${item.name} 有 occ 键`);
    const tail = occTail(key);
    expect(tail.sigCode === item.expect.sig_code, `${item.name} 签名码同值`);
    expect(tail.versionSlug === item.expect.version_slug, `${item.name} 版本位同值（取不到=q）`);
    expect(tail.deviceCode === item.expect.device_code, `${item.name} 机型码同值`);
    expect(tail.kindCode === item.expect.kind_code, `${item.name} 类型码同值`);
    expect(tail.degraded === (item.expect.degraded ? "1" : "0"), `${item.name} 退化位同值`);
  }

  // ---- 3. 去重行为：同一份内容重复 POST 不再各占一条 KV ----
  const legacy = bodyOf("step-limit-legacy");
  const dupKv = makeKv();
  const first = await postReport(dupKv, legacy.body, "eratw-report-20261104-092959.txt");
  expect(first.status === 204 && first.headers.get("X-Eratw-Duplicate") === "0", "首传入库");
  expect(rawKeys(dupKv).length === 1 && occKeys(dupKv).length === 1, "首传各占一条正文与计数");
  const retryName = await postReport(dupKv, legacy.body, "eratw-report-20261104-093001.txt");
  expect(retryName.status === 204, "重复上传仍回 204（拒收会让 App 无限补发）");
  expect(retryName.headers.get("X-Eratw-Duplicate") === "1", "重复上传标 X-Eratw-Duplicate=1");
  expect(rawKeys(dupKv).length === 1, "重复上传没再多占一条正文");
  expect(occKeys(dupKv).length === 2, "重复上传多一条 occ 计数");
  const crlfAgain = await postReport(dupKv, bodyOf("step-limit-crlf").body, "eratw-report-20261104-093002.txt");
  expect(crlfAgain.headers.get("X-Eratw-Duplicate") === "1", "只差折行的重发并成同一条内容");
  const shiftedAgain = await postReport(dupKv, bodyOf("step-limit-time-shifted").body, "eratw-report-20261104-093003.txt");
  expect(shiftedAgain.headers.get("X-Eratw-Duplicate") === "1", "有身份 + 只差报告时间 ⇒ 判为重复");
  const dupStats = (await getRaw(dupKv, `/stats?token=${TOKEN}`)).json;
  expect(dupStats.occurrences === 4 && dupStats.incidents === 1 && dupStats.duplicate_uploads === 3,
    "dupKv 的账：4 次上传 = 1 起事故 + 3 次重复");
  expect(JSON.parse(dupKv.store.get(`idx/${legacy.expect.fp}`)).occurrences === 4,
    "idx 的条数跟着上传数走（读改写的尽力计数，真相在 occ）");

  // 无身份的最小退化报告：换个时间必须算两条（宁可留双份）
  const noMsgA = bodyOf("minimal-degraded-no-message");
  const noMsgB = bodyOf("minimal-no-message-time-shifted");
  expect(noMsgA.expect.fp !== noMsgB.expect.fp, "无身份时报告时间是盐 ⇒ 两份不同指纹");
  const degKv = makeKv();
  const degA = await postReport(degKv, noMsgA.body, "eratw-report-20261103-130512.txt");
  const degB = await postReport(degKv, noMsgB.body, "eratw-report-20261103-130513.txt");
  expect(degA.headers.get("X-Eratw-Duplicate") === "0" && degB.headers.get("X-Eratw-Duplicate") === "0",
    "两份不同时刻的无身份退化报告各算一起（不许并）");
  expect(rawKeys(degKv).length === 2, "宁可留双份：退化报告各存一份正文");
  const degSameAgain = await postReport(degKv, noMsgA.body, "eratw-report-20261103-130512-b.txt");
  expect(degSameAgain.headers.get("X-Eratw-Duplicate") === "1",
    "同一份退化报告逐字节重发仍然合并（秒级避让的文件名不进指纹）");

  // ---- 4. /stats 聚合读数：不必把 617 份全拉下来也能出这张表 ----
  const stats = (await getRaw(kv, `/stats?token=${TOKEN}`)).json;
  expect(stats.occurrences === totalCases, "/stats occurrences = occ 键数");
  expect(stats.incidents === uniqueFp && stats.incidents === rawKeys(kv).length, "/stats incidents = 正文条数");
  expect(stats.duplicate_uploads === stats.occurrences - stats.incidents,
    "occurrences = incidents + duplicate_uploads");
  expect(stats.listing_truncated === false, "未触到翻页上限时不许谎报截断");
  expect(stats.signatures_truncated === false, "簇数没超上限时不许谎报截断");

  const codeee = stats.signatures.find((item) => item.sig === legacy.expect.sig_code);
  expect(!!codeee, "签名簇表里有 step-limit 那一簇（签名码与 Python 侧同值）");
  expect(codeee.occurrences === 3, "这一簇 3 次上传（首传 + 只差时间 + 换折行）");
  expect(codeee.incidents === 1, "这一簇去重后 1 起事故");
  expect(codeee.devices === 1, "这一簇 1 台机（夹具里同一台 vivo）");
  expect(codeee.versions.length === 1 && codeee.versions[0].version === "0.2.3"
    && codeee.versions[0].occurrences === 3 && codeee.versions[0].devices === 1,
    "签名簇 × 版本 × 机型数交叉读数");
  expect(codeee.label && codeee.label.message.includes("执行时间超过上限(N")
    && codeee.label.script === "HSV_TO_RGB 行166", "簇标签：数字抹 N、行号保留");
  expect(codeee.label.message_raw.includes("141685ms"), "簇标签另存未归一的原文一枚（判读侧能核对数字）");
  const modernSig = stats.signatures.find((item) => item.sig === bodyOf("native-method-modern").expect.sig_code);
  expect(!!modernSig && modernSig.incidents === 1 && modernSig.devices === 1,
    "0.2.39 那一簇单独一条：1 次上传 / 1 起事故 / 1 台机");
  expect(stats.signatures_total === 2, "夹具里只有两个签名簇，其余全在无签名桶");

  const noSig = stats.no_signature;
  expect(noSig.occurrences === 6 && noSig.incidents === 5,
    "无签名桶：静默退出（2 次上传/1 起）+ 退化 3 + 探针 1，重复的不双计");
  expect(noSig.degraded_occurrences === 3, "无签名桶里如实标出退化份数（本轮真实 3 份的形状）");
  expect(noSig.devices === 2, "无签名桶的机型数：退化与探针没有设备行 ⇒ 只数得出 2 台机");
  const unknownVersion = stats.versions.find((item) => item.version === "?");
  expect(!!unknownVersion && unknownVersion.occurrences === 4 && unknownVersion.incidents === 4,
    "ver=? 桶在版本表里单列（退化 3 份 + 探针 1 份）");
  expect(unknownVersion.signatures === 0, "ver=? 里一个签名簇都不许算");
  expect(unknownVersion.no_signature_occurrences === 4, "ver=? 的份全部计入无签名");
  const modernVersion = stats.versions.find((item) => item.version === "0.2.39");
  expect(modernVersion.occurrences === 3 && modernVersion.signatures === 1
    && modernVersion.no_signature_occurrences === 2,
    "0.2.39 一行：3 次上传 / 1 个签名簇 / 2 次上传读不出签名（静默退出的两次都算条数）");
  expect(stats.signatures.every((item) => item.occurrences >= item.incidents), "每簇的上传数不许小于事故数");

  // ---- 4b. /stats 时间窗（DBG-TOOLING 波）：?windowDays=N 只算窗口内的 occ；缺省响应不变 ----
  const wkv = makeKv();
  await postReport(wkv, bodyOf("step-limit-legacy").body, "eratw-report-20261117-window-a.txt");
  await postReport(wkv, bodyOf("step-limit-legacy").body, "eratw-report-20261117-window-b.txt");
  // 窗外旧键：手写 occ 键（毫秒 = 200 天前；fp 段按解析口径不校验十六进制，用真形指纹）
  const oldMs = Date.now() - 200 * 24 * 60 * 60 * 1000;
  wkv.store.set(`occ/${"f".repeat(64)}/${oldMs}-c-0-v9-dev9-sig1`, "1");
  const noWin = (await getRaw(wkv, `/stats?token=${TOKEN}`)).json;
  expect(noWin.window === undefined, "不带 windowDays 时不出 window 段（响应逐键不变，向后兼容）");
  expect(noWin.occurrences === 3, "主表口径不受窗口参数影响（全量 3 条 occ）");
  const win = (await getRaw(wkv, `/stats?token=${TOKEN}&windowDays=7`)).json;
  expect(!!win.window && win.window.days === 7, "windowDays=7 出 window 段");
  expect(win.window.occurrences === 2 && win.window.incidents === 1,
    "窗口只算窗内 occ：两次 POST（同内容去重 1 起）+ 旧键不进窗");
  expect(win.window.kinds.length === 1 && win.window.kinds[0].kind_code !== "c",
    "窗内 kinds 只有脚本族（崩溃族旧键被切在窗外）");
  expect(win.window.signatures.length === 1 && win.window.signatures[0].occurrences === 2,
    "窗内签名表只含无签名过滤后的窗内簇");
  for (const bad of ["0", "91", "abc", "7.5"]) {
    const badRes = await getRaw(wkv, `/stats?token=${TOKEN}&windowDays=${bad}`);
    expect(badRes.response.status === 400, `windowDays=${bad} 必须 400（不给错表）`);
  }

  // ---- 5. /reports 与 /reindex ----
  const listing = (await getRaw(kv, `/reports?token=${TOKEN}`)).json;
  expect(listing.count === rawKeys(kv).length, "/reports 只出正文键，条数 = 去重后事故数");
  expect(listing.reports.every((k) => k.startsWith("eratw/")), "/reports 不漏 occ/idx/lbl 内部键");
  expect(listing.reports[0] >= listing.reports[listing.reports.length - 1] || listing.reports.length === 1,
    "/reports 仍按字典序倒出（最新在前）");

  // 历史回填：另开一个桩，塞两条「去重版上线前」的键（一条真报告、一条没标记的杂项）
  const legacyKey = "eratw/2026-11-02/1793594714034-eratw-report-20261102-124513.txt";
  const silent = bodyOf("silent-exit-trail");
  const backfillKv = makeKv();
  await backfillKv.put(legacyKey, silent.body);
  await backfillKv.put("eratw/2026-11-02/1793594714999-blob.txt", "这段没有报告标记 ⇒ 回填要如实跳过");
  const reindexResponse = await worker.fetch(
    new Request(`https://eratw.example/reindex?token=${TOKEN}&limit=500`, { method: "POST" }),
    makeEnv(backfillKv),
    {}
  );
  const reindexJson = await reindexResponse.json();
  expect(reindexResponse.status === 200 && reindexJson.scanned === 2, "/reindex 按 limit 扫正文键");
  expect(reindexJson.indexed === 1 && reindexJson.skipped === 1, "回填：有标记的入库、没标记的如实跳过");
  expect(occKeys(backfillKv).length === 1, "回填写出 1 条 occ");
  expect(rawKeys(backfillKv).length === 2, "回填不新增正文（历史那条本来就在，杂项也不算正文）");
  expect(occTail(occKeys(backfillKv)[0]).ms === "1793594714034",
    "回填的毫秒取自已有正文键名（不是 Date.now ⇒ 重跑幂等）");
  await (await worker.fetch(
    new Request(`https://eratw.example/reindex?token=${TOKEN}&limit=500`, { method: "POST" }),
    makeEnv(backfillKv),
    {}
  )).json();
  expect(occKeys(backfillKv).length === 1, "/reindex 幂等：重跑同一份正文不新增 occ");
  const backfillStats = (await getRaw(backfillKv, `/stats?token=${TOKEN}`)).json;
  expect(backfillStats.incidents === 1 && backfillStats.no_signature.incidents === 1,
    "回填的那份静默退出进无签名桶（ver=0.2.39、带轨迹）");
  expect(backfillStats.signatures.length === 0, "静默退出没有签名 ⇒ 签名表如实为空");
  expect(backfillStats.no_signature.degraded_occurrences === 0, "带轨迹的静默退出不算退化报告");
  const backfillListing = (await getRaw(backfillKv, `/reports?token=${TOKEN}`)).json;
  expect(backfillListing.reports.includes(legacyKey), "回填后仍能按原正文键取历史原文");

  const missing = await getRaw(kv, `/sample/${"f".repeat(64)}?token=${TOKEN}`);
  expect(missing.response.status === 404, "指纹没有索引时 /sample 回 404（不许假 200）");
  const badFp = await getRaw(kv, `/sample/not-a-fp?token=${TOKEN}`);
  expect(badFp.response.status === 400, "非法指纹回 400");
  // 畸形百分号编码在 decodeURIComponent 里会抛 URIError：两条读面都要回 400，不许冒成 Worker 500。
  const badSampleEscape = await worker.fetch(
    new Request(`https://eratw.example/sample/%ZZ?token=${TOKEN}`), makeEnv(kv), {},
  );
  expect(badSampleEscape.status === 400, "畸形百分号编码的 /sample/ 回 400");
  const emptyReportKey = await worker.fetch(
    new Request(`https://eratw.example/report/?token=${TOKEN}`), makeEnv(kv), {},
  );
  expect(emptyReportKey.status === 400, "空的 /report/ 键名回 400");
  const badReportEscape = await worker.fetch(
    new Request(`https://eratw.example/report/%ZZ?token=${TOKEN}`), makeEnv(kv), {},
  );
  expect(badReportEscape.status === 400, "畸形百分号编码的 /report/<键> 回 400");
  expect(labelKeys(kv).length === 2, "lbl 每个签名簇一条（两簇 ⇒ 两条，不随上传数涨）");

  // ---- 6. 不丢报告：正文写不进去就是 5xx，让 App 留着文件重发 ----
  const failing = makeKv();
  failing.setFailBodyPut(true);
  const lostGuard = await postReport(failing, bodyOf("native-method-modern").body, "eratw-report-20261104-100000.txt");
  expect(lostGuard.status === 500, "KV 写正文失败必须回 5xx（咽成 2xx 就是丢报告）");
  const half = makeKv();
  await postReport(half, bodyOf("native-method-modern").body, "eratw-report-a.txt");
  half.setFailBodyPut(true);
  const probeFail = await postReport(half, bodyOf("probe").body, "eratw-report-b.txt");
  expect(probeFail.status === 500, "新内容的正文写不进也回 5xx（occ 已留痕，重发不双计）");
  expect(occKeys(half).length === 2 && rawKeys(half).length === 1, "失败时 occ 留痕、正文不脏写");

  // ---- 7. 更新面不许被我动到 ----
  const updates = makeEnv(makeKv());
  const full = await worker.fetch(new Request("https://eratw.example/updates/demo.apk"), updates, {});
  expect(full.status === 200 && (await full.text()) === "0123456789", "更新面全量仍 200");
  const ranged = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk", { headers: { Range: "bytes=4-6" } }),
    updates, {}
  );
  expect(ranged.status === 206 && (await ranged.text()) === "456", "更新面 Range 仍 206");
  const beyond = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk", { headers: { Range: "bytes=99-" } }),
    updates, {}
  );
  expect(beyond.status === 416, "更新面越界仍 416");
  // 统计内部对象与 APK 同桶，但不能顺着 /updates/ 被翻出来。
  const internalPlayer = await worker.fetch(
    new Request(`https://eratw.example/updates/player/${"a".repeat(64)}`), makeEnv(makeKv()), {},
  );
  expect(internalPlayer.status === 404, "统计内部 player/ 前缀不许被当更新产物下载");
  const internalActive = await worker.fetch(
    new Request("https://eratw.example/updates/active/2026-11-08/" + "a".repeat(64)), makeEnv(makeKv()), {},
  );
  expect(internalActive.status === 404, "统计内部 active/ 前缀同样拒收");
  // 其余同桶内部前缀（site/ 站点统计、meta/ 玩家数快照、market/ 市场待审）此前漏在拒收表外：
  // 往桶里真放对象，证明 404 是前缀闸拦下的，不是「键不存在」凑巧 404。
  for (const [internalKey, label] of [
    ["site/rollup.json", "站点统计 site/ 前缀"],
    ["site/peak-dau.json", "站点活跃峰值"],
    [`site/visitor/${"b".repeat(32)}`, "站点访客键"],
    ["meta/player-count.json", "玩家数快照 meta/ 前缀"],
    ["market/pending/demo-1.0.0-1.zip", "市场待审原件 market/ 前缀"],
  ]) {
    const keepBucket = makeR2();
    keepBucket.store.set(internalKey, { body: "internal", size: 8, uploaded: new Date() });
    const kept = await worker.fetch(
      new Request(`https://eratw.example/updates/${internalKey}`), makeEnv(makeKv(), keepBucket), {},
    );
    expect(kept.status === 404, `${label} 不许被 /updates/ 当更新产物下载（对象存在也 404）`);
  }

  // 产物名里的 `+`（2026-12-09 玩家报「镜像下不动」的那条）：键名不解码就必然落空，
  // 字面 `+` 与转义 `%2B` 必须命中同一个 R2 对象。
  const plusBucket = makeR2();
  plusBucket.store.set("eraTW4.981-0.2.490+34-full.apk", { body: "plus-body", size: 9 });
  const plusEnv = makeEnv(makeKv(), plusBucket);
  const plusPlain = await worker.fetch(
    new Request("https://eratw.example/updates/eraTW4.981-0.2.490+34-full.apk"), plusEnv, {},
  );
  expect(plusPlain.status === 200 && (await plusPlain.text()) === "plus-body",
    "字面 + 的产物名照常取到（回归护栏）");
  const plusEncoded = await worker.fetch(
    new Request("https://eratw.example/updates/eraTW4.981-0.2.490%2B34-full.apk"), plusEnv, {},
  );
  expect(plusEncoded.status === 200 && (await plusEncoded.text()) === "plus-body",
    "转义 %2B 要解码后再查 R2（不解码即 404，玩家拿不到包）");
  const plusRange = await worker.fetch(
    new Request("https://eratw.example/updates/eraTW4.981-0.2.490%2B34-full.apk",
      { headers: { Range: "bytes=5-8" } }),
    plusEnv, {},
  );
  expect(plusRange.status === 206 && (await plusRange.text()) === "body",
    "转义名同样吃 Range（断点续传不因解码而断）");
  // 非 ASCII 产物名走百分号形式也必须取到，键名两侧对齐
  plusBucket.store.set("口上包-1.0.zip", { body: "kojo", size: 4 });
  const cjk = await worker.fetch(
    new Request(`https://eratw.example/updates/${encodeURIComponent("口上包-1.0.zip")}`), plusEnv, {},
  );
  expect(cjk.status === 200 && (await cjk.text()) === "kojo", "编码的中文产物名同样解码命中");
  // 编码面绕闸：解码之后才过两道拒收闸，畸形百分号序列不许兜成 500。
  const badEscape = await worker.fetch(
    new Request("https://eratw.example/updates/demo%ZZ.apk"), makeEnv(makeKv()), {},
  );
  expect(badEscape.status === 400, "畸形百分号编码回 400，不把客户端坏 URL 变成 Worker 500");
  // 裸 `%2e%2e/` 在 URL 解析阶段就被当双点段折掉（pathname 直接成 `/player/…`，进不了这一支）；
  // 斜杠也编码起来伪装成单段的 `..%2Fplayer%2F…` 才会原样落进 handler —— 只有解码后才看得出是 `..`。
  const sneakDot = await worker.fetch(
    new Request(`https://eratw.example/updates/%2e%2e%2fplayer%2f${"a".repeat(64)}`), makeEnv(makeKv()), {},
  );
  expect(sneakDot.status === 400, "解码出来的 .. 一律拒（闸开在解码之后，编码面挡不住）");
  const sneakInternal = await worker.fetch(
    new Request(`https://eratw.example/updates/%70layer/${"a".repeat(64)}`), makeEnv(makeKv()), {},
  );
  expect(sneakInternal.status === 404, "编码面拼出的 player/ 前缀同样拒收");
  const usage = await getRaw(makeKv(), `/?token=${TOKEN}`);
  expect(usage.json.usage["聚合"].includes("/stats"), "首页 usage 把新面写出来（判读侧找得到入口）");
  expect(usage.json.usage["玩家数"].includes("D1"), "首页 usage 写明玩家数读 D1 计数器、不占 KV 额度");

  // ---- 8. 匿名玩家数：登记去重 / 徽章公开 / 今日活跃（存储面 = R2 账本 + D1 单读面）----
  const pkv = makeKv();
  const p2 = makeR2();
  const pdb = makeSiteD1();
  const idA = "a".repeat(64);
  const idB = "b".repeat(64);
  const presenceBody = (id) => JSON.stringify({ kind: "player-presence", id });
  const playerKeys = (bucket) => [...bucket.store.keys()].filter((k) => k.startsWith("player/"));
  const activeKeys = (bucket) => [...bucket.store.keys()].filter((k) => k.startsWith("active/"));
  const today = new Date().toISOString().slice(0, 10);

  const firstPing = await postReport(pkv, presenceBody(idA), "presence-a.txt", p2, pdb);
  const firstPingJson = await firstPing.json();
  expect(firstPing.status === 200 && firstPingJson.new === true && firstPingJson.day === today,
    "首次匿名登记回 200、标 new、日界取服务端 UTC");
  expect(playerKeys(p2).length === 1, "首次登记只落一个 player/ 对象");
  expect(p2.store.get(`player/${idA}`).body === today, "累积对象的值只有首次见到的 UTC 日");

  const dupPing = await postReport(pkv, presenceBody(idA), "presence-a-retry.txt", p2, pdb);
  const dupJson = await dupPing.json();
  expect(dupPing.status === 200 && dupJson.new === false, "同 id 重发仍回 2xx（App 才不会无限补发）");
  expect(playerKeys(p2).length === 1, "重发不新增玩家（不可变键去重，不是读改写计数器）");
  expect(activeKeys(p2).length === 1, "同一天的活跃心跳也只占一个对象");

  const secondPing = await postReport(pkv, presenceBody(idB), "presence-b.txt", p2, pdb);
  expect(secondPing.status === 200 && (await secondPing.json()).new === true, "第二个 id 是另一个玩家");
  expect(playerKeys(p2).length === 2 && activeKeys(p2).length === 2,
    "两个玩家 = 两条累积对象 + 两条今日对象");

  expect(activeKeys(p2).every((k) => k.startsWith(`active/${today}/`)),
    "活跃键按 UTC 日前缀隔离（R2 没有 KV 的 expirationTtl，不靠过期收尸）");
  expect(p2.putCalls.every((k) => k.startsWith("player/") || k.startsWith("active/")),
    "登记只写统计内部两个前缀，不碰 demo.apk 等更新产物");

  // 零 KV 占用：另起一组干净计数器，登记完必须还是全零。
  const zeroKv = makeKv();
  const zeroR2 = makeR2();
  await postReport(zeroKv, presenceBody("d".repeat(64)), "presence-zero-kv.txt", zeroR2, makeSiteD1());
  expect(zeroKv.counters.put === 0 && zeroKv.counters.list === 0 &&
    zeroKv.counters.bulk === 0 && zeroKv.counters.single === 0,
  "玩家登记一次 KV 都没碰（写/list/批量读/单键读全为零，额度留给报告与漏斗）");
  expect(zeroR2.counters.head === 1 && zeroR2.counters.put === 2,
    "登记走 R2：一次 head 判新 + 两条 put（累积 + 今日）");

  for (const bad of ["A".repeat(64), "a".repeat(63), "../evil", "zz"]) {
    const before = playerKeys(p2).length;
    const rejected = await postReport(pkv, presenceBody(bad), "presence-bad.txt", p2, pdb);
    expect(rejected.status === 400 && playerKeys(p2).length === before,
      `坏 id（${bad.slice(0, 8)}…）一律 400 且不入库`);
  }
  const extra = await postReport(
    pkv,
    JSON.stringify({ kind: "player-presence", id: idA, ip: "1.2.3.4", ua: "probe" }),
    "presence-extra.txt",
    p2,
    pdb,
  );
  expect(extra.status === 200 &&
    ![...p2.store.keys()].some((k) => k.includes("1.2.3.4") || k.includes("probe")),
  "多带的字段不进任何对象键（服务端不存 IP / UA）");

  // 新分流不许把漏斗批吞掉，也不许把错误报告当登记。漏斗走 D1，不写 KV、不占 KV 额度。
  const funnelDb = makeD1();
  const funnelEnv = { ...makeEnv(pkv, p2), TELEMETRY_DB: funnelDb };
  const funnelPutBefore = pkv.counters.put;
  const funnelNow = Date.now();
  const funnelPing = await worker.fetch(
    new Request("https://eratw.example/report", {
      method: "POST",
      headers: { "X-Eratw-Token": TOKEN, "X-Eratw-Report-Name": "funnel-after-presence.txt" },
      body: JSON.stringify({
        kind: "update-funnel",
        events: [
          { event: "check_started", at: funnelNow },
          { event: "check_started", at: funnelNow },
          { event: "assets_applied", at: funnelNow, outcome: "success", kind: "block_delta" },
          { event: "assets_applied", at: funnelNow, outcome: "failed", failure: "disk_full" },
          { event: "unknown_event", at: funnelNow },
        ],
      }),
    }),
    funnelEnv,
    {},
  );
  const funnelJson = await funnelPing.json();
  expect(funnelPing.status === 200 && funnelJson.counted === 4,
    "漏斗批照常聚合（5 条里 1 条未知事件被拒，计 4）");
  expect(pkv.counters.put === funnelPutBefore && ![...pkv.store.keys()].some((k) => k.startsWith("funnel/")),
    "漏斗一次 KV 写都不碰（免费 1000 写/日留给错误报告）");
  const funnelDay = new Date(funnelNow).toISOString().slice(0, 10);
  expect(funnelDb.tables.funnel_counts.some((r) => r.day === funnelDay && r.name === "check_started" && r.count === 2) &&
    funnelDb.tables.funnel_counts.some((r) => r.name === "assets_applied/block_delta" && r.count === 1) &&
    funnelDb.tables.funnel_counts.some((r) => r.name === "assets_applied" && r.count === 1),
  "D1 按日+事件名累加，assets_applied 成功/失败分桶正确");
  const funnelRetry = await worker.fetch(
    new Request("https://eratw.example/report", {
      method: "POST",
      headers: { "X-Eratw-Token": TOKEN },
      body: JSON.stringify({ kind: "update-funnel", events: [{ event: "check_started", at: funnelNow }] }),
    }),
    funnelEnv,
    {},
  );
  expect(funnelRetry.status === 200 &&
    funnelDb.tables.funnel_counts.find((r) => r.day === funnelDay && r.name === "check_started").count === 3,
  "同键再次上报在 D1 原子累加（不依赖 KV 读改写）");
  const funnelStatsRes = await worker.fetch(
    new Request(`https://eratw.example/funnel-stats?token=${TOKEN}`),
    funnelEnv,
    {},
  );
  const funnelStats = { response: funnelStatsRes, json: await funnelStatsRes.json() };
  expect(funnelStats.response.status === 200 && funnelStats.json.kind === "update-funnel" &&
    funnelStats.json.days[funnelDay].check_started === 3 &&
    funnelStats.json.days[funnelDay]["assets_applied/block_delta"] === 1,
  "/funnel-stats 改读 D1，回包形状与旧 KV 口径一致");
  const funnelFailDb = makeD1();
  funnelFailDb.setFailAll(true);
  const funnelFailRes = await worker.fetch(
    new Request("https://eratw.example/report", {
      method: "POST",
      headers: { "X-Eratw-Token": TOKEN },
      body: JSON.stringify({ kind: "update-funnel", events: [{ event: "check_ok", at: funnelNow }] }),
    }),
    { ...makeEnv(pkv, p2), TELEMETRY_DB: funnelFailDb },
    {},
  );
  expect(funnelFailRes.status === 200 && (await funnelFailRes.json()).counted === 0,
    "D1 故障时漏斗 best-effort 不抛 500（不触发客户端重试风暴）");
  const funnelStatsFail = await worker.fetch(
    new Request(`https://eratw.example/funnel-stats?token=${TOKEN}`),
    { ...makeEnv(pkv, p2), TELEMETRY_DB: funnelFailDb },
    {},
  );
  expect(funnelStatsFail.status === 503, "D1 故障时 /funnel-stats 明确 503");
  const funnelStatsNoDb = await worker.fetch(
    new Request(`https://eratw.example/funnel-stats?token=${TOKEN}`),
    { ...makeEnv(pkv, p2), TELEMETRY_DB: null },
    {},
  );
  expect(funnelStatsNoDb.status === 503, "未绑定 TELEMETRY_DB 时 /funnel-stats 明确 503");

  // 徽章：免令牌、只回总数、一个 id 都不出网；且读的是 D1，不碰 R2 也不碰 KV。
  p2.counters.list = 0;
  p2.counters.get = 0;
  pkv.counters.list = 0;
  const badge = await getRaw(pkv, "/players", p2, pdb);
  expect(badge.response.status === 200, "GET /players 免令牌（shields.io / GitHub camo 拉得到）");
  expect(badge.json.schemaVersion === 1 && badge.json.label === "players" &&
    badge.json.message === "2", "徽章 JSON 是 shields endpoint 形状，message 是累计玩家数");
  expect(badge.json.color === "brightgreen" && badge.json.cacheSeconds === 300,
    "徽章带颜色与 300 秒缓存");
  expect(!JSON.stringify(badge.json).includes(idA) && !JSON.stringify(badge.json).includes(idB),
    "徽章回包里没有任何单个匿名 id");
  expect(badge.response.headers.get("cache-control").includes("max-age=300") &&
    badge.response.headers.get("access-control-allow-origin") === "*",
  "徽章带 Cache-Control 与 CORS（GitHub 图片代理可缓存）");
  expect(p2.counters.list === 0 && p2.counters.get === 0,
    "徽章单读 D1 快路径：0 次 R2 list / get（旧 16 分片列举已删）");
  expect(pkv.counters.list === 0, "徽章读取零 KV list（免费档 1000 次/天 全留给判读面）");

  const activeBadge = await getRaw(pkv, "/players?metric=active", p2, pdb);
  expect(activeBadge.json.label === "active today" && activeBadge.json.message === "2",
    "第二颗徽章出今日活跃");
  const raw = await getRaw(pkv, "/players/raw", p2, pdb);
  expect(raw.json.players === 2 && raw.json.active_today === 2 && raw.json.day === today &&
    raw.json.truncated === false, "/players/raw 原始读数齐全且不截断");
  const head = await worker.fetch(
    new Request("https://eratw.example/players", { method: "HEAD" }), makeEnv(pkv, p2, pdb), {},
  );
  expect(head.status === 200 && (await head.text()) === "", "HEAD 不带 body 仍 200");
  const noPost = await worker.fetch(
    new Request("https://eratw.example/players", { method: "POST" }), makeEnv(pkv, p2, pdb), {},
  );
  expect(noPost.status === 405, "统计面只读，POST 回 405");
  const options = await worker.fetch(
    new Request("https://eratw.example/players", { method: "OPTIONS" }), makeEnv(pkv, p2, pdb), {},
  );
  expect(options.status === 204, "统计面 CORS 预检 204");
  const secretlessEnv = makeEnv(pkv, p2, pdb);
  delete secretlessEnv.REPORT_TOKEN;
  const secretless = await worker.fetch(
    new Request("https://eratw.example/players"), secretlessEnv, {},
  );
  expect(secretless.status === 200, "统计面不依赖 REPORT_TOKEN（读面与判读面解耦）");

  // ---- 9. 额度与故障隔离：KV 挂掉 / R2 挂掉，都不许拖累玩家更新（用户追问）----
  // 把两个存储面分别往最坏里摆：KV 绑定整个没有、KV 全抛错、R2 写/list 抛错。
  // 结论要逐条钉住：更新面只读 R2 且排在令牌/KV 检查之前；统计面也只读 R2；
  // 只有错误报告与漏斗该受 KV 故障影响，且如实回 5xx 让客户端留文件重发。
  const noKvEnv = makeEnv(makeKv(), makeR2());
  delete noKvEnv.REPORTS;
  const updateWithoutKv = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk"), noKvEnv, {},
  );
  expect(updateWithoutKv.status === 200 && (await updateWithoutKv.text()) === "0123456789",
    "REPORTS 绑定整个不存在时，/updates 仍把 APK 完整吐出来（更新面一行 KV 都不碰）");
  const noTokenNoKv = makeEnv(makeKv(), makeR2());
  delete noTokenNoKv.REPORTS;
  delete noTokenNoKv.REPORT_TOKEN;
  const updateWithoutEither = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk"), noTokenNoKv, {},
  );
  expect(updateWithoutEither.status === 200,
    "KV 与令牌双双缺席时更新面仍 200（它排在两个检查之前就返回了）");

  // 绑定整个缺席时，登记与徽章照常 —— 这是「统计面零 KV 调用」最强的证明。
  const kvlessEnv = makeEnv(makeKv(), makeR2(), makeSiteD1());
  delete kvlessEnv.REPORTS;
  const kvlessPing = await worker.fetch(
    new Request("https://eratw.example/report", {
      method: "POST",
      headers: { "X-Eratw-Token": TOKEN },
      body: presenceBody("e".repeat(64)),
    }),
    kvlessEnv, {},
  );
  expect(kvlessPing.status === 200 && (await kvlessPing.json()).new === true,
    "REPORTS 绑定整个不在时玩家登记仍成功（统计面确实不依赖 KV）");
  const kvlessBadge = await worker.fetch(new Request("https://eratw.example/players"), kvlessEnv, {});
  expect(kvlessBadge.status === 200 && (await kvlessBadge.json()).message === "1",
    "REPORTS 绑定整个不在时徽章仍读得出真实数");

  // KV 全抛错（免费档额度打满 / 绑定故障）：登记、徽章、更新三面都不该被牵连。
  const deadKv = makeKv();
  const liveR2 = makeR2();
  const liveDb = makeSiteD1();
  deadKv.setFailAll(true);
  const deadPing = await postReport(deadKv, presenceBody("f".repeat(64)), "presence-dead-kv.txt", liveR2, liveDb);
  expect(deadPing.status === 200, "KV 全抛错时玩家登记仍 200");
  const deadBadge = await getRaw(deadKv, "/players", liveR2, liveDb);
  expect(deadBadge.response.status === 200 && deadBadge.json.message === "1",
    "KV 全抛错时徽章仍出真实数");
  const deadUpdate = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk"), makeEnv(deadKv, liveR2), {},
  );
  expect(deadUpdate.status === 200, "KV 全抛错时 /updates 仍 200");
  const deadReport = await postReport(deadKv, bodyOf("probe").body, "report-dead-kv.txt", liveR2);
  expect(deadReport.status === 500, "KV 全抛错时错误报告如实回 5xx（该失败的地方不许咽成 2xx）");

  // R2 写失败：登记回 503 且不留半键，但 KV 那一面（错误报告）与更新读面照常。
  const quotaKv = makeKv();
  const quotaR2 = makeR2();
  const quotaDb = makeSiteD1();
  const idC = "c".repeat(64);
  quotaR2.setFailPut(true);
  const rejectedPing = await postReport(quotaKv, presenceBody(idC), "presence-quota.txt", quotaR2, quotaDb);
  expect(rejectedPing.status === 503,
    "R2 写失败时登记回 503（客户端留着心跳下次冷启再试，不即时重试风暴）");
  expect(playerKeys(quotaR2).length === 0 && activeKeys(quotaR2).length === 0,
    "R2 写失败不会留下半个玩家对象");
  const afterFailedPing = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk"), makeEnv(quotaKv, quotaR2), {},
  );
  expect(afterFailedPing.status === 200,
    "玩家登记失败后，同一个 Worker 里的 /updates 仍然 200");
  const reportAfterPing = await postReport(quotaKv, bodyOf("probe").body, "report-after-quota.txt", quotaR2);
  expect(reportAfterPing.status === 204,
    "R2 写失败不拖累错误报告：/report 的正文仍照常 204 入库");

  quotaR2.setFailPut(false);
  const retriedPing = await postReport(quotaKv, presenceBody(idC), "presence-retry.txt", quotaR2, quotaDb);
  expect(retriedPing.status === 200 && (await retriedPing.json()).new === true,
    "R2 恢复后重试成功（登记幂等，失败不留脏账）");
  expect(playerKeys(quotaR2).length === 1 && activeKeys(quotaR2).length === 1,
    "重试只落一条累积对象 + 一条今日对象");

  // 读面只读 D1：R2 list 失败不再影响 /players；D1 故障才降级 unknown / 503。
  quotaR2.setFailList(true);
  const badgeDuringR2ListFail = await getRaw(quotaKv, "/players", quotaR2, quotaDb);
  expect(badgeDuringR2ListFail.response.status === 200 && badgeDuringR2ListFail.json.message === "1",
    "R2 list 失败不影响 /players（读面已不列 R2）");
  quotaDb.setFail(true);
  const degradedBadge = await getRaw(quotaKv, "/players", quotaR2, quotaDb);
  expect(degradedBadge.response.status === 200 && degradedBadge.json.message === "unknown" &&
    degradedBadge.json.cacheSeconds === 60,
  "D1 故障时徽章降级成短缓存 unknown，而不是 5xx 坏图");
  const degradedRaw = await getRaw(quotaKv, "/players/raw", quotaR2, quotaDb);
  expect(degradedRaw.response.status === 503, "D1 故障时 raw 面如实回 503，不拿 0 冒充真实读数");
  quotaDb.setFail(false);
  const updateDuringListFail = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk"), makeEnv(quotaKv, quotaR2, quotaDb), {},
  );
  expect(updateDuringListFail.status === 200,
    "统计读面降级时，玩家更新仍然 200");
  const reportDuringListFail = await postReport(
    quotaKv, bodyOf("probe").body, "report-list-fail.txt", quotaR2, quotaDb,
  );
  expect(reportDuringListFail.status === 204,
    "统计读面降级不拖累错误报告（KV 与统计读面彻底解耦）");

  // ---- 10. 站点统计面：浏览/下载去重、D1 玩家聚合、日活峰值、来源白名单 ----
  // 写入：R2 site/ 前缀（账本 + rollup）与 D1 site_visitors / site_downloaders 双写；
  // 读取：D1 单一读面 + R2 rollup/峰值；KV 计数必须保持全零（额度留给报告与漏斗）。
  const skv = makeKv();
  const s2 = makeR2();
  const sdb = makeSiteD1();
  const siteOrigin = "https://37ng17fp2m9rvc3zot7.traesite.cn";
  const sidA = "1".repeat(32);
  const sidB = "2".repeat(32);
  const siteHit = (kind, id, origin = siteOrigin) =>
    worker.fetch(
      new Request("https://eratw.example/site/hit", {
        method: "POST",
        headers: { Origin: origin, "content-type": "text/plain" },
        body: JSON.stringify({ kind, id }),
      }),
      makeEnv(skv, s2, sdb),
      {},
    );
  const siteKeys = (prefix) => [...s2.store.keys()].filter((k) => k.startsWith(prefix));

  const firstView = await siteHit("view", sidA);
  expect(firstView.status === 204, "首次浏览写入回 204");
  expect(siteKeys("site/visitor/").length === 1, "首次浏览落一个终身访客键");
  expect(siteKeys("site/view/").length === 1, "首次浏览落一个当日浏览键");
  await siteHit("view", sidA);
  expect(siteKeys("site/view/").length === 1, "同一 id 同日重复浏览不重复计数（去重）");
  await siteHit("view", sidB);
  expect(siteKeys("site/visitor/").length === 2, "第二个浏览器 id 计入独立访客");

  await siteHit("download", sidA);
  await siteHit("download", sidA);
  expect(siteKeys("site/download/").length === 1, "同一下载人重复点击只计一次");
  await siteHit("download", sidB);
  expect(siteKeys("site/download/").length === 2, "第二个下载人计入独立下载人数");

  const rollupRaw = s2.store.get("site/rollup.json");
  const rollup = JSON.parse(rollupRaw.body);
  expect(rollup.days[today].views === 2 && rollup.days[today].downloads === 2,
    "rollup 按 UTC 日累计浏览与下载（各 2 人）");
  expect(sdb.raw.prepare("SELECT id FROM site_visitors").all().length === 2 &&
    sdb.raw.prepare("SELECT id FROM site_downloaders").all().length === 2,
  "site/hit 同步把访客/下载人写入 D1 去重表（唯一键去重）");

  const badOrigin = await siteHit("view", "3".repeat(32), "https://evil.example");
  expect(badOrigin.status === 403, "非 traesite.cn 来源的写入被白名单拒绝");
  const badId = await siteHit("view", "not-a-hex-id");
  expect(badId.status === 400, "非法 id 一律 400，不许自由文本进键名");
  const badKind = await siteHit("like", sidA);
  expect(badKind.status === 400, "未知事件类型一律 400");
  const optionsHit = await worker.fetch(
    new Request("https://eratw.example/site/hit", { method: "OPTIONS" }), makeEnv(skv, s2, sdb), {},
  );
  expect(optionsHit.status === 204 && optionsHit.headers.get("access-control-allow-origin") === "*",
    "站点写入面 CORS 预检 204 且全开");

  // 玩家聚合：D1 视图 seed 三天前的旧玩家与今天的两个新玩家（stats 只读 D1）；
  // R2 账本同形 seed 仅作对照，读面不读它。
  const dayAgo = (n) => {
    const d = new Date(`${today}T00:00:00Z`);
    d.setUTCDate(d.getUTCDate() - n);
    return d.toISOString().slice(0, 10);
  };
  const s3 = makeR2();
  const s3db = makeSiteD1();
  const pOld = "a".repeat(64);
  const pNew1 = "b".repeat(64);
  const pNew2 = "c".repeat(64);
  const threeDaysAgo = dayAgo(3);
  const seedPlayer = (id, firstDay, activeDays) => {
    s3.store.set(`player/${id}`, { body: firstDay, size: 10, uploaded: new Date() });
    s3db.raw.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)").run(id, firstDay);
    for (const day of activeDays) {
      s3.store.set(`active/${day}/${id}`, { body: "1", size: 1, uploaded: new Date() });
      s3db.raw.prepare("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)").run(day, id);
    }
  };
  seedPlayer(pOld, threeDaysAgo, [threeDaysAgo, today]);
  seedPlayer(pNew1, today, [today]);
  seedPlayer(pNew2, today, [today]);
  s3db.raw.prepare("INSERT OR IGNORE INTO site_visitors (id, first_day) VALUES (?, ?)").run(sidA, today);
  s3db.raw.prepare("INSERT OR IGNORE INTO site_downloaders (id, first_day) VALUES (?, ?)").run(sidB, today);
  s3.store.set("site/rollup.json", {
    body: JSON.stringify({ v: 1, days: { [today]: { views: 7, downloads: 2 } } }),
    size: 80,
    uploaded: new Date(),
  });

  const statsNoToken = makeEnv(makeKv(), s3, s3db);
  delete statsNoToken.REPORT_TOKEN;
  const statsRes = await worker.fetch(
    new Request("https://eratw.example/site/stats", { headers: { Origin: siteOrigin } }),
    statsNoToken,
    {},
  );
  const siteStats = await statsRes.json();
  expect(statsRes.status === 200, "站点统计读取不需要令牌（公开只读）");
  expect(statsRes.headers.get("access-control-allow-origin") === "*" &&
    statsRes.headers.get("cache-control").includes("max-age=300"),
  "站点统计带 CORS 与 300 秒缓存头");
  expect(siteStats.site.visitors === 1 && siteStats.site.downloaders === 1,
    "累计独立访客 / 下载人来自 D1 去重表");
  expect(siteStats.site.today_views === 7 && siteStats.site.today_downloads === 2,
    "今日浏览 / 下载读 rollup");
  expect(siteStats.site.days.length === 14 && siteStats.site.days[13].day === today,
    "站点曲线固定 14 个 UTC 日、升序、最后一天是今天");
  expect(siteStats.players.total === 3, "当前玩家数 = D1 site_totals.players");
  expect(siteStats.players.today_new === 2, "今日新增玩家 = D1 site_daily.new_players");
  expect(siteStats.players.today_active === 3, "今日活跃 = D1 site_daily.dau");
  expect(siteStats.players.today_new_active === 2, "今日新增日活 = new_players（同批写入恒等）");
  expect(siteStats.players.peak_dau === 3 && siteStats.players.peak_day === today, "历史最高日活取窗口内最大值");
  const oldDay = siteStats.players.days.find((entry) => entry.day === threeDaysAgo);
  expect(oldDay && oldDay.new_players === 1 && oldDay.dau === 1 && oldDay.new_active === 1,
    "历史日的每日新增玩家 / 日活 / 新增日活按 D1 逐日聚合");
  expect(siteStats.players.days.every((entry) => entry.day !== today || entry.dau === 3),
    "今日日活与 D1 site_daily 一致");
  expect(siteStats.players.retained_from === threeDaysAgo, "retained_from 取首个 dau > 0 的 UTC 日");

  const peakStored = JSON.parse(s3.store.get("site/peak-dau.json").body);
  expect(peakStored.count === 3 && peakStored.day === today, "峰值日活持久化，活跃键过期后也不丢");
  expect(s3.counters.list === 0, "/site/stats 不再列举 R2（读面只剩 D1 + rollup/峰值 get）");
  expect(skv.counters.put === 0 && skv.counters.list === 0 &&
    skv.counters.bulk === 0 && skv.counters.single === 0,
  "站点统计面一次 KV 都没碰（读写全在 D1/R2）");

  // ---- 11. D1 读面没有翻页上限：同时活跃 > 5000 也不截断（旧 R2 5 页上限已删）----
  const bigDb = makeSiteD1();
  const bigId = (i) => i.toString(16).padStart(64, "0");
  const insBigPlayer = bigDb.raw.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)");
  const insBigActive = bigDb.raw.prepare("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)");
  bigDb.raw.exec("BEGIN");
  for (let i = 0; i < 5001; i++) {
    insBigPlayer.run(bigId(i), today);
    insBigActive.run(today, bigId(i));
  }
  bigDb.raw.exec("COMMIT");
  const bigStats = await (await worker.fetch(
    new Request("https://eratw.example/site/stats"), makeEnv(makeKv(), makeR2(), bigDb), {},
  )).json();
  expect(bigStats.players.today_active === 5001 && bigStats.players.total === 5001,
    "超 5000 个今日活跃也精确计数（无分页上限）");
  expect(bigStats.players.active_truncated === false && bigStats.players.truncated === false,
    "D1 读面两个截断旗标恒为 false（字段形状保留）");
  expect(bigStats.players.today_new_active === 5001 && bigStats.players.today_new === 5001,
    "new_active 复用 new_players：5001 人同批写入完全相等");

  // ---- 12. 第三方内容故障 m 码（TP-FAULT C 路）：类型码 / 签名盐 / 独立计数 / writeLabel 跳过 ----
  const TP_KIND = "第三方内容故障";
  expect(kindCodeOf(TP_KIND) === "m", "kindCodeOf 精确识别第三方内容故障 ⇒ m");
  expect(KIND_LABELS.m === TP_KIND, "KIND_LABELS.m 与 A lane 的 REPORT_KIND 逐字一致");
  expect(kindCodeOf("应用崩溃") === "c" && kindCodeOf("脚本运行报错") === "r" &&
    kindCodeOf("启动流程异常") === "t" && kindCodeOf("启动失败") === "s" &&
    kindCodeOf("UI线程异常") === "u" && kindCodeOf("装载警告") === "w" &&
    kindCodeOf("诊断汇总") === "d" && kindCodeOf("上次异常退出") === "x" &&
    kindCodeOf("其余") === "o" && kindCodeOf("") === "n",
  "老类型码逐字不变（m 的插入没挤掉任何既有码）");

  // 同一报错文本只换报告类型一行 ⇒ 哈希输入的消息/脚本部分完全相同，只有盐不同。
  const legacyOwn = bodyOf("step-limit-legacy");
  const tpBody = legacyOwn.body.replace("报告类型：启动失败", `报告类型：${TP_KIND}`);
  expect(tpBody !== legacyOwn.body, "m 类夹具：只改报告类型一行，报错文本逐字不动");
  const sigKv = makeKv();
  await postReport(sigKv, legacyOwn.body, "tp-own-baseline.txt");
  await postReport(sigKv, tpBody, "tp-thirdparty.txt");
  const sigOccs = occKeys(sigKv).map(occTail);
  const ownSig = sigOccs.find((o) => o.kindCode === "s").sigCode;
  const tpSig = sigOccs.find((o) => o.kindCode === "m").sigCode;
  expect(ownSig === legacyOwn.expect.sig_code && ownSig === "a7750c54",
    "自有桶签名码与基线 e452ed176 逐字节相同（老聚类不漂移）");
  expect(tpSig === "a154dae8",
    "m 签名码 = sha256(thirdparty\\u001f + 历史哈希输入).slice(0,8)（盐逐字节对拍）");
  expect(tpSig !== ownSig, "同一报错文本在 m 与自有桶的签名码不同（不会合并成一簇）");
  expect(sigOccs.length === 2, "两种类型各留一条 occ，m 独立计数");

  // 第二个老类型（0.2.39 脚本运行报错）也钉死，防止只护住一个老簇。
  const modernOwn = bodyOf("native-method-modern");
  const modernSigKv = makeKv();
  await postReport(modernSigKv, modernOwn.body, "tp-own-modern.txt");
  const modernSigBaseline = occTail(occKeys(modernSigKv)[0]).sigCode;
  expect(modernSigBaseline === modernOwn.expect.sig_code && modernSigBaseline === "9bcc9efd",
    "0.2.39 脚本运行报错签名码与基线逐字节相同");

  // m 进独立 kinds 桶：既不被 c/r 吞，也不进 THROTTLED_KIND（脚本运行报错）那一类。
  const tpStats = (await getRaw(sigKv, `/stats?token=${TOKEN}`)).json;
  const tpKind = tpStats.kinds.find((k) => k.kind_code === "m");
  expect(!!tpKind && tpKind.label === TP_KIND && tpKind.occurrences === 1,
    "/stats 的 m 桶独立计数、标签为第三方内容故障");
  expect(!tpStats.kinds.some((k) => k.kind_code === "r"),
    "m 报告不进脚本运行报错（THROTTLED_KIND）桶");
  expect(tpStats.signatures.length === 2, "m 与自有桶是两个签名簇（盐确实生效）");

  // writeLabel 的 NO_SIGNATURE_CODE 跳过逻辑保持原样：m 类无信息/无脚本位置照样不写 lbl。
  const noMsg = bodyOf("minimal-degraded-no-message");
  const tpNoMsgBody = noMsg.body.replace("报告类型：应用崩溃", `报告类型：${TP_KIND}`);
  expect(tpNoMsgBody !== noMsg.body, "m 类无信息夹具：只改报告类型一行");
  const skipKv = makeKv();
  await postReport(skipKv, tpNoMsgBody, "tp-nosig.txt");
  expect(occTail(occKeys(skipKv)[0]).sigCode === "nosig", "无信息无脚本位置的 m 报告仍是 nosig");
  expect(labelKeys(skipKv).length === 0,
    "NO_SIGNATURE_CODE 继续跳过 writeLabel（m 类也不写 lbl，跳过条件没被改）");
  const skipStats = (await getRaw(skipKv, `/stats?token=${TOKEN}`)).json;
  expect(skipStats.signatures.length === 0 && skipStats.no_signature.occurrences === 1,
    "跳过标签的 m 报告落无签名桶，签名表不无中生有");
  const withMsgKv = makeKv();
  await postReport(withMsgKv, tpBody, "tp-with-msg.txt");
  expect(labelKeys(withMsgKv).length === 1,
    "有信息有脚本位置的 m 报告照常写 lbl（跳过条件没被扩大）");

  // ---- 13. 口上资源标签与评价（P9-1/P9-2，DESIGN.md §22）----
  const KOJO_SALT = "test-kojo-salt-0123456789abcdef";
  const KOJO_ADMIN = "test-admin-token-never-printed";
  const installA = "a".repeat(64);
  const installB = "b".repeat(64);
  const installC = "c".repeat(64);
  const installD = "d".repeat(64);
  const kojoEnv = (d1, r2 = makeR2(), extra = {}) => ({
    REPORT_TOKEN: TOKEN,
    REPORTS: makeKv(),
    TELEMETRY: r2,
    KOJO_DB: d1,
    KOJO_ID_SALT: KOJO_SALT,
    KOJO_ADMIN_TOKEN: KOJO_ADMIN,
    KOJO_FEEDBACK_ENABLED: "true",
    ...extra,
  });
  async function kojoCall(d1, method, path, body, opts = {}) {
    const headers = { "content-type": "application/json; charset=utf-8" };
    if (opts.admin) headers.authorization = `Bearer ${KOJO_ADMIN}`;
    const init = { method, headers };
    if (body !== undefined) init.body = typeof body === "string" ? body : JSON.stringify(body);
    const res = await worker.fetch(
      new Request(`https://eratw.example${path}`, init),
      kojoEnv(d1, opts.r2, opts.env),
      {},
    );
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch (_) { /* 非 JSON 响应 */ }
    return { status: res.status, json, text, headers: res.headers };
  }
  const kojoTags = (d1, installId, targetKey, tagIds, opts) =>
    kojoCall(d1, "PUT", "/kojo/feedback/tags", { schemaVersion: 1, installId, targetKey, tagIds }, opts);
  const kojoReview = (d1, installId, targetKey, id, body, clientEventId, opts) =>
    kojoCall(d1, "POST", "/kojo/feedback/reviews", {
      schemaVersion: 1, installId, targetKey, id,
      clientEventId: clientEventId || `evt-${id}`, body,
    }, opts);
  const kojoAdmin = (d1, method, path, body) => kojoCall(d1, method, path, body, { admin: true });
  const countTag = (d1, targetKey, tagId) => {
    const row = d1.tables.tag_counts.find((r) => r.target_key === targetKey && r.tag_id === tagId);
    return row ? Number(row.n) : 0;
  };
  const kojoFetch = (d1, method, path, body, extraEnv = {}) =>
    worker.fetch(
      new Request(`https://eratw.example${path}`, {
        method,
        headers: { "content-type": "application/json; charset=utf-8" },
        body: typeof body === "string" ? body : JSON.stringify(body),
      }),
      kojoEnv(d1, makeR2(), extraEnv),
      {},
    );

  // 13.1 无 D1 / 路由在 REPORT_TOKEN 门之前 / 更新面回归
  const noDbRes = await kojoFetch(undefined, "PUT", "/kojo/feedback/tags", {
    schemaVersion: 1, installId: installA, targetKey: "kojo:1", tagIds: ["pure_love"],
  });
  expect(noDbRes.status === 503, "无 KOJO_DB 时标签写回 503（不崩）");
  const noDbReview = await kojoFetch(undefined, "POST", "/kojo/feedback/reviews", {
    schemaVersion: 1, installId: installA, targetKey: "kojo:1", id: "11111111-1111-4111-8111-111111111111",
    clientEventId: "e", body: "x",
  });
  expect(noDbReview.status === 503, "无 KOJO_DB 时评价写回 503");
  const noDbAdmin = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/admin/pending", { headers: { authorization: `Bearer ${KOJO_ADMIN}` } }),
    kojoEnv(undefined), {},
  );
  expect(noDbAdmin.status === 503, "无 KOJO_DB 时管理接口 503");
  const noTokenEnv = kojoEnv(makeD1());
  delete noTokenEnv.REPORT_TOKEN;
  const noTokenTags = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/tags", {
      method: "PUT", headers: { "content-type": "application/json" },
      body: JSON.stringify({ schemaVersion: 1, installId: installA, targetKey: "kojo:9876351692", tagIds: ["pure_love"] }),
    }),
    noTokenEnv, {},
  );
  expect(noTokenTags.status === 200, "反馈路由排在 REPORT_TOKEN 门之前（不依赖共享上报令牌）");
  const updateAfterKojo = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk"), kojoEnv(makeD1()), {},
  );
  expect(updateAfterKojo.status === 200, "反馈面加入后 /updates 仍 200");

  // 13.2 标签差量计数、幂等、整组覆盖与各类拒绝
  const d1 = makeD1();
  const t1 = await kojoTags(d1, installA, "kojo:9876351692", ["pure_love", "ntr"]);
  expect(t1.status === 200, "标签写入 200");
  expect(countTag(d1, "kojo:9876351692", "pure_love") === 1
    && countTag(d1, "kojo:9876351692", "ntr") === 1, "两个标签计数各 1");
  expect(d1.tables.tag_votes.length === 2, "tag_votes 落两行");
  expect(d1.tables.tag_votes.every((r) => r.user_key.startsWith("u") && !r.user_key.includes(installA)),
    "只存 HMAC user_key，不存原始 installId");
  expect(!JSON.stringify(d1.tables).includes(installA), "D1 全表不含原始 installId");
  const t1dup = await kojoTags(d1, installA, "kojo:9876351692", ["pure_love", "ntr"]);
  expect(t1dup.status === 200
    && countTag(d1, "kojo:9876351692", "pure_love") === 1
    && countTag(d1, "kojo:9876351692", "ntr") === 1
    && d1.tables.tag_votes.length === 2, "同集合重复提交幂等不双计");
  const t1change = await kojoTags(d1, installA, "kojo:9876351692", ["pure_love"]);
  expect(t1change.status === 200, "整组覆盖 200");
  expect(countTag(d1, "kojo:9876351692", "ntr") === 0
    && countTag(d1, "kojo:9876351692", "pure_love") === 1, "移除标签计数递减到 0");
  expect(d1.tables.tag_votes.filter((r) => r.target_key === "kojo:9876351692").length === 1, "tag_votes 差量删除");
  const unknown = await kojoTags(d1, installA, "kojo:9876351692", ["nope"]);
  expect(unknown.status === 400 && unknown.json.code === "tag_unknown", "未知 tagId 400");
  const wrongCat = await kojoTags(d1, installA, "kojo:9876351692", ["valid"]);
  expect(wrongCat.status === 400 && wrongCat.json.code === "tag_unknown", "链接标签不能标到口上目标（错类目）");
  const retiredTag = { id: "__retired_probe", label: "下线探针", group: "probe", mode: "multi", retired: true };
  KOJO_FEEDBACK_SCHEMA.categories[0].tags.push(retiredTag);
  KOJO_TAG_INDEX.set("__retired_probe", { category: "kojo", tag: retiredTag });
  try {
    const retired = await kojoTags(d1, installA, "kojo:9876351692", ["__retired_probe"]);
    expect(retired.status === 400 && retired.json.code === "tag_retired", "退役标签拒绝");
  } finally {
    const idx = KOJO_FEEDBACK_SCHEMA.categories[0].tags.indexOf(retiredTag);
    KOJO_FEEDBACK_SCHEMA.categories[0].tags.splice(idx, 1);
    KOJO_TAG_INDEX.delete("__retired_probe");
  }
  const tooMany = await kojoTags(d1, installA, "kojo:9876351692", Array(17).fill("pure_love"));
  expect(tooMany.status === 400 && tooMany.json.code === "tags_too_many", "超过 16 个标签拒绝");
  const badTarget = await kojoTags(d1, installA, "kojo:bad id!", ["pure_love"]);
  expect(badTarget.status === 400 && badTarget.json.code === "target_invalid", "非法 targetKey 拒绝");

  // 13.3 链接单选覆盖与补丁组互斥
  const linkKey = "link:kojo:9876351692:l7d240c6f2e7a";
  const lv = await kojoTags(d1, installA, linkKey, ["valid"]);
  expect(lv.status === 200 && countTag(d1, linkKey, "valid") === 1, "链接有效票 +1");
  const ld = await kojoTags(d1, installA, linkKey, ["dead"]);
  expect(ld.status === 200 && countTag(d1, linkKey, "dead") === 1 && countTag(d1, linkKey, "valid") === 0,
    "单选覆盖：切到已失效，有效票清零");
  const linkConflict = await kojoTags(d1, installA, linkKey, ["valid", "dead"]);
  expect(linkConflict.status === 400 && linkConflict.json.code === "tag_group_conflict", "同组单选互斥");
  const patchConflict = await kojoTags(d1, installA, "patch:10291806069", ["stable", "buggy"]);
  expect(patchConflict.status === 400 && patchConflict.json.code === "tag_group_conflict", "补丁稳定性组单选互斥");
  const patchOk = await kojoTags(d1, installA, "patch:10291806069", ["stable", "compatible"]);
  expect(patchOk.status === 200, "补丁跨组多选允许");

  // 13.4 评价幂等提交与正文校验
  const d1r = makeD1();
  const rv1 = "11111111-1111-4111-8111-111111111111";
  const create1 = await kojoReview(d1r, installA, "kojo:9876351692", rv1, "口上很好玩", "evt-1");
  expect(create1.status === 201 && create1.json.status === "pending", "新评价 201 pending");
  const retry1 = await kojoReview(d1r, installA, "kojo:9876351692", rv1, "口上很好玩", "evt-1");
  expect(retry1.status === 200 && retry1.json.duplicated === true && d1r.tables.reviews.length === 1,
    "同 id+clientEventId 幂等不重复插");
  const retryEvt = await kojoReview(
    d1r, installA, "kojo:9876351692", "22222222-2222-4222-8222-222222222222", "口上很好玩", "evt-1",
  );
  expect(retryEvt.status === 200 && retryEvt.json.duplicated === true && d1r.tables.reviews.length === 1,
    "同 clientEventId 不同 id 也幂等");
  const badUrl = await kojoReview(d1r, installA, "kojo:9876351692", "33333333-3333-4333-8333-333333333333", "看 https://pan.baidu.com/s/xxx");
  expect(badUrl.status === 400 && badUrl.json.code === "body_url_not_allowed", "含 URL 拒绝");
  const badHtml = await kojoReview(d1r, installA, "kojo:9876351692", "44444444-4444-4444-8444-444444444444", "<script>x</script>");
  expect(badHtml.status === 400 && badHtml.json.code === "body_url_not_allowed", "HTML 标签拒绝");
  const badNul = await kojoReview(d1r, installA, "kojo:9876351692", "55555555-5555-4555-8555-555555555555", "a\u0000b");
  expect(badNul.status === 400 && badNul.json.code === "body_control_char", "NUL 控制字符拒绝");
  const badLong = await kojoReview(d1r, installA, "kojo:9876351692", "66666666-6666-4666-8666-666666666666", "好".repeat(301));
  expect(badLong.status === 400 && badLong.json.code === "body_too_long", "超 300 码位拒绝");
  const emptyReviewBody = await kojoReview(d1r, installA, "kojo:9876351692", "77777777-7777-4777-8777-777777777777", "   \n  ");
  expect(emptyReviewBody.status === 400 && emptyReviewBody.json.code === "body_empty", "空白正文拒绝");
  const badInstall = await kojoReview(d1r, "A".repeat(64), "kojo:9876351692", "88888888-8888-4888-8888-888888888888", "x");
  expect(badInstall.status === 400 && badInstall.json.code === "bad_install_id", "大写/非法 installId 拒绝");
  const badSchema = await kojoCall(d1r, "POST", "/kojo/feedback/reviews", {
    schemaVersion: 2, installId: installA, targetKey: "kojo:1",
    id: "99999999-9999-4999-8999-999999999999", clientEventId: "e", body: "x",
  });
  expect(badSchema.status === 400 && badSchema.json.code === "bad_schema", "schemaVersion 不符拒绝");
  const badCtRes = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/tags", {
      method: "PUT", headers: { "content-type": "text/plain" }, body: "x",
    }),
    kojoEnv(d1r), {},
  );
  const badCtJson = JSON.parse(await badCtRes.text());
  expect(badCtRes.status === 400 && badCtJson.code === "bad_content_type", "非 JSON Content-Type 拒绝");
  const bigBody = JSON.stringify({
    schemaVersion: 1, installId: installA, targetKey: "kojo:1", tagIds: ["pure_love"], pad: "x".repeat(5000),
  });
  const tooBig = await kojoCall(d1r, "PUT", "/kojo/feedback/tags", bigBody);
  expect(tooBig.status === 413, "请求体 >4KB 回 413");

  // 13.5 越权编辑/删除、编辑退回 pending、删除清 body
  const d1e = makeD1();
  const rv2 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
  await kojoReview(d1e, installA, "kojo:9876351692", rv2, "原始评价", "evt-edit");
  const editByB = await kojoCall(d1e, "POST", `/kojo/feedback/reviews/${rv2}/edit`, {
    schemaVersion: 1, installId: installB, body: "B 改的",
  });
  expect(editByB.status === 403 && editByB.json.code === "not_owner", "越权编辑 403");
  const delByB = await kojoCall(d1e, "POST", `/kojo/feedback/reviews/${rv2}/delete`, {
    schemaVersion: 1, installId: installB,
  });
  expect(delByB.status === 403 && delByB.json.code === "not_owner", "越权删除 403");
  const approve = await kojoAdmin(d1e, "POST", `/kojo/feedback/admin/reviews/${rv2}/status`, { status: "published" });
  expect(approve.status === 200, "管理员审核通过 200");
  const editA = await kojoCall(d1e, "POST", `/kojo/feedback/reviews/${rv2}/edit`, {
    schemaVersion: 1, installId: installA, body: "作者修改后的正文",
  });
  expect(editA.status === 200 && editA.json.status === "pending", "作者编辑后退回 pending");
  const rowAfterEdit = d1e.tables.reviews.find((r) => r.id === rv2);
  expect(rowAfterEdit.status === "pending" && rowAfterEdit.body === "作者修改后的正文", "编辑落库且状态 pending");
  const delA = await kojoCall(d1e, "POST", `/kojo/feedback/reviews/${rv2}/delete`, { schemaVersion: 1, installId: installA });
  expect(delA.status === 200 && delA.json.status === "deleted", "作者删除 200");
  const rowAfterDel = d1e.tables.reviews.find((r) => r.id === rv2);
  expect(rowAfterDel.status === "deleted" && rowAfterDel.body === "", "删除置 deleted 并清空正文");
  const missingDelete = await kojoCall(d1e, "POST", "/kojo/feedback/reviews/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb/delete", {
    schemaVersion: 1, installId: installA,
  });
  expect(missingDelete.status === 404, "删除不存在评价 404");

  // 13.6 举报阈值隐藏与幂等
  const d1rep = makeD1();
  const rv3 = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
  await kojoReview(d1rep, installA, "kojo:9876351692", rv3, "可疑评价", "evt-rep");
  await kojoAdmin(d1rep, "POST", `/kojo/feedback/admin/reviews/${rv3}/status`, { status: "published" });
  const repB = await kojoCall(d1rep, "POST", `/kojo/feedback/reviews/${rv3}/report`, { schemaVersion: 1, installId: installB, reason: "广告" });
  expect(repB.status === 200 && repB.json.hidden === false, "首次举报不隐藏");
  const repC = await kojoCall(d1rep, "POST", `/kojo/feedback/reviews/${rv3}/report`, { schemaVersion: 1, installId: installC, reason: "广告" });
  expect(repC.status === 200 && repC.json.hidden === false, "第二次举报未达阈值");
  const repD = await kojoCall(d1rep, "POST", `/kojo/feedback/reviews/${rv3}/report`, { schemaVersion: 1, installId: installD, reason: "广告" });
  expect(repD.status === 200 && repD.json.hidden === true, "第三次举报达阈值置 hidden");
  expect(d1rep.tables.reviews.find((r) => r.id === rv3).status === "hidden", "评价状态 hidden");
  const repDup = await kojoCall(d1rep, "POST", `/kojo/feedback/reviews/${rv3}/report`, { schemaVersion: 1, installId: installB, reason: "广告" });
  expect(repDup.status === 200 && repDup.json.duplicated === true, "同一用户重复举报幂等");
  const repMissing = await kojoCall(d1rep, "POST", "/kojo/feedback/reviews/dddddddd-dddd-4ddd-8ddd-dddddddddddd/report", {
    schemaVersion: 1, installId: installB, reason: "x",
  });
  expect(repMissing.status === 404, "举报不存在评价 404");

  // 13.7 限流 429 + Retry-After
  const d1rl = makeD1();
  let tag429 = null;
  for (let i = 0; i < 31; i++) {
    const r = await kojoTags(d1rl, installA, "kojo:9876351692", ["pure_love"]);
    if (r.status === 429) { tag429 = r; break; }
  }
  expect(!!tag429 && tag429.json.code === "rate_limited" && Number(tag429.headers.get("retry-after")) > 0,
    "标签写入超 30/分钟回 429 + Retry-After");
  const d1rv = makeD1();
  let review429 = null;
  for (let i = 0; i < 6; i++) {
    const id = `00000000-0000-4000-8000-${String(i).padStart(12, "0")}`;
    const r = await kojoReview(d1rv, installA, "kojo:9876351692", id, "评价", `evt-rl-${i}`);
    if (r.status === 429) { review429 = r; break; }
  }
  expect(!!review429 && review429.json.code === "rate_limited", "评价提交超 5/天回 429");
  const d1repRate = makeD1();
  const reportAuthors = ["0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "b"].map((ch) => ch.repeat(64));
  for (let i = 0; i < 11; i++) {
    const id = `10000000-0000-4000-8000-${String(i).padStart(12, "0")}`;
    const cr = await kojoReview(d1repRate, reportAuthors[i], "kojo:9876351692", id, `评价${i}`, `evt-rr-${i}`);
    expect(cr.status === 201, `举报限频夹具评价 ${i} 创建成功`);
  }
  let report429 = null;
  for (let i = 0; i < 11; i++) {
    const id = `10000000-0000-4000-8000-${String(i).padStart(12, "0")}`;
    const r = await kojoCall(d1repRate, "POST", `/kojo/feedback/reviews/${id}/report`, {
      schemaVersion: 1, installId: installA, reason: "广告",
    });
    if (r.status === 429) { report429 = r; break; }
  }
  expect(!!report429 && report429.json.code === "rate_limited" && Number(report429.headers.get("retry-after")) > 0,
    "举报超 10/天回 429 + Retry-After");

  // 13.8 管理令牌与审核
  const d1a = makeD1();
  const noAuth = await kojoCall(d1a, "GET", "/kojo/feedback/admin/pending");
  expect(noAuth.status === 401, "管理接口无令牌 401");
  const wrongAuth = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/admin/pending", { headers: { authorization: "Bearer wrong" } }),
    kojoEnv(d1a), {},
  );
  expect(wrongAuth.status === 401, "错误管理令牌 401");
  const okPending = await kojoAdmin(d1a, "GET", "/kojo/feedback/admin/pending");
  expect(okPending.status === 200 && Array.isArray(okPending.json.reviews), "正确令牌列出待审");
  const noSecretEnv = kojoEnv(d1a);
  delete noSecretEnv.KOJO_ADMIN_TOKEN;
  const noSecret = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/admin/pending", { headers: { authorization: "Bearer x" } }),
    noSecretEnv, {},
  );
  const noSecretJson = JSON.parse(await noSecret.text());
  expect(noSecret.status === 503 && noSecretJson.code === "admin_not_configured", "缺 KOJO_ADMIN_TOKEN 管理接口 503");
  const badStatus = await kojoAdmin(d1a, "POST", "/kojo/feedback/admin/reviews/11111111-1111-4111-8111-111111111111/status", { status: "nope" });
  expect(badStatus.status === 400, "非法审核状态 400");
  const missingStatus = await kojoAdmin(d1a, "POST", "/kojo/feedback/admin/reviews/11111111-1111-4111-8111-111111111111/status", { status: "published" });
  expect(missingStatus.status === 404, "审核不存在评价 404");
  const d1empty = makeD1();
  const rvDel = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
  await kojoReview(d1empty, installA, "kojo:1", rvDel, "x", "evt-del");
  await kojoAdmin(d1empty, "POST", `/kojo/feedback/admin/reviews/${rvDel}/status`, { status: "published" });
  await kojoCall(d1empty, "POST", `/kojo/feedback/reviews/${rvDel}/delete`, { schemaVersion: 1, installId: installA });
  const publishEmpty = await kojoAdmin(d1empty, "POST", `/kojo/feedback/admin/reviews/${rvDel}/status`, { status: "published" });
  expect(publishEmpty.status === 400 && publishEmpty.json.code === "empty_body", "空正文不允许发布");

  // 13.9 关闭开关（变量 + meta）
  const d1off = makeD1();
  const offEnv = kojoEnv(d1off, makeR2(), { KOJO_FEEDBACK_ENABLED: "false" });
  const offTags = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/tags", {
      method: "PUT", headers: { "content-type": "application/json" },
      body: JSON.stringify({ schemaVersion: 1, installId: installA, targetKey: "kojo:1", tagIds: ["pure_love"] }),
    }),
    offEnv, {},
  );
  const offTagsJson = JSON.parse(await offTags.text());
  expect(offTags.status === 503 && offTagsJson.code === "feedback_disabled", "变量开关关闭写接口 503");
  const offReview = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/reviews", {
      method: "POST", headers: { "content-type": "application/json" },
      body: JSON.stringify({ schemaVersion: 1, installId: installA, targetKey: "kojo:1", id: "11111111-1111-4111-8111-111111111111", clientEventId: "e", body: "x" }),
    }),
    offEnv, {},
  );
  expect(offReview.status === 503, "开关关闭时评价写接口 503");
  const offAdmin = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/admin/pending", { headers: { authorization: `Bearer ${KOJO_ADMIN}` } }),
    offEnv, {},
  );
  expect(offAdmin.status === 200, "管理接口在关闭写入口时仍可用");
  const d1meta = makeD1();
  d1meta.tables.meta.push({ key: "enabled", value: "false" });
  const metaOff = await kojoTags(d1meta, installA, "kojo:1", ["pure_love"]);
  expect(metaOff.status === 503 && metaOff.json.code === "feedback_disabled", "meta.enabled=false 同样关闭");

  // 13.10 Cron 聚合快照：计数、仅 published、camelCase、contentType、空库、超限保留、开关保留
  const d1snap = makeD1();
  const r2snap = makeR2();
  await kojoTags(d1snap, installA, "kojo:9876351692", ["pure_love", "ntr"]);
  await kojoTags(d1snap, installB, "kojo:9876351692", ["pure_love"]);
  const rvPub = "f0000000-0000-4000-8000-000000000001";
  await kojoReview(d1snap, installA, "kojo:9876351692", rvPub, "公开评价正文", "evt-pub");
  await kojoAdmin(d1snap, "POST", `/kojo/feedback/admin/reviews/${rvPub}/status`, { status: "published" });
  const rvPending = "f0000000-0000-4000-8000-000000000002";
  await kojoReview(d1snap, installB, "kojo:9876351692", rvPending, "待审评价", "evt-pending");
  const rvDelSnap = "f0000000-0000-4000-8000-000000000003";
  await kojoReview(d1snap, installA, "kojo:9876351692", rvDelSnap, "将删除", "evt-del");
  await kojoAdmin(d1snap, "POST", `/kojo/feedback/admin/reviews/${rvDelSnap}/status`, { status: "published" });
  await kojoCall(d1snap, "POST", `/kojo/feedback/reviews/${rvDelSnap}/delete`, { schemaVersion: 1, installId: installA });
  const snapEnv = kojoEnv(d1snap, r2snap);
  await worker.scheduled({ cron: "*/15 * * * *" }, snapEnv, { waitUntil() {} });
  const snapObj = r2snap.store.get("kojo/feedback.v1.json");
  expect(!!snapObj, "Cron 写入 kojo/feedback.v1.json");
  const snap = JSON.parse(snapObj.body);
  expect(snap.schemaVersion === 1 && snap.vocabVersion === 1 && typeof snap.generatedAt === "string", "快照顶层字段");
  expect(snap.enabled === true, "正常开关下快照 enabled=true");
  const target = snap.targets["kojo:9876351692"];
  expect(!!target, "快照含目标");
  const pure = target.tags.find((t) => t.id === "pure_love");
  expect(pure && pure.n === 2, "标签计数聚合（pure_love=2）");
  expect(target.tags.find((t) => t.id === "ntr").n === 1, "ntr=1");
  expect(target.reviewTotal === 1, "reviewTotal 只数 published（deleted/pending 不计）");
  expect(target.reviews.length === 1 && target.reviews[0].id === rvPub
    && target.reviews[0].body === "公开评价正文" && typeof target.reviews[0].createdAt === "number",
  "reviews 仅 published 且 camelCase");
  const putOpt = r2snap.putOptions.find((o) => o.key === "kojo/feedback.v1.json");
  expect(!!putOpt && putOpt.options.httpMetadata.contentType === "application/json; charset=utf-8", "R2 contentType 正确");
  const pendingList = await kojoAdmin(d1snap, "GET", "/kojo/feedback/admin/pending");
  expect(pendingList.status === 200 && pendingList.json.reviews.some((r) => r.id === rvPending), "管理待审列表含 pending 评价");
  const readSnap = await worker.fetch(new Request("https://eratw.example/updates/kojo/feedback.v1.json"), snapEnv, {});
  expect(readSnap.status === 200 && (await readSnap.text()).includes('"schemaVersion":1'), "快照经既有 /updates 直读面公开可取");

  const d1empty2 = makeD1();
  const r2empty = makeR2();
  await worker.scheduled({ cron: "*/15 * * * *" }, kojoEnv(d1empty2, r2empty), { waitUntil() {} });
  const emptySnap = JSON.parse(r2empty.store.get("kojo/feedback.v1.json").body);
  expect(emptySnap.schemaVersion === 1 && Object.keys(emptySnap.targets).length === 0, "空库生成合法快照 targets:{}");

  const d1big = makeD1();
  const r2old = makeR2();
  r2old.store.set("kojo/feedback.v1.json", { body: "OLD-SNAPSHOT", size: 12, uploaded: new Date() });
  await kojoTags(d1big, installA, "kojo:1", ["pure_love"]);
  const bigEnv = kojoEnv(d1big, r2old, { KOJO_MAX_SNAPSHOT_BYTES: "1" });
  const beforePuts = r2old.putCalls.length;
  await worker.scheduled({ cron: "*/15 * * * *" }, bigEnv, { waitUntil() {} });
  expect(r2old.store.get("kojo/feedback.v1.json").body === "OLD-SNAPSHOT", "超限失败保留旧快照不覆盖");
  expect(r2old.putCalls.length === beforePuts, "超限不执行 PUT");

  // 开关关闭语义（DESIGN §22.5）：Cron 仍构建并发布 enabled:false 合法快照，保留既有目标数据；
  // 公开写接口 503（13.9 已覆盖），管理面不受影响。
  const d1off2 = makeD1();
  const r2off = makeR2();
  await kojoTags(d1off2, installA, "kojo:9876351692", ["pure_love"]);
  await worker.scheduled({ cron: "*/15 * * * *" }, kojoEnv(d1off2, r2off, { KOJO_FEEDBACK_ENABLED: "false" }), { waitUntil() {} });
  const offSnap = JSON.parse(r2off.store.get("kojo/feedback.v1.json").body);
  expect(offSnap.enabled === false, "变量开关关闭时 Cron 发布 enabled:false 快照");
  expect(offSnap.targets["kojo:9876351692"]?.tags?.some((t) => t.id === "pure_love" && t.n === 1),
    "enabled:false 快照保留既有目标计数");

  const d1metaOff = makeD1();
  d1metaOff.tables.meta.push({ key: "enabled", value: "false" });
  const r2metaOff = makeR2();
  await worker.scheduled({ cron: "*/15 * * * *" }, kojoEnv(d1metaOff, r2metaOff), { waitUntil() {} });
  expect(JSON.parse(r2metaOff.store.get("kojo/feedback.v1.json").body).enabled === false,
    "meta.enabled=false 时 Cron 同样发布 enabled:false");

  // 乱序/重叠保护：旧对象 generatedAt 更新时跳过 PUT，旧对象原样保留。
  const d1stale = makeD1();
  const r2stale = makeR2();
  const futureSnap = JSON.stringify({ schemaVersion: 1, vocabVersion: 1, generatedAt: "2099-01-01T00:00:00.000Z", enabled: true, targets: {} });
  r2stale.store.set("kojo/feedback.v1.json", { body: futureSnap, size: futureSnap.length, uploaded: new Date() });
  await kojoTags(d1stale, installA, "kojo:1", ["pure_love"]);
  const putsBeforeStale = r2stale.putCalls.length;
  await worker.scheduled({ cron: "*/15 * * * *" }, kojoEnv(d1stale, r2stale), { waitUntil() {} });
  expect(r2stale.putCalls.length === putsBeforeStale, "旧快照 generatedAt 不早于本次构建时跳过 PUT");
  expect(r2stale.store.get("kojo/feedback.v1.json").body === futureSnap, "乱序保护下旧快照原样保留");

  // 13.11 既有 Android 接口回归护栏补充
  const marketInternal = await worker.fetch(
    new Request("https://eratw.example/updates/market/foo.zip"), makeEnv(makeKv()), {},
  );
  expect(marketInternal.status === 404, "/updates/market/ 前缀仍拒收（回归护栏）");
  const updOptions = await worker.fetch(
    new Request("https://eratw.example/updates/demo.apk", { method: "OPTIONS" }), makeEnv(makeKv()), {},
  );
  expect(updOptions.status === 204 && updOptions.headers.get("access-control-allow-origin") === "*", "/updates CORS 预检 204");
  const kojoOptions = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/tags", { method: "OPTIONS" }), kojoEnv(makeD1()), {},
  );
  expect(kojoOptions.status === 204 && kojoOptions.headers.get("access-control-allow-origin") === "*", "反馈面 CORS 预检 204");

  // 13.12 鲁棒性边界：鉴权头、审核分页/note、deleted 终态、举报边界、文本口径、缓存头
  const d1auth = makeD1();
  for (const header of ["Bearer  ", "Basic abc", "Bearer a b", "Bearer"]) {
    const r = await worker.fetch(
      new Request("https://eratw.example/kojo/feedback/admin/pending", { headers: { authorization: header } }),
      kojoEnv(d1auth), {},
    );
    expect(r.status === 401, `畸形 Authorization 头 ${JSON.stringify(header)} 回 401`);
  }
  const lowerBearer = await worker.fetch(
    new Request("https://eratw.example/kojo/feedback/admin/pending", { headers: { authorization: `bearer ${KOJO_ADMIN}` } }),
    kojoEnv(d1auth), {},
  );
  expect(lowerBearer.status === 200, "scheme 大小写不敏感（bearer 小写）");

  const d1page = makeD1();
  for (let i = 0; i < 3; i++) {
    const id = `20000000-0000-4000-8000-${String(i).padStart(12, "0")}`;
    await kojoReview(d1page, installA, "kojo:9876351692", id, `待审${i}`, `evt-page-${i}`);
  }
  const pg1 = await kojoAdmin(d1page, "GET", "/kojo/feedback/admin/pending?limit=2&offset=0");
  expect(pg1.status === 200 && pg1.json.reviews.length === 2 && pg1.json.total === 3 && pg1.json.limit === 2 && pg1.json.offset === 0,
    "pending 分页 limit/offset/total");
  const pg2 = await kojoAdmin(d1page, "GET", "/kojo/feedback/admin/pending?limit=2&offset=2");
  expect(pg2.json.reviews.length === 1, "offset=2 取最后一条");
  const pg3 = await kojoAdmin(d1page, "GET", "/kojo/feedback/admin/pending?limit=999");
  expect(pg3.json.limit === 200, "limit 上限钳制 200");

  const d1note = makeD1();
  const rvNote = "30000000-0000-4000-8000-000000000001";
  await kojoReview(d1note, installA, "kojo:1", rvNote, "正文", "evt-note");
  const noteLong = await kojoAdmin(d1note, "POST", `/kojo/feedback/admin/reviews/${rvNote}/status`, { status: "pending", note: "x".repeat(501) });
  expect(noteLong.status === 400 && noteLong.json.code === "note_invalid", "note 超 500 码位 400");
  const noteCtrl = await kojoAdmin(d1note, "POST", `/kojo/feedback/admin/reviews/${rvNote}/status`, { status: "pending", note: "a\u0000b" });
  expect(noteCtrl.status === 400 && noteCtrl.json.code === "note_invalid", "note 含控制字符 400");
  const noteOk = await kojoAdmin(d1note, "POST", `/kojo/feedback/admin/reviews/${rvNote}/status`, { status: "pending", note: "正常备注" });
  expect(noteOk.status === 200, "合法 note 200");
  const badStatusRes = await kojoAdmin(d1note, "POST", `/kojo/feedback/admin/reviews/${rvNote}/status`, { status: "wat" });
  expect(badStatusRes.status === 400 && badStatusRes.json.code === "bad_status", "非法 status 稳定错误码");

  const d1del = makeD1();
  const rvDel2 = "40000000-0000-4000-8000-000000000001";
  await kojoReview(d1del, installA, "kojo:1", rvDel2, "原始", "evt-del2");
  await kojoAdmin(d1del, "POST", `/kojo/feedback/admin/reviews/${rvDel2}/status`, { status: "published" });
  await kojoCall(d1del, "POST", `/kojo/feedback/reviews/${rvDel2}/delete`, { schemaVersion: 1, installId: installA });
  const editDeleted = await kojoCall(d1del, "POST", `/kojo/feedback/reviews/${rvDel2}/edit`, { schemaVersion: 1, installId: installA, body: "试图复活" });
  expect(editDeleted.status === 404, "deleted 评价作者编辑 404（不复活）");
  const delRow = d1del.tables.reviews.find((r) => r.id === rvDel2);
  expect(delRow.status === "deleted" && delRow.body === "", "编辑被拒后仍 deleted 且 body 为空");
  const adminRestore = await kojoAdmin(d1del, "POST", `/kojo/feedback/admin/reviews/${rvDel2}/status`, { status: "pending" });
  expect(adminRestore.status === 409 && adminRestore.json.code === "review_deleted", "管理面恢复 deleted 评价 409");
  const adminDel = await kojoAdmin(d1del, "POST", `/kojo/feedback/admin/reviews/${rvDel2}/status`, { status: "deleted" });
  expect(adminDel.status === 200, "admin 置 deleted 幂等 200");

  const d1rep2 = makeD1();
  const rvSelf = "50000000-0000-4000-8000-000000000001";
  await kojoReview(d1rep2, installA, "kojo:1", rvSelf, "自评", "evt-self");
  const selfRep = await kojoCall(d1rep2, "POST", `/kojo/feedback/reviews/${rvSelf}/report`, { schemaVersion: 1, installId: installA, reason: "x" });
  expect(selfRep.status === 400 && selfRep.json.code === "report_self_not_allowed", "作者自举报 400");
  const rvDelRep = "50000000-0000-4000-8000-000000000002";
  await kojoReview(d1rep2, installB, "kojo:1", rvDelRep, "将删", "evt-delrep");
  await kojoCall(d1rep2, "POST", `/kojo/feedback/reviews/${rvDelRep}/delete`, { schemaVersion: 1, installId: installB });
  const repDeleted = await kojoCall(d1rep2, "POST", `/kojo/feedback/reviews/${rvDelRep}/report`, { schemaVersion: 1, installId: installA, reason: "x" });
  expect(repDeleted.status === 404, "举报 deleted 评价 404");

  // 文本口径（直接单测 + HTTP 边界），对齐 Rust normalize_review_body
  expect(normalizeKojoReviewBody("a\r\nb\rc").body === "a\nb\nc", "CRLF/孤立 CR 统一为 LF");
  expect(normalizeKojoReviewBody("a\u0080b").error === "body_control_char", "C1 控制字符 U+0080 拒绝");
  expect(normalizeKojoReviewBody("a\tb").error === "body_control_char", "TAB 按 Rust is_control 拒绝");
  expect(normalizeKojoReviewBody("😀".repeat(10)).body === "😀".repeat(10), "emoji 按码位计数放行");
  expect(normalizeKojoReviewBody("e\u0301").body === "e\u0301", "组合字符放行");
  expect(normalizeKojoReviewBody("a\u200Bb").body === "a\u200Bb", "零宽字符非控制字符放行");
  expect(normalizeKojoReviewBody("a\uD800b").error === "body_invalid", "孤立代理项拒绝（不 500/不损坏 UTF-8）");
  expect(normalizeKojoReviewBody("<3").body === "<3", "< 后非字母/斜杠放行");
  expect(normalizeKojoReviewBody("<a").error === "body_url_not_allowed", "< 后接字母拒绝");
  expect(normalizeKojoReviewBody("HTTP://X").error === "body_url_not_allowed", "URL 大小写不敏感拒绝");
  expect(normalizeKojoReviewBody("好".repeat(300)).body.length === 300, "300 码位放行");
  expect(normalizeKojoReviewBody("好".repeat(301)).error === "body_too_long", "301 码位拒绝");
  expect(normalizeKojoReviewBody("x".repeat(1801)).error === "body_too_long", "超长正文拒绝（码位/字节上限）");
  const d1txt = makeD1();
  const ok300 = await kojoReview(d1txt, installA, "kojo:1", "60000000-0000-4000-8000-000000000001", "好".repeat(300), "evt-300");
  expect(ok300.status === 201, "HTTP 300 码位评价 201");
  const bad301 = await kojoReview(d1txt, installA, "kojo:1", "60000000-0000-4000-8000-000000000002", "好".repeat(301), "evt-301");
  expect(bad301.status === 400, "HTTP 301 码位评价 400");
  const loneHttp = await worker.fetch(new Request("https://eratw.example/kojo/feedback/reviews", {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ schemaVersion: 1, installId: installA, targetKey: "kojo:1", id: "60000000-0000-4000-8000-000000000003", clientEventId: "evt-lone", body: "a\uD800b" }),
  }), kojoEnv(d1txt), {});
  expect(loneHttp.status === 400, "HTTP 孤立代理项 400（非 500）");

  const r2cache = makeR2();
  r2cache.store.set("kojo/feedback.v1.json", { body: '{"schemaVersion":1}', size: 18, uploaded: new Date() });
  const cacheRes = await worker.fetch(new Request("https://eratw.example/updates/kojo/feedback.v1.json"), kojoEnv(makeD1(), r2cache), {});
  expect(cacheRes.status === 200 && cacheRes.headers.get("cache-control") === "no-store", "feedback 快照 no-store");
  const apkRes = await worker.fetch(new Request("https://eratw.example/updates/demo.apk"), kojoEnv(makeD1(), makeR2()), {});
  expect(apkRes.status === 200 && !apkRes.headers.get("cache-control"), "既有 /updates 产物不被强加缓存头");
  const r2cat = makeR2();
  r2cat.store.set("catalog/latest.json", { body: '{"schemaVersion":1}', size: 19 });
  r2cat.store.set("catalog/catalog.v1.json", { body: '{"schemaVersion":1}', size: 19 });
  r2cat.store.set("catalog/v1/snapshots/a.json", { body: '{"schemaVersion":1}', size: 19 });
  const catLatest = await worker.fetch(new Request("https://eratw.example/updates/catalog/latest.json"), kojoEnv(makeD1(), r2cat), {});
  expect(catLatest.status === 200 && catLatest.headers.get("cache-control") === "no-store", "目录指针 no-store");
  const catDirect = await worker.fetch(new Request("https://eratw.example/updates/catalog/catalog.v1.json"), kojoEnv(makeD1(), r2cat), {});
  expect(catDirect.status === 200 && catDirect.headers.get("cache-control") === "no-store", "目录直读回退 no-store");
  const catSnap = await worker.fetch(new Request("https://eratw.example/updates/catalog/v1/snapshots/a.json"), kojoEnv(makeD1(), r2cat), {});
  expect(catSnap.status === 200 && catSnap.headers.get("cache-control") === "public, max-age=31536000, immutable", "目录不可变快照长缓存");

  // 13.13 真实 SQL（node:sqlite）并发：标签整组重算事务 + 限频原子自增
  const { DatabaseSync } = await import("node:sqlite");
  const migrationSql = readFileSync(new URL("./migrations/0001_kojo_feedback.sql", import.meta.url), "utf8");
  function makeSqliteD1() {
    const db = new DatabaseSync(":memory:");
    db.exec(migrationSql);
    const prepare = (sql) => {
      const stmt = db.prepare(sql);
      let args = [];
      const api = {
        bind(...a) { args = a; return api; },
        async first() { return stmt.get(...args) ?? null; },
        async all() { return { results: stmt.all(...args) }; },
        async run() {
          const info = stmt.run(...args);
          return { success: true, meta: { changes: info.changes, last_row_id: info.lastInsertRowid } };
        },
      };
      return api;
    };
    return {
      prepare,
      // 同步跑完整个 batch：node:sqlite 调用本身同步，避免 await 让出导致同连接事务交错。
      async batch(stmts) {
        db.exec("BEGIN");
        try {
          for (const s of stmts) s.run();
          db.exec("COMMIT");
        } catch (e) {
          try { db.exec("ROLLBACK"); } catch { /* 已回滚 */ }
          throw e;
        }
      },
      _db: db,
    };
  }
  const sqlD1 = makeSqliteD1();
  const sqlTarget = "kojo:7600000001";
  await Promise.all(Array.from({ length: 12 }, () =>
    kojoCall(sqlD1, "PUT", "/kojo/feedback/tags", { schemaVersion: 1, installId: installA, targetKey: sqlTarget, tagIds: ["pure_love", "ntr"] })));
  const votes1 = sqlD1._db.prepare("SELECT tag_id, COUNT(*) AS c FROM tag_votes WHERE target_key=? GROUP BY tag_id").all(sqlTarget);
  const counts1 = sqlD1._db.prepare("SELECT tag_id, n FROM tag_counts WHERE target_key=?").all(sqlTarget);
  expect(votes1.length === 2 && votes1.every((r) => r.c === 1), "并发幂等：每标签仅 1 票");
  expect(counts1.length === 2 && counts1.every((r) => r.n === 1), "并发幂等：计数各 1");

  const sqlTarget2 = "kojo:7600000002";
  await Promise.all(Array.from({ length: 12 }, (_, i) =>
    kojoCall(sqlD1, "PUT", "/kojo/feedback/tags", { schemaVersion: 1, installId: installA, targetKey: sqlTarget2, tagIds: i % 2 ? ["ntr"] : ["pure_love"] })));
  const votes2 = sqlD1._db.prepare("SELECT tag_id, COUNT(*) AS c FROM tag_votes WHERE target_key=? GROUP BY tag_id").all(sqlTarget2);
  const counts2 = sqlD1._db.prepare("SELECT tag_id, n FROM tag_counts WHERE target_key=?").all(sqlTarget2);
  const voteMap2 = new Map(votes2.map((r) => [r.tag_id, r.c]));
  expect(votes2.length === 1, "交替并发后该用户最终只留最后一组票");
  expect(counts2.length === votes2.length && counts2.every((r) => r.n === voteMap2.get(r.tag_id) && r.n > 0),
    "交替并发后计数=票数且无负值/零行");

  const sqlTarget3 = "kojo:7600000003";
  await Promise.all([
    ...Array.from({ length: 10 }, () => kojoCall(sqlD1, "PUT", "/kojo/feedback/tags", { schemaVersion: 1, installId: installB, targetKey: sqlTarget3, tagIds: ["pure_love"] })),
    ...Array.from({ length: 10 }, () => kojoCall(sqlD1, "PUT", "/kojo/feedback/tags", { schemaVersion: 1, installId: installC, targetKey: sqlTarget3, tagIds: ["ntr"] })),
  ]);
  const counts3 = sqlD1._db.prepare("SELECT tag_id, n FROM tag_counts WHERE target_key=? ORDER BY tag_id").all(sqlTarget3);
  expect(counts3.length === 2
    && counts3.find((r) => r.tag_id === "pure_love").n === 1
    && counts3.find((r) => r.tag_id === "ntr").n === 1, "跨用户并发计数正确（各 1，不互相覆盖）");

  const sqlTarget4 = "kojo:7600000004";
  const installE = "e".repeat(64);
  const rateResults = await Promise.all(Array.from({ length: 35 }, () =>
    kojoCall(sqlD1, "PUT", "/kojo/feedback/tags", { schemaVersion: 1, installId: installE, targetKey: sqlTarget4, tagIds: ["pure_love"] })));
  const passN = rateResults.filter((r) => r.status === 200).length;
  const limitedN = rateResults.filter((r) => r.status === 429).length;
  expect(passN === 30 && limitedN === 5, `并发限频原子自增：30 通过/5 拒绝（实际 ${passN}/${limitedN}）`);
  const rateRow = sqlD1._db.prepare(
    "SELECT count FROM tag_rate_windows WHERE user_key=(SELECT user_key FROM tag_votes WHERE target_key=? LIMIT 1)",
  ).get(sqlTarget4);
  expect(rateRow && rateRow.count === 35, "限频窗口计数原子累计 35（含被拒请求）");

  console.log(`worker.test ok (${checks} checks)`);
  return 0;
}

main().then(
  (code) => process.exit(code),
  (error) => {
    console.error(`${error.message}`);
    console.error(`已过 ${checks} 项；最后一条：${lastLabel}`);
    process.exit(1);
  }
);
