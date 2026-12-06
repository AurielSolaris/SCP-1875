package chess

data class TrainingSettings(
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

data class ImportedTrainingResult(
    val datasetUsername: String,
    val gamesProcessed: Int,
    val movesLearned: Int,
)
