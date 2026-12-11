import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class GradingConcurrencyDemo {
    private static final String STOP = "STOP";
    private static final String GROUP = "G";

    record Grade(String id, int nonBlankLines) {
        String asLine() {
            return id + "=" + nonBlankLines;
        }
    }

    record Snapshot(int completed, List<Grade> results) {}

    static final class CompletionCounter {
        private int completed;

        synchronized int recordCompletion() {
            return ++completed;
        }

        synchronized int completed() {
            return completed;
        }
    }

    static final class Progress {
        private int completed;
        private final List<Grade> results = new ArrayList<>();

        synchronized void recordSaved(Grade grade) {
            results.add(grade);
            completed++;
        }

        synchronized int completed() {
            return completed;
        }

        synchronized List<Grade> results() {
            return List.copyOf(results);
        }

        synchronized Snapshot snapshot() {
            return new Snapshot(completed, List.copyOf(results));
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            switch (args[0]) {
                case "anomalies" -> showAnomalies();
                case "map" -> showConcurrentMap();
                case "atomic" -> showAtomicInteger();
                default -> throw new IllegalArgumentException("anomalies | map | atomic");
            }
            return;
        }

        if (args.length != 3 || !List.of("sequential", "race", "queue", "future", "completable").contains(args[0])) {
            throw new IllegalArgumentException("(sequential | race | queue | future | completable) <input> <reports>");
        }
        Path input = Path.of(args[1]);
        Path reports = Path.of(args[2]);
        Files.createDirectories(reports);
        switch (args[0]) {
            case "sequential" -> {
                Grade gradeA = checkAndSave(input, reports, "A");
                Grade gradeB = checkAndSave(input, reports, "B");
                System.out.println(gradeA.asLine());
                System.out.println(gradeB.asLine());
            }
            case "race" -> runRace(input, reports);
            case "queue" -> runQueue(input, reports);
            case "future" -> runFutures(input, reports);
            case "completable" -> runCompletable(input, reports);
        }
    }

    private static void runRace(Path input, Path reports) throws InterruptedException {
        Map<String, Integer> groupCounts = new HashMap<>();
        groupCounts.put(GROUP, 0);

        Thread first = new Thread(checkAndCount(input, reports, "A", groupCounts), "worker-1");
        Thread second = new Thread(checkAndCount(input, reports, "B", groupCounts), "worker-2");
        first.start();
        second.start();
        first.join();
        second.join();

        System.out.printf("Группа %s: %d из 2%n", GROUP, groupCounts.get(GROUP));
    }

    private static Runnable checkAndCount(Path input, Path reports, String id,
                                          Map<String, Integer> groupCounts) {
        return () -> {
            try {
                checkAndSave(input, reports, id);
                countForGroup(groupCounts, GROUP);
            } catch (IOException error) {
                System.out.println("Сбой проверки " + id + ": " + error.getMessage());
            }
        };
    }

    private static void countForGroup(Map<String, Integer> groupCounts, String group) {
        int previous;
        synchronized (groupCounts) {
            previous = groupCounts.get(group);
        }
        synchronized (groupCounts) {
            groupCounts.put(group, previous + 1);
        }
    }

    private static void showAnomalies() throws InterruptedException {
        Map<String, Integer> groupCounts = new HashMap<>();
        groupCounts.put(GROUP, 0);
        startBothAfterReading(() -> {
            int previous;
            synchronized (groupCounts) {
                previous = groupCounts.get(GROUP);
            }
            return () -> {
                synchronized (groupCounts) {
                    groupCounts.put(GROUP, previous + 1);
                }
            };
        });
        System.out.printf("Группа %s: %d из 2%n", GROUP, groupCounts.get(GROUP));

        Progress progress = new Progress();
        progress.recordSaved(new Grade("A", 2));
        int count = progress.completed();
        // Шаг worker-2 помещён между двумя чтениями main для выбранной трассы.
        progress.recordSaved(new Grade("B", 1));
        printSummary(count, progress.results());
        System.out.println("Снимок: " + summaryLine(progress.snapshot()));
    }

    private static void showConcurrentMap() throws InterruptedException {
        var savedById = new ConcurrentHashMap<String, Grade>();
        savedById.put("A", new Grade("A", 2));
        System.out.println("B до публикации: " + savedById.get("B"));
        int count = savedById.size();
        savedById.put("B", new Grade("B", 1));
        System.out.println("B после публикации: " + savedById.get("B").asLine());
        String keys = String.join(", ", savedById.keySet().stream().sorted().toList());
        System.out.printf("Готова %d работа: %s%n", count, keys);

        var groupCounts = new ConcurrentHashMap<String, Integer>();
        groupCounts.put(GROUP, 0);
        runBoth(() -> groupCounts.merge(GROUP, 1, Integer::sum));
        System.out.printf("Группа %s: %d из 2%n", GROUP, groupCounts.get(GROUP));
    }

    private static void showAtomicInteger() throws InterruptedException {
        CompletionCounter counter = new CompletionCounter();
        runBoth(counter::recordCompletion);
        System.out.println("synchronized: " + counter.completed() + " из 2");

        AtomicInteger completed = new AtomicInteger(0);
        runBoth(completed::incrementAndGet);
        System.out.println("incrementAndGet: " + completed.get() + " из 2");

        completed.set(0);
        startBothAfterReading(() -> {
            int previous = completed.get();
            return () -> completed.set(previous + 1);
        });
        System.out.println("get + set: " + completed.get() + " из 2");
    }

    // В опыте с потерей обновления оба worker читают значение до любой записи.
    // Supplier возвращает оставшуюся часть операции, которую разрешит main.
    private static void startBothAfterReading(java.util.function.Supplier<Runnable> read)
            throws InterruptedException {
        Semaphore readCount = new Semaphore(0);
        Semaphore mayWrite = new Semaphore(0);
        Runnable task = () -> {
            Runnable write = read.get();
            readCount.release();
            // Даже при прерывании ждём разрешения main на запись.
            mayWrite.acquireUninterruptibly();
            write.run();
        };
        Thread first = new Thread(task, "worker-1");
        Thread second = new Thread(task, "worker-2");
        first.start();
        second.start();
        try {
            readCount.acquire(2);
        } finally {
            mayWrite.release(2);
        }
        first.join();
        second.join();
    }

    private static void runBoth(Runnable task) throws InterruptedException {
        Thread first = new Thread(task, "worker-1");
        Thread second = new Thread(task, "worker-2");
        first.start();
        second.start();
        first.join();
        second.join();
    }

    private static void runQueue(Path input, Path reports) throws InterruptedException {
        BlockingQueue<String> incoming = new ArrayBlockingQueue<>(1);
        Progress progress = new Progress();
        Runnable worker = () -> gradeIncoming(incoming, input, reports, progress);
        Thread first = new Thread(worker, "worker-1");
        Thread second = new Thread(worker, "worker-2");
        first.start();
        second.start();
        try {
            incoming.put("A");
            incoming.put("B");
            incoming.put(STOP);
            incoming.put(STOP);
            first.join();
            second.join();
        } catch (InterruptedException interrupted) {
            first.interrupt();
            second.interrupt();
            throw interrupted;
        }
        System.out.println(summaryLine(progress.snapshot()));
    }

    private static void gradeIncoming(BlockingQueue<String> incoming, Path input, Path reports,
                                      Progress progress) {
        try {
            while (true) {
                String id = incoming.take();
                if (id.equals(STOP)) {
                    return;
                }
                try {
                    Grade grade = checkAndSave(input, reports, id);
                    progress.recordSaved(grade);
                    System.out.println(Thread.currentThread().getName() + ": " + grade.asLine());
                } catch (IOException error) {
                    System.out.println("Сбой проверки " + id + ": " + error.getClass().getSimpleName());
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void runFutures(Path input, Path reports) throws InterruptedException {
        Semaphore mayCheckA = new Semaphore(0);
        Progress progress = new Progress();
        Callable<Grade> taskA = () -> {
            // Фиксируем одну допустимую трассу: A дождётся вывода результата B.
            mayCheckA.acquire();
            Grade grade = checkAndSave(input, reports, "A");
            progress.recordSaved(grade);
            return grade;
        };
        Callable<Grade> taskB = () -> {
            Grade grade = checkAndSave(input, reports, "B");
            progress.recordSaved(grade);
            return grade;
        };

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Grade> futureA = pool.submit(taskA);
            try {
                Future<Grade> futureB = pool.submit(taskB);
                printResult("B", futureB);
            } finally {
                mayCheckA.release();
            }
            printResult("A", futureA);
        }
        System.out.println(summaryLine(progress.snapshot()));
    }

    private static void printResult(String id, Future<Grade> future) throws InterruptedException {
        try {
            System.out.println(future.get().asLine());
        } catch (ExecutionException error) {
            System.out.println("Сбой проверки " + id + ": "
                    + error.getCause().getClass().getSimpleName());
        }
    }

    private static CompletableFuture<String> prepareReportB(Path input, Path reports, ExecutorService pool) {
        Supplier<Grade> checkB = () -> {
            try {
                return checkAndSave(input, reports, "B");
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        };
        CompletableFuture<Grade> gradeB = CompletableFuture.supplyAsync(checkB, pool);
        return gradeB.thenApply(grade -> "Готово: " + grade.asLine());
    }

    private static void runCompletable(Path input, Path reports) {
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            CompletableFuture<String> lineB = prepareReportB(input, reports, pool);
            try {
                System.out.println(lineB.join());
            } catch (CompletionException error) {
                System.out.println("Сбой проверки B: " + error.getCause().getClass().getSimpleName());
            }
        }
    }

    private static Grade checkAndSave(Path input, Path reports, String id) throws IOException {
        int count = 0;
        for (String line : Files.readAllLines(input.resolve(id + ".txt"))) {
            if (!line.isBlank()) {
                count++;
            }
        }
        Grade grade = new Grade(id, count);
        Files.writeString(reports.resolve(id + ".grade"), grade.asLine() + "\n");
        return grade;
    }

    private static String ids(List<Grade> results) {
        return String.join(", ", results.stream().map(Grade::id).sorted().toList());
    }

    private static void printSummary(int count, List<Grade> results) {
        if (count == 1) {
            System.out.printf("Готова %d работа: %s%n", count, ids(results));
        } else {
            System.out.printf("Готово %d из 2: %s%n", count, ids(results));
        }
    }

    private static String summaryLine(Snapshot snapshot) {
        return "Готово " + snapshot.completed() + " из 2: " + ids(snapshot.results());
    }
}
