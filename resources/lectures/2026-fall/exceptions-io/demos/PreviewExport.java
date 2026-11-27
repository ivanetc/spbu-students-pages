import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.charset.StandardCharsets.UTF_8;

public class PreviewExport {
    public static void main(String[] args) throws IOException {
        Path source = args.length == 0 ? Path.of("data", "registrations.txt") : Path.of(args[0]);
        preview(source);
    }

    static void preview(Path source) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(source, UTF_8)) {
            for (int i = 0; i < 2; i++) {
                String line = reader.readLine();
                if (line == null) {
                    break;
                }
                System.out.println(line);
            }
        }
    }
}
