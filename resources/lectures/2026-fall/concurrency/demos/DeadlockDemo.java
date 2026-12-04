import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

public class DeadlockDemo {
    record Grade(String id, int nonBlankLines) {}

    static final class Progress {
        private final List<Grade> saved = new ArrayList<>();

        synchronized void recordSaved(Grade grade) {
            saved.add(grade);
        }

        synchronized int completed() {
            return saved.size();
        }
    }

    static final class BatchReport {
        private final Progress progress = new Progress();
        private final SingleSlotDemo.SingleSlot<String> incoming = new SingleSlotDemo.SingleSlot<>();
        private final CountDownLatch firstLocks;

        BatchReport(boolean ordered) {
            // В режиме fixed пропускаем учебную паузу после первого захвата.
            firstLocks = new CountDownLatch(ordered ? 0 : 2);
        }

        String current() {
            synchronized (progress) {
                pauseForDemo();
                synchronized (incoming) {
                    return line();
                }
            }
        }

        String afterSave(Grade grade) {
            synchronized (incoming) {
                pauseForDemo();
                synchronized (progress) {
                    progress.recordSaved(grade);
                    return line();
                }
            }
        }

        String afterSaveOrdered(Grade grade) {
            synchronized (progress) {
                synchronized (incoming) {
                    progress.recordSaved(grade);
                    return line();
                }
            }
        }

        private String line() {
            return "Готово: " + progress.completed() + ". В очереди: " + incoming.size();
        }

        private void pauseForDemo() {
            firstLocks.countDown();
            try {
                firstLocks.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Демонстрация прервана", stopped);
            }
        }
    }

    public static void main(String[] args) throws InterruptedException {
        boolean ordered = args.length == 1 && args[0].equals("fixed");
        var report = new BatchReport(ordered);
        report.progress.recordSaved(new Grade("A", 2));
        var gradeB = new Grade("B", 1);
        System.out.println(report.line()); // Исходная сводка до запуска потоков.

        Thread first = new Thread(() -> System.out.println(report.current()), "worker-1");
        Thread second = new Thread(() -> {
            String result = ordered ? report.afterSaveOrdered(gradeB) : report.afterSave(gradeB);
            System.out.println(result);
        }, "worker-2");
        first.setDaemon(true);
        second.setDaemon(true);
        first.start();
        second.start();

        if (ordered) {
            first.join();
            second.join();
            return;
        }

        var threads = ManagementFactory.getThreadMXBean();
        long started = System.nanoTime();
        while (System.nanoTime() - started < 3_000_000_000L) {
            long[] cycle = threads.findMonitorDeadlockedThreads();
            if (cycle != null) {
                for (var info : threads.getThreadInfo(cycle)) {
                    System.out.printf("%s ждёт монитор, который держит %s%n",
                            info.getThreadName(), info.getLockOwnerName());
                }
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Цикл не найден за 3 секунды");
    }
}
