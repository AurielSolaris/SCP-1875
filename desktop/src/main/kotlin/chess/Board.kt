package chess

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val LightSquare = Color(0xFFD4DDC1)
private val DarkSquare = Color(0xFF72917A)
private val AccentSquare = Color(0xFFB7C66C)
private val SelectedSquare = Color(0xFFF1D983)

private const val PIECES = "KQRBNPkqrbnp"
private const val SYMBOLS = "♚♛♜♝♞♟♚♛♜♝♞♟"
private val PieceFont = FontFamily(Font("fonts/NotoSansSymbols2-Regular.ttf"))

@Composable
internal fun Board(position: Position, whiteSide: Boolean, selected: Int?, targets: Map<Int, MoveHint>,
                  last: Move?, modifier: Modifier, onClick: ((Int) -> Unit)? = null) {
    BoxWithConstraints(modifier.border(1.dp, Muted.copy(alpha = .35f))) {
        val tile = maxWidth / 8
        val font = (tile.value * .71).sp
        Column {
            for (row in 0..7) {
                Row {
                    for (file in 0..7) {
                        val visual = row * 8 + file
                        val index = if (whiteSide) visual else 63 - visual
                        val piece = position.board[index]
                        val color = when {
                            index == selected -> SelectedSquare
                            index == last?.from || index == last?.to -> AccentSquare
                            (row + file) % 2 == 0 -> LightSquare
                            else -> DarkSquare
                        }
                        val hint = targets[index]
                        val tileModifier = Modifier.size(tile).background(color)
                        Box(if (onClick == null) tileModifier else tileModifier
                            .semantics { contentDescription = squareDescription(index, piece, index == selected, hint) }
                            .clickable { onClick(index) }) {
                            if (file == 0) Text(square(index).last().toString(),
                                Modifier.align(Alignment.TopStart).padding(3.dp).clearAndSetSemantics {}, color = Background, fontSize = 10.sp)
                            if (row == 7) Text(square(index).first().toString(),
                                Modifier.align(Alignment.BottomEnd).padding(3.dp).clearAndSetSemantics {}, color = Background, fontSize = 10.sp)
                            if (piece != '.') {
                                val glyph = SYMBOLS[PIECES.indexOf(piece)].toString()
                                if (piece.isUpperCase()) {
                                    for ((dx, dy) in listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) {
                                        Text(glyph, Modifier.align(Alignment.Center).offset(dx.dp, dy.dp).clearAndSetSemantics {},
                                            color = Background, fontSize = font, fontFamily = PieceFont)
                                    }
                                }
                                Text(glyph, Modifier.align(Alignment.Center).clearAndSetSemantics {},
                                    color = if (piece.isUpperCase()) Color(0xFFFFF8E8) else Background,
                                    fontSize = font, fontFamily = PieceFont)
                            }
                            if (hint == MoveHint.CASTLE) {
                                Text(if (index % 8 == 6) "O-O" else "O-O-O",
                                    Modifier.align(Alignment.Center).clearAndSetSemantics {},
                                    color = Background, fontWeight = FontWeight.Bold, fontSize = (tile.value * .21f).sp)
                            } else if (hint != null) {
                                Canvas(Modifier.matchParentSize()) {
                                    val side = size.minDimension
                                    val contrast = Background.copy(alpha = .64f)
                                    if (hint == MoveHint.CAPTURE) {
                                        drawCircle(contrast, side * .42f, style = Stroke(width = side * .07f))
                                        drawCircle(Ink.copy(alpha = .85f), side * .42f, style = Stroke(width = side * .026f))
                                    } else {
                                        drawCircle(contrast, side * .112f)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


private fun squareDescription(index: Int, piece: Char, selected: Boolean, hint: MoveHint?): String = buildString {
    append(square(index))
    if (piece != '.') {
        val name = when (piece.lowercaseChar()) {
            'k' -> "king"
            'q' -> "queen"
            'r' -> "rook"
            'b' -> "bishop"
            'n' -> "knight"
            else -> "pawn"
        }
        append(if (piece.isUpperCase()) ", white " else ", black ").append(name)
    }
    if (selected) append(", selected")
    when (hint) {
        MoveHint.CAPTURE -> append(", legal capture")
        MoveHint.MOVE -> append(", legal move")
        MoveHint.CASTLE -> append(if (index % 8 == 6) ", castle kingside" else ", castle queenside")
        null -> Unit
    }
}
