package chess

class Training(games: TrainingGames, onImportedProgress: (Int) -> Unit = {}) : MovePreference {
    constructor(games: List<Game>, datasetUsername: String = "") :
        this(trainingGames(games, TrainingSettings(datasetUsername = datasetUsername)).limitedBy(TrainingSettings()))

    private data class ImportedSide(val white: String, val black: String, val moves: List<Move>, val side: Boolean)

    val model = MoveModel()
    var samples = 0
        private set
    var importedSamples = 0
        private set
    var humanSamples = 0
        private set
    val referenceSamples get() = samples - importedSamples - humanSamples

    init {
        val importedSides = mutableSetOf<ImportedSide>()
        fun includeImportedSide(game: Game, white: Boolean): Boolean {
            val whiteName = normalizedUsername(if (game.humanWhite) game.humanSource else game.opponent)
            val blackName = normalizedUsername(if (game.humanWhite) game.opponent else game.humanSource)
            val player = if (white) whiteName else blackName
            // The default pool omits our own engine's moves when a replay is re-imported.
            if (game.datasetUsername.isEmpty() && player == normalizedUsername(CUSTOM)) return false
            return (game.datasetUsername.isEmpty() || game.datasetUsername == player) &&
                importedSides.add(ImportedSide(whiteName, blackName, game.moves, white))
        }

        games.imported.forEachIndexed { index, game ->
            importedSamples += learn(game, includeImportedSide(game, true), includeImportedSide(game, false))
            onImportedProgress(index + 1)
        }
        for (game in games.human) {
            humanSamples += learn(game, game.humanWhite, !game.humanWhite)
        }
        for (game in games.reference) {
            learn(game, !game.humanWhite, game.humanWhite)
        }
    }

    private fun learn(game: Game, whiteMoves: Boolean, blackMoves: Boolean): Int {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Training stopped")
        if (!whiteMoves && !blackMoves) return 0
        var learned = 0
        var position = Position()
        for (move in game.moves) {
            if (if (position.white) whiteMoves else blackMoves) {
                model.observe(position, move)
                learned++
            }
            position = position.play(move)
        }
        samples += learned
        return learned
    }

    override fun bonus(position: Position, move: Move, key: String) = model.bonus(position, move, key)
}
