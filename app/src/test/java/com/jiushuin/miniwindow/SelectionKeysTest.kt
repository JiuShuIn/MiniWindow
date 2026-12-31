package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.data.SelectionKeys
import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionKeysTest {
    @Test fun repeatedLauncherEntriesShareOneSelectionPerProfile() {
        val visible = listOf("mail" to 0, "mail" to 0, "mail" to 10, "mail" to 10, "mail.beta" to 0)
        val selected = setOf(SelectionKeys.key("mail", 0))
        assertEquals(setOf("mail#0"), selected)
        assertEquals(listOf("mail" to 10, "mail.beta" to 0), SelectionKeys.missing(selected, visible, false))
        assertEquals(listOf("mail.beta" to 0), SelectionKeys.missing(selected, visible, true))
    }

    @Test fun notificationsNeverShowBothCopiesOfOneAppAsSelected() {
        val chosen = SelectionKeys.toggle(setOf("mail#0", "mail.beta#0"), "mail", 10, true, true)
        assertEquals(setOf("mail#10", "mail.beta#0"), chosen)
        assertEquals(chosen, SelectionKeys.toggle(chosen, "mail", 0, false, true))
        assertEquals(setOf("mail.beta#0"), SelectionKeys.toggle(chosen, "mail", 10, false, true))
    }

    @Test fun addingAllKeepsExplicitCloneAndPicksOwnerForNewPackages() {
        val visible = listOf("mail" to 0, "chat" to 10, "chat" to 0, "maps" to 10)
        val current = setOf("mail#10")
        assertEquals(listOf("chat" to 0, "maps" to 10), SelectionKeys.missing(current, visible, true))
        assertEquals(visible, SelectionKeys.missing(current, visible, false))
    }

    @Test fun shortcutsAreIndependentForEachProfile() {
        val both = SelectionKeys.toggle(setOf("app#0"), "app", 10, true, false)
        assertEquals(setOf("app#0", "app#10"), both)
        assertEquals(emptyList<Pair<String, Int>>(),
            SelectionKeys.missing(both, listOf("app" to 10, "app" to 0), false))
    }
}
