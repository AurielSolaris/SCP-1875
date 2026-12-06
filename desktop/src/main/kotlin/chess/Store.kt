package chess

import java.nio.file.Path
import java.sql.Connection
import org.sqlite.SQLiteConfig

internal const val CUSTOM = "Custom engine"
internal const val BASELINE = "Built-in reference"
internal const val MIN_GAMES = 10

internal data class Game(
    val id: Long = 0,
    val opponent: String = BASELINE,
    val executable: String = "",
    val humanWhite: Boolean = true,
    val moves: List<Move> = emptyList(),
    val result: String? = null,
    val difficulty: Difficulty = Difficulty.STANDARD,
    val humanSource: String = "Human",
    val imported: Boolean = false,
    val datasetUsername: String = "",
    val sourceUrl: String = "",
) {
    fun positions() = moves.runningFold(Position()) { position, move -> position.play(move) }
    val reference get() = !imported && opponent != CUSTOM
}

internal class Store(path: Path) {
    private val url = "jdbc:sqlite:$path"

    private fun connect(): Connection = SQLiteConfig().apply {
        enforceForeignKeys(true)
        setBusyTimeout(5_000)
        setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE)
    }.createConnection(url)

    init {
        connect().use { db ->
            db.createStatement().use migration@{
                val version = it.executeQuery("PRAGMA user_version").use { rows ->
                    check(rows.next())
                    rows.getInt(1)
                }
                require(version in 0..2) { "Unsupported game database version $version. Use a newer app." }
                if (version == 2) return@migration
                it.execute("BEGIN IMMEDIATE")
                it.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS games (
                        id INTEGER PRIMARY KEY,
                        opponent TEXT NOT NULL,
                        executable TEXT NOT NULL,
                        human_white INTEGER NOT NULL,
                        moves TEXT NOT NULL,
                        result TEXT
                    )
                """.trimIndent())
                val gameColumns = it.executeQuery("PRAGMA table_info(games)").use { columns ->
                    generateSequence { if (columns.next()) columns.getString("name") else null }
                        .toSet()
                }
                if ("difficulty" !in gameColumns) it.executeUpdate(
                    "ALTER TABLE games ADD COLUMN difficulty TEXT NOT NULL DEFAULT 'STANDARD'"
                )
                if ("human_source" !in gameColumns) it.executeUpdate(
                    "ALTER TABLE games ADD COLUMN human_source TEXT NOT NULL DEFAULT 'Human'"
                )
                if ("imported" !in gameColumns) it.executeUpdate(
                    "ALTER TABLE games ADD COLUMN imported INTEGER NOT NULL DEFAULT 0"
                )
                if ("dataset_username" !in gameColumns) {
                    it.executeUpdate("ALTER TABLE games ADD COLUMN dataset_username TEXT NOT NULL DEFAULT ''")
                    it.executeUpdate("DROP INDEX IF EXISTS imported_game_identity")
                }
                if ("source_url" !in gameColumns) it.executeUpdate(
                    "ALTER TABLE games ADD COLUMN source_url TEXT NOT NULL DEFAULT ''"
                )
                it.executeUpdate("""
                    CREATE UNIQUE INDEX IF NOT EXISTS imported_game_dataset_identity
                    ON games(human_source, opponent, moves, dataset_username) WHERE imported = 1
                """.trimIndent())
                it.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS move_attempts (
                        id INTEGER PRIMARY KEY,
                        game_id INTEGER NOT NULL REFERENCES games(id),
                        ply INTEGER NOT NULL,
                        source TEXT NOT NULL,
                        before_fen TEXT NOT NULL,
                        piece TEXT NOT NULL,
                        from_square INTEGER NOT NULL,
                        to_square INTEGER NOT NULL,
                        promotion TEXT NOT NULL,
                        violation TEXT,
                        review TEXT NOT NULL DEFAULT 'UNREVIEWED'
                    )
                """.trimIndent())
                it.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS training_settings (
                        id INTEGER PRIMARY KEY CHECK (id = 1),
                        dataset_username TEXT NOT NULL,
                        human_source TEXT NOT NULL,
                        imported_limit INTEGER,
                        human_limit INTEGER,
                        reference_limit INTEGER
                    )
                """.trimIndent())
                it.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS imported_training_result (
                        id INTEGER PRIMARY KEY CHECK (id = 1),
                        dataset_username TEXT NOT NULL,
                        games_processed INTEGER NOT NULL CHECK (games_processed > 0),
                        moves_learned INTEGER NOT NULL CHECK (moves_learned >= 0)
                    )
                """.trimIndent())
                it.execute("PRAGMA user_version = 2")
                it.execute("COMMIT")
            }
        }
    }

    fun importedTrainingResult(): ImportedTrainingResult? = connect().use { db ->
        db.createStatement().use { statement ->
            statement.executeQuery("SELECT * FROM imported_training_result WHERE id = 1").use { rows ->
                if (rows.next()) ImportedTrainingResult(
                    rows.getString("dataset_username"), rows.getInt("games_processed"), rows.getInt("moves_learned"),
                ) else null
            }
        }
    }

    fun saveImportedTrainingResult(result: ImportedTrainingResult) {
        connect().use { db ->
            db.prepareStatement("""
                INSERT INTO imported_training_result (id, dataset_username, games_processed, moves_learned)
                VALUES (1, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    dataset_username = excluded.dataset_username,
                    games_processed = excluded.games_processed,
                    moves_learned = excluded.moves_learned
            """.trimIndent()).use { statement ->
                statement.setString(1, result.datasetUsername)
                statement.setInt(2, result.gamesProcessed)
                statement.setInt(3, result.movesLearned)
                statement.executeUpdate()
            }
        }
    }

    fun trainingSettings(): TrainingSettings? = connect().use { db ->
        db.createStatement().use { statement ->
            statement.executeQuery("SELECT * FROM training_settings WHERE id = 1").use { rows ->
                if (rows.next()) TrainingSettings(
                    datasetUsername = rows.getString("dataset_username"),
                    humanSource = rows.getString("human_source"),
                    importedLimit = rows.getObject("imported_limit") as Int?,
                    humanLimit = rows.getObject("human_limit") as Int?,
                    referenceLimit = rows.getObject("reference_limit") as Int?,
                ) else null
            }
        }
    }

    fun saveTrainingSettings(settings: TrainingSettings) {
        connect().use { db ->
            db.prepareStatement("""
                INSERT INTO training_settings
                    (id, dataset_username, human_source, imported_limit, human_limit, reference_limit)
                VALUES (1, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    dataset_username = excluded.dataset_username, human_source = excluded.human_source,
                    imported_limit = excluded.imported_limit, human_limit = excluded.human_limit,
                    reference_limit = excluded.reference_limit
            """.trimIndent()).use {
                it.setString(1, settings.datasetUsername)
                it.setString(2, settings.humanSource)
                it.setObject(3, settings.importedLimit)
                it.setObject(4, settings.humanLimit)
                it.setObject(5, settings.referenceLimit)
                it.executeUpdate()
            }
        }
    }

    fun save(game: Game): Game = connect().use { save(it, game) }

    private fun save(db: Connection, game: Game): Game = checkNotNull(writeGame(db, game))

    fun updateGame(expected: Game, updated: Game): Game = connect().use { db ->
        require(expected.id > 0 && expected.id == updated.id)
        checkNotNull(writeGame(db, updated, expected = expected)) {
            "The saved game changed in another session. Reopen the game before continuing."
        }
    }

    fun saveEngineMove(game: Game, move: Move): Game {
        val history = game.positions()
        val position = history.last()
        check(!game.imported && game.result == null && position.white != game.humanWhite) { "No engine move is due." }
        check(StandardRules.validate(position, move) == null) { "The engine returned an illegal move." }
        val next = StandardRules.apply(position, move)
        return updateGame(game, game.copy(moves = game.moves + move, result = StandardRules.outcome(history + next)))
    }

    private fun writeGame(db: Connection, game: Game, skipDuplicate: Boolean = false, expected: Game? = null): Game? {
        val conflict = if (skipDuplicate)
            " ON CONFLICT(human_source, opponent, moves, dataset_username) WHERE imported = 1 DO NOTHING" else ""
        val sql = if (game.id == 0L)
            "INSERT INTO games (opponent, executable, human_white, moves, result, difficulty, human_source, imported, dataset_username, source_url) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)$conflict RETURNING id"
        else {
            val condition = if (expected == null) "" else " AND moves=? AND result IS ?"
            "UPDATE games SET opponent=?, executable=?, human_white=?, moves=?, result=?, difficulty=?, " +
                "human_source=?, imported=?, dataset_username=?, source_url=? WHERE id=?$condition RETURNING id"
        }
        return db.prepareStatement(sql).use { statement ->
            statement.setString(1, game.opponent)
            statement.setString(2, game.executable)
            statement.setBoolean(3, game.humanWhite)
            statement.setString(4, game.moves.joinToString(" "))
            statement.setString(5, game.result)
            statement.setString(6, game.difficulty.name)
            statement.setString(7, game.humanSource)
            statement.setBoolean(8, game.imported)
            statement.setString(9, game.datasetUsername)
            statement.setString(10, game.sourceUrl)
            if (game.id != 0L) statement.setLong(11, game.id)
            if (expected != null) {
                statement.setString(12, expected.moves.joinToString(" "))
                statement.setString(13, expected.result)
            }
            statement.executeQuery().use {
                if (it.next()) game.copy(id = it.getLong(1)) else null
            }
        }
    }

    fun importGames(games: List<Game>): List<Game> = connect().use { db ->
        db.autoCommit = false
        try {
            val known = db.createStatement().use { statement ->
                statement.executeQuery("""
                    SELECT human_source, opponent, human_white, moves, dataset_username FROM games WHERE imported = 1
                """.trimIndent()).use { rows ->
                    buildSet {
                        while (rows.next()) add(importIdentity(rows.getString("human_source"), rows.getString("opponent"),
                            rows.getBoolean("human_white"), rows.getString("moves"), rows.getString("dataset_username")))
                    }
                }
            }.toMutableSet()
            val inserted = games.mapNotNull { game ->
                require(game.id == 0L && game.imported)
                val normalized = game.copy(datasetUsername = normalizedUsername(game.datasetUsername))
                val key = importIdentity(normalized.humanSource, normalized.opponent, normalized.humanWhite,
                    normalized.moves.joinToString(" "), normalized.datasetUsername)
                if (known.add(key)) writeGame(db, normalized, skipDuplicate = true) else null
            }
            db.commit()
            inserted
        } catch (failure: Exception) {
            db.rollback()
            throw failure
        }
    }

    private data class ImportedGame(val white: String, val black: String, val moves: String, val dataset: String)

    private fun importIdentity(human: String, opponent: String, humanWhite: Boolean, moves: String, dataset: String) =
        ImportedGame(
            normalizedUsername(if (humanWhite) human else opponent),
            normalizedUsername(if (humanWhite) opponent else human),
            moves,
            normalizedUsername(dataset),
        )

    fun recordHumanAttempt(game: Game, move: Move): RecordedAttempt = connect().use { db ->
        val history = game.positions()
        val position = history.last()
        check(game.id > 0 && !game.imported && game.result == null && position.white == game.humanWhite) { "No human move is due." }
        val ply = game.moves.size
        val beforeFen = position.fen(ply)
        val piece = position.board.getOrNull(move.from) ?: '.'
        db.autoCommit = false
        try {
            val id = db.prepareStatement("""
                INSERT INTO move_attempts (game_id, ply, source, before_fen, piece, from_square, to_square, promotion)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
            """.trimIndent()).use { statement ->
                statement.setLong(1, game.id)
                statement.setInt(2, ply)
                statement.setString(3, game.humanSource)
                statement.setString(4, beforeFen)
                statement.setString(5, piece.toString())
                statement.setInt(6, move.from)
                statement.setInt(7, move.to)
                statement.setString(8, move.promotion.toString())
                statement.executeQuery().use { rows ->
                    check(rows.next())
                    rows.getLong(1)
                }
            }
            db.prepareStatement("SELECT moves, result FROM games WHERE id=?").use {
                it.setLong(1, game.id)
                it.executeQuery().use { rows ->
                    check(rows.next() && rows.getString("result") == null &&
                        rows.getString("moves") == game.moves.joinToString(" ")) {
                        "The saved game changed before the attempt was recorded."
                    }
                }
            }
            val violation = StandardRules.validate(position, move)
            val saved = if (violation == null) {
                val next = StandardRules.apply(position, move)
                save(db, game.copy(moves = game.moves + move, result = StandardRules.outcome(history + next)))
            } else {
                db.prepareStatement("UPDATE move_attempts SET violation=? WHERE id=?").use {
                    it.setString(1, violation.name)
                    it.setLong(2, id)
                    it.executeUpdate()
                }
                game
            }
            db.commit()
            RecordedAttempt(MoveAttempt(id, game.id, ply, game.humanSource, beforeFen, piece, move,
                violation, Review.UNREVIEWED), saved)
        } catch (failure: Exception) {
            db.rollback()
            throw failure
        }
    }

    fun attempts(): List<MoveAttempt> = connect().use { db ->
        db.createStatement().use { statement ->
            statement.executeQuery("SELECT * FROM move_attempts ORDER BY id DESC").use { rows ->
                buildList {
                    while (rows.next()) {
                        add(MoveAttempt(rows.getLong("id"), rows.getLong("game_id"), rows.getInt("ply"),
                            rows.getString("source"), rows.getString("before_fen"), rows.getString("piece").single(),
                            Move(rows.getInt("from_square"), rows.getInt("to_square"), rows.getString("promotion").single()),
                            rows.getString("violation")?.let(Violation::valueOf), Review.valueOf(rows.getString("review"))))
                    }
                }
            }
        }
    }

    fun reviewAttempt(id: Long, review: Review) = connect().use { db ->
        db.prepareStatement("UPDATE move_attempts SET review=? WHERE id=? AND violation IS NOT NULL").use {
            it.setString(1, review.name)
            it.setLong(2, id)
            check(it.executeUpdate() == 1) { "Rejected attempt could not be updated." }
        }
    }

    fun games(): List<Game> = connect().use { db ->
        db.createStatement().use { statement ->
            statement.executeQuery("SELECT * FROM games ORDER BY id DESC").use { rows ->
                buildList {
                    while (rows.next()) {
                        val id = rows.getLong("id")
                        val moves = rows.getString("moves").split(' ').filter(String::isNotEmpty).map { token ->
                            check(STORED_MOVE.matches(token)) { "Saved game $id has an invalid move: $token." }
                            fun index(offset: Int) = (8 - token[offset + 1].digitToInt()) * 8 + (token[offset] - 'a')
                            Move(index(0), index(2), token.getOrElse(4) { '.' })
                        }
                        val level = rows.getString("difficulty")
                        val difficulty = Difficulty.entries.firstOrNull { it.name == level }
                            ?: error("Saved game $id has an unknown difficulty: $level.")
                        add(Game(id, rows.getString("opponent"), rows.getString("executable"),
                            rows.getBoolean("human_white"), moves, rows.getString("result"),
                            difficulty, rows.getString("human_source"), rows.getBoolean("imported"),
                            rows.getString("dataset_username"), rows.getString("source_url")))
                    }
                }
            }
        }
    }
}

private val STORED_MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

internal fun Game.trainingEligible() = if (imported) moves.isNotEmpty() else
    reference && result != null && moves.indices.any { (it % 2 == 0) != humanWhite }

internal fun Game.referenceMilestoneEligible() = reference && trainingEligible()
