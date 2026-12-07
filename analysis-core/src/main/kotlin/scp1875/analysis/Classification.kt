package scp1875.analysis

import kotlin.math.roundToInt

fun assessMove(
    white: Boolean,
    legalMoveCount: Int,
    recommended: AnalysedMove?,
    played: AnalysedMove,
    bestLine: PrincipalVariation?,
    playedLine: PrincipalVariation?,
    thresholds: ClassificationThresholds = ClassificationThresholds(),
): MoveAssessment {
    if (legalMoveCount == 1) return MoveAssessment(MoveClassification.FORCED, explanation = "Only one legal move.")
    if (recommended == played) return MoveAssessment(MoveClassification.BEST, explanation = "The engine selected ${played.san}.")
    if (bestLine == null || playedLine == null || bestLine.evaluation.bound != ScoreBound.EXACT ||
        playedLine.evaluation.bound != ScoreBound.EXACT ||
        minOf(bestLine.depth ?: 0, playedLine.depth ?: 0) < thresholds.minimumDepth ||
        kotlin.math.abs((bestLine.depth ?: 0) - (playedLine.depth ?: 0)) > 3) {
        return MoveAssessment(MoveClassification.UNASSESSED, explanation = "Comparable, exact search scores are unavailable.")
    }
    val best = bestLine.evaluation.score
    val actual = playedLine.evaluation.score
    val bestMate = (best as? Score.Mate)?.let { it.whiteWins == white }
    val actualMate = (actual as? Score.Mate)?.let { it.whiteWins == white }
    if (bestMate != null || actualMate != null) return when {
        actualMate == false && bestMate != false -> MoveAssessment(MoveClassification.BLUNDER,
            explanation = "${played.san} allows a forced mate in the searched line.")
        bestMate == true && actualMate != true -> MoveAssessment(MoveClassification.MISSED_OPPORTUNITY,
            explanation = "${recommended?.san ?: "The leading move"} has a forced mate in the searched line.")
        else -> MoveAssessment(MoveClassification.GOOD, explanation = "The mate outcome is comparable in the searched lines.")
    }

    val sign = if (white) 1 else -1
    val expected = (best as Score.Centipawns).white * sign
    val observed = (actual as Score.Centipawns).white * sign
    val loss = (expected - observed).coerceAtLeast(0)
    // Score changes matter less when both evaluations retain a large advantage for the same side.
    val normalized = (contextValue(expected) - contextValue(observed)).roundToInt().coerceAtLeast(0)
    val grade = when {
        normalized >= thresholds.blunder -> MoveClassification.BLUNDER
        normalized >= thresholds.mistake -> MoveClassification.MISTAKE
        normalized >= thresholds.inaccuracy -> MoveClassification.INACCURACY
        normalized <= thresholds.excellent -> MoveClassification.EXCELLENT
        else -> MoveClassification.GOOD
    }
    return MoveAssessment(grade, loss, normalized,
        "Compared with ${recommended?.san ?: "the leading move"}, ${played.san} loses $loss centipawns in the searched lines.")
}

private fun contextValue(score: Int): Double =
    score.coerceIn(-200, 200) + (score - score.coerceIn(-200, 200)).coerceIn(-1000, 1000) * 0.20
