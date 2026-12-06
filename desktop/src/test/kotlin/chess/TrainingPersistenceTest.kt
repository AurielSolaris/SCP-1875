package chess

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrainingPersistenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun restoresLastCompletedImportedTrainingAcrossDatabaseReopens() {
        val path = folder.root.toPath().resolve("training.sqlite")
        val store = Store(path)
        assertNull(store.importedTrainingResult())
        val result = ImportedTrainingResult("gothamchess", 200, 8012)
        store.saveImportedTrainingResult(result)
        assertEquals(result, Store(path).importedTrainingResult())

        val next = ImportedTrainingResult("", 50, 1340)
        store.saveImportedTrainingResult(next)
        assertEquals(next, Store(path).importedTrainingResult())
    }

    @Test
    fun restoresTrainingSettingsWithUnlimitedAndDisabledSources() {
        val path = folder.root.toPath().resolve("games.sqlite")
        val store = Store(path)
        assertNull(store.trainingSettings())
        val settings = TrainingSettings("gotham", "Auriel", importedLimit = 100, humanLimit = null, referenceLimit = 0)
        store.saveTrainingSettings(settings)
        assertEquals(settings, Store(path).trainingSettings())
        val updated = settings.copy(importedLimit = null, humanLimit = 10)
        store.saveTrainingSettings(updated)
        assertEquals(updated, Store(path).trainingSettings())
    }
}
