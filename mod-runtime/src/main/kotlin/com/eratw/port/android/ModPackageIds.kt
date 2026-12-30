/** 包身份派生：SHA-256 经 HashingPort（defaultHashingPort）；ModStore.compareNames 为同模块纯函数。 */
package com.eratw.port.android

import com.kotera.port.core.proc.defaultHashingPort
import com.kotera.port.platform.storage.ModStore

/**
 * 导入链包身份派生的**唯一实现**（E3 语义去重）。
 *
 * 两条派生共用同一套前缀 / 摘要截断 / 十六进制编码：
 * - 源包：[forSourceNames] = `kojo-` + sha256(去重后 diskName 按 [ModStore.compareNames] 排序、
 *   `\n` 连成整串) 前 4 字节（M2-4 裁定 3）；
 * - 纯资源包：[forDeclaredPackageId] = `kojo-` + sha256(作者自述包名) 前 4 字节（MODDX3-A3）。
 *
 * ## 为什么必须只有这一处
 *
 * 预览要用身份去「跳过本次包自己的 `<id>.media` 清单」，导入要用同一个身份落四件套。两份实现
 * 哪怕 hex 表或截断字节数差一位，就会变成「预览按身份 A 读旧版、导入按身份 B 落盘」——
 * 玩家看到的是「预览说首次安装、导入说替换」，或者旧包凭空消失。app 侧的
 * `ModImportController.packageIdFor` / `assetPackageIdFor` 与预览的
 * `ModImportPreview.sourcePackageId` 都只是**委托**，不许再写第二份摘要逻辑
 * （由 app 侧 `ModImportCriteriaUnityTest` 的结构闸钉住）。
 *
 * ## 身份是「名字集合」，不是「名字序列」
 *
 * [forSourceNames] 先对输入去重再排序：同一批留档源重复出现在名单里不该派生第二个身份。
 * 三处生产调用点（导入编译、重编、身份解析）都在各自上游按落盘名去过重，故盘上既有身份
 * 逐位不变；这里把「集合语义」显式钉进实现，是为了让「重复名 = 新身份」这种边界不再可能。
 */
object ModPackageIds {

    /** 身份取摘要前几字节（M2-4 裁定 3：8 位十六进制 = 4 字节）。 */
    const val PACKAGE_ID_BYTES: Int = 4

    /** 每字节两位十六进制字符。 */
    private const val HEX_CHARS_PER_BYTE: Int = 2

    /** 单字节取数值的掩码。 */
    private const val BYTE_MASK: Int = 0xFF

    /** 低半字节掩码（`value and 0x0F`）。 */
    private const val NIBBLE_MASK: Int = 0x0F

    /** 高半字节右移位数。 */
    private const val NIBBLE_BITS: Int = 4

    /** 十六进制小写表（与摘要前 4 字节同源；改大小写会换掉全部包身份 ⇒ 冻结）。 */
    private const val HEX_TABLE: String = "0123456789abcdef"

    /**
     * 源包身份：留档源名集合 → `kojo-` + sha256(排序后 join `\n`) 前 4 字节。
     *
     * 同集合重导 = 同 packageId = 原地替换；跨包身份语义归 M1-4，本函数不承担。
     */
    fun forSourceNames(diskNames: List<String>): String {
        val joined = diskNames
            .sortedWith { first, second ->
                // 主序按折叠比较；折叠相等（只差大小写）时用原文定序，保证「同一集合 →
                // 同一串」与输入顺序无关。这个次序与旧实现（末尾 a.compareTo(b)）逐位相同，
                // 因此既有包身份不变。
                val folded = ModStore.compareNames(first, second)
                if (folded != 0) folded else first.compareTo(second)
            }
            // 去重也必须按折叠口径：`distinct()` 用 equals，`a.ERB` 与 `A.ERB` 会被当成
            // 两个源名 ⇒ 同一批留档换个大小写就派生出第二个身份（多出一个包）。
            .distinctByAdjacentFolded()
            .joinToString("\n")
        return ModRt2Paths.PACKAGE_ID_PREFIX + digestPrefixHex(sha256(joined))
    }

    /** 纯资源包身份：作者自述包名 → `kojo-` + sha256(自述包名) 前 4 字节。 */
    fun forDeclaredPackageId(declaredPackageId: String): String =
        ModRt2Paths.PACKAGE_ID_PREFIX + digestPrefixHex(sha256(declaredPackageId))

    private fun sha256(text: String): ByteArray =
        defaultHashingPort().sha256(text.toByteArray(Charsets.UTF_8))

    /** 摘要前 [PACKAGE_ID_BYTES] 字节按高位先出转小写十六进制。 */
    private fun digestPrefixHex(digest: ByteArray): String {
        val hex = StringBuilder(PACKAGE_ID_BYTES * HEX_CHARS_PER_BYTE)
        for (index in 0 until PACKAGE_ID_BYTES) {
            val value = digest[index].toInt() and BYTE_MASK
            hex.append(HEX_TABLE[value ushr NIBBLE_BITS]).append(HEX_TABLE[value and NIBBLE_MASK])
        }
        return hex.toString()
    }
}

/**
 * 去掉「只差大小写」的相邻重复项（入参必须已按 [ModStore.compareNames] 排过序，
 * 折叠相等的项因此必然相邻）。保留首个，与「同名取先」的落盘去重口径一致。
 */
private fun List<String>.distinctByAdjacentFolded(): List<String> {
    val out = ArrayList<String>(size)
    for (name in this) {
        if (out.isEmpty() || ModStore.compareNames(out.last(), name) != 0) out += name
    }
    return out
}
