package com.eratw.port.android.async

import com.kotera.port.core.host.RuntimeAux
import com.kotera.port.core.host.async.AsyncCancelRegistry
import com.kotera.port.core.host.async.SessionCancellationToken
import com.kotera.port.core.host.async.asyncCancelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ASYNC-C 第二轮：横带取消入口验收。
 *
 * GameHost.cancelCurrentAsyncCall() 在 UI 线程把取消委托给 install 时（VM 线程）预建并缓存的
 * A 路 [AsyncCancelRegistry] 同一实例（不自建取消表、不从 UI 线程碰 RuntimeAux 槽表）。
 * 本测直接钉死该委托目标的行为：
 * - 有活动 token 时 cancelActive 取消它并返回 true；AsyncWait 事件循环下一轮据此走
 *   Fail(cancelled=true)：回写空串、不写诊断行（静默收口由 AsyncWait 保证，无需 app 手写空串）；
 * - 登记摘除后再点落空返回 false，不吞普通点按；
 * - 无活动调用时返回 false。
 */
class AsyncCancelEntryTest {

    @Test
    fun `横带取消入口 cancelActive 取消当前登记 token`() {
        val aux = RuntimeAux()
        val registry: AsyncCancelRegistry = asyncCancelRegistry(aux)
        val token = SessionCancellationToken()
        val closeable = registry.register(token)

        assertFalse("登记后尚未取消", token.isCancelled)

        val fired = registry.cancelActive("玩家点击横带取消")
        assertTrue("有活动 token 时 cancelActive 必须返回 true", fired)
        assertTrue("token 必须被取消（AsyncWait 据此 Fail(cancelled=true)）", token.isCancelled)
        assertEquals("取消原因原样记录供诊断", "玩家点击横带取消", token.reason)

        closeable.close()
        assertFalse("登记摘除后再点落空，不吞普通点击", registry.cancelActive())
    }

    @Test
    fun `无活动调用时 cancelActive 返回 false`() {
        val registry = asyncCancelRegistry(RuntimeAux())
        assertFalse(registry.cancelActive())
    }
}
