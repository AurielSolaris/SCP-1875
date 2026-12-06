package chess

internal data class TrainingSettings(
    val datasetUsername: String = "",
    val humanSource: String = "Human",
    val importedLimit: Int? = null,
    val humanLimit: Int? = 0,
    val referenceLimit: Int? = null,
) {
    init {
        require(listOfNotNull(importedLimit, humanLimit, referenceLimit).all { it >= 0 })
    }
}

internal data class ImportedTrainingResult(
    val datasetUsername: String,
    val gamesProcessed: Int,
    val movesLearned: Int,
)

internal data class TrainingGames(
    val imported: List<Game>,
    val human: List<Game>,
    val reference: List<Game>,
) {
    fun limitedBy(settings: TrainingSettings) = TrainingGames(
        imported.take(settings.importedLimit ?: imported.size),
        human.take(settings.humanLimit ?: human.size),
        reference.take(settings.referenceLimit ?: reference.size),
    )
}

internal fun trainingGames(games: List<Game>, settings: TrainingSettings): TrainingGames {
    val latest = games.sortedByDescending(Game::id)
    return TrainingGames(
        imported = latest.filter {
            it.imported && it.trainingEligible() &&
                (settings.datasetUsername.isEmpty() || it.datasetUsername == settings.datasetUsername)
        },
        human = latest.filter {
            !it.imported && it.result != null &&
                normalizedUsername(it.humanSource) == normalizedUsername(settings.humanSource) &&
                it.moves.size >= if (it.humanWhite) 1 else 2
        },
        reference = latest.filter(Game::referenceMilestoneEligible),
    )
}
