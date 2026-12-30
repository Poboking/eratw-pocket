package com.eratw.port.android.hybrid

import com.kotera.port.render.api.RenderEmphasis
import com.kotera.port.render.api.RenderNode
import com.kotera.port.render.api.RenderNodeValidator
import com.kotera.port.render.api.RenderTemplate
import com.kotera.port.render.api.ScreenDeclValidator
import com.kotera.port.render.frame.FragmentId
import com.kotera.port.render.frame.FragmentSnapshot

/**
 * 声明式接管面的内置模板工厂（HYBRID-OPEN-W4A）。
 *
 * 只负责把 [RenderTemplate] 翻译成 [RenderNode] 节点树，不碰槽位、命中与快照；拆出本文件是
 * 为了让 [DeclarativeRenderSurface] 保持「裁声明 / 出槽位」两点职责，模板细节改起来不出面。
 *
 * 所有节点 key 由 [NodeKeys] 顺序生成：树内唯一，跨帧稳定（同输入同输出）。
 */
internal class DeclarativeNodeFactory {

    /** 按模板档产出根节点；[maxRows] 是作者声明的行上限，超界由调用方先行收口。 */
    fun templateRoot(fragment: FragmentSnapshot, template: RenderTemplate, maxRows: Int): RenderNode {
        val cap = maxRows.coerceIn(ScreenDeclValidator.MIN_MAX_ROWS, ScreenDeclValidator.MAX_MAX_ROWS)
        val keys = NodeKeys()
        val title = text(fragment.title.ifBlank { fragment.id.role })
        return when (template) {
            RenderTemplate.STATUS_BAR -> statusBar(fragment, title, keys)
            RenderTemplate.GAUGE_ROW -> gaugeRow(fragment, title, cap, keys)
            RenderTemplate.BADGE_ROW -> RenderNode.Row(
                key = keys.next(),
                children = listOf(RenderNode.Badge(keys.next(), title, text(readingOf(fragment)))),
                gapUnit = 1,
            )
            RenderTemplate.STEPPER_ROW -> stepperRow(fragment, keys)
            RenderTemplate.BUTTON_ROW -> buttonRow(fragment, title, keys)
            RenderTemplate.INFO_CARD -> infoCard(fragment, title, cap, keys)
        }
    }

    private fun statusBar(fragment: FragmentSnapshot, title: String, keys: NodeKeys): RenderNode {
        val children = ArrayList<RenderNode>(2)
        children += RenderNode.Row(
            key = keys.next(),
            children = listOf(
                RenderNode.Text(keys.next(), title, RenderEmphasis.STRONG),
                RenderNode.Text(keys.next(), text(readingOf(fragment)), RenderEmphasis.CAPTION),
            ),
            gapUnit = 1,
        )
        fragment.gauge?.let { gauge ->
            children += RenderNode.Gauge(keys.next(), gauge.label.ifBlank { title }, gauge.current, gauge.max)
        }
        return RenderNode.Column(keys.next(), children, gapUnit = 1)
    }

    private fun gaugeRow(fragment: FragmentSnapshot, title: String, cap: Int, keys: NodeKeys): RenderNode {
        val gauges = (listOfNotNull(fragment.gauge) + fragment.extraGauges).take(cap)
        if (gauges.isEmpty()) {
            return RenderNode.Text(keys.next(), title, RenderEmphasis.LABEL)
        }
        val children = gauges.map { gauge ->
            RenderNode.Gauge(keys.next(), gauge.label.ifBlank { title }, gauge.current, gauge.max)
        }
        return RenderNode.Column(keys.next(), children, gapUnit = 1)
    }

    private fun stepperRow(fragment: FragmentSnapshot, keys: NodeKeys): RenderNode {
        val controls = fragment.controls
        if (controls.size < 2) {
            return RenderNode.Text(keys.next(), text(fragment.fullText.ifBlank { fragment.title }))
        }
        val children = listOf(
            RenderNode.Button(keys.next(), text(controls.first().label), controls.first().submitValue),
            RenderNode.Text(keys.next(), text(readingOf(fragment)), RenderEmphasis.STRONG),
            RenderNode.Button(keys.next(), text(controls.last().label), controls.last().submitValue),
        )
        return RenderNode.Row(keys.next(), children, gapUnit = 1)
    }

    private fun buttonRow(fragment: FragmentSnapshot, title: String, keys: NodeKeys): RenderNode {
        val controls = fragment.controls.take(MAX_TEMPLATE_BUTTONS)
        if (controls.isEmpty()) {
            return RenderNode.Text(keys.next(), title, RenderEmphasis.LABEL)
        }
        val children = controls.map { control ->
            RenderNode.Button(keys.next(), text(control.label), control.submitValue)
        }
        return RenderNode.Row(keys.next(), children, gapUnit = 1)
    }

    private fun infoCard(fragment: FragmentSnapshot, title: String, cap: Int, keys: NodeKeys): RenderNode {
        val children = ArrayList<RenderNode>(cap)
        children += RenderNode.Text(keys.next(), title, RenderEmphasis.STRONG)
        val lines = fragment.fullText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != title }
            .take((cap - 1).coerceAtLeast(0))
        for (line in lines) {
            children += RenderNode.Text(keys.next(), text(line), RenderEmphasis.CAPTION)
        }
        return RenderNode.Column(keys.next(), children, gapUnit = 1)
    }

    private fun readingOf(fragment: FragmentSnapshot): String {
        fragment.gauge?.let { gauge ->
            val value = gauge.current.toString() + "/" + gauge.max.toString()
            return listOf(gauge.label, value).filter { it.isNotBlank() }.joinToString(" ")
        }
        return fragment.fullText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
    }

    private fun text(raw: String): String = raw.take(RenderNodeValidator.MAX_TEXT_LENGTH)

    /** 稳定槽位 ID：同角色多实例拼实例号（与内置切片同构，避免 Compose key 相撞）。 */
    fun slotIdOf(id: FragmentId): String = if (id.instance > 0) id.role + "#" + id.instance else id.role

    private class NodeKeys {
        private var cursor: Int = 0

        fun next(): String = "n" + cursor++
    }

    private companion object {
        const val MAX_TEMPLATE_BUTTONS: Int = 6
    }
}
