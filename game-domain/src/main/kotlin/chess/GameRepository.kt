package chess

interface GameRepository {
    fun games(): List<Game>
    fun save(game: Game): Game
    fun updateGame(expected: Game, updated: Game): Game
    fun importGames(games: List<Game>): List<Game>

    fun recordHumanAttempt(game: Game, move: Move): RecordedAttempt
    fun saveEngineMove(game: Game, move: Move): Game
    fun attempts(): List<MoveAttempt>
    fun reviewAttempt(id: Long, review: Review)

    fun trainingSettings(): TrainingSettings?
    fun saveTrainingSettings(settings: TrainingSettings)
    fun importedTrainingResult(): ImportedTrainingResult?
    fun saveImportedTrainingResult(result: ImportedTrainingResult)
}
