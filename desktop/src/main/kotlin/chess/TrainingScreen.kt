package chess

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class PreparedTraining(val games: TrainingGames) {
    private val processedImports = MutableStateFlow(0)
    val importedProgress = processedImports.asStateFlow()
    val model by lazy { Training(games) { processedImports.value = it } }
}

@Composable
internal fun TrainingPage(
    settings: TrainingSettings,
    games: List<Game>,
    datasets: List<String>,
    completed: Int,
    working: Boolean,
    message: String?,
    failed: Boolean,
    progress: PreparedTraining?,
    lastImportTraining: ImportedTrainingResult?,
    exporting: Boolean,
    exportMessage: String?,
    exportError: Boolean,
    onExport: (TrainingSettings) -> Unit,
    onBack: () -> Unit,
    onLibrary: () -> Unit,
    onApply: (TrainingSettings, Boolean) -> Unit,
) {
    var dataset by remember(settings) { mutableStateOf(settings.datasetUsername) }
    var player by remember(settings) { mutableStateOf(settings.humanSource) }
    var importedLimit by remember(settings) { mutableStateOf(settings.importedLimit?.toString().orEmpty()) }
    var humanLimit by remember(settings) { mutableStateOf(settings.humanLimit?.toString().orEmpty()) }
    var referenceLimit by remember(settings) { mutableStateOf(settings.referenceLimit?.toString().orEmpty()) }
    val valid = listOf(importedLimit, humanLimit, referenceLimit).all { it.isEmpty() || it.toIntOrNull() != null }
    val draft = TrainingSettings(dataset, player, importedLimit.toIntOrNull(),
        humanLimit.toIntOrNull(), referenceLimit.toIntOrNull())
    val available = remember(games, dataset, player) { trainingGames(games, draft) }
    val planned = available.limitedBy(draft)
    val players = remember(games, settings.humanSource) {
        (games.asSequence().filterNot(Game::imported).map(Game::humanSource) + sequenceOf(settings.humanSource))
            .distinctBy(::normalizedUsername).sorted().toList()
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onBack) { Text("← Back") }
            Spacer(Modifier.weight(1f))
            TextButton(onLibrary) { Text("Game library") }
        }
        Text("Custom engine", fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
        Text(if (completed >= MIN_GAMES) "Custom play unlocked"
            else "Play unlocks after $MIN_GAMES reference games · $completed completed", color = Muted)

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1.15f).background(Panel, Shape).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Training sources", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("Enter a game limit for each source. Blank uses all available games. Zero skips that source.",
                    color = Muted, fontSize = 13.sp)

                Text("Imported games", fontWeight = FontWeight.SemiBold)
                DatasetPicker("All imports", datasets, dataset, enabled = !working) { dataset = it }
                TrainingLimitField(importedLimit, { importedLimit = it }, available.imported.size, !working)

                Divider(color = Muted.copy(alpha = .2f))
                Text("My moves", fontWeight = FontWeight.SemiBold)
                if (players.size > 1) {
                    DatasetPicker(null, players, player, enabled = !working) { player = it }
                } else {
                    Text(player, color = Muted, fontSize = 13.sp)
                }
                TrainingLimitField(humanLimit, { humanLimit = it }, available.human.size, !working)

                Divider(color = Muted.copy(alpha = .2f))
                Text("Reference opponent moves", fontWeight = FontWeight.SemiBold)
                TrainingLimitField(referenceLimit, { referenceLimit = it }, available.reference.size, !working)
            }

            Column(Modifier.weight(.85f).background(Panel, Shape).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Games to use", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                TrainingSourceCount("Imported", planned.imported.size, available.imported.size)
                TrainingSourceCount("My moves", planned.human.size, available.human.size)
                TrainingSourceCount("Reference opponents", planned.reference.size, available.reference.size)
                Text("Limits use the most recently added games. Your moves and the reference opponent’s moves can come from the same game.",
                    color = Muted, fontSize = 13.sp)
                Button({ onApply(draft, true) }, enabled = valid && !working,
                    modifier = Modifier.fillMaxWidth()) { Text("Train now") }
                OutlinedButton({ onApply(draft, false) }, enabled = valid && !working && draft != settings,
                    modifier = Modifier.fillMaxWidth()) { Text("Save settings") }
                OutlinedButton({ onExport(draft) }, enabled = valid && !working && !exporting,
                    modifier = Modifier.fillMaxWidth()) { Text(if (exporting) "Exporting engine…" else "Export engine") }
                exportMessage?.let { Text(it, color = if (exportError) MaterialTheme.colors.error else Mint, fontSize = 13.sp) }
                ImportedTrainingProgress(progress, lastImportTraining)
                if (progress == null && lastImportTraining == null && planned.imported.isNotEmpty() && !working) {
                    Text("Imported training ready · ${planned.imported.size} games", color = Muted, fontSize = 13.sp)
                }
                if (working && progress?.games?.imported.isNullOrEmpty()) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                message?.let { Text(it, color = if (failed) MaterialTheme.colors.error else Mint, fontSize = 13.sp) }
            }
        }
    }
}

@Composable
internal fun ImportedTrainingProgress(training: PreparedTraining?, lastRun: ImportedTrainingResult?) {
    val total = training?.games?.imported?.size ?: lastRun?.gamesProcessed ?: 0
    if (total == 0) return
    val processed = if (training != null) {
        key(training) { training.importedProgress.collectAsState().value }
    } else total
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (training == null) "Last imported training" else "Imported training progress",
                fontSize = 13.sp, color = Muted)
            Text("$processed / $total games", fontSize = 13.sp)
        }
        LinearProgressIndicator(progress = processed.toFloat() / total, modifier = Modifier.fillMaxWidth())
        if (training == null && lastRun != null) {
            val dataset = lastRun.datasetUsername.ifEmpty { "All imports" }
            Text("$dataset · ${lastRun.movesLearned} moves learned", color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun TrainingLimitField(value: String, onChange: (String) -> Unit, available: Int, enabled: Boolean) {
    OutlinedTextField(value, { next -> if (next.length <= 10 && next.all { it in '0'..'9' }) onChange(next) },
        label = { Text("Game limit") }, placeholder = { Text("All $available games") },
        singleLine = true, enabled = enabled, isError = value.isNotEmpty() && value.toIntOrNull() == null,
        modifier = Modifier.fillMaxWidth())
}

@Composable
private fun TrainingSourceCount(label: String, selected: Int, available: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Muted, fontSize = 13.sp)
        Text("$selected of $available", fontSize = 13.sp)
    }
}

@Composable
internal fun DatasetPicker(allLabel: String?, datasets: List<String>, selected: String,
                          enabled: Boolean = true, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ expanded = true }, enabled = enabled) { Text(selected.ifEmpty { allLabel.orEmpty() }) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (dataset in if (allLabel == null) datasets else listOf("") + datasets) {
                DropdownMenuItem(onClick = { onSelect(dataset); expanded = false }) {
                    Text(dataset.ifEmpty { allLabel.orEmpty() })
                }
            }
        }
    }
}
