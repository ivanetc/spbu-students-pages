import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;

public class WaitingReport {
    public static void main(String[] args) throws IOException {
        Path source = args.length == 0 ? Path.of("data", "registrations.txt") : Path.of(args[0]);
        Path target = args.length < 2 ? Path.of("report.txt") : Path.of(args[1]);

        long waiting = countWaitingInFile(source);
        writeReport(target, waiting);
    }

    static long countWaitingInFile(Path source) throws IOException {
        try (Stream<String> lines = Files.lines(source, UTF_8)) {
            return countWaiting(lines);
        }
    }

    static long countWaiting(Stream<String> lines) {
        return lines.filter(line -> line.startsWith("WAITING ")).count();
    }

    static void writeReport(Path target, long waiting) throws IOException {
        Files.writeString(target, "В листе ожидания: " + waiting + "\n", UTF_8);
    }
}
