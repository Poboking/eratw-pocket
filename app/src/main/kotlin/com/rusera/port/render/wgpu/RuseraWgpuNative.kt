package com.rusera.port.render.wgpu

/**
 * Rusera wgpu 渲染核心的 JNI 出口（`librusera_wgpu.so`）。
 *
 * 与 Rusera `crates/android-jni` 导出的
 * `Java_com_rusera_port_render_wgpu_WgpuNative_*` 符号逐字符对应。
 */
internal object WgpuNative {

    @JvmStatic
    external fun create(surface: Any, widthPx: Int, heightPx: Int): Long

    @JvmStatic
    external fun destroy(handle: Long)

    @JvmStatic
    external fun registerFont(handle: Long, family: String, ttf: ByteArray): Int

    @JvmStatic
    external fun submitFrame(handle: Long, frameIr: ByteArray): Int

    @JvmStatic
    external fun readPixels(handle: Long): ByteArray

    @JvmStatic
    external fun readPresentedSourceRgba(handle: Long): ByteArray

    @JvmStatic
    external fun setPost(handle: Long, fx: FloatArray): Int

    @JvmStatic
    external fun resize(handle: Long, widthPx: Int, heightPx: Int)

    @JvmStatic
    external fun lastStats(handle: Long): LongArray

    @JvmStatic
    external fun lastTextGeometry(handle: Long): FloatArray

    @JvmStatic
    external fun lastError(handle: Long): String

    @JvmStatic
    external fun adapterSummary(handle: Long): String
}

/** Rusera 资源带 JNI 出口（与 [WgpuNative] 同属 `librusera_wgpu.so`）。 */
internal object WgpuNativeAssets {

    @JvmStatic
    external fun uploadAssets(handle: Long, bundle: ByteArray): IntArray

    @JvmStatic
    external fun setTexturePolicy(handle: Long, format: Int): Int

    @JvmStatic
    external fun uploadKtx2(handle: Long, textureId: Long, generation: Int, ktx2: ByteArray): Int
}