package chess

import org.junit.Assert.assertEquals
import org.junit.Test

class SanTest {
    @Test
    fun formatsCastlingEnPassantPromotionAndDisambiguation() {
        val castling = parseFen("1k6/8/8/8/8/8/8/R3K2R w KQ - 0 1").position
        assertEquals("O-O", notation(castling, "e1g1"))
        assertEquals("O-O-O", notation(castling, "e1c1"))

        val enPassant = parseFen("k7/8/8/3pP3/8/8/8/4K3 w - d6 0 9").position
        assertEquals("exd6", notation(enPassant, "e5d6"))

        val promotion = parseFen("7k/4P3/8/8/8/8/8/4K3 w - - 0 1").position
        assertEquals("e8=Q+", notation(promotion, "e7e8q"))

        val knights = parseFen("k7/8/8/8/8/8/8/1N2KN2 w - - 0 1").position
        assertEquals("Nbd2", notation(knights, "b1d2"))
        assertEquals("Nfd2", notation(knights, "f1d2"))
    }

    private fun notation(position: Position, uci: String): String {
        val candidates = StandardRules.candidates(position)
        val move = candidates.single { it.toString() == uci }
        return san(position, move, StandardRules.apply(position, move), candidates)
    }
}
