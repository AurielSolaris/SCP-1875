package scp1875.analysis.cli

import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import scp1875.analysis.AnalysisJson
import scp1875.analysis.AnalysisProfile
import scp1875.analysis.ChessAnalysis
import scp1875.analysis.GameAnalysisRequest
import scp1875.analysis.PositionAnalysisRequest
import scp1875.analysis.StockfishInstallations
import scp1875.analysis.UciAnalysisBackend
import scp1875.analysis.annotatedPgn
import scp1875.analysis.svgGraph
import scp1875.analysis.readAnalysisInput
import scp1875.analysis.textReport
import kotlin.system.exitProcess

object AnalysisCli {
    @JvmStatic fun main(args: Array<String>) {
        runBlocking {
            try {
                execute(args)
            } catch (error: Exception) {
                System.err.println(error.message ?: "Analysis failed.")
                exitProcess(1)
            }
        }
    }

    private suspend fun execute(args: Array<String>) {
        val installs = StockfishInstallations()
        val command = args.firstOrNull()
        if (command == "install-stockfish") {
            println(installs.installLatest().executable)
            return
        }
        if (command == "engines") {
            installs.discover()?.let(::println)
            return
        }
        require(command in setOf("fen", "pgn", "position-json", "game-json") && args.size in 2..5) {
            "Usage: fen|pgn|position-json|game-json INPUT [quick|standard|deep] [ENGINE] [json|pgn|text|svg]. " +
                "Use engines or install-stockfish to manage Stockfish discovery. Use - as input for stdin."
        }
        val input = if (args[1] == "-") System.`in`.readNBytes(2_000_001).toString(Charsets.UTF_8)
        else if (command == "fen") args[1] else readAnalysisInput(Path.of(args[1]))
        require(input.length <= 2_000_000)
        val profile = when (args.getOrNull(2) ?: "standard") {
            "quick" -> AnalysisProfile.Quick
            "standard" -> AnalysisProfile.Standard
            "deep" -> AnalysisProfile.Deep
            else -> error("Unknown profile.")
        }
        val engine = installs.discover(args.getOrNull(3)?.takeUnless { it == "-" }?.let(Path::of))
            ?: error("No engine found. Select an executable or run install-stockfish.")
        UciAnalysisBackend(engine).use { backend ->
            val service = ChessAnalysis(backend)
            if (command == "fen" || command == "position-json") {
                val request = if (command == "position-json") AnalysisJson.positionRequest(input)
                else PositionAnalysisRequest(input.trim(), profile.limit, profile.multiPv)
                println(AnalysisJson.position(service.analysePosition(request)))
            } else {
                val request = if (command == "game-json") AnalysisJson.gameRequest(input) else GameAnalysisRequest(input, profile = profile)
                val result = service.analyseGame(request)
                print(when (args.getOrNull(4) ?: "json") {
                    "json" -> AnalysisJson.game(result)
                    "pgn" -> result.annotatedPgn()
                    "text" -> result.textReport()
                    "svg" -> result.svgGraph()
                    else -> error("Unknown report format.")
                })
            }
        }
    }
}
