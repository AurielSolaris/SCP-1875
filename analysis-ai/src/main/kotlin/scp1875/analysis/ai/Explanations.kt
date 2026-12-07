package scp1875.analysis.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
import scp1875.analysis.ReviewedPly
import scp1875.analysis.display

fun ReviewedPly.explanationFacts(): List<String> = buildList {
    add(assessment.explanation)
    for (line in analysis.variations.take(3)) {
        add("Candidate ${line.moves.joinToString(" ") { it.san }} · ${line.evaluation.score.display()} from White's perspective (${line.evaluation.bound.name.lowercase()}).")
    }
    for (fact in positionFacts) add("Played move · ${fact.description}")
    for (fact in alternatives) add("Engine alternative · ${fact.description}")
}.distinct().take(24)

/** The model chooses and orders fact IDs. Only those precomputed sentences can reach the UI. */
fun streamExplanation(facts: List<String>, generator: (String, String) -> Flow<String>): Flow<String> = channelFlow {
    require(facts.isNotEmpty() && facts.size <= 24)
    val system = "Select the most helpful supplied chess facts. Return one numeric fact ID per line, at most five. " +
        "Use only the supplied numbers. Output no explanations or other text."
    val input = facts.mapIndexed { index, fact -> "${index + 1} $fact" }.joinToString("\n")
    var pending = ""
    val selected = mutableSetOf<Int>()
    suspend fun accept(line: String) {
        val index = line.trim().takeIf { it.matches(Regex("[1-9][0-9]?")) }?.toInt()?.minus(1)
        if (index != null && index in facts.indices && selected.size < 5 && selected.add(index)) send(facts[index])
    }
    try {
        withTimeoutOrNull(90_000) {
            // Buffer at most one small line. Reject unstructured prose and repeat IDs.
            generator(system, input).collect { chunk ->
                pending += chunk
                require(pending.length <= 4096)
                while ('\n' in pending) {
                    accept(pending.substringBefore('\n'))
                    pending = pending.substringAfter('\n')
                }
            }
            accept(pending)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Provider errors and invalid replies leave the deterministic report available.
    }
    if (selected.isEmpty()) facts.take(5).forEach { send(it) }
}
