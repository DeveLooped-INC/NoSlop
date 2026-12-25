package com.noslop.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_LANG_LOAD_OFF_MAIN_V1 — the ViewModel read and parsed the language file on the main thread
 * (a 600 ms JANK at start in the debug device checks). Both calls now run on Dispatchers.IO, and the
 * map they swap in is @Volatile.
 */
class LanguageLoadOffMainTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private fun read(p: String) = File(root, "app/src/main/java/com/noslop/app/$p").readText()

    @Test
    fun theViewModelLoadsLanguagesOffTheMainThread() {
        val vm = read("ui/NoSlopViewModel.kt")
        assertTrue(vm.contains("withContext(Dispatchers.IO) { com.noslop.app.util.LanguageManager.loadLanguage(appLang) }"))
        assertTrue(vm.contains("withContext(Dispatchers.IO) { com.noslop.app.util.LanguageManager.loadLanguage(langCode) }"))
        assertFalse(Regex("""\n\s*com\.noslop\.app\.util\.LanguageManager\.loadLanguage\(""").containsMatchIn(vm))
    }

    @Test
    fun theSwappedMapIsVolatile() {
        val lm = read("util/LanguageManager.kt")
        assertTrue(Regex("""@Volatile\s+private var translations""").containsMatchIn(lm))
    }

    @Test
    fun theUiChecksRetryAMaestroDriverThatDidNotStart() {
        val ui = File(root, "scripts/ui_checks.sh").readText()
        assertTrue(ui.contains("DRIVER_DOWN=\"Android driver did not start up in time|Device server died during 'deviceInfo'\""))
        assertTrue(ui.contains("if (( driver_retries < 2 )) && grep -qE \"\$DRIVER_DOWN\""))
    }
}
