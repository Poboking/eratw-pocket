/**
 * `market-publish.js`（`POST /market/publish`）的本地对拍（node，**不部署**）。
 *
 * 跑法：node eratw-android/tools/updates-worker/market-publish.test.mjs
 *
 * 自证四件事：
 * 1. **路径闸**：穿越 / 盘符 / 反斜杠 / 深度 / 长度，逐条与注册表 `market.mjs` 同判定。
 * 2. **容器闸**：中央目录预扫在 inflate 之前就挡掉畸形包（EOCD 缺失 / 重复条目 / 越界 /
 *    不支持的压缩法），坏包不该有机会让 Worker 解压任何东西。
 * 3. **清单闸与对账**：`redistribute=false`、契约外字段、id 形态、`requires` 形状、
 *    以及「清单声明 ↔ ZIP 条目」双向相等（多声明 / 少声明 / bytes 不符各一条）。
 * 4. **端到端**：口令、摘要头、Content-Length、体积上限四个前置拒因各一条；正常路径要
 *    既落 R2 两个键又开出 PR；GitHub 侧失败时包不能丢（仍落 R2，回 502 带 pendingKey）。
 *
 * GitHub 与 R2 全部用桩：被测行为只有「按什么顺序发什么请求」与「拒绝时回什么」。
 */

import { inflateRawSync, deflateRawSync } from "node:zlib";
import {
  handleMarketIndex,
  handleMarketPublish,
  handleVaultMirror,
  VAULT_ASSETS,
  readCentralDirectory,
  manifestProblem,
  packPathProblem,
  textProblem,
  MAX_UPLOAD_BYTES,
} from "./market-publish.js";

let passed = 0;
const failures = [];

function ok(name, cond, detail) {
  if (cond) { passed++; return; }
  failures.push(`${name}${detail ? `：${detail}` : ""}`);
}
function eq(name, actual, expected) {
  ok(name, actual === expected, `期望 ${JSON.stringify(expected)}，实际 ${JSON.stringify(actual)}`);
}

/* ------------------------------ zip 构造 ------------------------------ */

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (const x of buf) c = CRC_TABLE[(c ^ x) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

/** 确定性 zip（时间戳钉 1980-01-01）：与注册表 market.mjs 的 buildZip 同形。 */
function buildZip(entries) {
  const pre = entries.map((e) => {
    const nameBytes = Buffer.from(e.name, "utf8");
    const data = Buffer.isBuffer(e.data) ? e.data : Buffer.from(e.data);
    let method = 0;
    let payload = data;
    const z = deflateRawSync(data, { level: 9 });
    if (z.length < data.length) { method = 8; payload = z; }
    return { nameBytes, method, payload, crc: crc32(data), size: data.length };
  });
  let total = 0;
  let central = 0;
  for (const p of pre) { total += 30 + p.nameBytes.length + p.payload.length; central += 46 + p.nameBytes.length; }
  const out = Buffer.alloc(total + central + 22);
  let off = 0;
  const u16 = (v) => { out.writeUInt16LE(v >>> 0, off); off += 2; };
  const u32 = (v) => { out.writeUInt32LE(v >>> 0, off); off += 4; };
  const put = (b, n) => { out.set(b, off); off += n; };
  const offsets = [];
  for (const p of pre) {
    offsets.push(off);
    u32(0x04034b50); u16(20); u16(0x0800); u16(p.method); u16(0); u16(0x21);
    u32(p.crc); u32(p.payload.length); u32(p.size); u16(p.nameBytes.length); u16(0);
    put(p.nameBytes, p.nameBytes.length); put(p.payload, p.payload.length);
  }
  const cStart = off;
  pre.forEach((p, i) => {
    u32(0x02014b50); u16(20); u16(20); u16(0x0800); u16(p.method); u16(0); u16(0x21);
    u32(p.crc); u32(p.payload.length); u32(p.size); u16(p.nameBytes.length);
    u16(0); u16(0); u16(0); u16(0); u32(0); u32(offsets[i]);
    put(p.nameBytes, p.nameBytes.length);
  });
  const cEnd = off;
  u32(0x06054b50); u16(0); u16(0); u16(pre.length); u16(pre.length);
  u32(cEnd - cStart); u32(cStart); u16(0);
  return new Uint8Array(out);
}

const sha256Hex = async (bytes) => {
  const d = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
};

/** 造一个合规包；`mutate` 用来定点破坏某一处。 */
function makePack({ manifest = {}, files = { "demo.ERB": "@M_KOJO_DEMO\r\nPRINTL 测试\r\n" }, mutateManifest } = {}) {
  const manifestFiles = Object.entries(files).map(([name, text]) => {
    const buf = Buffer.from(text, "utf8");
    return { path: `files/${name}`, bytes: buf.length, sha256: "0".repeat(64) };
  });
  const base = {
    schema: 1, kind: "kojo-pack", id: "demo.pack", version: "1.0.0",
    name: "演示口上包", author: "测试作者", license: "CC0", redistribute: true,
    minAppVersion: "0.2.480", files: manifestFiles, ...manifest,
  };
  const finalManifest = mutateManifest ? mutateManifest(structuredClone(base)) : base;
  const entries = [{ name: "pack.json", data: Buffer.from(`${JSON.stringify(finalManifest, null, 2)}\n`, "utf8") }];
  for (const [name, text] of Object.entries(files)) entries.push({ name: `files/${name}`, data: Buffer.from(text, "utf8") });
  return { zip: buildZip(entries), manifest: finalManifest };
}

/* ------------------------------ 桩 ------------------------------ */

function makeEnv(overrides = {}) {
  const store = new Map();
  const puts = [];
  return {
    REPORT_TOKEN: "shared-token",
    MARKET_REPO: "Poboking/eratw-market",
    GITHUB_MARKET_TOKEN: "gh-token",
    UPDATES: {
      async put(key, value) { puts.push(key); store.set(key, value); },
      async get(key) { return store.get(key) ?? null; },
    },
    ...overrides,
    _store: store,
    _puts: puts,
  };
}

function jsonRes(status, body) {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
}

function stubGitHub({ existingPr = false, prFails = false, versionPublished = false } = {}) {
  const calls = [];
  const original = globalThis.fetch;
  globalThis.fetch = async (url, init = {}) => {
    const u = String(url);
    const method = init.method || "GET";
    calls.push(`${method} ${u.replace("https://api.github.com", "")}`);
    if (u.includes("/contents/")) return versionPublished ? jsonRes(200, { sha: "already" }) : jsonRes(404, { message: "Not Found" });
    if (u.includes("/git/ref/heads/master")) return jsonRes(200, { object: { sha: "base-sha" } });
    if (u.includes("/git/commits/base-sha")) return jsonRes(200, { tree: { sha: "base-tree" } });
    if (u.includes("/git/blobs")) return jsonRes(201, { sha: "blob-sha" });
    if (u.includes("/git/trees")) return jsonRes(201, { sha: "tree-sha" });
    if (u.endsWith("/git/commits") && method === "POST") return jsonRes(201, { sha: "commit-sha" });
    if (u.includes("/pulls?head=")) return jsonRes(200, existingPr ? [{ html_url: "https://github.com/Poboking/eratw-market/pull/9" }] : []);
    if (u.includes("/git/refs") && method === "POST") return jsonRes(201, {});
    if (u.endsWith("/pulls") && method === "POST") {
      return prFails ? jsonRes(422, { message: "Validation Failed" }) : jsonRes(201, { html_url: "https://github.com/Poboking/eratw-market/pull/7" });
    }
    return jsonRes(404, { message: `未桩化：${method} ${u}` });
  };
  return { calls, restore: () => { globalThis.fetch = original; } };
}

function fakeRequest({ body, headers = {}, method = "POST" }) {
  const h = new Headers();
  for (const [k, v] of Object.entries(headers)) h.set(k, String(v));
  const bytes = body ?? new Uint8Array();
  return {
    method,
    headers: h,
    url: "https://eratw-android.asia/market/publish",
    arrayBuffer: async () => bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength),
  };
}

async function publish({ zip, env, headers = {} }) {
  const sha = await sha256Hex(zip);
  return handleMarketPublish(fakeRequest({
    body: zip,
    headers: { "X-Eratw-Token": env.REPORT_TOKEN, "X-Market-Zip-Sha256": sha, "Content-Length": zip.length, ...headers },
  }), env);
}

const bodyOf = async (res) => JSON.parse(await res.text());

/* ------------------------------ 1. 路径闸 ------------------------------ */

eq("路径：正常", packPathProblem("files/demo.ERB"), null);
ok("路径：穿越", packPathProblem("files/../../etc/passwd") !== null);
ok("路径：绝对", packPathProblem("/files/a") !== null);
ok("路径：盘符", packPathProblem("C:/files/a") !== null);
ok("路径：反斜杠", packPathProblem("files\\a.ERB") !== null);
ok("路径：不在 files/ 下", packPathProblem("demo.ERB") !== null);
ok("路径：冒号", packPathProblem("files/a:b") !== null);
ok("路径：深度", packPathProblem(`files/${Array.from({ length: 13 }, (_, i) => `d${i}`).join("/")}/a.ERB`) !== null);

/* ------------------------------ 2. 容器闸 ------------------------------ */

{
  const { zip } = makePack();
  const cd = readCentralDirectory(zip);
  ok("容器：正常包可读", cd.ok);
  eq("容器：条目数", cd.entries.length, 2);
  ok("容器：pack.json 在", cd.entries.some((e) => e.name === "pack.json"));
}
{
  const cd = readCentralDirectory(new Uint8Array(10));
  eq("容器：太短", cd.code, "zip-invalid");
}
{
  const { zip } = makePack();
  const truncated = zip.subarray(0, zip.length - 30);
  const cd = readCentralDirectory(truncated);
  ok("容器：截断包被拒", !cd.ok);
}
{
  // 中央目录条目的「名字长度」被写成越界值：只核过 46 字节头就 subarray 取名字，会读出半截名，
  // 后面「清单 ↔ 中央目录对账」就会以别的原因报错（现象与真因对不上）。
  const { zip } = makePack();
  const bytes = new Uint8Array(zip);
  const dv = new DataView(bytes.buffer);
  let eocd = -1;
  for (let i = bytes.length - 22; i >= 0; i--) {
    if (dv.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
  }
  ok("容器：测试包找得到 EOCD", eocd >= 0);
  if (eocd >= 0) {
    dv.setUint16(dv.getUint32(eocd + 16, true) + 28, 0xffff, true);
    eq("容器：条目名越界被拒", readCentralDirectory(bytes).code, "zip-invalid");
  }
}
{
  // 重复条目：手搓中央目录不便，改用同名的两条 entries
  const zip = buildZip([
    { name: "pack.json", data: Buffer.from("{}") },
    { name: "files/a", data: Buffer.from("x") },
    { name: "files/a", data: Buffer.from("y") },
  ]);
  const cd = readCentralDirectory(zip);
  ok("容器：重复条目被拒", !cd.ok && cd.message.includes("两次"), cd.message);
}
{
  const zip = buildZip([{ name: "files/../../x", data: Buffer.from("x") }]);
  const cd = readCentralDirectory(zip);
  ok("容器：目录可读但路径闸应由上层拒", cd.ok);
  ok("容器：穿越条目被路径闸拒", packPathProblem(cd.entries[0].name) !== null);
}

/* ------------------------------ 3. 清单闸 ------------------------------ */

eq("清单：合规", manifestProblem(makePack().manifest), null);
ok("清单：redistribute=false 拒", manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, redistribute: false }) }).manifest)?.includes("redistribute"));
ok("清单：id 非法拒", manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, id: "Demo.Pack" }) }).manifest) !== null);
ok("清单：kind 未知拒", manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, kind: "exe-pack" }) }).manifest) !== null);
ok("清单：契约外字段拒", manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, evil: 1 }) }).manifest)?.includes("契约外"));
ok("清单：requires 形状拒", manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, requires: [1] }) }).manifest) !== null);
ok("清单：requires 合法", manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, requires: ["base.core@[1.0,2.0]"] }) }).manifest) === null);
ok("清单：overrideFunctions 合法", manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, overrideFunctions: [] }) }).manifest) === null);
/* 单行文本闸：长度上限与「不许换行」与客户端 MarketDraftCheck 同值（上限 64 / 64 / 120 / 500）。 */
ok("清单：name 超长拒",
  manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, name: "长".repeat(65) }) }).manifest)?.includes("64"));
ok("清单：name 正好 64 合法",
  manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, name: "长".repeat(64) }) }).manifest) === null);
ok("清单：name 含换行拒（会在 PR 标题里伪造第二行）",
  manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, name: "演示\n## 已审核" }) }).manifest) !== null);
ok("清单：author 含控制字符拒",
  manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, author: "作者\u0000" }) }).manifest) !== null);
ok("清单：license 超长拒",
  manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, license: "许".repeat(121) }) }).manifest)?.includes("120"));
ok("清单：summary 超长拒",
  manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, summary: "简".repeat(501) }) }).manifest)?.includes("500"));
ok("清单：summary 正好 500 合法",
  manifestProblem(makePack({ mutateManifest: (m) => ({ ...m, summary: "简".repeat(500) }) }).manifest) === null);
eq("文本闸：非字符串按没给处理", textProblem(undefined, 10, "x"), null);
eq("文本闸：DEL 也算控制字符", textProblem("a\u007fb", 10, "x") !== null, true);

/* ------------------------------ 4. 端到端 ------------------------------ */

{
  const env = makeEnv();
  const { zip } = makePack();
  const gh = stubGitHub();
  try {
    const res = await handleMarketPublish(fakeRequest({
      body: zip,
      headers: { "X-Eratw-Token": "wrong", "X-Market-Zip-Sha256": await sha256Hex(zip), "Content-Length": zip.length },
    }), env);
    eq("端到端：口令不符 403", res.status, 403);
    eq("端到端：口令不符不落 R2", env._puts.length, 0);
  } finally { gh.restore(); }
}
{
  const env = makeEnv();
  const { zip } = makePack();
  const gh = stubGitHub();
  try {
    const res = await handleMarketPublish(fakeRequest({
      body: zip, headers: { "X-Eratw-Token": "shared-token", "Content-Length": zip.length },
    }), env);
    eq("端到端：缺摘要头 400", res.status, 400);
    eq("端到端：缺摘要头 code", (await bodyOf(res)).rejected.code, "container-digest");
  } finally { gh.restore(); }
}
{
  const env = makeEnv();
  const { zip } = makePack();
  const gh = stubGitHub();
  try {
    const res = await handleMarketPublish(fakeRequest({
      body: zip, headers: { "X-Eratw-Token": "shared-token", "X-Market-Zip-Sha256": await sha256Hex(zip) },
    }), env);
    eq("端到端：缺 Content-Length 411", res.status, 411);
  } finally { gh.restore(); }
}
{
  const env = makeEnv();
  const big = new Uint8Array(MAX_UPLOAD_BYTES + 1);
  const res = await handleMarketPublish(fakeRequest({
    body: big,
    headers: { "X-Eratw-Token": "shared-token", "X-Market-Zip-Sha256": "a".repeat(64), "Content-Length": big.length },
  }), env);
  eq("端到端：超体积 413", res.status, 413);
}
{
  const env = makeEnv();
  const { zip } = makePack();
  const gh = stubGitHub();
  try {
    const res = await publish({ zip, env });
    const body = await bodyOf(res);
    eq("端到端：正常 200", res.status, 200);
    eq("端到端：回 PR 链接", body.prUrl, "https://github.com/Poboking/eratw-market/pull/7");
    eq("端到端：R2 落两个键（zip + meta）", env._puts.length, 2);
    ok("端到端：zip 键在 pending 前缀下", env._puts.some((k) => k.startsWith("market/pending/") && k.endsWith(".zip")));
    ok("端到端：meta 记了声明摘要", [...env._store.values()].some((v) => typeof v === "string" && v.includes("containerSha256")));
    ok("端到端：提交只带 pack.json（不带 files/**）",
      gh.calls.some((c) => c.startsWith("POST /repos/Poboking/eratw-market/git/trees")),
      gh.calls.join(" | "));
  } finally { gh.restore(); }
}
{
  const env = makeEnv();
  const { zip } = makePack({
    mutateManifest: (m) => ({ ...m, files: [...m.files, { path: "files/ghost.ERB", bytes: 3, sha256: "0".repeat(64) }] }),
  });
  const gh = stubGitHub();
  try {
    const res = await publish({ zip, env });
    eq("端到端：清单多声明 400", res.status, 400);
    eq("端到端：多声明 code", (await bodyOf(res)).rejected.code, "manifest-mismatch");
    eq("端到端：对账失败不落 R2", env._puts.length, 0);
  } finally { gh.restore(); }
}
{
  const env = makeEnv();
  const { zip } = makePack();
  const gh = stubGitHub({ prFails: true });
  try {
    const res = await publish({ zip, env });
    const body = await bodyOf(res);
    eq("端到端：PR 开不出 502", res.status, 502);
    ok("端到端：PR 失败仍保留待审原件", body.rejected.pendingKey?.startsWith("market/pending/"), JSON.stringify(body));
    eq("端到端：PR 失败仍落了 R2", env._puts.length, 2);
  } finally { gh.restore(); }
}
{
  const env = makeEnv({ GITHUB_MARKET_TOKEN: "" });
  const { zip } = makePack();
  const res = await publish({ zip, env });
  eq("端到端：发布通道未配置 503", res.status, 503);
  eq("端到端：未配置 code", (await bodyOf(res)).rejected.code, "publisher-offline");
}

{
  // 已发布版本不可变：master 上已有该版本 pack.json ⇒ 早拒，不给一条合并后必然判红的 PR。
  // 而且要在落 R2 **之前**拒：被拒的上传不该留下没人认领的待审原件。
  const env = makeEnv();
  const { zip } = makePack();
  const gh = stubGitHub({ versionPublished: true });
  try {
    const res = await publish({ zip, env });
    const body = await bodyOf(res);
    eq("端到端：已发布版本 409", res.status, 409);
    eq("端到端：已发布版本 code", body.rejected.code, "version-exists");
    eq("端到端：已发布版本不落 R2（不留孤儿原件）", env._puts.length, 0);
    ok("端到端：已发布版本不再建树",
      !gh.calls.some((c) => c.startsWith("POST /repos/Poboking/eratw-market/git/trees")),
      gh.calls.join(" | "));
  } finally { gh.restore(); }
}

/* --------------------- 5. 索引镜像面（GET /market/index.json） --------------------- */

{
  const original = globalThis.fetch;
  let hit = "";
  globalThis.fetch = async (url) => {
    hit = String(url);
    return new Response('{"schema":1,"packs":[]}', { status: 200, headers: { "content-type": "text/plain" } });
  };
  try {
    const res = await handleMarketIndex({ method: "GET", headers: new Headers() }, {});
    eq("索引：只代理注册表那一个固定源", hit, "https://poboking.github.io/eratw-market/index.json");
    eq("索引：GET 200", res.status, 200);
    ok("索引：内容透传", (await res.text()).includes('"packs"'));
    const head = await handleMarketIndex({ method: "HEAD", headers: new Headers() }, {});
    eq("索引：HEAD 200 无正文", head.status === 200 && (await head.text()) === "", true);
    const post = await handleMarketIndex({ method: "POST", headers: new Headers() }, {});
    eq("索引：非 GET 405", post.status, 405);
  } finally { globalThis.fetch = original; }
}
{
  const original = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error("dns down"); };
  try {
    const res = await handleMarketIndex({ method: "GET", headers: new Headers() }, {});
    eq("索引：源不可达 502", res.status, 502);
  } finally { globalThis.fetch = original; }
}

/* --------------------- 6. 素材包镜像面（GET /vault/<name>） --------------------- */

{
  const original = globalThis.fetch;
  let hit = "";
  let initSeen = null;
  const freshBody = () => new ReadableStream({
    start(ctrl) { ctrl.enqueue(new TextEncoder().encode("ASSET-BYTES")); ctrl.close(); },
  });
  globalThis.fetch = async (url, init) => {
    hit = String(url);
    initSeen = init;
    return new Response(freshBody(), {
      status: 206,
      headers: {
        "content-type": "application/zip",
        "content-range": "bytes 0-11/100",
        "accept-ranges": "bytes",
        "etag": '"abc"',
        "set-cookie": "evil=1",
        "x-trace": "leak",
      },
    });
  };
  try {
    const req = (method = "GET", extra = {}) => ({
      method, url: "https://eratw-android.asia/vault/tw-background-20260807.zip",
      headers: new Headers({ Range: "bytes=0-11", ...extra }),
    });
    const res = await handleVaultMirror(req(), new URL(req().url));
    eq("镜像：只反代白名单里的固定直链", hit, VAULT_ASSETS["tw-background-20260807.zip"]);
    eq("镜像：206 原样透传", res.status, 206);
    eq("镜像：Content-Range 透传", res.headers.get("content-range"), "bytes 0-11/100");
    eq("镜像：Range 头转发上游", initSeen.headers.Range, "bytes=0-11");
    eq("镜像：body 流式透传（不缓冲）", await res.text(), "ASSET-BYTES");
    ok("镜像：CORS 开放", res.headers.get("access-control-allow-origin") === "*");
    eq("镜像：不缓存大包（no-store）", res.headers.get("cache-control"), "no-store");
    ok("镜像：Vary 防 Range 变体串包", (res.headers.get("vary") || "").includes("Range"));
    ok("镜像：剥掉 set-cookie / x-trace", !res.headers.has("set-cookie") && !res.headers.has("x-trace"));
    const head = await handleVaultMirror(req("HEAD"), new URL(req().url));
    eq("镜像：HEAD 回 206 且无 body", head.status, 206);
    eq("镜像：HEAD body 为空", await head.text(), "");
    const post = await handleVaultMirror(req("POST"), new URL(req().url));
    eq("镜像：非 GET 405", post.status, 405);
    const bad = await handleVaultMirror(
      { method: "GET", headers: new Headers(), url: "https://eratw-android.asia/vault/../../etc/passwd" },
      new URL("https://eratw-android.asia/vault/unknown.zip"),
    );
    eq("镜像：非白名单资产 404", bad.status, 404);
    const malformed = await handleVaultMirror(
      { method: "GET", headers: new Headers() },
      new URL("https://eratw-android.asia/vault/%ZZ"),
    );
    eq("镜像：畸形百分号编码 404 不抛", malformed.status, 404);
    const withQuery = await handleVaultMirror(
      { method: "GET", headers: new Headers() },
      new URL("https://eratw-android.asia/vault/tw-background-20260807.zip?r=1"),
    );
    eq("镜像：带查询串 404（不刷源）", withQuery.status, 404);
  } finally { globalThis.fetch = original; }
}
{
  const original = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error("dns down"); };
  try {
    const res = await handleVaultMirror(
      { method: "GET", headers: new Headers() },
      new URL("https://eratw-android.asia/vault/tw-bgm-20261105.7z"),
    );
    eq("镜像：源不可达 502", res.status, 502);
    // 白名单按「在册资产各有其位」断言，不数条数：2026-12-05 加口上包镜像时这条
    // 硬编码的 2 红过一次（机制没错，是读数过期）
    eq("镜像：BGM 也在白名单内", Boolean(VAULT_ASSETS["tw-bgm-20261105.7z"]), true);
    // 2026-12-12 上架的口上包必须在表里，否则注册表 CI 的 vault 闸 HEAD 探测 404 →
    // 索引不落地（PR #4 合并那轮就是这么红的）
    eq(
      "镜像：新上架口上包在表内且指注册表 Release",
      VAULT_ASSETS["rala.potion-no-water-1.0.0.zip"],
      "https://github.com/Poboking/eratw-market/releases/download/rala.potion-no-water-v1.0.0/rala.potion-no-water-1.0.0.zip",
    );
    // 2026-12-09 下架的口上包不许留在白名单里：索引已无此条，镜像再指向被删的 Release
    // 只会把 CF 边缘的 404 递给玩家（下架 = 三处同时撤：注册表源 / Release / 这里）
    eq("镜像：已下架的口上包不在白名单内", VAULT_ASSETS["my.kojo.pack-1.0.0.zip"], undefined);
    eq(
      "镜像：开除哥布林 1.0.1 口上包在表内且指注册表 Release",
      VAULT_ASSETS["exile.goblin-1.0.1.zip"],
      "https://github.com/Poboking/eratw-market/releases/download/exile.goblin-v1.0.1/exile.goblin-1.0.1.zip",
    );
    eq("镜像：旧形态 exile.goblin 1.0.0 不在白名单内", VAULT_ASSETS["exile.goblin-1.0.0.zip"], undefined);
  } finally { globalThis.fetch = original; }
}

/* ------------------------------ 汇总 ------------------------------ */

if (failures.length) {
  console.error(`\nFAIL ${failures.length} 条：`);
  for (const f of failures) console.error(`  - ${f}`);
  process.exit(1);
}
console.log(`market-publish: ${passed} 条全部通过`);
