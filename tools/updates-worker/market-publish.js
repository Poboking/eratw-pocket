/**
 * 口上包 / Mod 包发布面（`POST /market/publish`）—— eratw 市场的「一键上传」通道。
 * 2026-12-18 随 `/market/*` 路由迁入 `eratw-updates` Worker（与 OTA/vault 同属 Android 分发面，
 * 与遥测上报完全解耦；待审区仍是 `eratw-updates` 桶的 `market/pending/` 前缀）。
 *
 * ## 为什么挂在 eratw-updates 而不是独立服务
 *
 * 客户端要「一键上传到 GitHub 仓库待审」，就必须有一处持有 GitHub 写权限的凭据。
 * 把凭据放玩家手机上（GitHub 设备授权）会劝退绝大多数 EraTW 玩家；放服务端则要新开一台。
 * 本仓已有一台在跑的 Android 分发 Worker（eratw-updates：OTA + 官方素材镜像 + 市场），
 * 这条路由挂在它上面**零新增运维**，且与待审原件共用 eratw-updates 桶（不同前缀）。
 *
 * ## 分层校验（照 kojo-market-worker 的口径，理由相同）
 *
 * Workers 免费档每次调用只有 10 ms CPU。对 32 MiB 包体做全量解压 / 逐文件 sha256 重算 /
 * 任何逐字节循环都必然超线，所以分两层：
 *
 * - **在线（本文件，10 ms 线内）**：只守结构 —— EOCD 与中央目录预扫（O(条目数)）+
 *   `pack.json` 单条局部解出 + 清单与中央目录双向对账。包体一个字节都不哈希。
 * - **离线（注册表 CI）**：从 R2 取回原件，逐文件重算 sha256、把 `files/**` 明文补进 PR，
 *   再与 `x-market-zip-sha256` 声明值对拍。**在线的结构性错误当场拒，字节级真伪由离线复核兜底**。
 *
 * 这不构成安全缺口：Worker 落进 R2 的东西不会直接进索引，只有 CI 对账 + 人工 merge 之后
 * 才会变成 Release 资产。Worker 的职责只是「别让明显畸形的东西变成一条 PR」。
 *
 * ## 防滥用
 *
 * 复用上报面的共享口令（APK 内置，见 `ErrorReportUploader`）挡无凭据垃圾；玩家匿名 id
 * 只进日志与 R2 meta 供事后追溯，**不建账号、不落 IP/UA**。
 *
 * ## 失败面
 *
 * 一律 `{ rejected: { code, message } }`：`code` 是机器码（进日志 / 单测断言），`message`
 * 是给玩家看的中文。拒绝要能被作者直接行动，不许只回「校验失败」。
 */

/** 上传硬限：整体驻留内存解析，32 MiB 远低于 Workers 128 MiB 内存线，也覆盖现实里的口上包。 */
export const MAX_UPLOAD_BYTES = 32 * 1024 * 1024;

/** 条目数上限（与注册表 `market.mjs` 同值）。 */
export const MAX_ENTRIES = 5000;

/** 解压后总量上限（声明值累加，与注册表同值）。 */
export const MAX_UNPACKED_BYTES = 128 * 1024 * 1024;

/** 路径深度上限（与注册表同值）。 */
export const MAX_DEPTH = 12;

/** 单路径 UTF-8 字节上限（与注册表同值）。 */
export const MAX_PATH_BYTES = 512;

/** `pack.json` 解压后体积上限：清单是元数据，超过这个数一定是构造出来的。 */
export const MAX_MANIFEST_BYTES = 512 * 1024;

/** 注册表认的 kind（与 `eratw-market/scripts/market.mjs` 的 KINDS 逐值对齐）。 */
export const KINDS = ["kojo-pack", "dict-pack", "template-pack", "mod-pack"];

/** `pack.json` 允许的键（契约外键一律拒；`requires` / `overrideFunctions` 是客户端扩展）。 */
const MANIFEST_KEYS = [
  "schema", "kind", "id", "version", "name", "author", "license", "redistribute",
  "sourceUrl", "summary", "minAppVersion", "gameId", "files", "overrideFunctions", "requires",
];

const ID_RE = /^[a-z0-9][a-z0-9._-]{0,63}$/;
const VER_RE = /^\d+\.\d+\.\d+$/;
const HEX64_RE = /^[0-9a-f]{64}$/;
const SCHEMA = 1;

/**
 * 元数据文本的字符上限：与客户端 `MarketDraftCheck` 逐值同源。
 *
 * 这些字段原样进 PR 标题 / 正文（`上架 <id> v<ver>（<name>）`），几万字的 name 能把 PR 列表
 * 撑坏，换行/控制字符还能在标题里伪造出第二行。两端同值才不会出现「客户端放过、端点拒收」。
 */
const MAX_NAME_CHARS = 64;
const MAX_AUTHOR_CHARS = 64;
const MAX_LICENSE_CHARS = 120;
// 2026-12-05 主人要求：简介从 120 放宽到 500（客户端 MarketDraftCheck 同值）。
const MAX_SUMMARY_CHARS = 500;

/** 单行自由文本闸：控制字符（含换行）与长度。非字符串按「没给」处理。 */
export function textProblem(value, max, label) {
  if (typeof value !== "string") return null;
  if (/[\u0000-\u001f\u007f]/.test(value)) return `${label}不能包含换行或控制字符`;
  if (value.length > max) return `${label}最多 ${max} 个字符（现在 ${value.length} 个）`;
  return null;
}

/** R2 前缀：待审区。注册表 CI 按 `pending/<id>-<version>-<ts>.zip` 找原件。 */
export const PENDING_PREFIX = "market/pending/";

/** R2 前缀：已归档区（合并后由 webhook / cron 写入，注册表 CI 的兜底来源）。 */
export const ARCHIVE_PREFIX = "market/packs/";

/** zip 结构常量。 */
const SIG_LOCAL = 0x04034b50;
const SIG_CENTRAL = 0x02014b50;
const SIG_EOCD = 0x06054b50;

/* ------------------------------------------------------------------ *
 * path hygiene —— 与注册表 market.mjs 的 pathViolations 同判定、同顺序
 * ------------------------------------------------------------------ */

/** @returns {string|null} 违规说明；null = 合法 */
export function packPathProblem(path) {
  if (typeof path !== "string" || path.length === 0) return "文件路径不能为空";
  if (path.includes("\\")) return "路径不许用反斜杠（只认 posix 相对路径）";
  if (/^[A-Za-z]:/.test(path)) return "路径不许带盘符";
  if (path.includes(":")) return "路径不许含冒号（NTFS 备用数据流注入面）";
  if (path.startsWith("/")) return "路径不许是绝对路径";
  const segs = path.split("/");
  if (segs.some((s) => s === "" || s === "." )) return "路径含空段或点段";
  if (segs.some((s) => s === "..")) return "路径不许上跳（两点段）";
  if (segs[0] !== "files") return "内容路径必须以 files/ 开头";
  if (segs.length < 2) return "裸内容目录不是文件条目";
  if (segs.length > MAX_DEPTH) return `路径深度 ${segs.length} 超过上限 ${MAX_DEPTH}`;
  if (new TextEncoder().encode(path).length > MAX_PATH_BYTES) return `路径 UTF-8 超过 ${MAX_PATH_BYTES} 字节`;
  return null;
}

/* ------------------------------------------------------------------ *
 * zip：只读中央目录，只在需要时局部 inflate
 * ------------------------------------------------------------------ */

/**
 * 预扫中央目录（**不 inflate 任何内容**）。
 *
 * 全程 `Uint8Array` + `DataView`：Workers 没有 `Buffer`（未开 nodejs_compat），
 * 用 Node 的读写方法会在线上直接炸，而本地 node 测试却绿——这类差异只能在实现里掐死。
 *
 * @returns {{ok:true, entries:Array}|{ok:false, code:string, message:string}}
 */
export function readCentralDirectory(bytes) {
  if (bytes.length < 22) return { ok: false, code: "zip-invalid", message: "不是合法 ZIP：文件太小" };
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const u16 = (off) => dv.getUint16(off, true);
  const u32 = (off) => dv.getUint32(off, true);

  const floor = Math.max(0, bytes.length - 22 - 0xffff);
  let eocd = -1;
  for (let i = bytes.length - 22; i >= floor; i--) {
    if (u32(i) === SIG_EOCD) { eocd = i; break; }
  }
  if (eocd < 0) return { ok: false, code: "zip-invalid", message: "不是合法 ZIP：找不到中央目录尾（EOCD）" };
  const count = u16(eocd + 10);
  if (u16(eocd + 8) !== count) {
    return { ok: false, code: "zip-invalid", message: "不支持分卷 ZIP" };
  }
  if (count === 0) return { ok: false, code: "zip-empty", message: "ZIP 里没有任何条目" };
  if (count > MAX_ENTRIES) {
    return { ok: false, code: "too-many-entries", message: `ZIP 条目 ${count} 超过上限 ${MAX_ENTRIES}` };
  }
  let p = u32(eocd + 16);
  const entries = [];
  let declaredUnpacked = 0;
  const seen = new Set();
  for (let n = 0; n < count; n++) {
    if (p + 46 > bytes.length || u32(p) !== SIG_CENTRAL) {
      return { ok: false, code: "zip-invalid", message: `中央目录第 ${n + 1} 条签名不符` };
    }
    const method = u16(p + 10);
    const csize = u32(p + 20);
    const usize = u32(p + 24);
    const nlen = u16(p + 28);
    const elen = u16(p + 30);
    const clen = u16(p + 32);
    const lho = u32(p + 42);
    // 条目名越界：只校验了 46 字节头就 subarray 取名字，截断的包会被 TextDecoder 读出半截名，
    // 后面「清单↔中央目录对账」就会以别的原因报错（现象与真因对不上）。
    if (p + 46 + nlen > bytes.length) {
      return { ok: false, code: "zip-invalid", message: `中央目录第 ${n + 1} 条的条目名越界（文件被截断？）` };
    }
    let name;
    try {
      name = new TextDecoder("utf-8", { fatal: true }).decode(bytes.subarray(p + 46, p + 46 + nlen));
    } catch {
      return { ok: false, code: "zip-invalid", message: `中央目录第 ${n + 1} 条的条目名不是合法 UTF-8` };
    }
    p += 46 + nlen + elen + clen;
    if (seen.has(name)) return { ok: false, code: "zip-invalid", message: `ZIP 里同一个路径出现两次：${name}` };
    seen.add(name);
    if (method !== 0 && method !== 8) {
      return { ok: false, code: "zip-invalid", message: `${name}：不支持的压缩方法 ${method}（只认 stored / deflate）` };
    }
    if (lho + 30 > bytes.length || u32(lho) !== SIG_LOCAL) {
      return { ok: false, code: "zip-invalid", message: `${name}：本地文件头签名不符` };
    }
    const dataStart = lho + 30 + u16(lho + 26) + u16(lho + 28);
    if (dataStart + csize > bytes.length) {
      return { ok: false, code: "zip-invalid", message: `${name}：数据段越界（文件被截断？）` };
    }
    declaredUnpacked += usize;
    if (declaredUnpacked > MAX_UNPACKED_BYTES) {
      return { ok: false, code: "unpacked-too-big", message: `解压后总量超过上限 ${MAX_UNPACKED_BYTES} 字节` };
    }
    entries.push({ name, method, csize, usize, dataStart });
  }
  return { ok: true, entries };
}

/** 只解一条（`pack.json`）：输出缓冲钉死声明长度，解压炸弹到此截断。 */
async function inflateEntry(bytes, entry, limit) {
  if (entry.usize > limit) throw new Error(`解压后 ${entry.usize} 字节超过上限 ${limit}`);
  const comp = bytes.subarray(entry.dataStart, entry.dataStart + entry.csize);
  const out = new Uint8Array(entry.usize);
  if (entry.method === 0) {
    if (comp.length !== entry.usize) throw new Error("stored 条目长度与声明不符");
    out.set(comp);
    return out;
  }
  const ds = new DecompressionStream("deflate-raw");
  const stream = new Blob([comp]).stream().pipeThrough(ds);
  const reader = stream.getReader();
  let filled = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    if (filled + value.length > entry.usize) {
      await reader.cancel().catch(() => {});
      throw new Error("解压实际长度超过声明（疑似构造包）");
    }
    out.set(value, filled);
    filled += value.length;
  }
  if (filled !== entry.usize) throw new Error(`解压后长度 ${filled} 与声明 ${entry.usize} 不符`);
  return out;
}

/* ------------------------------------------------------------------ *
 * pack.json 形状闸 —— 与 market.mjs readManifest 同判定
 * ------------------------------------------------------------------ */

export function manifestProblem(j, expect) {
  if (j === null || typeof j !== "object" || Array.isArray(j)) return "pack.json 必须是 JSON 对象";
  if (j.schema !== SCHEMA) return `pack.json 的 schema 必须是 ${SCHEMA}（实际 ${JSON.stringify(j.schema)}）`;
  for (const k of ["kind", "id", "version", "name", "author", "license", "minAppVersion"]) {
    if (typeof j[k] !== "string" || j[k].length === 0) return `pack.json 的 ${k} 必须是非空字符串`;
  }
  if (!KINDS.includes(j.kind)) return `kind 必须是 ${KINDS.join(" / ")} 之一（实际 ${j.kind}）`;
  if (!ID_RE.test(j.id)) return `id 不合规（要 ^[a-z0-9][a-z0-9._-]{0,63}$，实际 ${j.id}）`;
  if (!VER_RE.test(j.version)) return `version 必须形如 1.0.0（实际 ${j.version}）`;
  if (!VER_RE.test(j.minAppVersion)) return `minAppVersion 必须形如 0.2.480（实际 ${j.minAppVersion}）`;
  const textBad = textProblem(j.name, MAX_NAME_CHARS, "name") ||
    textProblem(j.author, MAX_AUTHOR_CHARS, "author") ||
    textProblem(j.license, MAX_LICENSE_CHARS, "license") ||
    textProblem(j.summary, MAX_SUMMARY_CHARS, "summary");
  if (textBad) return textBad;
  if (j.redistribute !== true) {
    return "redistribute 必须为 true —— 原作者不许可时不得代理分发";
  }
  for (const k of ["summary", "sourceUrl", "gameId"]) {
    if (j[k] !== undefined && (typeof j[k] !== "string" || j[k].length === 0)) return `${k} 给了就必须是非空字符串`;
  }
  if (typeof j.sourceUrl === "string" && !/^https:\/\/\S+$/.test(j.sourceUrl)) return "sourceUrl 必须是 https:// 绝对 URL";
  if (j.overrideFunctions !== undefined) {
    if (!Array.isArray(j.overrideFunctions)) return "overrideFunctions 必须是字符串数组";
    const bad = j.overrideFunctions.findIndex((x) => typeof x !== "string" || x.length === 0);
    if (bad >= 0) return `overrideFunctions[${bad}] 必须是非空字符串（要函数名）`;
  }
  if (j.requires !== undefined) {
    if (!Array.isArray(j.requires)) return "requires 必须是字符串数组";
    const bad = j.requires.findIndex((x) => typeof x !== "string" || x.length === 0);
    if (bad >= 0) return `requires[${bad}] 必须是非空字符串（包名或 pkg@[min,max]）`;
  }
  for (const k of Object.keys(j)) {
    if (!MANIFEST_KEYS.includes(k)) return `pack.json 含契约外字段 ${k}`;
  }
  if (!Array.isArray(j.files)) return "pack.json 的 files 必须是数组";
  if (j.files.length > MAX_ENTRIES) return `files 条目 ${j.files.length} 超过上限 ${MAX_ENTRIES}`;
  const seen = new Set();
  let total = 0;
  for (let i = 0; i < j.files.length; i++) {
    const f = j.files[i];
    if (f === null || typeof f !== "object") return `files[${i}] 必须是对象`;
    for (const k of Object.keys(f)) {
      if (!["path", "bytes", "sha256"].includes(k)) return `files[${i}] 含未知字段 ${k}`;
    }
    const bad = packPathProblem(f.path);
    if (bad) return bad;
    if (seen.has(f.path)) return `files 里同一个路径出现两次：${f.path}`;
    seen.add(f.path);
    if (!Number.isInteger(f.bytes) || f.bytes < 0) return `${f.path} 的 bytes 必须是非负整数`;
    if (typeof f.sha256 !== "string" || !HEX64_RE.test(f.sha256)) return `${f.path} 的 sha256 必须是 64 位小写十六进制`;
    total += f.bytes;
    if (total > MAX_UNPACKED_BYTES) return `解压后总量超过上限 ${MAX_UNPACKED_BYTES} 字节`;
  }
  if (expect) {
    if (j.id !== expect.id) return `pack.json 的 id=${j.id} 与提交身份 ${expect.id} 不符`;
    if (j.version !== expect.version) return `pack.json 的 version=${j.version} 与提交身份 ${expect.version} 不符`;
  }
  return null;
}

/* ------------------------------------------------------------------ *
 * GitHub：一次提交整棵树，开 PR
 * ------------------------------------------------------------------ */

function githubHeaders(token) {
  return {
    authorization: `Bearer ${token}`,
    accept: "application/vnd.github+json",
    "user-agent": "eratw-market-worker",
    "content-type": "application/json",
  };
}

async function gh(token, method, path, body) {
  const res = await fetch(`https://api.github.com${path}`, {
    method,
    headers: githubHeaders(token),
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { /* 非 JSON 响应按纯文本处理 */ }
  return { status: res.status, json, text };
}

/**
 * 读注册表仓 master 的 HEAD 与其树（开 PR 的底座）。
 *
 * 拆出来是因为「注册表够不够得着」必须在**落 R2 之前**判：仓名写错 / token 缺权限时，
 * 先写几十 MB 到待审区再回一句 registry-unavailable，等于留下一堆没人认领的孤儿对象。
 */
async function readRegistryBase(token, repo) {
  const ref = await gh(token, "GET", `/repos/${repo}/git/ref/heads/master`);
  if (ref.status !== 200) {
    return {
      ok: false,
      code: "registry-unavailable",
      message: `注册表仓 ${repo} 的 master 分支读不到（token 权限或仓名不对）`,
    };
  }
  const headSha = ref.json.object.sha;
  const commit = await gh(token, "GET", `/repos/${repo}/git/commits/${headSha}`);
  if (commit.status !== 200) {
    return { ok: false, code: "registry-unavailable", message: "注册表仓 HEAD 提交读不到" };
  }
  return { ok: true, headSha, baseTree: commit.json.tree.sha };
}

/**
 * 已发布版本不可变：master 上已有这个版本的 `pack.json` ⇒ 直接拒（改内容请 bump）。
 *
 * 不靠「CI 事后对账」兜：那会让作者拿到一条看起来成功、合并后必然判红的 PR。
 * 也刻意排在落 R2 之前——被拒的上传不该留下待审原件。
 */
async function publishedProblem(token, repo, packPath, version) {
  const published = await gh(token, "GET", `/repos/${repo}/contents/${packPath}`);
  if (published.status !== 200) return null;
  return {
    code: "version-exists",
    message: `v${version} 已经发布过了：已发布内容不可变，请把版本号升一级再发`,
  };
}

/**
 * 在注册表仓开一个只带 `pack.json` 的 PR。
 *
 * 分支名固定 `publish/<id>-<version>`：同一包版本重复上传天然幂等（同分支覆盖提交），
 * 不同版本互不干扰。`registry` 是 [readRegistryBase] 刚读到的底座（同一轮请求里不重复读）。
 */
async function openPullRequest(token, repo, { kind, id, version, name, manifestText, reportLines, player, registry, packPath }) {
  const prBase = "master";
  const branch = `publish/${id}-${version}`;
  const headSha = registry.headSha;
  const fail = (code, message) => ({ ok: false, code, message });

  // 幂等：同一包版本已经有 open PR ⇒ 直接把新提交推上去（force），不另开一条
  const existing = await gh(token, "GET", `/repos/${repo}/pulls?head=${repo.split("/")[0]}:${branch}&state=open`);
  const openPr = Array.isArray(existing.json) ? existing.json[0] : null;

  const blob = await gh(token, "POST", `/repos/${repo}/git/blobs`, { content: manifestText, encoding: "utf-8" });
  if (blob.status !== 201) return fail("registry-unavailable", "写清单 blob 失败（token 需要 Contents: Read and write）");

  const tree = await gh(token, "POST", `/repos/${repo}/git/trees`, {
    base_tree: registry.baseTree,
    tree: [{ path: packPath, mode: "100644", type: "blob", sha: blob.json.sha }],
  });
  if (tree.status !== 201) return fail("registry-unavailable", "建树失败");

  const title = `上架 ${id} v${version}（${name}）`;
  const body = [
    `**${kind}** \`${id}\` \`${version}\` —— 由客户端一键发布，待维护者审核。`,
    "",
    "### 上传校验（Worker 结构闸）",
    ...reportLines.map((l) => `- ${l}`),
    "",
    "### 待审原件",
    `R2 \`${PENDING_PREFIX}${id}-${version}-*.zip\`（CI 会从这里取回 zip、解包补全 \`files/\` 明文并逐文件重算 sha256）`,
    "",
    `> 提交来源：匿名客户端${player ? `（player ${player.slice(0, 8)}…）` : ""}，未登记任何账号。`,
    "> 审核只看 diff：本 PR 里的 `files/**` 是 CI 补全后的明文，逐文件可在网页上直接读。",
  ].join("\n");

  const newCommit = await gh(token, "POST", `/repos/${repo}/git/commits`, {
    message: openPr
      ? `publish(${id}): 重新上传 v${version}\n\n${reportLines.join("\n")}`
      : `publish(${kind}/${id}@${version}): 客户端一键发布\n\n${reportLines.join("\n")}`,
    tree: tree.json.sha,
    parents: [headSha],
  });
  if (newCommit.status !== 201) return fail("registry-unavailable", "建提交失败");

  const refBody = { ref: `refs/heads/${branch}`, sha: newCommit.json.sha, force: true };
  const madeRef = await gh(token, "POST", `/repos/${repo}/git/refs`, refBody);
  if (madeRef.status !== 201 && madeRef.status !== 422) {
    return fail("registry-unavailable", `建分支 ${branch} 失败`);
  }
  if (madeRef.status === 422) {
    // 分支已存在（上个 PR 关掉了）：强制指到新提交，幂等重开
    const patched = await gh(token, "PATCH", `/repos/${repo}/git/refs/heads/${branch}`, { sha: newCommit.json.sha, force: true });
    if (patched.status !== 200) return fail("registry-unavailable", `更新分支 ${branch} 失败`);
  }

  if (openPr) {
    return { ok: true, prUrl: openPr.html_url, branch, reused: true };
  }

  const pr = await gh(token, "POST", `/repos/${repo}/pulls`, { title, head: branch, base: prBase, body });
  if (pr.status !== 201) {
    return fail("pr-failed", `分支已推好，但 PR 开不出来：${pr.json?.message ?? pr.status}（手动到 ${repo} 开 PR 即可）`);
  }
  return { ok: true, prUrl: pr.json.html_url, branch, reused: false };
}

/* ------------------------------------------------------------------ *
 * 主入口
 * ------------------------------------------------------------------ */

function jsonResponse(body, status) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

/**
 * `POST /market/publish`。
 *
 * 入参：
 * - `X-Eratw-Token`：与上报面同一个共享口令（APK 内置，挡无凭据垃圾）。
 * - `X-Market-Zip-Sha256`：包体 sha256（客户端本地算）。**不在 Worker 上验证**，只登记进
 *   R2 meta，由 CI 取回原件后对拍；声明值与实际不符 ⇒ 补全步直接判红。
 * - `Content-Length`：必须给（缺失即拒），据此先挡超额请求再去读 body。
 * - `X-Eratw-Player`（可选）：匿名玩家 id，只进 meta 与日志，不做身份。
 */
export async function handleMarketPublish(request, env) {
  if (request.method !== "POST") return jsonResponse({ error: "只接受 POST" }, 405);

  if (!env.REPORT_TOKEN) return jsonResponse({ error: "REPORT_TOKEN 未配置" }, 500);
  const token = request.headers.get("X-Eratw-Token") || "";
  if (token !== env.REPORT_TOKEN) return jsonResponse({ rejected: { code: "forbidden", message: "凭据不符：请更新到最新版客户端" } }, 403);

  if (!env.UPDATES) return jsonResponse({ rejected: { code: "storage-unavailable", message: "存储未绑定（R2 UPDATES）" } }, 503);
  if (!env.MARKET_REPO || !env.GITHUB_MARKET_TOKEN) {
    return jsonResponse({
      rejected: { code: "publisher-offline", message: "发布通道尚未配置（维护者需设置 MARKET_REPO 与 GITHUB_MARKET_TOKEN）" },
    }, 503);
  }

  const declaredSha = (request.headers.get("X-Market-Zip-Sha256") || "").toLowerCase();
  if (!HEX64_RE.test(declaredSha)) {
    return jsonResponse({
      rejected: { code: "container-digest", message: "缺少包体 sha256（X-Market-Zip-Sha256 头），请更新客户端后重试" },
    }, 400);
  }

  const declaredLen = Number(request.headers.get("Content-Length") || "0");
  if (!Number.isFinite(declaredLen) || declaredLen <= 0) {
    return jsonResponse({ rejected: { code: "length-required", message: "请求必须带 Content-Length" } }, 411);
  }
  if (declaredLen > MAX_UPLOAD_BYTES) {
    return jsonResponse({
      rejected: { code: "zip-too-big", message: `包体 ${declaredLen} 字节超过上限 ${MAX_UPLOAD_BYTES} 字节` },
    }, 413);
  }

  let buf;
  try {
    buf = new Uint8Array(await request.arrayBuffer());
  } catch {
    return jsonResponse({ rejected: { code: "body-unreadable", message: "包体读取失败，请重试" } }, 400);
  }
  if (buf.length === 0) return jsonResponse({ rejected: { code: "zip-empty", message: "包体为空" } }, 400);
  if (buf.length > MAX_UPLOAD_BYTES) {
    return jsonResponse({ rejected: { code: "zip-too-big", message: `包体 ${buf.length} 字节超过上限 ${MAX_UPLOAD_BYTES} 字节` } }, 413);
  }
  const bytes = buf;
  const cd = readCentralDirectory(bytes);
  if (!cd.ok) return jsonResponse({ rejected: { code: cd.code, message: cd.message } }, 400);

  // 结构闸：根级只允许 pack.json 一个元数据文件，其余一律 files/**
  const manifestEntry = cd.entries.find((e) => e.name === "pack.json");
  if (!manifestEntry) {
    return jsonResponse({ rejected: { code: "manifest-missing", message: "包根目录缺 pack.json（客户端一键发布会自动生成）" } }, 400);
  }
  for (const e of cd.entries) {
    if (e.name === "pack.json") continue;
    const bad = packPathProblem(e.name);
    if (bad) return jsonResponse({ rejected: { code: "path-invalid", message: bad } }, 400);
  }

  let manifestText;
  let manifest;
  try {
    const manifestBytes = await inflateEntry(bytes, manifestEntry, MAX_MANIFEST_BYTES);
    manifestText = new TextDecoder("utf-8", { fatal: true }).decode(manifestBytes);
    manifest = JSON.parse(manifestText);
  } catch (err) {
    return jsonResponse({ rejected: { code: "manifest-unreadable", message: `pack.json 读不出来：${err.message}` } }, 400);
  }

  const mProblem = manifestProblem(manifest);
  if (mProblem) return jsonResponse({ rejected: { code: "manifest-invalid", message: mProblem } }, 400);

  // 清单 ↔ 中央目录双向对账（path 集合逐条相等、bytes 逐条相等）
  const inZip = new Map();
  for (const e of cd.entries) if (e.name !== "pack.json") inZip.set(e.name, e.usize);
  const declared = new Map(manifest.files.map((f) => [f.path, f.bytes]));
  for (const p of declared.keys()) {
    if (!inZip.has(p)) {
      return jsonResponse({ rejected: { code: "manifest-mismatch", message: `清单声明了 ${p}，但 ZIP 里没有这个文件` } }, 400);
    }
  }
  for (const p of inZip.keys()) {
    if (!declared.has(p)) {
      return jsonResponse({ rejected: { code: "manifest-mismatch", message: `ZIP 里有 ${p}，但清单没声明（重新打包可自动补全）` } }, 400);
    }
    if (declared.get(p) !== inZip.get(p)) {
      return jsonResponse({
        rejected: { code: "manifest-mismatch", message: `${p} 在清单里写 ${declared.get(p)} 字节，ZIP 里是 ${inZip.get(p)} 字节` },
      }, 400);
    }
  }

  const { kind, id, version, name } = manifest;
  const packPath = `packs/${kind}/${id}/${version}/pack.json`;

  // 先判「注册表收不收」，再落 R2：仓不可达 / 版本已发布时不该把几十 MB 写进待审区
  //（写了没人认领，还会让 CI 的存量补全在成堆孤儿对象里挑原件）。
  const registry = await readRegistryBase(env.GITHUB_MARKET_TOKEN, env.MARKET_REPO);
  if (!registry.ok) {
    return jsonResponse({ rejected: { code: registry.code, message: registry.message } }, 502);
  }
  const already = await publishedProblem(env.GITHUB_MARKET_TOKEN, env.MARKET_REPO, packPath, version);
  if (already) return jsonResponse({ rejected: already }, 409);

  const keyBase = `${id}-${version}-${Date.now()}`;
  const zipKey = `${PENDING_PREFIX}${keyBase}.zip`;
  const metaKey = `${PENDING_PREFIX}${keyBase}.json`;
  const player = (request.headers.get("X-Eratw-Player") || "").slice(0, 64);

  const report = {
    containerSha256: declaredSha,
    containerBytes: buf.length,
    entries: cd.entries.length,
    unpackedBytes: cd.entries.reduce((n, e) => n + e.usize, 0),
    structuralChecks: "central-directory+manifest",
    player: player || null,
    uploadedAt: new Date().toISOString(),
  };

  try {
    await env.UPDATES.put(zipKey, buf, {
      httpMetadata: { contentType: "application/zip" },
      customMetadata: { declaredSha256: declaredSha, player },
    });
    await env.UPDATES.put(metaKey, JSON.stringify({ manifest, report }), {
      httpMetadata: { contentType: "application/json" },
    });
  } catch {
    return jsonResponse({ rejected: { code: "storage-failed", message: "暂存失败（存储暂时不可用），请稍后重试" } }, 503);
  }

  const reportLines = [
    `结构闸通过：${cd.entries.length} 条目 / ${report.unpackedBytes} 字节解压后 / 包体 ${buf.length} 字节`,
    `清单：kind=\`${kind}\` id=\`${id}\` version=\`${version}\` minAppVersion=\`${manifest.minAppVersion}\``,
    `容器 sha256（客户端声明，CI 侧对实测定）：\`${declaredSha}\``,
  ];

  let pr;
  try {
    pr = await openPullRequest(env.GITHUB_MARKET_TOKEN, env.MARKET_REPO, {
      kind, id, version, name, manifestText, reportLines, player, registry, packPath,
    });
  } catch (err) {
    pr = { ok: false, code: "registry-error", message: `开 PR 时出错：${err.message}` };
  }

  if (!pr.ok) {
    // 包已落 R2：即使 PR 没开成也不丢，维护者可按 metaKey 手工补
    return jsonResponse({
      rejected: { code: pr.code, message: pr.message, pendingKey: zipKey },
    }, 502);
  }

  return jsonResponse({
    ok: true,
    prUrl: pr.prUrl,
    branch: pr.branch,
    reused: pr.reused,
    pendingKey: zipKey,
    id,
    kind,
    version,
  }, 200);
}

/**
 * 索引镜像面（`GET /market/index.json`）：把注册表 gh-pages 的索引代理出来。
 *
 * 为什么需要：`poboking.github.io` 在大陆被墙（`Failed to connect …:443`）是常态，
 * 客户端的**第一候选**（`PREFERRED_INDEX_URL`）就是这里，被墙的那条退第二候选。
 * 只代理**一个固定 URL**（不接受任何参数），所以不存在拿它当通用代理用的口子；
 * 边缘缓存 5 分钟，跟 gh-pages 的发布节奏同量级。
 *
 * 仓名从 `MARKET_REPO` 派生（与客户端 `MARKET_REPO_NAME` 同源一处 wrangler 配置），
 * 不在本函数里再写一份 `owner/repo` 字面量——改仓名漏改一处就是静默 404。
 */
export async function handleMarketIndex(request, env) {
  if (request.method !== "GET" && request.method !== "HEAD") {
    return jsonResponse({ error: "只接受 GET" }, 405);
  }
  const repoSlug = env.MARKET_REPO || "Poboking/eratw-market";
  const repoPath = repoSlug.split("/").pop();
  const origin = env.MARKET_INDEX_ORIGIN || `https://poboking.github.io/${repoPath}/index.json`;
  let res;
  try {
    res = await fetch(origin, { cf: { cacheTtl: 300, cacheEverything: true } });
  } catch {
    return new Response(JSON.stringify({ error: "索引源暂时不可达" }), {
      status: 502,
      headers: { "content-type": "application/json; charset=utf-8" },
    });
  }
  if (!res.ok) {
    return new Response(JSON.stringify({ error: `索引源回 ${res.status}` }), {
      status: 502,
      headers: { "content-type": "application/json; charset=utf-8" },
    });
  }
  const body = await res.text();
  return new Response(request.method === "HEAD" ? null : body, {
    status: 200,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "public, max-age=300",
    },
  });
}

/* ------------------------------------------------------------------ *
 * 官方素材包镜像面（GET /vault/<name>）
 * ------------------------------------------------------------------ */

/**
 * 索引里可下载资产的镜像白名单：资产名 → GitHub Release 直链。
 *
 * 逐项在册、不接受任意路径参数当 URL —— 绝不把这条路由开放成通用反代，
 * 否则别人能拿我们的域名白嫖流量 / 绕过 CF 的滥用闸。**新增上架包必须同时改这里 +
 * 部署 Worker，再重跑注册表 CI**：`publish.yml` 在改写 zip.url 之前会 HEAD 探测
 * `/vault/<asset>`，不在表里就硬失败 ⇒ gh-pages 索引不会更新，玩家端看不到新包。
 * 名字与注册表 CI 产出的 Release 资产名逐字一致（`<id>-<version>.zip`）。
 */
export const VAULT_ASSETS = {
  "tw-background-20260807.zip":
    "https://github.com/Poboking/eratw-vault/releases/download/v1.0.0/tw-background-20260807.zip",
  "tw-bgm-20261105.7z":
    "https://github.com/Poboking/eratw-vault/releases/download/v1.0.0/tw-bgm-20261105.7z",
  // 2026-12-09 撤出：`my.kojo.pack-1.0.0.zip` 曾在这里反代 eratw-market 的 Release
  // （口上包 zip.url 直链大陆超时）。该包因上游 bug 已从注册表下架、Release 一并删除，
  // 白名单跟着撤销——留一条指向死资产的条目只会让玩家拿到 CF 边缘的 404。
  // 重新上架时：注册表 packs/ 放回源 → CI 发新 Release → 这里加回条目 → 客户端索引自更新。
  // 2026-12-12 新增：口上包 `rala.potion-no-water` v1.0.0（玩家 Ralata，注册表 PR #4）。
  // 上一轮 master 发布即因本表缺这一条而在 vault 闸处 exit 1，索引没落地。
  "rala.potion-no-water-1.0.0.zip":
    "https://github.com/Poboking/eratw-market/releases/download/rala.potion-no-water-v1.0.0/rala.potion-no-water-1.0.0.zip",
  // 2026-12-24 新增：口上包 `exile.goblin` v1.0.1（玩家 Ralata，开除红魔馆哥布林补丁）。
  // 原 1.0.0 误标 mod-pack 装的是 Python 脚本树，已改为根级 files/ERB/ 的源态包并 bump 1.0.1。
  "exile.goblin-1.0.1.zip":
    "https://github.com/Poboking/eratw-market/releases/download/exile.goblin-v1.0.1/exile.goblin-1.0.1.zip",
};

/**
 * 官方素材包镜像（`GET|HEAD /vault/<name>`）：流式反代 GitHub Release 资产。
 *
 * 为什么存在：Release 直链（`objects.githubusercontent.com`）在大陆直连超时（实测 21s / 000），
 * 而 `eratw-android.asia` 走 CF 边缘在大陆直连 200。客户端下载白名单已含这个主机，
 * 所以把索引里的下载地址指到这里，玩家就能直连下大包，不碰 GitHub 直链。
 *
 * **零 R2 / 零 Cache 占用**：不读 body 到内存、不写桶、不进 Cache API
 * （855 MiB 的 7z 也超 Cache API 单对象 512 MB 闸）。只把上游的 `body` 流原样透传：
 * Worker 内存线与响应体大小都不成问题（Workers 无响应体上限，只有 128 MiB isolate 内存，
 * 流式不缓冲就不占）。sha256 对账由客户端 `MarketResourceInstaller` 做，这里不重复哈希。
 *
 * 支持 Range 断点续传：原样转发 `Range` 头给上游，透传 206 / `Content-Range` /
 * `Accept-Ranges`；上游 416 也原样回（客户端据 416 丢 .part 重来）。
 * 只转发安全响应头，剥掉 hop-by-hop 与 `set-cookie` 之类。
 */
export async function handleVaultMirror(request, url) {
  if (request.method !== "GET" && request.method !== "HEAD") {
    return jsonResponse({ error: "只接受 GET" }, 405);
  }
  // 畸形百分号编码（`%ZZ`）会让 decodeURIComponent 抛 URIError；按「不存在的资产」收口，
  // 别把客户端的坏 URL 变成 Worker 500。白名单是精确 key 匹配，解码失败天然进不了表。
  // 不接受任意查询串：资产由精确 key 选中，query 不参与选源；放行 ?x=1 只会让随机串刷源站。
  if (url.search) {
    return jsonResponse({ error: "素材包不存在" }, 404);
  }
  let name;
  try {
    name = decodeURIComponent(url.pathname.slice("/vault/".length));
  } catch {
    return jsonResponse({ error: "素材包不存在" }, 404);
  }
  const origin = Object.prototype.hasOwnProperty.call(VAULT_ASSETS, name) ? VAULT_ASSETS[name] : null;
  if (!origin) {
    return jsonResponse({ error: "素材包不存在" }, 404);
  }

  const headers = {};
  const range = request.headers.get("Range");
  if (range) headers.Range = range;
  const ifNoneMatch = request.headers.get("If-None-Match");
  if (ifNoneMatch) headers["If-None-Match"] = ifNoneMatch;

  let upstream;
  try {
    upstream = await fetch(origin, { headers, redirect: "follow" });
  } catch {
    return new Response(JSON.stringify({ error: "素材源暂时不可达" }), {
      status: 502,
      headers: { "content-type": "application/json; charset=utf-8" },
    });
  }

  // 不透传上游 `cache-control`：Release 的缓存指令可能让边缘/浏览器尝试缓存 855 MiB 的 7z，
  // 而 Cache API 单对象上限 512 MB（超了会报错或半截命中）。这里一律 no-store，下载由客户端
  // sha256 对账兜底。Vary 防 Range / 条件请求的变体串包。
  const safe = [
    "content-type", "content-length", "content-range", "accept-ranges",
    "etag", "last-modified",
  ];
  const outHeaders = {
    "access-control-allow-origin": "*",
    "cache-control": "no-store",
    "vary": "Range, If-None-Match",
  };
  for (const key of safe) {
    const value = upstream.headers.get(key);
    if (value !== null) outHeaders[key] = value;
  }
  if (!outHeaders["accept-ranges"]) outHeaders["accept-ranges"] = "bytes";
  if (!outHeaders["content-type"]) outHeaders["content-type"] = "application/octet-stream";

  const status = upstream.status === 304 ? 304 : upstream.status;
  const body = request.method === "HEAD" || status === 304 ? null : upstream.body;
  return new Response(body, { status, headers: outHeaders });
}
