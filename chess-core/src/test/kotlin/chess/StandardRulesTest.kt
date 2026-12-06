package chess

import org.junit.Assert.assertEquals
import org.junit.Test

class StandardRulesTest {
    @Test
    fun startingPositionPerft() {
        fun perft(position: Position, depth: Int): Long = if (depth == 0) 1 else
            StandardRules.candidates(position).sumOf { perft(StandardRules.apply(position, it), depth - 1) }

        assertEquals(listOf(20L, 400L, 8902L, 197281L), (1..4).map { perft(Position(), it) })
    }

    @Test
    fun distinguishesBlockersFromGeometryAndKingSafety() {
        val start = Position()
        assertEquals(Violation.PIECE_MOVEMENT, StandardRules.validate(start, Move(56, 40)))
        assertEquals(Violation.PIECE_GEOMETRY, StandardRules.validate(start, Move(62, 44)))
        val pinned = Position("k...r..." + ".".repeat(40) + "....R..." + "....K...", castles = "")
        assertEquals(Violation.KING_SAFETY, StandardRules.validate(pinned, Move(52, 51)))
    }
}
