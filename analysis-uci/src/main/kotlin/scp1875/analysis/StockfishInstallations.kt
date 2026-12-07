package scp1875.analysis

import chess.detectStockfish
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

const val STOCKFISH_RELEASES = "https://github.com/official-stockfish/Stockfish/releases"
private const val releasesApi = "https://api.github.com/repos/official-stockfish/Stockfish/releases/latest"
private const val maxArchive = 256L * 1024 * 1024
private val releaseTag = Regex("sf_[0-9]+(?:[.][0-9]+)*")
private val digestPattern = Regex("[0-9a-f]{64}")

data class ManagedStockfish(val version: String, val executable: Path)
data class StockfishRelease(val version: String, val asset: String, val url: URI, val sha256: String, val size: Long)

fun stockfishAsset(os: String = System.getProperty("os.name"), arch: String = System.getProperty("os.arch")): String? {
    val cpu = when (arch.lowercase(Locale.ROOT)) {
        "amd64", "x86_64" -> "x86-64"
        "aarch64", "arm64" -> "arm64"
        "riscv64" -> "riscv64"
        else -> return null
    }
    return when {
        os.startsWith("mac", true) && cpu != "riscv64" -> "stockfish-macos-universal.tar.gz"
        os.startsWith("win", true) && cpu != "riscv64" -> "stockfish-windows-$cpu-universal.zip"
        os.startsWith("linux", true) -> "stockfish-linux-$cpu-universal.tar.gz"
        else -> null
    }
}

class StockfishInstallations(
    directory: Path = Path.of(System.getProperty("user.home"), ".scp-1875-analysis", "engines"),
) {
    private val root = directory.toAbsolutePath().normalize()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12))
        .followRedirects(HttpClient.Redirect.NORMAL).build()
    private val asset = stockfishAsset()
    private val executableName = if (asset?.endsWith(".zip") == true) "stockfish.exe" else "stockfish"

    fun discover(configured: Path? = null): Path? {
        if (configured != null) return configured.toAbsolutePath().takeIf { Files.isRegularFile(it) && Files.isExecutable(it) }
        detectStockfish()?.let { return Path.of(it) }
        val home = Path.of(System.getProperty("user.home"))
        val locations = listOf(Path.of("/opt/homebrew/bin/stockfish"), Path.of("/opt/local/bin/stockfish"),
            home.resolve(".local/bin/$executableName"), home.resolve("scoop/shims/$executableName"),
            home.resolve("AppData/Local/Microsoft/WinGet/Links/$executableName")) +
            listOfNotNull(System.getenv("ProgramFiles"), System.getenv("LOCALAPPDATA"))
                .map { Path.of(it, "Stockfish", executableName) }
        return locations.firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) } ?: installed().firstOrNull()?.executable
    }

    fun installed(): List<ManagedStockfish> {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return emptyList()
        return Files.list(root).use { directories ->
            directories.filter { releaseTag.matches(it.fileName.toString()) }.map(::verified)
                .filter { it != null }.toList().filterNotNull()
        }.sortedWith(compareByDescending<ManagedStockfish> { it.version.substringAfter('_').substringBefore('.').toIntOrNull() ?: 0 }
            .thenByDescending { it.version })
    }

    suspend fun latest(): StockfishRelease = runInterruptible(Dispatchers.IO) {
        val wanted = requireNotNull(asset) { "This OS and CPU have no supported official Stockfish package." }
        val result = get(URI.create(releasesApi), Duration.ofSeconds(20)).use { stream ->
            Json.parseToJsonElement(stream.readNBytes(2_000_001).also {
                require(it.size <= 2_000_000) { "Release metadata is too large." }
            }.toString(Charsets.UTF_8)).jsonObject
        }
        val tag = result.getValue("tag_name").jsonPrimitive.content
        require(releaseTag.matches(tag)) { "Unexpected official Stockfish version." }
        val download = result.getValue("assets").jsonArray.firstOrNull { it.jsonObject["name"]?.jsonPrimitive?.content == wanted }
            ?.jsonObject ?: error("The official release does not publish $wanted.")
        val hash = download["digest"]?.jsonPrimitive?.content.orEmpty().removePrefix("sha256:")
        require(digestPattern.matches(hash)) { "The official release does not publish a SHA-256 digest for $wanted." }
        val size = download.getValue("size").jsonPrimitive.content.toLong()
        val url = URI.create(download.getValue("browser_download_url").jsonPrimitive.content)
        StockfishRelease(tag, wanted, url, hash, size).also(::validateRelease)
    }

    /** Installs only from an official release fetched and verified by this manager. */
    suspend fun installLatest(): ManagedStockfish {
        val release = latest()
        return runInterruptible(Dispatchers.IO) { install(release) }
    }

    private fun install(release: StockfishRelease): ManagedStockfish {
        validateRelease(release)
        Files.createDirectories(root)
        val destination = root.resolve(release.version)
        if (Files.exists(destination, NOFOLLOW_LINKS)) {
            return verified(destination) ?: error("An unverified installation already occupies $destination.")
        }
        val temporary = Files.createTempDirectory(root, ".download-")
        val archive = temporary.resolve("archive")
        val candidate = temporary.resolve(executableName)
        try {
            get(release.url, Duration.ofMinutes(5)).use { incoming ->
                Files.newOutputStream(archive).use { output ->
                    require(copyBounded(incoming, output, release.size) == release.size) { "Incomplete Stockfish download." }
                }
            }
            require(sha256(archive) == release.sha256) { "Official archive SHA-256 verification failed." }
            val stem = release.asset.removeSuffix(".tar.gz").removeSuffix(".zip")
            val names = setOf(stem, "$stem.exe", executableName)
            fun extract(target: Path, names: Set<String>) {
                Files.newInputStream(archive).use { input ->
                    Files.newOutputStream(target).use { output ->
                        if (release.asset.endsWith(".zip")) unpackZip(input, output, names)
                        else unpackTar(input, output, names)
                    }
                }
            }
            extract(candidate, names)
            require(Files.size(candidate) > 0)
            val license = temporary.resolve("Copying.txt")
            extract(license, setOf("Copying.txt", "COPYING", "COPYING.txt", "LICENSE", "LICENSE.txt"))
            require(Files.size(license) in 1..100_000 && "GNU GENERAL PUBLIC LICENSE" in Files.readString(license)) {
                "The official archive is missing the expected Stockfish license."
            }
            Files.delete(archive)
            require(candidate.toFile().setExecutable(true, true) || Files.isExecutable(candidate))
            Files.writeString(temporary.resolve("verified.sha256"), sha256(candidate))
            Files.writeString(temporary.resolve("SOURCE.txt"), "$STOCKFISH_RELEASES/tag/${release.version}\n" +
                "https://github.com/official-stockfish/Stockfish/tree/${release.version}\n${release.sha256}  ${release.asset}\n")
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE)
            return ManagedStockfish(release.version, destination.resolve(executableName))
        } finally {
            if (Files.isDirectory(temporary, NOFOLLOW_LINKS)) {
                Files.list(temporary).use { files -> files.forEach { Files.deleteIfExists(it) } }
                Files.deleteIfExists(temporary)
            }
        }
    }

    fun remove(version: String) {
        require(releaseTag.matches(version))
        val directory = root.resolve(version)
        require(verified(directory) != null) { "This is not a verified managed installation." }
        val allowed = setOf(executableName, "verified.sha256", "SOURCE.txt", "Copying.txt")
        Files.list(directory).use { files ->
            require(files.allMatch { it.fileName.toString() in allowed }) { "The installation contains other files." }
        }
        for (name in allowed) Files.deleteIfExists(directory.resolve(name))
        Files.delete(directory)
    }

    private fun verified(directory: Path): ManagedStockfish? = runCatching {
        val file = directory.resolve(executableName)
        val manifest = directory.resolve("verified.sha256")
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS) || !Files.isRegularFile(file, NOFOLLOW_LINKS) ||
            !Files.isExecutable(file) || !Files.isRegularFile(manifest, NOFOLLOW_LINKS) || Files.size(manifest) != 64L ||
            Files.readString(manifest) != sha256(file)) null else ManagedStockfish(directory.fileName.toString(), file)
    }.getOrNull()

    private fun validateRelease(release: StockfishRelease) {
        require(releaseTag.matches(release.version) && release.asset == asset &&
            release.size in 1..maxArchive && digestPattern.matches(release.sha256) &&
            release.url.toString() == "$STOCKFISH_RELEASES/download/${release.version}/${release.asset}") {
            "Invalid official Stockfish release metadata."
        }
    }

    private fun get(uri: URI, timeout: Duration): InputStream {
        val response = http.send(HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", "SCP-1875-A/1")
            .GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() != 200) {
            response.body().close()
            error("Stockfish download server returned HTTP ${response.statusCode()}.")
        }
        return response.body()
    }
}

internal fun unpackZip(source: InputStream, output: OutputStream, names: Set<String>) {
    ZipInputStream(source).use { zip ->
        var total = 0L
        repeat(2048) {
            val entry = zip.nextEntry ?: error("No Stockfish executable in the verified ZIP.")
            if (!entry.isDirectory && entry.name.substringAfterLast('/') in names) {
                copyBounded(zip, output, maxArchive - total)
                return
            }
            total += copyBounded(zip, OutputStream.nullOutputStream(), maxArchive - total)
        }
        error("Too many ZIP entries.")
    }
}

internal fun unpackTar(source: InputStream, output: OutputStream, names: Set<String>) {
    GZIPInputStream(source).use { tar ->
        var total = 0L
        repeat(2048) {
            val header = tar.readNBytes(512)
            require(header.size == 512 && header.any { it != 0.toByte() }) { "No Stockfish executable in the verified TAR." }
            val name = header.copyOfRange(0, 100).toString(Charsets.UTF_8).substringBefore('\u0000')
            val size = header.copyOfRange(124, 136).toString(Charsets.US_ASCII).trim('\u0000', ' ').toLongOrNull(8)
                ?: error("Invalid TAR entry size.")
            require(size in 0..(maxArchive - total)) { "Unpacked Stockfish archive exceeds the size limit." }
            if ((header[156] == 0.toByte() || header[156] == '0'.code.toByte()) && name.substringAfterLast('/') in names) {
                var left = size
                val buffer = ByteArray(128 * 1024)
                while (left > 0) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val count = tar.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (count < 0) throw EOFException("Truncated engine in TAR.")
                    output.write(buffer, 0, count)
                    left -= count
                }
                return
            }
            tar.skipNBytes((size + 511) / 512 * 512)
            total += size
        }
        error("Too many TAR entries.")
    }
}

private fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long): Long {
    val buffer = ByteArray(128 * 1024)
    var total = 0L
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val count = input.read(buffer)
        if (count < 0) return total
        total += count
        require(total <= maxBytes) { "Stockfish archive exceeds the expected size." }
        output.write(buffer, 0, count)
    }
}
