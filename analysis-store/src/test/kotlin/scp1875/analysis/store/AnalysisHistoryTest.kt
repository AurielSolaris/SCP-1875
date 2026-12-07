package scp1875.analysis.store

import chess.Position
import chess.fen
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import scp1875.analysis.*

class AnalysisHistoryTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun reopensBothKindsOfAnalysisAndKeepsOriginalPgn() {
        val path = directory.root.toPath().resolve("history.sqlite")
        val history = AnalysisHistory(path)
        val fen = Position().fen(0)
        val engine = EngineCapabilities("Fixture engine")
        val position = PositionAnalysisResult(fen, engine, AnalysedMove("e2e4", "e4"), emptyList(), 1, 1)
        val pgn = "[White \"Alice\"]\n[Black \"Bob\"]\n\n1. e4 {Original comment} *"
        val review = GameAnalysisResult(GameAnalysisRequest(pgn), mapOf("White" to "Alice", "Black" to "Bob"),
            fen, "*", listOf(requireNotNull(position.bestMove)), engine, emptyList())
        val id = UUID.randomUUID()
        history.savePosition(position)
        history.save(id, review)
        val reopened = AnalysisHistory(path)
        assertEquals(review, reopened.load(id))
        assertEquals("Alice vs Bob", reopened.list().single().title)
        assertEquals(position, reopened.loadPosition(reopened.listPositions().single().id))
        assertNull(reopened.load(UUID.randomUUID()))
    }
}
