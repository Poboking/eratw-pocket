package com.eratw.port.platform.audio

import com.kotera.port.core.audio.ChannelDecoder
import com.kotera.port.core.mod.EraA3AssetOverlay
import com.kotera.port.core.mod.ModDx3AssetMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * BGM 覆盖解析口的安全闸定向用例：[FileSoundSourceResolver.locate] 必须经 core 单源安全闸
 * （`Target.resolveSafeFile`：包名/资源名形态、非符号链接、canonical 不逃出 gameRoot/包目录、
 * 不超单件字节上限），不在这里另拼 `resourcePath` 直接判 `isFile`。
 *
 * 合法 mod 目标照旧命中；形态非法（包名带路径段）的目标即使盘上已存在也必须被闸住并回落官方。
 */
class FileSoundSourceResolverSafeGateTest {

    private fun mkDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun writeFile(file: File) {
        file.parentFile?.mkdirs()
        Files.write(file.toPath(), byteArrayOf(1, 2, 3, 4))
    }

    private object StubDecoder : ChannelDecoder {
        override val totalSeconds: Double get() = 0.0
        override val positionSeconds: Double get() = 0.0
        override fun seekTo(seconds: Double) = Unit
    }

    @Test
    fun `合法 mod BGM 目标经安全闸命中而非回落官方`() {
        val root = mkDir("rv1u-root-")
        val soundDir = File(root, "sound")
        writeFile(File(root, "mods/rt2/validpkg.assets/mod.mp3"))

        val map = EraA3AssetOverlay.collect(listOf("validpkg")) {
            ModDx3AssetMap.Sidecar(
                "validpkg",
                listOf(ModDx3AssetMap.Entry(ModDx3AssetMap.Kind.BGM, "mod.mp3", "mod.mp3")),
                ok = true,
                diagnostics = emptyList(),
            )
        }
        val opened = mutableListOf<File>()
        val resolver = FileSoundSourceResolver(soundDir, root, map) { file ->
            opened += file
            StubDecoder
        }

        val decoder = resolver.resolve("mod.mp3")
        assertNotNull(decoder)
        assertEquals(1, opened.size)
        assertEquals(
            File(root, "mods/rt2/validpkg.assets/mod.mp3").absolutePath,
            opened[0].absolutePath,
        )
    }

    @Test
    fun `包名形态非法的覆盖目标被闸住并回落官方 sound`() {
        val root = mkDir("rv1u-root-unsafe-")
        val soundDir = File(root, "sound")
        writeFile(File(soundDir, "bgm.mp3"))
        // 盘上先把非法形态拼出的目录/文件造出来：旧的「另拼 resourcePath 判 isFile」会放行它，
        // 安全闸则必须在触盘判定前按形态拒掉。
        writeFile(File(root, "mods/rt2/bad/pkg.assets/x.mp3"))

        val map = EraA3AssetOverlay.collect(listOf("bad/pkg")) {
            ModDx3AssetMap.Sidecar(
                "bad/pkg",
                listOf(ModDx3AssetMap.Entry(ModDx3AssetMap.Kind.BGM, "bgm.mp3", "x.mp3")),
                ok = true,
                diagnostics = emptyList(),
            )
        }
        val opened = mutableListOf<File>()
        val resolver = FileSoundSourceResolver(soundDir, root, map) { file ->
            opened += file
            StubDecoder
        }

        val decoder = resolver.resolve("bgm.mp3")
        assertNotNull(decoder)
        assertEquals(1, opened.size)
        assertEquals(
            File(soundDir, "bgm.mp3").absolutePath,
            opened[0].absolutePath,
        )
    }

    @Test
    fun `无映射且官方文件不存在时解析返回 null 且不打开任何文件`() {
        val root = mkDir("rv1u-root-miss-")
        val soundDir = File(root, "sound")
        val opened = mutableListOf<File>()
        val resolver = FileSoundSourceResolver(soundDir, root, EraA3AssetOverlay.AssetMap.EMPTY) { file ->
            opened += file
            StubDecoder
        }

        assertNull(resolver.resolve("nope.mp3"))
        assertEquals(0, opened.size)
    }
}
