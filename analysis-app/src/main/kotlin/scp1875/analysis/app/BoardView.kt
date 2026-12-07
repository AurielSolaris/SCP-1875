package scp1875.analysis.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import chess.Position
import chess.square
import scp1875.analysis.GameAnalysisResult
import scp1875.analysis.evaluationGraph
import scp1875.analysis.pawnValueForGraph

private val pieces = FontFamily(Font("NotoSansSymbols2-Regular.ttf"))
private val glyphs = "♔♕♖♗♘♙♚♛♜♝♞♟"

@Composable
internal fun BoardView(position: Position, lastMove: String?, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.aspectRatio(1f)) {
        val tile = maxWidth / 8
        val size = with(LocalDensity.current) { (tile * 0.70f).toSp() }
        val highlighted = lastMove?.take(4)?.chunked(2).orEmpty()
        Column {
            for (rank in 0..7) Row {
                for (file in 0..7) {
                    val index = rank * 8 + file
                    val square = square(index)
                    val piece = position.board[index]
                    val pale = (rank + file) % 2 == 0
                    val cell = when {
                        square in highlighted -> Color(0xFFC0C965)
                        pale -> Color(0xFFD7DEC2)
                        else -> Color(0xFF769581)
                    }
                    Box(Modifier.size(tile).background(cell).semantics {
                        contentDescription = if (piece == '.') "$square empty" else "$square ${if (piece.isUpperCase()) "white" else "black"} " +
                            when (piece.lowercaseChar()) {
                                'k' -> "king"; 'q' -> "queen"; 'r' -> "rook"; 'b' -> "bishop"; 'n' -> "knight"; else -> "pawn"
                            }
                    }, contentAlignment = Alignment.Center) {
                        val symbol = "KQRBNPkqrbnp".indexOf(piece)
                        if (symbol >= 0) Text(glyphs[symbol].toString(), fontFamily = pieces, fontSize = size,
                            color = Color(0xFF18241D))
                        if (file == 0) Text((8 - rank).toString(), Modifier.align(Alignment.TopStart).padding(start = 3.dp),
                            color = Color(0xFF304537))
                        if (rank == 7) Text(('a' + file).toString(), Modifier.align(Alignment.BottomEnd).padding(end = 3.dp),
                            color = Color(0xFF304537))
                    }
                }
            }
        }
    }
}

@Composable
internal fun EvaluationGraph(review: GameAnalysisResult, selected: Int, modifier: Modifier = Modifier) {
    Canvas(modifier.semantics { contentDescription = "White evaluation graph. Selected ply $selected." }) {
        drawLine(Color(0xFF65796C), Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
        val scale = size.width / review.mainLine.size.coerceAtLeast(1)
        drawLine(Color(0xFF87948C), Offset(selected * scale, 0f), Offset(selected * scale, size.height))
        var last: Offset? = null
        for (point in review.evaluationGraph()) {
            val score = point.pawnValueForGraph()
            if (score == null) {
                last = null
                continue
            }
            val next = Offset(point.ply * scale, (size.height / 2 - size.height * score / 14).toFloat())
            val prior = last
            if (prior != null) drawLine(Color(0xFFA9E3AC), prior, next, 2.dp.toPx())
            drawCircle(Color(0xFFA9E3AC), 2.dp.toPx(), next)
            last = next
        }
    }
}
