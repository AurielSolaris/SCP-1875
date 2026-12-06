package chess

import java.sql.DriverManager
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoreIntegrityTest {
    @get:Rule val folder = TemporaryFolder()
    private val e4 = Move(52, 36)
    private val e5 = Move(12, 28)

    @Test
    fun migratesLegacyRowsAndReportsCorruptMovesWithoutRemovingThem() {
        val file = folder.root.toPath().resolve("legacy.sqlite")
        DriverManager.getConnection("jdbc:sqlite:$file").use { db ->
            db.createStatement().use {
                it.executeUpdate("CREATE TABLE games (id INTEGER PRIMARY KEY, opponent TEXT NOT NULL, executable TEXT NOT NULL, human_white INTEGER NOT NULL, moves TEXT NOT NULL, result TEXT)")
                it.executeUpdate("INSERT INTO games VALUES (41,'Reference','',1,'e2e4',NULL)")
            }
        }
        assertEquals(listOf(e4), Store(file).games().single().moves)
        DriverManager.getConnection("jdbc:sqlite:$file").use { db ->
            db.createStatement().use { statement ->
                statement.executeQuery("PRAGMA user_version").use { rows ->
                    assertTrue(rows.next())
                    assertEquals(2, rows.getInt(1))
                }
                statement.executeUpdate("UPDATE games SET moves = 'z2z4' WHERE id = 41")
            }
        }
        val error = assertThrows(IllegalStateException::class.java) { Store(file).games() }
        assertTrue(error.message.orEmpty().contains("Saved game 41"))
        DriverManager.getConnection("jdbc:sqlite:$file").use { db ->
            db.createStatement().use { statement ->
                statement.executeQuery("SELECT moves FROM games WHERE id = 41").use { rows ->
                    assertTrue(rows.next())
                    assertEquals("z2z4", rows.getString(1))
                }
            }
        }
    }

    @Test
    fun staleEngineMoveAndResignationCannotOverwriteNewerState() {
        val file = folder.root.toPath().resolve("games.sqlite")
        val store = Store(file)
        val game = store.save(Game(moves = listOf(e4)))
        val secondConnection = Store(file)
        val saved = secondConnection.saveEngineMove(game, e5)
        assertThrows(IllegalStateException::class.java) { store.saveEngineMove(game, Move(10, 26)) }
        assertThrows(IllegalStateException::class.java) {
            store.updateGame(game, game.copy(result = "0-1 · Resignation"))
        }
        assertEquals(saved, store.games().single())
    }

    @Test(timeout = 10000)
    fun concurrentImportsDeduplicateColorsAndKeepDifferentDatasetsApart() {
        val file = folder.root.toPath().resolve("games.sqlite")
        val first = Store(file)
        val second = Store(file)
        val game = Game(imported = true, humanSource = "Alice", opponent = "Bob", datasetUsername = "ALICE",
            moves = listOf(e4, e5))
        val same = game.copy(humanSource = "BOB", opponent = "alice", humanWhite = false, datasetUsername = "alice")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val one = pool.submit<Int> { first.importGames(listOf(game)).size }
            val two = pool.submit<Int> { second.importGames(listOf(same)).size }
            assertEquals(1, one.get(7, TimeUnit.SECONDS) + two.get(7, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, first.importGames(listOf(same.copy(datasetUsername = "bob"))).size)
        assertEquals(setOf("alice", "bob"), first.games().map(Game::datasetUsername).toSet())
        assertThrows(IllegalArgumentException::class.java) {
            first.importGames(listOf(game.copy(datasetUsername = ""), game.copy(imported = false)))
        }
        assertEquals(2, first.games().size)
    }
}
