import chess.*;
import java.util.*;
public class SearchBenchmark {
    static Position position(String board, boolean white, String rights) {
        return new Position(board, white, rights, -1, 0);
    }
    public static void main(String[] args) {
        Map<String, Position> suite = new LinkedHashMap<>();
        suite.put("start", new Position());
        suite.put("kiwipete", position("r...k..r" + "p.ppqpb." + "bn..pnp." + "...PN..." +
            ".p..P..." + "..N..Q.p" + "PPPBBPPP" + "R...K..R", true, "KQkq"));
        suite.put("endgame", position("........" + "..p....." + "...p...." + "KP.....r" +
            ".R..p..k" + "........" + "....P.P." + "........", true, ""));
        for (var entry : suite.entrySet()) {
            long[] elapsed = new long[7];
            int nodes = 0;
            Move move = null;
            for (int run = -3; run < elapsed.length; run++) {
                int[] counter = {0};
                long start = System.nanoTime();
                move = ChessEngine.INSTANCE.choose(entry.getValue(), 4, null, StandardRules.INSTANCE,
                    () -> { counter[0]++; return false; });
                if (run >= 0) elapsed[run] = System.nanoTime() - start;
                nodes = counter[0];
            }
            Arrays.sort(elapsed);
            System.out.printf(Locale.ROOT, "%s: %s, %,d nodes, %.2f ms median%n",
                entry.getKey(), move, nodes, elapsed[elapsed.length / 2] / 1e6);
        }
    }
}
