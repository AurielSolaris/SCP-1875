package chess

internal enum class Review(val label: String) {
    UNREVIEWED("Unreviewed"), MISTAKE("Accidental move"), MISCLICK("Misclick"), EXPERIMENT("Experiment"),
}

internal data class MoveAttempt(
    val id: Long,
    val gameId: Long,
    val ply: Int,
    val source: String,
    val beforeFen: String,
    val piece: Char,
    val move: Move,
    val violation: Violation?,
    val review: Review,
) {
    val anomalyEligible get() = violation == Violation.PIECE_GEOMETRY && review == Review.MISTAKE
}

internal data class RecordedAttempt(val attempt: MoveAttempt, val game: Game)
