package com.eratw.port.android.ui

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.kotera.port.render.canvas.CanvasConsoleView

/**
 * 控制台画面槽：`CanvasConsoleView` 在壳层里的**唯一嵌入点**（横屏 `EratwShell` 与竖屏
 * `PortraitShellContent` 共用）。
 *
 * 为什么不直接 `AndroidView(factory = { consoleView })`：Compose 的 `AndroidView` 宿主
 * （AndroidViewHolder）只为它那一个子视图做测量/布局，往里再塞第二个子视图会永远停在
 * 0×0 且不参与布局。这里给控制台包一层真 [FrameLayout] 当父容器 —— wgpu 后端的
 * `SurfaceView` 由 `WgpuConsoleMount` 插到索引 0（下层出图），控制台留在上层接触摸。
 *
 * 本槽只提供容器、不认识 wgpu：装配与销毁归 `MainActivity`（构造期一次）与
 * `WgpuConsoleMount`（布局后 mount、销毁前 unmount）。换后端不需要动壳层。
 */
@Composable
fun ConsolePane(consoleView: CanvasConsoleView, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx ->
            FrameLayout(ctx).also { host ->
                // 控制台铺满容器：几何与原 AndroidView 直嵌逐像素相同（壳层别处按画布
                // 尺寸取数的口径不变）。
                host.addView(consoleView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
        },
        modifier = modifier,
    )
}
