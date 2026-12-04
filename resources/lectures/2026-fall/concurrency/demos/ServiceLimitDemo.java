import java.util.concurrent.Semaphore;

public class ServiceLimitDemo {
    private static final Semaphore SAVE_PERMITS = new Semaphore(2);

    static void save(String result) throws InterruptedException {
        SAVE_PERMITS.acquire();
        try {
            sendToJournal(result);
        } finally {
            SAVE_PERMITS.release();
        }
    }

    // Локальная модель журнала. У сервиса есть два места для запросов.
    private static int activeRequests;

    private static synchronized void beginRequest() {
        if (activeRequests == 2) {
            throw new IllegalStateException("Нет свободных мест в журнале");
        }
        activeRequests++;
    }

    private static synchronized void endRequest() {
        activeRequests--;
    }

    private static void sendToJournal(String result) throws InterruptedException {
        beginRequest();
        try {
            if (result.isBlank()) {
                throw new IllegalArgumentException("Пустой результат");
            }
            Thread.sleep(60); // Имитируем обработку запроса журналом.
            System.out.println("Сохранено " + result);
        } finally {
            endRequest();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        String[] results = {"A=2", "B=1", "C=3"};
        Thread[] workers = new Thread[results.length];
        for (int i = 0; i < workers.length; i++) {
            String result = results[i];
            workers[i] = new Thread(() -> {
                try {
                    save(result);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }, "worker-" + (i + 1));
            workers[i].start();
        }
        for (Thread worker : workers) {
            worker.join();
        }

        try {
            save("");
            throw new AssertionError("Ожидался сбой");
        } catch (IllegalArgumentException expected) {
            System.out.println(expected.getMessage());
        }

        SAVE_PERMITS.acquire(2);
        try {
            Thread waiting = new Thread(() -> {
                try {
                    save("C=3");
                    throw new AssertionError("Ожидалось прерывание");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    System.out.println("Запрос на разрешение отменён");
                }
            });
            waiting.start();
            waiting.interrupt();
            waiting.join();
            if (SAVE_PERMITS.tryAcquire()) {
                throw new AssertionError("Появилось лишнее разрешение");
            }
        } finally {
            SAVE_PERMITS.release(2);
        }
        if (SAVE_PERMITS.availablePermits() != 2) {
            throw new AssertionError("Нарушен баланс разрешений");
        }
        System.out.println("Доступных разрешений: " + SAVE_PERMITS.availablePermits());
    }
}
