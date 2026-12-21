/**
 * eratw-updates：Android 更新产物、官方素材包镜像与 eratw 市场发布/索引镜像的独立 Worker。
 *
 * 2026-12-18 从 `eratw-report-endpoint` 拆出：只绑定 OTA 专用 R2 桶 `eratw-updates`，
 * 无 KV、无 D1、无 Cron、无任何上报/统计/口上反馈代码。路径由 Workers Route 限定：
 *   - GET|HEAD /updates/<file>：只放行桶根级 OTA 产物（manifest、APK、zip 等），
 *     显式拒绝任何带 `/` 的键名——旧桶即使残留 catalog/kojo/site/player/active/market/meta
 *     前缀，也不可能从这里被当作产物下载。
 *   - GET|HEAD /vault/<asset>：白名单 Release 资产流式反代，支持 Range，不占 R2/缓存。
 *   - GET|HEAD /market/index.json：代理 eratw-market gh-pages 索引（大陆可达镜像）。
 *   - POST /market/publish：客户端一键上架（结构校验 → 待审 zip 落 R2 → 开 GitHub PR）。
 *
 * 市场待审原件继续写入 `eratw-updates` 桶的 `market/pending/` 前缀，与 eratw-market
 * 注册表 CI 的 R2 只读令牌和 30 天生命周期规则保持既有约定。
 *
 * 部署：wrangler deploy（同目录 wrangler.toml）。
 */
import { handleMarketIndex, handleMarketPublish, handleVaultMirror } from "./market-publish.js";

function json(obj, status) {
  return new Response(JSON.stringify(obj, null, 2), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

function corsPreflight() {
  return new Response(null, {
    status: 204,
    headers: {
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
      "Access-Control-Allow-Headers": "Range",
      "Access-Control-Max-Age": "86400",
    },
  });
}

/**
 * OTA 产物只允许桶根对象。所有内部命名空间（catalog/、kojo/、site/、player/、
 * active/、market/、meta/）一律 404；解码后再判断，`%2e%2e` 与 `%70layer/` 都过不了。
 */
function otaKeyOf(url) {
  const prefix = "/updates/";
  let key;
  try {
    key = decodeURIComponent(url.pathname.slice(prefix.length));
  } catch {
    return { error: "路径不合法", status: 400 };
  }
  if (!key || key.includes("..") || key.includes("\0")) {
    return { error: "路径不合法", status: 400 };
  }
  if (key.includes("/")) {
    return { error: "对象不存在", status: 404 };
  }
  return { key };
}

async function handleUpdates(request, env, url) {
  if (request.method === "OPTIONS") return corsPreflight();
  if (request.method !== "GET" && request.method !== "HEAD") {
    return json({ error: "只支持 GET" }, 405);
  }
  if (!env.UPDATES) {
    return json({ error: "UPDATES R2 未绑定：检查 wrangler.toml [[r2_buckets]]" }, 500);
  }
  const parsed = otaKeyOf(url);
  if (parsed.error) return json({ error: parsed.error }, parsed.status);
  const key = parsed.key;

  const rangeHeader = request.headers.get("Range");
  let range;
  if (rangeHeader) {
    const m = rangeHeader.match(/^bytes=(\d+)-(\d*)$/);
    if (m) {
      const start = parseInt(m[1], 10);
      const end = m[2] ? parseInt(m[2], 10) : undefined;
      range = { offset: start };
      if (end !== undefined) range.length = end - start + 1;
    }
  }

  let obj = null;
  let rangeUnsatisfiable = false;
  try {
    obj = await env.UPDATES.get(key, range ? { range } : undefined);
  } catch (err) {
    if (!range) throw err;
    rangeUnsatisfiable = true;
  }
  if (rangeUnsatisfiable) {
    return new Response(null, {
      status: 416,
      headers: { "Accept-Ranges": "bytes", "Access-Control-Allow-Origin": "*" },
    });
  }
  if (!obj) return json({ error: "对象不存在" }, 404);

  const headers = {
    "Access-Control-Allow-Origin": "*",
    "Accept-Ranges": "bytes",
    "Content-Type": obj.httpMetadata?.contentType || "application/octet-stream",
  };

  if (range) {
    const totalSize = obj.range?.size ?? obj.size;
    const from = range.offset;
    const to = range.length !== undefined
      ? Math.min(from + range.length - 1, totalSize - 1)
      : totalSize - 1;
    headers["Content-Length"] = String(to - from + 1);
    headers["Content-Range"] = `bytes ${from}-${to}/${totalSize}`;
    return new Response(request.method === "HEAD" ? null : obj.body, {
      status: 206,
      headers,
    });
  }

  headers["Content-Length"] = String(obj.size);
  return new Response(request.method === "HEAD" ? null : obj.body, {
    status: 200,
    headers,
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname.startsWith("/updates/")) {
      return handleUpdates(request, env, url);
    }
    if (url.pathname.startsWith("/vault/")) {
      return handleVaultMirror(request, url);
    }
    if (url.pathname === "/market/index.json") {
      return handleMarketIndex(request, env);
    }
    if (url.pathname === "/market/publish") {
      return handleMarketPublish(request, env);
    }
    return json({ error: "not found" }, 404);
  },
};