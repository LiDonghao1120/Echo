package com.novcloud.echo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Following the system shows Chinese unless the system's first language is Chinese or English. */
class LanguageTest {
    @Test
    fun followingTheSystemKeepsChineseAndEnglishAsIs() {
        assertNull(Languages.effective(AppLanguage.System, "zh"))
        assertNull(Languages.effective(AppLanguage.System, "en"))
        assertNull(Languages.effective(AppLanguage.System, "EN"))
    }

    @Test
    fun anyOtherSystemLanguageFallsBackToChinese() {
        for (lang in listOf("ja", "ko", "fr", "de", "ru", "ar", "es", "pt", "")) {
            assertEquals(lang, "zh-CN", Languages.effective(AppLanguage.System, lang))
        }
    }

    @Test
    fun anExplicitChoiceWinsOverTheSystem() {
        assertEquals("zh-CN", Languages.effective(AppLanguage.Chinese, "en"))
        assertEquals("en", Languages.effective(AppLanguage.English, "ja"))
        assertEquals("en", Languages.effective(AppLanguage.English, "zh"))
    }

    @Test
    fun defaultResourcesAreChineseAndOnlyEnglishIsTranslated() {
        val res = File("src/main/res")
        val localized = res.listFiles()!!.filter { it.isDirectory && it.name.startsWith("values-") && File(it, "strings.xml").exists() }
        assertEquals(listOf("values-en"), localized.map { it.name })
        val appName = Regex("<string name=\"app_name\"[^>]*>([^<]*)<").find(File(res, "values/strings.xml").readText())!!.groupValues[1]
        assertTrue(appName, appName.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN })
        val build = File("build.gradle.kts").readText()
        assertTrue(build.contains("localeFilters += listOf(\"en\", \"zh\")"))
    }
}
