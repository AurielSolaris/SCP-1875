package scp1875.analysis

import chess.Position
import chess.fen
import chess.readStandardPgn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AnalysisTest {
    @Test fun validatesFensAndReconstructsHistory() {
        val start = Position()
        val e4 = start.play(start.legalUci("e2e4"))
        val request = PositionAnalysisRequest(e4.fen(1), history = PositionHistory(start.fen(0), listOf("e2e4")))
        assertEquals(e4, request.validate().position)
        assertThrows(IllegalArgumentException::class.java) { request.copy(searchMoves = listOf("e7e4")).validate() }
        assertThrows(IllegalArgumentException::class.java) { request.copy(fen = request.fen + "\n").validate() }
        assertThrows(IllegalArgumentException::class.java) {
            request.copy(history = PositionHistory(start.fen(0), listOf("d2d4"))).validate()
        }
        assertThrows(IllegalArgumentException::class.java) { analysisFen("8/8/8/8/8/8/PPPPPPPP/PPK4k w - - 0 1") }
    }

    @Test fun gradesBothColorsAndHandlesConfidenceAndMate() {
        val best = AnalysedMove("e7e5", "e5")
        val chosen = AnalysedMove("g7g5", "g5")
        fun pv(move: AnalysedMove, score: Score, depth: Int?, bound: ScoreBound = ScoreBound.EXACT) =
            PrincipalVariation(1, listOf(move), Evaluation(score, bound), depth)
        val lead = pv(best, Score.Centipawns(-80), 14)
        assertEquals(MoveClassification.BLUNDER,
            assessMove(false, 20, best, chosen, lead, pv(chosen, Score.Centipawns(310), 14)).classification)
        assertEquals(MoveClassification.UNASSESSED,
            assessMove(false, 20, best, chosen, lead, pv(chosen, Score.Centipawns(310), 3)).classification)
        assertEquals(MoveClassification.UNASSESSED,
            assessMove(false, 20, best, chosen, lead, pv(chosen, Score.Centipawns(310), 14, ScoreBound.LOWER)).classification)
        assertEquals(MoveClassification.MISSED_OPPORTUNITY, assessMove(false, 20, best, chosen,
            pv(best, Score.Mate(2, false), 14), pv(chosen, Score.Centipawns(-60), 14)).classification)
        assertEquals(MoveClassification.FORCED, assessMove(false, 1, chosen, chosen, null, null).classification)
    }

    @Test fun recognizesEvidenceWithoutAssertingForcedMaterialGain() {
        val fork = analysisFen("4k3/8/8/3q4/8/3N4/8/K7 w - - 0 1").position
        val jump = fork.legalUci("d3e5")
        assertFalse(moveFacts(fork, jump, fork.play(jump)).any { it.kind == FactKind.FORK })
        val actual = analysisFen("8/5k2/6q1/8/2N5/8/8/K7 w - - 0 1").position
        val move = actual.legalUci("c4e5")
        assertTrue(moveFacts(actual, move, actual.play(move)).any { it.kind == FactKind.FORK })
        val pin = analysisFen("4k3/4n3/8/8/8/8/8/K3R3 w - - 0 1").position
        assertTrue(positionFacts(pin).any { it.kind == FactKind.ABSOLUTE_PIN })
        val skewer = analysisFen("4k3/8/1r6/2q5/8/8/8/K5B1 w - - 0 1").position
        assertTrue(positionFacts(skewer).any { it.kind == FactKind.SKEWER })
        val discovery = analysisFen("4k3/8/8/8/8/8/4B3/K3R3 w - - 0 1").position
        val reveal = discovery.legalUci("e2b5")
        val facts = moveFacts(discovery, reveal, discovery.play(reveal))
        assertTrue(facts.any { it.kind == FactKind.DISCOVERED_ATTACK })
        assertTrue(facts.any { it.kind == FactKind.DOUBLE_CHECK })
        val kings = analysisFen("8/8/4k3/8/4K3/8/P7/8 w - - 0 1").position
        assertTrue(positionFacts(kings).any { it.kind == FactKind.OPPOSITION })
        assertTrue(positionFacts(kings).any { it.kind == FactKind.PASSED_PAWN })
    }

    @Test fun partialReviewResumesAndExportsOriginalAndAnnotatedForms() = runBlocking {
        val backend = object : AnalysisBackend {
            override suspend fun capabilities() = EngineCapabilities("Test engine")
            override suspend fun stopAnalysis() {}
            override fun close() {}
            override suspend fun analysePosition(request: PositionAnalysisRequest): PositionAnalysisResult {
                val pos = request.validate().position
                val first = request.searchMoves.firstOrNull() ?: pos.legalMoves().first().toString()
                val line = pos.variation(listOf(first))
                return PositionAnalysisResult(request.fen, capabilities(), line.first(),
                    listOf(PrincipalVariation(1, line, Evaluation(Score.Centipawns(15)), 10)), 1, 1)
            }
        }
        val request = GameAnalysisRequest("[White \"Alice\"]\n[Black \"Bob\"]\n\n1. e4 {Keep me} c5 2. Nf3 d6 *",
            profile = AnalysisProfile.Quick)
        val service = ChessAnalysis(backend)
        var partial: GameAnalysisResult? = null
        try {
            service.analyseGame(request, onProgress = { partial = it; throw CancellationException("test") })
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
        val saved = AnalysisJson.readGame(AnalysisJson.game(requireNotNull(partial)))
        assertEquals(1, saved.plies.size)
        val done = service.analyseGame(request, resume = saved)
        assertTrue(done.complete)
        assertEquals("Sicilian Defense", openingOfPrefix(done, 2)?.name)
        assertEquals(request.pgn, done.request.pgn)
        assertTrue(done.annotatedPgn().contains("{SCP-1875-A:"))
        assertEquals(readStandardPgn(request.pgn).single().moves, readStandardPgn(done.annotatedPgn()).single().moves)
        assertEquals(5, done.evaluationGraph().size)
        assertTrue(done.svgGraph().contains("Ply 4"))
    }

    @Test fun supportsStandardSetupTagsForAnalysis() {
        val setup = "[SetUp \"1\"]\n[FEN \"7k/8/8/8/8/8/P7/K7 w - - 0 30\"]\n\n30. a4 *"
        assertEquals(30, readStandardPgn(setup).single().initial.fullmove)
        assertThrows(IllegalArgumentException::class.java) { chess.readPgn(setup) }
    }

    private fun openingOfPrefix(game: GameAnalysisResult, plies: Int) = findOpening(game.mainLine.take(plies))
}
