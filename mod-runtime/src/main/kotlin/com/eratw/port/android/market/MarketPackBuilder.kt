/** C 档：java.nio/java.security/java.util.zip 打包与摘要，JVM 专属。 */
package com.eratw.port.android.market

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * 发布包的构建侧：把「一堆文件 + 一份元数据」变成可上传的容器（根级 pack.json + files 目录）。
 *
 * ## 为什么自己写 ZIP 而不引 ZipOutputStream
 *
 * `ZipOutputStream` 每条目都会写当前时间戳，同一份内容打两次得到两个不同字节 —— 容器 sha256
 * 随之变化，「同内容重复发布」就被系统认成两个不同的包，幂等判据直接作废。这里照注册表
 * `scripts/market.mjs` 的 `buildZip` 逐字段复刻：时间钉 1980-01-01、条目按路径字典序、
 * UTF-8 名置位 bit 11、deflate 压不小就退回 stored。**同一份输入必须逐字节同一份输出**。
 *
 * 客户端打的 zip 只进 R2 待审区（CI 会按自己的规则另打一份出 Release 资产），所以这里不需要
 * 与 CI 的字节完全相等；但稳定哈希对幂等与去重是硬需求。
 *
 * 纯 JVM（`java.nio` + `java.util.zip` + `java.security`），定向单测可跑。
 */
internal object MarketPackZip {

    /* ---- ZIP 结构常量：签名与字段宽度（数字面量全部进常量，detekt MagicNumber 口径）。 ---- */

    private const val SIG_LOCAL = 0x04034b50
    private const val SIG_CENTRAL = 0x02014b50
    private const val SIG_EOCD = 0x06054b50

    /** 解压所需版本 2.0。 */
    private const val VERSION_NEEDED = 20

    /** 通用标志位：bit 11 = 条目名是 UTF-8。口上包的文件名几乎全含日文/中文。 */
    private const val FLAG_UTF8 = 0x0800

    /** 压缩法：0 = stored，8 = deflate。 */
    private const val METHOD_STORED = 0
    private const val METHOD_DEFLATE = 8

    /** 钉死的 DOS 时间/日期 = 1980-01-01 00:00:00（ZIP 纪元起点，与注册表工具链一致）。 */
    private const val DOS_TIME = 0
    private const val DOS_DATE = 0x21

    private const val LOCAL_HEADER_BYTES = 30
    private const val CENTRAL_HEADER_BYTES = 46
    private const val EOCD_BYTES = 22

    /** 条目数上限：ZIP64 门槛（65535），同时是注册表的条目闸。 */
    private const val MAX_ENTRIES = 5000

    /** deflate 输出缓冲的保留量：压缩不可能比原文件大太多，这里只是不让预分配循环；
     * 超出就退回 stored（见 [deflateRaw] 的分支）。 */
    private const val DEFLATE_SLACK_BYTES = 64
    private const val DEFLATE_SLACK_SHIFT = 3

    /** 一个容器条目：`name` 是包内路径（根级 `pack.json` 或 `files/…`）。 */
    class Entry(val name: String, val bytes: ByteArray)

    /**
     * 打成确定性 ZIP。条目按 `name` 字典序重排 —— 调用方给的顺序不参与结果，
     * 这样「用户勾选文件的先后」不会改变容器字节。
     */
    fun build(entries: List<Entry>): ByteArray {
        require(entries.isNotEmpty()) { "ZIP 至少要有一个条目" }
        require(entries.size <= MAX_ENTRIES) { "条目数 ${entries.size} 超过上限 $MAX_ENTRIES" }
        val sorted = entries.sortedBy { it.name }
        val prepared = sorted.map { prepare(it) }

        var localBytes = 0L
        var centralBytes = 0L
        for (p in prepared) {
            localBytes += LOCAL_HEADER_BYTES + p.nameBytes.size + p.payload.size
            centralBytes += CENTRAL_HEADER_BYTES + p.nameBytes.size
        }
        val total = localBytes + centralBytes + EOCD_BYTES
        require(total <= Int.MAX_VALUE) { "容器超过 2 GiB，无法用单字节数组装下" }

        val out = ByteBuffer.allocate(total.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        val offsets = IntArray(prepared.size)
        for ((i, p) in prepared.withIndex()) {
            offsets[i] = out.position()
            writeLocalHeader(out, p)
            out.put(p.nameBytes)
            out.put(p.payload)
        }
        val centralStart = out.position()
        for ((i, p) in prepared.withIndex()) {
            writeCentralHeader(out, p, offsets[i])
            out.put(p.nameBytes)
        }
        val centralEnd = out.position()
        writeEocd(out, prepared.size, centralEnd - centralStart, centralStart)
        return out.array()
    }

    /** 逐条目压缩结果（压不小就 stored；CRC 恒按原始字节算）。 */
    private class Prepared(
        val nameBytes: ByteArray,
        val method: Int,
        val payload: ByteArray,
        val crc: Long,
        val size: Int,
    )

    private fun prepare(entry: Entry): Prepared {
        val deflated = deflateRaw(entry.bytes)
        val useDeflate = deflated.size < entry.bytes.size
        val crc = CRC32().apply { update(entry.bytes) }.value
        return Prepared(
            nameBytes = entry.name.toByteArray(Charsets.UTF_8),
            method = if (useDeflate) METHOD_DEFLATE else METHOD_STORED,
            payload = if (useDeflate) deflated else entry.bytes,
            crc = crc,
            size = entry.bytes.size,
        )
    }

    private fun deflateRaw(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) return bytes
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val buf = ByteArray(bytes.size + (bytes.size shr DEFLATE_SLACK_SHIFT) + DEFLATE_SLACK_BYTES)
            var written = 0
            while (!deflater.finished() && written < buf.size) {
                written += deflater.deflate(buf, written, buf.size - written)
            }
            return if (written == buf.size) bytes else buf.copyOf(written)
        } finally {
            deflater.end()
        }
    }

    private fun writeLocalHeader(out: ByteBuffer, p: Prepared) {
        out.putInt(SIG_LOCAL)
        out.putShort(VERSION_NEEDED.toShort())
        out.putShort(FLAG_UTF8.toShort())
        out.putShort(p.method.toShort())
        out.putShort(DOS_TIME.toShort())
        out.putShort(DOS_DATE.toShort())
        out.putInt(p.crc.toInt())
        out.putInt(p.payload.size)
        out.putInt(p.size)
        out.putShort(p.nameBytes.size.toShort())
        out.putShort(0) // 无 extra field
    }

    private fun writeCentralHeader(out: ByteBuffer, p: Prepared, localOffset: Int) {
        out.putInt(SIG_CENTRAL)
        out.putShort(VERSION_NEEDED.toShort()) // version made by
        out.putShort(VERSION_NEEDED.toShort()) // version needed
        out.putShort(FLAG_UTF8.toShort())
        out.putShort(p.method.toShort())
        out.putShort(DOS_TIME.toShort())
        out.putShort(DOS_DATE.toShort())
        out.putInt(p.crc.toInt())
        out.putInt(p.payload.size)
        out.putInt(p.size)
        out.putShort(p.nameBytes.size.toShort())
        out.putShort(0) // extra len
        out.putShort(0) // comment len
        out.putShort(0) // disk number
        out.putShort(0) // internal attrs
        out.putInt(0) // external attrs
        out.putInt(localOffset)
    }

    private fun writeEocd(out: ByteBuffer, count: Int, centralSize: Int, centralStart: Int) {
        out.putInt(SIG_EOCD)
        out.putShort(0) // 本盘号
        out.putShort(0) // 中央目录起始盘号
        out.putShort(count.toShort())
        out.putShort(count.toShort())
        out.putInt(centralSize)
        out.putInt(centralStart)
        out.putShort(0) // 无注释
    }
}

/** 一份可发布内容的构建结果（上传所需的一切都在这里，不再回读磁盘）。 */
class BuiltPack(
    val zipBytes: ByteArray,
    val manifestJson: String,
    /** 容器 sha256（小写十六进制）：上传时随 `X-Market-Zip-Sha256` 声明，CI 侧对实测定。 */
    val sha256: String,
    val fileCount: Int,
    val unpackedBytes: Long,
)

/**
 * 把一个「文件集合 + 元数据」构造成 [BuiltPack]。
 *
 * 判据与注册表 `market.mjs` 的 `readManifest` / `pathViolations` 同源（这里重写一遍是因为
 * 注册表侧是 JS、客户端是 Kotlin，两边靠**同一组常量与同一套顺序**对齐，不共享代码）。
 * 客户端先拦一遍的价值是：作者在手机上填完表就能看到「id 不合法 / 路径有反斜杠」，
 * 而不是上传完等 Worker 回一句生硬的结构错误。
 */
/**
 * 发布打包侧的私有码集（与 [MarketRejectCodes] 分开：那边是安装/取数链的封闭契约，
 * 这边只服务「作者手机上先拦一遍」的本地判定，不进安装侧的穷尽对账）。
 * `manifest-invalid` 与 Worker 的拒码同字面：同一句话两边说同一个问题。
 */
object ProblemCodes {
    const val MANIFEST_INVALID = "manifest-invalid"
    const val MANIFEST_TOO_BIG = "manifest-too-big"
    const val FILES_EMPTY = "files-empty"
    const val FILE_DUPLICATE = "file-duplicate"
}

object MarketPackBuilder {

    /** 单个文件的来源：`path` 是包内相对路径（不含 `files/` 前缀，可含子目录）。 */
    class SourceFile(val path: String, val bytes: ByteArray)

    /**
     * 作者填的元数据。字段就是 `pack.json` 的元数据面：拆成子结构反而要在表单、
     * 预填、渲染三处各拼一遍。
     */
    @Suppress("LongParameterList")
    class Draft(
        val id: String,
        val version: String,
        val name: String,
        val author: String,
        val license: String,
        val minAppVersion: String,
        val kind: String = MarketContract.KIND_KOJO,
        val summary: String? = null,
        val sourceUrl: String? = null,
    )

    /** 构建失败：`code` 是 [MarketRejectCodes] 封闭码（UI 按它出三语），`detail` 是中文兜底人话。 */
    class Invalid(val code: String, message: String) : IllegalArgumentException(message)

    /** 清单体积上限（与 Worker 侧 `MAX_MANIFEST_BYTES` 同值）。 */
    private const val MAX_MANIFEST_BYTES = 512 * 1024

    /** 清单字符串的起步容量与每个文件条目的估算字符数（只影响 StringBuilder 初始配额）。 */
    private const val MANIFEST_BASE_CHARS = 256
    private const val MANIFEST_CHARS_PER_FILE = 96

    /** 可打印字符的下界：低于它的循控制字符必须走 \uXXXX（quote 的转义界）。 */
    private const val FIRST_PRINTABLE_CHAR = ' '

    /** JSON \uXXXX 转义的固定宽度（\u + 4 位十六进制）。 */
    private const val HEX4_WIDTH = 4

    /** 十六进制基数（代码点转转义用）。 */
    private const val HEX_RADIX = 16

    /**
     * 构建容器。空文件集、非法路径、元数据形态不符都在这里拒，且只给出**第一条**问题
     * （与注册表「首个问题即拒」同口径：一次改一处比一次看十条好落地）。
     */
    fun build(draft: Draft, files: List<SourceFile>): BuiltPack {
        // 所有拒因汇成一个字符串再单点抛（首条即拒）：一个函数里散着四五个
        // throw 让「到底哪些情况会拒」只能靠读完整个函数才知道。
        val problem = MarketDraftCheck.currentProblem(draft, files)
        if (problem != null) throw Invalid(problem.code, problem.detail)

        val normalized = normalize(files)
        val totalBytes = normalized.sumOf { it.bytes.size.toLong() }
        val manifest = renderManifest(draft, normalized)
        val manifestBytes = manifest.toByteArray(Charsets.UTF_8)
        if (manifestBytes.size > MAX_MANIFEST_BYTES) {
            throw Invalid(ProblemCodes.MANIFEST_TOO_BIG, "清单太大（文件数 ${normalized.size}），请拆成多个包")
        }

        val entries = ArrayList<MarketPackZip.Entry>(normalized.size + 1)
        entries += MarketPackZip.Entry(MarketContract.MANIFEST_FILE, manifestBytes)
        for (f in normalized) entries += MarketPackZip.Entry(f.path, f.bytes)
        val zip = MarketPackZip.build(entries)

        return BuiltPack(
            zipBytes = zip,
            manifestJson = manifest,
            sha256 = sha256Hex(zip),
            fileCount = normalized.size,
            unpackedBytes = totalBytes,
        )
    }

    /**
     * 版本号字面形（严格三段数字、段长 ≤ 9）—— 与 `pack.json` 的 `version` / `minAppVersion`
     * 闸同一判据 [isPackVersion]。
     *
     * 公开的理由只有一个：`:app` 的表单预填要判「旧清单里的 minAppVersion 还能不能沿用」，
     * 而判定本身只许有一份，不许在 UI 里再抄一条正则。
     */
    fun isVersionLiteral(v: String): Boolean = isPackVersion(v)

    /**
     * 一次校验的结构化结果：判定在 builder、话术在 UI（三语表按 [reason] 选模板），
     * [code] 仍与 Worker 的封闭码对齐；中文 [detail] 只做兜底，[field] 把错误钉到出问题的
     * 表单栏（null = 与具体栏无关），[args] 给模板灌读数（文件名 / 字符数 / 上限字节数）。
     */
    data class DraftProblem(
        val code: String,
        val detail: String,
        val reason: Reason,
        /** 问题对应的表单栏；null = 与栏无关（空选 / 总量超限 / 重复文件等）。 */
        val field: Field? = null,
        /** 话术槽位（文件名 / 字符数 / 上限字节数这类读数），UI 按 reason 选模板灌词。 */
        val args: List<String> = emptyList(),
    ) {
        /** 表单栏枚举：与发布面七个元数据栏一一对应。 */
        enum class Field { KIND, ID, VERSION, NAME, AUTHOR, LICENSE, SUMMARY, SOURCE_URL }

        /**
         * 话术细档（客户端自己的封闭集，比 [code] 对齐的 Worker 码细一档）：
         * 同一个 manifest-invalid 下，空栏 / 控制字符 / 超长是三句不同的话，UI 靠它选型。
         */
        enum class Reason {
            KIND, ID, VERSION, BLANK, CONTROL_CHARS, TOO_LONG, SOURCE_URL,
            FILES_EMPTY, DUPLICATE, PATH, TOTAL_TOO_BIG, MOD_PACK_SHAPE,
        }
    }

    /** 归一后按路径排序（确定性容器就靠这一步）。 */
    private fun normalize(files: List<SourceFile>): List<SourceFile> =
        files.map { SourceFile(MarketDraftCheck.packPath(it), it.bytes) }.sortedBy { it.path }

    /** 渲染 `pack.json`：字段顺序钉死（与注册表 `MANIFEST_KEYS` 同序），便于 diff 与对拍。 */
    private fun renderManifest(d: Draft, files: List<SourceFile>): String {
        val sb = StringBuilder(MANIFEST_BASE_CHARS + files.size * MANIFEST_CHARS_PER_FILE)
        sb.append("{\n")
        sb.append("  \"schema\": ").append(MarketContract.SCHEMA_VERSION).append(",\n")
        sb.append("  \"kind\": ").append(quote(d.kind)).append(",\n")
        sb.append("  \"id\": ").append(quote(d.id)).append(",\n")
        sb.append("  \"version\": ").append(quote(d.version)).append(",\n")
        sb.append("  \"name\": ").append(quote(d.name)).append(",\n")
        sb.append("  \"author\": ").append(quote(d.author)).append(",\n")
        sb.append("  \"license\": ").append(quote(d.license)).append(",\n")
        sb.append("  \"redistribute\": true,\n")
        d.sourceUrl?.let { sb.append("  \"sourceUrl\": ").append(quote(it)).append(",\n") }
        d.summary?.let { sb.append("  \"summary\": ").append(quote(it)).append(",\n") }
        sb.append("  \"minAppVersion\": ").append(quote(d.minAppVersion)).append(",\n")
        sb.append("  \"files\": [\n")
        for ((i, f) in files.withIndex()) {
            sb.append("    {\"path\": ").append(quote(f.path))
                .append(", \"bytes\": ").append(f.bytes.size)
                .append(", \"sha256\": ").append(quote(sha256Hex(f.bytes))).append('}')
            if (i != files.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append("  ]\n}\n")
        return sb.toString()
    }

    /** JSON 字符串转义：只做 JSON 规定的必需转义，不碰非 ASCII（清单保持人类可读）。 */
    private fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < FIRST_PRINTABLE_CHAR) {
                    sb.append("\\u").append(ch.code.toString(HEX_RADIX).padStart(HEX4_WIDTH, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** 小写十六进制 sha256（市场域的散列字面形；大写会被注册表与 Worker 双拒）。 */
    internal fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
