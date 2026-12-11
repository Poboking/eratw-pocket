package com.eratw.port.platform.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * 一次「清理已导入素材」的读数（只描述文件系统事实，不写玩家句子）。
 *
 * 七个字段各说一件事：删掉几个文件、删掉多少字节（按删除前的长度累计）、有几个被玩家导入
 * 覆盖过的随包文件按 assets 原字节还原了、有几个随包文件原样留着、顺手剪掉几个空目录、
 * 逐条失败取证、以及「整批没做」的原因。
 *
 * [failures] 的行格式与 `ResourcePackReport.skippedSamples` 同口径：
 * 「相对游戏根的路径 —— 原因原话」，路径一律 `/` 分隔，方便玩家把这行原文贴过来取证。
 * [error] 与 [failures] 的分工：前者是「整批一个字节都没动」（基准清单读不到），
 * 后者是「跑过了，但这一条没做成」—— 两者不许混用。
 */
data class ResourcePackCleanupReport(
    val deletedFiles: Int,
    val deletedBytes: Long,
    val restoredBaseFiles: Int,
    val keptBaseFiles: Int,
    val prunedDirs: Int,
    /** 逐条失败取证（格式 `<相对路径> —— <原因>`，与 ResourcePackReport.skippedSamples 同口径）。 */
    val failures: List<String>,
    /** 整批没做：原因原话（基准清单读不到等）；null = 正常跑过。 */
    val error: String? = null,
)

/**
 * 设置页 Mod 档「导入资源」卡上的**清除已导入素材**（BGM / 背景图）在存储层的那一半。
 *
 * ## 为什么不能整片删目录
 *
 * 随包基线素材就长在这两棵树里（`app/build.gradle.kts` 实测 `resources/` 约 328 MB、
 * 3,399 个文件，`sound/` 约 6.7 MB、52 个文件）。`deleteRecursively` 会连游戏自带素材一起
 * 抹掉，属于不可恢复的破坏面，所以这里**逐文件**判「这份文件是玩家导入的，还是随包就有的」。
 *
 * ## 判基准的两个来源（取并集，越并越保守）
 *
 * 1. 盘上文件级摘要 [GameAssetInstaller.readDataDigest]（随包解包器写的
 *    `update/data-digest.txt`）里的相对路径表；
 * 2. APK assets 自身这棵只读树 [GameAssetTree]：`openFile(rel) != null` 即「随包有这条路径」。
 *
 * 两个来源判「是基准」的并集才算基准 —— 任何一边说随包有，就**不删**。判据的实现见
 * [isBase]：拿不准（例如读 assets 抛异常）时一律当基准。
 *
 * ## 基准源存活闸
 *
 * 摘要读不到（null）且 assets 树也给不出 `CSV` 目录清单时，判「基准清单读不到」，
 * **一个字节都不删**，只回 [ResourcePackCleanupReport.error]。理由是开发包（跳过资产解包）
 * 与手工拷来的游戏根都可能没有摘要：此时把「不在基准里」误判成「玩家导入」会清掉整棵语料。
 * `CSV` 是随包必有的探针目录（随包四类目录 CSV/resources/sound/plugins 之一）。
 *
 * ## 清理范围
 *
 * - [MaterialTarget.BACKGROUND] → `<gameRoot>/resources/背景图` 子树；
 * - [MaterialTarget.BGM] → `<gameRoot>/sound` **整个子树**。不止 `sound/游戏bgm`：标准形态的包
 *   会把音频投到 `sound/<地点>/`，那正是 `StructureNoteKind.BGM_OUTSIDE_GAME_BGM` 点出的
 *   「导了也不响」形态；`sound` 是纯音频域，非基准文件删掉是安全的。
 *
 * 范围目录按**段**大小写不敏感定位（与 `ResourcePackStore.scanStatus` 同一手法）；
 * 范围目录不存在 ⇒ 计数全 0、[ResourcePackCleanupReport.error] 为 null（无事可做，不是失败）。
 *
 * ## 安全闸
 *
 * 1. **canonical 边界闸**：每个候选文件的 canonical 路径必须以范围根 canonical 路径 +
 *    分隔符开头，否则只记 [ResourcePackCleanupReport.failures] 并跳过（不删、不还原）；
 * 2. 只处理 `isFile` 的真文件（目录不删；符号链接跟随后的越界由第 1 条兜底）；
 * 3. 候选文件先收集再按相对路径字典序排序，报告与用例可复现；
 * 4. 剪空目录只从**范围根以内**自最深层往上做，范围根本身永不删；
 * 5. 两趟遍历都带 canonical 去重：链接成环（子目录指回祖先）不会把一次清理拖成死循环。
 *
 * TODO(verify)：摘要里的相对路径是解包器按 APK 条目原样大小写写的，而盘上目录名若被玩家
 * 改成别的大小写（`resources` → `Resources`），[isBase] 的摘要匹配会落空，此时只能靠
 * assets 那一支兜底。卡点：Android 的 `AssetManager` 也是大小写敏感的，真机上没有可靠的
 * 「同一条路径按大小写折叠」对照物；本层不猜，改由 assets 分支保守兜底。
 */
object ResourcePackCleanup {

    /** 一次清理的入口：跑完就回读数，任何失败都折进 [ResourcePackCleanupReport]。 */
    fun clear(gameRoot: File, target: MaterialTarget, base: GameAssetTree?): ResourcePackCleanupReport =
        clearScopes(gameRoot, listOfNotNull(scopeOf(gameRoot, target)), base, forgetOwned = false)

    /**
     * 立绘面清理（ASSET-OWN-1 L4）：[ResourcePackStore.PORTRAIT_DIRS] 三个目录整面清。
     *
     * 与 [clear] 同一套「基准 vs 玩家导入」判据（摘要 ∪ APK assets），另外**顺手划掉
     * [UserAssetOwnership] 里对应的行** —— 否则玩家点完「清理素材」，白名单还记着那些路径，
     * 下一次冷启会把刚还原的官方图当成「玩家所有」而不做自愈（清单与盘上事实必须同拍）。
     *
     * 本机实测判据（契约 §0.5 没给的那条）：立绘**随包进 APK assets**（`app/build.gradle.kts:73`
     * 的随包口径 + `stageGameAssets`），解包器同时把整棵 assets 写进文件级摘要 ⇒ 清理时
     * 官方立绘走「按 assets 还原」而不是「删除」。删掉的只是导入新增、随包没有的图。
     */
    fun clearPortraits(gameRoot: File, base: GameAssetTree?): ResourcePackCleanupReport {
        val scopes = ResourcePackStore.PORTRAIT_DIRS.mapNotNull { dir ->
            val root = File(gameRoot, dir)
            if (!runCatching { root.isDirectory }.getOrDefault(false)) return@mapNotNull null
            Scope(
                root,
                dir,
                canonicalPath(root).trimEnd(File.separatorChar) + File.separatorChar,
            )
        }
        return clearScopes(gameRoot, scopes, base, forgetOwned = true)
    }

    /**
     * 设置页「清除已导入的素材」的**单按钮语义**：背景图档位顺带清立绘面（ASSET-OWN-1 L4）。
     *
     * 为什么合成一次调用而不是让壳层调两次：读数必须是一份（`ClearSucceeded` 只带一份
     * [ResourcePackCleanupReport]）；分两次拼会在「第一次成功、第二次基准读不到」时把成功
     * 报成失败，或者反过来。两段各自跑完，读数按字段相加、失败取证拼接，`error` 只在
     * **两段都没跑成**时保留（一段跑成了就不是「一个字节都没动」）。
     */
    fun clearMaterialsAndPortraits(
        gameRoot: File,
        target: MaterialTarget,
        base: GameAssetTree?,
    ): ResourcePackCleanupReport {
        val material = clear(gameRoot, target, base)
        if (target != MaterialTarget.BACKGROUND) return material
        val portraits = clearPortraits(gameRoot, base)
        val anyRan = material.error == null || portraits.error == null
        return ResourcePackCleanupReport(
            deletedFiles = material.deletedFiles + portraits.deletedFiles,
            deletedBytes = material.deletedBytes + portraits.deletedBytes,
            restoredBaseFiles = material.restoredBaseFiles + portraits.restoredBaseFiles,
            keptBaseFiles = material.keptBaseFiles + portraits.keptBaseFiles,
            prunedDirs = material.prunedDirs + portraits.prunedDirs,
            failures = material.failures + portraits.failures,
            error = if (anyRan) null else material.error ?: portraits.error,
        )
    }

    /** [clear] / [clearPortraits] 的共同本体：范围可以是多棵子树，判据与安全闸完全相同。 */
    private fun clearScopes(
        gameRoot: File,
        scopes: List<Scope>,
        base: GameAssetTree?,
        forgetOwned: Boolean,
    ): ResourcePackCleanupReport {
        val digestPaths = GameAssetInstaller.readDataDigest(gameRoot)?.entries?.keys
        val unusable = scopes.isEmpty() || (digestPaths == null && !baseIsAlive(base))
        if (unusable) return emptyReport(if (scopes.isEmpty()) null else BASE_UNREADABLE)

        val candidates = collectCandidates(scopes)
        val tally = Tally()
        for ((file, rel) in candidates.sortedBy { it.second }) {
            val scope = scopes.firstOrNull { rel == it.relPrefix || rel.startsWith("${it.relPrefix}/") }
            val result = if (scope == null || !isWithinScope(scope, file)) {
                CandidateResult(CandidateAction.KEPT, OUT_OF_SCOPE)
            } else {
                clearOne(file, rel, digestPaths, base)
            }
            tally.record(rel, result)
        }

        // 清理过的路径一律从所有权清单里划掉：删掉的没了、还原的回到官方，两种都不该再
        // 被当成「玩家所有」而挡下一轮自愈（清单与盘上事实同拍）。
        if (forgetOwned && candidates.isNotEmpty()) {
            runCatching { UserAssetOwnership.forget(gameRoot, candidates.map { it.second }) }
        }

        return tally.report(scopes.sumOf { pruneEmptyDirs(it) })
    }

    /** 单条候选的结局（[clearScopes] 只做计数与取证，判据全在 [clearOne]）。 */
    private enum class CandidateAction { DELETED, RESTORED, KEPT }

    private class CandidateResult(
        val action: CandidateAction,
        val failure: String? = null,
        /** 删除动作的字节数：必须**删之前**取（删完 `length()` 恒为 0）。 */
        val bytes: Long = 0L,
    )

    /** 逐文件计数与失败取证（把 `var` 计数从主流程里挪出来，主流程只剩「分类 + 记账」）。 */
    private class Tally {
        private var deletedFiles = 0
        private var deletedBytes = 0L
        private var restoredBaseFiles = 0
        private var keptBaseFiles = 0
        private val failures = ArrayList<String>()

        fun record(rel: String, result: CandidateResult) {
            when (result.action) {
                CandidateAction.DELETED -> {
                    deletedFiles++
                    deletedBytes += result.bytes
                }
                CandidateAction.RESTORED -> restoredBaseFiles++
                CandidateAction.KEPT -> keptBaseFiles++
            }
            result.failure?.let { failures += "$rel —— $it" }
        }

        fun report(prunedDirs: Int): ResourcePackCleanupReport = ResourcePackCleanupReport(
            deletedFiles = deletedFiles,
            deletedBytes = deletedBytes,
            restoredBaseFiles = restoredBaseFiles,
            keptBaseFiles = keptBaseFiles,
            prunedDirs = prunedDirs,
            failures = failures,
        )
    }

    /**
     * 收集候选（canonical 去重，防链接成环把一次清理拖成死循环）。
     *
     * [visited] 显式读取：同一 canonical 目录重复进入（符号链接指回祖先成环）时 onEnter 返回
     * false，walkTopDown 据此跳过该目录；首次进入返回 true。
     */
    private fun collectCandidates(scopes: List<Scope>): List<Pair<File, String>> {
        val candidates = ArrayList<Pair<File, String>>()
        val visited = HashSet<String>()
        for (scope in scopes) {
            runCatching {
                scope.root.walkTopDown()
                    .onEnter { dir ->
                        val canonical = canonicalPath(dir)
                        if (visited.contains(canonical)) {
                            false // 重复 canonical（链接成环）：跳过该目录，不无限下钻
                        } else {
                            visited.add(canonical)
                            true
                        }
                    }
                    .forEach { file ->
                        if (file.isFile) candidates += file to relOf(scope, file)
                    }
            }
        }
        return candidates
    }

    /**
     * 单条候选的裁决：不是基准 ⇒ 删；是基准但拿不到原字节 ⇒ 留；
     * 是基准且被覆盖 ⇒ 按 assets 还原（还原失败只记取证，不删文件）。
     */
    private fun clearOne(
        file: File,
        rel: String,
        digestPaths: Set<String>?,
        base: GameAssetTree?,
    ): CandidateResult = when {
        !isBase(rel, digestPaths, base) -> {
            val size = file.length()
            val outcome = runCatching { file.delete() }
            if (outcome.getOrDefault(false)) {
                CandidateResult(CandidateAction.DELETED, bytes = size)
            } else {
                CandidateResult(CandidateAction.KEPT, deleteFailureReason(outcome.exceptionOrNull()))
            }
        }
        // 有摘要没 assets：知道它是随包的，但拿不到原字节 ⇒ 不猜、不删。
        base == null -> CandidateResult(CandidateAction.KEPT)
        else -> restoreOrKeep(base, rel, file)
    }

    /** 基准文件：先比字节数（assets 给得出 STORED 长度时）再逐块比内容，两步都等才算「没被覆盖」。 */
    private fun restoreOrKeep(base: GameAssetTree, rel: String, file: File): CandidateResult {
        val declared = runCatching { base.fileSize(rel) }.getOrNull()
        val sameLength = declared == null || declared == file.length()
        val unchanged = sameLength && runCatching { assetEqualsDisk(base, rel, file) }.getOrDefault(false)
        if (unchanged) return CandidateResult(CandidateAction.KEPT)
        val restore = runCatching { restoreFromAsset(base, rel, file) }
        return if (restore.getOrDefault(false)) {
            CandidateResult(CandidateAction.RESTORED)
        } else {
            val reason = restore.exceptionOrNull()?.let { restoreFailureReason(it) } ?: ASSET_BYTES_MISSING
            CandidateResult(CandidateAction.KEPT, reason)
        }
    }
    // ------------------------------------------------------------------
    // 范围根：逐段大小写不敏感定位
    // ------------------------------------------------------------------

    /** 清理范围：根目录 + 相对游戏根的前缀 + 用于边界闸的 canonical 前缀。 */
    private class Scope(val root: File, val relPrefix: String, val canonicalPrefix: String)

    /**
     * 按 [target] 定位范围根；`resources` 与 `背景图` 逐段各找一次（大小写不敏感）。
     *
     * 任一段不存在就返回 null —— 调用方按「无事可做」处理（不是失败）。
     */
    private fun scopeOf(gameRoot: File, target: MaterialTarget): Scope? {
        val root = when (target) {
            MaterialTarget.BACKGROUND -> {
                val resources = findChild(gameRoot, ResourcePackStore.RESOURCES_DIR) ?: return null
                findChild(resources, ResourcePackStore.BACKGROUND_DIR) ?: return null
            }
            MaterialTarget.BGM -> findChild(gameRoot, ResourcePackStore.SOUND_DIR) ?: return null
        }
        return Scope(root, relOfGameRoot(gameRoot, root), canonicalPath(root).trimEnd(File.separatorChar) + File.separatorChar)
    }

    /** 目录下按段名找子目录（大小写不敏感）；不存在/不是目录/读不了都返回 null。 */
    private fun findChild(parent: File, name: String): File? =
        runCatching {
            parent.listFiles()?.firstOrNull { it.isDirectory && it.name.equals(name, ignoreCase = true) }
        }.getOrNull()

    // ------------------------------------------------------------------
    // 判基准
    // ------------------------------------------------------------------

    /**
     * 基准源存活闸：摘要读不到时，还认不认得出「随包有哪些目录」。
     *
     * 判据 = assets 树能列出 `CSV` 的非空子项表（随包必有 CSV，其余三条是 resources / sound /
     * plugins）。拿不到就返回 false ⇒ 调用方整批不动。
     */
    private fun baseIsAlive(base: GameAssetTree?): Boolean {
        if (base == null) return false
        val listing = runCatching { base.listDir(CSV_PROBE_DIR) }.getOrNull() ?: return false
        return listing.isNotEmpty()
    }

    /**
     * 这条相对路径是不是随包基准：两个权威来源取并集（任一说是，就是）。
     *
     * assets 那一支的流必须关（`use`）。读 assets 抛异常时**保守当基准**，宁可少删一个文件，
     * 也不赌「读不到 ⇒ 不是随包的」。
     */
    private fun isBase(rel: String, digestPaths: Set<String>?, base: GameAssetTree?): Boolean {
        if (digestPaths != null && digestPaths.contains(rel)) return true
        if (base == null) return false
        val outcome = runCatching { base.openFile(rel)?.use { true } ?: false }
        return outcome.getOrDefault(true)
    }

    // ------------------------------------------------------------------
    // 还原被覆盖的基准文件：同目录临时文件 + 改名
    // ------------------------------------------------------------------

    /** assets 流与盘上文件内容是否逐字节相同（分块比，不把整份素材读进内存）。 */
    private fun assetEqualsDisk(base: GameAssetTree, rel: String, disk: File): Boolean {
        val asset = base.openFile(rel) ?: return false
        asset.use { source ->
            FileInputStream(disk).use { onDisk ->
                val assetChunk = ByteArray(COPY_BUFFER)
                val diskChunk = ByteArray(COPY_BUFFER)
                while (true) {
                    val a = readChunk(source, assetChunk)
                    val d = readChunk(onDisk, diskChunk)
                    if (a != d) return false
                    if (a == 0) return true
                    for (i in 0 until a) {
                        if (assetChunk[i] != diskChunk[i]) return false
                    }
                }
            }
        }
    }

    /** 读满一块或读到 EOF；返回本次读到的字节数（0 = 已到末尾）。 */
    private fun readChunk(input: InputStream, buffer: ByteArray): Int {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) break
            read += n
        }
        return read
    }

    /**
     * 用 assets 的原字节把盘上文件覆盖写回：同目录临时文件 → 写满 → fsync → 改名。
     *
     * 与解包器 `ResourcePackStore.extractEntry` 同纪律（临时名带纳秒后缀，盘上合法存在
     * `x.clear-tmp` 这种名字时不会被抹掉）。assets 里根本没有这条路径时返回 false（不抛）；
     * 写失败抛 [IOException]，由调用方折成一条失败取证。
     */
    private fun restoreFromAsset(base: GameAssetTree, rel: String, target: File): Boolean {
        val source = base.openFile(rel) ?: return false
        val parent = target.parentFile ?: throw IOException("无法定位父目录：${target.name}")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("无法创建目录：${parent.path}")
        }
        val tmp = File(parent, "${target.name}.${System.nanoTime()}.$CLEAR_TMP_SUFFIX")
        try {
            source.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        out.write(buffer, 0, n)
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) {
                // Windows 上目标已存在时先删再改名（与 ResourcePackStore.replace 同口径）。
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("无法落盘：${target.name}")
            }
            return true
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    // ------------------------------------------------------------------
    // 剪空目录：范围根以内自最深层往上，范围根本身不删
    // ------------------------------------------------------------------

    /** 删除完成后剪空目录；只碰范围根以内、且 canonical 也在范围根以内的目录。 */
    private fun pruneEmptyDirs(scope: Scope): Int {
        val dirs = ArrayList<File>()
        val visited = HashSet<String>()
        runCatching {
            scope.root.walkTopDown()
                .onEnter { dir ->
                    val canonical = canonicalPath(dir)
                    if (visited.contains(canonical)) {
                        false // 重复 canonical（链接成环）：跳过该目录
                    } else {
                        visited.add(canonical)
                        true
                    }
                }
                .forEach { file ->
                    if (file.isDirectory && file.path != scope.root.path) dirs += file
                }
        }
        var pruned = 0
        for (dir in dirs.sortedByDescending { it.path.length }) {
            if (!isWithinScope(scope, dir)) continue
            val children = runCatching { dir.list() }.getOrNull()
            if (children == null || children.isNotEmpty()) continue
            if (runCatching { dir.delete() }.getOrDefault(false)) pruned++
        }
        return pruned
    }

    // ------------------------------------------------------------------
    // canonical 边界闸与路径口径
    // ------------------------------------------------------------------

    /** canonical 边界闸：路径解析（含符号链接）后必须仍在范围根之内。 */
    private fun isWithinScope(scope: Scope, file: File): Boolean =
        canonicalPath(file).startsWith(scope.canonicalPrefix)

    /** canonical 路径；解析失败（权限/坏链接）退回绝对路径，免得整批抛出去。 */
    private fun canonicalPath(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    /** 相对游戏根的路径，分隔符一律 `/`（摘要与失败取证都用这一种口径）。 */
    private fun relOfGameRoot(gameRoot: File, file: File): String =
        runCatching { file.relativeTo(gameRoot).path.replace('\\', '/') }.getOrElse { file.name }

    /** 范围根之内的文件 → 相对游戏根的路径（`resources/背景图/00/a.webp` 这种）。 */
    private fun relOf(scope: Scope, file: File): String {
        val inner = runCatching { file.relativeTo(scope.root).path.replace('\\', '/') }.getOrElse { file.name }
        return if (scope.relPrefix.isEmpty()) inner else "${scope.relPrefix}/$inner"
    }

    // ------------------------------------------------------------------
    // 取证原话（不是玩家可见文案：上屏由 app 层 copy 表按槽位包一层）
    // ------------------------------------------------------------------

    private fun deleteFailureReason(cause: Throwable?): String =
        if (cause == null) {
            "删除失败（文件系统返回 false）"
        } else {
            "删除失败（${cause.javaClass.simpleName}: ${cause.message}）"
        }

    private fun restoreFailureReason(cause: Throwable): String =
        "还原失败（${cause.javaClass.simpleName}: ${cause.message}）"

    private fun emptyReport(error: String? = null): ResourcePackCleanupReport = ResourcePackCleanupReport(
        deletedFiles = 0,
        deletedBytes = 0L,
        restoredBaseFiles = 0,
        keptBaseFiles = 0,
        prunedDirs = 0,
        failures = emptyList(),
        error = error,
    )

    /** 拷块大小：与解包器 `ResourcePackStore` 的 COPY_BUFFER 同量级（64 KiB）。 */
    private const val COPY_BUFFER = 64 * 1024

    /** 还原用的同目录临时文件后缀。 */
    private const val CLEAR_TMP_SUFFIX = "clear-tmp"

    /** 基准源存活闸的探针目录名（随包必有 CSV）。 */
    private const val CSV_PROBE_DIR = "CSV"

    /** 整批没做的原话：摘要与 assets 两条来源都读不到。 */
    private const val BASE_UNREADABLE =
        "基准清单读不到：既没有 update/data-digest.txt，APK 随包 assets 里也找不到 CSV 目录"

    private const val ASSET_BYTES_MISSING = "随包 assets 里读不到基准字节，未还原"

    private const val OUT_OF_SCOPE = "路径解析后越出清理范围（canonical 边界闸），已跳过"
}
