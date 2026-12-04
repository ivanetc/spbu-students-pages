import java.util.Objects;

public class SingleSlotDemo {
    static final class SingleSlot<T> {
        private T item;
        private boolean closed;

        synchronized void put(T value) throws InterruptedException {
            Objects.requireNonNull(value);
            while (item != null && !closed) {
                wait();
            }
            if (closed) {
                throw new IllegalStateException("Приём работ завершён");
            }
            item = value;
            notifyAll();
        }

        synchronized T take() throws InterruptedException {
            while (item == null && !closed) {
                wait();
            }
            if (item == null) {
                return null;
            }
            T value = item;
            item = null;
            notifyAll();
            return value;
        }

        synchronized int size() {
            return item == null ? 0 : 1;
        }

        synchronized void close() {
            closed = true;
            notifyAll();
        }
    }

    static void work(SingleSlot<String> incoming) {
        try {
            while (true) {
                String id = incoming.take();
                if (id == null) {
                    return;
                }
                System.out.println("Работа " + id);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        var incoming = new SingleSlot<String>();
        Thread first = new Thread(() -> work(incoming), "worker-1");
        Thread second = new Thread(() -> work(incoming), "worker-2");
        first.start();
        second.start();
        try {
            incoming.put("A");
            incoming.put("B");
        } finally {
            incoming.close();
        }
        first.join();
        second.join();
        System.out.printf("%s и %s завершились%n", first.getName(), second.getName());
    }
}
