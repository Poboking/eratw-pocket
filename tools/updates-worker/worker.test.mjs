/**
 * eratw-updates 本地行为自证（node，不部署）：node eratw-android/tools/updates-worker/worker.test.mjs
 * 覆盖：OTA 根级白名单、内部命名空间拒收、编码绕过、Range/416/HEAD、/vault 白名单与代理头、
 * /market 路由分发（索引镜像与发布入口）。
 */
import worker from "./worker.js";

let checks = 0;
let last = "";
function expect(cond, label) {
  last = label;
  if (!cond) throw new Error(`updates-worker.test 失败：${label}`);
  checks += 1;
}

function makeR2() {
  const store = new Map([
    ["manifest.txt", { body: "version=1\n", size: 10, contentType: "text/plain" }],
    ["eraTW+test.apk", { body: "0123456789", size: 10, contentType: "application/vnd.android.package-archive" }],
    ["catalog/latest.json", { body: "{}", size: 2 }],
    ["kojo/feedback.v1.json", { body: "{}", size: 2 }],
    ["site/rollup.json", { body: "{}", size: 2 }],
    ["player/" + "a".repeat(64), { body: "2026-12-18", size: 10 }],
    ["active/2026-12-18/" + "a".repeat(64), { body: "1", size: 1 }],
    ["market/pending/x.json", { body: "{}", size: 2 }],
    ["meta/player-count.json", { body: "{}", size: 2 }],
    ["nested/file.txt", { body: "x", size: 1 }],
  ]);
  return {
    store,
    async get(key, opts) {
      const obj = store.get(key);
      if (!obj) return null;
      const offset = opts?.range?.offset ?? 0;
      if (offset >= obj.size) throw new Error("range out of bounds");
      const length = opts?.range?.length ?? obj.size - offset;
      return {
        body: obj.body.slice(offset, offset + length),
        size: obj.size,
        range: opts?.range ? { offset, length, size: obj.size } : undefined,
        httpMetadata: { contentType: obj.contentType },
      };
    },
  };
}

const env = { UPDATES: makeR2() };
async function call(path, init) {
  return worker.fetch(new Request(`https://eratw-android.asia${path}`, init), env);
}

const manifest = await call("/updates/manifest.txt");
expect(manifest.status === 200 && (await manifest.text()) === "version=1\n", "根级 manifest 正常返回");
expect(manifest.headers.get("access-control-allow-origin") === "*", "CORS 全开");

const literal = await call("/updates/eraTW+test.apk");
expect(literal.status === 200 && (await literal.text()) === "0123456789", "字面 + 文件名可下载");
const encoded = await call("/updates/eraTW%2Btest.apk");
expect(encoded.status === 200 && (await encoded.text()) === "0123456789", "%2B 编码文件名解码后可下载");

const r = await call("/updates/eraTW%2Btest.apk", { headers: { Range: "bytes=2-5" } });
expect(r.status === 206 && (await r.text()) === "2345" &&
  r.headers.get("content-range") === "bytes 2-5/10" && r.headers.get("content-length") === "4",
"Range 返回 206 与正确切片");
const badRange = await call("/updates/eraTW%2Btest.apk", { headers: { Range: "bytes=99-" } });
expect(badRange.status === 416, "Range 越界回 416（不是 500）");
const head = await call("/updates/eraTW%2Btest.apk", { method: "HEAD" });
expect(head.status === 200 && (await head.text()) === "" && head.headers.get("content-length") === "10", "HEAD 无 body");
const post = await call("/updates/manifest.txt", { method: "POST" });
expect(post.status === 405, "POST 405");
const preflight = await call("/updates/manifest.txt", { method: "OPTIONS" });
expect(preflight.status === 204, "OPTIONS 204");

for (const internal of [
  "catalog/latest.json",
  "kojo/feedback.v1.json",
  "site/rollup.json",
  "player/" + "a".repeat(64),
  "active/2026-12-18/" + "a".repeat(64),
  "market/pending/x.json",
  "meta/player-count.json",
  "nested/file.txt",
]) {
  const res = await call(`/updates/${internal}`);
  expect(res.status === 404, `内部命名空间不可下载：${internal}`);
}
for (const sneaky of ["%63atalog/latest.json", "%2e%2e/manifest.txt", "catalog%2flatest.json", "%70layer/" + "a".repeat(64)]) {
  const res = await call(`/updates/${sneaky}`);
  expect(res.status === 404, `编码绕过内部命名空间仍 404：${sneaky}`);
}
const badPct = await call("/updates/%ZZ");
expect(badPct.status === 400, "畸形百分号编码回 400 非 500");

// /vault：mock 上游 fetch
const realFetch = globalThis.fetch;
let seenUrl = "";
let seenRange = "";
globalThis.fetch = async (url, init) => {
  seenUrl = url;
  seenRange = init.headers?.Range || "";
  if (String(url).includes("broken")) throw new Error("network");
  return new Response("vault-bytes", {
    status: init.headers?.Range ? 206 : 200,
    headers: {
      "content-type": "application/zip",
      "content-length": "11",
      "content-range": init.headers?.Range ? "bytes 0-10/100" : "",
      "accept-ranges": "bytes",
      "set-cookie": "should-not-pass",
    },
  });
};
try {
  const ok = await call("/vault/rala.potion-no-water-1.0.0.zip", { headers: { Range: "bytes=0-10" } });
  expect(ok.status === 206 && (await ok.text()) === "vault-bytes", "白名单素材流式代理 206");
  expect(seenUrl.includes("rala.potion-no-water-1.0.0.zip") && seenRange === "bytes=0-10", "Range 透传给上游");
  expect(ok.headers.get("cache-control") === "no-store" && ok.headers.get("set-cookie") === null, "剥离上游 Cookie，强制 no-store");
  const unknown = await call("/vault/not-listed.zip");
  expect(unknown.status === 404, "白名单外素材 404");
  const withQuery = await call("/vault/rala.potion-no-water-1.0.0.zip?spam=1");
  expect(withQuery.status === 404, "带查询串 404（不做通用反代）");
  const badVault = await call("/vault/%ZZ");
  expect(badVault.status === 404, "畸形编码按不存在收口 404");
  const postVault = await call("/vault/rala.potion-no-water-1.0.0.zip", { method: "POST" });
  expect(postVault.status === 405, "vault POST 405");
} finally {
  globalThis.fetch = realFetch;
}

const notFound = await call("/anything");
expect(notFound.status === 404, "未匹配路径 404");

// /market：索引镜像与发布入口（修复拆 Worker 时漏路由导致 /market/index.json 403）
const marketEnv = {
  ...env,
  REPORT_TOKEN: "shared-token",
  MARKET_REPO: "Poboking/eratw-market",
  GITHUB_MARKET_TOKEN: "gh-token",
};
let marketFetchUrl = "";
globalThis.fetch = async (url) => {
  marketFetchUrl = String(url);
  return new Response('{"schema":1,"packs":[]}', {
    status: 200,
    headers: { "content-type": "application/json" },
  });
};
try {
  const indexRes = await worker.fetch(
    new Request("https://eratw-android.asia/market/index.json"),
    marketEnv,
  );
  expect(indexRes.status === 200 && (await indexRes.text()) === '{"schema":1,"packs":[]}', "市场索引镜像 200");
  expect(marketFetchUrl === "https://poboking.github.io/eratw-market/index.json", "索引只代理固定源");
  const publishGet = await worker.fetch(
    new Request("https://eratw-android.asia/market/publish"),
    marketEnv,
  );
  expect(publishGet.status === 405, "市场发布 GET 405");
  const publishNoToken = await worker.fetch(
    new Request("https://eratw-android.asia/market/publish", { method: "POST" }),
    marketEnv,
  );
  expect(publishNoToken.status === 403, "市场发布无口令 403");
  const marketUnknown = await call("/market/other");
  expect(marketUnknown.status === 404, "市场未匹配路径 404");
} finally {
  globalThis.fetch = realFetch;
}

console.log(`updates-worker.test ok (${checks} checks)`);