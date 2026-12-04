import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;

public class CounterDemo {
    static final class Progress {
        private int completed;

        // Ошибка: два worker изменяют одно поле без синхронизации.
        void recordCompletion() {
            completed++;
        }

        synchronized void recordCompletionLocked() {
            completed++;
        }

        // Для демонстрации оба чтения происходят до любой записи.
        void recordCompletionInTrace(CyclicBarrier bothHaveRead) {
            int before = completed;
            try {
                bothHaveRead.await();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            } catch (BrokenBarrierException exception) {
                throw new IllegalStateException(exception);
            }
            completed = before + 1;
        }

        synchronized int completed() {
            return completed;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Progress progress = new Progress();
        String mode = args.length == 0 ? "race" : args[0];
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);
        Runnable increment = switch (mode) {
            case "race" -> progress::recordCompletion;
            case "locked" -> progress::recordCompletionLocked;
            case "trace" -> () -> progress.recordCompletionInTrace(bothHaveRead);
            default -> throw new IllegalArgumentException("race | trace | locked");
        };
        int attempts = mode.equals("trace") ? 1 : 100_000;
        Runnable task = () -> {
            for (int i = 0; i < attempts; i++) {
                increment.run();
            }
        };
        Thread first = new Thread(task, "worker-1");
        Thread second = new Thread(task, "worker-2");
        first.start();
        second.start();
        first.join();
        second.join();
        System.out.printf("%s: %d из %d%n", mode, progress.completed(), 2 * attempts);
    }
}
