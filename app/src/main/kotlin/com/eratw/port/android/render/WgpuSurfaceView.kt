package com.eratw.port.android.render

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.kotera.port.render.wgpu.JvmSurfaceRef
import com.kotera.port.render.wgpu.WgpuRenderer
import com.kotera.port.render.wgpu.WgpuSurface

/**
 * Android 的「surface 从哪来」：把 [SurfaceHolder] 的生命周期转给 [WgpuRenderer]。
 *
 * - `surfaceCreated` → [WgpuRenderer.attach]
 * - `surfaceChanged` → [WgpuRenderer.resize]
 * - `surfaceDestroyed` → [WgpuRenderer.detach]
 *
 * 渲染器通过 [renderer] 属性注入（View 经 XML inflate 时构造参数固定为 context/attrs，
 * 无法经构造器传入）；若在 surface 已创建后才注入，setter 会立即补一次 attach + resize。
 * [onRendererReady] 在 attach 成功（[WgpuRenderer.isReady]）后于主线程回调，可选。
 *
 * R14 后本类属 `:app` 壳层：`render.wgpu` 模块只认 [WgpuSurface] 这层不透明引用，
 * 不认识任何 `android.*` 类型 —— 平台分叉全部收在这一个文件与 [AndroidWgpuSurface] 里。
 */
class WgpuSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    /** 注入的渲染器；`null` 时 Surface 回调全部忽略（等待注入）。 */
    var renderer: WgpuRenderer? = null
        set(value) {
            field = value
            if (value != null && holder.surface.isValid) {
                value.attach(holder.surface.asWgpuSurface())
                logAttach("renderer 注入补挂", value)
                if (lastWidth > 0 && lastHeight > 0) {
                    value.resize(lastWidth, lastHeight)
                }
                if (value.isReady) {
                    onRendererReady?.invoke(value)
                }
            }
        }

    /** attach 成功后的主线程回调（可选）。 */
    var onRendererReady: ((WgpuRenderer) -> Unit)? = null

    private var lastWidth: Int = 0
    private var lastHeight: Int = 0

    init {
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val r = renderer ?: return
        r.attach(holder.surface.asWgpuSurface())
        logAttach("surfaceCreated", r)
        if (r.isReady) {
            onRendererReady?.invoke(r)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        lastWidth = width
        lastHeight = height
        renderer?.resize(width, height)
        Log.i(TAG, "surfaceChanged ${width}x${height} ready=${renderer?.isReady == true}")
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        renderer?.detach()
        Log.i(TAG, "surfaceDestroyed")
    }

    /** 原生会话 attach 结果落 logcat —— 真机排障时 `lastError` 是唯一能区分 Surface 失效与适配器缺失的线索。 */
    private fun logAttach(where: String, renderer: WgpuRenderer) {
        if (renderer.isReady) {
            Log.i(TAG, "$where attach ok")
        } else {
            Log.w(TAG, "$where attach failed: ${renderer.diagnostics.lastError()}")
        }
    }

    private companion object {
        const val TAG = "EratwWgpuSurface"
    }
}

/** `android.view.Surface` → 跨端不透明引用（本包唯一的平台转换点）。 */
fun Surface.asWgpuSurface(): WgpuSurface = AndroidWgpuSurface(this)

/**
 * [WgpuSurface] 的 Android 实现。
 *
 * 实现 [JvmSurfaceRef] 而不是只做标记：JNI 侧要的是真正的 `android.view.Surface` jobject
 * （Rust 拿它调 `ANativeWindow_fromSurface`），传包装对象会直接空指针 ——
 * `JniWgpuPort` 因此在这里拆包一层。
 */
class AndroidWgpuSurface(val surface: Surface) : JvmSurfaceRef {

    override val nativeRef: Any get() = surface
}
