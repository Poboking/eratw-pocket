package com.eratw.port.android

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.kotera.port.core.host.CbgLayerSnapshot
import com.kotera.port.core.host.InputOutcome
import com.kotera.port.core.host.InputRequest
import com.kotera.port.core.proc.QueueInputSink
import com.kotera.port.render.canvas.CanvasConsoleView
import com.kotera.port.render.view.GraphicsLayer
import com.kotera.port.render.view.ImageFrame
import com.kotera.port.render.view.ImageFrameSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * CAP-73b 设备侧（ART）CBG 按钮触摸链验证：不游玩游戏、不经任何游戏内指令选选项。
 *
 * 在真实 [CanvasConsoleView] 上挂载带 `buttonMapGid` 取色图的 `GraphicsLayer`，验证：
 * 1. 按下指针时 `cbgPressedValue` 切到该按钮色值（绘制侧据此改画 `spriteNameB` 按下态）；
 * 2. `tap` 命中取色图后回调 `onCbgButtonValue` 并入队 `QueueInputSink`，不走文本通道（`hit == null`）；
 * 3. `PRIMITIVE_MOUSE_KEY` 等待交付 `RESULT:0 = 1` 与 `RESULT:1..5`
 *    （C# 锚 `Process.cs:306-315`、`EmueraConsole.cs:1341-1378`）；
 * 4. 非 INPUTMOUSEKEY 等待期（`cbgButtonArmed = false`）既不产生按下态也不吞点击。
 */
class CbgButtonTouchArtTest {

    @Test
    fun cbgButtonHit_pressSwapAndReleaseWritesResultSlotsOnArt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val sink = QueueInputSink()
        val armedHits = mutableListOf<Int>()
        val coordsRef = AtomicReference<FloatArray>()
        val tapConsumedByCbgRef = AtomicReference<Boolean>()
        val pressStates = mutableListOf<Int?>()

        instrumentation.runOnMainSync {
            val view = buildFixtureView(instrumentation.targetContext, sink, armedHits)
            view.cbgButtonArmed = { true }
            val coords = findTapCoords(view)
            coordsRef.set(floatArrayOf(view.clientX(coords[0]).toFloat(), view.clientHeightPx().toFloat()))

            view.setPointer(coords[0], coords[1], pressed = true)
            pressStates.add(readCbgPressedValue(view))
            val tapOutcome = view.tap(coords[0], coords[1])
            tapConsumedByCbgRef.set(tapOutcome.hit == null)
            // 与 MainActivity ACTION_UP（MainActivity.kt:3270）同序：松手即 clearPointer
            view.clearPointer()
            pressStates.add(readCbgPressedValue(view))

            view.cbgButtonArmed = { false }
            view.setPointer(coords[0], coords[1], pressed = true)
            pressStates.add(readCbgPressedValue(view))
            view.tap(coords[0], coords[1])

            view.cbgButtonArmed = { true }
            val offX = (0 until VIEW_W).first { view.clientX(it.toFloat()) == MAP_W + 10 }.toFloat()
            view.setPointer(offX, coords[1], pressed = true)
            pressStates.add(readCbgPressedValue(view))
        }

        // 出主线程后再消费：队列里恰有一条预入队 CBG 条目，直接返回不阻塞
        val outcome = sink.waitInput(PRIMITIVE_REQUEST)
        assertTrue(tapConsumedByCbgRef.get() == true)
        assertEquals(listOf<Int?>(BUTTON_RGB, null, null, null), pressStates)
        assertEquals(listOf(BUTTON_RGB), armedHits)
        assertEquals(0, sink.pendingCount)
        assertSixTuple(outcome, coordsRef.get())
    }

    private fun assertSixTuple(outcome: InputOutcome, clientAndHeight: FloatArray) {
        assertEquals(1L, outcome.intValue)
        assertTrue(outcome.writesInt)
        val cx = clientAndHeight[0].toLong()
        val ch = clientAndHeight[1].toLong()
        assertEquals(
            mapOf(
                1 to 0x100000L,
                2 to cx,
                3 to (-OFFSET_Y_FROM_BOTTOM).toLong(),
                4 to BUTTON_RGB.toLong(),
                5 to 0L,
            ),
            outcome.resultIntSlots,
        )
        check(cx == TARGET_CLIENT_X.toLong() && ch > 0)
    }

    private fun buildFixtureView(
        context: Context,
        sink: QueueInputSink,
        armedHits: MutableList<Int>,
    ): CanvasConsoleView {
        val view = CanvasConsoleView(context)
        val wSpec = View.MeasureSpec.makeMeasureSpec(VIEW_W, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(VIEW_H, View.MeasureSpec.EXACTLY)
        view.measure(wSpec, hSpec)
        view.layout(0, 0, VIEW_W, VIEW_H)
        check(view.consoleScreen() != null) { "measure+layout 后 screen 仍为空" }

        val mapBitmap = Bitmap.createBitmap(MAP_W, MAP_H, Bitmap.Config.ARGB_8888)
        mapBitmap.eraseColor(ARGB_OPAQUE_COLOR)
        val layer = GraphicsLayer().apply {
            setCbgLayers(
                listOf(
                    CbgLayerSnapshot(
                        depth = 1, x = 0, y = 0, spriteName = SPRITE_NORMAL, gid = 0,
                        widthPx = MAP_W, heightPx = MAP_H, spriteNameB = SPRITE_PRESSED,
                        isButton = true, buttonValue = BUTTON_RGB, buttonMapGid = MAP_GID,
                    ),
                ),
            )
        }
        val source = object : ImageFrameSource {
            override fun frame(resource: String): ImageFrame? = null
            override fun frameByGid(gid: Int): ImageFrame? =
                if (gid == MAP_GID) {
                    ImageFrame(handle = mapBitmap, srcW = MAP_W, srcH = MAP_H, destW = MAP_W, destH = MAP_H)
                } else {
                    null
                }
        }
        view.attachGraphics(layer, source)
        view.onCbgButtonValue = { value, cx, cy, ch ->
            armedHits.add(value)
            sink.submitCbgButtonValue(value.toLong(), cx, cy, ch)
        }
        return view
    }

    /** 返回 `[vx, vy]`，使 `clientX(vx) == TARGET_CLIENT_X` 且 `clientY(vy) == clientHeight - OFFSET_Y_FROM_BOTTOM`。 */
    private fun findTapCoords(view: CanvasConsoleView): FloatArray {
        val vx = (0 until VIEW_W).first { view.clientX(it.toFloat()) == TARGET_CLIENT_X }.toFloat()
        val targetCy = view.clientHeightPx() - OFFSET_Y_FROM_BOTTOM
        val vy = (0 until VIEW_H).first { view.clientY(it.toFloat()) == targetCy }.toFloat()
        return floatArrayOf(vx, vy)
    }

    private fun readCbgPressedValue(view: CanvasConsoleView): Int? {
        val field = CanvasConsoleView::class.java.getDeclaredField("cbgPressedValue")
        field.isAccessible = true
        return field.get(view) as? Int
    }

    private companion object {
        val PRIMITIVE_REQUEST = InputRequest(
            type = InputRequest.InputType.INT,
            form = InputRequest.RequestForm.PRIMITIVE_MOUSE_KEY,
        )
        const val VIEW_W = 1080
        const val VIEW_H = 1920
        const val MAP_W = 64
        const val MAP_H = 64
        const val MAP_GID = 77
        const val BUTTON_RGB = 0x00FFA5
        const val ARGB_OPAQUE_COLOR: Int = 0xFF00FFA5.toInt()
        const val SPRITE_NORMAL = "btn_normal"
        const val SPRITE_PRESSED = "btn_pressed"
        const val TARGET_CLIENT_X = 20
        const val OFFSET_Y_FROM_BOTTOM = 30
    }
}
