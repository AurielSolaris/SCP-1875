package chess

import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path

const val ENGINE_MODEL_RESOURCE = "chess-ception-model.bin"
const val ENGINE_NAME_RESOURCE = "chess-ception-engine-name.txt"

internal object WriteDefaultModel {
    @JvmStatic
    fun main(args: Array<String>) {
        val path = Path.of(args.single())
        Files.createDirectories(path.parent)
        DataOutputStream(Files.newOutputStream(path).buffered()).use(MoveModel()::write)
    }
}
