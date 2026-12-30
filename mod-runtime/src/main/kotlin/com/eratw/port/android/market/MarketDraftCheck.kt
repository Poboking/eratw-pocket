/** C 档：依赖同包 jvmMain 的 MarketPackBuilder/MarketContract/ProblemCodes 等（传递闭包含 java.nio/zip）。 */
package com.eratw.port.android.market

import com.kotera.port.platform.storage.ModStore

/**
 * 发布打包的**判定面**（从 MarketPackBuilder 拆出）：表单/文件集的一次性校验与 build 用
 * 同一份判定，且公开给 UI 在「还没点上传」时预检。
 *
 * 拆出的理由：builder 的职责是把合格输入变成确定性容器；这里只回答「这份输入哪里不合格」。
 * 两个 object 各自函数数都在 detekt 闸内，改判定不动打包、改打包不动判定。
 *
 * 判据与注册表 `market.mjs` 的 `readManifest` / `pathViolations` 同源（重写是因为两侧语言
 * 不同，靠**同一组常量与同一套顺序**对齐，不共享代码）。客户端先拦一遍的价值：作者在手机上
 * 填完表就能看到「id 不合法 / 路径有反斜杠」，而不是上传完等 Worker 回一句生硬的结构错误。
 */
object MarketDraftCheck {

    /** 打包判定与 build 的共同汇点：首条即拒（与注册表同口径）。 */
    fun currentProblem(
        draft: MarketPackBuilder.Draft,
        files: List<MarketPackBuilder.SourceFile>,
    ): MarketPackBuilder.DraftProblem? =
        draftProblem(draft) ?: filesProblem(files) ?: modPackProblem(draft, files) ?: totalProblem(files)

    /** 表单可调用的一次性校验：**与 build 用的是同一份判定**。合法返回 null。 */
    fun checkDraft(draft: MarketPackBuilder.Draft): MarketPackBuilder.DraftProblem? = draftProblem(draft)

    /** 文件集的一次性校验（与 build 同一份判定）：空选 / 重复 / 总量超限。合法返回 null。 */
    fun checkFiles(files: List<MarketPackBuilder.SourceFile>): MarketPackBuilder.DraftProblem? =
        filesProblem(files) ?: totalProblem(files)

    /** 包内路径：去首尾斜杠、反斜杠归一、补 `files/` 前缀（build 的 normalize 也走这里）。 */
    fun packPath(f: MarketPackBuilder.SourceFile): String =
        MarketContract.CONTENT_DIR + "/" + f.path.trimStart('/').replace('\\', '/')

    /**
     * 元数据文本的字符上限：与 Worker `manifestProblem` 逐值同源。
     *
     * 为什么要限：这些字段会原样进 PR 标题与正文（`上架 <id> v<ver>（<name>）`），一个几万字的
     * name 能把 PR 列表撑坏；换行/控制字符还能在标题里伪造出第二行。作者侧先拦，说得清「哪一栏、
     * 超了多少」，比上传完等一句 `manifest-invalid` 好得多。
     */
    private const val MAX_NAME_CHARS = 64
    private const val MAX_AUTHOR_CHARS = 64
    private const val MAX_LICENSE_CHARS = 120

    /**
     * 简介字数上限（2026-12-05 主人要求 120 → 500）：与 Worker `MAX_SUMMARY_CHARS` 同值。
     *
     * 公开给发布面：栏下的字数计直接读这一处，不在 UI 里再写一个 500。
     */
    const val MAX_SUMMARY_CHARS = 500

    /** 解压后总量上限（与注册表 `MAX_UNPACKED_BYTES` 同值）。 */
    private const val MAX_UNPACKED_BYTES = 128L * 1024 * 1024

    /** 可打印字符的下界：低于它的循控制字符必须走 \uXXXX。 */
    private const val FIRST_PRINTABLE_CHAR = ' '

    /** DEL（0x7F）：单行自由文本里同样算控制字符。 */
    private const val DEL_CODE = 0x7F

    /** 文件集的形态闸：非空、路径合法、不重复。首条即拒。 */
    private fun filesProblem(files: List<MarketPackBuilder.SourceFile>): MarketPackBuilder.DraftProblem? {
        if (files.isEmpty()) {
            return MarketPackBuilder.DraftProblem(
                ProblemCodes.FILES_EMPTY,
                "还没有选择任何文件",
                MarketPackBuilder.DraftProblem.Reason.FILES_EMPTY,
            )
        }
        val seen = HashSet<String>()
        return files.firstNotNullOfOrNull { f ->
            val path = packPath(f)
            packEntryPathProblem(path)?.let {
                MarketPackBuilder.DraftProblem(
                    MarketRejectCodes.PATH_INVALID,
                    "$it（$path）",
                    MarketPackBuilder.DraftProblem.Reason.PATH,
                    args = listOf(path),
                )
            } ?: if (seen.add(path)) {
                null
            } else {
                MarketPackBuilder.DraftProblem(
                    ProblemCodes.FILE_DUPLICATE,
                    "同一个文件选了两次：${f.path}",
                    MarketPackBuilder.DraftProblem.Reason.DUPLICATE,
                    args = listOf(f.path),
                )
            }
        }
    }

    /** 根级成品两件套后缀（大小写折叠，与安装端 packagedPairOf 同源口径）。 */
    private const val MOD_MANIFEST_SUFFIX = ".manifest"
    private const val MOD_MODULE_SUFFIX = ".erbm"

    /**
     * `mod-pack` 成品包形态闸：安装端 `ModFinC3PackagedImport` 只收「`files/` 直下同名主名的
     * `.manifest` + `.erbm`、无 `.ERB/.ERH` 源」的编译产物包。缺这道闸时作者会把补丁脚本 +
     * patched ERB 目录选成 `mod-pack` 上架，玩家下载后 100% 装不上（市场 PR #8 实例）。
     */
    private fun modPackProblem(
        draft: MarketPackBuilder.Draft,
        files: List<MarketPackBuilder.SourceFile>,
    ): MarketPackBuilder.DraftProblem? {
        if (draft.kind != MarketContract.KIND_MOD) return null
        val (manifests, modules) = rootPairStems(files)
        val hasSource = files.any { f -> ModStore.hasErbExtension(f.path) || ModStore.hasErhExtension(f.path) }
        return if (!hasSource && manifests.any { it in modules }) {
            null
        } else {
            MarketPackBuilder.DraftProblem(
                ProblemCodes.MANIFEST_INVALID,
                "mod-pack 需要根目录同名 .manifest + .erbm 成品两件套且不含 .ERB/.ERH 源（当前路径例：${files.first().path}）",
                MarketPackBuilder.DraftProblem.Reason.MOD_PACK_SHAPE,
                MarketPackBuilder.DraftProblem.Field.KIND,
            )
        }
    }

    /** 收集 `files/` 直下 `.manifest` / `.erbm` 的主名集合（主名须非空且精确匹配）。 */
    private fun rootPairStems(files: List<MarketPackBuilder.SourceFile>): Pair<Set<String>, Set<String>> {
        val manifests = HashSet<String>()
        val modules = HashSet<String>()
        val prefix = MarketContract.CONTENT_DIR + "/"
        for (f in files) {
            val rel = packPath(f).removePrefix(prefix)
            if (rel.indexOf('/') >= 0) continue
            when {
                hasFoldedSuffix(rel, MOD_MANIFEST_SUFFIX) ->
                    manifests += rel.substring(0, rel.length - MOD_MANIFEST_SUFFIX.length)
                hasFoldedSuffix(rel, MOD_MODULE_SUFFIX) ->
                    modules += rel.substring(0, rel.length - MOD_MODULE_SUFFIX.length)
                else -> Unit
            }
        }
        return manifests to modules
    }

    private fun hasFoldedSuffix(name: String, suffix: String): Boolean =
        name.length > suffix.length &&
            name.regionMatches(name.length - suffix.length, suffix, 0, suffix.length, ignoreCase = true)

    /** 体积闸：解压后总量。单独一步是为了让拒因与另两类分开。 */
    private fun totalProblem(files: List<MarketPackBuilder.SourceFile>): MarketPackBuilder.DraftProblem? {
        val total = files.sumOf { it.bytes.size.toLong() }
        return if (total > MAX_UNPACKED_BYTES) {
            MarketPackBuilder.DraftProblem(
                MarketRejectCodes.UNPACKED_TOO_BIG,
                "解压后总量 $total 字节超过上限 $MAX_UNPACKED_BYTES 字节，请拆包",
                MarketPackBuilder.DraftProblem.Reason.TOTAL_TOO_BIG,
                args = listOf(MarketContract.humanBytes(total), MarketContract.humanBytes(MAX_UNPACKED_BYTES)),
            )
        } else {
            null
        }
    }

    /** 元数据形态闸（顺序与 Worker 侧 `manifestProblem` 一致，作者看到的第一条问题就相同）。 */
    private fun draftProblem(d: MarketPackBuilder.Draft): MarketPackBuilder.DraftProblem? =
        when {
            d.kind !in MarketContract.PUBLISH_KINDS -> MarketPackBuilder.DraftProblem(
                MarketRejectCodes.KIND_INVALID,
                "kind 必须是 ${MarketContract.PUBLISH_KINDS.joinToString(" / ")} 之一",
                MarketPackBuilder.DraftProblem.Reason.KIND,
                MarketPackBuilder.DraftProblem.Field.KIND,
            )
            !PACK_ID_RE.matches(d.id) -> MarketPackBuilder.DraftProblem(
                MarketRejectCodes.ID_INVALID,
                "包 id 只能用小写字母、数字、点、下划线、连字符（如 my.example.pack）",
                MarketPackBuilder.DraftProblem.Reason.ID,
                MarketPackBuilder.DraftProblem.Field.ID,
            )
            !isPackVersion(d.version) -> MarketPackBuilder.DraftProblem(
                MarketRejectCodes.VERSION_INVALID,
                "版本号要写成 1.0.0 这样三段数字",
                MarketPackBuilder.DraftProblem.Reason.VERSION,
                MarketPackBuilder.DraftProblem.Field.VERSION,
            )
            !isPackVersion(d.minAppVersion) -> MarketPackBuilder.DraftProblem(
                MarketRejectCodes.VERSION_INVALID,
                "最低客户端版本要写成 0.2.480 这样三段数字",
                MarketPackBuilder.DraftProblem.Reason.VERSION,
                MarketPackBuilder.DraftProblem.Field.VERSION,
            )
            d.name.isBlank() -> blankProblem("包名称", MarketPackBuilder.DraftProblem.Field.NAME)
            d.author.isBlank() -> blankProblem("署名", MarketPackBuilder.DraftProblem.Field.AUTHOR)
            d.license.isBlank() -> blankProblem("许可标注", MarketPackBuilder.DraftProblem.Field.LICENSE)
            d.summary?.isBlank() == true -> MarketPackBuilder.DraftProblem(
                ProblemCodes.MANIFEST_INVALID,
                "简介要么不填，要么写成有意义的内容",
                MarketPackBuilder.DraftProblem.Reason.BLANK,
                MarketPackBuilder.DraftProblem.Field.SUMMARY,
            )
            d.sourceUrl != null && !d.sourceUrl.startsWith("https://") -> MarketPackBuilder.DraftProblem(
                ProblemCodes.MANIFEST_INVALID,
                "来源链接必须是 https:// 开头的地址",
                MarketPackBuilder.DraftProblem.Reason.SOURCE_URL,
                MarketPackBuilder.DraftProblem.Field.SOURCE_URL,
            )
            else -> null
        } ?: textFieldsProblem(d)

    /** 空栏问题（name / author / license 共用形态）。 */
    private fun blankProblem(
        label: String,
        field: MarketPackBuilder.DraftProblem.Field,
    ) = MarketPackBuilder.DraftProblem(
        ProblemCodes.MANIFEST_INVALID,
        "${label}不能为空",
        MarketPackBuilder.DraftProblem.Reason.BLANK,
        field,
    )

    /** 元数据文本的形态闸（换行/控制字符与栏位长度）；合法返回 null。 */
    private fun textFieldsProblem(d: MarketPackBuilder.Draft): MarketPackBuilder.DraftProblem? =
        textProblem(d.name, MAX_NAME_CHARS, "包名称", MarketPackBuilder.DraftProblem.Field.NAME)
            ?: textProblem(d.author, MAX_AUTHOR_CHARS, "署名", MarketPackBuilder.DraftProblem.Field.AUTHOR)
            ?: textProblem(d.license, MAX_LICENSE_CHARS, "许可标注", MarketPackBuilder.DraftProblem.Field.LICENSE)
            ?: d.summary?.let { textProblem(it, MAX_SUMMARY_CHARS, "简介", MarketPackBuilder.DraftProblem.Field.SUMMARY) }

    /** 单行自由文本闸：不许换行/控制字符（会伪造 PR 标题行），长度按栏位上限。 */
    private fun textProblem(
        value: String,
        max: Int,
        label: String,
        field: MarketPackBuilder.DraftProblem.Field,
    ): MarketPackBuilder.DraftProblem? = when {
        value.any { it.code < FIRST_PRINTABLE_CHAR.code || it.code == DEL_CODE } -> MarketPackBuilder.DraftProblem(
            ProblemCodes.MANIFEST_INVALID,
            "${label}不能包含换行或控制字符",
            MarketPackBuilder.DraftProblem.Reason.CONTROL_CHARS,
            field,
        )
        value.length > max -> MarketPackBuilder.DraftProblem(
            ProblemCodes.MANIFEST_INVALID,
            "${label}最多 $max 个字符（现在 ${value.length} 个）",
            MarketPackBuilder.DraftProblem.Reason.TOO_LONG,
            field,
            // 栏名不进槽位：三语模板的 {0} 用该栏的本地化标签（fieldLabel），这里只带数字读数。
            args = listOf(max.toString(), value.length.toString()),
        )
        else -> null
    }
}
