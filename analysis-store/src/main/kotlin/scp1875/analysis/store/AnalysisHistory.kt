package scp1875.analysis.store

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import org.sqlite.SQLiteConfig
import scp1875.analysis.AnalysisJson
import scp1875.analysis.GameAnalysisResult
import scp1875.analysis.PositionAnalysisResult

data class ReviewEntry(val id: UUID, val title: String, val reviewed: Int, val total: Int)

data class PositionEntry(val id: UUID, val fen: String, val engine: String)

class AnalysisHistory(path: Path) {
    private val url = "jdbc:sqlite:${path.toAbsolutePath()}"
    private fun connect(): Connection = SQLiteConfig().apply { setBusyTimeout(5_000) }.createConnection(url)

    init {
        Files.createDirectories(path.toAbsolutePath().parent)
        connect().use { db ->
            db.createStatement().use { statement ->
                val version = statement.executeQuery("PRAGMA user_version").use { rows ->
                    check(rows.next())
                    rows.getInt(1)
                }
                require(version in 0..2) { "Unsupported analysis history database version." }
                statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS reviews (
                        id TEXT PRIMARY KEY,
                        title TEXT NOT NULL,
                        reviewed INTEGER NOT NULL,
                        total INTEGER NOT NULL,
                        updated INTEGER NOT NULL,
                        report TEXT NOT NULL
                    )
                """.trimIndent())
                statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS positions (
                        id TEXT PRIMARY KEY,
                        fen TEXT NOT NULL,
                        engine TEXT NOT NULL,
                        updated INTEGER NOT NULL,
                        report TEXT NOT NULL
                    )
                """.trimIndent())
                if (version < 2) statement.execute("PRAGMA user_version = 2")
            }
        }
    }

    fun save(id: UUID, review: GameAnalysisResult) {
        val encoded = AnalysisJson.game(review)
        require(encoded.length <= 32_000_000) { "This review exceeds the history size limit." }
        connect().use { db ->
            db.prepareStatement("""
                INSERT INTO reviews (id, title, reviewed, total, updated, report) VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET title=excluded.title, reviewed=excluded.reviewed,
                    total=excluded.total, updated=excluded.updated, report=excluded.report
                WHERE excluded.reviewed >= reviews.reviewed
            """.trimIndent()).use { statement ->
                statement.setString(1, id.toString())
                statement.setString(2, "${review.tags["White"] ?: "White"} vs ${review.tags["Black"] ?: "Black"}")
                statement.setInt(3, review.plies.size)
                statement.setInt(4, review.mainLine.size)
                statement.setLong(5, Instant.now().toEpochMilli())
                statement.setString(6, encoded)
                statement.executeUpdate()
            }
        }
    }

    fun list(): List<ReviewEntry> = connect().use { db ->
        db.createStatement().use { statement ->
            statement.executeQuery("SELECT id, title, reviewed, total FROM reviews ORDER BY updated DESC LIMIT 100").use { rows ->
                buildList {
                    while (rows.next()) add(ReviewEntry(UUID.fromString(rows.getString(1)), rows.getString(2),
                        rows.getInt(3), rows.getInt(4)))
                }
            }
        }
    }

    fun load(id: UUID): GameAnalysisResult? = connect().use { db ->
        db.prepareStatement("SELECT report FROM reviews WHERE id = ?").use { statement ->
            statement.setString(1, id.toString())
            statement.executeQuery().use { rows ->
                if (rows.next()) AnalysisJson.readGame(rows.getString(1)) else null
            }
        }
    }

    fun savePosition(report: PositionAnalysisResult) {
        val encoded = AnalysisJson.position(report)
        connect().use { db ->
            db.prepareStatement("INSERT INTO positions (id, fen, engine, updated, report) VALUES (?, ?, ?, ?, ?)").use {
                it.setString(1, UUID.randomUUID().toString())
                it.setString(2, report.fen)
                it.setString(3, report.engine.name)
                it.setLong(4, Instant.now().toEpochMilli())
                it.setString(5, encoded)
                it.executeUpdate()
            }
        }
    }

    fun listPositions(): List<PositionEntry> = connect().use { db ->
        db.createStatement().use { statement ->
            statement.executeQuery("SELECT id, fen, engine FROM positions ORDER BY updated DESC LIMIT 100").use { rows ->
                buildList {
                    while (rows.next()) add(PositionEntry(UUID.fromString(rows.getString(1)), rows.getString(2), rows.getString(3)))
                }
            }
        }
    }

    fun loadPosition(id: UUID): PositionAnalysisResult? = connect().use { db ->
        db.prepareStatement("SELECT report FROM positions WHERE id = ?").use { statement ->
            statement.setString(1, id.toString())
            statement.executeQuery().use { rows ->
                if (rows.next()) AnalysisJson.readPosition(rows.getString(1)).analysis else null
            }
        }
    }
}
