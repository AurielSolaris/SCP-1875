package chess

import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import scp1875.analysis.AnalysisProfile
import scp1875.analysis.PositionAnalysisRequest
import scp1875.analysis.PositionAnalysisResult
import scp1875.analysis.PositionHistory
import scp1875.analysis.StockfishInstallations
import scp1875.analysis.UciAnalysisBackend
import scp1875.analysis.display

@Composable
internal fun BoardAnalysis(fen: String, moves: List<Move>) {
    var snapshot by remember { mutableStateOf<PositionAnalysisRequest?>(null) }
    TextButton({
        snapshot = PositionAnalysisRequest(fen, history = PositionHistory(Position().fen(0), moves.map(Move::toString)))
    }) { Text("Analyse") }
    snapshot?.let { AnalysisDialog(it) { snapshot = null } }
}

@Composable
private fun AnalysisDialog(request: PositionAnalysisRequest, close: () -> Unit) {
    var result by remember(request) { mutableStateOf<PositionAnalysisResult?>(null) }
    var error by remember(request) { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        try {
            val profile = AnalysisProfile.Quick
            result = withContext(Dispatchers.IO) {
                val executable = StockfishInstallations().discover()
                    ?: error("Install Stockfish or select an engine in the standalone SCP-1875-A app.")
                UciAnalysisBackend(executable).use {
                    it.analysePosition(request.copy(limit = profile.limit, multiPv = profile.multiPv))
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Analysis failed."
        }
    }
    DialogWindow(onCloseRequest = close, title = "SCP-1875-A · Position analysis") {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Position analysis", style = MaterialTheme.typography.h5)
                val review = result
                when {
                    error != null -> Text(error.orEmpty(), color = MaterialTheme.colors.error)
                    review == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        Text("${review.engine.name} · White score perspective")
                        review.terminal?.let { Text(it.name.lowercase().replace('_', ' ')) }
                        for (line in review.variations) {
                            Text("${line.evaluation.score.display()} · ${line.moves.take(10).joinToString(" ") { it.san }}")
                        }
                    }
                }
                TextButton(close) { Text("Close") }
            }
        }
    }
}
