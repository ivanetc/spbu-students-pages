import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class GradingBatch {
    record Submission(int id, Path source, Path report) {}
    record Grade(int id, long nonBlankLines) {}

    static void gradeRange(List<Submission> batch, int from, int to)
            throws IOException, InterruptedException {
        for (int i = from; i < to; i++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Проверка отменена");
            }
            Submission submission = batch.get(i);
            String source = Files.readString(submission.source());
            long lines = source.lines().filter(line -> !line.isBlank()).count();
            Grade grade = new Grade(submission.id(), lines);
            Files.writeString(submission.report(), grade.nonBlankLines() + "\n");
        }
    }

    static final class GradingTask implements Runnable {
        private final List<Submission> batch;
        private final int from;
        private final int to;
        private IOException failure;

        GradingTask(List<Submission> batch, int from, int to) {
            this.batch = batch;
            this.from = from;
            this.to = to;
        }

        @Override
        public void run() {
            try {
                gradeRange(batch, from, to);
            } catch (IOException exception) {
                failure = exception;
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static void gradeConcurrently(List<Submission> batch)
            throws IOException, InterruptedException {
        int middle = batch.size() / 2;
        GradingTask left = new GradingTask(batch, 0, middle);
        GradingTask right = new GradingTask(batch, middle, batch.size());
        Thread first = new Thread(left, "grader-1");
        Thread second = new Thread(right, "grader-2");
        first.start();
        second.start();

        // Если ожидание прервано, запрашиваем отмену. В любом случае
        // дожидаемся завершения обоих потоков перед удалением их временных файлов.
        InterruptedException cancellation = null;
        for (Thread worker : List.of(first, second)) {
            for (;;) {
                try {
                    worker.join();
                    break;
                } catch (InterruptedException exception) {
                    if (cancellation == null) {
                        cancellation = exception;
                        first.interrupt();
                        second.interrupt();
                    }
                }
            }
        }
        if (cancellation != null) {
            throw cancellation;
        }
        if (left.failure != null) {
            throw left.failure;
        }
        if (right.failure != null) {
            throw right.failure;
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        String mode = args.length == 0 ? "sequential" : args[0];
        if (!mode.equals("sequential") && !mode.equals("parallel")) {
            throw new IllegalArgumentException("sequential | parallel");
        }
        int count = 1_000;
        Path directory = Files.createTempDirectory("grading-demo-");
        try {
            var submissions = new ArrayList<Submission>();
            for (int id = 0; id < count; id++) {
                Path source = directory.resolve(id + ".txt");
                Path report = directory.resolve(id + ".grade");
                Files.writeString(source, "first line\n\nsecond line\n");
                submissions.add(new Submission(id, source, report));
            }
            List<Submission> batch = List.copyOf(submissions);
            long start = System.nanoTime();
            if (mode.equals("parallel")) {
                gradeConcurrently(batch);
            } else {
                gradeRange(batch, 0, batch.size());
            }
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            for (Submission submission : batch) {
                if (!Files.readString(submission.report()).equals("2\n")) {
                    throw new AssertionError(submission.report());
                }
            }
            System.out.printf("%s: %d reports, %d ms%n", mode, batch.size(), elapsedMillis);
        } finally {
            List<Path> paths;
            try (var files = Files.list(directory)) {
                paths = files.toList();
            }
            for (Path path : paths) {
                Files.delete(path);
            }
            Files.delete(directory);
        }
    }
}
