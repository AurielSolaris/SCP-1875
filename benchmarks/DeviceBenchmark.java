import chess.ChessEngine;
import chess.FenKt;
import chess.Move;
import chess.MovePreference;
import chess.Position;
import chess.StandardRules;
import chess.Store;
import chess.Training;
import chess.TrainingPlanKt;
import kotlin.Unit;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;

public class DeviceBenchmark {
    private static final int DEPTH = 4;
    private static final int PLIES_LIMIT = 100;
    private static final int STOCKFISH_MOVE_MS = 150;

    record Measurement(Move move, long nodes, int depth, double millis) {}
    record Player(String name, BiFunction<Position, Integer, Measurement> play) {}
    record Sample(String name, Position position) {}

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected STOCKFISH and a disposable SQLite snapshot");
        Locale.setDefault(Locale.ROOT);
        long start = System.nanoTime();
        Store store = new Store(Path.of(args[1]));
        var settings = store.trainingSettings();
        if (settings == null) throw new IllegalStateException("Save custom training settings before benchmarking");
        var games = store.games();
        var plan = TrainingPlanKt.trainingGames(games, settings).limitedBy(settings);
        System.out.printf("Dataset selection: %d database games, %.2f ms read and select%n", games.size(), elapsed(start));
        start = System.nanoTime();
        var training = new Training(plan, gamesProcessed -> Unit.INSTANCE);
        System.out.printf("Model build: %.2f ms, imported %d games/%d moves, human %d/%d, reference %d/%d%n",
            elapsed(start), plan.getImported().size(), training.getImportedSamples(), plan.getHuman().size(),
            training.getHumanSamples(), plan.getReference().size(), training.getReferenceSamples());

        var positions = List.of(new Sample("Start", new Position()),
            new Sample("Kiwipete", FenKt.parseFen(
                "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1").getPosition()),
            new Sample("Endgame", FenKt.parseFen(
                "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1").getPosition()));
        var reference = new Player("Reference", (position, ply) -> localSearch(position, null));
        var custom = new Player("Custom", (position, ply) -> localSearch(position, training));

        try (Stockfish stockfish = new Stockfish(args[0])) {
            for (Sample sample : positions) {
                measure(sample, reference, () -> {});
                measure(sample, custom, () -> {});
                measure(sample, new Player("Stockfish", (position, ply) -> stockfish.search(position, ply, "depth " + DEPTH)),
                    stockfish::newGame);
            }
            var external = new Player("Stockfish", (position, ply) -> stockfish.search(position, ply, "movetime " + STOCKFISH_MOVE_MS));
            for (var pairing : List.of(List.of(reference, custom), List.of(reference, external), List.of(custom, external))) {
                for (int color = 0; color < 2; color++) {
                    stockfish.newGame();
                    playGame(pairing.get(color), pairing.get(1 - color));
                }
            }
            resourceUse("Stockfish process", stockfish.process.toHandle());
        }
        resourceUse("Kotlin benchmark JVM (all chess stages)", ProcessHandle.current());
    }

    private static void resourceUse(String label, ProcessHandle process) throws IOException {
        var rss = Files.readAllLines(Path.of("/proc", Long.toString(process.pid()), "status")).stream()
            .filter(line -> line.startsWith("VmHWM:")).findFirst().orElse("peak RSS unavailable");
        String cpu = process.info().totalCpuDuration().map(duration -> String.format("%.3fs", duration.toMillis() / 1000.0))
            .orElse("unavailable");
        System.out.printf("%s: CPU=%s, peak %s%n", label, cpu, rss.replace("VmHWM:", "").strip());
    }

    private static void measure(Sample sample, Player player, Runnable reset) {
        var measured = new ArrayList<Measurement>();
        for (int run = 0; run < 10; run++) {
            reset.run();
            Measurement observation = player.play().apply(sample.position(), 0);
            if (run >= 3) measured.add(observation);
        }
        measured.sort(Comparator.comparingDouble(Measurement::millis));
        Measurement median = measured.get(measured.size() / 2);
        System.out.printf("Search %-9s %-9s depth=%d move=%s median=%.3fms range=%.3f–%.3fms nodes=%d nodes/s=%.0f%n",
            player.name(), sample.name(), median.depth(), median.move(), median.millis(), measured.getFirst().millis(),
            measured.getLast().millis(), median.nodes(), median.nodes() * 1000 / median.millis());
    }

    private static Measurement localSearch(Position position, MovePreference model) {
        long[] nodes = {0};
        long start = System.nanoTime();
        Move move = ChessEngine.INSTANCE.choose(position, DEPTH, model, StandardRules.INSTANCE,
            () -> { nodes[0]++; return false; });
        return new Measurement(move, nodes[0], DEPTH, elapsed(start));
    }

    private static void playGame(Player white, Player black) {
        Position board = new Position();
        var history = new ArrayList<Position>();
        history.add(board);
        for (String openingMove : List.of("e2e4", "e7e5", "g1f3", "b8c6")) {
            board = board.play(legal(board, openingMove));
            history.add(board);
        }
        var times = new double[2];
        var calls = new int[2];
        var depths = new int[2];
        long start = System.nanoTime();
        String result = board.result(history);
        int ply = history.size() - 1;
        for (; ply < PLIES_LIMIT && result == null; ply++) {
            int side = board.getWhite() ? 0 : 1;
            Measurement observation = (side == 0 ? white : black).play().apply(board, ply);
            times[side] += observation.millis();
            calls[side]++;
            depths[side] += observation.depth();
            board = board.play(observation.move());
            history.add(board);
            result = board.result(history);
        }
        System.out.printf("Game %s (W) vs %s (B): %s, %d plies, %.3fs wall, W %.2f ms/move (depth %.1f), B %.2f ms/move (depth %.1f)%n",
            white.name(), black.name(), result == null ? "Unfinished (ply cap)" : result, ply, elapsed(start) / 1000,
            times[0] / calls[0], (double) depths[0] / calls[0], times[1] / calls[1], (double) depths[1] / calls[1]);
    }

    private static Move legal(Position position, String notation) {
        return position.legalMoves().stream().filter(move -> move.toString().equals(notation)).findFirst()
            .orElseThrow(() -> new IllegalStateException("Illegal move from engine: " + notation));
    }

    private static double elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000.0;
    }

    static final class Stockfish implements AutoCloseable {
        private final Process process;
        private final BufferedReader input;
        private final BufferedWriter output;

        Stockfish(String executable) throws IOException {
            long start = System.nanoTime();
            process = new ProcessBuilder(executable).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            input = process.inputReader();
            output = process.outputWriter();
            send("uci");
            var line = receive();
            while (!line.equals("uciok")) {
                if (line.startsWith("id name ")) System.out.println(line.substring(8));
                line = receive();
            }
            send("setoption name Threads value 1");
            send("setoption name Hash value 32");
            ready();
            System.out.printf("Stockfish startup through readyok: %.2f ms%n", elapsed(start));
        }

        void newGame() {
            send("ucinewgame");
            ready();
        }

        Measurement search(Position position, int ply, String limit) {
            long start = System.nanoTime();
            send("position fen " + FenKt.fen(position, ply));
            send("go " + limit);
            int depth = 0;
            long nodes = 0;
            for (String line = receive(); ; line = receive()) {
                if (line.startsWith("bestmove ")) {
                    double millis = elapsed(start);
                    return new Measurement(legal(position, line.split(" ")[1]), nodes, depth, millis);
                }
                if (line.startsWith("info depth ")) {
                    var parts = line.split(" ");
                    depth = Integer.parseInt(parts[2]);
                    for (int i = 3; i + 1 < parts.length; i++) {
                        if (parts[i].equals("nodes")) nodes = Long.parseLong(parts[i + 1]);
                    }
                }
            }
        }

        private void ready() {
            send("isready");
            while (!receive().equals("readyok")) {}
        }

        private String receive() {
            try {
                String line = input.readLine();
                if (line != null) return line;
                throw new IllegalStateException("Stockfish stopped unexpectedly");
            } catch (IOException failure) {
                throw new IllegalStateException("Could not read Stockfish output", failure);
            }
        }

        private void send(String command) {
            try {
                output.write(command);
                output.newLine();
                output.flush();
            } catch (IOException failure) {
                throw new IllegalStateException("Could not send Stockfish command", failure);
            }
        }

        @Override public void close() {
            try {
                if (process.isAlive()) send("quit");
            } finally {
                process.destroy();
            }
        }
    }
}
