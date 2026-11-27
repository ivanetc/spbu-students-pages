import java.util.ArrayDeque;
import java.util.NoSuchElementException;
import java.util.Queue;

public class InviteNext {
    public static void main(String[] args) {
        Queue<String> waiting = new ArrayDeque<>();
        for (String name : args) {
            waiting.add(name);
        }

        String name = takeNext(waiting);
        System.out.println("Приглашение: " + name);
        System.out.println("Команда обработана");
    }

    static String takeNext(Queue<String> waiting) {
        String name = waiting.poll();
        if (name == null) {
            NoSuchElementException failure = new NoSuchElementException("Лист ожидания пуст");
            throw failure;
        }
        return name;
    }
}
