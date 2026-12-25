/**
 * eratw 报错收集端点 + 更新产物分发（方案③：Cloudflare Workers + KV + R2）。
 *
 * ## 四个面
 *
 * 1. **上报面**（POST /report、GET /reports、GET /report/<键>）：需要令牌，用 KV 存报告；
 *    同一个 POST /report 还接收带 `kind: "update-funnel"` 的更新漏斗批（按事件名+UTC 日
 *    聚合计数进 D1 `funnel_counts`，只读出口 GET /funnel-stats）与 `kind: "player-presence"` 的
 *    匿名玩家登记（R2 不可变账本 + D1 精确计数器，不占 KV 免费额度），与纯文本错误报告按 kind 分流；
 * 2. **判读面**（GET /stats、GET /sample/<指纹>、POST /reindex）：同样要令牌，只做聚合与历史回填；
 * 3. **更新面**（GET /updates/<file>）：公开只读，从 R2 桶 `eratw-updates` 取产物（APK/zip/manifest），
 *    支持 Range 断点续传，CORS 全开。
 * 4. **统计面**（GET /players、GET /players/raw）：公开只读，**只回总数**，一个匿名编号
 *    都不出网。**主要读面是 GitHub Actions**：公开仓的 workflow 每 30 分钟拉一次 /players/raw，
 *    把数字写进 badges/*.json，shields.io 从 raw.githubusercontent.com 读静态文件，
 *    不直接打本 Worker；/players 本身保留成可选的直连 endpoint 徽章。读面只读 **D1 计数器**
 *    （site_totals / site_daily，O(1) 两行）；`env.TELEMETRY` R2 桶的 `player/` 与 `active/`
 *    前缀是不可变账本（写面先写 R2 再写 D1，D1 失败回 503 且由每小时 Cron 对账补齐）。
 *    整个统计面一次 KV 都不碰，KV 免费档每天 1000 次写 / 1000 次 list 全留给错误报告。
 * 5. **站点统计面**（POST /site/hit、GET /site/stats）：公开的浏览 / 下载去重计数（D1
 *    site_visitors / site_downloaders），外加玩家数、日活与新增（D1 单一读面）；R2 只剩
 *    site/ 前缀的 rollup 与峰值。一次 KV 都不碰。写入只收介绍页来源（traesite.cn），
 *    读取只回聚合值，边缘缓存 300 秒。
 *
 * 部署 runbook（含 KV id 与 secret 的填法）见同目录 wrangler.toml 注释；
 * 本地对拍跑同目录 worker.test.mjs（node，不部署）。
 *
 * ## 安全与隐私口径
 *
 * - 写入必须带 `X-Eratw-Token`（与 wrangler secret 比对），挡无凭据垃圾；
 *   这是共享口令不是强鉴权，别把它当安全边界；
 * - 读取同样要令牌：报错里可能有玩家屏幕上的口上文段，不公开；
 * - 更新面公开（清单暴露版本号与文件名是分发本来就是公开的，不新增隐私面）；
 * - 统计面公开但**只有聚合值**：`player/<id>` 里的 id 是 App 本地 SecureRandom 生成的
 *   32 字节随机串，与设备号 / Android ID / 账号 / 存档一概无关；服务端不存 IP、UA、
 *   客户端时间、版本号，累积键的值只有一个首次见到的 UTC 日。`GET /players` 回包里
 *   连一个 id 都没有，shields.io 与 GitHub 的图片代理只见得到 label 与一个数字；
 * - 写入侧（含玩家登记）仍走要令牌的 POST /report，不给匿名写开新口子；
 * - R2 桶 `eratw-updates`：更新产物只读、不要令牌，客户端用 Range 续传大文件（APK ~743 MiB）；
 *   桶内另有 `player/` 与 `active/` 两个统计内部前缀，由写入面维护，更新面拒绝把它们
 *   当产物下载（见 handleUpdates）。R2 免费档 Class A 写 100 万次/月、Class B 读
 *   1000 万次/月，与 KV 的 1000 写/天、1000 list/天 是两个独立池子 —— 玩家每天
 *   一次心跳不会挤占任何 KV 额度，反过来 KV 挂掉也不影响统计与更新两面。
 *
 * ## 去重口径（2026-11-04 inbox 波；判读侧的全部账都记在这段）
 *
 * 一次上传最多写三类键，正文最多落一份：
 *
 * - `occ/<指纹>/<上报毫秒>-<类型码>-<退化位>-<版本位>-<机型码>-<签名码>`：每次上传一条，**只增不改**。
 *   它是计数真相 —— 读改写在两个 Worker 实例并发时会丢增量，不可变键不会；聚合维度全写进键名，
 *   所以 GET /stats 一次 list 就出表，一个正文都不拉。
 * - `idx/<指纹>`：这条内容的首份正文落在哪个键（签名码、类型、版本、机型、退化位、条数）。
 *   读它才决定「要不要再存一遍正文」。
 * - `lbl/<签名码>`：签名码对应的原文（归一后的信息 + 脚本位置），一份签名只写一次，出表时贴标签用。
 *
 * 指纹吃什么：只吃**正文**。`X-Eratw-Report-Name` 那套秒级避让文件名、上报毫秒、令牌都不进哈希——
 * 同一份文件重发时这些必然变，变了也不代表换了件事。归一掉的正文字段只有一个：`报告时间：` 整行
 * （core-vm/src/main/kotlin/com/eratw/port/core/diag/ErrorReport.kt:122 与
 * app/src/main/kotlin/com/eratw/port/android/ErrorReportCollector.kt:563 都在生成时写这一行；
 * 最小退化报告在连格式化时间都失败时退化成裸毫秒，ErrorReportCollector.kt:552，同一行规则一起归一）。
 * 除此之外只做折行（CRLF 折 LF）与行尾空白清理，其余逐字节进哈希。
 *
 * 误判方向（宁可留双份的具体边界）：归一掉时间后，「正文只差时间」的两份会被并成一条。这只在正文
 * 已经有能区分两次事故的东西时才允许 —— `信息：` / `脚本位置：` / 至少一条 `t=<数字>ms` 轨迹行，
 * 三者有其一才算「有身份」。没身份的（连信息都没写出来的最小退化报告）把 `报告时间：` 原值**加回**
 * 哈希，于是它只在整份正文含时间完全相同时才合并：2026-11-03 那三份「内存见底、正文几乎一字不差」
 * 的退化报告因此各留一条，不会被并成「一次事故」。
 *
 * 命中重复时怎么办：**不拒收**，照样回 204（App 侧 2xx 即算发成功并把文件名落进 `.uploaded` 索引，
 * app/src/main/kotlin/com/eratw/port/android/ErrorReportUploader.kt:169-170；回 4xx 会让它无限补发），
 * 正文不再落第二份，只多一条 occ 计数并把 idx 的条数尽力 +1。代价写清楚：
 * 一、/reports 的条数从此**不等于**上报数，真实上报数读 /stats 的 occurrences；
 * 二、重复上传只留首份正文 —— 同机同签名反复上传的那几份不再各占一条 KV；
 * 三、idx 是读改写，并发最坏丢一次增量（occ 不受影响），两个实例同时首传同一内容时会多存一份正文；
 * 四、正文写入真失败（KV 抛）就回 5xx，让 App 侧留文件下次补发 —— 计数可以不准，报告不许丢。
 */

const MAX_BODY_BYTES = 512 * 1024;
const REPORT_MARKER = "eraTW 安卓移植版 错误报告";
// 清单返回的最近报告条数。2026-11-04 从 100 提到 1000：当天 KV 实测共 617 份
// （最早 10-27），500 仍会漏最旧的 117 份；1000 覆盖全量并留 ~380 份余量。
// 分桶工具只看得见 LIST_LIMIT 以内的条目，「有可能漏」的正是这一段。
const LIST_LIMIT = 1000;

// 更新漏斗：POST /report 里带这个 kind 的 JSON 批按「事件名 + UTC 日」聚合计数，
// 与纯文本错误报告共用同一个端点和令牌。事件名白名单与 core 的 UpdateTelemetry 一致，
// 只数这十二个，未知事件与坏输入整条跳过，不污染聚合表。
// install_result（第 6 拍，安装终态）同样只数事件名：outcome / status 两维**不进键名**，
// 也不进任何别的键 —— 漏斗键的构成恒为 `funnel/<UTC 日>/<事件名>` 两格，聚合侧拿不到
// 任何能定位到设备的读数（隐私三条与 core 的 UpdateTelemetry 类头同口径）。
// assets_applied（第 7 拍，数据包应用终态，U10）是唯一例外：它的 kind（应用走的是
// 块级差量 / 文件级差量 / 全量哪一档）是聚合表要分桶的维度，落成
// `funnel/<UTC 日>/assets_applied/<kind>` 三格键 —— 档位是词表枚举不是自由文本，
// 不构成新的隐私面；失败档 kind 可缺（归档连打开都打不开时档位没探出来），落无后缀桶。
//
// 2026-12-18：漏斗计数从 KV 迁到 D1（`eratw-telemetry`，表 `funnel_counts`）。
// 原来每批事件对当天每个事件键做一次 KV 读改写：460 日活 × 2 拍 ≈ 920 次写/日，
// 叠加错误报告 200~350 次写/日直接顶穿免费 KV 1000 写/日，当天后续 /report 全 500。
// D1 免费档 100,000 行写/日、5,000,000 行读/日，一条 UPSERT 增量累加且天然原子，
// 单批事件只占一次 batch，不再随日活线性撞免费写闸。
const FUNNEL_KIND = "update-funnel";

const FUNNEL_TABLE = "funnel_counts";
const FUNNEL_UPSERT_SQL =
  `INSERT INTO ${FUNNEL_TABLE} (day, name, count) VALUES (?, ?, ?) ` +
  "ON CONFLICT(day, name) DO UPDATE SET count = count + excluded.count";
const FUNNEL_EVENT_NAMES = [
  "check_started", "check_ok", "check_failed",
  "offer_shown", "offer_action",
  "download_started", "download_finished", "download_cancelled", "download_failed",
  "install_requested", "install_result", "assets_applied",
];
// 第 7 拍的维词表，与 core UpdateTelemetry.validate 同口径：
// - kind 三值与 core 的 DataArtifactKind 枚举名逐字对齐（apk/assets/download 那些别的词表进不来）；
// - outcome 只收两档：应用跑在冷启解包线程上，没有可取消的形态，「版本不需要」根本不应用；
// - failure 只在 failed 档必带，且是短标签（字母数字加 `._-`，上限 40 与 core 的
//   MAX_DIM_CHARS 一致）—— problem 原话可能带路径与文件名，灌进来整条拒。
const FUNNEL_ASSETS_KINDS = new Set(["block_delta", "file_delta", "full"]);
const FUNNEL_APPLY_OUTCOMES = new Set(["success", "failed"]);
const FUNNEL_FAILURE_TAG_RE = /^[A-Za-z0-9._-]{1,40}$/;

// assets_applied 的一条是否收得下（镜像 core 对这一事件的裁定，第二道闸）：
// 维缺省按 undefined 处理，null 与 undefined 同当「没带」。
function funnelAssetsAppliedOk(ev) {
  const has = (v) => v !== undefined && v !== null;
  if (typeof ev.outcome !== "string" || !FUNNEL_APPLY_OUTCOMES.has(ev.outcome)) return false;
  if (has(ev.kind) && (typeof ev.kind !== "string" || !FUNNEL_ASSETS_KINDS.has(ev.kind))) return false;
  if (ev.outcome === "success") {
    // 成功档必带合法档位（NONE 档没有应用拍）；且不许蹭 failure 维。
    if (!has(ev.kind)) return false;
    return !has(ev.failure);
  }
  // 失败档：failure 必带且是短标签；kind 仍可带（词表内）。
  return typeof ev.failure === "string" && FUNNEL_FAILURE_TAG_RE.test(ev.failure);
}
// 匿名玩家数（2026-11-08 波）：POST /report 里带这个 kind 的 JSON 是一次登记/心跳。
// body 只认 {"kind":"player-presence","id":"<64 位小写十六进制>"}：id 是 App 首次启动
// 用 SecureRandom 生成的 32 字节随机串，与设备号 / Android ID / 账号 / 存档一概无关。
// 服务端只拿它当去重键，不存 IP、UA、客户端时间、版本号。
const PRESENCE_KIND = "player-presence";
// 统计内部前缀：与更新产物（manifest.txt / apk / zip）同桶但命名空间隔开，
// handleUpdates 明确拒绝把这两个前缀当产物下载。
const PLAYER_PREFIX = "player/";
const ACTIVE_PREFIX = "active/";
const PLAYER_ID_RE = /^[0-9a-f]{64}$/;
// 活跃键按 UTC 日前缀隔离，旧键由桶生命周期规则（active/ 前缀 21 天）收尸；player/ 持久。
const PLAYER_R2_PAGE_SIZE = 1000;
const PLAYER_BADGE_CACHE_SECONDS = 300;
// D1 读面故障（或绑定缺失）时的降级徽章：短缓存，恢复后 1 分钟内刷回真实读数。
const PLAYER_BADGE_UNAVAILABLE_CACHE_SECONDS = 60;
// D1 读面异常时按 R2 不可变账本兜底重建统计（只读列举，不写账本）。
const PLAYER_FALLBACK_ACTIVE_MAX_PAGES = 3; // active/<day>/ 最多 3 页（3000 活跃）；超出标记 truncated
// 漏斗 D1 写失败时的 R2 暂存前缀；Cron 在非 UTC0 的整点回放并删除。
const FUNNEL_PENDING_PREFIX = "funnel-pending/";
const FUNNEL_REPLAY_MAX_PER_RUN = 4;

// 站点统计面（2026-12-03 波）：给 eratw-pocket 介绍页用的公开计数。
// 写入只从浏览器来：POST /site/hit，body 只认 {"kind":"view|download","id":"<32 位小写十六进制>"}。
// id 由页面 localStorage 生成（crypto.randomUUID 去横线），与账号 / 设备号 / 存档无关；
// 服务端只把它当去重键。读取 GET /site/stats 公开、只回聚合值，一个 id 都不出网。
// 全部存 R2 的 site/ 前缀，KV 一次都不碰；与 player/ active/ 同桶不同前缀，更新面拒收。
const SITE_PREFIX = "site/";
const SITE_VISITOR_PREFIX = "site/visitor/";
const SITE_VIEW_PREFIX = "site/view/";
const SITE_DOWNLOAD_PREFIX = "site/download/";
const SITE_ROLLUP_KEY = "site/rollup.json";
const SITE_PEAK_KEY = "site/peak-dau.json";
// 站点统计最近一次 D1 健康读数（只由 D1 正常构建时覆盖），供 D1 不可读时保留历史日新增基线。
const SITE_LAST_GOOD_KEY = `${SITE_PREFIX}last-good-stats.json`;
const SITE_ID_RE = /^[0-9a-f]{32}$/;
// 浏览器侧只白名单自家页面（traesite.cn 任意子域）与本机开发；顶掉直接 curl 的垃圾写入。
const SITE_ORIGIN_RE = /^https?:\/\/([a-z0-9-]+\.)*traesite\.cn(:\d+)?$/i;
const SITE_LOCAL_ORIGIN_RE = /^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/i;
// 近 14 天曲线；站点计数与玩家活跃都用同一窗口，图上一眼能对齐。
const SITE_HISTORY_DAYS = 14;
// /site/stats 的浏览器 / 边缘缓存秒数：D1 读面是 O(1)（每次约 60 行读到），300 秒足够省掉
// 无谓请求，又比旧 R2 列举时代（1800 秒）更实时。
const SITE_STATS_CACHE_SECONDS = 300;
// 统计对账（Cron `17 * * * *`）：读面只信 D1，D1 必须能自动追上 R2 账本。
// 预算按 Worker 免费档单次调用 50 发子请求留余量：正常态只花几次 list + 1 行 D1 读；
// 只有计数不一致才拉 ids 做差集、读 player/<id> 的 body 取真实首登日并补 batch。
// 单轮最坏预算（UTC0 跳站点/漏斗回放）：active≤2 页×2 日 + D1 4 + batch 2 = 10，
// player≤10 页 + D1 3 + batch 1 = 14，共享补洞 get ≤20，合计 44；
// 非 UTC0：active 10 + 站点两组各 4 = 8 + 漏斗回放 4 条（list1+get4+batch1+delete4=10）+ 共享 get 20 = 48。
const RECONCILE_ACTIVE_MAX_PAGES = 2; // 单日活跃超过 2000 键本轮跳过（2026-12 峰值 514）
const RECONCILE_PLAYER_MAX_PAGES = 10; // player/ 超过 10000 个对象本轮跳过
const RECONCILE_MAX_REPAIRS_PER_RUN = 20; // 单轮最多补 20 条需要 R2 get 的行（共享预算，余下下一轮继续）
const RECONCILE_ACTIVE_MAX_REPAIRS_PER_RUN = 400; // 活跃行补洞不再逐条 get（只补 site_active/已有玩家）；单轮最多 400 条
const RECONCILE_D1_BATCH_SIZE = 100; // D1 batch 分块，避免单次 batch 过大
const RECONCILE_SITE_MAX_PAGES = 1; // site/visitor/ 或 site/download/ 超过 1000 键本轮跳过
const PLAYER_RECONCILE_PENDING_KEY = "meta/reconcile-players-pending";

const RAW_PREFIX = "eratw/";
const INDEX_PREFIX = "idx/";
const OCC_PREFIX = "occ/";
const LABEL_PREFIX = "lbl/";
// 计数真相只需要「这条上报存在」，值留 1 字节：聚合维度全在键名里，/stats 不读任何 occ 值。
const OCC_VALUE = "1";
// occ 翻页上限：20 页 × 每页 1000 键 = 2 万条上报以内不漏；超出如实标 listing_truncated。
const MAX_LIST_PAGES = 20;
/**
 * /stats 里「批量取不到就逐键补」的额度上限。
 * 算术：list 最多 20 发 + 批量 1 发 + 补取 12 发 = 33，留在免费档每请求 50 个子请求之内
 * （`LABEL_SINGLE_GET_BUDGET` 再大就可能把整发请求顶到子请求上限，判读面直接报错）。
 * 补取按份数从多到少走，所以这 12 发覆盖的一定是最该看的那几簇。
 */
const LABEL_SINGLE_GET_BUDGET = 12;
// /stats 最多列多少个签名簇（全量 617 份时实测 31 簇，200 有余量），超出如实标截断。
const STATS_SIGNATURE_TOP = 200;
// 机型码 / 签名码位数：够对账、不淹没键名（KV 单键上限 512 字节）。
const CODE_CHARS = 8;
// 版本位在键名里的最长字符数；净化后不含 `-`，所以按位切不会串位。
const VERSION_SLUG_MAX = 24;
// 回填一发请求处理的正文键上限（KV list 单页最大 1000）。
const REINDEX_MAX_BATCH = 1000;

const TIME_LINE_PREFIX = "报告时间：";
const MESSAGE_LINE_PREFIX = "信息：";
const SCRIPT_LINE_PREFIX = "脚本位置：";
const DEGRADED_MARK = "最小退化报告";
// 无签名的占位码必须不含 `-`（occ 尾段用它做分隔符），也不能是 8 位十六进制（会撞真签名码）。
const NO_SIGNATURE_CODE = "nosig";
const NO_VERSION_SLUG = "q";
const NO_DEVICE_CODE = "00000000";
const TRAIL_LINE_RE = /^t=\d+ms/;

function json(obj, status) {
  return new Response(JSON.stringify(obj, null, 2), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

function readToken(request, url) {
  return request.headers.get("X-Eratw-Token") || url.searchParams.get("token") || "";
}

// 事件自带的 at（epoch 毫秒）换算 UTC 日 YYYY-MM-DD；非法或离谱时间戳返回 null（整条拒）。
function utcDay(at) {
  if (typeof at !== "number" || !Number.isFinite(at) || at <= 0) return null;
  const d = new Date(at);
  if (Number.isNaN(d.getTime())) return null;
  return d.toISOString().slice(0, 10);
}

// 只有带 update-funnel kind 且 events 是数组的 JSON 才是漏斗批；其余（含纯文本错误
// 报告）返回 null，交回既有上报路径。首字符短路，免得对每份报告都跑一次 JSON.parse。
function parseFunnel(body) {
  if (!body.trimStart().startsWith("{")) return null;
  try {
    const parsed = JSON.parse(body);
    if (parsed && parsed.kind === FUNNEL_KIND && Array.isArray(parsed.events)) {
      return parsed.events;
    }
  } catch (_) {
    return null;
  }
  return null;
}

// 按「UTC 日 + 事件名」把本批聚成 D1 增量行，再一次性 batch UPSERT。
// assets_applied（第 7 拍）维校验不过整条拒；成功档按 kind 分桶成
// `assets_applied/<kind>`，失败档缺 kind 落 `assets_applied`（/funnel-stats 的 name 原样透出）。
// 失败不抛给 /report：遥测是 best-effort，D1 抖动不该把错误报告与玩家登记拖成 500 重试风暴；
// 只记一行不含事件明细的错误日志，返回 counted=0。
async function spoolFunnelPending(bucket, buckets) {
  if (!bucket) return false;
  const uuid = typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
    ? crypto.randomUUID()
    : Math.random().toString(36).slice(2);
  const key = `${FUNNEL_PENDING_PREFIX}${Date.now()}-${uuid}.json`;
  try {
    await bucket.put(key, JSON.stringify({ v: 1, buckets }));
    console.warn(`[funnel] D1 不可写，批次已暂存 R2 ${key}，等待 Cron 回放`);
    return true;
  } catch (spoolErr) {
    console.error(`[funnel] R2 暂存失败：${spoolErr && spoolErr.message ? spoolErr.message : "unknown"}`);
    return false;
  }
}

async function aggregateFunnel(db, events, bucket) {
  const buckets = new Map();
  for (const ev of events) {
    if (!ev || typeof ev !== "object") continue;
    if (!FUNNEL_EVENT_NAMES.includes(ev.event)) continue;
    const day = utcDay(ev.at);
    if (!day) continue;
    let name = ev.event;
    if (ev.event === "assets_applied") {
      if (!funnelAssetsAppliedOk(ev)) continue;
      if (typeof ev.kind === "string" && FUNNEL_ASSETS_KINDS.has(ev.kind)) {
        name = `assets_applied/${ev.kind}`;
      }
    }
    const key = `${day}\u001f${name}`;
    const prev = buckets.get(key);
    if (prev) prev.add += 1;
    else buckets.set(key, { day, name, add: 1 });
  }
  if (buckets.size === 0) return 0;
  if (!db) {
    console.error("[funnel] TELEMETRY_DB 未绑定，批次转存 R2 暂存");
    await spoolFunnelPending(bucket, [...buckets.values()]);
    return 0;
  }
  try {
    const stmts = [...buckets.values()].map((b) =>
      db.prepare(FUNNEL_UPSERT_SQL).bind(b.day, b.name, b.add),
    );
    await db.batch(stmts);
  } catch (err) {
    console.error(`[funnel] D1 写入失败：${err && err.message ? err.message : "unknown"}`);
    await spoolFunnelPending(bucket, [...buckets.values()]);
    return 0;
  }
  let counted = 0;
  for (const b of buckets.values()) counted += b.add;
  return counted;
}

/**
 * Cron 回放 D1 不可写期间暂存在 funnel-pending/ 的漏斗批次。
 * 单轮最多取 FUNNEL_REPLAY_MAX_PER_RUN 个对象，所有 UPSERT 合成一次 batch；
 * batch 成功后才删除对应对象（失败保留，下轮重试）。损坏对象记日志后删除，避免堵住队头。
 */
async function replayFunnelPending(env) {
  if (!env.TELEMETRY || !env.TELEMETRY_DB) return 0;
  const bucket = env.TELEMETRY;
  const db = env.TELEMETRY_DB;
  const listed = await listObjectKeys(bucket, FUNNEL_PENDING_PREFIX, 1);
  if (listed.keys.length === 0) return 0;
  const keys = listed.keys.slice(0, FUNNEL_REPLAY_MAX_PER_RUN);
  const stmts = [];
  const consumed = [];
  let replayed = 0;
  for (const key of keys) {
    const text = await r2Text(await bucket.get(key));
    let parsed = null;
    try {
      parsed = text ? JSON.parse(text) : null;
    } catch (_) {
      parsed = null;
    }
    if (!parsed || parsed.v !== 1 || !Array.isArray(parsed.buckets)) {
      console.warn(`[funnel] 暂存对象损坏，删除：${key}`);
      await bucket.delete(key).catch(() => {});
      continue;
    }
    let valid = false;
    let addSum = 0;
    for (const b of parsed.buckets) {
      if (!b || !DAY_RE.test(b.day || "") || typeof b.name !== "string" || !Number.isInteger(b.add) || b.add <= 0) {
        continue;
      }
      const nameOk = FUNNEL_EVENT_NAMES.includes(b.name) ||
        (b.name.startsWith("assets_applied/") && FUNNEL_ASSETS_KINDS.has(b.name.slice("assets_applied/".length)));
      if (!nameOk) continue;
      stmts.push(db.prepare(FUNNEL_UPSERT_SQL).bind(b.day, b.name, b.add));
      addSum += b.add;
      valid = true;
    }
    if (!valid) {
      console.warn(`[funnel] 暂存对象无合法事件，删除：${key}`);
      await bucket.delete(key).catch(() => {});
      continue;
    }
    consumed.push(key);
    replayed += addSum;
  }
  if (stmts.length === 0) return 0;
  await runBatched(db, stmts);
  for (const key of consumed) {
    await bucket.delete(key).catch((err) => {
      console.error(`[funnel] 暂存对象删除失败（下轮会重放，UPSERT 幂等但可能重复累加）：${key} ${err && err.message ? err.message : ""}`);
    });
  }
  console.log(`[funnel] 回放暂存批次 ${consumed.length} 个，事件 ${replayed} 条`);
  return replayed;
}

// 只带 player-presence kind 的 JSON 才是匿名登记；其余（错误报告、漏斗批、坏 JSON）
// 交回既有上报路径。返回 null = 不是本通道；{id:null} = 是本通道但 id 不合法。
// id 格式卡死 64 位小写十六进制：别让自由文本顺着键名灌进 R2。
function parsePresence(body) {
  if (!body.trimStart().startsWith("{")) return null;
  try {
    const parsed = JSON.parse(body);
    if (!parsed || parsed.kind !== PRESENCE_KIND) return null;
    return {
      id: typeof parsed.id === "string" && PLAYER_ID_RE.test(parsed.id) ? parsed.id : null,
    };
  } catch (_) {
    return null;
  }
}

/**
 * 登记一次匿名心跳：R2 是**不可变账本**（player/<id> 的 body = 真实首登日，
 * active/<UTC 日>/<id> = 当日活跃），D1 是**物化视图**（site_players / site_active，
 * 触发器原子累加 site_daily 与 site_totals）。
 *
 * 写序固定为「R2 先、D1 后」：R2 写成功而 D1 失败时同请求重试一次，仍失败就抛给路由回 503 ——
 * 客户端只在 2xx 时记 player_stats_last_at，下次冷启/回前台会重发；每小时 Cron 再用账本把
 * 漏掉的 D1 行补回。玩家已存在时读 player/<id> 的 body 当 first_day：跨日重试也不会把老玩家
 * 记成今天新增。全程零 KV 调用：判新用 head、写入用 put，都在 R2 免费额度里。
 */
async function registerPresence(bucket, id, db) {
  const day = new Date().toISOString().slice(0, 10);
  const playerKey = `${PLAYER_PREFIX}${id}`;
  const isNew = (await bucket.head(playerKey)) === null;
  let firstDay = day;
  if (isNew) {
    await bucket.put(playerKey, day);
  } else {
    firstDay = await readFirstDayFromLedger(bucket, id, day, db);
  }
  await bucket.put(`${ACTIVE_PREFIX}${day}/${id}`, "1");
  // D1 精确计数器（2026-12-18）：INSERT OR IGNORE + 触发器累加 site_daily / site_totals。
  // batch 是事务、OR IGNORE 幂等，重试安全；第二次仍失败则异常向上抛，presence 分支回 503。
  const stmts = () => [
    db.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)").bind(id, firstDay),
    db.prepare("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)").bind(day, id),
  ];
  try {
    await db.batch(stmts());
  } catch (err) {
    console.error(`[site] D1 presence 计数失败，重试一次：${err && err.message ? err.message : "unknown"}`);
    await db.batch(stmts());
  }
  return { day, isNew };
}

/**
 * 账本里 player/<id> 的 body 就是首次见到的 UTC 日。对象读失败（R2 抖动）时异常向上抛：
 * presence 据此回 503 让客户端重发、对账留到下一轮，不能拿兜底日冒充真实首登日把老玩家
 * 记成今天新增。
 *
 * body 缺失/损坏（对象存在但内容不是 YYYY-MM-DD，理论上不会发生）时的兜底优先级：
 * ① D1 site_players 已有的 first_day（正常路径已入库，最接近真相）；
 * ② R2 对象的 uploaded 时间（首次 put 的日期，跨日重试时仍是首登日）；
 * ③ 调用方给的 fallbackDay（只作最后兜底并告警）。
 * R2 Class B 读，只在老玩家心跳 / 对账补洞时发生。
 */
async function readFirstDayFromLedger(bucket, id, fallbackDay, db) {
  const obj = await bucket.get(`${PLAYER_PREFIX}${id}`);
  if (!obj) return fallbackDay;
  const text = await r2Text(obj);
  const trimmed = text ? text.trim() : "";
  if (/^\d{4}-\d{2}-\d{2}$/.test(trimmed)) return trimmed;
  console.warn("[site] player/ 账本 body 不是 YYYY-MM-DD，走兜底链");
  if (db) {
    try {
      const row = await db.prepare("SELECT first_day FROM site_players WHERE id = ?").bind(id).first();
      if (row && typeof row.first_day === "string" && /^\d{4}-\d{2}-\d{2}$/.test(row.first_day)) {
        return row.first_day;
      }
    } catch (err) {
      console.error(`[site] 账本兜底读 D1 first_day 失败：${err && err.message ? err.message : "unknown"}`);
    }
  }
  if (obj.uploaded instanceof Date && !Number.isNaN(obj.uploaded.getTime())) {
    return obj.uploaded.toISOString().slice(0, 10);
  }
  console.warn("[site] 账本损坏且无 D1/uploaded 兜底，回退调用方兜底日");
  return fallbackDay;
}

/** D1 计数值的防御性解析：null/空串/非有限数一律视为无效（返回 null），不冒充 0。 */
function finiteCountOrNull(value) {
  if (value === null || value === undefined || typeof value === "boolean") return null;
  if (typeof value === "string" && value.trim() === "") return null;
  const n = Number(value);
  return Number.isFinite(n) ? n : null;
}

/** 千分位纯 JS 实现，不吃 Intl（徽章里 12,345 比 12345 好读，且不引入区域差异）。 */
function withThousands(n) {
  return String(n).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
}

/**
 * 公开只读的玩家数出口。默认给 shields.io 的 endpoint 徽章用，只出**一个总数**；
 * /players/raw 或 ?format=raw 给部署者自己核对，多带一个今日活跃与生成时刻。
 * 读面只读 D1 计数器（site_totals / site_daily，O(1) 两行），不再列举 R2：
 * 迁移重置过的 uploaded、旧 meta 快照与 10k 截断整类问题都不在读路径上。
 * D1 读失败或绑定缺失：徽章回短缓存 unknown（shields.io 不会把错误页渲染成坏图），
 * raw 如实 503，不拿 0 冒充真实读数。
 * 免令牌是有意的：徽章要能被 shields.io 与 GitHub 的图片代理匿名拉取，而回包里
 * 没有任何单个 id、没有报告正文、没有设备信息，等于把「一个数」公开而已。
 */
async function handlePlayers(request, env, url) {
  const corsHeaders = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
    "Access-Control-Max-Age": "86400",
  };
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders });
  }
  if (request.method !== "GET" && request.method !== "HEAD") {
    return json({ error: "只支持 GET" }, 405);
  }
  const day = new Date().toISOString().slice(0, 10);
  const wantsRaw = url.pathname === "/players/raw" || url.searchParams.get("format") === "raw";
  const metric = url.searchParams.get("metric") === "active" ? "active" : "players";
  const unavailableBadge = () => {
    const unavailable = {
      schemaVersion: 1,
      label: metric === "active" ? "active today" : "players",
      message: "unknown",
      color: "lightgrey",
      cacheSeconds: PLAYER_BADGE_UNAVAILABLE_CACHE_SECONDS,
    };
    return new Response(request.method === "HEAD" ? null : JSON.stringify(unavailable, null, 2), {
      status: 200,
      headers: {
        "content-type": "application/json; charset=utf-8",
        "cache-control": `public, max-age=${PLAYER_BADGE_UNAVAILABLE_CACHE_SECONDS}`,
        ...corsHeaders,
      },
    });
  };
  if (!env.TELEMETRY_DB) {
    console.error("[site] TELEMETRY_DB 未绑定，玩家数读面降级");
    if (wantsRaw) return json({ error: "TELEMETRY_DB D1 未绑定，玩家数未取到" }, 503);
    return unavailableBadge();
  }
  let totalRow = null;
  let dayRow = null;
  let d1ReadFailed = false;
  try {
    totalRow = await env.TELEMETRY_DB.prepare(
      "SELECT value FROM site_totals WHERE key = 'players'",
    ).first();
    dayRow = await env.TELEMETRY_DB.prepare(
      "SELECT dau FROM site_daily WHERE day = ?",
    ).bind(day).first();
  } catch (err) {
    // D1 暂时不可读：优先按 R2 不可变账本兜底；兜底也失败才降级 unknown / 503。
    console.error(`[site] D1 玩家计数读取失败：${err && err.message ? err.message : "unknown"}`);
    d1ReadFailed = true;
    totalRow = null;
  }
  const totalValid = totalRow && finiteCountOrNull(totalRow.value) !== null;
  if (!totalValid || d1ReadFailed) {
    if (d1ReadFailed && env.TELEMETRY) {
      try {
        const fallback = await readPlayerCountsFromLedger(env.TELEMETRY, day, {
          players: wantsRaw || metric === "players",
          active: wantsRaw || metric === "active",
        });
        let body;
        if (wantsRaw) {
          const truncated = fallback.players.truncated || fallback.active.truncated;
          body = {
            players: fallback.players.count,
            active_today: fallback.active.count,
            day,
            truncated,
            generated_at: new Date().toISOString(),
          };
        } else {
          const picked = metric === "active" ? fallback.active : fallback.players;
          const message = `${picked.truncated ? "≥" : ""}${withThousands(picked.count)}`;
          body = {
            schemaVersion: 1,
            label: metric === "active" ? "active today" : "players",
            message,
            color: metric === "active" ? "blue" : "brightgreen",
            cacheSeconds: PLAYER_BADGE_UNAVAILABLE_CACHE_SECONDS,
          };
        }
        return new Response(request.method === "HEAD" ? null : JSON.stringify(body, null, 2), {
          status: 200,
          headers: {
            "content-type": "application/json; charset=utf-8",
            "cache-control": `public, max-age=${PLAYER_BADGE_UNAVAILABLE_CACHE_SECONDS}`,
            ...corsHeaders,
          },
        });
      } catch (fallbackErr) {
        console.error(`[site] R2 账本兜底计数失败：${fallbackErr && fallbackErr.message ? fallbackErr.message : "unknown"}`);
      }
    }
    if (wantsRaw) return json({ error: "D1 玩家计数暂时不可用，玩家数未取到" }, 503);
    return unavailableBadge();
  }
  const players = { count: finiteCountOrNull(totalRow.value), truncated: false };
  const activeCount = finiteCountOrNull(dayRow && dayRow.dau);
  const active = { count: activeCount === null ? 0 : activeCount, truncated: false };
  const body = wantsRaw
    ? {
      players: players.count,
      active_today: active.count,
      day,
      truncated: false,
      generated_at: new Date().toISOString(),
    }
    : metric === "active"
      ? {
        schemaVersion: 1,
        label: "active today",
        message: withThousands(active.count),
        color: "blue",
        cacheSeconds: PLAYER_BADGE_CACHE_SECONDS,
      }
      : {
        schemaVersion: 1,
        label: "players",
        message: withThousands(players.count),
        color: "brightgreen",
        cacheSeconds: PLAYER_BADGE_CACHE_SECONDS,
      };
  return new Response(request.method === "HEAD" ? null : JSON.stringify(body, null, 2), {
    status: 200,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": `public, max-age=${PLAYER_BADGE_CACHE_SECONDS}`,
      ...corsHeaders,
    },
  });
}

/* ==========================================================================
 * 站点统计面：POST /site/hit（写入）+ GET /site/stats（公开聚合）
 *
 * 口径（与玩家数的隐私三条同源）：
 * - 浏览器 id 只做去重键，32 位小写十六进制，与账号 / 设备号 / 存档无关；
 * - 浏览按「人 × UTC 日」去重（view/<日>/<id>）；下载按「人」去重（download/<id>）；
 * - 累计访客 / 下载人数读 D1 site_visitors / site_downloaders（R2 site/ 前缀与键照写，
 *   作为可重放账本）；日曲线来自 R2 rollup 的读改写计数，并发两笔可能丢一次增量，趋势够用；
 * - 玩家面是 D1 单一读面（site_players / site_active / site_daily / site_totals，见 buildSiteStats）；
 *   R2 player/ 与 active/ 只是不可变账本，读面一个字节都不读（rollup/峰值除外）。
 * - 一次 /site/stats 的 R2 子请求只剩 rollup / 峰值两次 get（+ 峰值变化时一次 put），
 *   边缘缓存 300 秒。
 * ========================================================================== */

function siteCorsHeaders() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, HEAD, OPTIONS",
    "Access-Control-Allow-Headers": "content-type",
    "Access-Control-Max-Age": "86400",
  };
}

function siteJson(obj, status) {
  return new Response(JSON.stringify(obj, null, 2), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      ...siteCorsHeaders(),
    },
  });
}

function siteOriginAllowed(request) {
  const origin = request.headers.get("Origin") || "";
  return SITE_ORIGIN_RE.test(origin) || SITE_LOCAL_ORIGIN_RE.test(origin);
}

/** R2 get 的正文：真 workerd 是 R2ObjectBody.text()，测试桩给的是纯字符串 body。 */
async function r2Text(obj) {
  if (!obj) return null;
  if (typeof obj.text === "function") return await obj.text();
  return typeof obj.body === "string" ? obj.body : null;
}

/** 按前缀列举 R2 对象键（分页上限 maxPages，超出返回 truncated）。供对账读账本用；读面不调用。 */
async function listObjectKeys(bucket, prefix, maxPages) {
  const keys = [];
  const objects = [];
  let cursor;
  for (let page = 0; page < maxPages; page++) {
    const opts = { prefix, limit: PLAYER_R2_PAGE_SIZE };
    if (cursor) opts.cursor = cursor;
    const list = await bucket.list(opts);
    for (const obj of (list && list.objects) || []) {
      keys.push(obj.key);
      objects.push({ key: obj.key, uploaded: obj.uploaded });
    }
    if (!list || !list.truncated) return { keys, objects, truncated: false };
    cursor = list.cursor;
    if (!cursor) return { keys, objects, truncated: true };
  }
  return { keys, objects, truncated: true };
}

/** 提取 R2 对象 uploaded 的 UTC 日；缺失/非法返回 null（不拿今天冒充）。 */
function utcDayOfUploaded(value) {
  if (value === undefined || value === null) return null;
  const d = value instanceof Date ? value : new Date(value);
  if (Number.isNaN(d.getTime())) return null;
  return d.toISOString().slice(0, 10);
}

/**
 * D1 读面异常时的玩家计数兜底：按 R2 不可变账本（player/ 与 active/<day>/）列举计数。
 * 只读不写，不触碰 KV；超过页上限如实标记 truncated，绝不拿截断值冒充精确数。
 */
async function readPlayerCountsFromLedger(bucket, day, need) {
  const out = {};
  if (need.players) {
    const listed = await listObjectKeys(bucket, PLAYER_PREFIX, RECONCILE_PLAYER_MAX_PAGES);
    let count = 0;
    for (const key of listed.keys) {
      if (PLAYER_ID_RE.test(key.slice(PLAYER_PREFIX.length))) count += 1;
    }
    out.players = { count, truncated: listed.truncated };
  }
  if (need.active) {
    const prefix = `${ACTIVE_PREFIX}${day}/`;
    const listed = await listObjectKeys(bucket, prefix, PLAYER_FALLBACK_ACTIVE_MAX_PAGES);
    let count = 0;
    for (const key of listed.keys) {
      if (PLAYER_ID_RE.test(key.slice(prefix.length))) count += 1;
    }
    out.active = { count, truncated: listed.truncated };
  }
  return out;
}

/** 最近 n 个 UTC 日，升序；图表的横轴以它为准，缺数据的那天保留 0 / null。 */
function lastUtcDays(today, n) {
  const end = new Date(`${today}T00:00:00Z`);
  const days = [];
  for (let i = n - 1; i >= 0; i--) {
    const d = new Date(end);
    d.setUTCDate(d.getUTCDate() - i);
    days.push(d.toISOString().slice(0, 10));
  }
  return days;
}

/**
 * site/rollup.json：{ v:1, days: { "YYYY-MM-DD": { views, downloads } } }。
 * 读改写只发生在「首次进入」的写入上（同一 id 同日只写一次），量级很小；
 * 并发丢一次增量只影响趋势，不影响去重键本身。
 * 只留最近 45 天，键数有界。
 */
async function readSiteRollup(bucket) {
  const text = await r2Text(await bucket.get(SITE_ROLLUP_KEY));
  if (text) {
    try {
      const parsed = JSON.parse(text);
      if (parsed && typeof parsed === "object" && parsed.days && typeof parsed.days === "object") {
        return { v: 1, days: parsed.days, updated_at: parsed.updated_at };
      }
    } catch (_) {
      // 坏 JSON 当空账重来：统计可以归零，页面不许 500。
    }
  }
  return { v: 1, days: {} };
}

async function bumpSiteRollup(bucket, day, field) {
  const rollup = await readSiteRollup(bucket);
  const entry = rollup.days[day] || { views: 0, downloads: 0 };
  entry[field] = (Number(entry[field]) || 0) + 1;
  rollup.days[day] = entry;
  rollup.updated_at = new Date().toISOString();
  const keep = lastUtcDays(day, 45);
  for (const key of Object.keys(rollup.days)) {
    if (!keep.includes(key)) delete rollup.days[key];
  }
  await bucket.put(SITE_ROLLUP_KEY, JSON.stringify(rollup));
}

async function readSitePeak(bucket) {
  const text = await r2Text(await bucket.get(SITE_PEAK_KEY));
  if (!text) return null;
  try {
    const parsed = JSON.parse(text);
    if (parsed && Number.isFinite(parsed.count) && typeof parsed.day === "string") {
      return { count: parsed.count, day: parsed.day };
    }
  } catch (_) {
    // 坏峰值文件当没有：下一次统计会按现有活跃重新写。
  }
  return null;
}

/**
 * 写入一次站点事件。返回 204 即可：
 * - view：visitor 键（终身首次）+ view/<日>/<id>（当日去重）+ rollup 当日 +1；
 * - download：download/<id>（终身首次）+ rollup 当日 +1。
 * 全部 head/put 都是 R2 额度，KV 一次不碰。
 */
async function handleSiteHit(request, env) {
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: siteCorsHeaders() });
  }
  if (request.method !== "POST") return siteJson({ error: "只支持 POST" }, 405);
  if (!env.TELEMETRY) return siteJson({ error: "TELEMETRY R2 未绑定：检查 wrangler.toml" }, 503);
  if (!siteOriginAllowed(request)) return siteJson({ error: "来源不在白名单" }, 403);
  const body = await request.text();
  if (!body || body.length > 1024) return siteJson({ error: "body 非法" }, 400);
  let parsed;
  try {
    parsed = JSON.parse(body);
  } catch (_) {
    return siteJson({ error: "body 必须是 JSON" }, 400);
  }
  const kind = parsed && parsed.kind;
  const id = parsed && parsed.id;
  if ((kind !== "view" && kind !== "download") || typeof id !== "string" || !SITE_ID_RE.test(id)) {
    return siteJson({ error: "kind 或 id 非法" }, 400);
  }
  const day = new Date().toISOString().slice(0, 10);
  try {
    if (kind === "view") {
      if ((await env.TELEMETRY.head(SITE_VISITOR_PREFIX + id)) === null) {
        await env.TELEMETRY.put(SITE_VISITOR_PREFIX + id, day);
      }
      const viewKey = `${SITE_VIEW_PREFIX}${day}/${id}`;
      if ((await env.TELEMETRY.head(viewKey)) === null) {
        await env.TELEMETRY.put(viewKey, "1");
        await bumpSiteRollup(env.TELEMETRY, day, "views");
      }
      await bumpSiteCounterD1(env.TELEMETRY_DB, "site_visitors", id, day);
    } else {
      const downloadKey = SITE_DOWNLOAD_PREFIX + id;
      if ((await env.TELEMETRY.head(downloadKey)) === null) {
        await env.TELEMETRY.put(downloadKey, day);
        await bumpSiteRollup(env.TELEMETRY, day, "downloads");
      }
      await bumpSiteCounterD1(env.TELEMETRY_DB, "site_downloaders", id, day);
    }
    return new Response(null, { status: 204, headers: siteCorsHeaders() });
  } catch (err) {
    // 写失败不让页面报错：计数可以丢，访问体验不许坏。
    return siteJson({ error: "R2 写入暂时不可用" }, 503);
  }
}

/** 访客 / 下载人去重计数落 D1；best-effort：失败只记日志，不拖垮页面访问（/site/hit 照样回 204）。 */
async function bumpSiteCounterD1(db, table, id, day) {
  if (!db) return;
  try {
    await db.prepare(`INSERT OR IGNORE INTO ${table} (id, first_day) VALUES (?, ?)`).bind(id, day).run();
  } catch (err) {
    console.error(`[site] D1 ${table} 计数失败：${err && err.message ? err.message : "unknown"}`);
  }
}

/**
 * 站点统计的唯一读面（D1 单一读面 + R2 仅作不可变账本与 rollup/峰值）：
 * 玩家总数 / 日新增 / 日活 / 新增日活 / 访客 / 下载全部来自 site_players、site_active、
 * site_daily、site_totals 与触发器，O(1) 聚合；不再列 R2 player/active 前缀，也就没有
 * uploaded 被迁移重置、10k 截断与 50 子请求挤压这些问题。
 * - new_active 与 new_players 同源同批写入（登记时 site_players 与 site_active 同时插入），
 *   恒等，直接复用 new_players，不再做原先 ~12k 行的 JOIN；
 * - retained_from = 最早有日活（dau > 0）的 UTC 日；早于它的日子 dau / new_active 回 null
 *   （2026-12-05 之前没有日活账本，不能让 11 月那些 0 冒充真实读数）。
 * R2 只读 site/rollup.json（今日浏览/下载）与 site/peak-dau.json（历史峰值，不随 active/ 过期而丢）。
 */
async function buildSiteStats(bucket, db) {
  const today = new Date().toISOString().slice(0, 10);
  const days = lastUtcDays(today, SITE_HISTORY_DAYS);
  const firstDay = days[0];

  let totalsRows;
  let dailyRows;
  let retainedRow;
  try {
    totalsRows = (await db.prepare(
      "SELECT key, value FROM site_totals WHERE key IN ('players', 'visitors', 'downloaders')",
    ).all()).results || [];
    dailyRows = (await db.prepare(
      "SELECT day, new_players, dau FROM site_daily WHERE day >= ? AND day <= ? ORDER BY day ASC",
    ).bind(firstDay, today).all()).results || [];
    retainedRow = await db.prepare(
      "SELECT MIN(day) AS d FROM site_daily WHERE dau > 0",
    ).first();
  } catch (err) {
    const wrapped = new Error(`D1 统计读取失败：${err && err.message ? err.message : "unknown"}`);
    wrapped.d1ReadFailed = true;
    throw wrapped;
  }
  // 三个键由 0003 迁移 seed 且触发器只增；查表拿不到说明 D1 数据损坏，宁可 503 也不拿 0 冒充。
  const totals = { players: null, visitors: null, downloaders: null };
  for (const row of totalsRows) {
    if (row.key in totals) totals[row.key] = finiteCountOrNull(row.value);
  }
  for (const key of Object.keys(totals)) {
    if (totals[key] === null) throw new Error(`site_totals 缺少或损坏 key=${key}`);
  }
  const byDay = new Map(dailyRows.map((r) => [r.day, r]));
  const retainedFrom = retainedRow && retainedRow.d ? retainedRow.d : null;

  const playerDays = days.map((day) => {
    const row = byDay.get(day);
    const inRetention = retainedFrom !== null && day >= retainedFrom;
    const newPlayers = row ? Number(row.new_players) || 0 : 0;
    return {
      day,
      new_players: newPlayers,
      // 保留期之前没有日活账本 ⇒ null；保留期之内缺行是真实的 0 活跃，不能回成 null。
      dau: inRetention ? ((row && Number(row.dau)) || 0) : null,
      new_active: inRetention ? newPlayers : null,
    };
  });

  const rollup = await readSiteRollup(bucket);
  const siteDays = days.map((day) => {
    const entry = rollup.days[day] || {};
    return {
      day,
      views: Number(entry.views) || 0,
      downloads: Number(entry.downloads) || 0,
    };
  });

  let peak = await readSitePeak(bucket);
  let peakDirty = false;
  for (const entry of playerDays) {
    // dau === null 表示当天没有可信账本（早于 retained_from）；不参与峰值比较，峰值保留。
    if (entry.dau === null) continue;
    if (!peak || entry.dau > peak.count) {
      peak = { count: entry.dau, day: entry.day };
      peakDirty = true;
    }
  }
  if (peakDirty && peak) {
    // best-effort：峰值持久化失败只影响历史峰值，接口照样回当前读数。
    await bucket.put(SITE_PEAK_KEY, JSON.stringify(peak)).catch(() => {});
  }

  const todayEntry = playerDays[playerDays.length - 1];
  const rollupDays = Object.keys(rollup.days).sort();
  return {
    v: 1,
    generated_at: new Date().toISOString(),
    day: today,
    site: {
      visitors: totals.visitors,
      downloaders: totals.downloaders,
      today_views: Number(rollup.days[today] && rollup.days[today].views) || 0,
      today_downloads: Number(rollup.days[today] && rollup.days[today].downloads) || 0,
      since: rollupDays[0] || today,
      days: siteDays,
      truncated: false,
    },
    players: {
      total: totals.players,
      today_new: todayEntry.new_players,
      today_active: todayEntry.dau === null ? 0 : todayEntry.dau,
      today_new_active: todayEntry.new_active === null ? 0 : todayEntry.new_active,
      peak_dau: peak ? peak.count : null,
      peak_day: peak ? peak.day : null,
      retained_from: retainedFrom,
      days: playerDays,
      // D1 计数器没有列举上限，两个截断旗标恒为 false；保留字段形状兼容下游消费者。
      truncated: false,
      active_truncated: false,
    },
  };
}

const DAY_RE = /^\d{4}-\d{2}-\d{2}$/;

/** 读取最近一次 D1 健康统计快照；缺失或结构损坏按不可用处理（不拿 0 冒充历史）。 */
async function readLastGoodSiteStats(bucket) {
  const text = await r2Text(await bucket.get(SITE_LAST_GOOD_KEY));
  if (!text) return null;
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch (_) {
    return null;
  }
  if (!parsed || typeof parsed !== "object" || parsed.v !== 1) return null;
  const players = parsed.players;
  const site = parsed.site;
  if (!players || typeof players !== "object" || !Array.isArray(players.days)) return null;
  if (!site || typeof site !== "object") return null;
  if (typeof players.total !== "number" || !Number.isFinite(players.total)) return null;
  if (players.retained_from !== null && !DAY_RE.test(players.retained_from || "")) return null;
  return parsed;
}

/**
 * D1 读面不可读时的应急重建：R2 是唯一账本，不需要 D1 参与。
 * - players.total 来自 player/ 列举；今日新增按 player/ 对象 uploaded 的 UTC 日计数
 *   （player/ 只在首登时写一次；12-18 迁移前的老对象 uploaded 被重置成 12-18，
 *   因此早于基线日的历史 new_players 只信 SITE_LAST_GOOD_KEY 快照，不用 uploaded 反推）。
 * - 14 日 dau 逐日列举 active/<day>/；访客/下载人列举 site/visitor/、site/download/。
 * - 子请求上限：player ≤10 + active 14 + visitor/download 2 + rollup/快照 2 + 峰值写 ≤1 = 29。
 * - 任何列举被截断都如实置 truncated 旗标，不冒充精确读数；响应带 degraded:true。
 */
async function buildSiteStatsFromLedger(bucket, now = new Date()) {
  const today = now.toISOString().slice(0, 10);
  const days = lastUtcDays(today, SITE_HISTORY_DAYS);
  const snapshot = await readLastGoodSiteStats(bucket);
  if (!snapshot) throw new Error("缺少或损坏 site/last-good-stats.json，无法重建历史新增基线");
  const snapshotDay = DAY_RE.test(snapshot.day || "") ? snapshot.day : null;
  const snapDays = new Map();
  for (const entry of snapshot.players.days) {
    if (entry && DAY_RE.test(entry.day || "") && Number.isFinite(Number(entry.new_players))) {
      snapDays.set(entry.day, Math.max(0, Math.floor(Number(entry.new_players))));
    }
  }

  const playersListed = await listObjectKeys(bucket, PLAYER_PREFIX, RECONCILE_PLAYER_MAX_PAGES);
  const playerObjs = (playersListed.objects || []).filter((o) =>
    PLAYER_ID_RE.test(o.key.slice(PLAYER_PREFIX.length)));
  if (playerObjs.length === 0 && !playersListed.truncated && Number(snapshot.players.total) > 0) {
    throw new Error("R2 player/ 账本为空但 last-good 快照非空，拒绝用 0 冒充");
  }
  let uploadedNewByDay = null;
  if (playerObjs.length === 0) {
    uploadedNewByDay = new Map();
  } else {
    const counts = new Map();
    let ok = true;
    for (const obj of playerObjs) {
      const day = utcDayOfUploaded(obj.uploaded);
      if (!day) {
        ok = false;
        break;
      }
      counts.set(day, (counts.get(day) || 0) + 1);
    }
    if (ok) uploadedNewByDay = counts;
  }

  const activeByDay = new Map();
  let activeTruncated = false;
  for (const day of days) {
    const prefix = `${ACTIVE_PREFIX}${day}/`;
    const listed = await listObjectKeys(bucket, prefix, 1);
    if (listed.truncated) activeTruncated = true;
    let count = 0;
    for (const key of listed.keys) {
      if (PLAYER_ID_RE.test(key.slice(prefix.length))) count += 1;
    }
    activeByDay.set(day, count);
  }

  const visitorsListed = await listObjectKeys(bucket, SITE_VISITOR_PREFIX, 1);
  const downloadersListed = await listObjectKeys(bucket, SITE_DOWNLOAD_PREFIX, 1);
  const countSiteIds = (listed, prefix) => {
    let count = 0;
    for (const key of listed.keys) {
      if (SITE_ID_RE.test(key.slice(prefix.length))) count += 1;
    }
    return count;
  };
  const visitors = countSiteIds(visitorsListed, SITE_VISITOR_PREFIX);
  const downloaders = countSiteIds(downloadersListed, SITE_DOWNLOAD_PREFIX);
  const siteTruncated = visitorsListed.truncated || downloadersListed.truncated;

  const retainedFrom = snapshot.players.retained_from || null;
  const playerDays = days.map((day) => {
    const inRetention = retainedFrom !== null && day >= retainedFrom;
    let newPlayers;
    if (uploadedNewByDay && (day === today || (snapshotDay !== null && day > snapshotDay))) {
      newPlayers = uploadedNewByDay.get(day) || 0;
    } else if (snapDays.has(day)) {
      newPlayers = snapDays.get(day);
    } else if (uploadedNewByDay) {
      newPlayers = uploadedNewByDay.get(day) || 0;
    } else {
      newPlayers = 0;
    }
    const dau = inRetention ? (activeByDay.get(day) || 0) : null;
    return {
      day,
      new_players: newPlayers,
      dau,
      new_active: inRetention ? newPlayers : null,
    };
  });

  const rollup = await readSiteRollup(bucket);
  const siteDays = days.map((day) => {
    const entry = rollup.days[day] || {};
    return {
      day,
      views: Number(entry.views) || 0,
      downloads: Number(entry.downloads) || 0,
    };
  });

  let peak = null;
  const snapPeak = Number(snapshot.players.peak_dau);
  if (Number.isFinite(snapPeak) && DAY_RE.test(snapshot.players.peak_day || "")) {
    peak = { count: snapPeak, day: snapshot.players.peak_day };
  }
  let peakDirty = false;
  for (const entry of playerDays) {
    if (entry.dau === null) continue;
    if (!peak || entry.dau > peak.count) {
      peak = { count: entry.dau, day: entry.day };
      peakDirty = true;
    }
  }
  if (peakDirty && peak && !activeTruncated) {
    await bucket.put(SITE_PEAK_KEY, JSON.stringify(peak)).catch(() => {});
  }

  const todayEntry = playerDays[playerDays.length - 1];
  const rollupDays = Object.keys(rollup.days).sort();
  return {
    v: 1,
    generated_at: now.toISOString(),
    day: today,
    degraded: true,
    site: {
      visitors,
      downloaders,
      today_views: Number(rollup.days[today] && rollup.days[today].views) || 0,
      today_downloads: Number(rollup.days[today] && rollup.days[today].downloads) || 0,
      since: rollupDays[0] || (DAY_RE.test(snapshot.site.since || "") ? snapshot.site.since : today),
      days: siteDays,
      truncated: siteTruncated,
    },
    players: {
      total: playerObjs.length,
      today_new: todayEntry.new_players,
      today_active: todayEntry.dau === null ? 0 : todayEntry.dau,
      today_new_active: todayEntry.new_active === null ? 0 : todayEntry.new_active,
      peak_dau: peak ? peak.count : null,
      peak_day: peak ? peak.day : null,
      retained_from: retainedFrom,
      days: playerDays,
      truncated: playersListed.truncated,
      active_truncated: activeTruncated,
    },
  };
}

/** 公开只读；GET 走 Cache API（300 秒；D1 读故障按 R2 账本降级重建时为 60 秒），HEAD / 预检不进缓存。 */
async function handleSiteStats(request, env, url, ctx) {
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: siteCorsHeaders() });
  }
  if (request.method !== "GET" && request.method !== "HEAD") {
    return siteJson({ error: "只支持 GET" }, 405);
  }
  if (!env.TELEMETRY) return siteJson({ error: "TELEMETRY R2 未绑定：检查 wrangler.toml" }, 503);
  if (!env.TELEMETRY_DB) return siteJson({ error: "TELEMETRY_DB D1 未绑定：检查 wrangler.toml" }, 503);
  const canCache =
    request.method === "GET" && typeof caches !== "undefined" && caches && caches.default;
  let cacheKey = null;
  if (canCache) {
    cacheKey = new Request(url.toString(), { method: "GET" });
    try {
      const hit = await caches.default.match(cacheKey);
      if (hit) return hit;
    } catch (err) {
      // 边缘缓存故障不挡读面：降级为直接回源。
      console.warn(`[site] /site/stats 边缘缓存读取失败：${err && err.message ? err.message : "unknown"}`);
    }
  }
  let payload;
  let primaryBuilt = false;
  try {
    payload = await buildSiteStats(env.TELEMETRY, env.TELEMETRY_DB);
    primaryBuilt = true;
  } catch (err) {
    console.error(`[site] 统计读取失败（D1/R2）：${err && err.message ? err.message : "unknown"}`);
    if (err && err.d1ReadFailed) {
      try {
        payload = await buildSiteStatsFromLedger(env.TELEMETRY);
        console.warn("[site] D1 不可读，已按 R2 不可变账本降级重建统计");
      } catch (fallbackErr) {
        console.error(`[site] R2 账本降级重建失败：${fallbackErr && fallbackErr.message ? fallbackErr.message : "unknown"}`);
        return siteJson({ error: "统计暂时不可用" }, 503);
      }
    } else {
      return siteJson({ error: "统计暂时不可用" }, 503);
    }
  }
  if (primaryBuilt) {
    // 只在 D1 健康时刷新基线快照；失败不挡正常读面（降级重建时要用它保留历史日新增）。
    try {
      const snapshotWrite = env.TELEMETRY.put(SITE_LAST_GOOD_KEY, JSON.stringify(payload)).catch(() => {});
      if (ctx && typeof ctx.waitUntil === "function") ctx.waitUntil(Promise.resolve(snapshotWrite));
      else await Promise.resolve(snapshotWrite);
    } catch (err) {
      console.warn(`[site] last-good 快照写入失败：${err && err.message ? err.message : "unknown"}`);
    }
  }
  const cacheSeconds = payload.degraded ? PLAYER_BADGE_UNAVAILABLE_CACHE_SECONDS : SITE_STATS_CACHE_SECONDS;
  if (request.method === "HEAD") {
    return new Response(null, {
      status: 200,
      headers: {
        "content-type": "application/json; charset=utf-8",
        "cache-control": `public, max-age=${cacheSeconds}`,
        ...siteCorsHeaders(),
      },
    });
  }
  const response = new Response(JSON.stringify(payload, null, 2), {
    status: 200,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": `public, max-age=${cacheSeconds}`,
      ...siteCorsHeaders(),
    },
  });
  if (canCache) {
    try {
      const stored = caches.default.put(cacheKey, response.clone());
      if (ctx && typeof ctx.waitUntil === "function") ctx.waitUntil(Promise.resolve(stored).catch(() => {}));
      else await Promise.resolve(stored).catch(() => {});
    } catch (err) {
      console.warn(`[site] /site/stats 边缘缓存写入失败：${err && err.message ? err.message : "unknown"}`);
    }
  }
  return response;
}

/**
 * 更新面：GET /updates/<path>，从 R2 取对象返回。
 * 支持 Range 断点续传，CORS 全开，不要求令牌。
 *
 * 键名必须先解码再取：`url.pathname` 给的是**未解码**的百分号形式，而 R2 的键是解码后的
 * 字面串。产物名里带 `+`（`eraTW4.981-…-0.2.490+34-…-full-…apk`），浏览器地址栏、下载工具、
 * 网盘转存都会把它规范成 `%2B` —— 不解码就必然 404（2026-12-09 实测：字面 `+` 回 206，
 * `%2B` 回 404，玩家据此报「镜像下不动」）。同型写法 `/vault/` 与 `/report/` 一直是解码后
 * 再匹配的，这一支是漏的那个。
 * 两道拒收闸一律开在解码**之后**：`%2e%2e`、`%70layer/` 在编码面上看着是干净的名字。
 * 畸形百分号序列（`%ZZ`）会让 decodeURIComponent 抛 URIError，按 400 收 —— 客户端的坏 URL
 * 不该变成 Worker 500，否则它把同一个地址当服务端故障一直重试。
 */
async function handleUpdates(request, env, url) {
  // CORS 预检
  if (request.method === "OPTIONS") {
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
  if (request.method !== "GET" && request.method !== "HEAD") {
    return json({ error: "只支持 GET" }, 405);
  }
  if (!env.TELEMETRY) {
    return json({ error: "TELEMETRY R2 未绑定：检查 wrangler.toml [[r2_buckets]]" }, 500);
  }

  const prefix = "/updates/";
  let key;
  try {
    key = decodeURIComponent(url.pathname.slice(prefix.length));
  } catch {
    return json({ error: "路径不合法" }, 400);
  }
  if (!key || key.includes("..")) {
    return json({ error: "路径不合法" }, 400);
  }
  // 只放行 OTA 根对象与目录/口上快照；统计内部前缀（player/active/site/meta）与
  // 旧市场前缀一律 404（2026-12-18 修：此前漏了 site/、meta/）。生产域名的 /updates/*
  // 已由 eratw-updates Worker 路由接管，这里只保留 workers.dev 旧端点的兼容入口。
  const allowedContent = key.includes("/") &&
    (key.startsWith("catalog/") || key.startsWith("kojo/"));
  if (key.includes("/") && !allowedContent) {
    return json({ error: "对象不存在" }, 404);
  }

  // 解析 Range 头：bytes=<start>-[<end>]
  const rangeHeader = request.headers.get("Range");
  let range = undefined;
  if (rangeHeader) {
    const m = rangeHeader.match(/^bytes=(\d+)-(\d*)$/);
    if (m) {
      const start = parseInt(m[1], 10);
      const end = m[2] ? parseInt(m[2], 10) : undefined;
      range = { offset: start };
      if (end !== undefined) {
        range.length = end - start + 1;
      }
    }
    // 无法解析的 Range 忽略（当无 Range 处理，返回全量）
  }

  let obj = null;
  let rangeUnsatisfiable = false;
  try {
    obj = await env.TELEMETRY.get(key, range ? { range } : undefined);
  } catch (err) {
    // 起点越界（`bytes=N-` 且 N ≥ 对象长度）时 R2 **抛异常**而不是回 null。
    // 这在 HTTP 语义里是 416，不是 500：客户端把「500」当服务端坏了会继续重试同一地址，
    // 而「416」的正确处置是**丢掉 .part 整段重来**。实测（2026-11-01）：越界请求回 500
    // 就是这个口子没堵。非 Range 请求的异常照旧往上抛，别把真故障咽成 404/416。
    if (!range) throw err;
    rangeUnsatisfiable = true;
  }
  if (rangeUnsatisfiable) {
    return new Response(null, {
      status: 416,
      headers: { "Accept-Ranges": "bytes", "Access-Control-Allow-Origin": "*" },
    });
  }
  if (!obj) {
    return json({ error: "对象不存在" }, 404);
  }

  const headers = {
    "Access-Control-Allow-Origin": "*",
    "Accept-Ranges": "bytes",
    "Content-Type": obj.httpMetadata?.contentType || "application/octet-stream",
  };
  // 反馈快照每 15 分钟由 Cron 覆盖更新：禁止边缘/浏览器久缓存，避免客户端读到旧计数；
  // 其余 /updates/ 不可变产物（目录、版本快照）维持既有缓存行为。
  if (key === KOJO_SNAPSHOT_KEY) {
    headers["Cache-Control"] = "no-store";
  } else if (key.startsWith("catalog/")) {
    // 在线安装清单：latest.json 与直读回退随时被覆盖，禁止缓存；内容寻址快照不可变，可长缓存。
    if (key === "catalog/latest.json" || key === "catalog/catalog.v1.json") {
      headers["Cache-Control"] = "no-store";
    } else if (key.startsWith("catalog/v1/snapshots/")) {
      headers["Cache-Control"] = "public, max-age=31536000, immutable";
    }
  }

  // 全量请求的 Content-Length 来自对象的 body size；Range 请求时 R2 返回的是切片
  if (range) {
    // R2 对象在有 range 时：obj.range 给出 offset/length/size（原始大小）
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

// ----------------------------------------------------------------------
// 指纹与字段读取
//
// 这套口径与 devtools/triage_reports.py 必须逐字一致，两侧用同一份夹具对拍：
// tools/report-endpoint/fingerprint-fixtures.json（node 跑 worker.test.mjs，
// python 跑 triage_reports.py --selftest，两边都比 sha256 全串）。
// ----------------------------------------------------------------------

function toHex(buffer) {
  return [...new Uint8Array(buffer)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function sha256Hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return toHex(digest);
}

/** 行切分：CRLF 与裸 CR 一律折成 LF，行尾空白去掉；别的都不动，两侧可复现。 */
function splitLines(text) {
  return text.replace(/\r\n?/g, "\n").split("\n").map((line) => line.replace(/[ \t]+$/, ""));
}

function fieldOf(lines, label) {
  const line = lines.find((l) => l.startsWith(label));
  return line === undefined ? "" : line.slice(label.length).trim();
}

/**
 * `[错误]` 小节正文：节名行到下一条分隔线为止（同 devtools/triage_reports.py 的 _error_section）。
 * 只在这一节里取 信息 / 脚本位置 —— 补充现场与因果链里同名的行不算，否则签名会被现场行带跑。
 */
function errorSectionLines(lines) {
  const start = lines.findIndex((l) => l.trim() === "[错误]");
  if (start < 0) return [];
  const section = [];
  for (let i = start + 1; i < lines.length; i++) {
    if (/^-{10,}$/.test(lines[i])) break;
    section.push(lines[i]);
  }
  return section;
}

/** 消息里的数字抹成 N（口径同 app 侧 ReportSignature.normalize：数据不是身份；行号留在位置里）。 */
function normalizeMessage(message) {
  return message.replace(/\d+/g, "N").trim();
}

/**
 * 「有身份」= 正文里已经有能区分两次事故的东西：异常信息、脚本位置，或至少一条运行轨迹行。
 * 没身份的报告，两次不同时刻的上传必须各留一条，所以它的指纹把 `报告时间：` 原值加回哈希。
 */
function hasIdentity(lines) {
  if (lines.some((l) => TRAIL_LINE_RE.test(l))) return true;
  const error = errorSectionLines(lines);
  return error.some(
    (l) => (l.startsWith(MESSAGE_LINE_PREFIX) && l.length > MESSAGE_LINE_PREFIX.length)
      || (l.startsWith(SCRIPT_LINE_PREFIX) && l.length > SCRIPT_LINE_PREFIX.length)
  );
}

/**
 * 内容指纹。哈希输入 = 归一后的正文行（去掉 `报告时间：` 行与**末尾空行**）；
 * 只有「没身份」时把 `报告时间：` 那一行当盐加回。
 * identity 位随 idx 落库，判读侧据此分清「宽松合并」和「逐字节相同」。
 */
async function fingerprintOf(lines) {
  const kept = lines.filter((l) => !l.startsWith(TIME_LINE_PREFIX));
  // 末尾空行不进哈希：正文是否带一个尾换行由上传路径决定，不是事故的一部分。
  while (kept.length > 0 && kept[kept.length - 1] === "") kept.pop();
  const timeLine = lines.find((l) => l.startsWith(TIME_LINE_PREFIX)) || "";
  const identity = hasIdentity(lines);
  const hashInput = identity ? kept.join("\n") : `${kept.join("\n")}\n${timeLine}`;
  return {
    fp: await sha256Hex(hashInput),
    identity,
    time: timeLine.slice(TIME_LINE_PREFIX.length).trim(),
  };
}

/**
 * 报告类型 → 单字符码（键名要短；o = 其余，逐字原文在正文里，要看就去 /reports 拉）。
 * 2026-11-17 覆盖补齐波给三类新报告独立码：u/w/d —— 老报告类型的码保持不变，历史 occ 键
 * 的 tail[1] 不受影响；新增类型无历史包袱。顺序：先认精确的新类型，再走旧的关键字匹配
 * （「启动流程异常」含「启动」，不先认就会被旧规则吞进 s）。
 * 2026-12-11 TP-FAULT 波新增 m = 第三方内容故障：与 A lane 的 REPORT_KIND 逐字一致，
 * 精确识别必须排在所有宽泛关键词之前，否则这一桶会与本项目自有错误混在一起。
 */
export function kindCodeOf(kind) {
  if (!kind) return "n";
  if (kind === "第三方内容故障") return "m";
  if (kind.includes("UI线程异常")) return "u";
  if (kind.includes("装载警告")) return "w";
  if (kind.includes("诊断汇总")) return "d";
  if (kind.includes("启动流程异常")) return "t";
  if (kind.includes("崩溃")) return "c";
  if (kind.includes("启动")) return "s";
  if (kind.includes("脚本")) return "r";
  if (kind.includes("异常退出")) return "x";
  return "o";
}

/** 类型码 → 判读标签（/stats 的 kinds 段用）。 */
export const KIND_LABELS = {
  c: "应用崩溃",
  s: "启动失败",
  t: "启动流程异常（壳层）",
  r: "脚本运行报错",
  x: "上次异常退出",
  u: "UI线程异常",
  w: "装载警告",
  d: "诊断汇总",
  m: "第三方内容故障",
  o: "其余",
  n: "无类型",
};

/** `app 版本：0.2.39 (versionCode 15)` → `0.2.39`；没有这行（最小退化报告）→ 空串。 */
function versionOf(lines) {
  const raw = fieldOf(lines, "app 版本：");
  const m = raw.match(/^(\S+)\s*\(versionCode\s*(\d+)\)/);
  return m ? m[1] : raw;
}

/** 版本位进键名：只留字母数字点，其余换下划线并截断；空/取不到一律 q —— 判读侧的 ver=? 桶。 */
function versionSlugOf(version) {
  if (!version) return NO_VERSION_SLUG;
  const slug = version.replace(/[^0-9A-Za-z.]/g, "_").slice(0, VERSION_SLUG_MAX);
  return slug || NO_VERSION_SLUG;
}

/**
 * 一次上传的全部聚合读数（指纹、签名码、机型码、退化位）。
 *
 * 机型码取的是「设备」行（厂商 + 型号，见 app/src/main/kotlin/com/eratw/port/android/ErrorReportCollector.kt:701）
 * ——它是**机型**不是安装实例：同型号两台在这里算一台。要按安装实例分，得让产生侧随报告带一个
 * 每安装随机号（已写进交付报告的「需宿主侧接线」，端点不猜）。
 */
async function readUploadReport(body) {
  const lines = splitLines(body);
  const error = errorSectionLines(lines);
  const message = fieldOf(error, MESSAGE_LINE_PREFIX);
  const script = fieldOf(error, SCRIPT_LINE_PREFIX).trim();
  const device = fieldOf(lines, "设备：");
  const version = versionOf(lines);
  const fingerprint = await fingerprintOf(lines);
  // 先取 kind 再算签名码：m 类前置 thirdparty\u001f 盐，其它类型哈希输入逐字节沿用历史口径。
  const kind = fieldOf(lines, "报告类型：");
  const sigInput = `${normalizeMessage(message)}\u001f${script}`;
  const sigCode = message || script
    ? (await sha256Hex(kindCodeOf(kind) === "m" ? `thirdparty\u001f${sigInput}` : sigInput)).slice(0, CODE_CHARS)
    : NO_SIGNATURE_CODE;
  return {
    fp: fingerprint.fp,
    identity: fingerprint.identity,
    kind,
    version,
    versionSlug: versionSlugOf(version),
    device,
    deviceCode: device ? (await sha256Hex(device)).slice(0, CODE_CHARS) : NO_DEVICE_CODE,
    stamp: fieldOf(lines, "构建标识："),
    message,
    script,
    sigCode,
    degraded: lines.some((l) => l.includes(DEGRADED_MARK)),
    trailLines: lines.filter((l) => TRAIL_LINE_RE.test(l)).length,
  };
}

/**
 * occ 键名：上报毫秒 + 全部聚合维度。
 * 历史回填时毫秒取自已有正文键名，所以重跑幂等：同一份正文两次回填得到同一条键，不会双计。
 */
function occurrenceKeyOf(read, uploadMs) {
  const tail = [
    uploadMs,
    kindCodeOf(read.kind),
    read.degraded ? "1" : "0",
    read.versionSlug,
    read.deviceCode,
    read.sigCode,
  ].join("-");
  return `${OCC_PREFIX}${read.fp}/${tail}`;
}

/** 从 occ 键名把聚合维度读回来（/stats 只认键名，一个正文都不碰）。 */
function parseOccurrenceKey(key) {
  if (!key.startsWith(OCC_PREFIX)) return null;
  const parts = key.slice(OCC_PREFIX.length).split("/");
  if (parts.length !== 2) return null;
  const tail = parts[1].split("-");
  if (tail.length < 6) return null;
  const uploadMs = Number(tail[0]);
  if (!Number.isFinite(uploadMs)) return null;
  return {
    fp: parts[0],
    uploadMs,
    kindCode: tail[1],
    degraded: tail[2] === "1",
    versionSlug: tail[3],
    deviceCode: tail[4],
    // 版本位已净化成不含 `-` 的串，所以末段恒为签名码（8 位，或无签名时的单字符占位）。
    sigCode: tail[tail.length - 1],
  };
}

function newBucket() {
  return {
    occurrences: 0,
    fingerprints: new Set(),
    devices: new Set(),
    signatures: new Set(),
    degradedOccurrences: 0,
    firstUploadMs: Number.POSITIVE_INFINITY,
    lastUploadMs: 0,
  };
}

function bump(bucket, occ) {
  bucket.occurrences += 1;
  bucket.fingerprints.add(occ.fp);
  bucket.devices.add(occ.deviceCode);
  if (occ.sigCode !== NO_SIGNATURE_CODE) bucket.signatures.add(occ.sigCode);
  if (occ.degraded) bucket.degradedOccurrences += 1;
  if (occ.uploadMs < bucket.firstUploadMs) bucket.firstUploadMs = occ.uploadMs;
  if (occ.uploadMs > bucket.lastUploadMs) bucket.lastUploadMs = occ.uploadMs;
}

function freezeBucket(bucket) {
  const empty = bucket.fingerprints.size === 0;
  return {
    occurrences: bucket.occurrences,
    incidents: bucket.fingerprints.size,
    devices: empty ? 0 : bucket.devices.size,
    signatures: bucket.signatures.size,
    degraded_occurrences: bucket.degradedOccurrences,
    first_upload_ms: empty ? null : bucket.firstUploadMs,
    last_upload_ms: empty ? null : bucket.lastUploadMs,
  };
}

function bucketOf(map, key) {
  let bucket = map.get(key);
  if (bucket === undefined) {
    bucket = newBucket();
    map.set(key, bucket);
  }
  return bucket;
}

/** 某一版本位下有多少份「无签名」上报（静默退出与退化都要它，否则版本表会把它们算成缺陷）。 */
function countNoSignature(occurrences, slug) {
  let n = 0;
  for (const occ of occurrences) {
    if (occ.versionSlug === slug && occ.sigCode === NO_SIGNATURE_CODE) n += 1;
  }
  return n;
}

/**
 * 判读面：GET /stats —— 一次调用给出「签名簇 × 版本 × 机型数」，并把无签名（退化/最小 + 纯静默退出）
 * 单独一桶。只做 occ 前缀的 list（键名自带维度）+ 每簇一行的标签 get，正文一份都不拉。
 */
/**
 * 标签批量取：KV 的 get 接受键名数组（一批最多 1000），几十簇就是一发请求。
 *
 * 2026-11-05 线上实测：回填 676 份后 `GET /stats` 出 51 簇、**51 簇全带 label:null**，
 * 而 `wrangler kv key list --prefix lbl/` 数出 45 把键在。判读面拿着没有文案的签名码等于
 * 没有这张表（要文案就得逐簇 `/sample/<指纹>` 拉正文，正是去重要省掉的活）。
 * 所以这里不再赌单一形状：批量返回值先过 [labelRawOf]（字符串与 {value} 包装都认），
 * 认不出来的按份数从多到少**逐键补取**一小把（额度见 [LABEL_SINGLE_GET_BUDGET]）。
 */
async function readLabels(env, codes, sigBuckets) {
  const out = new Map();
  if (codes.length === 0) return out;
  let bulk = null;
  try {
    bulk = await env.REPORTS.get(codes.map((code) => LABEL_PREFIX + code));
  } catch (err) {
    bulk = null; // 批量形态整个失败也不许把 /stats 打成 500：退到逐键那一把
  }
  const bulkMap = bulkLabelMap(bulk);
  for (const code of codes) {
    const raw = labelRawOf(bulkMap.get(LABEL_PREFIX + code));
    if (raw !== null) out.set(code, raw);
  }
  if (out.size === codes.length) return out;
  const missing = codes
    .filter((code) => !out.has(code))
    .sort((a, b) => bucketOccurrences(sigBuckets, b) - bucketOccurrences(sigBuckets, a) || a.localeCompare(b))
    .slice(0, LABEL_SINGLE_GET_BUDGET);
  for (const code of missing) {
    let raw = null;
    try {
      raw = labelRawOf(await env.REPORTS.get(LABEL_PREFIX + code));
    } catch (err) {
      break; // 子请求额度见底：宁可少几簇标签，也不让判读面整个报错
    }
    if (raw !== null) out.set(code, raw);
  }
  return out;
}

/**
 * 批量 get 的结果归一成 `Map`。
 *
 * 2026-11-05 线上探针实测（`label_probe`，取证后已删）：Cloudflare workerd 的
 * `env.REPORTS.get(键名数组)` 回的是 **`Map`**（`bulk_is_map: true`、`size: 51`、
 * `Object.keys()` 为空），而不是文档里常见的 `{键: 值}`。所以下面三种给法都摊平：
 * `Map` / `{键: 值}` / 条目数组（`{key, value}` 与 `[key, value]`）。
 * 只按下标取键的那一版在线上等于整批发空：51 簇只有逐键补的 12 簇读得出标签。
 */
function bulkLabelMap(bulk) {
  const map = new Map();
  if (!bulk || typeof bulk === "string") return map;
  if (bulk instanceof Map) {
    for (const [key, value] of bulk.entries()) if (typeof key === "string") map.set(key, value);
    return map;
  }
  if (Array.isArray(bulk)) {
    for (const item of bulk) {
      if (Array.isArray(item) && typeof item[0] === "string") map.set(item[0], item[1]);
      else if (item && typeof item.key === "string") map.set(item.key, item.value);
    }
    return map;
  }
  if (typeof bulk === "object") {
    for (const key of Object.keys(bulk)) map.set(key, bulk[key]);
  }
  return map;
}

/** 某一签名簇的上报份数（只用于给逐键补取排优先级）。 */
function bucketOccurrences(sigBuckets, code) {
  const bucket = sigBuckets.get(code);
  return bucket && typeof bucket.occurrences === "number" ? bucket.occurrences : 0;
}

/**
 * KV 的值两种形状都认：字符串（单键 get 的缺省）与 `{value, metadata}` 包装。
 * 其它（undefined / null / 非文本）一律回 null 当作「这簇没有标签」。
 */
function labelRawOf(raw) {
  if (typeof raw === "string") return raw;
  if (raw && typeof raw === "object" && typeof raw.value === "string") return raw.value;
  return null;
}

/** 窗口参数合法域（天）：判读常用的周/月视角；上限防「全量再乘一遍」的误用——全期看主表就行。 */
const WINDOW_DAYS_MIN = 1;
const WINDOW_DAYS_MAX = 90;

/**
 * `?windowDays=<n>` 解析：缺省 null = 不出窗口段（响应完全不变，向后兼容）；
 * 给了但不是 1..90 的整数 → 400（宁可报错不给错表——半开区间的口径错一半就废了）。
 */
function parseWindowDays(url) {
  const raw = url.searchParams.get("windowDays");
  if (raw === null || raw === "") return null;
  const n = Number(raw);
  if (!Number.isInteger(n) || n < WINDOW_DAYS_MIN || n > WINDOW_DAYS_MAX) {
    return { error: `windowDays 必须是 ${WINDOW_DAYS_MIN}..${WINDOW_DAYS_MAX} 的整数（收到 ${raw}）` };
  }
  return { days: n };
}

async function handleStats(env, url) {
  const window = parseWindowDays(url);
  if (window && window.error) return json({ error: window.error }, 400);
  const windowCutoffMs = window && window.days !== undefined
    ? Date.now() - window.days * 24 * 60 * 60 * 1000
    : null;

  const occurrences = [];
  let cursor;
  let pages = 0;
  let listingTruncated = false;
  for (; pages < MAX_LIST_PAGES; pages++) {
    const list = await env.REPORTS.list({ prefix: OCC_PREFIX, cursor });
    for (const k of list.keys) {
      const occ = parseOccurrenceKey(k.name);
      if (occ) occurrences.push(occ);
    }
    if (list.list_complete) break;
    cursor = list.cursor;
  }
  if (pages === MAX_LIST_PAGES && cursor) listingTruncated = true;

  const sigBuckets = new Map();
  const versionBuckets = new Map();
  const deviceBuckets = new Map();
  const crossBuckets = new Map();
  const kindBuckets = new Map();
  const allFingerprints = new Set();
  const noSignature = newBucket();
  let noSignatureOfUnknownVersion = 0;
  // 时间窗聚合（DBG-TOOLING 波）：occ 键名自带上报毫秒 ⇒ 同一次 list 就能切窗，零额外 KV 读。
  const windowBucket = newBucket();
  const windowKindBuckets = new Map();
  const windowSigBuckets = new Map();
  for (const occ of occurrences) {
    allFingerprints.add(occ.fp);
    if (windowCutoffMs !== null && occ.uploadMs >= windowCutoffMs) {
      bump(windowBucket, occ);
      bump(bucketOf(windowKindBuckets, occ.kindCode), occ);
      if (occ.sigCode !== NO_SIGNATURE_CODE) bump(bucketOf(windowSigBuckets, occ.sigCode), occ);
    }
    bump(bucketOf(versionBuckets, occ.versionSlug), occ);
    bump(bucketOf(deviceBuckets, occ.deviceCode), occ);
    bump(bucketOf(kindBuckets, occ.kindCode), occ);
    if (occ.sigCode === NO_SIGNATURE_CODE) {
      bump(noSignature, occ);
      if (occ.versionSlug === NO_VERSION_SLUG) noSignatureOfUnknownVersion += 1;
      continue;
    }
    bump(bucketOf(sigBuckets, occ.sigCode), occ);
    // 签名 × 版本这一交叉维度：出表时每簇带自己的版本行，判读侧不必再拉一次正文。
    bump(bucketOf(crossBuckets, `${occ.sigCode}\u001f${occ.versionSlug}`), occ);
  }

  const sigCodes = [...sigBuckets.keys()].sort();
  const labels = await readLabels(env, sigCodes, sigBuckets);
  const signatureList = sigCodes.map((code) => {
    const raw = labels.get(code);
    let label = null;
    if (typeof raw === "string") {
      try {
        label = JSON.parse(raw);
      } catch (err) {
        label = { message: "", script: "", label_parse_error: true };
      }
    }
    const versions = [];
    for (const [crossKey, bucket] of crossBuckets) {
      const [owner, slug] = crossKey.split("\u001f");
      if (owner === code) {
        versions.push({ version: slug === NO_VERSION_SLUG ? "?" : slug, ...freezeBucket(bucket) });
      }
    }
    versions.sort((a, b) => b.occurrences - a.occurrences || a.version.localeCompare(b.version));
    return { sig: code, ...freezeBucket(sigBuckets.get(code)), versions, label };
  });
  signatureList.sort((a, b) => b.occurrences - a.occurrences
    || b.devices - a.devices
    || a.sig.localeCompare(b.sig));

  const versionList = [...versionBuckets.entries()].map(([slug, bucket]) => ({
    version: slug === NO_VERSION_SLUG ? "?" : slug,
    ...freezeBucket(bucket),
    // 这一版有几份读不出签名：signatures=0 而 occurrences>0 的版本，整版都定不了缺陷形状。
    no_signature_occurrences: slug === NO_VERSION_SLUG
      ? noSignatureOfUnknownVersion
      : countNoSignature(occurrences, slug),
  })).sort((a, b) => b.occurrences - a.occurrences || a.version.localeCompare(b.version));

  return json({
    generated_at: new Date().toISOString(),
    // occurrences = 上报条数（含重复上传）；incidents = 去重后的内容条数；差值就是白拉的份数。
    occurrences: occurrences.length,
    incidents: allFingerprints.size,
    duplicate_uploads: occurrences.length - allFingerprints.size,
    signatures_total: signatureList.length,
    signatures_returned: Math.min(signatureList.length, STATS_SIGNATURE_TOP),
    signatures_truncated: signatureList.length > STATS_SIGNATURE_TOP,
    listing_truncated: listingTruncated,
    // 这张表只统计「带去重版 worker 之后」的上传（含 /reindex 回填的历史正文）。
    backfill_hint: "历史正文不在 occ 索引里：跑 POST /reindex 回填，或退回 GET /reports 逐份拉原文",
    signatures: signatureList.slice(0, STATS_SIGNATURE_TOP),
    no_signature: {
      ...freezeBucket(noSignature),
      hint: "无信息也无脚本位置：静默退出（带轨迹）与最小退化报告都在这一桶，退化份数看 degraded_occurrences",
    },
    versions: versionList,
    // kinds = 按报告类型的聚合维度（2026-11-17 上报覆盖补齐波）：判读侧第一眼就能看到
    // 崩溃/启动/脚本/异常退出/其余 各多少份、多少去重 incidents、多少机型，不必自行解析 occ 键。
    kinds: [...kindBuckets.entries()].map(([code, bucket]) => ({
      kind_code: code,
      label: KIND_LABELS[code] || "未知类型",
      ...freezeBucket(bucket),
    })).sort((a, b) => b.occurrences - a.occurrences),
    devices: [...deviceBuckets.entries()].map(([code, bucket]) => ({
      device_code: code,
      ...freezeBucket(bucket),
    })).sort((a, b) => b.occurrences - a.occurrences).slice(0, 40),
    // window = 时间窗视角（DBG-TOOLING 波，?windowDays=N 才出现）：「最近一周/一月涨了什么」
    // 不必再拿 first/last_upload_ms 手推。signatures 只给签名码+计数（贴标签看主 signatures
    // 表，不在窗口段再花 KV 读），kinds 同主表口径但只在窗口内计。
    ...(window && window.days !== undefined ? {
      window: {
        days: window.days,
        since_ms: windowCutoffMs,
        ...freezeBucket(windowBucket),
        kinds: [...windowKindBuckets.entries()].map(([code, bucket]) => ({
          kind_code: code,
          label: KIND_LABELS[code] || "未知类型",
          ...freezeBucket(bucket),
        })).sort((a, b) => b.occurrences - a.occurrences),
        signatures: [...windowSigBuckets.entries()].map(([code, bucket]) => ({
          sig: code,
          ...freezeBucket(bucket),
        })).sort((a, b) => b.occurrences - a.occurrences || a.sig.localeCompare(b.sig)).slice(0, 20),
      },
    } : {}),
    limit_note: `list 最多翻 ${MAX_LIST_PAGES} 页（每页 1000 键），签名簇最多列 ${STATS_SIGNATURE_TOP} 个`,
  });
}

/** 按指纹取首份正文：判读侧每簇只拉一份样张，不必把 617 份全拉下来。 */
async function handleSample(env, url) {
  let fp;
  try {
    fp = decodeURIComponent(url.pathname.slice("/sample/".length));
  } catch {
    // 畸形百分号序列（%ZZ）会抛 URIError；按坏请求回 400，不让它冒成 Worker 500。
    return json({ error: "指纹不合法（要 sha256 十六进制 64 位）" }, 400);
  }
  if (!/^[0-9a-f]{64}$/.test(fp)) return json({ error: "指纹不合法（要 sha256 十六进制 64 位）" }, 400);
  const raw = await env.REPORTS.get(INDEX_PREFIX + fp);
  if (raw === null) return json({ error: "这个指纹没有索引（历史报告要先 POST /reindex 回填）" }, 404);
  let index;
  try {
    index = JSON.parse(raw);
  } catch (err) {
    return json({ error: "索引损坏，改用 /report/<键> 取正文" }, 500);
  }
  if (!index || !index.key) return json({ error: "索引里没有正文键" }, 404);
  const text = await env.REPORTS.get(index.key);
  if (text === null) return json({ error: "正文键已不在", key: index.key }, 404);
  return new Response(text, {
    status: 200,
    headers: {
      "content-type": "text/plain; charset=utf-8",
      "content-disposition": `attachment; filename="${index.key.split("/").pop()}"`,
      "X-Eratw-Fingerprint": fp.slice(0, CODE_CHARS),
      "X-Eratw-Occurrences": String(index.occurrences || 1),
    },
  });
}

/**
 * 历史回填：POST /reindex?limit=<n>[&cursor=<上次 next_cursor>]
 *
 * 把去重版上线前就躺在 KV 里的正文补进 occ/idx/lbl。上报毫秒取自**已有正文键名**
 * （`eratw/<日期>/<毫秒>-<名>`），所以幂等：重跑同一份正文得到同一条 occ 键，不会双计；
 * idx 与 lbl 都是「没有才写」，不会把线上刚写的样张指针挪走。
 * limit 缺省 200 —— 别在一发请求里跑完整库（Worker 有 CPU 与子请求上限）。
 */
async function handleReindex(env, url) {
  const requested = parseInt(url.searchParams.get("limit") || "200", 10);
  const limit = Math.min(Math.max(Number.isFinite(requested) ? requested : 200, 1), REINDEX_MAX_BATCH);
  const cursor = url.searchParams.get("cursor") || undefined;
  const list = await env.REPORTS.list({ prefix: RAW_PREFIX, limit, cursor });
  let indexed = 0;
  let skipped = 0;
  for (const entry of list.keys) {
    const body = await env.REPORTS.get(entry.name);
    if (body === null || !body.includes(REPORT_MARKER)) {
      skipped += 1;
      continue;
    }
    const uploadMs = Number(String(entry.name).split("/").pop().split("-")[0]);
    const read = await readUploadReport(body);
    await env.REPORTS.put(
      occurrenceKeyOf(read, Number.isFinite(uploadMs) ? uploadMs : Date.now()),
      OCC_VALUE
    );
    await writeIndex(env, read, entry.name);
    await writeLabel(env, read);
    indexed += 1;
  }
  const done = list.list_complete === true;
  return json({
    scanned: list.keys.length,
    indexed,
    skipped,
    done,
    next_cursor: done ? null : list.cursor,
    note: "done=false 就带 next_cursor 再发一次，直到翻完整个正文前缀",
  });
}

/**
 * idx：「没有才写」，返回是否写了。写失败不追 —— 正文已落盘，报告不会丢，
 * 最坏是下次同内容再存一份正文（宁可留双份）。
 */
async function writeIndex(env, read, sampleKey) {
  const indexKey = INDEX_PREFIX + read.fp;
  if ((await env.REPORTS.get(indexKey)) !== null) return false;
  await env.REPORTS.put(indexKey, JSON.stringify({
    key: sampleKey,
    occurrences: 1,
    sig: read.sigCode,
    kind: read.kind,
    version: read.version,
    device: read.device,
    degraded: read.degraded,
    identity: read.identity,
    trail_lines: read.trailLines,
  }));
  return true;
}

async function writeLabel(env, read) {
  if (read.sigCode === NO_SIGNATURE_CODE) return false;
  const labelKey = LABEL_PREFIX + read.sigCode;
  if ((await env.REPORTS.get(labelKey)) !== null) return false;
  await env.REPORTS.put(labelKey, JSON.stringify({
    message: normalizeMessage(read.message),
    message_raw: read.message,
    script: read.script,
  }));
  return true;
}

/**
 * 重复上传：把 idx 的条数 +1（尽力而为；读改写并发时最坏丢一次增量，真实计数看 occ）。
 * 索引读不到或是损坏 JSON 就返回 false —— 上层接着走「新内容」分支，宁可留双份。
 */
async function countDuplicate(env, read) {
  const indexKey = INDEX_PREFIX + read.fp;
  const raw = await env.REPORTS.get(indexKey);
  if (raw === null) return false;
  let index;
  try {
    index = JSON.parse(raw);
  } catch (err) {
    return false;
  }
  if (!index || !index.key) return false;
  index.occurrences = (index.occurrences || 1) + 1;
  await env.REPORTS.put(indexKey, JSON.stringify(index));
  return true;
}

/* ==========================================================================
 * 口上资源标签与评价（P9-1/P9-2，DESIGN.md §22）
 *
 * 公开写接口挂在 /kojo/feedback/...，排在 REPORT_TOKEN 校验之前（与 /updates/、
 * /market/ 同级），不复用 REPORT_TOKEN；读快照继续走 /updates/kojo/feedback.v1.json。
 * 身份只有 installId（64 位小写 hex）→ HMAC-SHA256(KOJO_ID_SALT, installId) 存 user_key，
 * D1 不存原始 installId，不存 IP/UA/邮箱。错误只回稳定 code + 玩家话，日志不含 body/installId。
 * ========================================================================== */

// 与 eratw-kojo-links/export_catalog.py 的 FEEDBACK_SCHEMA 同源；词表权威在服务端。
export const KOJO_FEEDBACK_SCHEMA = {
  schemaVersion: 1,
  vocabVersion: 1,
  categories: [
    {
      id: "kojo", label: "口上",
      tags: [
        { id: "pure_love", label: "纯爱", group: "tone", mode: "multi" },
        { id: "ntr", label: "NTR", group: "tone", mode: "multi" },
        { id: "harem", label: "后宫", group: "tone", mode: "multi" },
        { id: "daily", label: "日常", group: "tone", mode: "multi" },
        { id: "story", label: "剧情", group: "tone", mode: "multi" },
        { id: "gameplay_expansion", label: "玩法扩展", group: "content", mode: "multi" },
        { id: "other", label: "其他", group: "other", mode: "multi" },
      ],
    },
    {
      id: "patch", label: "补丁",
      tags: [
        { id: "recommend", label: "推荐", group: "verdict", mode: "multi" },
        { id: "easy_to_use", label: "好用", group: "quality", mode: "multi" },
        { id: "stable", label: "稳定", group: "stability", mode: "single" },
        { id: "buggy", label: "BUG多", group: "stability", mode: "single" },
        { id: "compatible", label: "兼容性好", group: "quality", mode: "multi" },
      ],
    },
    {
      id: "link", label: "链接",
      tags: [
        { id: "valid", label: "有效", group: "state", mode: "single" },
        { id: "dead", label: "已失效", group: "state", mode: "single" },
      ],
    },
  ],
  targets: [
    { id: "kojo", category: "kojo", prefix: "kojo:" },
    { id: "patch", category: "patch", prefix: "patch:" },
    { id: "link", category: "link", prefix: "link:" },
  ],
};
const KOJO_FEEDBACK_VOCAB_VERSION = 1;
const KOJO_FEEDBACK_SCHEMA_VERSION = 1;
const KOJO_MAX_BODY_BYTES = 4 * 1024;
const KOJO_MAX_TAGS = 16;
const KOJO_TAG_LIMIT_PER_MINUTE = 30;
const KOJO_REVIEW_LIMIT_PER_DAY = 5;
const KOJO_REPORT_LIMIT_PER_DAY = 10;
const KOJO_REPORT_THRESHOLD = 3;
const KOJO_REVIEW_MAX_CODEPOINTS = 300;
const KOJO_REVIEW_MAX_UTF8_BYTES = 1800;
const KOJO_SNAPSHOT_KEY = "kojo/feedback.v1.json";
const KOJO_MAX_SNAPSHOT_BYTES = 512 * 1024;
const KOJO_INSTALL_ID_RE = /^[0-9a-f]{64}$/;
const KOJO_UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const KOJO_TID_RE = /^[0-9]{1,20}$/;

const KOJO_CATEGORY_BY_ID = new Map(KOJO_FEEDBACK_SCHEMA.categories.map((c) => [c.id, c]));
export const KOJO_TAG_INDEX = new Map();
for (const cat of KOJO_FEEDBACK_SCHEMA.categories) {
  for (const tag of cat.tags) KOJO_TAG_INDEX.set(tag.id, { category: cat.id, tag });
}

const KOJO_MESSAGES = {
  bad_content_type: "请求格式不正确",
  body_too_large: "请求内容过大",
  invalid_json: "请求格式不正确",
  bad_schema: "版本不支持，请更新启动器",
  bad_install_id: "身份信息无效",
  target_invalid: "目标不存在",
  tags_invalid: "标签数据无效",
  tags_too_many: "标签数量超出限制",
  tag_invalid: "标签数据无效",
  tag_unknown: "存在不支持的标签",
  tag_retired: "标签已下线",
  tag_group_conflict: "同一组标签只能选择一项",
  review_id_invalid: "评价标识无效",
  client_event_invalid: "请求标识无效",
  body_invalid: "评价内容无效",
  body_empty: "评价内容不能为空",
  body_control_char: "评价内容含非法字符",
  body_too_long: "评价内容过长",
  body_url_not_allowed: "评价中不能包含链接",
  rate_limited: "操作过于频繁，请稍后再试",
  not_owner: "只能操作自己的评价",
  review_not_found: "评价不存在",
  reason_invalid: "举报原因无效",
  feedback_disabled: "反馈功能暂未开放",
  feedback_unavailable: "反馈服务暂不可用",
  feedback_not_configured: "反馈服务未配置",
  admin_not_configured: "管理接口未配置",
  unauthorized: "无管理权限",
  method_not_allowed: "不支持的请求方法",
  not_found: "接口不存在",
  id_conflict: "评价标识冲突",
  empty_body: "评价内容不能为空",
  bad_status: "审核状态无效",
  review_deleted: "评价已删除，不能恢复",
  note_invalid: "审核备注无效",
  report_self_not_allowed: "不能举报自己的评价",
};

function kojoMessage(code) {
  return KOJO_MESSAGES[code] || "请求未被接受";
}

function kojoCorsHeaders() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS",
    "Access-Control-Allow-Headers": "content-type, authorization",
    "Access-Control-Expose-Headers": "Retry-After",
    "Access-Control-Max-Age": "86400",
  };
}

function kojoJson(code, status, extra = {}) {
  const headers = {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    ...kojoCorsHeaders(),
  };
  // 限频响应必须带 Retry-After 头（DESIGN.md §22.5）；body 里同时保留一份方便客户端读取。
  if (extra.retryAfter !== undefined) headers["Retry-After"] = String(extra.retryAfter);
  return new Response(JSON.stringify({ code, message: kojoMessage(code), ...extra }), { status, headers });
}

// 细节日志只记 code/状态/计数，绝不记 body 或 installId（DESIGN.md §22.8 #16）。
function kojoLog(code, status, detail = "") {
  try {
    console.error(`[kojo-feedback] ${code} status=${status}${detail ? ` ${detail}` : ""}`);
  } catch (_) {
    // 日志失败不影响响应。
  }
}

/** 解析 targetKey：kojo:<tid> / patch:<tid> / link:<kojo|patch>:<tid>:l<12hex>。 */
function parseKojoTarget(targetKey) {
  if (typeof targetKey !== "string") return null;
  let m = targetKey.match(/^(kojo|patch):([0-9]{1,20})$/);
  if (m) return { vocabCategory: m[1], kind: "resource", resourceId: targetKey, linkId: null };
  m = targetKey.match(/^link:(kojo|patch):([0-9]{1,20}):(l[0-9a-f]{12})$/);
  if (m) return { vocabCategory: "link", kind: "link", resourceId: `${m[1]}:${m[2]}`, linkId: m[3] };
  return null;
}

/** 词表权威校验：类目匹配、未退役、数量 ≤16、single 组互斥；未知 tagId 一律 400。 */
function validateKojoTagIds(targetKey, tagIds) {
  const parsed = parseKojoTarget(targetKey);
  if (!parsed) return { error: "target_invalid" };
  if (!Array.isArray(tagIds)) return { error: "tags_invalid" };
  if (tagIds.length > KOJO_MAX_TAGS) return { error: "tags_too_many" };
  const singleGroups = new Set();
  const deduped = [];
  const seen = new Set();
  for (const id of tagIds) {
    if (typeof id !== "string") return { error: "tag_invalid" };
    if (seen.has(id)) continue;
    const entry = KOJO_TAG_INDEX.get(id);
    if (!entry || entry.category !== parsed.vocabCategory) return { error: "tag_unknown" };
    if (entry.tag.retired === true) return { error: "tag_retired" };
    if (entry.tag.mode === "single") {
      if (singleGroups.has(entry.tag.group)) return { error: "tag_group_conflict" };
      singleGroups.add(entry.tag.group);
    }
    seen.add(id);
    deduped.push(id);
  }
  return { parsed, tagIds: deduped };
}

async function kojoUserKey(salt, installId) {
  const key = await crypto.subtle.importKey(
    "raw", new TextEncoder().encode(salt), { name: "HMAC", hash: "SHA-256" }, false, ["sign"],
  );
  const sig = await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(installId));
  return `u${toHex(sig)}`;
}

async function readKojoJson(request) {
  const contentType = request.headers.get("content-type") || "";
  if (!contentType.includes("application/json")) return { error: "bad_content_type" };
  const declared = Number(request.headers.get("content-length") || 0);
  if (declared > KOJO_MAX_BODY_BYTES) return { error: "body_too_large" };
  const raw = await request.text();
  if (new TextEncoder().encode(raw).length > KOJO_MAX_BODY_BYTES) return { error: "body_too_large" };
  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch (_) {
    return { error: "invalid_json" };
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return { error: "invalid_json" };
  return { value: parsed };
}

/** 开关：Worker 变量 KOJO_FEEDBACK_ENABLED=false 或 meta.enabled=false 时关闭公开写入口。 */
async function kojoWritesEnabled(env, db) {
  if (env.KOJO_FEEDBACK_ENABLED === "false") return false;
  try {
    const row = await db.prepare("SELECT value FROM meta WHERE key = ?").bind("enabled").first();
    if (row && row.value === "false") return false;
  } catch (_) {
    // meta 表尚未迁移时不阻断：后续写操作会因缺表如实失败。
  }
  return true;
}

/**
 * 标签写入分钟窗口（≤30 次/分钟）。
 * 原子 UPSERT 自增并 RETURNING：并发请求不会都读到旧值而绕过上限；
 * 被拒请求也计入窗口（计数只增不减，窗口自然过期），Retry-After 到本分钟边界。
 */
async function checkKojoTagRate(db, userKey) {
  const minute = new Date().toISOString().slice(0, 16);
  const row = await db.prepare(
    `INSERT INTO tag_rate_windows(user_key, window_minute, count, updated_at) VALUES(?,?,1,?)
     ON CONFLICT(user_key, window_minute) DO UPDATE SET count = tag_rate_windows.count + 1, updated_at = excluded.updated_at
     RETURNING count`,
  ).bind(userKey, minute, Date.now()).first();
  const used = row ? Number(row.count) || 0 : 0;
  if (used > KOJO_TAG_LIMIT_PER_MINUTE) {
    return { limited: true, retryAfter: Math.max(1, 60 - new Date().getUTCSeconds()) };
  }
  return { limited: false };
}

/** 评价提交 UTC 日窗口（≤5 次/天），rate_limits 单行当前日窗口；原子 UPSERT 自增。 */
async function checkKojoReviewRate(db, userKey) {
  const day = new Date().toISOString().slice(0, 10);
  const row = await db.prepare(
    `INSERT INTO rate_limits(user_key, window_day, day_count, last_action_at) VALUES(?,?,1,?)
     ON CONFLICT(user_key) DO UPDATE SET
       window_day = excluded.window_day,
       day_count = CASE WHEN rate_limits.window_day = excluded.window_day THEN rate_limits.day_count + 1 ELSE 1 END,
       last_action_at = excluded.last_action_at
     RETURNING day_count`,
  ).bind(userKey, day, Date.now()).first();
  const used = row ? Number(row.day_count) || 0 : 0;
  if (used > KOJO_REVIEW_LIMIT_PER_DAY) {
    const now = new Date();
    const midnight = Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() + 1);
    return { limited: true, retryAfter: Math.max(1, Math.ceil((midnight - now.getTime()) / 1000)) };
  }
  return { limited: false };
}

/** 举报日窗口到 UTC 午夜的剩余秒数（429 Retry-After）。 */
function kojoReportRetryAfter() {
  const now = new Date();
  const midnight = Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() + 1);
  return Math.max(1, Math.ceil((midnight - now.getTime()) / 1000));
}

/**
 * 孤立代理项检测：JSON 字符串里的 \uD800 等转义会解析成 lone surrogate，
 * 直接入库可能被驱动编码成 U+FFFD 或抛错；一律按非法正文拒绝（不做静默替换）。
 */
function kojoHasLoneSurrogate(s) {
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    if (c >= 0xd800 && c <= 0xdbff) {
      const next = s.charCodeAt(i + 1);
      if (!(next >= 0xdc00 && next <= 0xdfff)) return true;
      i++;
    } else if (c >= 0xdc00 && c <= 0xdfff) {
      return true;
    }
  }
  return false;
}

/**
 * 评价正文规范化与安全校验，口径与 Rust normalize_review_body 逐项对齐：
 * trim、CRLF/孤立 CR→LF、≤300 Unicode 码位（Array.from）、≤1800 UTF-8 字节（TextEncoder）、
 * 拒除 \n 外全部控制字符（含 U+007F–U+009F C1）、拒 http(s):// 与 `<` 后接字母/`/` 的标签。
 * 服务端放行集合 ⊇ 客户端放行集合：客户端能过的服务端必过。
 */
export function normalizeKojoReviewBody(raw) {
  if (typeof raw !== "string") return { error: "body_invalid" };
  if (kojoHasLoneSurrogate(raw)) return { error: "body_invalid" };
  const body = raw.replace(/\r\n?/g, "\n").trim();
  if (!body) return { error: "body_empty" };
  // \n(0x0A) 放行；\t(0x09) 等其余 C0、DEL、C1 全部拒绝（与 Rust char::is_control 一致）。
  if (/[\x00-\x09\x0b\x0c\x0e-\x1f\x7f-\x9f]/.test(body)) return { error: "body_control_char" };
  if ([...body].length > KOJO_REVIEW_MAX_CODEPOINTS) return { error: "body_too_long" };
  if (new TextEncoder().encode(body).length > KOJO_REVIEW_MAX_UTF8_BYTES) return { error: "body_too_long" };
  if (/https?:\/\//i.test(body)) return { error: "body_url_not_allowed" };
  // 与 Rust 相同：只看 `<` 后第一个字符是否为 ASCII 字母或 `/`（不要求闭合 `>`）。
  if (/<[a-z/]/i.test(body)) return { error: "body_url_not_allowed" };
  return { body };
}

/** 举报理由：trim、≤200 码位、拒控制字符（含 C1）与孤立代理项；不做静默替换。 */
function normalizeKojoReason(raw) {
  if (typeof raw !== "string") return { error: "reason_invalid" };
  if (kojoHasLoneSurrogate(raw)) return { error: "reason_invalid" };
  const reason = raw.trim();
  if (!reason || [...reason].length > 200) return { error: "reason_invalid" };
  if (/[\x00-\x09\x0b\x0c\x0e-\x1f\x7f-\x9f]/.test(reason)) return { error: "reason_invalid" };
  return { reason };
}

function kojoAdminAuthorized(request, env) {
  const secret = env.KOJO_ADMIN_TOKEN;
  if (!secret) return { configured: false, ok: false };
  // 严格解析：scheme 大小写不敏感、仅一个空格分隔、token 为非空白串；
  // 畸形头（Basic、缺 token、多段、尾部空格）一律 401，不做宽松截取。
  const raw = (request.headers.get("authorization") || "").trim();
  const match = raw.match(/^bearer[ \t]+(\S+)$/i);
  if (!match) return { configured: true, ok: false };
  const provided = new TextEncoder().encode(match[1]);
  const expected = new TextEncoder().encode(secret);
  if (provided.length !== expected.length) return { configured: true, ok: false };
  let diff = 0;
  for (let i = 0; i < provided.length; i++) diff |= provided[i] ^ expected[i];
  return { configured: true, ok: diff === 0 };
}

async function handleKojoTags(request, env, db, userKey, body) {
  const checked = validateKojoTagIds(body.targetKey, body.tagIds);
  if (checked.error) return kojoJson(checked.error, 400);
  const rate = await checkKojoTagRate(db, userKey);
  if (rate.limited) {
    return kojoJson("rate_limited", 429, { retryAfter: rate.retryAfter });
  }
  const tagIds = checked.tagIds;
  const now = Date.now();
  // 单 batch 事务（D1 batch 原子提交）：
  // 1) 清空该用户在本 target 的旧票；2) 写入整组新票（INSERT OR IGNORE 幂等）；
  // 3) 以 tag_votes 为唯一真相，先删该 target 全部计数，再按票 GROUP BY 重算。
  // 这样并发请求交错时不会出现双增/双减、计数为负或票与计数漂移；
  // 其他用户的票在重算 SELECT 中保留，零票标签的计数行被 DELETE 自然清除。
  const batch = [
    db.prepare("DELETE FROM tag_votes WHERE user_key = ? AND target_key = ?")
      .bind(userKey, body.targetKey),
  ];
  for (const id of tagIds) {
    batch.push(db.prepare(
      "INSERT OR IGNORE INTO tag_votes(user_key, target_key, tag_id, updated_at) VALUES(?,?,?,?)",
    ).bind(userKey, body.targetKey, id, now));
  }
  batch.push(db.prepare("DELETE FROM tag_counts WHERE target_key = ?").bind(body.targetKey));
  batch.push(db.prepare(
    `INSERT INTO tag_counts(target_key, tag_id, n)
     SELECT target_key, tag_id, COUNT(*) FROM tag_votes WHERE target_key = ? GROUP BY target_key, tag_id`,
  ).bind(body.targetKey));
  await db.batch(batch);
  return kojoJson("ok", 200, { ok: true, targetKey: body.targetKey, tagIds });
}

async function handleKojoReviewCreate(request, env, db, userKey, body) {
  if (!parseKojoTarget(body.targetKey)) return kojoJson("target_invalid", 400);
  if (!KOJO_UUID_RE.test(body.id || "")) return kojoJson("review_id_invalid", 400);
  if (typeof body.clientEventId !== "string" || !body.clientEventId.trim() || body.clientEventId.length > 128) {
    return kojoJson("client_event_invalid", 400);
  }
  const normalized = normalizeKojoReviewBody(body.body);
  if (normalized.error) return kojoJson(normalized.error, 400);
  // 幂等：同 id 或同 client_event_id 重试返回同一评价，不重复插行。
  const existing = await db.prepare(
    "SELECT id, user_key, status FROM reviews WHERE id = ? OR client_event_id = ?",
  ).bind(body.id, body.clientEventId).first();
  if (existing) {
    if (existing.user_key !== userKey) return kojoJson("id_conflict", 409);
    return kojoJson("ok", 200, { ok: true, id: existing.id, status: existing.status, duplicated: true });
  }
  const rate = await checkKojoReviewRate(db, userKey);
  if (rate.limited) return kojoJson("rate_limited", 429, { retryAfter: rate.retryAfter });
  const now = Date.now();
  try {
    await db.prepare(
      `INSERT INTO reviews(id, user_key, target_key, body, status, client_event_id, created_at, updated_at)
       VALUES(?,?,?,?, 'pending', ?, ?, ?)`,
    ).bind(body.id, userKey, body.targetKey, normalized.body, body.clientEventId, now, now).run();
  } catch (err) {
    // 并发唯一约束竞争：回查幂等结果，不把约束异常抛成 500。
    const race = await db.prepare(
      "SELECT id, user_key, status FROM reviews WHERE id = ? OR client_event_id = ?",
    ).bind(body.id, body.clientEventId).first();
    if (race && race.user_key === userKey) {
      return kojoJson("ok", 200, { ok: true, id: race.id, status: race.status, duplicated: true });
    }
    throw err;
  }
  return kojoJson("ok", 201, { ok: true, id: body.id, status: "pending" });
}

async function handleKojoReviewEdit(request, env, db, userKey, reviewId, body) {
  if (!KOJO_UUID_RE.test(reviewId)) return kojoJson("review_id_invalid", 400);
  const normalized = normalizeKojoReviewBody(body.body);
  if (normalized.error) return kojoJson(normalized.error, 400);
  const row = await db.prepare("SELECT user_key, status FROM reviews WHERE id = ?").bind(reviewId).first();
  if (!row) return kojoJson("review_not_found", 404);
  if (row.user_key !== userKey) return kojoJson("not_owner", 403);
  // deleted 是终态墓碑：编辑必须拒绝，否则会把已删除评价复活成 pending。
  if (row.status === "deleted") return kojoJson("review_not_found", 404);
  // 编辑一律退回 pending：旧公开副本立即不再进快照（快照只读 published）。
  await db.prepare(
    "UPDATE reviews SET body = ?, status = 'pending', updated_at = ? WHERE id = ? AND user_key = ? AND status <> 'deleted'",
  ).bind(normalized.body, Date.now(), reviewId, userKey).run();
  return kojoJson("ok", 200, { ok: true, id: reviewId, status: "pending" });
}

async function handleKojoReviewDelete(request, env, db, userKey, reviewId) {
  if (!KOJO_UUID_RE.test(reviewId)) return kojoJson("review_id_invalid", 400);
  const row = await db.prepare("SELECT user_key FROM reviews WHERE id = ?").bind(reviewId).first();
  if (!row) return kojoJson("review_not_found", 404);
  if (row.user_key !== userKey) return kojoJson("not_owner", 403);
  // 删除置 deleted 并清空正文，保留审计 id 与时间。
  await db.prepare(
    "UPDATE reviews SET status = 'deleted', body = '', updated_at = ? WHERE id = ? AND user_key = ?",
  ).bind(Date.now(), reviewId, userKey).run();
  return kojoJson("ok", 200, { ok: true, id: reviewId, status: "deleted" });
}

async function handleKojoReviewReport(request, env, db, userKey, reviewId, body) {
  if (!KOJO_UUID_RE.test(reviewId)) return kojoJson("review_id_invalid", 400);
  const normalizedReason = normalizeKojoReason(body.reason);
  if (normalizedReason.error) return kojoJson(normalizedReason.error, 400);
  const reason = normalizedReason.reason;
  const review = await db.prepare("SELECT id, user_key, status FROM reviews WHERE id = ?").bind(reviewId).first();
  if (!review) return kojoJson("review_not_found", 404);
  // deleted 是终态墓碑，不再接受举报（玩家侧等价于不存在）。
  if (review.status === "deleted") return kojoJson("review_not_found", 404);
  // 作者不能举报自己的评价。
  if (review.user_key === userKey) return kojoJson("report_self_not_allowed", 400);
  const existing = await db.prepare(
    "SELECT 1 AS one FROM review_reports WHERE review_id = ? AND reporter_key = ?",
  ).bind(reviewId, userKey).first();
  if (existing) return kojoJson("ok", 200, { ok: true, duplicated: true });
  // 原子限频：单条 INSERT...SELECT 仅在当日举报数 < 上限时写入，并发不会绕过；
  // changes=0 可能是限频或唯一约束竞争，后者回查去重，其余按 429。
  const now = Date.now();
  const dayStart = Date.UTC(new Date().getUTCFullYear(), new Date().getUTCMonth(), new Date().getUTCDate());
  let inserted;
  try {
    inserted = await db.prepare(
      `INSERT INTO review_reports(review_id, reporter_key, reason, created_at)
       SELECT ?, ?, ?, ?
       WHERE (SELECT COUNT(*) FROM review_reports WHERE reporter_key = ? AND created_at >= ?) < ?`,
    ).bind(reviewId, userKey, reason, now, userKey, dayStart, KOJO_REPORT_LIMIT_PER_DAY).run();
  } catch (_) {
    const race = await db.prepare(
      "SELECT 1 AS one FROM review_reports WHERE review_id = ? AND reporter_key = ?",
    ).bind(reviewId, userKey).first();
    if (race) return kojoJson("ok", 200, { ok: true, duplicated: true });
    throw _;
  }
  if (!inserted.meta || inserted.meta.changes === 0) {
    return kojoJson("rate_limited", 429, { retryAfter: kojoReportRetryAfter() });
  }
  const countRow = await db.prepare(
    "SELECT COUNT(*) AS n FROM review_reports WHERE review_id = ?",
  ).bind(reviewId).first();
  const reportCount = Number(countRow && countRow.n) || 0;
  let hidden = false;
  if (reportCount >= KOJO_REPORT_THRESHOLD && (review.status === "pending" || review.status === "published")) {
    await db.prepare(
      "UPDATE reviews SET status = 'hidden', updated_at = ? WHERE id = ? AND status IN ('pending','published')",
    ).bind(now, reviewId).run();
    hidden = true;
  }
  return kojoJson("ok", 200, { ok: true, hidden });
}

function kojoClampInt(value, min, max, fallback) {
  const n = Number(value);
  if (!Number.isFinite(n)) return fallback;
  return Math.min(max, Math.max(min, Math.floor(n)));
}

async function handleKojoAdminPending(env, db, url) {
  // 分页：默认 100、上限 200；offset 上限 100000，防止深翻页拖库。
  const limit = kojoClampInt(url.searchParams.get("limit"), 1, 200, 100);
  const offset = kojoClampInt(url.searchParams.get("offset"), 0, 100000, 0);
  const rows = await db.prepare(
    `SELECT id, target_key, body, status, created_at, updated_at, client_event_id
     FROM reviews WHERE status = 'pending' ORDER BY created_at ASC, id ASC LIMIT ? OFFSET ?`,
  ).bind(limit, offset).all();
  const totalRow = await db.prepare(
    "SELECT COUNT(*) AS n FROM reviews WHERE status = 'pending'",
  ).first();
  return new Response(JSON.stringify({
    reviews: rows.results || [],
    limit,
    offset,
    total: Number(totalRow && totalRow.n) || 0,
  }, null, 2), {
    status: 200,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", ...kojoCorsHeaders() },
  });
}

async function handleKojoAdminStatus(env, db, reviewId, body) {
  if (!KOJO_UUID_RE.test(reviewId)) return kojoJson("review_id_invalid", 400);
  const allowed = new Set(["published", "hidden", "pending", "deleted"]);
  if (!allowed.has(body.status)) return kojoJson("bad_status", 400);
  const row = await db.prepare("SELECT id, body, status FROM reviews WHERE id = ?").bind(reviewId).first();
  if (!row) return kojoJson("review_not_found", 404);
  if (body.status === "published" && !row.body) return kojoJson("empty_body", 400);
  // deleted 是终态：管理面也不能把它改回其它状态（防止空壳被复活）。
  if (row.status === "deleted" && body.status !== "deleted") return kojoJson("review_deleted", 409);
  let note = null;
  if (body.note !== undefined && body.note !== null) {
    if (typeof body.note !== "string" || [...body.note].length > 500) return kojoJson("note_invalid", 400);
    if (/[\x00-\x09\x0b\x0c\x0e-\x1f\x7f-\x9f]/.test(body.note)) return kojoJson("note_invalid", 400);
    note = body.note;
  }
  const now = Date.now();
  // 管理员置 deleted 时同步清空正文（与作者删除一致），快照只读 published 不会带出。
  await db.prepare(
    `UPDATE reviews SET status = ?, moderation_note = ?, updated_at = ?,
       body = CASE WHEN ? = 'deleted' THEN '' ELSE body END
     WHERE id = ?`,
  ).bind(body.status, note, now, body.status, reviewId).run();
  return kojoJson("ok", 200, { ok: true, id: reviewId, status: body.status });
}

async function handleKojoFeedback(request, env, url) {
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: kojoCorsHeaders() });
  }
  const path = url.pathname;

  // 管理接口：Bearer 令牌 + D1；缺 secret 回 503（不暴露其它面）。
  if (path === "/kojo/feedback/admin/pending" && request.method === "GET") {
    if (!env.KOJO_DB) return kojoJson("feedback_unavailable", 503);
    const auth = kojoAdminAuthorized(request, env);
    if (!auth.configured) return kojoJson("admin_not_configured", 503);
    if (!auth.ok) return kojoJson("unauthorized", 401);
    try {
      return await handleKojoAdminPending(env, env.KOJO_DB, url);
    } catch (err) {
      kojoLog("admin_pending_failed", 500);
      return kojoJson("feedback_unavailable", 500);
    }
  }
  const adminStatus = path.match(/^\/kojo\/feedback\/admin\/reviews\/([^/]+)\/status$/);
  if (adminStatus && request.method === "POST") {
    if (!env.KOJO_DB) return kojoJson("feedback_unavailable", 503);
    const auth = kojoAdminAuthorized(request, env);
    if (!auth.configured) return kojoJson("admin_not_configured", 503);
    if (!auth.ok) return kojoJson("unauthorized", 401);
    const parsed = await readKojoJson(request);
    if (parsed.error) return kojoJson(parsed.error, parsed.error === "body_too_large" ? 413 : 400);
    try {
      return await handleKojoAdminStatus(env, env.KOJO_DB, adminStatus[1], parsed.value);
    } catch (err) {
      kojoLog("admin_status_failed", 500);
      return kojoJson("feedback_unavailable", 500);
    }
  }

  // 公开写接口：只接受 PUT/POST，且必须有 D1 与 HMAC 盐。
  if (request.method !== "PUT" && request.method !== "POST") {
    return kojoJson("method_not_allowed", 405);
  }
  if (!env.KOJO_DB) return kojoJson("feedback_unavailable", 503);
  if (!env.KOJO_ID_SALT) return kojoJson("feedback_not_configured", 503);
  const db = env.KOJO_DB;
  const enabled = await kojoWritesEnabled(env, db);
  if (!enabled) return kojoJson("feedback_disabled", 503);

  const parsed = await readKojoJson(request);
  if (parsed.error) return kojoJson(parsed.error, parsed.error === "body_too_large" ? 413 : 400);
  const body = parsed.value;
  if (body.schemaVersion !== KOJO_FEEDBACK_SCHEMA_VERSION) return kojoJson("bad_schema", 400);
  if (typeof body.installId !== "string" || !KOJO_INSTALL_ID_RE.test(body.installId)) {
    return kojoJson("bad_install_id", 400);
  }
  const userKey = await kojoUserKey(env.KOJO_ID_SALT, body.installId);

  try {
    if (path === "/kojo/feedback/tags" && request.method === "PUT") {
      return await handleKojoTags(request, env, db, userKey, body);
    }
    if (path === "/kojo/feedback/reviews" && request.method === "POST") {
      return await handleKojoReviewCreate(request, env, db, userKey, body);
    }
    const editMatch = path.match(/^\/kojo\/feedback\/reviews\/([^/]+)\/edit$/);
    if (editMatch && request.method === "POST") {
      return await handleKojoReviewEdit(request, env, db, userKey, editMatch[1], body);
    }
    const deleteMatch = path.match(/^\/kojo\/feedback\/reviews\/([^/]+)\/delete$/);
    if (deleteMatch && request.method === "POST") {
      return await handleKojoReviewDelete(request, env, db, userKey, deleteMatch[1]);
    }
    const reportMatch = path.match(/^\/kojo\/feedback\/reviews\/([^/]+)\/report$/);
    if (reportMatch && request.method === "POST") {
      return await handleKojoReviewReport(request, env, db, userKey, reportMatch[1], body);
    }
    return kojoJson("not_found", 404);
  } catch (_) {
    // 细节只进日志：固定 code 与状态，不记 err.message（D1 错误可能含绑定参数），更不含 body/installId。
    kojoLog("write_failed", 500);
    return kojoJson("feedback_unavailable", 500);
  }
}

/**
 * Cron 聚合快照（P9-2，DESIGN.md §22.4/§22.5）：只读 tag_counts 与 published 评价（走索引），
 * 拼装后先校验 schema 与 512KB 硬上限，再一次 R2 PUT 原子覆盖；失败保留旧对象、不静默截断。
 * 开关关闭时仍构建并发布 enabled:false 快照（客户端据此隐藏投稿入口），写接口继续 503、管理面不受影响。
 * 乱序保护：PUT 前读旧对象 generatedAt，旧快照更新（重叠/重试）时跳过，避免后写覆盖新快照。
 */
async function buildKojoFeedbackSnapshot(env) {
  const db = env.KOJO_DB;
  if (!db) return { ok: false, reason: "no_db" };
  let metaDisabled = false;
  try {
    const metaRow = await db.prepare("SELECT value FROM meta WHERE key = ?").bind("enabled").first();
    metaDisabled = !!(metaRow && metaRow.value === "false");
  } catch (_) {
    // meta 表缺失不阻断空库构建。
  }
  const enabled = env.KOJO_FEEDBACK_ENABLED !== "false" && !metaDisabled;

  const tagRows = await db.prepare("SELECT target_key, tag_id, n FROM tag_counts WHERE n > 0").all();
  const totalRows = await db.prepare(
    "SELECT target_key, COUNT(*) AS n FROM reviews WHERE status = 'published' GROUP BY target_key",
  ).all();
  // 窗口函数每目标取最新 5 条；测试桩不支持窗口函数时返回全部 published，JS 侧再 slice 兜底。
  const reviewRows = await db.prepare(
    `SELECT id, target_key, body, created_at FROM (
       SELECT id, target_key, body, created_at,
         ROW_NUMBER() OVER (PARTITION BY target_key ORDER BY created_at DESC, id DESC) AS rn
       FROM reviews WHERE status = 'published'
     ) WHERE rn <= 5`,
  ).all();

  const targets = {};
  const ensureTarget = (key) => {
    if (!targets[key]) targets[key] = { tags: [], reviewTotal: 0, reviews: [] };
    return targets[key];
  };
  for (const row of tagRows.results || []) {
    ensureTarget(row.target_key).tags.push({ id: row.tag_id, n: Number(row.n) || 0 });
  }
  for (const row of totalRows.results || []) {
    ensureTarget(row.target_key).reviewTotal = Number(row.n) || 0;
  }
  const reviewsByTarget = new Map();
  for (const row of reviewRows.results || []) {
    if (!reviewsByTarget.has(row.target_key)) reviewsByTarget.set(row.target_key, []);
    const list = reviewsByTarget.get(row.target_key);
    if (list.length < 5) {
      list.push({ id: row.id, body: row.body, createdAt: Number(row.created_at) });
    }
  }
  for (const [key, reviews] of reviewsByTarget) {
    ensureTarget(key).reviews = reviews;
  }
  for (const target of Object.values(targets)) {
    target.tags.sort((a, b) => b.n - a.n || a.id.localeCompare(b.id));
  }

  const snapshot = {
    schemaVersion: KOJO_FEEDBACK_SCHEMA_VERSION,
    vocabVersion: KOJO_FEEDBACK_VOCAB_VERSION,
    generatedAt: new Date().toISOString(),
    enabled,
    targets,
  };
  const bytes = new TextEncoder().encode(JSON.stringify(snapshot)).length;
  const maxBytes = Number(env.KOJO_MAX_SNAPSHOT_BYTES) || KOJO_MAX_SNAPSHOT_BYTES;
  if (bytes > maxBytes) {
    // 超限：不 PUT，旧 R2 对象原样保留；不静默截断评价。
    console.error(`[kojo-feedback] snapshot too large: ${bytes} > ${maxBytes}; previous object kept`);
    return { ok: false, reason: "too_large", bytes, maxBytes };
  }
  // 乱序/重叠保护：旧对象 generatedAt 不早于本次构建则跳过（ISO UTC 字符串字典序即时间序）。
  try {
    const existing = await env.TELEMETRY.get(KOJO_SNAPSHOT_KEY);
    if (existing) {
      const old = JSON.parse(await existing.text());
      if (old && typeof old.generatedAt === "string" && old.generatedAt >= snapshot.generatedAt) {
        return { ok: true, skipped: "stale", bytes, targets: Object.keys(targets).length, enabled };
      }
    }
  } catch (_) {
    // 旧对象缺失/损坏/读取失败：不阻断本次覆盖。
  }
  await env.TELEMETRY.put(KOJO_SNAPSHOT_KEY, JSON.stringify(snapshot), {
    httpMetadata: { contentType: "application/json; charset=utf-8" },
  });
  return { ok: true, bytes, targets: Object.keys(targets).length, enabled };
}

/**
 * 统计对账（Cron `17 * * * *`）：读面只信 D1，所以 D1 必须能自动追上 R2 不可变账本。
 *
 * - 每小时：对账今天 + 昨天的活跃。先比 site_daily.dau 与 R2 active/<day>/ 的键数，
 *   相等就零额外读、零写（健康态常态）；不等才拉 D1 ids 做差集，缺的 id 读 player/<id> 的
 *   body 取真实首登日，batch INSERT OR IGNORE 进 site_players + site_active（触发器把
 *   site_daily / site_totals 一并修正）。
 * - 每天一轮（UTC 0 点后的第一轮，即 00:17 UTC）：对账玩家总数。先比 site_totals.players
 *   与 R2 player/ 的键数，不等才差集补齐 site_players；首登日在 retained_from 之后（有可信
 *   日活账本的区间）才连带补 site_active(first_day, id)，早于 retained_from 的日子不伪造
 *   部分 dau、也不把 retained_from 往前拽。
 * - 子请求预算（免费档 50/次）：列表 ≤ 6 + 12 页，D1 读 ≤ 5 次，补洞 ≤ 20 条（每条 1 次
 *   R2 get），batch ≤ 3 次，最坏 ~47；正常态只有 2~7 次 list + 1 行 D1 读。
 * - 只增不删：D1 比 R2 多（只可能是 R2 active/ 到了 21 天生命周期）只告警，不回删。
 */
async function runBatched(db, stmts) {
  for (let i = 0; i < stmts.length; i += RECONCILE_D1_BATCH_SIZE) {
    await db.batch(stmts.slice(i, i + RECONCILE_D1_BATCH_SIZE));
  }
}

async function reconcileActiveDay(bucket, db, day, budget) {
  const prefix = `${ACTIVE_PREFIX}${day}/`;
  const listed = await listObjectKeys(bucket, prefix, RECONCILE_ACTIVE_MAX_PAGES);
  if (listed.truncated) {
    console.warn(`[reconcile] active/${day} 超过 ${RECONCILE_ACTIVE_MAX_PAGES} 页，本轮跳过`);
    return { repaired: 0, playersPending: false };
  }
  const r2Ids = new Set();
  for (const key of listed.keys) {
    const id = key.slice(prefix.length);
    if (PLAYER_ID_RE.test(id)) r2Ids.add(id);
  }
  const dayRow = await db.prepare("SELECT dau FROM site_daily WHERE day = ?").bind(day).first();
  const d1Dau = dayRow ? Number(dayRow.dau) || 0 : 0;
  if (d1Dau === r2Ids.size) return { repaired: 0, playersPending: false };
  const rows = (await db.prepare("SELECT id FROM site_active WHERE day = ?").bind(day).all()).results || [];
  const d1Ids = new Set(rows.map((row) => row.id));
  const missing = [];
  for (const id of r2Ids) {
    if (!d1Ids.has(id)) missing.push(id);
  }
  if (missing.length === 0) {
    console.warn(
      `[reconcile] active/${day} 无缺失 id 可补（site_daily.dau=${d1Dau}、R2=${r2Ids.size}、D1 行=${d1Ids.size}），只告警不删除`,
    );
    return { repaired: 0, playersPending: false };
  }
  const activeTodo = missing.slice(0, RECONCILE_ACTIVE_MAX_REPAIRS_PER_RUN);
  // 活跃补齐不再逐条读 player/<id>：先一次性拿 D1 已有玩家 id，缺失玩家（只有新玩家）才受
  // 共享 R2 get 预算约束；超预算的把 site_active 先补上并置 pending，下一轮由玩家对账补
  // site_players（宁可晚一轮恢复总数，也不为读 body 把一次 Cron 的子请求打爆）。
  const d1Players = (await db.prepare("SELECT id FROM site_players").all()).results || [];
  const d1PlayerIds = new Set(d1Players.map((row) => row.id));
  const candidateIds = activeTodo.filter((id) => !d1PlayerIds.has(id));
  const inspectCount = Math.min(candidateIds.length, budget.left);
  budget.left -= inspectCount;
  const playersPending = candidateIds.length > inspectCount;
  const firstDayById = new Map();
  for (const id of candidateIds.slice(0, inspectCount)) {
    firstDayById.set(id, await readFirstDayFromLedger(bucket, id, day, db));
  }
  const stmts = [];
  for (const id of activeTodo) {
    const firstDay = firstDayById.get(id);
    if (firstDay) {
      stmts.push(db.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)").bind(id, firstDay));
    }
    stmts.push(db.prepare("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)").bind(day, id));
  }
  await runBatched(db, stmts);
  console.log(
    `[reconcile] active/${day} 补齐 ${activeTodo.length}/${missing.length} 个活跃 id（顺带玩家 ${firstDayById.size}）` +
    (playersPending ? "；余下缺 players 行的玩家待下一轮对账" : ""),
  );
  return { repaired: activeTodo.length, playersPending };
}

async function reconcilePlayers(bucket, db, today, budget) {
  const listed = await listObjectKeys(bucket, PLAYER_PREFIX, RECONCILE_PLAYER_MAX_PAGES);
  if (listed.truncated) {
    console.warn(`[reconcile] player/ 超过 ${RECONCILE_PLAYER_MAX_PAGES} 页，本轮跳过`);
    return { repaired: 0, remaining: 0 };
  }
  const r2Ids = new Set();
  for (const key of listed.keys) {
    const id = key.slice(PLAYER_PREFIX.length);
    if (PLAYER_ID_RE.test(id)) r2Ids.add(id);
  }
  const totalRow = await db.prepare("SELECT value FROM site_totals WHERE key = 'players'").first();
  const d1Total = totalRow ? Number(totalRow.value) || 0 : 0;
  if (d1Total === r2Ids.size) return { repaired: 0, remaining: 0 };
  const rows = (await db.prepare("SELECT id FROM site_players").all()).results || [];
  const d1Ids = new Set(rows.map((row) => row.id));
  const missing = [];
  for (const id of r2Ids) {
    if (!d1Ids.has(id)) missing.push(id);
  }
  if (missing.length === 0) {
    console.warn(
      `[reconcile] site_players 无缺失 id 可补（site_totals.players=${d1Total}、R2=${r2Ids.size}、D1 行=${d1Ids.size}），只告警不删除`,
    );
    return { repaired: 0, remaining: 0 };
  }
  const todo = missing.slice(0, budget.left);
  budget.left -= todo.length;
  const remaining = missing.length - todo.length;
  if (todo.length === 0) return { repaired: 0, remaining };
  const retainedRow = await db.prepare("SELECT MIN(day) AS d FROM site_daily WHERE dau > 0").first();
  const retainedFrom = retainedRow && retainedRow.d ? retainedRow.d : null;
  const stmts = [];
  for (const id of todo) {
    const firstDay = await readFirstDayFromLedger(bucket, id, today, db);
    stmts.push(db.prepare("INSERT OR IGNORE INTO site_players (id, first_day) VALUES (?, ?)").bind(id, firstDay));
    // 首登日在可信日活区间内才补首日活跃行（首登日必活跃过一次）；retained_from 之前的
    // 日子没有完整 dau 账本，补进去只会造出半截日活并把 retained_from 提前。
    if (retainedFrom !== null && firstDay >= retainedFrom) {
      stmts.push(db.prepare("INSERT OR IGNORE INTO site_active (day, id) VALUES (?, ?)").bind(firstDay, id));
    }
  }
  await runBatched(db, stmts);
  console.log(`[reconcile] site_players 补齐 ${todo.length}/${missing.length} 名玩家` + (remaining ? `（余 ${remaining} 下一轮）` : ""));
  return { repaired: todo.length, remaining };
}

/**
 * 对账访客/下载人去重表（R2 site/visitor|download 是账本，D1 是去重物化表）。
 * D1 写失败被 best-effort 吞掉时，R2 键仍在；这里按键数差做差集补齐，共享补洞预算。
 * 只增不删；列举被截断本轮跳过，D1 多于 R2 只告警。
 */
async function reconcileSiteSet(bucket, db, today, budget, { prefix, table, totalKey, label }) {
  const listed = await listObjectKeys(bucket, prefix, RECONCILE_SITE_MAX_PAGES);
  if (listed.truncated) {
    console.warn(`[reconcile] ${prefix} 超过 ${RECONCILE_SITE_MAX_PAGES} 页，本轮跳过`);
    return 0;
  }
  const r2Ids = new Set();
  for (const key of listed.keys) {
    const id = key.slice(prefix.length);
    if (SITE_ID_RE.test(id)) r2Ids.add(id);
  }
  const totalRow = await db.prepare("SELECT value FROM site_totals WHERE key = ?").bind(totalKey).first();
  const d1Total = totalRow ? Number(totalRow.value) || 0 : 0;
  if (d1Total === r2Ids.size) return 0;
  const rows = (await db.prepare(`SELECT id FROM ${table}`).all()).results || [];
  const d1Ids = new Set(rows.map((row) => row.id));
  const missing = [];
  for (const id of r2Ids) {
    if (!d1Ids.has(id)) missing.push(id);
  }
  if (missing.length === 0) {
    console.warn(
      `[reconcile] ${label} 无缺失 id 可补（site_totals.${totalKey}=${d1Total}、R2=${r2Ids.size}、D1 行=${d1Ids.size}），只告警不删除`,
    );
    return 0;
  }
  const todo = missing.slice(0, budget.left);
  budget.left -= todo.length;
  if (todo.length === 0) return 0;
  const stmts = [];
  for (const id of todo) {
    const text = await r2Text(await bucket.get(prefix + id));
    const bodyDay = typeof text === "string" ? text.trim() : "";
    const firstDay = DAY_RE.test(bodyDay) ? bodyDay : today;
    if (!DAY_RE.test(bodyDay)) {
      console.warn(`[reconcile] ${label} ${id} 的首见日期缺失/损坏，回退记入 ${today}`);
    }
    stmts.push(db.prepare(`INSERT OR IGNORE INTO ${table} (id, first_day) VALUES (?, ?)`).bind(id, firstDay));
  }
  await db.batch(stmts);
  console.log(`[reconcile] ${label} 补齐 ${todo.length}/${missing.length} 个 id`);
  return todo.length;
}

async function reconcileSiteCounters(env, now = new Date()) {
  if (!env.TELEMETRY || !env.TELEMETRY_DB) {
    console.error("[reconcile] TELEMETRY / TELEMETRY_DB 未绑定，本轮跳过");
    return { activeRepaired: 0, playersRepaired: 0, siteRepaired: 0, ranPlayers: false, pendingPlayers: false };
  }
  const bucket = env.TELEMETRY;
  const db = env.TELEMETRY_DB;
  const budget = { left: RECONCILE_MAX_REPAIRS_PER_RUN };
  const today = now.toISOString().slice(0, 10);
  const yesterday = new Date(now.getTime() - 24 * 60 * 60 * 1000).toISOString().slice(0, 10);
  const markerExisted = (await bucket.head(PLAYER_RECONCILE_PENDING_KEY)) !== null;
  let activeRepaired = 0;
  let pendingFromActive = false;
  for (const day of [yesterday, today]) {
    const result = await reconcileActiveDay(bucket, db, day, budget);
    activeRepaired += result.repaired;
    if (result.playersPending) pendingFromActive = true;
  }
  let playersRepaired = 0;
  let pendingRemaining = false;
  const isUtcZero = now.getUTCHours() === 0;
  const ranPlayers = isUtcZero || markerExisted;
  if (ranPlayers) {
    const result = await reconcilePlayers(bucket, db, today, budget);
    playersRepaired = result.repaired;
    pendingRemaining = result.remaining > 0;
    try {
      if (pendingRemaining) {
        await bucket.put(PLAYER_RECONCILE_PENDING_KEY, String(result.remaining));
      } else if (markerExisted) {
        await bucket.delete(PLAYER_RECONCILE_PENDING_KEY);
      }
    } catch (err) {
      console.warn(`[reconcile] 玩家对账 pending 标记写入/删除失败：${err && err.message ? err.message : "unknown"}`);
    }
  } else if (pendingFromActive) {
    try {
      await bucket.put(PLAYER_RECONCILE_PENDING_KEY, "pending");
    } catch (err) {
      console.warn(`[reconcile] 玩家对账 pending 标记写入失败：${err && err.message ? err.message : "unknown"}`);
    }
  }
  let siteRepaired = 0;
  // 重负载轮（UTC0 / 玩家对账 pending / 活跃补齐）跳过访客下载对账，给 50 子请求上限留余量；
  // 下一正常小时自动恢复，R2 账本键仍在。
  if (!isUtcZero && !markerExisted && !pendingFromActive && !pendingRemaining) {
    siteRepaired += await reconcileSiteSet(bucket, db, today, budget, {
      prefix: SITE_VISITOR_PREFIX,
      table: "site_visitors",
      totalKey: "visitors",
      label: "site_visitors",
    });
    siteRepaired += await reconcileSiteSet(bucket, db, today, budget, {
      prefix: SITE_DOWNLOAD_PREFIX,
      table: "site_downloaders",
      totalKey: "downloaders",
      label: "site_downloaders",
    });
  }
  return {
    activeRepaired,
    playersRepaired,
    siteRepaired,
    ranPlayers: ranPlayers || pendingFromActive,
    pendingPlayers: pendingRemaining || pendingFromActive,
  };
}

/**
 * 自愈检查 0004 迁移的 site_active(id) 索引：D1 免费日额度重置后，下一次 Cron 自动补建，
 * 避免依赖人工在重置瞬间执行 DDL。索引已在时只做一次 sqlite_master 只读检查，不产生写。
 */
async function ensureSiteActiveIdIndex(env) {
  if (!env.TELEMETRY_DB) return false;
  const row = await env.TELEMETRY_DB.prepare(
    "SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'idx_site_active_id'",
  ).first();
  if (row && row.name === "idx_site_active_id") return false;
  await env.TELEMETRY_DB.prepare(
    "CREATE INDEX IF NOT EXISTS idx_site_active_id ON site_active(id)",
  ).run();
  console.log("[reconcile] 已补建 idx_site_active_id 索引");
  return true;
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);

    // ---- 更新面（公开只读，从 R2 取产物，不检查令牌）-----------------------
    // 铁律：这一支绝不能碰 env.REPORTS。统计面在 R2 桶里另有 player/ 与 active/
    // 账本前缀，更新面明确拒收（见 handleUpdates）。整个分支只读 R2，且排在
    // REPORT_TOKEN 与 REPORTS 绑定检查之前 —— KV 整个挂掉也拦不住玩家下 APK。
    if (url.pathname.startsWith("/updates/")) {
      return handleUpdates(request, env, url);
    }

    // ---- 市场/素材镜像不在本 Worker：/market/* 与 /vault/* 均由 eratw-updates 提供，
    // 遥测面只保留 /report、/players、/site/*、/funnel-stats 等统计入口。----

    // ---- 口上资源标签与评价（公开写接口 + 管理接口，排在 REPORT_TOKEN 之前）----
    // 不复用 REPORT_TOKEN：匿名 installId + HMAC userKey；管理面用独立 KOJO_ADMIN_TOKEN。
    // 读快照走既有 /updates/kojo/feedback.v1.json（handleUpdates 直读 R2）。
    if (url.pathname === "/kojo/feedback" || url.pathname.startsWith("/kojo/feedback/")) {
      return handleKojoFeedback(request, env, url);
    }

    // ---- 统计面（公开只读，只回总数，不检查令牌）----------------------------
    // 排在令牌检查之前：徽章要能被 shields.io / GitHub camo 匿名拉取。
    if (url.pathname === "/players" || url.pathname === "/players/raw") {
      return handlePlayers(request, env, url);
    }

    // ---- 站点统计面（介绍页用；公开读写，读面 = D1 计数器 + R2 rollup/峰值）----
    // 写入只收白名单来源的匿名事件；读取只回聚合值，边缘缓存 300 秒。
    if (url.pathname === "/site/hit") {
      return handleSiteHit(request, env);
    }
    if (url.pathname === "/site/stats") {
      return handleSiteStats(request, env, url, ctx);
    }

    // ---- 上报面 + 判读面（都要令牌）----------------------------------------
    if (!env.REPORT_TOKEN) {
      return json({ error: "REPORT_TOKEN 未配置：wrangler secret put REPORT_TOKEN" }, 500);
    }
    // REPORTS 绑定检查**故意不在这里**：player-presence 登记只写 R2 账本 + D1 计数器，
    // 不该被 KV 绑定状态或 KV 当日额度卡住。检查延后到真正需要 KV 的分支（presence 之后的
    // 漏斗/报告、查看面、reindex），统计面因此与 KV 完全解耦。

    // ---- 写入面 ----------------------------------------------------------
    if (request.method === "POST" && url.pathname === "/report") {
      if (readToken(request, url) !== env.REPORT_TOKEN) return json({ error: "token 不符" }, 403);
      const body = await request.text();
      if (!body) return json({ error: "空 body" }, 400);
      if (body.length > MAX_BODY_BYTES) return json({ error: "body 超过 512KB" }, 413);
      // 匿名玩家登记与错误报告共用本端点：同样排在 MARKER 检查之前。
      // 与漏斗分开判，是因为登记只带一个 id，没有 events 数组，也不该被聚成事件计数。
      const presence = parsePresence(body);
      if (presence) {
        if (presence.id === null) {
          return json({ error: "player-presence 的 id 必须是 64 位小写十六进制" }, 400);
        }
        if (!env.TELEMETRY) {
          return json({ error: "TELEMETRY R2 未绑定：检查 wrangler.toml [[r2_buckets]]" }, 503);
        }
        if (!env.TELEMETRY_DB) {
          return json({ error: "TELEMETRY_DB D1 未绑定：检查 wrangler.toml [[d1_databases]]" }, 503);
        }
        try {
          // R2 账本先写、D1 视图后写；KV 一次都不碰，也不受 KV 当日写额度影响。
          const registered = await registerPresence(env.TELEMETRY, presence.id, env.TELEMETRY_DB);
          return json({ ok: true, kind: PRESENCE_KIND, new: registered.isNew, day: registered.day }, 200);
        } catch (err) {
          // R2 或 D1 写入失败都回 503：客户端只在 2xx 记时间戳，下次冷启/回前台重试，不做即时重试风暴；
          // 账本在 R2，已漏掉的 D1 行由每小时 Cron 对账补齐。
          console.error(`[site] presence 登记失败：${err && err.message ? err.message : "unknown"}`);
          return json({ error: "统计写入暂时不可用（R2/D1），登记未入库，下次冷启再试" }, 503);
        }
      }
      // 更新漏斗与错误报告共用本端点：带 kind 标签的 JSON 批在这里分流聚合，
      // 必须排在 MARKER 检查之前（漏斗 body 是 JSON，不含报告标记）。
      // 漏斗走 D1，不依赖 REPORTS KV，也不受 KV 当日写额度影响。
      const funnel = parseFunnel(body);
      if (funnel) {
        const counted = await aggregateFunnel(env.TELEMETRY_DB, funnel, env.TELEMETRY);
        return json({ ok: true, counted }, 200);
      }
      // 从这里往下才是错误报告，需要 REPORTS KV。
      if (!env.REPORTS) {
        return json({ error: "REPORTS KV 未绑定：见 wrangler.toml" }, 500);
      }
      if (!body.includes(REPORT_MARKER)) return json({ error: "不是 eratw 错误报告" }, 400);
      // 正文键 = eratw/<ISO日期>/<毫秒>-<净化后的报告名>：字典序即时间序，list 直接翻最新。
      // 报告名只进键名、不进指纹：同一份文件重发时它是秒级避让过的，每次都不同。
      const rawName = request.headers.get("X-Eratw-Report-Name") || "";
      const safeName = rawName.replace(/[^\w.-]/g, "").slice(0, 80) || `report-${Date.now()}.txt`;
      const uploadMs = Date.now();
      const key = `${RAW_PREFIX}${new Date(uploadMs).toISOString().slice(0, 10)}/${uploadMs}-${safeName}`;

      const read = await readUploadReport(body);
      // 计数真相先落：不可变键，读改写与并发都动不到它。occ 写失败也要把正文存下去（不丢报告）。
      let existingIndex = null;
      try {
        await env.REPORTS.put(occurrenceKeyOf(read, uploadMs), OCC_VALUE);
        existingIndex = await env.REPORTS.get(INDEX_PREFIX + read.fp);
      } catch (err) {
        existingIndex = null;
      }
      if (existingIndex !== null) {
        // 重复上传：正文不再落第二份，只补标签 + 把 idx 计数 +1，然后照样回 204。
        // 索引读不出正文键（损坏）就退回新内容分支：宁可双份，不许丢。
        const counted = await countDuplicate(env, read).catch(() => false);
        if (counted) {
          await writeLabel(env, read).catch(() => {});
          return new Response(null, {
            status: 204,
            headers: {
              "X-Eratw-Fingerprint": read.fp.slice(0, CODE_CHARS),
              "X-Eratw-Duplicate": "1",
            },
          });
        }
      }
      try {
        await env.REPORTS.put(key, body);
      } catch (err) {
        // 正文没存下去就是**丢了这份报告**：回 5xx 让 App 侧留着文件下次补发，不许咽成 2xx。
        return json({ error: "KV 写入失败，报告未入库（客户端请重试）" }, 500);
      }
      await writeIndex(env, read, key).catch(() => {});
      await writeLabel(env, read).catch(() => {});
      return new Response(null, {
        status: 204,
        headers: {
          "X-Eratw-Fingerprint": read.fp.slice(0, CODE_CHARS),
          "X-Eratw-Duplicate": "0",
        },
      });
    }

    // ---- 查看面（GET，都要令牌） ------------------------------------------
    if (request.method === "GET") {
      if (readToken(request, url) !== env.REPORT_TOKEN) return json({ error: "token 不符" }, 403);
      if (!env.REPORTS) {
        return json({ error: "REPORTS KV 未绑定：见 wrangler.toml" }, 500);
      }

      if (url.pathname === "/reports") {
        // KV list 按字典序升序；为取「最新 LIST_LIMIT」，有游标就继续翻（上限 10 页，
        // 每页 1000 键 ⇒ 1 万条以内都能取到；超出时仍按字典序保留最后 1000 条）。
        // 去重版上线后这里只出**去重后的正文键**，条数不再等于上报数（上报数看 /stats）。
        const names = [];
        let cursor;
        for (let page = 0; page < 10; page++) {
          const list = await env.REPORTS.list({ prefix: RAW_PREFIX, cursor });
          for (const k of list.keys) names.push(k.name);
          if (list.list_complete) break;
          cursor = list.cursor;
        }
        const latest = names.slice(-LIST_LIMIT).reverse();
        return json({ count: latest.length, reports: latest });
      }

      // 只读聚合出口：D1 funnel_counts 按日聚成 { 日: { 事件: 计数 } }。
      // 与 /reports 不同，不再扫描 KV 键；D1 强一致读，翻页上限问题一并消失。
      if (url.pathname === "/funnel-stats") {
        if (!env.TELEMETRY_DB) {
          return json({ error: "TELEMETRY_DB 未绑定：见 wrangler.toml" }, 503);
        }
        let rows;
        try {
          const res = await env.TELEMETRY_DB.prepare(
            `SELECT day, name, count FROM ${FUNNEL_TABLE} ORDER BY day ASC, name ASC`,
          ).all();
          rows = res.results || [];
        } catch (err) {
          console.error(`[funnel] D1 读取失败：${err && err.message ? err.message : "unknown"}`);
          return json({ error: "漏斗统计暂时不可用" }, 503);
        }
        const days = {};
        for (const row of rows) {
          const day = row.day;
          const name = row.name;
          const n = Number(row.count) || 0;
          if (!days[day]) days[day] = {};
          days[day][name] = (days[day][name] || 0) + n;
        }
        return json({ kind: FUNNEL_KIND, days }, 200);
      }
      if (url.pathname === "/stats") return handleStats(env, url);
      if (url.pathname.startsWith("/sample/")) return handleSample(env, url);

      if (url.pathname.startsWith("/report/")) {
        let key;
        try {
          key = decodeURIComponent(url.pathname.slice("/report/".length));
        } catch {
          // 同 /updates/：畸形百分号编码是客户端坏 URL，回 400 而不是未捕获的 500。
          return json({ error: "报告键名不是合法的 URL 编码" }, 400);
        }
        if (!key) return json({ error: "报告键名不能为空" }, 400);
        const text = await env.REPORTS.get(key);
        if (text === null) return json({ error: "报告不存在" }, 404);
        return new Response(text, {
          status: 200,
          headers: {
            "content-type": "text/plain; charset=utf-8",
            "content-disposition": `attachment; filename="${key.split("/").pop()}"`,
          },
        });
      }

      return json({
        ok: true,
        usage: {
          上报: "POST /report（头 X-Eratw-Token，body=报告全文）",
          清单: "GET /reports?token=<值>（去重后的正文键；条数不等于上报数）",
          聚合: "GET /stats?token=<值>（签名簇 × 版本 × 机型数 + 无签名/退化桶，不拉正文）",
          样张: "GET /sample/<指纹 64 位>?token=<值>（按指纹取该内容的首份正文）",
          原文: "GET /report/<键名>?token=<值>",
          漏斗统计: "GET /funnel-stats?token=<值>",
          回填: "POST /reindex?token=<值>&limit=200[&cursor=<next_cursor>]（历史正文补进聚合索引，幂等）",
          更新: "GET /updates/<file>（公开只读，支持 Range）",
          玩家数: "GET /players（公开，shields.io endpoint 徽章；?metric=active 是今日活跃；读 D1 计数器，不占 KV 额度）",
          玩家数原始读数: "GET /players/raw（公开，累计 + 今日活跃 + 生成时刻；GitHub Actions 定时取数走这一条）",
          站点统计: "GET /site/stats（公开，浏览/下载去重 + 玩家/日活聚合；D1 计数器 + R2 rollup，边缘缓存 300 秒）",
          站点计数: "POST /site/hit（公开，body {kind:view|download,id:<32 位十六进制>}；只收 traesite.cn 来源）",
        },
      });
    }

    if (request.method === "POST" && url.pathname === "/reindex") {
      if (readToken(request, url) !== env.REPORT_TOKEN) return json({ error: "token 不符" }, 403);
      if (!env.REPORTS) {
        return json({ error: "REPORTS KV 未绑定：见 wrangler.toml" }, 500);
      }
      return handleReindex(env, url);
    }

    return json({ error: "not found" }, 404);
  },

  // Cron Trigger（wrangler.toml [triggers] crons = ["17 * * * *"]）：
  // 统计对账（今天+昨天活跃每小时；玩家总数每天一轮）。口上快照 Cron 已随 2026-12-18
  // 拆分迁到 baka-launcher-content Worker，只有遗留绑定 KOJO_DB 仍存在时才在本 Worker 构建。
  async scheduled(event, env, ctx) {
    if (env.KOJO_DB) {
      try {
        const result = await buildKojoFeedbackSnapshot(env);
        if (result.ok) {
          console.log(`[kojo-feedback] snapshot ${result.skipped ? `skipped(${result.skipped})` : "built"}: ${result.bytes} B, ${result.targets} targets, enabled=${result.enabled}`);
        } else {
          console.warn(`[kojo-feedback] snapshot skipped: ${result.reason}`);
        }
      } catch (err) {
        // Cron 失败不抛未捕获异常；旧 R2 对象保留，下一轮重试。
        console.error("[kojo-feedback] scheduled build failed; previous snapshot kept", err && err.message ? String(err.message).slice(0, 120) : "");
      }
    }
    const now = Number.isFinite(event && event.scheduledTime) ? new Date(event.scheduledTime) : new Date();
    try {
      await ensureSiteActiveIdIndex(env);
    } catch (err) {
      // D1 日额度被拦截时这里也会失败（如 code 7500）；下一轮重置后自动重试，不影响其余统计对账。
      console.warn("[reconcile] idx_site_active_id 自检失败（下一轮重试）", err && err.message ? String(err.message).slice(0, 120) : "");
    }
    let scheduledResult = null;
    try {
      scheduledResult = await reconcileSiteCounters(env, now);
      if (scheduledResult.activeRepaired || scheduledResult.playersRepaired || scheduledResult.siteRepaired) {
        console.log(`[reconcile] active_repaired=${scheduledResult.activeRepaired} players_repaired=${scheduledResult.playersRepaired} site_repaired=${scheduledResult.siteRepaired}`);
      }
    } catch (err) {
      // 对账失败下一轮重试；账本在 R2 不会丢。
      console.error("[reconcile] 统计对账失败（下一轮重试）", err && err.message ? String(err.message).slice(0, 120) : "");
    }
    // 漏斗暂存回放只在非 UTC0 且本轮没有做玩家对账时跑：避免叠加超 50 子请求预算。
    const heavyReconcile = scheduledResult && (scheduledResult.ranPlayers || scheduledResult.pendingPlayers);
    if (now.getUTCHours() !== 0 && !heavyReconcile) {
      try {
        const replayed = await replayFunnelPending(env);
        if (replayed) console.log(`[funnel] scheduled replay events=${replayed}`);
      } catch (err) {
        console.error("[funnel] 暂存回放失败（下一轮重试）", err && err.message ? String(err.message).slice(0, 120) : "");
      }
    }
  },
};
