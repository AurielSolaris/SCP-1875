package chess

const val CUSTOM = "Custom engine"
const val BASELINE = "Built-in reference"
const val MIN_GAMES = 10

data class Game(
    val id: Long = 0,
    val opponent: String = BASELINE,
    val executable: String = "",
    val humanWhite: Boolean = true,
    val moves: List<Move> = emptyList(),
    val result: String? = null,
    val difficulty: Difficulty = Difficulty.STANDARD,
    val humanSource: String = "Human",
    val imported: Boolean = false,
    val datasetUsername: String = "",
    val sourceUrl: String = "",
) {
    fun positions() = moves.runningFold(Position()) { position, move -> position.play(move) }
    val reference get() = !imported && opponent != CUSTOM
}

fun Game.trainingEligible() = if (imported) moves.isNotEmpty() else
    reference && result != null && moves.indices.any { (it % 2 == 0) != humanWhite }

fun Game.referenceMilestoneEligible() = reference && trainingEligible()

fun normalizedUsername(value: String) = value.trim().lowercase()
