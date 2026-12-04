import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class GradingPair {
    record Grade(String id, int nonBlankLines) {
        String asLine() {
            return id + "=" + nonBlankLines;
        }
    }

    static Grade checkAndSave(Path input, Path reports, String id) throws IOException {
        int count = 0;
        for (String line : Files.readAllLines(input.resolve(id + ".txt"))) {
            if (!line.isBlank()) {
                count++;
            }
        }
        Grade grade = new Grade(id, count);
        Files.writeString(reports.resolve(id + ".grade"), grade.asLine() + "\n");
        System.out.printf("%s записал %s%n", Thread.currentThread().getName(), grade.asLine());
        return grade;
    }

    static final class GradingTask implements Runnable {
        private final Path input;
        private final Path reports;
        private final String id;
        private Grade grade;
        private IOException failure;

        GradingTask(Path input, Path reports, String id) {
            this.input = input;
            this.reports = reports;
            this.id = id;
        }

        @Override
        public void run() {
            try {
                grade = checkAndSave(input, reports, id);
            } catch (IOException exception) {
                failure = exception;
            }
        }

        Grade result() throws IOException {
            if (failure != null) {
                throw failure;
            }
            if (grade == null) {
                throw new IllegalStateException("Нет результата работы " + id);
            }
            return grade;
        }
    }

    static void printSummary(Grade first, Grade second) {
        System.out.printf("Сводка: %s, %s%n", first.asLine(), second.asLine());
    }

    static void checkWithThreads(Path input, Path reports)
            throws IOException, InterruptedException {
        GradingTask taskA = new GradingTask(input, reports, "A");
        GradingTask taskB = new GradingTask(input, reports, "B");
        Thread first = new Thread(taskA, "worker-1");
        Thread second = new Thread(taskB, "worker-2");
        first.start();
        second.start();

        first.join();
        second.join();
        printSummary(taskA.result(), taskB.result());
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length < 3 || args.length > 4) {
            throw new IllegalArgumentException("sequential|one|threads <input> <reports> [A|B]");
        }
        String mode = args[0];
        if (mode.equals("one")) {
            if (args.length != 4 || !(args[3].equals("A") || args[3].equals("B"))) {
                throw new IllegalArgumentException("Выберите работу A или B");
            }
        } else if (args.length != 3 || !(mode.equals("sequential") || mode.equals("threads"))) {
            throw new IllegalArgumentException("sequential|one|threads <input> <reports> [A|B]");
        }

        Path input = Path.of(args[1]);
        Path reports = Path.of(args[2]);
        Files.createDirectories(reports);
        System.out.println("PID=" + ProcessHandle.current().pid());
        switch (mode) {
            case "sequential" -> {
                Grade gradeA = checkAndSave(input, reports, "A");
                Grade gradeB = checkAndSave(input, reports, "B");
                printSummary(gradeA, gradeB);
            }
            case "one" -> checkAndSave(input, reports, args[3]);
            case "threads" -> checkWithThreads(input, reports);
        }
    }
}
