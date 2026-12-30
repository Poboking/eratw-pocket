package com.eratw.port.android.market

import com.eratw.port.android.CODE_MOD_ENTRY
import com.eratw.port.android.ModImportAssets
import com.eratw.port.android.ModImportFailureKind
import com.eratw.port.android.ModImportOutcome
import com.eratw.port.android.ModZipGuard
import com.eratw.port.android.PACK_META_ENTRY_NAME
import com.eratw.port.android.PACK_META_MAX_ENTRY_BYTES
import com.eratw.port.android.PACK_META_SCHEMA
import com.eratw.port.android.PickedModFile
import com.eratw.port.android.parsePackMeta
import com.kotera.port.core.save.sha256Hex
import com.kotera.port.platform.storage.ModStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 源态市场包整备结果：要么得到一个可直接进导入链 `zip` 输入的内存包，要么已在整备层拒收。 */
internal sealed interface MarketSourceArchive {
    data class Ready(
        val input: PickedModFile,
        val declaredOverrides: List<String>?,
    ) : MarketSourceArchive
    data class Stop(val outcome: MarketBridgeOutcome) : MarketSourceArchive
}

private sealed interface ArchiveEntries {
    data class Ok(val map: Map<String, ByteArray>) : ArchiveEntries
    data class Bad(val problem: String) : ArchiveEntries
}

private val sourceFailure: (String) -> MarketSourceArchive.Stop = { problem ->
    MarketSourceArchive.Stop(
        MarketBridgeOutcome.ImportFailed(ModImportOutcome.Failed(ModImportFailureKind.STORAGE, problem)),
    )
}

private const val ASSET_DIR_MARKER = ".assets/"
private const val MAX_ASSET_META_RES_NAME = 64
private const val JSON_CONTROL_CHAR_LIMIT = 0x20
private const val HEX4_LENGTH = 4
private const val HEX_RADIX = 16

/**
 * 市场源态包（`kojo-pack` / `dict-pack` / `template-pack`）进 [com.eratw.port.android.ModImportController]
 * 之前的**整备根因层**：把已装包 `files/` 完整树（剥 `files/` 前缀，含 `.ERB/.ERH`、`.assets/`、
 * `Chara*.csv`、`eratw-pack.json` 等）折成**单个内存 zip** 交导入链既有 zip 真链处理。
 *
 * 为什么不能像旧桥那样把 `.ERB/.ERH` 拆成散装 `PickedModFile`：
 * 1. 散装源使 `archiveZips` 为空，`packMetaOf` 恒回落 `version="1"`、`requires=[]`、`packageId=null`，
 *    市场清单 `pack.json` 的 `version` 与 `requires` 全丢，`requires` 装前体检形同虚设；
 * 2. `.assets/` 资源、`Chara*.csv` 模板、代码产物/媒体面全被跳过；
 * 3. 两个不同市场包若含同名主名源（如 `TALK.ERB`）且都无自述包名，`contentId` 与 `declaredId`
 *    双双相同，`ModPackageIdentity` 误判 `samePack`，B 静默覆盖 A 的留档源与 `mods/rt2` 产物，
 *    两条台账指向同一 `packageId`，卸载其中一个会把另一个的游戏产物一并删掉。
 *
 * 合并 `eratw-pack.json` 的规则（写进同一个内存 zip，保证 `archiveZips` 内自洽）：
 * - `version`：市场清单 `version`（注册表不可变版本号，对玩家与市场索引唯一权威）；
 * - `requires`：市场清单 `requires` 与作者 `eratw-pack.json` 合法 `requires` 的并集（市场在前；
 *   作者写了坏 `requires` 时原样保留坏节点，让导入端 fail-closed 拒导，绝不洗白成空依赖）；
 * - `packageId`：纯 ERB 源包统一写市场 `pack.id`（已过 `PACK_ID_RE` 与 `ModEnablement` 形态闸），
 *   让不同市场包有各自稳定的 `declaredId`（`.packid` 映射互不串扰，跨包同名源由身份层判冲突拒导，
 *   同包改源文件名重导仍落回同一磁盘身份）；带 `code.mod` 的包不动作者 `packageId`，
 *   以免覆盖内层代码产物清单的运行期身份校验；
 * - 非代码包同时把根级 `<任意前缀>.assets/` 条目的前缀统一为 `pack.id`：既避开 `packMetaOf`
 *   的 `PACKAGE_ID_PREFIX` 连坐不采信（那会连 `version`/`requires` 一起丢），又不改资源相对名
 *   与落盘重挂语义；作者其余合法键（`minApi`/`resources`/`overrides` 等）原样保留，
 *   但形态非法的 `minApi`/`resources` 剔除，防一个可选字段坏值连坐整份元数据。
 *
 * zip 内条目一律用 `STORED` 写入：桥在写 zip 前已核 `ModZipGuard` 的条数/单条目/总量上限，
 * 用 STORE 后压缩比恒为 1，不会把源包里高度可压缩的大文本误伤成「zip 炸弹高压缩比」。
 */
internal fun marketSourceArchiveOf(
    pack: InstalledPack,
    packDir: File,
    verifier: MarketVerifier,
): MarketSourceArchive = try {
    val file = File(packDir, MarketContract.MANIFEST_FILE)
    if (!file.isFile) {
        sourceFailure("已装目录里没有 pack.json：${packDir.path}")
    } else {
        when (val parsed = verifier.parsePackManifest(file.readText(Charsets.UTF_8))) {
            is MarketParseResult.Invalid -> sourceFailure(parsed.problem)
            is MarketParseResult.Ok -> buildSourceArchiveZip(pack, packDir, parsed.value)
        }
    }
} catch (e: IOException) {
    sourceFailure("已装包的 pack.json 读不出来：${e.message}")
}

private fun buildSourceArchiveZip(
    pack: InstalledPack,
    packDir: File,
    manifest: PackManifest,
): MarketSourceArchive {
    val hasErb = manifest.files.any { f -> ModStore.hasErbExtension(f.path) || ModStore.hasErhExtension(f.path) }
    return when {
        !hasErb -> MarketSourceArchive.Stop(MarketBridgeOutcome.EmptyPack)
        manifest.files.size > ModZipGuard.MAX_ENTRIES ->
            sourceFailure("包内文件数 ${manifest.files.size} 超过导入 zip 条目上限 ${ModZipGuard.MAX_ENTRIES}")
        manifest.files.sumOf { it.bytes } > ModZipGuard.MAX_TOTAL_BYTES ->
            sourceFailure("包内文件解压总量超过导入 zip 总上限（${ModZipGuard.MAX_TOTAL_BYTES} 字节）")
        manifest.files.any { it.bytes > ModZipGuard.MAX_ENTRY_BYTES } ->
            sourceFailure("包内单个文件超过导入 zip 单条目上限（${ModZipGuard.MAX_ENTRY_BYTES} 字节）")
        else -> writeArchiveZip(pack, packDir, manifest)
    }
}

private fun writeArchiveZip(pack: InstalledPack, packDir: File, manifest: PackManifest): MarketSourceArchive =
    when (val entries = collectArchiveEntries(pack, packDir, manifest)) {
        is ArchiveEntries.Bad -> sourceFailure(entries.problem)
        is ArchiveEntries.Ok -> try {
            val zipBytes = writeStoredZip(entries.map)
            MarketSourceArchive.Ready(
                input = PickedModFile("${pack.id}-${pack.version}.zip", zipBytes, fromArchive = false),
                declaredOverrides = manifest.overrideFunctions,
            )
        } catch (e: IOException) {
            sourceFailure("内存 zip 构建失败：${e.message}")
        }
    }

private fun collectArchiveEntries(
    pack: InstalledPack,
    packDir: File,
    manifest: PackManifest,
): ArchiveEntries = try {
    val prefix = MarketContract.CONTENT_DIR + "/"
    val hasCodeMod = manifest.files.any { it.path.removePrefix(prefix) == CODE_MOD_ENTRY }
    val authorMetaEntry = manifest.files.firstOrNull { it.path.removePrefix(prefix) == PACK_META_ENTRY_NAME }
    val authorMetaBytes = authorMetaEntry?.let { readManifestFile(packDir, it) }
    val mergedMeta = mergedPackMetaJson(pack.id, manifest, authorMetaBytes, hasCodeMod)
    val pairs = manifest.files
        .filter { it.path.removePrefix(prefix) != PACK_META_ENTRY_NAME }
        .map { entry ->
            val rel = entry.path.removePrefix(prefix)
            val idx = rel.indexOf(ASSET_DIR_MARKER)
            val zipName = when {
                hasCodeMod || idx <= 0 || rel.substring(0, idx).contains('/') -> rel
                else -> pack.id + rel.substring(idx)
            }
            zipName to readManifestFile(packDir, entry)
        }
    val dupName = pairs.groupingBy { it.first }.eachCount().entries.firstOrNull { it.value > 1 }?.key
    val total = mergedMeta.size.toLong() + pairs.sumOf { it.second.size.toLong() }
    when {
        mergedMeta.size > PACK_META_MAX_ENTRY_BYTES ->
            ArchiveEntries.Bad("合并后的 eratw-pack.json 超过 $PACK_META_MAX_ENTRY_BYTES 字节上限")
        dupName != null -> ArchiveEntries.Bad("资源前缀归一后出现重复 zip 条目：$dupName")
        total > ModZipGuard.MAX_TOTAL_BYTES -> ArchiveEntries.Bad("打包进导入链的总量超过 zip 总上限")
        pairs.size + 1 > ModZipGuard.MAX_ENTRIES ->
            ArchiveEntries.Bad("合成后的 zip 条目数超过上限 ${ModZipGuard.MAX_ENTRIES}")
        else -> ArchiveEntries.Ok(pairs.toMap() + (PACK_META_ENTRY_NAME to mergedMeta))
    }
} catch (e: IOException) {
    ArchiveEntries.Bad("包内容读取或校验失败：${e.message}")
}

private fun readManifestFile(packDir: File, entry: PackManifestFile): ByteArray {
    val root = packDir.canonicalFile
    val file = File(packDir, entry.path).canonicalFile
    val rootPrefix = root.path.trimEnd(File.separatorChar) + File.separatorChar
    if (!file.path.startsWith(rootPrefix) || !file.isFile) {
        throw IOException("条目越界或不是普通文件：${entry.path}")
    }
    val bytes = file.readBytes()
    val mismatch = when {
        file.length() != entry.bytes -> "文件大小与清单不符（清单 ${entry.bytes}，实读 ${bytes.size}）"
        !sha256Hex(bytes).equals(entry.sha256, ignoreCase = true) -> "文件 sha256 与 pack.json 锚定摘要不符"
        else -> null
    }
    if (mismatch != null) throw IOException("$mismatch：${entry.path}")
    return bytes
}

private fun mergedPackMetaJson(
    marketPackId: String,
    manifest: PackManifest,
    authorMetaBytes: ByteArray?,
    hasCodeMod: Boolean,
): ByteArray {
    val authorObj = authorMetaBytes
        ?.let { MarketJson.parseOrNull(String(it, Charsets.UTF_8)) as? JsonObject }
        ?.takeIf { (it.opt("schema") as? JsonNumber)?.intValueOrNull() == PACK_META_SCHEMA }
    val authorMeta = authorMetaBytes?.let { parsePackMeta(it) }
    val members = LinkedHashMap<String, JsonNode>(authorObj?.members.orEmpty())
    members["schema"] = JsonNumber(PACK_META_SCHEMA.toString())
    members["version"] = JsonString(manifest.version)
    if (!hasCodeMod) members["packageId"] = JsonString(marketPackId)
    sanitizeOptionalMetaFields(members)
    val authorRequiresNode = authorObj?.opt("requires")
    when {
        authorMeta?.requiresProblem != null && authorRequiresNode != null -> members["requires"] = authorRequiresNode
        else -> {
            val authorEntries = (authorRequiresNode as? JsonArray)?.items
                ?.mapNotNull { (it as? JsonString)?.value }.orEmpty()
            val merged = (manifest.requires + authorEntries).distinct()
            if (merged.isEmpty()) {
                members.remove("requires")
            } else {
                members["requires"] = JsonArray(merged.map(::JsonString))
            }
        }
    }
    return buildString { appendMarketJsonNode(this, JsonObject(members)) }.toByteArray(Charsets.UTF_8)
}

private fun sanitizeOptionalMetaFields(members: MutableMap<String, JsonNode>) {
    val minApi = members["minApi"]
    if (minApi != null && (minApi !is JsonNumber || (minApi.intValueOrNull() ?: -1) < 0)) {
        members.remove("minApi")
    }
    val resources = members["resources"]
    if (resources != null) {
        val name = (resources as? JsonString)?.value
        val valid = name != null && name.length <= MAX_ASSET_META_RES_NAME &&
            !name.contains("..") && ModImportAssets.isLegalSingleSegmentName(name)
        if (!valid) members.remove("resources")
    }
}

private fun writeStoredZip(entries: Map<String, ByteArray>): ByteArray {
    val sink = ByteArrayOutputStream()
    ZipOutputStream(sink).use { zip ->
        for ((name, bytes) in entries) {
            val crc = CRC32().apply { update(bytes) }.value
            val entry = ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = size
                this.crc = crc
            }
            zip.putNextEntry(entry)
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return sink.toByteArray()
}

private fun appendMarketJsonNode(out: StringBuilder, node: JsonNode) {
    when (node) {
        is JsonObject -> {
            out.append('{')
            node.members.entries.forEachIndexed { i, (k, v) ->
                if (i > 0) out.append(',')
                appendMarketJsonString(out, k)
                out.append(':')
                appendMarketJsonNode(out, v)
            }
            out.append('}')
        }
        is JsonArray -> {
            out.append('[')
            node.items.forEachIndexed { i, item ->
                if (i > 0) out.append(',')
                appendMarketJsonNode(out, item)
            }
            out.append(']')
        }
        is JsonString -> appendMarketJsonString(out, node.value)
        is JsonNumber -> out.append(node.raw)
        is JsonBoolean -> out.append(node.value.toString())
        JsonNull -> out.append("null")
    }
}

private fun appendMarketJsonString(out: StringBuilder, value: String) {
    out.append('"')
    for (ch in value) {
        when (ch) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (ch.code < JSON_CONTROL_CHAR_LIMIT) {
                out.append("\\u").append(ch.code.toString(HEX_RADIX).padStart(HEX4_LENGTH, '0'))
            } else {
                out.append(ch)
            }
        }
    }
    out.append('"')
}
