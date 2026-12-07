package scp1875.analysis

import chess.Position

private val UCI_SPACE = Regex("\\s+")
private val optionHeader = Regex("option name (.+?) type (spin|check|string|combo|button)(?: (.*))?")
private val optionField = Regex("(?:^| )(default|min|max|var)(?= |$)")
private val UCI_MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

internal fun parseOption(line: String): EngineOption? {
    val header = optionHeader.matchEntire(line) ?: return null
    val (_, name, type, suffix) = header.groupValues
    val fields = if (type == "string") {
        mapOf("default" to suffix.removePrefix("default ").takeUnless { it == "<empty>" }.orEmpty())
    } else {
        val matches = optionField.findAll(suffix).toList()
        matches.mapIndexed { index, match ->
            match.groupValues[1] to suffix.substring(match.range.last + 1,
                matches.getOrNull(index + 1)?.range?.first ?: suffix.length).trim()
        }.toMap()
    }
    return EngineOption(name, type, fields["default"], fields["min"]?.toIntOrNull(), fields["max"]?.toIntOrNull())
}

internal fun parseVariation(line: String, position: Position): PrincipalVariation? {
    if (!line.startsWith("info ")) return null
    val tokens = line.split(UCI_SPACE)
    val pvIndex = tokens.indexOf("pv")
    if (pvIndex <= 0 || tokens.lastIndex == pvIndex) return null
    val pv = tokens.drop(pvIndex + 1)
    if (pv.size > 256 || pv.any { !UCI_MOVE.matches(it) }) return null
    val header = tokens.take(pvIndex)
    val scoreIndex = header.indexOf("score")
    if (scoreIndex <= 0) return null
    val amount = header.getOrNull(scoreIndex + 2)?.toIntOrNull()?.takeIf { it in -1_000_000..1_000_000 }
        ?: return null
    val score = when (header[scoreIndex + 1]) {
        "cp" -> Score.Centipawns(if (position.white) amount else -amount)
        "mate" -> Score.Mate(kotlin.math.abs(amount), (amount > 0) == position.white)
        else -> return null
    }
    val bound = when (header.getOrNull(scoreIndex + 3)) {
        "lowerbound" -> if (position.white) ScoreBound.LOWER else ScoreBound.UPPER
        "upperbound" -> if (position.white) ScoreBound.UPPER else ScoreBound.LOWER
        else -> ScoreBound.EXACT
    }
    fun number(name: String): Long? {
        val index = header.indexOf(name)
        return if (index < 0) null else header.getOrNull(index + 1)?.toLongOrNull()?.takeIf { it >= 0 }
    }
    val moves = runCatching { position.variation(pv) }.getOrNull() ?: return null
    val rank = number("multipv") ?: 1L
    if (rank !in 1..16) return null
    return PrincipalVariation(rank.toInt(), moves, Evaluation(score, bound),
        number("depth")?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
        number("seldepth")?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
        number("nodes"), number("nps"), number("time"), number("tbhits"))
}
