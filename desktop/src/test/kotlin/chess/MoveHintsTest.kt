package chess

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MoveHintsTest {
    @Test
    fun marksOnlyLegalMovesFromSelectedPiece() {
        val start = Position()
        assertEquals(mapOf(44 to MoveHint.MOVE, 36 to MoveHint.MOVE), moveHints(start, start.legalMoves(), 52))
        assertEquals(emptyMap<Int, MoveHint>(), moveHints(start, start.legalMoves(), null))
        val pinned = Position("k...r..." + ".".repeat(40) + "....R..." + "....K...", castles = "")
        assertFalse(moveHints(pinned, pinned.legalMoves(), 52).containsKey(51))
    }

    @Test
    fun marksCapturesIncludingEnPassantAndCollapsesPromotionChoices() {
        val enPassant = listOf("e2e4", "a7a6", "e4e5", "d7d5").fold(Position()) { position, notation ->
            position.play(position.legalMoves().single { it.toString() == notation })
        }
        val hints = moveHints(enPassant, enPassant.legalMoves(), 28)
        assertEquals(MoveHint.CAPTURE, hints[19])
        assertEquals(MoveHint.MOVE, hints[20])
        val promotion = Position("r...k..." + ".P......" + ".".repeat(40) + "....K...", castles = "")
        assertEquals(mapOf(0 to MoveHint.CAPTURE, 1 to MoveHint.MOVE), moveHints(promotion, promotion.legalMoves(), 9))
    }

    @Test
    fun marksLegalCastlesAndAcceptsRookClicksForBothColors() {
        val board = "r...k..r" + ".".repeat(48) + "R...K..R"
        for (white in listOf(true, false)) {
            val position = Position(board, white)
            val king = if (white) 60 else 4
            val legal = position.legalMoves()
            val hints = moveHints(position, legal, king)
            assertEquals(MoveHint.CASTLE, hints[king + 2])
            assertEquals(MoveHint.CASTLE, hints[king - 2])
            assertEquals(Move(king, king + 2), castleFromRookClick(position, legal, king, king + 3))
            assertEquals(Move(king, king - 2), castleFromRookClick(position, legal, king, king - 4))
            val castled = position.play(checkNotNull(castleFromRookClick(position, legal, king, king + 3)))
            assertEquals(if (white) 'K' else 'k', castled.board[king + 2])
            assertEquals(if (white) 'R' else 'r', castled.board[king + 1])
            assertEquals('.', castled.board[king + 3])
        }
    }

    @Test
    fun doesNotOfferCastlingThroughCheckOrAfterRightsAreLost() {
        val attacked = Position("k....r.." + ".".repeat(48) + "R...K..R", castles = "KQ")
        assertNull(castleFromRookClick(attacked, attacked.legalMoves(), 60, 63))
        assertEquals(Move(60, 58), castleFromRookClick(attacked, attacked.legalMoves(), 60, 56))
        val noRights = attacked.copy(castles = "")
        assertNull(castleFromRookClick(noRights, noRights.legalMoves(), 60, 56))
        val start = Position()
        assertNull(castleFromRookClick(start, start.legalMoves(), 60, 63))
    }
}
