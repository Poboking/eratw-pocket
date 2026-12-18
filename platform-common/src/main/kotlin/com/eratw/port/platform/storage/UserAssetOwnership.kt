package com.eratw.port.platform.storage

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * 玩家资产所有权清单（`update/user-assets.txt`）—— 资产树的「这一格归玩家」的那一半。
 *
 * ## 为什么需要它
 *
 * 解包器的自愈判据是「目标与随包字节数不等 ⇒ 重拷」（[GameAssetInstaller] 类头「heal」段）。
 * 玩家用素材包或文件管理器换掉 `resources/初期立绘/1.webp` 之后，这条判据必把他换的图打回
 * 官方版 —— 而且没有任何地方记得「这是玩家换的」。本清单是那张唯一的所有权账：**在册路径
 * 一律不参与自愈**，由素材导入写入（L4），玩家也可手写。
 *
 * ## 语义边界（缺一条都会变成「绕过校验」的通道）
 *
 * - 只对**可换面**生效：[OWNED_HEADS]（`resources` / `sound`）。`CSV` 是语义表、`erbc.v1` 是
 *   产物、`mods` 是 mod 自己的地盘 —— 都不许靠这份文件绕过解包器（契约 §2 能力边界表）。
 * - 只影响**自愈**：目标缺失时照旧补装（[GameAssetInstaller] 的 plan 漏斗判 `target.isFile`），
 *   差量删除表也只被「内容已被改动」挡住，不因在册而整类免删。
 * - **fail-safe 到旧行为**：文件不存在 ⇒ 空表（老盘逐字节零变化）；任何一行不合形状 ⇒
 *   **整份不采信**（回落全量自愈），绝不「读一半信一半」——半份清单会让该保留的被清掉、
 *   该清掉的被留下，两种错都不可观测。
 *
 * 格式：UTF-8、无 BOM、LF；一行一条相对游戏根的路径（`/` 分隔，与包内条目名同口径）；
 * 空行与 `#` 开头的行忽略（玩家手写时可加注释）。
 */
class UserAssets(
    /** 在册路径（已归一、已校验，保持文件内顺序）。 */
    val entries: Set<String>,
    /** 清单不可用的原因（null = 读到了或不适用）；非空时 [entries] 必为空 = 回落旧行为。 */
    val problem: String? = null,
)

/** [UserAssetOwnership] 的读写入口：纯 JVM、只碰 [gameRoot] 下一个文件。 */
object UserAssetOwnership {

    /** 清单文件名（[GameAssetInstaller.UPDATE_DIR] 之下：该目录已在差量删除的保护名单里）。 */
    const val FILE_NAME = "user-assets.txt"

    /** 相对路径（游戏根）；`update/` 是常量值本身，见 [GameAssetInstaller.UPDATE_DIR]。 */
    const val RELATIVE_PATH = "update/$FILE_NAME"

    /** 可换面的**根段**：契约 §2 能力边界表里玩家可换的两类（图片与 BGM）。 */
    val OWNED_HEADS: Set<String> = setOf("resources", "sound")

    /** 读取上限：1 MiB（语料最大目录也不过几千条；超限按坏文件处理）。 */
    const val MAX_BYTES = 1L shl 20

    /** 条数上限：20,000（防手滑粘进一整棵文件树）。 */
    const val MAX_ENTRIES = 20_000

    /** 单行长度上限（相对路径本身）：512。 */
    private const val MAX_LINE = 512

    /** 落盘时的首行注释（`#` 开头，读侧按注释跳过）。 */
    private const val HEADER_LINE = "# eratw 玩家资产清单：一行一条相对路径（resources/… 或 sound/…）"

    /** 坏行报错里截取的样本长度（不把整行原样打进日志）。 */
    private const val SAMPLE_LIMIT = 80

    /** 可打印字符下界（控制字符一律拒收）。 */
    private const val MIN_PRINTABLE = 0x20

    /** DEL：同样拒收。 */
    private const val DELETE_CODE = 0x7f

    /** 清单文件本体。 */
    fun file(gameRoot: File): File = File(File(gameRoot, GameAssetInstaller.UPDATE_DIR), FILE_NAME)

    /**
     * 读清单；任何不合形状的输入都折算成「空表 + problem」（见类头 fail-safe 段）。
     *
     * 判坏的四种形态：读不出 / 超过 [MAX_BYTES] / 条数超 [MAX_ENTRIES] / **任一行**不合
     * [normalize] 的口径。坏行只报行号与内容，不打印整份文件。
     */
    fun read(gameRoot: File): UserAssets {
        val file = file(gameRoot)
        val reject = fileProblem(file)
        return when {
            // 文件不存在 = 合法空表（老盘）；其余形态问题一律 fail-safe 到全量自愈。
            !file.exists() -> UserAssets(emptySet())
            reject != null -> UserAssets(emptySet(), reject)
            else -> runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
                ?.let(::parseLines)
                ?: UserAssets(emptySet(), "清单读不出，回落全量自愈")
        }
    }

    /** 前置形态闸；不存在/正常都返回 null（不存在由 [read] 当合法空表）。 */
    private fun fileProblem(file: File): String? = when {
        !file.exists() -> null
        !file.isFile -> "清单不是普通文件：${file.absolutePath}"
        file.length() > MAX_BYTES -> "清单超过 $MAX_BYTES 字节，整份不采信（回落全量自愈）"
        else -> null
    }

    /** 逐行解析；任一行不合形状即整份不采信（fail-safe 到旧行为）。 */
    private fun parseLines(text: String?): UserAssets {
        if (text == null) return UserAssets(emptySet(), "清单读不出，回落全量自愈")
        val entries = LinkedHashSet<String>()
        var failure: String? = null
        text.lineSequence().forEachIndexed { index, raw ->
            val trimmed = raw.removeSuffix("\r").trim()
            val path = trimmed.takeIf { it.isNotEmpty() && !it.startsWith("#") }?.let(::normalize)
            when {
                failure != null -> {}
                path != null -> entries += path
                trimmed.isEmpty() || trimmed.startsWith("#") -> {}
                else -> failure = "第 ${index + 1} 行不是合法的可换路径：${trimmed.take(SAMPLE_LIMIT)}（整份不采信）"
            }
        }
        return when {
            failure != null -> UserAssets(emptySet(), failure)
            entries.size > MAX_ENTRIES -> UserAssets(emptySet(), "清单超过 $MAX_ENTRIES 条，整份不采信（回落全量自愈）")
            else -> UserAssets(entries)
        }
    }

    /**
     * 把一条相对路径归一成清单里的形状；不合形状返回 null。
     *
     * 拒绝：空串、超长、反斜杠、控制字符、绝对路径、`.`/`..` 段、空段（`a//b`）、
     * 根段不在 [OWNED_HEADS]、撞删除保护名单（`sav`/`update`/锁/配置）。
     */
    fun normalize(raw: String): String? {
        val segments = raw.split('/')
        val shaped = raw.isNotEmpty() && raw.length <= MAX_LINE &&
            !raw.contains('\\') && !raw.startsWith('/') &&
            raw.none { it.code < MIN_PRINTABLE || it.code == DELETE_CODE } &&
            segments.none { it.isEmpty() || it == "." || it == ".." } &&
            segments.first() in OWNED_HEADS &&
            !GameAssetInstaller.deletionIsProtected(raw)
        return raw.takeIf { shaped }
    }

    /**
     * 追加若干条（素材导入成功后调用）；返回**新增**的条数（已在册/不合形状的不计）。
     *
     * 就地修复：盘上清单读不出或含坏行时，按「合法行 + 本次新增」重写，而不是拒绝写入 ——
     * 否则玩家手滑一次就永久失去所有在册记录。写入走同目录 `.tmp` + 改名（中途失败不会留下
     * 半份清单）；一条都没新增时一个字节都不写。
     */
    fun remember(gameRoot: File, paths: Collection<String>): Int {
        val wanted = paths.mapNotNull { normalize(it.trim()) }.distinct()
        val existing = readLenient(gameRoot)
        val merged = LinkedHashSet(existing)
        val added = wanted.filter { merged.add(it) }
        val dirty = added.isNotEmpty() || read(gameRoot).problem != null
        if (dirty) write(gameRoot, merged)
        return added.size
    }

    /** 从清单里划掉若干条（「清理素材」用）；返回**实际删掉**的条数。 */
    fun forget(gameRoot: File, paths: Collection<String>): Int {
        val doomed = paths.mapNotNull { normalize(it.trim()) }.toSet()
        val existing = readLenient(gameRoot)
        val kept = existing.filterNot { it in doomed }
        val removed = existing.size - kept.size
        if (removed > 0) write(gameRoot, kept)
        return removed
    }

    /** 宽容读（跳过坏行），只给 [remember] / [forget] 的「就地修复」用。 */
    private fun readLenient(gameRoot: File): LinkedHashSet<String> {
        val file = file(gameRoot)
        val text = file.takeIf { it.isFile && it.length() <= MAX_BYTES }
            ?.let { runCatching { it.readText(StandardCharsets.UTF_8) }.getOrNull() }
            .orEmpty()
        return text.lineSequence()
            .map { it.removeSuffix("\r").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull(::normalize)
            .take(MAX_ENTRIES)
            .toCollection(LinkedHashSet())
    }

    /** 整份重写（原子改名）；空集合写成一个空文件（= 无在册条目的合法形态）。 */
    private fun write(gameRoot: File, entries: Collection<String>) {
        val target = file(gameRoot)
        val tmp = File(ensureParentDir(target), "$FILE_NAME${GameAssetInstaller.TMP_SUFFIX}")
        val text = buildString {
            append(HEADER_LINE).append('\n')
            entries.forEach { append(it).append('\n') }
        }
        tmp.writeText(text, StandardCharsets.UTF_8)
        if (tmp.renameTo(target)) return
        // Windows 上改名不覆盖既有目标：先删旧件再改名，两次都失败才算写不进去。
        target.delete()
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("无法写入清单：${target.absolutePath}")
        }
    }

    private fun ensureParentDir(target: File): File {
        val parent = target.parentFile ?: throw IOException("清单没有父目录：${target.absolutePath}")
        val ready = parent.isDirectory || parent.mkdirs() || parent.isDirectory
        if (!ready) throw IOException("无法创建清单目录：${parent.absolutePath}")
        return parent
    }
}
