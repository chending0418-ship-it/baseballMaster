import cc.baseballmaster.scoring.OfflineMatch;
import cc.baseballmaster.scoring.ScoringRoutes;
import java.nio.file.Files;
import java.nio.file.Path;

final class RecoveryReader {
    public static void main(String[] args) throws Exception {
        for (var request : Files.readAllLines(Path.of(args[0]))) {
            var payload = request.substring(1);
            System.out.println(switch (request.charAt(0)) {
                case 'R' -> new ScoringRoutes().evaluate(payload);
                case 'E' -> new OfflineMatch().evaluate(payload);
                case 'C' -> new OfflineMatch().checkCommit(payload);
                default -> throw new IllegalArgumentException("Unknown probe");
            });
        }
    }
}
