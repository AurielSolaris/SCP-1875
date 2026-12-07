package chess

import java.io.PushbackReader
import java.io.Reader

private val pgnToken = Regex("""\{[^}]*}|;[^\r\n]*|(?m:^%[^\r\n]*)|\[[A-Za-z0-9_]+\s+"(?:\\.|[^"\\\r\n])*"\s*]|[()]|\$\d+|[^\s{}();\[\]\$]+""")
private val pgnTag = Regex("""\[([A-Za-z0-9_]+)\s+"((?:\\.|[^"\\\r\n])*)"\s*]""")
private val moveNumber = Regex("""^\d+\.+""")
private val notationSuffix = Regex("""[+#?!]+$""")
private val destinationPattern = Regex("[a-h][1-8]")
private val pgnResults = setOf("1-0", "0-1", "1/2-1/2", "*")

data class PgnGame(val tags: Map<String, String>, val initial: FenPosition, val moves: List<Move>, val result: String)

fun readPgn(text: String, onEmptyGame: (() -> Unit)? = null): List<Game> =
    parsePgn(text, allowSetup = false, onEmptyGame).map { game ->
        val score = if (game.result == "1/2-1/2") "½-½" else game.result
        Game(
            opponent = game.tags["Black"]?.takeUnless(String::isBlank) ?: "Unknown Black",
            humanSource = game.tags["White"]?.takeUnless(String::isBlank) ?: "Unknown White",
            moves = game.moves,
            result = if (game.result == "*") null else "$score · Imported result",
            imported = true,
            datasetUsername = normalizedUsername(game.tags["DatasetUsername"].orEmpty()),
            sourceUrl = sourceLink(game.tags["Link"]),
        )
    }

fun readStandardPgn(text: String): List<PgnGame> = parsePgn(text, allowSetup = true, onEmptyGame = null)

private fun parsePgn(text: String, allowSetup: Boolean, onEmptyGame: (() -> Unit)?): List<PgnGame> {
    val input = text.removePrefix("\uFEFF")
    val games = mutableListOf<PgnGame>()
    val tags = mutableMapOf<String, String>()
    val moves = mutableListOf<Move>()
    var initial = FenPosition(Position(), 1)
    var position = initial.position
    var variationDepth = 0
    var previousEnd = 0

    fun fail(message: String): Nothing = throw IllegalArgumentException("PGN game ${games.size + 1}: $message")
    fun finish(result: String) {
        if (moves.isEmpty()) {
            if (onEmptyGame == null) fail("No moves to import.")
            onEmptyGame()
            tags.clear()
            return
        }
        if (tags["Result"]?.let { it != result } == true) fail("Result tag does not match the movetext.")
        games += PgnGame(tags.toMap(), initial, moves.toList(), result)
        initial = FenPosition(Position(), 1)
        position = initial.position
        tags.clear()
        moves.clear()
    }

    for (match in pgnToken.findAll(input)) {
        if ((previousEnd until match.range.first).any { !input[it].isWhitespace() }) {
            fail("Malformed comment, tag, or annotation.")
        }
        previousEnd = match.range.last + 1
        val token = match.value
        when (token.first()) {
            '{', ';', '%', '$' -> continue
            '(' -> { variationDepth++; continue }
            ')' -> {
                if (variationDepth == 0) fail("Unexpected variation ending.")
                variationDepth--
                continue
            }
        }
        if (variationDepth > 0) continue
        if (token.startsWith('[')) {
            if (moves.isNotEmpty()) fail("Missing result marker before the next game.")
            val tag = pgnTag.matchEntire(token) ?: fail("Malformed tag.")
            val key = tag.groupValues[1]
            val value = Regex("""\\(["\\])""").replace(tag.groupValues[2]) { it.groupValues[1] }
            if ((!allowSetup && ((key == "SetUp" && value == "1") ||
                    (key == "FEN" && value != Position().fen(0)))) ||
                (key == "Variant" && value.lowercase() !in setOf("standard", "chess", "normal"))) {
                fail("Only standard chess games starting from the initial position are supported.")
            }
            tags[key] = value
            continue
        }

        val notation = token.replace(moveNumber, "").replace(notationSuffix, "").replace('0', 'O')
        val result = token.replace(moveNumber, "")
        if (result in pgnResults) {
            finish(result)
            continue
        }
        if (notation.isEmpty() || notation == "e.p.") continue
        if (allowSetup && moves.isEmpty()) {
            val fen = tags["FEN"]
            if (tags["SetUp"] == "1" && fen == null) fail("The SetUp tag requires a FEN.")
            if (fen != null) {
                initial = runCatching { parseFen(fen) }.getOrElse { fail(it.message ?: "Invalid FEN.") }
                position = initial.position
            }
        }
        val legal = StandardRules.candidates(position)
        val destination = destinationPattern.findAll(notation).lastOrNull()?.value
        val move = legal.singleOrNull {
            (destination == null || square(it.to) == destination) &&
                san(position, it, next = null, candidates = legal) == notation
        } ?: fail("Unsupported or illegal move $token at ply ${moves.size + 1}.")
        moves += move
        position = StandardRules.apply(position, move)
    }
    if ((previousEnd until input.length).any { !input[it].isWhitespace() } || variationDepth != 0) {
        fail("Incomplete comment, tag, or variation.")
    }
    if (moves.isNotEmpty() || tags.isNotEmpty()) fail("Missing game result marker.")
    require(onEmptyGame != null || games.isNotEmpty()) { "The file contains no games." }
    return games
}


private fun sourceLink(value: String?): String = value.orEmpty().trim().takeIf {
    (it.startsWith("https://") || it.startsWith("http://")) && it.none { char -> char.isWhitespace() || char.isISOControl() }
}.orEmpty()

data class ParsedImport(val games: List<Game>, val skipped: Int)

fun scopeImport(games: List<Game>, username: String): ParsedImport {
    val key = normalizedUsername(username)
    val scoped = games.mapNotNull { game ->
        val player = key.ifEmpty { game.datasetUsername }
        game.copy(datasetUsername = player).takeIf {
            player.isEmpty() || player == normalizedUsername(game.humanSource) ||
                player == normalizedUsername(game.opponent)
        }
    }
    return ParsedImport(scoped, games.size - scoped.size)
}

fun readGameCsv(reader: Reader, username: String): ParsedImport {
    val rows = csvRecords(reader).iterator()
    require(rows.hasNext()) { "The CSV file is empty." }
    val columns = rows.next().map { it.removePrefix("\uFEFF").trim().lowercase() }
    require(columns.distinct().size == columns.size) { "The CSV has duplicate column names." }
    val hasPgn = "pgn" in columns
    require(hasPgn || "uci_moves" in columns) { "The CSV must have a pgn or uci_moves column." }
    val games = mutableListOf<Game>()
    var skipped = 0
    var line = 1
    while (rows.hasNext()) {
        val row = rows.next()
        line++
        if (row.all(String::isBlank)) continue
        require(row.size == columns.size) { "CSV record $line has the wrong number of fields." }
        val supplied = columns.zip(row).toMap()
        val values = if (supplied["csv_format"] == GAME_CSV_FORMAT) {
            supplied.mapValues { (_, value) ->
                val quoted = value.startsWith('\'') &&
                    value.drop(1).trimStart().firstOrNull()?.let { it in CSV_ESCAPED_PREFIXES } == true
                if (quoted) value.drop(1) else value
            }
        } else supplied
        val rules = values["rules"].orEmpty().trim().lowercase()
        val pgn = values["pgn"].orEmpty()
        val standard = rules in setOf("", "chess", "standard", "normal")
        if (!standard || (pgn.isBlank() && values["uci_moves"].isNullOrBlank())) {
            skipped++
            continue
        }
        try {
            val parsed = if (pgn.isNotBlank()) {
                // The rules column can still label a custom starting position as chess.
                if (pgn.lineSequence().any { tag ->
                        val line = tag.trimStart()
                        val fields = if (line.startsWith("[SetUp") || line.startsWith("[FEN"))
                            pgnTag.matchEntire(line.trimEnd())?.groupValues else null
                        fields != null && (fields[1] == "SetUp" && fields[2] == "1" ||
                            fields[1] == "FEN" && fields[2] != Position().fen(0))
                    }) {
                    skipped++
                    continue
                }
                readPgn(pgn) { skipped++ }
            } else {
                listOf(readUciGame(values))
            }
            val sourceUrl = sourceLink(values["source_url"] ?: values["game_url"])
            val scoped = scopeImport(parsed.map { game ->
                if (sourceUrl.isEmpty() || parsed.size != 1 || game.sourceUrl.isNotEmpty()) game
                else game.copy(sourceUrl = sourceUrl)
            }, username)
            games += scoped.games
            skipped += scoped.skipped
        } catch (failure: IllegalArgumentException) {
            throw IllegalArgumentException("CSV record $line: ${failure.message}", failure)
        }
    }
    return ParsedImport(games, skipped)
}

private fun readUciGame(values: Map<String, String>): Game {
    var position = Position()
    val moves = values.getValue("uci_moves").trim().split(Regex("\\s+")).mapIndexed { index, notation ->
        val move = StandardRules.candidates(position).singleOrNull { it.toString() == notation }
            ?: throw IllegalArgumentException("Illegal UCI move $notation at ply ${index + 1}.")
        position = StandardRules.apply(position, move)
        move
    }
    val rawResult = values["result"].orEmpty().ifBlank { "*" }
    require(rawResult in pgnResults) { "Unsupported result $rawResult." }
    val score = if (rawResult == "1/2-1/2") "½-½" else rawResult
    val termination = values["termination"].orEmpty().ifBlank { "Imported result" }
    val side = values["human_side"].orEmpty().trim().lowercase()
    require(side in setOf("", "white", "black")) { "Unsupported human side $side." }
    return Game(
        humanSource = values["human_source"].orEmpty().ifBlank { "Unknown player" },
        opponent = values["opponent"].orEmpty().ifBlank { "Unknown opponent" },
        humanWhite = side != "black",
        result = if (score == "*") null else "$score · $termination",
        moves = moves,
        difficulty = Difficulty.entries.firstOrNull { it.label.equals(values["difficulty"], true) }
            ?: Difficulty.STANDARD,
        imported = true,
        datasetUsername = if (values["imported"] == "true") normalizedUsername(values["dataset_username"].orEmpty()) else "",
        sourceUrl = sourceLink(values["source_url"] ?: values["game_url"]),
    )
}

private fun csvRecords(reader: Reader): Sequence<List<String>> = sequence {
    val input = PushbackReader(reader.buffered())
    val first = input.read()
    if (first != -1 && first != '\uFEFF'.code) input.unread(first)
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var closedQuote = false
    while (true) {
        val code = input.read()
        if (code == -1) break
        val char = code.toChar()
        if (quoted) {
            if (char != '"') {
                field.append(char)
                continue
            }
            val following = input.read()
            if (following == '"'.code) {
                field.append('"')
                continue
            }
            if (following != -1) input.unread(following)
            quoted = false
            closedQuote = true
            continue
        }
        when (char) {
            '"' -> {
                require(field.isEmpty() && !closedQuote) { "Unexpected quote in CSV field." }
                quoted = true
            }
            ',', '\r', '\n' -> {
                row.add(field.toString())
                field.clear()
                closedQuote = false
                if (char == ',') continue
                if (char == '\r') {
                    val following = input.read()
                    if (following != -1 && following != '\n'.code) input.unread(following)
                }
                yield(row)
                row = mutableListOf()
            }
            else -> {
                require(!closedQuote) { "Unexpected character after quoted CSV field." }
                field.append(char)
            }
        }
    }
    require(!quoted) { "The CSV ends inside a quoted field." }
    if (field.isNotEmpty() || closedQuote || row.isNotEmpty()) yield(row + field.toString())
}
