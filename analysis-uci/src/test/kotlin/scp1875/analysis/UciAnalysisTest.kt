package scp1875.analysis

import chess.Position
import chess.fen
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UciAnalysisTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun readsScoresAndBoundsFromWhitePerspective() {
        val position = analysisFen("7k/8/8/8/8/8/P7/K7 b - - 0 1").position
        val parsed = requireNotNull(parseVariation("info depth 11 seldepth 20 multipv 2 score cp 55 lowerbound nodes 140 nps 50 time 2 tbhits 3 pv h8g8", position))
        assertEquals(Evaluation(Score.Centipawns(-55), ScoreBound.UPPER), parsed.evaluation)
        assertEquals(20, parsed.selectiveDepth)
        assertEquals(3L, parsed.tablebaseHits)
        val mate = requireNotNull(parseVariation("info depth 11 score mate -3 pv h8g8", position))
        assertEquals(Score.Mate(3, true), mate.evaluation.score)
        assertNull(parseVariation("info depth 11 score cp 55 pv h8f8", position))
    }

    @Test(timeout = 8000) fun reusesProcessAndStopsInfiniteSearch() = runBlocking {
        val file = engine("""
            uci) echo "id name Fake $$"; echo "option name MultiPV type spin default 1 min 1 max 2"; echo uciok ;;
            isready) echo readyok ;;
            'go infinite'*) touch "${directory.root}/started" ;;
            'go depth'*|stop) echo "info depth 5 multipv 1 score cp 20 pv e2e4"; echo "bestmove e2e4" ;;
            quit) exit ;;
        """.trimIndent())
        UciAnalysisBackend(file).use { backend ->
            val fen = Position().fen(0)
            val capabilities = backend.capabilities()
            val first = backend.analysePosition(PositionAnalysisRequest(fen, SearchLimit.Depth(5), multiPv = 1))
            assertEquals("e2e4", first.bestMove?.uci)
            assertEquals(capabilities, first.engine)
            val live = async { backend.analysePosition(PositionAnalysisRequest(fen, SearchLimit.Infinite, multiPv = 1)) }
            withTimeout(3000) { while (!Files.exists(directory.root.toPath().resolve("started"))) delay(10) }
            backend.stopAnalysis()
            assertTrue(live.await().stopped)
            assertEquals(capabilities, backend.analysePosition(PositionAnalysisRequest(fen, SearchLimit.Depth(4))).engine)
        }
    }

    @Test(timeout = 8000) fun recoversAfterTimeoutAndRejectsProcessExit() = runBlocking {
        val file = engine("""
            uci) echo "id name Fake $$"; echo uciok ;;
            isready) echo readyok ;;
            'go depth 2') exit 4 ;;
            quit) exit ;;
        """.trimIndent())
        UciAnalysisBackend(file).use { backend ->
            val fen = Position().fen(0)
            val first = backend.capabilities()
            try {
                backend.analysePosition(PositionAnalysisRequest(fen, SearchLimit.Depth(1), timeoutMillis = 100))
                fail("Expected timeout")
            } catch (expected: EngineProtocolException) { assertTrue(expected.message.orEmpty().contains("timed out")) }
            assertNotEquals(first.name, backend.capabilities().name)
            try {
                backend.analysePosition(PositionAnalysisRequest(fen, SearchLimit.Depth(2), timeoutMillis = 1000))
                fail("Expected process exit")
            } catch (_: java.io.EOFException) {}
        }
    }

    @Test(timeout = 45000) fun installedStockfishAnalysesMultiPvTacticsAndPgn() = runBlocking {
        val executable = StockfishInstallations().discover()
        assumeTrue("Install Stockfish to enable the real process test.", executable != null)
        UciAnalysisBackend(requireNotNull(executable)).use { backend ->
            val start = backend.analysePosition(PositionAnalysisRequest(Position().fen(0), SearchLimit.Depth(9), 3))
            assertEquals(3, start.variations.size)
            assertTrue(start.engine.name.contains("Stockfish"))
            assertEquals(start.bestMove, start.variations.first().moves.first())
            val mate = backend.analysePosition(PositionAnalysisRequest("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1"))
            assertEquals(TerminalPosition.CHECKMATE, mate.terminal)
            assertEquals(Score.Mate(0, true), mate.evaluation?.score)
            assertEquals(TerminalPosition.STALEMATE,
                backend.analysePosition(PositionAnalysisRequest("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")).terminal)
            val review = ChessAnalysis(backend).analyseGame(GameAnalysisRequest("1. f3 e5 2. g4 Qh4# 0-1",
                profile = AnalysisProfile.Quick))
            assertTrue(review.complete)
            assertEquals("Qh4#", review.mainLine.last().san)
            assertEquals(MoveClassification.BLUNDER, review.plies[2].assessment.classification)
            assertTrue(review.plies.last().positionFacts.any { it.kind == FactKind.CHECKMATE })
        }
    }

    private fun engine(cases: String): Path {
        assumeTrue(Files.isExecutable(Path.of("/bin/sh")))
        val file = directory.newFile("engine").toPath()
        Files.writeString(file, "#!/bin/sh\nwhile IFS= read -r line; do\ncase \"${'$'}line\" in\n$cases\nesac\ndone\n")
        assertTrue(file.toFile().setExecutable(true))
        return file
    }
}
