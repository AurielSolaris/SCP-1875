package chess

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrainingPlanTest {
    @get:Rule val folder = TemporaryFolder()

    private val first = Move(52, 36) // e4
    private val second = Move(12, 28) // e5

    @Test
    fun selectsNewestGamesIndependentlyAndLearnsTheCorrectSides() {
        val local = Game(id = 1, humanSource = "Auriel", humanWhite = false,
            moves = listOf(first, second), result = "0-1 · Resignation")
        val otherPlayer = local.copy(id = 2, humanSource = "Brother")
        val inProgress = local.copy(id = 3, result = null)
        val imported = local.copy(id = 4, humanSource = "Gotham", opponent = "Other", humanWhite = true,
            datasetUsername = "gotham", imported = true)
        val olderImport = imported.copy(id = 0)
        val otherImport = imported.copy(id = 5, humanSource = "Someone", datasetUsername = "someone")
        val settings = TrainingSettings("gotham", "AURIEL", importedLimit = 1, humanLimit = 1, referenceLimit = 2)

        val available = trainingGames(listOf(imported, local, olderImport, otherImport, inProgress, otherPlayer), settings)
        assertEquals(listOf(imported, olderImport), available.imported)
        assertEquals(listOf(local), available.human)
        assertEquals(listOf(otherPlayer, local), available.reference)
        val plan = available.limitedBy(settings)
        assertEquals(listOf(imported), plan.imported)
        val trained = Training(plan)
        assertEquals(1, trained.importedSamples)
        assertEquals(1, trained.humanSamples)
        assertEquals(2, trained.referenceSamples)
        assertEquals(4, trained.samples)
        val beforeBlack = Position().play(first)
        val humanOnly = Training(available.limitedBy(settings.copy(importedLimit = 0, referenceLimit = 0)))
        assertTrue(humanOnly.bonus(beforeBlack, second, beforeBlack.key()) > 0)
        assertEquals(0, humanOnly.importedSamples)
        assertEquals(0, humanOnly.referenceSamples)
    }

    @Test
    fun reportsProgressForEachImportedGameInTheSelectedPlan() {
        val game = Game(id = 1, humanSource = "Gotham", opponent = "Other", imported = true,
            datasetUsername = "gotham", moves = listOf(first, second))
        val settings = TrainingSettings(datasetUsername = "gotham", importedLimit = 2)
        val plan = trainingGames(listOf(game, game.copy(id = 2), game.copy(id = 3)), settings).limitedBy(settings)
        val progress = mutableListOf<Int>()

        val model = Training(plan) { progress += it }

        assertEquals(listOf(1, 2), progress)
        assertEquals(1, model.importedSamples)
    }

    @Test
    fun unscopedReimportsDoNotTeachTheCustomEnginesOwnMoves() {
        val game = Game(humanSource = "Player", opponent = CUSTOM, moves = listOf(first, second), imported = true)
        assertEquals(1, Training(listOf(game)).importedSamples)
        assertEquals(1, Training(listOf(game.copy(datasetUsername = normalizedUsername(CUSTOM))),
            normalizedUsername(CUSTOM)).importedSamples)
        assertEquals(0, Training(listOf(game.copy(imported = false, result = "0-1 · Checkmate"))).samples)
    }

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
