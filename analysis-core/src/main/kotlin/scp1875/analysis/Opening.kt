package scp1875.analysis

import kotlinx.serialization.Serializable

@Serializable
data class OpeningMatch(val eco: String, val name: String, val pliesMatched: Int, val firstUnbookedPly: Int?)

private val number = Regex("\\b[0-9]+\\.(?:\\.\\.)?\\s*")
private val openingBook by lazy {
    ('a'..'e').flatMap { volume ->
        checkNotNull(OpeningMatch::class.java.getResourceAsStream("/scp1875/openings/$volume.tsv"))
            .bufferedReader().useLines { lines ->
                lines.drop(1).map { row ->
                    val (eco, name, pgn) = row.split('\t', limit = 3)
                    number.replace(pgn, "").trim() to (eco to name)
                }.toList()
            }
    }.toMap()
}

fun findOpening(mainLine: List<AnalysedMove>): OpeningMatch? {
    var prefix = ""
    var match: OpeningMatch? = null
    for ((i, move) in mainLine.take(60).withIndex()) {
        prefix = if (prefix.isEmpty()) move.san else "$prefix ${move.san}"
        val name = openingBook[prefix] ?: continue
        match = OpeningMatch(name.first, name.second, i + 1, (i + 2).takeIf { it <= mainLine.size })
    }
    return match
}
