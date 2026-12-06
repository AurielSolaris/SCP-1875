package chess

import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExportFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun failedWriteKeepsExistingExportAndRemovesItsTemporaryFile() {
        val directory = folder.root.toPath()
        val destination = directory.resolve("games.csv")
        Files.writeString(destination, "original")
        assertThrows(IOException::class.java) {
            writeExportFile(destination, replace = true) { temporary ->
                Files.writeString(temporary, "partial export")
                throw IOException("write failure")
            }
        }
        assertEquals("original", Files.readString(destination))
        Files.list(directory).use { files -> assertEquals(listOf(destination), files.toList()) }
    }
}
