package moe.shizuku.manager.backup

import org.junit.Assert.*
import org.junit.Test

class BackupRulesTest {
    @Test fun folderNamesCanBeReadBack() {
        assertEquals("Chess Club" to "com.gamovation.chessclubpilot", readFolder(folderFor("Chess Club", "com.gamovation.chessclubpilot")))
        assertEquals("What s Up Beta" to "a.b", readFolder(folderFor("What?s Up (Beta)", "a.b")))
    }

    @Test fun namesWorkOnCards() {
        assertEquals("A B C", safeName("A: B/C..".replace("..", ".")))
        assertEquals("App (a.b)", folderFor("???", "a.b"))
    }

    @Test fun otherFoldersAreIgnored() {
        assertNull(readFolder("Holiday (2024)"))
        assertNull(readFolder("notes"))
    }
}
