package com.eratw.port.android.render

import com.kotera.port.render.wgpu.JvmSurfaceRef
import com.kotera.port.render.wgpu.WgpuAssetPort
import com.kotera.port.render.wgpu.WgpuNativePort
import com.kotera.port.render.wgpu.WgpuSurface
import com.rusera.port.render.wgpu.WgpuNative
import com.rusera.port.render.wgpu.WgpuNativeAssets

/**
 * [WgpuNativePort] 的 Rusera JNI 实现：逐帧/资产调用转给 `librusera_wgpu.so`。
 *
 * Kotera 的 `render-wgpu` 门面（列布局、后处理参数、按钮层与诊断门面）保持不变，
 * 只替换底层 Rust 出口，避免在壳层复制渲染业务语义。
 */
internal class RuseraWgpuPort : WgpuNativePort, WgpuAssetPort {

    @Volatile
    private var loadError: String? = null

    @Volatile
    private var loaded: Boolean = false

    @Synchronized
    private fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary(LIB_NAME)
            loaded = true
            loadError = null
            true
        } catch (e: UnsatisfiedLinkError) {
            loadError = "装载 $LIB_NAME.so 失败（ABI 不匹配或 .so 未随包）：${e.message ?: "no detail"}"
            false
        }
    }

    override fun create(surface: WgpuSurface, widthPx: Int, heightPx: Int): Long {
        if (!ensureLoaded()) return 0L
        val raw = (surface as? JvmSurfaceRef)?.nativeRef ?: surface
        return WgpuNative.create(raw, widthPx, heightPx)
    }

    override fun destroy(handle: Long) {
        if (ensureLoaded()) WgpuNative.destroy(handle)
    }

    override fun registerFont(handle: Long, family: String, ttf: ByteArray): Int =
        if (!ensureLoaded()) FAILED else WgpuNative.registerFont(handle, family, ttf)

    override fun submitFrame(handle: Long, frameIr: ByteArray): Int =
        if (!ensureLoaded()) FAILED else WgpuNative.submitFrame(handle, frameIr)

    override fun readPixels(handle: Long): ByteArray? =
        if (!ensureLoaded()) null else WgpuNative.readPixels(handle).takeIf { it.isNotEmpty() }

    override fun readPresentedSourceRgba(handle: Long): ByteArray? =
        if (!ensureLoaded()) {
            null
        } else {
            WgpuNative.readPresentedSourceRgba(handle).takeIf { it.isNotEmpty() }
        }

    override fun setPost(handle: Long, fx: FloatArray): Int =
        if (!ensureLoaded()) FAILED else WgpuNative.setPost(handle, fx)

    override fun resize(handle: Long, widthPx: Int, heightPx: Int) {
        if (ensureLoaded()) WgpuNative.resize(handle, widthPx, heightPx)
    }

    override fun lastStats(handle: Long): LongArray? =
        if (!ensureLoaded()) null else WgpuNative.lastStats(handle)

    override fun lastTextGeometry(handle: Long): FloatArray? =
        if (!ensureLoaded()) null else WgpuNative.lastTextGeometry(handle)

    override fun lastError(handle: Long): String? =
        if (!ensureLoaded()) loadError ?: UNKNOWN_LOAD_FAILURE else WgpuNative.lastError(handle)

    override fun adapterSummary(handle: Long): String? =
        if (!ensureLoaded()) null else WgpuNative.adapterSummary(handle)

    override fun uploadAssets(handle: Long, bundle: ByteArray): IntArray? =
        if (!ensureLoaded()) null else WgpuNativeAssets.uploadAssets(handle, bundle)

    override fun setTexturePolicy(handle: Long, format: Int): Int =
        if (!ensureLoaded()) FAILED else WgpuNativeAssets.setTexturePolicy(handle, format)

    override fun uploadKtx2(handle: Long, textureId: Long, generation: Int, ktx2: ByteArray): Int =
        if (!ensureLoaded()) FAILED else WgpuNativeAssets.uploadKtx2(handle, textureId, generation, ktx2)

    private companion object {
        const val LIB_NAME = "rusera_wgpu"
        const val FAILED = -1
        const val UNKNOWN_LOAD_FAILURE = "librusera_wgpu.so 装载失败"
    }
}