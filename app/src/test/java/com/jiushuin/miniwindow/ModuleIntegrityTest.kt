package com.jiushuin.miniwindow

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class ModuleIntegrityTest {
    private val main = File("src/main")

    private fun assertCompiled(name: String) {
        val resource = "/" + name.replace('.', '/') + ".class"
        assertNotNull("Missing class: $name", javaClass.getResource(resource))
    }

    @Test
    fun xposedEntryIsCompiledAndKeptForRelease() {
        val entry = main.resolve("assets/xposed_init").readText().trim()
        assertCompiled(entry)
        assertTrue("Missing R8 keep rule for $entry",
            File("proguard-rules.pro").readLines().any { it.trim().startsWith("-keep class $entry ") })
    }

    @Test
    fun manifestComponentsAreCompiled() {
        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(main.resolve("AndroidManifest.xml"))
        for (tag in listOf("application", "activity", "service", "provider", "receiver")) {
            val nodes = manifest.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val name = (nodes.item(i) as Element).getAttribute("android:name")
                assertCompiled(if (name.startsWith(".")) BuildConfig::class.java.packageName + name else name)
            }
        }
    }

    @Test
    fun applicationIdAndPublicEntryAreConsistent() {
        assertEquals("com.jiushuin.miniwindow", BuildConfig.APPLICATION_ID)
        assertCompiled("com.jiushuin.miniwindow.feature.sidebar.PickerEntryActivity")
        assertCompiled("com.jiushuin.miniwindow.ipc.WindowCommandService")
    }
}
