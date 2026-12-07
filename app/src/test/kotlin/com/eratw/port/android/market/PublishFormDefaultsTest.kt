package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 发布表单的默认值语义（2026-12-05 主人要求）：
 * 许可标注给默认输入，新建包时不必再手填一栏必填；改版发布仍沿用旧清单原文。
 */
class PublishFormDefaultsTest {

    private fun prefill(license: String) = MarketPackBuilder.Draft(
        id = "demo.pack",
        version = "1.0.0",
        name = "演示口上包",
        author = "测试作者",
        license = license,
        minAppVersion = "0.2.480",
    )

    @Test
    fun `新建表单的许可标注预填默认值并进草稿`() {
        val form = PublishForm(null, "参见原README")
        assertEquals("参见原README", form.license)
        assertEquals("默认值必须原样进 pack.json 草稿", "参见原README", form.toDraft().license)
    }

    @Test
    fun `改版发布沿用旧清单的许可原文`() {
        val form = PublishForm(prefill("禁止无名转载"), "参见原README")
        assertEquals("旧包的许可不能被默认值顶掉", "禁止无名转载", form.license)
    }

    @Test
    fun `旧清单许可为空时才落回默认值`() {
        val form = PublishForm(prefill("   "), "参见原README")
        assertEquals("空许可等于没写，回退默认值", "参见原README", form.license)
    }

    @Test
    fun `简介上限 500 与校验层同一个常量`() {
        assertEquals(500, MarketDraftCheck.MAX_SUMMARY_CHARS)
    }
}
