/** C 档：java.io.File + 依赖未上移的 core-vm mod.ModDx3AssetMap 与本模块 ModStore。 */
package com.eratw.port.android

import com.kotera.port.core.mod.ModDx3AssetMap
import com.kotera.port.platform.storage.ModStore
import java.io.File

/**
 * RT2 盘面布局的唯一单源（Wave 2A-Part2 下沉）。
 *
 * 这些常量与方法原先挂在 app 的 `ModRuntimeAssembly` 上；下沉到 :mod-runtime 后由本对象拥有，
 * app 侧同名成员保留为**委托**（源码/二进制兼容，调用点零改动）。
 *
 * 现状：manifest 目录 = `mods/rt2/`（与 R7 补丁 mods 面分域）；注册表 bin 落游戏根，
 * 与 global.sav 同层（运行期生成物，不随包）。
 */
object ModRt2Paths {

    /** RT2 Kotlin manifest 子目录名（挂在 [ModStore.modsDirFor] 即 `mods/` 之下，与 R7 补丁面分域）。 */
    const val RT2_MANIFEST_DIR_NAME: String = "rt2"

    /** manifest 载体扩展名（modgen 的产出约定，ManifestProdChainTest 同名）。 */
    const val MANIFEST_EXTENSION: String = ".manifest"

    /** 全局注册表 bin 落位文件名（gameRoot 根、与 global.sav 同层；era-arch-v61u.md:160/:243）。 */
    const val REGISTRY_BIN_NAME: String = "rt2_pkg_registry.bin"

    /** 本局 RT2 manifest 目录：`mods/rt2/`（与 R7 补丁 mods 面分域；目录缺失 = 空清单）。 */
    fun manifestDirFor(gameRoot: File): File = File(ModStore.modsDirFor(gameRoot), RT2_MANIFEST_DIR_NAME)

    /** 导入链产物包名前缀（[ModPackageIds.forSourceNames] / [ModPackageIds.forDeclaredPackageId] 共用）。 */
    const val PACKAGE_ID_PREFIX: String = "kojo-"

    /** ERB 模块容器扩展名（erbcc compile-module 产物，装载收集面同源）。 */
    const val MODULE_EXTENSION: String = ".erbm"

    /** provenance 侧车扩展名（RT2 MODGC 新增，只记留档源名）。 */
    const val SOURCES_EXTENSION: String = ".sources"

    /** 内容指纹侧车扩展名（Lane O）：.sources 同源的摘要集合；可选件，缺失退回 mtime 判据。 */
    const val FINGERPRINT_EXTENSION: String = ".sources.sha256"

    /** 资源目录后缀：mods/rt2/<packageId>.assets/（目录成员，不是文件成员）。 */
    const val ASSET_DIR_SUFFIX: String = ".assets"

    /** 随包角色模板目录后缀（ERA-A2 收录面）：mods/rt2/<packageId>.chara/（目录成员）。 */
    const val CHARA_DIR_SUFFIX: String = ".chara"

    /** 覆盖侧车扩展名（单源 = core-vm ModDx3AssetMap.SIDECAR_EXTENSION，直引不镜像）。 */
    val ASSETMAP_EXTENSION: String = ModDx3AssetMap.SIDECAR_EXTENSION

    /** 代码包运行期身份侧车扩展名：mods/rt2/<packageId>.codeid（只有带 code.mod 的包才写）。 */
    const val CODE_ID_EXTENSION: String = ".codeid"

    /**
     * 作者身份台账侧车扩展名（C1）：`mods/rt2/<packageId>.packid`，内容 = `eratw-pack.json`
     * 里作者自述的 `packageId`。
     *
     * 为什么需要它：源包磁盘身份由**源文件名集合**派生（[ModPackageIds.forSourceNames]），
     * 作者改一次文件名就派生出一个新包 ⇒ 旧包残留、同一作者包裂成两份身份与两段 storage。
     * 侧车把「作者自述包名 → 本盘身份」钉在盘上，重导时按自述包名找回原身份（原地替换）。
     *
     * 只有**采信到自述包名**的包才写：无 pack.json 的老包没有可映射的作者身份，行为不变。
     * 与 `.codeid`（代码包运行期身份）不同域——那是「装载端认哪个包」，这里是「导入端认哪份盘上产物」。
     */
    const val PACK_ID_EXTENSION: String = ".packid"

    /** 过程残留清理的保守时间窗（24 小时）：不误删在途 tmp，两个清理面共用这一份。 */
    const val RESIDUE_GC_MIN_AGE_MILLIS: Long = 24L * 60L * 60L * 1000L

    /**
     * 残留文件/目录是否已过 [RESIDUE_GC_MIN_AGE_MILLIS] 时间窗（⇒ 允许清理）。
     *
     * lastModified 不可读（返回小于等于 0）⇒ 保守保留；未来时间戳按「不够旧」保留。
     */
    fun residuePastGcWindow(file: File, nowMillis: Long): Boolean {
        val modified = file.lastModified()
        return modified > 0L && nowMillis - modified >= RESIDUE_GC_MIN_AGE_MILLIS
    }

    /**
     * 无 journal 的裸 .bak 判死时间窗（30 天）：正式名缺失、目录里又没有未收口 journal 时，
     * 这份备份已经不可能被任何自动路径消费（回放只认 journal），只有在对应包**整包已无成员**
     * 时才允许清理。
     *
     * 为什么比在途残留的 24 小时长得多：24 小时窗治的是「别误删在途写」；这里治的是
     * 「旧版唯一副本」——多留 29 天是给「玩家自己把 .bak 改名救回」留的余地，超过一个月且
     * 包已一点不剩时，那份 .bak 已不可能再组成可运行包（容器与 manifest 单向配对），
     * 继续占盘没有收益。判据落在 [ModPackageInventory] 的事务残留清理面，本常量是唯一时间源。
     */
    const val ORPHAN_BAK_GC_MIN_AGE_MILLIS: Long = 30L * 24L * 60L * 60L * 1000L

    /** 裸 .bak 是否已过 [ORPHAN_BAK_GC_MIN_AGE_MILLIS] 时间窗（口径同 [residuePastGcWindow]）。 */
    fun orphanBakPastGcWindow(file: File, nowMillis: Long): Boolean {
        val modified = file.lastModified()
        return modified > 0L && nowMillis - modified >= ORPHAN_BAK_GC_MIN_AGE_MILLIS
    }

    /**
     * 一个包在 mods/rt2/ 下由导入链写出的全部文件产物（写序即名单序）：
     * provenance → 内容指纹 → 身份台账 → manifest → 容器 → 覆盖侧车 → 代码身份侧车。
     *
     * 目录成员（.assets / .chara）与设置侧车不在名单里，由各删除面按后缀常量整树删。
     */
    fun memberNames(packageId: String): List<String> = listOf(
        packageId + SOURCES_EXTENSION,
        packageId + FINGERPRINT_EXTENSION,
        packageId + PACK_ID_EXTENSION,
        packageId + MANIFEST_EXTENSION,
        packageId + MODULE_EXTENSION,
        packageId + ASSETMAP_EXTENSION,
        packageId + CODE_ID_EXTENSION,
    )
}
