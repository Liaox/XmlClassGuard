package com.xml.guard.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class XmlClassSyncTest {

    private val mapping = mapOf(
        "com.netease.nim.uikit.common.media.picker.model.GenericFileProvider" to "cd.GH",
        "com.netease.nim.uikit.session.activity.P2PMessageActivity" to "cc.GC",
        "com.overseas.hizone.bingoogolapple.photopicker.widget.BGAImageView" to "b.IM",
        "com.a.Outer" to "x.Y",
    )
    private val ns = "com.netease.nim.uikit"

    private fun sync(text: String) = text.syncClassNames(ns) { mapping[it] }

    @Test
    fun relativeNameInManifest() {
        assertEquals(
            """<provider android:name="cd.GH" android:authorities="${'$'}{applicationId}.generic.file.provider"/>""",
            sync("""<provider android:name=".common.media.picker.model.GenericFileProvider" android:authorities="${'$'}{applicationId}.generic.file.provider"/>""")
        )
        assertEquals("""<activity android:name='cc.GC'/>""", sync("""<activity android:name='.session.activity.P2PMessageActivity'/>"""))
    }

    @Test
    fun fullNameAsTagAndAttribute() {
        val raw = """<com.overseas.hizone.bingoogolapple.photopicker.widget.BGAImageView
            |  android:id="@+id/iv"/>
            |</com.overseas.hizone.bingoogolapple.photopicker.widget.BGAImageView>""".trimMargin()
        val expect = """<b.IM
            |  android:id="@+id/iv"/>
            |</b.IM>""".trimMargin()
        assertEquals(expect, sync(raw))
    }

    @Test
    fun innerAndNestedClass() {
        assertEquals("""app:layout_behavior="x.Y${'$'}Behavior"""", sync("""app:layout_behavior="com.a.Outer${'$'}Behavior""""))
        assertEquals("""type="x.Y.Inner"""", sync("""type="com.a.Outer.Inner""""))
    }

    @Test
    fun noPartialMatch() {
        // 前缀/后缀相连的不是同一个类，不能替换
        val text = """<a name="com.a.OuterX"/><b name="zz.com.a.Outer"/><c name="com.a.Outer2"/>"""
        assertEquals(text, sync(text))
        // 非引号内的 . 开头片段不按相对类名处理
        val text2 = """<x android:authorities="${'$'}{applicationId}.session.activity.P2PMessageActivity"/>"""
        assertEquals(text2, sync(text2))
    }
}
