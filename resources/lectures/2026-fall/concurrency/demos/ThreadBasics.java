public class ThreadBasics {
    public static void main(String[] args) throws InterruptedException {
        Runnable task = () ->
                System.out.println("run -> " + Thread.currentThread().getName());

        Thread worker = new Thread(task, "worker-1");
        worker.run();
        worker.start();
        System.out.println("main: после start");

        worker.join();
        System.out.println("main: после join");
    }
}
