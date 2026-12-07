package scp1875.analysis

import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PositionReport(val analysis: PositionAnalysisResult, val facts: List<PositionFact>,
                          val apiVersion: Int = ANALYSIS_API_VERSION, val perspective: String = "white")

@Serializable
data class EvaluationPoint(val ply: Int, val evaluation: Evaluation?)

object AnalysisJson {
    private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    fun positionRequest(text: String): PositionAnalysisRequest = json.decodeFromString(text)
    fun gameRequest(text: String): GameAnalysisRequest = json.decodeFromString(text)
    fun position(report: PositionAnalysisResult): String {
        val fen = analysisFen(report.fen)
        return json.encodeToString(PositionReport(report, positionFacts(fen.position, fen.fullmove)))
    }

    fun readPosition(text: String): PositionReport = json.decodeFromString<PositionReport>(text).also {
        require(it.apiVersion == ANALYSIS_API_VERSION && it.perspective == "white") { "Unsupported position report version." }
    }

    fun game(report: GameAnalysisResult): String = json.encodeToString(report)
    fun readGame(text: String): GameAnalysisResult = json.decodeFromString<GameAnalysisResult>(text).also {
        require(it.apiVersion == ANALYSIS_API_VERSION) { "Unsupported analysis report version." }
    }
}

fun Score.display(): String = when (this) {
    is Score.Centipawns -> if (white < 0) "-${abs(white.toLong()) / 100}.${(abs(white.toLong()) % 100).toString().padStart(2, '0')}"
        else "+${white / 100}.${(white % 100).toString().padStart(2, '0')}"
    is Score.Mate -> (if (whiteWins) "White" else "Black") + if (moves == 0) " wins by mate" else " mates in $moves"
}

fun GameAnalysisResult.evaluationGraph(): List<EvaluationPoint> =
    listOf(EvaluationPoint(0, plies.firstOrNull()?.analysis?.evaluation)) +
        plies.map { EvaluationPoint(it.ply, it.playedLine?.evaluation) }

fun GameAnalysisResult.textReport(): String = buildString {
    appendLine("SCP-1875-A — ${tags["White"] ?: "White"} vs ${tags["Black"] ?: "Black"}")
    appendLine("Engine: ${engine.name} · ${plies.size}/${mainLine.size} plies · White score perspective")
    opening?.let { appendLine("Opening: ${it.eco} ${it.name} (through ply ${it.pliesMatched})") }
    for (move in plies) {
        appendLine("${move.ply}. ${move.played.san} — ${move.assessment.classification.name.lowercase().replace('_', ' ')}")
        appendLine("   ${move.assessment.explanation}")
        move.analysis.variations.firstOrNull()?.let { pv ->
            appendLine("   Line: ${pv.moves.joinToString(" ") { it.san }} (${pv.evaluation.score.display()})")
        }
        for (fact in move.positionFacts + move.alternatives) appendLine("   ${fact.description}")
    }
}

fun GameAnalysisResult.annotatedPgn(): String = buildString {
    val header = linkedMapOf("Event" to "?", "Site" to "?", "Date" to "????.??.??",
        "Round" to "?", "White" to "?", "Black" to "?", "Result" to result)
    header.putAll(tags.filterKeys { it.matches(Regex("[A-Za-z0-9_]+")) })
    header["Result"] = result
    for ((key, value) in header) {
        val escaped = value.map { if (it.isISOControl()) ' ' else it }.joinToString("")
            .replace("\\", "\\\\").replace("\"", "\\\"")
        appendLine("[$key \"$escaped\"]")
    }
    appendLine()
    val start = analysisFen(initialFen)
    var white = start.position.white
    var number = start.fullmove
    for ((i, move) in mainLine.withIndex()) {
        if (white || i == 0) append(if (white) "$number. " else "$number... ")
        append(move.san)
        plies.getOrNull(i)?.let { ply ->
            append(" {SCP-1875-A: ${ply.assessment.classification.name.lowercase().replace('_', ' ')}")
            val played = ply.playedLine?.evaluation
            if (played != null && played.bound == ScoreBound.EXACT) {
                val numeric = when (val score = played.score) {
                    is Score.Centipawns -> score.display()
                    is Score.Mate -> "#${if (score.whiteWins) score.moves else -score.moves}"
                }
                append(" [%eval $numeric]")
            }
            append("}")
            val alternative = ply.analysis.variations.firstOrNull()?.moves.orEmpty()
            if (alternative.isNotEmpty() && alternative.first() != move) {
                append(" (${if (white) "$number." else "$number..."} ")
                append(alternative.joinToString(" ") { it.san })
                append(")")
            }
        }
        append(' ')
        if (!white) { number++; appendLine() }
        white = !white
    }
    appendLine(result)
}

fun EvaluationPoint.pawnValueForGraph(): Double? {
    val exact = evaluation?.takeIf { it.bound == ScoreBound.EXACT } ?: return null
    return when (val score = exact.score) {
        is Score.Centipawns -> (score.white / 100.0).coerceIn(-6.0, 6.0)
        is Score.Mate -> if (score.whiteWins) 6.0 else -6.0
    }
}

fun GameAnalysisResult.svgGraph(): String = buildString {
    appendLine("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 760 240\" role=\"img\" aria-label=\"Chess evaluation from White's perspective\">")
    appendLine("<rect width=\"760\" height=\"240\" fill=\"#151e1b\"/>")
    appendLine("<path d=\"M 52 120 H 736\" fill=\"none\" stroke=\"#85978f\"/>")
    appendLine("<g fill=\"#e8f3e9\" font-size=\"14\" font-family=\"sans-serif\"><text x=\"16\" y=\"28\">+6</text><text x=\"20\" y=\"124\">0</text><text x=\"16\" y=\"220\">−6</text><text x=\"52\" y=\"232\">Ply 0</text><text x=\"670\" y=\"232\">Ply ${mainLine.size}</text></g>")
    var drawing = false
    val trace = StringBuilder()
    for (point in evaluationGraph()) {
        val value = point.pawnValueForGraph()
        if (value == null) {
            drawing = false
            continue
        }
        val x = 52 + (point.ply * 684.0 / mainLine.size.coerceAtLeast(1)).toInt()
        val y = 120 - (value * 16).toInt()
        trace.append(if (drawing) " L $x $y" else " M $x $y")
        appendLine("<circle cx=\"$x\" cy=\"$y\" r=\"2\" fill=\"#a9e3ac\"/>")
        drawing = true
    }
    appendLine("<path d=\"$trace\" fill=\"none\" stroke=\"#a9e3ac\" stroke-width=\"2\"/>")
    appendLine("</svg>")
}

fun readAnalysisInput(path: Path): String = Files.newInputStream(path).use { input ->
    val bytes = input.readNBytes(2_000_001)
    require(bytes.size <= 2_000_000) { "This input exceeds 2 MB." }
    Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
}
