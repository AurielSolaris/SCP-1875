package chess

import org.junit.Assert.*
import org.junit.Test

class PositionRegressionTest {
    @Test
    fun establishedPerftPositionsCoverCastlingEnPassantAndPromotions() {
        fun perft(position: Position, depth: Int): Long = if (depth == 0) 1 else
            position.legalMoves().sumOf { perft(position.play(it), depth - 1) }
        val fixtures = listOf(
            "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1" to
                listOf(48L, 2039L, 97862L),
            "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1" to
                listOf(14L, 191L, 2812L, 43238L),
            "rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8" to
                listOf(44L, 1486L, 62379L),
        )
        for ((fen, counts) in fixtures) {
            val position = parseFen(fen).position
            assertEquals(fen, counts, counts.indices.map { perft(position, it + 1) })
        }
    }

    @Test
    fun rejectedEnPassantKeepsTheBoardAndDoesNotAffectRepetition() {
        val fen = "k3r3/8/8/3pP3/8/8/8/4K3 w - d6 0 9"
        val parsed = parseFen(fen)
        val position = parsed.position
        assertEquals(fen, parsed.fen())
        val attempt = Move(28, 19)
        assertEquals(Violation.KING_SAFETY, StandardRules.validate(position, attempt))
        assertFalse(attempt in position.legalMoves())
        assertEquals(fen, parsed.fen())
        assertEquals(position.copy(ep = -1, halfmoves = 1).key(), position.key())
        assertNotEquals(position.copy(ep = -1, halfmoves = 1), position)

        val legal = parseFen("k7/8/8/3pP3/8/8/8/4K3 w - d6 0 9").position
        assertNotEquals(legal.copy(ep = -1).key(), legal.key())
        assertEquals('p', legal.capturedPiece(attempt))
        assertEquals('.', legal.play(attempt).board[27])
    }

    @Test
    fun castlingRightsAreRemovedOnRookCaptureAndValidatedInFen() {
        val position = parseFen("r3k2r/8/8/8/8/8/8/R3K2R w qkQK - 0 1").position
        assertEquals("KQkq", position.castles)
        val capture = position.legalMoves().single { it.toString() == "a1a8" }
        assertEquals("Kk", position.play(capture).castles)
        assertEquals(0, position.play(capture).halfmoves)
        assertThrows(IllegalArgumentException::class.java) {
            parseFen("4k3/8/8/8/8/8/8/4K3 w K - 0 1")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseFen("4k3/8/8/8/8/8/8/4K3 w - d6 0 1")
        }
    }

    @Test
    fun adjudicatesMateStalemateRepetitionMaterialAndTheMoveClock() {
        fun result(fen: String): String? = parseFen(fen).position.let { it.result(listOf(it)) }
        assertEquals("1-0 · Checkmate", result("7k/6Q1/6K1/8/8/8/8/8 b - - 100 51"))
        assertEquals("½-½ · Stalemate", result("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1"))
        assertEquals("½-½ · Fifty-move rule", result("7k/8/8/8/8/8/8/R3K3 w - - 100 51"))
        assertNull(result("7k/8/8/8/8/8/8/R3K3 w - - 99 51"))
        assertEquals("½-½ · Insufficient material", result("6k1/8/8/8/8/2b5/8/B3K3 w - - 0 1"))
        assertNull(result("6k1/8/8/8/8/3b4/8/B3K3 w - - 0 1"))
        assertNull(result("7k/8/8/8/8/8/8/1N2K1N1 w - - 0 1"))
        val repeat = listOf("g1f3", "g8f6", "f3g1", "f6g8")
        val states = (repeat + repeat).runningFold(Position()) { position, move ->
            position.play(position.legalMoves().single { it.toString() == move })
        }
        assertNull(states[4].result(states.take(5)))
        assertEquals("½-½ · Threefold repetition", states.last().result(states))
    }
}
