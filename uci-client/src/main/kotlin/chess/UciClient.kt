package chess

import java.io.File
import java.nio.file.Path
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

private val SkillOption = Regex(
    """option name Skill Level type spin default -?\d+ min (-?\d+) max (-?\d+)""",
    RegexOption.IGNORE_CASE,
)

fun referenceMove(executable: String, moves: List<Move>, position: Position,
                           difficulty: Difficulty = Difficulty.STANDARD, timeoutMillis: Long = 20_000): Move {
    require(timeoutMillis > 0) { "UCI timeout must be positive." }
    val command = if (executable.endsWith(".jar", ignoreCase = true)) {
        val java = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
        listOf(Path.of(System.getProperty("java.home"), "bin", java).toString(), "-jar", executable)
    } else listOf(executable)
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val lines = ArrayBlockingQueue<String>(256)
    val reader = Thread {
        try {
            process.inputStream.bufferedReader().useLines { output ->
                output.forEach { line ->
                    val text = line.trim()
                    if (text == "uciok" || text == "readyok" || text.startsWith("bestmove") ||
                        text.startsWith("info string ") || SkillOption.matches(text)) lines.put(text)
                }
            }
            lines.put("")
        } catch (_: java.io.IOException) {
            lines.offer("")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }.apply { isDaemon = true; start() }

    val start = System.nanoTime()
    val timeout = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    var skill: Int? = null
    var diagnostic: String? = null
    fun await(prefix: String): String {
        while (true) {
            val remaining = timeout - (System.nanoTime() - start)
            val line = if (remaining > 0) lines.poll(remaining, TimeUnit.NANOSECONDS) else null
            check(line != null) { "UCI engine timed out waiting for $prefix." }
            check(line.isNotEmpty()) { diagnostic ?: "UCI engine stopped before sending $prefix." }
            if (line.startsWith("info string ")) diagnostic = line.removePrefix("info string ")
            val bounds = SkillOption.matchEntire(line)?.groupValues
            val min = bounds?.get(1)?.toIntOrNull()
            val max = bounds?.get(2)?.toIntOrNull()
            if (min != null && max != null && min <= max) skill = difficulty.uciSkill.coerceIn(min, max)
            if (line == prefix || line.startsWith("$prefix ") || line.startsWith("$prefix\t")) return line
        }
    }
    try {
        val output = process.outputStream.bufferedWriter()
        fun send(commandText: String) {
            output.write(commandText)
            output.newLine()
            output.flush()
        }
        send("uci")
        await("uciok")
        skill?.let { send("setoption name Skill Level value $it") }
        send("isready")
        await("readyok")
        send("position startpos" + if (moves.isEmpty()) "" else " moves " + moves.joinToString(" "))
        send("go movetime ${difficulty.moveTimeMs}")
        val response = await("bestmove").split(Regex("\\s+")).getOrNull(1)
        return position.legalMoves().firstOrNull { it.toString() == response }
            ?: error("UCI engine returned an illegal move: ${response ?: "(missing)"}.")
    } finally {
        process.destroyForcibly()
        reader.interrupt()
    }
}

fun detectStockfish(
    searchPath: String = System.getenv("PATH").orEmpty(),
    home: File = File(System.getProperty("user.home")),
    architecture: String = System.getProperty("os.arch"),
    operatingSystem: String = System.getProperty("os.name"),
): String? {
    val executableName = if (operatingSystem.startsWith("Windows", ignoreCase = true)) "stockfish.exe" else "stockfish"
    val pathDirectories = searchPath.split(File.pathSeparator).filter(String::isNotBlank).map(::File)
    val commonDirectories = listOf(File(home, ".local/bin"), File("/usr/local/bin"), File("/usr/games"), File("/usr/bin"))
    (pathDirectories + commonDirectories).asSequence()
        .map { File(it, executableName) }
        .firstOrNull { it.isFile && it.canExecute() }
        ?.let { return it.absolutePath }

    if (operatingSystem != "Linux") return null
    val releaseName = when (architecture.lowercase()) {
        "amd64", "x86_64" -> "stockfish-linux-x86-64-universal"
        "aarch64", "arm64" -> "stockfish-linux-arm64-universal"
        "riscv64" -> "stockfish-linux-riscv64-universal"
        else -> null
    }
    val installs = File(home, ".local/opt").listFiles().orEmpty()
        .filter { it.isDirectory && (it.name == "stockfish" ||
            it.name.startsWith("stockfish-") && it.name.substringAfter("stockfish-").toIntOrNull() != null) }
        .sortedByDescending { it.name.substringAfter("stockfish-").toIntOrNull() ?: Int.MAX_VALUE }
    return installs.asSequence()
        .flatMap { it.walkTopDown().maxDepth(3) }
        .firstOrNull { it.isFile && it.canExecute() && (it.name == releaseName || it.name == executableName) }
        ?.absolutePath
}
