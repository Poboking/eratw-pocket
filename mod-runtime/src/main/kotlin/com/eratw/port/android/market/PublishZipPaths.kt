/** C 档：依赖同包 jvmMain 的 MarketContract 常量（闭包不可独立搬）。 */
package com.eratw.port.android.market

/**
 * 发布侧「这个 zip 的内容根在哪」的纯路径规划（无 IO，可单测）。
 *
 * 作者点「选择 zip」时手上可能是两种东西，形态完全不同：
 *
 * 1. **市场容器**（本应用导出 / 旧版本地包）：根级 `pack.json` + `files/…`。改版重发走这条，
 *    内容根 = `files`，其余根级条目（清单）不算内容。
 * 2. **玩家自己的口上包**：游戏社区里流通的 zip 就是一层 `ERB` 目录加若干 .ERB（外加 `CSV/`、
 *    `resources/` 之类），**根本没有 `files/` 这一层**。以前这里只认第 1 种，于是选完 zip
 *    直接判「不像市场包」，玩家看到的是「选完什么反应都没有」。
 *
 * 两种形态都可能再套一层玩家命名的目录（`MY_KOJO/…`、`旧包整体重打包/MY_PACK/…`），
 * 所以规划是「最多剥两层」：先判 zip 根是不是容器，不是就剥一层包装壳，剥完再判一次容器。
 *
 * 规划规则（首条命中即用）：
 * - 有条目落在 `files/` 下 ⇒ 市场容器，内容根 = `files`（剥壳后同理，根 = `<壳>/files`）；
 * - 否则根 = 当前层；若这一层只有一个顶层目录、且这个目录不是游戏内容目录
 *   （`ERB`/`CSV`/`resources`/`sound`…这些是语义目录，剥掉会把 `ERB/x.ERB` 压成 `x.ERB`，
 *   装进游戏就错位），才把这个「包装壳」目录剥掉。
 *
 * [Plan.files] 是**相对 [Plan.root]** 的包内路径；从解包目录读文件必须经 [absolute]，
 * 直接用 `File(outDir, rel)` 会在容器 / 有壳形态上读到不存在的路径（2026-12-04 修）。
 *
 * 垃圾条目（`__MACOSX/`、`.DS_Store`、`Thumbs.db`、`._*` 资源叉）一律剔：它们是压缩工具留的
 * 噪音，进包只会让审阅 diff 变脏。
 */
object PublishZipPaths {

    /**
     * 规划结果：[root] 是内容根在 zip 里的相对前缀（""=zip 根，市场容器="files"），
     * [files] 是去前缀后的包内路径，[manifest] 是清单在 zip 里的相对路径（没有 = null）。
     */
    class Plan(
        val root: String,
        val files: List<String>,
        /** `pack.json` 在 zip 里的实际位置：只用于表单预填（改版重发）。 */
        val manifest: String?,
    )

    /** 游戏内容目录（小写）：它们是语义层级，剥掉会改变安装落点，所以不当「包装壳」处理。 */
    private val ERA_CONTENT_DIRS = setOf(
        "erb", "csv", "resources", "sound", "dat", "sav", "map", "font", "movie",
    )

    fun plan(paths: List<String>): Plan {
        val clean = cleaned(paths)
        // 三层形态各算一个候选，取第一个不是 null 的：zip 根容器 → 壳内容器 → 当前层当散装内容。
        // 单出口写成一串 Elvis 是为了守住 detekt ReturnCount（限 2），判定顺序就是上面这条。
        val atRoot = containerOf(clean, prefix = "")
        val first = clean.firstOrNull()?.substringBefore('/').orEmpty()
        val wrapped = atRoot == null &&
            first.isNotEmpty() &&
            clean.all { it.startsWith("$first/") } &&
            first.lowercase() !in ERA_CONTENT_DIRS
        val inner = if (wrapped) clean.map { it.removePrefix("$first/") }.filter { it.isNotEmpty() } else clean
        return atRoot
            ?: (if (wrapped) containerOf(inner, prefix = first) else null)
            ?: Plan(
                root = if (wrapped) first else "",
                files = loose(inner),
                manifest = if (wrapped) null else manifestOf(clean),
            )
    }

    /** 归一（反斜杠 / 首尾斜杠）+ 剔垃圾 + 去重：后面所有判定都只认这份形态。 */
    private fun cleaned(paths: List<String>): List<String> = paths.asSequence()
        .map { it.replace('\\', '/').trim('/') }
        .filter { it.isNotEmpty() }
        .filterNot(::isJunk)
        .distinct()
        .toList()

    /** 包内相对路径 → 解包目录里的实际相对路径（内容根 + 包内路径）。 */
    fun absolute(plan: Plan, rel: String): String = if (plan.root.isEmpty()) rel else "${plan.root}/$rel"

    /**
     * 这一层是不是市场容器：有条目落在 `files/` 下即成立。
     * [prefix] 是剥掉的包装壳（空 = 当前就在 zip 根），拼回 [Plan.root] / [Plan.manifest] 用。
     */
    private fun containerOf(paths: List<String>, prefix: String): Plan? {
        val contentPrefix = MarketContract.CONTENT_DIR + "/"
        val under = paths.filter { it.startsWith(contentPrefix) }
            .map { it.removePrefix(contentPrefix) }
            .filter { it.isNotEmpty() }
        if (under.isEmpty()) return null
        return Plan(join(prefix, MarketContract.CONTENT_DIR), under, join(prefix, MarketContract.MANIFEST_FILE))
    }

    /** 散装形态：当前层全部当内容，清单剔出去（它只用于预填）。 */
    private fun loose(paths: List<String>): List<String> = paths.filter { it != MarketContract.MANIFEST_FILE }

    /** 当前层根级清单的相对位置（没有 = null）。 */
    private fun manifestOf(paths: List<String>): String? =
        paths.firstOrNull { it == MarketContract.MANIFEST_FILE }

    private fun join(prefix: String, rel: String): String = if (prefix.isEmpty()) rel else "$prefix/$rel"

    private fun isJunk(path: String): Boolean {
        val name = path.substringAfterLast('/')
        return path.startsWith("__MACOSX/") ||
            path.contains("/__MACOSX/") ||
            name == ".DS_Store" ||
            name == "Thumbs.db" ||
            name.startsWith("._")
    }
}
