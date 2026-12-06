package chess

import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

private fun Game.score(): String = when (val score = result?.substringBefore(" · ")) {
    "½-½" -> "1/2-1/2"
    null -> "*"
    else -> score
}

internal fun Game.writePgn(output: Writer) {
    fun tag(name: String, value: String) {
        val escaped = value.replace('\r', ' ').replace('\n', ' ').replace("\\", "\\\\").replace("\"", "\\\"")
        output.write("[$name \"$escaped\"]\n")
    }
    tag("Event", "Chess Ception")
    tag("Site", "?")
    tag("Date", "????.??.??")
    tag("Round", id.toString())
    tag("White", if (humanWhite) humanSource else opponent)
    tag("Black", if (humanWhite) opponent else humanSource)
    tag("Result", score())
    tag("Difficulty", difficulty.label)
    if (imported && datasetUsername.isNotEmpty()) tag("DatasetUsername", datasetUsername)
    if (sourceUrl.isNotEmpty()) tag("Link", sourceUrl)
    output.write("\n")

    var line = ""
    fun token(value: String) {
        if (line.length + value.length + 1 > 79) {
            output.write("$line\n")
            line = ""
        }
        line = if (line.isEmpty()) value else "$line $value"
    }

    var position = Position()
    for ((index, move) in moves.withIndex()) {
        if (index % 2 == 0) token("${index / 2 + 1}.")
        val next = position.play(move)
        token(san(position, move, next))
        position = next
    }
    token(score())
    output.write("$line\n")
}

internal fun san(position: Position, move: Move, next: Position?,
                 candidates: List<Move>? = null): String = buildString {
    val kind = position.board[move.from].uppercaseChar()
    val capture = position.board[move.to] != '.' || (kind == 'P' && move.to == position.ep)
    if (kind == 'K' && kotlin.math.abs(move.to - move.from) == 2) {
        append(if (move.to > move.from) "O-O" else "O-O-O")
    } else {
        if (kind == 'P') {
            if (capture) append(square(move.from).first())
        } else {
            append(kind)
            val alternatives = (candidates ?: position.legalMoves()).filter {
                it.to == move.to && it.from != move.from && position.board[it.from] == position.board[move.from]
            }
            if (alternatives.isNotEmpty()) {
                val from = square(move.from)
                if (alternatives.none { it.from % 8 == move.from % 8 }) append(from.first())
                else if (alternatives.none { it.from / 8 == move.from / 8 }) append(from.last())
                else append(from)
            }
        }
        if (capture) append('x')
        append(square(move.to))
        if (move.promotion != '.') append('=').append(move.promotion.uppercaseChar())
    }
    if (next != null && next.inCheck()) append(if (next.legalMoves().isEmpty()) '#' else '+')
}

internal const val GAME_CSV_FORMAT = "chess-ception-1"
internal const val CSV_ESCAPED_PREFIXES = "=+-@'"

internal fun writeDataset(games: List<Game>, output: Writer) {
    output.write("game_id,opponent,human_side,result,termination,training_eligible,uci_moves,difficulty,human_source,imported,dataset_username,source_url,csv_format\r\n")
    for (game in games.sortedBy(Game::id)) {
        val fields = listOf(
            game.id.toString(),
            game.opponent,
            if (game.humanWhite) "white" else "black",
            game.score(),
            game.result?.substringAfter(" · ", "").orEmpty(),
            game.trainingEligible().toString(),
            game.moves.joinToString(" "),
            game.difficulty.label,
            game.humanSource,
            game.imported.toString(),
            game.datasetUsername,
            game.sourceUrl,
            GAME_CSV_FORMAT,
        )
        output.csvRow(fields)
    }
}

private fun Writer.csvRow(fields: List<String>) {
    write(fields.joinToString(",") { field ->
        val first = field.trimStart().firstOrNull()
        val cell = if (first != null && first in CSV_ESCAPED_PREFIXES) "'$field" else field
        "\"${cell.replace("\"", "\"\"")}\""
    } + "\r\n")
}

internal fun writeAttemptDataset(attempts: List<MoveAttempt>, output: Writer) {
    output.write("attempt_id,game_id,ply,source,before_fen,piece,from_square,to_square,promotion,violation,review,anomaly_eligible\r\n")
    for (attempt in attempts.sortedBy(MoveAttempt::id)) {
        output.csvRow(listOf(
            attempt.id.toString(), attempt.gameId.toString(), attempt.ply.toString(), attempt.source,
            attempt.beforeFen, attempt.piece.toString(), square(attempt.move.from), square(attempt.move.to),
            attempt.move.promotion.takeUnless { it == '.' }?.toString().orEmpty(),
            attempt.violation?.name.orEmpty(), attempt.review.name, attempt.anomalyEligible.toString(),
        ))
    }
}

internal fun writeExport(destination: Path, replace: Boolean, write: (Writer) -> Unit) =
    writeExportFile(destination, replace) { temporary -> Files.newBufferedWriter(temporary).use(write) }

internal fun writeExportFile(destination: Path, replace: Boolean, write: (Path) -> Unit) {
    val temporary = Files.createTempFile(destination.parent, ".chess-ception-", ".tmp")
    try {
        write(temporary)
        if (replace) Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
        else Files.move(temporary, destination)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
