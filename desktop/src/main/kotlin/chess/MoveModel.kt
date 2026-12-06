package chess

import java.io.DataInput
import java.io.DataOutput
import kotlin.math.ln
import kotlin.math.roundToInt

internal fun interface MovePreference {
    fun bonus(position: Position, move: Move, key: String): Int
}

internal data class MoveStats(var available: Int = 0, var chosen: Int = 0)

internal class MoveModel : MovePreference {
    private val features = mutableMapOf<String, MoveStats>()
    private val positions = mutableMapOf<String, MutableMap<Move, Int>>()

    fun observe(position: Position, move: Move) {
        val counts = positions.getOrPut(position.key()) { mutableMapOf() }
        counts[move] = counts.getOrDefault(move, 0) + 1
        for (candidate in position.legalMoves()) {
            val stats = features.getOrPut(feature(position, candidate)) { MoveStats() }
            stats.available++
            if (candidate == move) stats.chosen++
        }
    }

    override fun bonus(position: Position, move: Move, key: String): Int {
        val stats = features[feature(position, move)]
        val general = if (stats == null) 0 else
            (18 * ln((stats.chosen + 1.0) * 20 / (stats.available + 20))).roundToInt()
        val exact = positions[key]?.get(move) ?: 0
        return general.coerceIn(-45, 45) + (24 * ln(1.0 + exact)).roundToInt().coerceAtMost(70)
    }

    private fun feature(position: Position, move: Move): String {
        val kind = position.board[move.from].lowercaseChar()
        val target = position.board[move.to].lowercaseChar()
        val row = move.to / 8
        val rank = if (position.white) 7 - row else row
        return "$kind:$target:$rank:${move.to % 8}:${move.promotion}"
    }

    fun write(output: DataOutput) {
        output.writeUTF("Chess Ception Model 1")
        output.writeInt(features.size)
        for ((name, stats) in features) {
            output.writeUTF(name)
            output.writeInt(stats.available)
            output.writeInt(stats.chosen)
        }
        output.writeInt(positions.size)
        for ((key, counts) in positions) {
            output.writeUTF(key)
            output.writeInt(counts.size)
            for ((move, count) in counts) {
                output.writeByte(move.from)
                output.writeByte(move.to)
                output.writeChar(move.promotion.code)
                output.writeInt(count)
            }
        }
    }

    companion object {
        fun read(input: DataInput): MoveModel {
            require(input.readUTF() == "Chess Ception Model 1") { "Unsupported engine model format." }
            val model = MoveModel()
            repeat(input.readInt()) {
                val name = input.readUTF()
                model.features[name] = MoveStats(input.readInt(), input.readInt())
            }
            repeat(input.readInt()) {
                val key = input.readUTF()
                val counts = mutableMapOf<Move, Int>()
                repeat(input.readInt()) {
                    val move = Move(input.readUnsignedByte(), input.readUnsignedByte(), input.readChar())
                    counts[move] = input.readInt()
                }
                model.positions[key] = counts
            }
            return model
        }
    }
}
