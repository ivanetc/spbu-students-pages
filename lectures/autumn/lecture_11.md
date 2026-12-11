# Лекция 11. Конкурентные коллекции и асинхронные задачи в Java

[Главная](/)

### Содержание

1. [Приложение для проверки работ](#grading-example)
2. [Атомарный счётчик AtomicInteger](#atomic-integer)
3. [Аномалии при общем доступе](#anomalies)
4. [Обзор конкурентных коллекций](#concurrent-collections)
5. [Конкурентный Map (ConcurrentHashMap)](#concurrent-map)
6. [Асинхронные задачи с ExecutorService и Future](#future)
7. [Цепочка вычислений с CompletableFuture](#completable-future)
8. [Проверьте себя](#questions)
9. [Приложение. Запуск опытов и полный листинг](#demos)

<a id="grading-example"></a>

## Приложение для проверки работ

Преподаватель получает два файла с работами студентов. В `A.txt` две непустые строки, а в `B.txt` одна. В учебной проверке программа считает непустые строки и записывает результат в отдельный файл. Программа должна записать `A=2` в `A.grade` и `B=1` в `B.grade`.

Назовём результат проверки `Grade`. Он хранит букву работы и число непустых строк. Метод `asLine()` оформляет их в строку для файла и для вывода.

```java
record Grade(String id, int nonBlankLines) {
    String asLine() {
        return id + "=" + nonBlankLines;
    }
}
```

Метод `checkAndSave` получает путь к каталогу работ (`input`), путь к каталогу результатов (`reports`) и букву работы (`id`). Он создаёт `Grade`, записывает файл и только после успешной записи возвращает результат.

```java
static Grade checkAndSave(Path input, Path reports, String id) throws IOException {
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
```

Сначала поток `main` проверяет работы по очереди. В этом фрагменте `input` и `reports` уже указывают на существующие каталоги.

```java
Grade gradeA = checkAndSave(input, reports, "A");
Grade gradeB = checkAndSave(input, reports, "B");
System.out.println(gradeA.asLine());
System.out.println(gradeB.asLine());
```

```text
A=2
B=1
```

Проверке B не нужны данные из A. Теперь дадим каждую работу своему потоку. Такой рабочий поток будем называть **worker**. Пока `worker-1` читает A, `worker-2` может успеть проверить B. Преподаватель хочет видеть, сколько результатов уже сохранено. Поэтому после записи своего файла каждый worker прибавит единицу к общему счётчику. После A и B в нём должно быть `2` при любом порядке завершения. [Запуск последовательной версии](#listing-sequential)

<a id="atomic-integer"></a>

## Атомарный счётчик `AtomicInteger`

Преподаватель хочет видеть, сколько работ уже проверено и сохранено. Вспомним счётчик из прошлой лекции. У двух worker один общий объект с полем `int completed`, в начале там `0`. Каждый worker выполняет `completed++` после успешного сохранения своей работы. После A и B ожидаем `2`, но оба worker могут прочитать `0` и записать `1`. Исправим счётчик знакомым способом. [Лекция 10 · Гонка счётчика](/lectures/autumn/lecture_10.html#races)

```java
final class CompletionCounter {
    private int completed;

    synchronized int recordCompletion() {
        return ++completed;
    }

    synchronized int completed() {
        return completed;
    }
}
```

Оба worker вызывают `recordCompletion()` у одного экземпляра `CompletionCounter`. Первый вошедший в метод увеличит число до `1` и вернёт `1`. Следующий войдёт после освобождения монитора, увеличит число до `2` и вернёт `2`. Поток `main` читает число через `completed()` под тем же монитором. После двух успешных проверок и обоих `join()` он получит `2`.

Представьте, что первый worker вошёл в `recordCompletion()` и был приостановлен перед `++completed`. Второй worker уже сохранил свой файл, но учесть его сможет только после освобождения монитора первым.

![Пока worker-1 приостановлен перед инкрементом, он держит монитор, а worker-2 ждёт у входа. Затем worker-1 увеличивает поле с 0 до 1 и выходит, worker-2 входит и увеличивает его до 2. После обоих join поток main читает 2.](../../resources/lectures/2026-fall/concurrent-collections/completion-counter-monitor.svg)

Здесь всё общее состояние — одно число. Для этого случая в библиотеке есть `AtomicInteger` с готовыми операциями чтения и увеличения. В OpenJDK 21 инкремент выполняется без захвата монитора счётчика. Ниже посмотрим, как один worker может увеличить число, пока другой ещё готовит своё обновление. Если же одним действием нужно изменить число **и** список оценок, общая критическая секция по-прежнему пригодится.

### Конструктор и методы `AtomicInteger`

`AtomicInteger` из `java.util.concurrent.atomic` хранит одно изменяемое значение типа `int`. В примерах `completed` — общий счётчик. Каждая строка таблицы показывает отдельный вызов. [Java SE 21 · AtomicInteger](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicInteger.html)

| Контракт | Что делает | Пример |
| --- | --- | --- |
| `AtomicInteger(int initialValue)` | Создаёт счётчик с указанным значением. | `new AtomicInteger(0)` создаёт счётчик с нулём. |
| `int get()` | Читает текущее значение. | `completed.get()` вернёт `1`, если к моменту чтения учтена одна работа. |
| `void set(int newValue)` | Записывает переданное значение. | `completed.set(0)` сбрасывает счётчик. |
| `int incrementAndGet()` | Атомарно прибавляет `1` и возвращает новое значение. | Если текущее число `1`, вызов запишет и вернёт `2`. |
| `boolean compareAndSet(int expectedValue, int newValue)` | Меняет число, если текущее значение совпало с ожидаемым. Возвращает `true` при записи и `false` при несовпадении. | `completed.compareAndSet(0, 1)` запишет `1` только при текущем нуле. |

Теперь `main` создаёт один `AtomicInteger` и передаёт обоим worker ссылку на него. В приложении меняются только строки, относящиеся к счётчику.

```java
AtomicInteger completed = new AtomicInteger(0);  // main, до запуска worker

// Каждый worker после успешного checkAndSave() для своей работы
int countAfterSave = completed.incrementAndGet();

// main, после обоих join()
System.out.printf("incrementAndGet: %d из 2%n", completed.get());
```

**Предскажите.** Какие значения получат два worker в своих локальных переменных `countAfterSave`? Что напечатает `main`?

**Ответ.** Инкремент, который первым изменил счётчик, вернёт `1`, второй вернёт `2`. Какой worker получит `1`, зависит от порядка исполнения. После обоих `join()` поток `main` напечатает `incrementAndGet: 2 из 2`. Пока работа идёт, `get()` может вернуть `0`, `1` или `2` в зависимости от того, сколько инкрементов уже произошло. [Листинг счётчика](#listing-atomic)

### Где проходит граница атомарной операции

Инкремент зависит от прежнего числа. Сначала его читают, затем вычисляют и записывают новое. Такое обновление называют **read-modify-write (RMW)**. У `incrementAndGet()` весь переход атомарен. Два вызова дают такой же итог, как если бы первый целиком обновил `0 → 1`, а второй затем целиком обновил `1 → 2`. [Java SE 21 · Числовые атомарные операции `VarHandle`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html#getAndAdd(java.lang.Object...))

Что произойдёт, если worker заменит один вызов на отдельные чтение и запись?

```java
completed.set(completed.get() + 1);
```

`get()` и `set()` по отдельности атомарны. Между чтением и записью одного worker другой тоже может прочитать `0`. Тогда оба запишут `1`, как в примере с `completed++`.

### Операция CAS (compare-and-swap) и повтор при несовпадении

Можно ли оставить вычисление `previous + 1` отдельным шагом и при этом учесть обе работы? Для этого в момент записи нужно проверить, совпадает ли текущее число с тем, на основе которого worker вычислил новое. В Java эту операцию называют *compare-and-set*. Метод `compareAndSet(expected, update)` у `AtomicInteger` атомарно сравнивает текущее значение с `expected` и при совпадении записывает `update` и возвращает `true`. При несовпадении метод возвращает `false` без записи. [Java SE 21 · `AtomicInteger.compareAndSet`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicInteger.html#compareAndSet(int,int))

Чтобы увидеть, как получается атомарный инкремент, напишем его учебный вариант через `compareAndSet`. Оба worker вызывают метод с одним и тем же счётчиком.

```java
static int incrementWithCas(AtomicInteger completed) {
    while (true) {
        int previous = completed.get();
        int next = previous + 1;
        if (completed.compareAndSet(previous, next)) {
            return next;
        }
    }
}
```

Проследим один порядок, в котором оба worker рассчитали новое число из `0`.

![Оба worker читают 0. Первый CAS записывает 1. Второй получает false, перечитывает 1 и следующей попыткой записывает 2.](../../resources/lectures/2026-fall/concurrent-collections/atomic-cas.svg)

В этой трассе `worker-2` сделал две попытки, а проверил и сохранил файл только один раз. При повторе он снова читает счётчик, пересчитывает сумму и пробует её записать. Так можно реализовать атомарный инкремент через CAS. Выполняет ли готовый `incrementAndGet()` такой же цикл при каждом вызове?

### Что делает `incrementAndGet()` в OpenJDK 21

В OpenJDK 21 внутренняя операция `getAndAddInt` прибавляет число к полю и возвращает **прежнее** значение. В коде ниже `U` — внутренний объект `Unsafe`, а `VALUE` указывает, где у этого счётчика хранится поле с числом. [OpenJDK 21 · Поле `value`](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/atomic/AtomicInteger.java#L57-L61) · [OpenJDK 21 · `incrementAndGet`](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/atomic/AtomicInteger.java#L193-L203)

```java
public final int incrementAndGet() {
    return U.getAndAddInt(this, VALUE, 1) + 1;
}
```

Пусть в поле было `0`. Внутренний вызов записывает `1` и возвращает `0`. Последнее `+ 1` относится к полученному нулю. Поэтому worker вернёт `1`, даже если другой worker уже успел увеличить общий счётчик до `2`.

**Всегда ли выполняется цикл CAS?** Нет. В Java-коде `getAndAddInt` читает поле, вычисляет сумму и пробует записать её через CAS. При неудаче он начинает с нового чтения. На x86-64 компилятор HotSpot C2 может выполнить то же прибавление одной атомарной инструкцией `lock xaddl`. Она записывает сумму в поле, а прежнее значение поля оставляет в регистре — небольшой ячейке внутри процессора.

На рисунке проследим вторую прибавку. Оба worker учитывают по одной работе. Первую единицу в общее поле записывает `worker-1`. Что у `worker-2` вернут внутренний вызов `getAndAddInt` и внешний `incrementAndGet()`?

![Два пути выполнения одного прибавления. Слева worker-2 читает 0, после чужой записи CAS отклоняет замену, и worker-2 со второй попытки меняет 1 на 2. Справа инструкция worker-2 меняет поле с 1 на 2 и возвращает прежнюю единицу через регистр. В обоих случаях incrementAndGet возвращает worker-2 число 2.](../../resources/lectures/2026-fall/concurrent-collections/get-and-add-int-paths.svg)

У `worker-2` внутренний вызов `getAndAddInt` возвращает `1`. Прибавление в строке `return … + 1` даёт `2`, и это значение получает worker из `incrementAndGet()`.

#### Дополнительно. Где увидеть оба варианта в OpenJDK 21

В исходном коде `getAndAddInt` внутри цикла `do … while` метод `getIntVolatile` читает поле, а `weakCompareAndSetInt` пробует записать сумму. Пометка `@IntrinsicCandidate` означает, что JVM может подставить собственную реализацию. В правилах HotSpot C2 для x86-64 видны префикс `lock` и инструкция `xaddl`. [OpenJDK 21 · `Unsafe.getAndAddInt`](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/jdk/internal/misc/Unsafe.java#L2246-L2253) · [OpenJDK 21 · HotSpot C2](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/hotspot/share/opto/library_call.cpp#L422-L425) · [OpenJDK 21 · x86-64](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/hotspot/cpu/x86/x86_64.ad#L7890-L7899) · [Intel SDM · `XADD`](https://cdrdv2-public.intel.com/782163/334569-sdm-vol-2d.pdf#page=25)

Гарантия `AtomicInteger` относится к одному числу. Теперь добавим два запроса к статистике. Сначала посчитаем работы отдельно по каждой группе, затем посмотрим, как показать число и список готовых работ в одной строке.

<a id="anomalies"></a>

## Аномалии при общем доступе

### Потерянное обновление счётчика группы

Преподаватель хочет видеть число сохранённых работ по каждой группе. A и B входят в группу G. В последовательной программе для этого достаточно знакомого `HashMap`. Ключ — группа, значение — число её сохранённых работ.

```java
Map<String, Integer> groupCounts = new HashMap<>();
groupCounts.put("G", 0);

// После сохранения A
int previous = groupCounts.get("G");
groupCounts.put("G", previous + 1);
```

Для A код прочитает `0` и запишет `1`. Если затем так же учесть B, в `groupCounts` получится `2`. Что изменится при параллельной проверке?

Начнём с тех же данных. До запуска потоков `main` создаёт общий `HashMap` и записывает для G начальный `0`. Вынесем учёт одной сохранённой работы в метод `countForGroup`. Он получает общий `Map` и название группы. Поскольку теперь к одному `HashMap` обращаются два worker, защитим каждое обращение монитором самого `groupCounts`. [Java SE 21 · HashMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html)

```java
static void countForGroup(Map<String, Integer> groupCounts, String group) {
    int previous;
    synchronized (groupCounts) {
        previous = groupCounts.get(group);
    }
    synchronized (groupCounts) {
        groupCounts.put(group, previous + 1);
    }
}
```

После успешного `checkAndSave()` каждый worker вызывает `countForGroup(groupCounts, "G")`. После обоих `join()` поток `main` читает `groupCounts.get("G")`. На диске лежат оба файла, `A.grade` и `B.grade`. Ожидаем `Группа G: 2 из 2`, но допустим и такой вывод.

```text
Группа G: 1 из 2
```

**Почему прибавка потерялась, если каждое обращение к `HashMap` защищено?**

1. `worker-1` читает `0` в свою локальную переменную `previous` и выходит из первого блока `synchronized`. В этот момент он освобождает монитор.
2. `worker-2` захватывает тот же монитор, тоже читает `0` в свою переменную и освобождает монитор.
3. `worker-1` входит во второй блок и записывает `1`. За ним в этот блок входит `worker-2`. У него в `previous` по-прежнему `0`, поэтому он снова записывает `1`.

![Оба worker читают 0 из счётчика группы G и затем записывают 1. После двух успешных проверок значение для G равно 1.](../../resources/lectures/2026-fall/concurrent-collections/lost-update.svg)

Две записи, основанные на одном прежнем значении, дали одну прибавку. Это **потерянное обновление**. Если первый worker успеет записать `1` до чтения второго, итог будет `2`. [Воспроизвести потерянное обновление](#listing-anomalies)

Знакомое исправление — объединить оба блока `countForGroup` в одну критическую секцию.

```java
synchronized (groupCounts) {
    int previous = groupCounts.get(group);
    groupCounts.put(group, previous + 1);
}
```

Второй worker теперь сможет прочитать счёт только после того, как первый его увеличит. Получим `2`. Но этот же монитор приходится брать и при обновлении любой другой группы. От библиотечной коллекции нам нужна **атомарная операция по одному ключу** — взять текущее значение для G, прибавить единицу и сохранить результат за один вызов. К этому требованию вернёмся в разделе о `ConcurrentHashMap`.

### Число и список в сводке расходятся

Преподавателю нужна строка с числом и именами уже готовых работ. Когда сохранена только A, он ожидает «Готова 1 работа: A». Когда сохранены обе, ожидает «Готово 2 из 2: A, B».

Вспомним объект `Progress` из предыдущей лекции. Worker вызывает `recordSaved(grade)` после успешного сохранения. Под монитором общего объекта он добавляет оценку в список и увеличивает счётчик.

```java
final class Progress {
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
}
```

Пока проверка идёт, `main` получает число и список из того же объекта `progress`. Метод `printSummary` печатает переданное число, а ID работ из списка выводит по алфавиту. Поэтому по строке «A, B» нельзя определить, какая работа завершилась первой.

```java
int count = progress.completed();
List<Grade> results = progress.results();
printSummary(count, results);
```

```text
Готова 1 работа: A, B
```

**Мог ли `main` получить такую пару одним чтением под монитором?** Нет. При учёте B внутри `recordSaved` есть короткий момент, когда B уже в списке, а `completed` ещё равен `1`. Всё это время монитор держит `worker-2`.

Какие состояния **доступны читателю**? При первом захвате монитора `main` прочитал число `1`. Пока монитор был свободен для записи, `worker-2` успел учесть B целиком. При втором захвате `main` получил список из двух оценок.

![Main читает 1. Пока worker-2 держит монитор, он добавляет B в список, затем увеличивает число до 2. Только после этого main читает список A, B и печатает его с прежней единицей.](../../resources/lectures/2026-fall/concurrent-collections/summary-interleaving.svg)

В прошлой лекции мы уже исправили эту сводку. Метод `Progress.snapshot()` держит тот же монитор, что и `recordSaved()`, пока читает число и копирует список. [Лекция 10 · Согласованный снимок](/lectures/autumn/lecture_10.html#mutex)

```java
// Внутри Progress.
record Snapshot(int completed, List<Grade> results) {}

synchronized Snapshot snapshot() {
    return new Snapshot(completed, List.copyOf(results));
}
```

Когда A уже учтена, снимок до учёта B даст единицу и A, а снимок после учёта B — двойку и обе работы. Если преподавателю нужно просто **посчитать работы в напечатанном списке**, можно взять одну копию списка и получить число из неё.

```java
List<Grade> saved = progress.results();
printSummary(saved.size(), saved);
```

Для счётчика группы G достаточно атомарно обновить **одну запись**. Такую операцию даст `ConcurrentHashMap`. Для чтения **двух отдельно хранимых полей** нужна общая граница чтения. Её уже обеспечивает `Progress.snapshot()`, когда и читатель, и worker используют один монитор. [Листинг двух опытов](#listing-anomalies)

<a id="concurrent-collections"></a>

## Обзор конкурентных коллекций

В лекции 7 мы выбирали коллекцию по тому, что хотели сделать с данными. Для выдачи элементов по очереди брали `Queue`, для поиска по ключу — `Map`. Когда с одной коллекцией работают два потока, появляется ещё один вопрос. Например, один поток уже обходит список, а другой в этот момент добавляет элемент. Должен ли первый увидеть его в своём обходе? У конкурентных коллекций из пакета `java.util.concurrent` такие свойства входят в контракт. [Лекция 7 · Java Collections Framework](/lectures/autumn/lecture_07.html)

Читайте схему сверху вниз. Найдите слева знакомый интерфейс `Queue` с методом `poll()`. Ниже находится интерфейс `BlockingQueue`, который расширяет `Queue` и добавляет `take()` с ожиданием. В нижнем ряду у класса `ArrayBlockingQueue` доступны оба метода. Сплошные стрелки связывают интерфейсы, пунктирные ведут к классам. Справа у `Map` своя ветвь для работы по ключу. [Java SE 21 · Java Collections Framework](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/doc-files/coll-reference.html)

[![Иерархия читается сверху вниз. От Collection идут ветви очередей, списков и множеств. Справа отдельно показаны Map, ConcurrentMap и ConcurrentHashMap. Внизу расположены пять классов с их основными свойствами.](../../resources/lectures/2026-fall/concurrent-collections/concurrent-collections-overview.svg)](../../resources/lectures/2026-fall/concurrent-collections/concurrent-collections-overview.svg)

### Очереди с ожиданием и без ожидания

Один поток получает показания термометра, другой записывает их в журнал. Пока показаний нет, `poll()` у обычной `ArrayDeque` вернёт `null`. Если подряд добавить два показания, `18` и `19`, в очереди поместятся оба. Для доступа к одной `ArrayDeque` из двух потоков нам пришлось бы самим согласовать добавление и извлечение. А что должно происходить, когда один поток опережает другой? [Java SE 21 · ArrayDeque](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayDeque.html)

<a id="blocking-queue"></a>

#### Методы `BlockingQueue`

Пусть между термометром и журналом есть место для одного показания. Если термометр уже передал `18`, иногда ему нужно дождаться места для `19`, а иногда достаточно узнать, удалось ли его передать. Интерфейс `BlockingQueue<E>` даёт для этих случаев разные методы. Для показаний выберем `ArrayBlockingQueue<Integer>`. Она выдаёт показания в порядке поступления (FIFO). [Java SE 21 · BlockingQueue](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/BlockingQueue.html) · [ArrayBlockingQueue](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ArrayBlockingQueue.html)

```java
BlockingQueue<Integer> readings = new ArrayBlockingQueue<>(1);
```

| Метод | Что делает | Пример |
| --- | --- | --- |
| `void put(E e) throws InterruptedException` | Добавляет элемент. Если очередь полна, ждёт места. | Пока в очереди лежит `18`, термометр ждёт внутри `readings.put(19)`. |
| `boolean offer(E e)` | Пробует добавить элемент без ожидания места. | При той же заполненной очереди `readings.offer(19)` вернёт `false`. |
| `E take() throws InterruptedException` | Извлекает первый элемент. Если очередь пуста, ждёт его появления. | Если журнал вызвал `readings.take()` до первого показания, он дождётся `18` и заберёт его. |
| `E poll()` | Пробует извлечь первый элемент без ожидания его появления. | На той же пустой очереди `readings.poll()` вернёт `null`. |

Что означает `1` в конструкторах этих очередей? У `new ArrayDeque<Integer>(1)` это **начальная ёмкость**. В OpenJDK 21 для одного элемента выделяются две ячейки. После каждой операции в кольцевом массиве остаётся хотя бы одна пустая ячейка для следующей вставки в конец. У `new ArrayBlockingQueue<Integer>(1)` это **предел ёмкости**. В массиве ровно одна ячейка. Как только в ней появится показание, очередь будет полна. [OpenJDK 21 · Устройство ArrayDeque](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/ArrayDeque.java#L104-L124) · [Конструктор ArrayBlockingQueue](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ArrayBlockingQueue.java#L260-L275)

Положим в каждую очередь `18` и попробуем один и тот же вызов `offer(19)`, пока журнал ничего не забрал. Слева `19` занимает последнюю пустую ячейку. Внутри этого же вызова `ArrayDeque` переносит оба показания в новый массив из шести ячеек и возвращает `true`. Справа единственная ячейка занята, поэтому `offer(19)` возвращает `false`. Теперь у термометра есть выбор — заняться другой работой или вызвать `put(19)` и дождаться, когда журнал освободит место. [OpenJDK 21 · Расширение ArrayDeque](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/ArrayDeque.java#L139-L159)

[![В обеих очередях одно показание 18. У ArrayDeque(1) две ячейки, одна пустая. Вызов offer(19) расширяет массив до шести ячеек и возвращает true. У ArrayBlockingQueue(1) одна ячейка, она занята. Тот же offer(19) возвращает false. Если теперь вызвать put(19), он дождётся извлечения 18 и займёт ту же ячейку.](../../resources/lectures/2026-fall/concurrent-collections/queue-capacity-thermometer.svg)](../../resources/lectures/2026-fall/concurrent-collections/queue-capacity-thermometer.svg)

#### Очередь `ConcurrentLinkedQueue`

У `ConcurrentLinkedQueue` элементы хранятся в связанных узлах. Заданного предела ёмкости у этой очереди нет. Она подходит, когда поток журнала периодически забирает накопившиеся показания и может заняться другой работой, если очередь пуста. [Java SE 21 · ConcurrentLinkedQueue](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentLinkedQueue.html)

- Поток термометра вызывает `offer(18)`, затем `offer(19)`. Оба показания поместятся в очередь, даже если поток журнала ещё ничего не прочитал.
- Поток журнала теперь трижды вызывает `poll()` и получает `18`, `19`, `null`. Первые два вызова извлекли показания в порядке поступления. Третий сообщил, что очередь пуста.

Посмотрим, что получит журнал, если его поток приостановится прямо перед `poll()` на пока пустой очереди. Во время паузы термометр пытается передать те же два показания. В варианте с `ArrayDeque` журнал уже захватил общий монитор, которым мы защитили доступ к очереди.

[![Журнал приостановлен перед poll(). Слева он держит монитор ArrayDeque, термометр ждёт, а журнал при возобновлении получит null. Справа термометр успел добавить 18 и 19 в ConcurrentLinkedQueue. Возобновив работу, журнал получит 18.](../../resources/lectures/2026-fall/concurrent-collections/queue-linked-poll.svg)](../../resources/lectures/2026-fall/concurrent-collections/queue-linked-poll.svg)

### Список со снимком для обхода — `CopyOnWriteArrayList`

В списке рассылки Ира и Олег. Один поток уже отправил письмо Ире и переходит к Олегу. В это время другой поток подписывает Лену. Мы хотим, чтобы Лена попала в следующую рассылку, а подписаться могла уже сейчас.

С обычным `ArrayList` можно защитить весь обход и добавление одним монитором. Тогда письмо уйдёт Ире и Олегу, но поток подписки будет ждать, пока рассылка освободит монитор. Если разрешить `add` прямо во время обхода без синхронизации, итератор может обнаружить изменение и выбросить `ConcurrentModificationException`. [Java SE 21 · ArrayList](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayList.html)

**`CopyOnWriteArrayList`** сохраняет для каждого итератора тот массив, который был у списка в момент вызова `iterator()`. Вызов `add("Лена")` копирует ссылки на Иру и Олега в новый массив, добавляет Лену и переключает список на этот массив. Рассылка продолжает читать прежний массив. [Java SE 21 · CopyOnWriteArrayList](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CopyOnWriteArrayList.html)

[![Письмо уже отправлено Ире. С ArrayList рассылка держит монитор до отправки Олегу, и подписка Лены ждёт. С CopyOnWriteArrayList подписка уже завершилась. Итератор рассылки указывает на прежний массив с Ирой и Олегом, а список — на новый массив с тремя именами.](../../resources/lectures/2026-fall/concurrent-collections/list-iterator-snapshot.svg)](../../resources/lectures/2026-fall/concurrent-collections/list-iterator-snapshot.svg)

**Кто получит письмо?** Ира и Олег. Лена уже подписана, но её имени в массиве текущего итератора нет. Следующая рассылка создаст новый итератор и увидит всех троих. Такое копирование хорошо подходит для рассылки, если письма отправляют часто, а состав получателей меняется редко.

### Отсортированное множество — `ConcurrentSkipListSet`

В зале остались два свободных места, `12` и `17`. Билеты продают две кассы. Каждая работает в своём потоке и выдаёт место с наименьшим свободным номером. Пусть номера хранятся в обычном `TreeSet`, а каждый вызов защищён общим монитором. Обе кассы могут вызвать `first()` и увидеть `12` до того, как одна из них вызовет `remove(12)`. Первый вызов `remove(12)` вернёт `true`, второй — `false`. Второй кассе придётся выбирать место заново.

У `TreeSet` уже есть `pollFirst()` — извлечь и вернуть наименьший элемент. Для нашего `TreeSet` достаточно вызвать его под тем же монитором. **`ConcurrentSkipListSet`** тоже хранит уникальные элементы в отсортированном порядке, а его `pollFirst()` можно безопасно вызывать из нескольких потоков без внешней блокировки. [Java SE 21 · TreeSet](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeSet.html) · [ConcurrentSkipListSet](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentSkipListSet.html)

- До открытия касс вызовы `add(17)` и `add(12)` заполняют множество. Повторный `add(12)` вернёт `false` — такой номер уже есть.
- Каждая касса один раз вызывает `pollFirst()`. Одна получит `12`, другая — `17`. Какая из касс получит `12`, зависит от порядка извлечения. Ещё один вызов на пустом множестве вернёт `null`.

[![При раздельных first() и remove() обе кассы выбирают место 12, и только одна удаляет его из TreeSet. При двух вызовах pollFirst() у ConcurrentSkipListSet в показанном порядке первая касса получает место 12, вторая — 17.](../../resources/lectures/2026-fall/concurrent-collections/set-ticket-offices.svg)](../../resources/lectures/2026-fall/concurrent-collections/set-ticket-offices.svg)

### Запись по ключу — `ConcurrentHashMap`

Два пользователя одновременно регистрируют имя `"luna"`. Ключ в общем `HashMap` — имя, значение — номер владельца. Поток каждого пользователя сначала проверяет имя через `containsKey`. Если имя свободно, он записывает номер вызовом `put` и подтверждает регистрацию. Даже если каждый вызов защищён одним и тем же монитором, оба потока могут успеть проверить имя до первой записи. Тогда оба пользователя получат подтверждение, хотя второй `put` заменит владельца.

**`ConcurrentHashMap`** — хеш-таблица для доступа из нескольких потоков. Её метод `putIfAbsent` проверяет ключ и записывает значение, только если ключ свободен. Всё это одна атомарная операция. Пусть `owners` — общий, пока пустой `Map`. Вот один возможный порядок регистрации. [Java SE 21 · ConcurrentHashMap.putIfAbsent](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html#putIfAbsent(K,V))

```java
ConcurrentMap<String, Integer> owners = new ConcurrentHashMap<>();
// Поток пользователя 17
owners.putIfAbsent("luna", 17);  // вернёт null: имя занял пользователь 17
// Поток пользователя 42
owners.putIfAbsent("luna", 42);  // вернёт 17: у имени уже есть владелец
```

Если первым успеет пользователь `42`, имя достанется ему. В обоих случаях только один вызов вернёт `null`, а `owners.get("luna")` после обеих попыток вернёт номер победителя.

[![Два потока нашли имя luna свободным в HashMap, и запись владельца 42 заменила 17. В ConcurrentHashMap первая попытка putIfAbsent записала 17 и вернула null. Вторая вернула прежнее значение 17, сохранив владельца.](../../resources/lectures/2026-fall/concurrent-collections/map-name-registration.svg)](../../resources/lectures/2026-fall/concurrent-collections/map-name-registration.svg)

Вернёмся к проверке работ. В этой версии `main` передаёт ID работ через общую очередь `incoming`, а каждый свободный worker забирает следующий ID вызовом `take()`. После проверки worker публикует оценку в общем `Map`, чтобы преподаватель мог найти её по ID.

```java
ConcurrentMap<String, Grade> savedById = new ConcurrentHashMap<>();
```

<a id="concurrent-map"></a>

## Конкурентный `Map` (`ConcurrentHashMap`)

До сих пор worker сохраняли оценки, а `main` мог получить из `Progress` копию всего списка. Теперь преподавателю нужна только B. Когда B ещё проверяется, готовой оценки в программе нет. Когда worker успешно записал `B.grade` и опубликовал результат, запрос по ID должен дать `B=1`.

Из обычного списка для такого запроса пришлось бы искать B среди оценок. Для доступа по ключу можно выбрать реализацию `Map`. Вызов `get("B")` из `main` может совпасть с добавлением оценки из рабочего потока. При таком доступе обычный `HashMap` требует внешней синхронизации. Можно защитить все обращения одним монитором или воспользоваться `ConcurrentHashMap`. [Java SE 21 · `HashMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html)

### Запись и чтение в `ConcurrentHashMap`

`ConcurrentHashMap<K, V>` — потокобезопасная реализация `Map<K, V>` на основе хеш-таблицы. В `savedById` ключ — строковый ID работы, значение — готовый `Grade`. Для передачи одной оценки нужны `put()` и `get()`. Вот та же строка создания `savedById`, что и в обзоре. В программе `main` выполняет её один раз до запуска worker. [Java SE 21 · ConcurrentHashMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html)

```java
ConcurrentMap<String, Grade> savedById = new ConcurrentHashMap<>();
```

| Контракт | Что делает | Пример |
| --- | --- | --- |
| `V put(K key, V value)` | Добавляет запись или заменяет значение по ключу. Возвращает прежнее значение или `null`, если записи не было. | Worker вызывает `savedById.put(grade.id(), grade)` после сохранения оценки. |
| `V get(Object key)` | Возвращает значение по ключу или `null`, если записи нет. | `savedById.get("B")` вернёт `Grade` после публикации B. |

Ключи и значения в `ConcurrentHashMap` всегда ненулевые. Поэтому `null` от `get("B")` означает, что вызов не нашёл запись для B.

Оба рабочих потока получают ссылку на один и тот же `savedById`. В методе проверки каждого задания `id` — идентификатор, взятый из очереди. После успешного `checkAndSave` worker публикует возвращённое значение.

```java
Grade grade = checkAndSave(input, reports, id);
savedById.put(grade.id(), grade);
```

Поток `main` читает результат по ключу из того же `savedById`.

```java
Grade gradeB = savedById.get("B");
if (gradeB != null) {
    System.out.println(gradeB.asLine());
}
```

Если `get("B")` вызван после завершения этого `put` и запись B с тех пор не менялась, он вернёт `Grade` и программа напечатает `B=1`. Если чтение попало между сохранением файла и записью в `savedById`, оно ещё может вернуть `null`. Когда `get` возвращает записанный `Grade`, читающий поток видит изменения, сделанные worker до публикации. У нашего `Grade` всё состояние известно в этот момент и дальше не меняется. [Полный пример](#listing-map) · [Java 21 · `ConcurrentHashMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html).

### Как `get` читает записи из bucket в OpenJDK 21

Как и в `HashMap`, хеш ключа помогает выбрать ячейку таблицы. Записи, попавшие по одному индексу, образуют **bucket**. Пока записей нет, ячейка содержит `null`. В обычной цепочке ячейка хранит ссылку на первый узел. В каждом узле есть хеш, ключ, значение и ссылка `next` на следующий узел.

Проследим `get("B")` в таблице из `16` ячеек в OpenJDK 21.

1. **Выбрать ячейку.** Реализация смешивает старшие и младшие биты `hashCode()` строки. Для коротких ключей B и R из примера результат равен исходному коду. Маска `16 - 1 = 15` оставляет четыре младших бита. Для B получается `66 & 15 = 2`, для R — `82 & 15 = 2`. Обе записи попали в bucket 2.
2. **Найти запись в цепочке.** Пусть R вставили раньше B. Поиск пропустит первый узел с хешем R и по ссылке `next` перейдёт к B. В узле с подходящим хешем он проверит ключ по ссылке или по `equals`. Если подходящего узла нет, `get` вернёт `null`.

![В таблице из 16 ячеек A лежит в bucket 1, а R и B в bucket 2. Вызов get("B") проходит по узлам R и B.](../../resources/lectures/2026-fall/concurrent-collections/map-bucket.svg)

Обычный `get` проходит цепочку без захвата монитора. Как `main` увидит заполненные поля узла, если worker записывает его одновременно с чтением? Для первого узла в пустом bucket важны два действия.

1. Worker заполняет узел. Затем метод `casTabAt` с помощью CAS заменяет `null` в ячейке таблицы ссылкой на этот узел. Успешная запись ссылки **публикует** подготовленный узел.
2. Поток `main` читает ту же ячейку методом `tabAt`. Он использует чтение с гарантией `acquire`: если получена опубликованная ссылка, последующее чтение полей узла видит данные, записанные worker до публикации.

Как `get("B")` увидит замену оценки в **уже существующем** узле B? Worker записывает новую оценку в поле `val`, а `get` читает это же поле. Оно объявлено `volatile`, поэтому у записи и последующего чтения есть гарантия видимости между потоками. Так же устроено поле `next` со ссылкой на следующий узел. [OpenJDK 21 · узел](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L604-L634) · [доступ к ячейке](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L716-L740) · [путь `get`](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L886-L918).

### Как `put` вставляет и обновляет записи в OpenJDK 21

**Пустой bucket.** Вернёмся к моменту, когда записей R и B ещё нет. У `worker-1` готова оценка `gradeR`, у `worker-2` — `gradeB`. Каждый вызывает `put` для своей работы. Оба читают `null` из ячейки 2. Если бы каждый просто записал туда ссылку на свой узел, вторая запись затёрла бы первую. На рисунке `CAS(null → R)` означает «запиши ссылку на R, если ячейка всё ещё пуста».

[![Оба worker прочитали null в ячейке 2. CAS первого поместил туда узел R. CAS второго ожидал null и вернул false. Внутри того же put второй worker перечитал ссылку, взял монитор R и добавил B в цепочку. Оба put вернули null, потому что оба ключа новые.](../../resources/lectures/2026-fall/concurrent-collections/map-empty-cas.svg)](../../resources/lectures/2026-fall/concurrent-collections/map-empty-cas.svg)

1. `worker-1` выполняет CAS с ожидаемым значением `null` и новой ссылкой на R. Ячейка ещё пуста. CAS записывает ссылку на R и возвращает `true`.
2. `worker-2` тоже ожидал `null`, но в ячейке уже R. Его CAS возвращает `false`. Ссылка на R остаётся в таблице.
3. Тот же вызов `put` у `worker-2` повторно читает ячейку. Теперь он получает R, захватывает монитор R, проверяет, что R по-прежнему первый, и добавляет после него узел B. В таблице остаются обе записи. **Оба вызова `put` вернут `null`** — до них у каждого ключа не было значения.

**Непустой bucket.** В цепочке `R → B` первый узел — R. Пусть `worker-1` повторно проверил B и хочет записать новую оценку `newGradeB`. Он считывает из ячейки ссылку на R и пытается войти в `synchronized` по этой ссылке. Монитор R уже держит `worker-2`, который удаляет R. Пока `worker-1` ждёт, первым узлом становится B.

**Почему после удаления R поток всё-таки получает монитор R?** Ожидание уже началось на конкретном объекте. У `worker-1` осталась ссылка на R, хотя в ячейке таблицы теперь B. Когда `worker-2` отпустит монитор R, завершится исходная попытка входа. Лишь теперь `worker-1` сможет сравнить сохранённую ссылку с текущей. Увидев B, он выйдет из `synchronized` без записи. На следующем проходе тот же `put` прочитает B, захватит **монитор B**, проверит ссылку и обновит оценку. [OpenJDK 21 · Повторная проверка в put](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L965-L1005) · [Удаление первого узла](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L1072-L1095)

[![Worker-1 ждёт входа по сохранённой ссылке на R. Worker-2 удаляет R и отпускает его монитор. Worker-1 получает монитор R, видит несовпадение с B и выходит без записи. При повторном чтении он получает B и обновляет оценку под монитором B.](../../resources/lectures/2026-fall/concurrent-collections/map-head-retry.svg)](../../resources/lectures/2026-fall/concurrent-collections/map-head-retry.svg)

#### Три worker обновляют две записи

В двух независимых запусках возьмём `ConcurrentHashMap<String, Integer>`. До запуска worker вставим сначала `B = 0`, затем `R = 0`. Первый и второй worker обновляют одну запись B, а третий — запись R. В таблицах уже есть оба ключа, во время обновлений таблицы не расширяются.

| worker-1 | worker-2 | worker-3 |
| --- | --- | --- |
| `put("B", 1)` | `put("B", 2)` | `put("R", 3)` |

**Один bucket.** В таблице из 16 ячеек оба ключа попали в bucket 2. Цепочка начинается с B, поэтому все три вызова используют монитор B. Пусть `worker-1` получил его и приостановился перед записью. Теперь `worker-2` и `worker-3` пытаются войти. Третьему тоже приходится ждать, хотя значение R никто другой не меняет.

[![В таблице из 16 ячеек B и R образуют одну цепочку. Пока worker-1 удерживает монитор B, worker-2 и worker-3 ждут. В показанном порядке worker-2 записывает B = 2, затем worker-3 под тем же монитором записывает R = 3.](../../resources/lectures/2026-fall/concurrent-collections/map-workers-same-bucket.svg)](../../resources/lectures/2026-fall/concurrent-collections/map-workers-same-bucket.svg)

**B в bucket 2, R в bucket 18.** Повторим те же три вызова с таблицей из 32 ячеек. Маска теперь равна 31. Для B получаем `66 & 31 = 2`, для R — `82 & 31 = 18`. Пока `worker-1` держит монитор B, `worker-2` снова ждёт. Зато `worker-3` может взять монитор R и записать `3` ещё до того, как первый worker продолжит работу.

[![При тех же вызовах в таблице из 32 ячеек B находится в bucket 2, R в bucket 18. Worker-2 ждёт монитор B, а worker-3 получает монитор R и завершает свой put во время паузы worker-1.](../../resources/lectures/2026-fall/concurrent-collections/map-workers-different-buckets.svg)](../../resources/lectures/2026-fall/concurrent-collections/map-workers-different-buckets.svg)

В обоих запусках на рисунках получились `B = 2` и `R = 3`. Значение B зависит от порядка записей двух worker. Если последним обновит B первый worker, останется `B = 1`. Монитор не задаёт очерёдность захвата.

При многих коллизиях цепочка становится длиннее, а обновления разных ключей чаще требуют одного монитора. Длинная цепочка при достаточной ёмкости таблицы может быть заменена деревом. При расширении таблицы в ячейке уже перенесённого bucket остаётся служебный узел со ссылкой на новую таблицу. `get` следует за этой ссылкой. `put` может помочь с переносом и продолжить запись в новой таблице. [OpenJDK 21 · Преобразование цепочки в дерево](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L2564-L2596) · [Перенос при расширении](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L2336-L2470)

### Атомарное обновление одного ключа через `merge`

Теперь возьмём отдельный вариант статистики для вопроса «сколько работ в группе G?». В `groupCounts` хранятся счётчики по группам, а в `savedById` — оценки по идентификаторам работ. A и B относятся к `G`. Когда код отдельно читает прежний счёт и записывает увеличенный, оба worker могут прочитать `0` и оба записать `1`. У `ConcurrentHashMap` это по-прежнему два отдельных вызова.

Метод `merge` позволяет за один вызов создать или обновить запись по ключу. Изменение этой записи атомарно. [Java SE 21 · ConcurrentHashMap.merge](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html#merge(K,V,java.util.function.BiFunction))

```java
// Сигнатура ConcurrentHashMap<K, V>
V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> combine);
```

| Название параметра | Что значит |
| --- | --- |
| `key` | Ключ записи, которую нужно создать или обновить. У нас это `"G"` — группа, для которой считаем работы. |
| `value` | Значение, которое передаёт вызывающий поток. У нас это `1` за одну сохранённую работу. Если ключа ещё нет, `merge` запишет `1` без вызова функции. |
| `combine` | Функция двух аргументов. Если запись есть, `merge` передаёт ей сначала прежнее значение по ключу, затем `value`. У нас эту роль выполняет `Integer::sum`. При прежнем счёте `1` она получит `1` и `1` и вернёт `2`. |

```java
// Создаём groupCounts до запуска рабочих потоков.
ConcurrentHashMap<String, Integer> groupCounts = new ConcurrentHashMap<>();
groupCounts.put("G", 0);

// Этот вызов выполняет каждый worker после успешного сохранения своей работы.
int groupCount = groupCounts.merge("G", 1, Integer::sum);
```

Что получит worker в ответ на вызов `merge`?

| Случай | Что сделает `merge` |
| --- | --- |
| Записи нет | Вставит и вернёт переданное `value`. |
| Запись есть, `combine` вернула значение | Запишет и вернёт результат функции. |
| Запись есть, `combine` вернула `null` | Удалит запись и вернёт `null`. |

![Два рабочих потока вызывают `merge` для ключа G под монитором первого узла цепочки. Первый меняет 0 на 1, второй читает 1 и меняет на 2.](../../resources/lectures/2026-fall/concurrent-collections/map-merge.svg)

Пусть ключ `G` уже есть в обычной цепочке. В OpenJDK 21 метод `merge` берёт монитор её первого узла, проверяет, что ячейка по-прежнему указывает на этот узел, и под тем же монитором читает прежнее значение, вызывает функцию и записывает результат. Если `worker-1` обновит счётчик первым, он прочитает `0` и получит `1`. Тогда `worker-2` уже начнёт обновление с `1` и получит `2`. При обратном порядке worker поменяются ответами. После обоих успешных вызовов `get("G")` даст `2`. Java API гарантирует атомарность `merge` независимо от устройства bucket. Функция выполняется внутри операции, поэтому ей подходит короткое вычисление вроде суммы. Пока оно идёт, некоторые вызовы, меняющие другие записи, могут ждать. [Java 21 · `merge`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html#merge(K,V,java.util.function.BiFunction)) · [OpenJDK 21 · `merge`](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java#L1955-L2030).

<a id="future"></a>

## Асинхронные задачи с `ExecutorService` и `Future`

Преподаватель отправил на проверку работы A и B. Он хочет увидеть результат B, даже если проверка A ещё идёт. В файле `B.txt` одна непустая строка, поэтому при успехе программа должна напечатать `B=1`. Если файл прочитать не удалось, преподавателю нужна причина ошибки.

В программе два worker. Поток `main` создаёт для них общую очередь `incoming` с идентификаторами работ и общий `Map` с готовыми оценками `Grade`. Ключ в `Map` — идентификатор работы.

```java
BlockingQueue<String> incoming = new ArrayBlockingQueue<>(1);
ConcurrentMap<String, Grade> savedById = new ConcurrentHashMap<>();
```

Вот **одна итерация цикла worker**. Метод `checkAndSave` читает работу из каталога `input`, сохраняет оценку в каталог `reports` и возвращает её. После каждой попытки worker снова вызывает `take()` и ждёт, если очередь пуста.

```java
String id = incoming.take();
try {
    Grade grade = checkAndSave(input, reports, id);
    savedById.put(id, grade);
} catch (IOException error) {
    System.err.println(id + ": " + error.getMessage());
}
```

Пусть оба worker запущены. В этом запуске `worker-1` забрал A, а `worker-2` — B. Допустим, `main` даже знает, кому досталась B. Переменная `worker2` ссылается именно на этот поток. Попробуем дождаться оценки через `join()`.

```java
// Поток main
incoming.put("A");
incoming.put("B");
worker2.join();
Grade gradeB = savedById.get("B");
if (gradeB != null) {
    System.out.println(gradeB.asLine());  // asLine() даёт строку «B=1»
}
```

[![В одном возможном запуске main вызывает worker2.join(), пока worker-2 проверяет B. Worker-2 сохраняет B.grade, публикует оценку в savedById и ждёт следующую работу в take(). Запись B уже доступна, но main по-прежнему ждёт завершения worker-2.](../../resources/lectures/2026-fall/concurrent-collections/join-worker-or-task.svg)](../../resources/lectures/2026-fall/concurrent-collections/join-worker-or-task.svg)

**Появится ли `B=1` в момент, показанный внизу схемы?** Нет. Оценка уже лежит в `savedById`, но `main` ещё не дошёл до строки с `get("B")`. Он ждёт завершения потока `worker-2`, а тот жив и ждёт следующую работу в `take()`. [Java SE 21 · Thread.join](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html#join())

**А если убрать строку с `join()`?** После публикации `get("B")` вернёт оценку. Но пока worker читает файл, в `Map` ещё нет записи и ответом будет `null`. При ошибке чтения worker попадёт в `catch` и пропустит `put`. Тогда `get("B")` тоже вернёт `null`, хотя проверка уже закончилась.

Нам нужен результат **одной отправленной проверки**. При отправке B поток `main` получит объект `Future<Grade>`. Через него можно дождаться окончания именно B и получить оценку, а при сбое — узнать причину. Как описать саму проверку, чтобы она могла вернуть `Grade`?

### Задача с результатом: `Callable`

Знакомый `Runnable` описывает задачу с методом `void run()`. Проверка должна вернуть `Grade`, а при сбое сообщить о проблеме с файлом. Для такой задачи подходит `Callable<V>`. У него один абстрактный метод — `call()`, поэтому задачу можно записать лямбдой. Аннотация `@FunctionalInterface` просит компилятор проверить это свойство. [Java SE 21 · Callable](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Callable.html)

```java
@FunctionalInterface
public interface Callable<V> {
    V call() throws Exception;
}
```

- `V call()` возвращает значение. Для проверки `V` — это `Grade`.
- `throws Exception` позволяет передать наружу `IOException` из `checkAndSave()`.

Создадим две задачи. В этих строках `main` подготавливает код проверки. Файл будет прочитан, когда worker выполнит `call()`.

```java
Callable<Grade> taskA = () -> checkAndSave(input, reports, "A");
Callable<Grade> taskB = () -> checkAndSave(input, reports, "B");
```

### Пул потоков и методы `ExecutorService`

`main` подготовил две задачи — `taskA` и `taskB`. Пока это только описания проверок. Чтобы их выполнить, `main` сам создаёт **пул потоков** — группу worker, каждый из которых после одной задачи может взять следующую. Через интерфейс `ExecutorService` программа управляет пулом, а `Future<Grade>` позволяет ей позднее получить оценку одной работы.

```java
try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
    Future<Grade> futureA = pool.submit(taskA);
    Future<Grade> futureB = pool.submit(taskB);
    // Ниже дополним этот же блок получением оценок.
}
```

**Когда создаётся пул?** При входе в `try` поток `main` вызывает `Executors.newFixedThreadPool(2)`. Каждый такой вызов создаёт отдельный пул. Число `2` задаёт предел — одновременно могут идти две проверки. В OpenJDK 21 сразу после создания такого пула рабочих потоков ещё нет. Первый `submit` запускает worker для A, второй — ещё одного для B. [OpenJDK 21 · newFixedThreadPool](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/Executors.java#L78-L92) · [Java SE 21 · Создание рабочих потоков](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html)

**Где находится пул?** Объект пула и его очередь задач находятся в куче JVM. В локальной переменной `pool` у потока `main` хранится ссылка на этот объект. Через неё `main` отправляет задачи методом `submit()`. Рабочие потоки выполняют `call()` в том же процессе, каждый со своим стеком. Когда оба worker заняты, следующая отправленная задача ждёт в очереди пула. У этой очереди нет заданного предела ёмкости.

[![В одном процессе JVM переменная pool у main ссылается на объект пула в куче. Вызов newFixedThreadPool(2) создаёт пул. После двух submit два worker выполняют taskA.call() и taskB.call(). При выходе из try main вызывает close() и дожидается завершения принятых задач и рабочих потоков.](../../resources/lectures/2026-fall/concurrent-collections/executor-pool-lifecycle.svg)](../../resources/lectures/2026-fall/concurrent-collections/executor-pool-lifecycle.svg)

| Где и какой метод | Что делает | Пример |
| --- | --- | --- |
| `Executors`: `static ExecutorService newFixedThreadPool(int nThreads)` | Создаёт пул с заданным пределом числа одновременно работающих worker. | `Executors.newFixedThreadPool(2)` создаёт пул для двух одновременно выполняющихся проверок. |
| `ExecutorService`: `<T> Future<T> submit(Callable<T> task)` | Отправляет вычисление на исполнение и возвращает его `Future`. | `pool.submit(taskB)` возвращает `Future<Grade>` для B. |
| `ExecutorService`: `void close()` | При штатном закрытии прекращает приём и ждёт выполнения принятых задач и остановки пула. | При выходе из `try` с ресурсом Java вызывает `pool.close()`. |

Оба вызова `submit()` в примере обращаются к одному пулу. Каждый возвращает свой `Future<Grade>`. Через `futureA` поток `main` получит результат A, через `futureB` — результат B.

### Получение результата через `Future.get()`

Поток `main` получает отдельный `Future<Grade>` для каждой проверки. Для чтения результата нам нужен один метод интерфейса `Future<V>`. [Java SE 21 · Future.get](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html#get())

```java
// Фрагмент API java.util.concurrent.Future<V>
V get() throws InterruptedException, ExecutionException;
```

- При успешном завершении `get()` возвращает значение. Если задача ещё выполняется, ждёт поток, вызвавший `get()`.
- Если задача завершилась исключением, `get()` выбрасывает `ExecutionException`. В нём сохранена причина сбоя.
- Если прервали поток, ожидающий в `get()`, он получает `InterruptedException`.

### Чего ждёт `futureB.get()`

Используем подготовленные выше `taskA` и `taskB`. Внутри `try` поток `main` отдаёт обе работы на проверку и ждёт B. Фрагмент выполняется в методе, который передаёт `InterruptedException` и `ExecutionException` вызывающему коду. [Полный листинг](#listing-future)

```java
try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
    Future<Grade> futureA = pool.submit(taskA);
    Future<Grade> futureB = pool.submit(taskB);

    Grade gradeB = futureB.get();
    System.out.println(gradeB.asLine());
    Grade gradeA = futureA.get();
    System.out.println(gradeA.asLine());
}
```

![Main отправляет проверки A и B. Worker-2 сохраняет B, и main выводит B=1 до того, как worker-1 завершит проверку A.](../../resources/lectures/2026-fall/concurrent-collections/future-timeline.svg)

На схеме одна возможная трасса. `worker-2` заканчивает B раньше, чем `worker-1` заканчивает A. Сначала worker записывает `B.grade`, затем его `call()` возвращает объект `Grade`. Именно этот объект получает `main` из `futureB.get()` и печатает `B=1`. Затем программа дожидается A и печатает `A=2`. Если проверка уже завершилась к вызову `get()`, ждать её окончания не нужно. К моменту печати B работа A тоже может успеть завершиться. При двух успешных проверках порядок строк всё равно задаёт `main` — сначала B, потом A.

**Предскажите.** Что произойдёт на той же трассе, если сначала вызвать `futureA.get()` и напечатать результат A, а затем сделать то же для B? **Ответ.** B сохранится раньше, но `main` ещё будет ждать A. После её завершения он напечатает `A=2`, затем получит уже готовую B и напечатает `B=1`.

### Как `main` получает ошибку и видит результат

Если `checkAndSave` выбросил `IOException` при чтении `B.txt`, `futureB.get()` выбросит `ExecutionException`. Внутри него сохранена причина ошибки. В примере ниже `main` заменяет обычное чтение и вывод B на чтение с обработкой сбоя.

```java
try {
    System.out.println(futureB.get().asLine());
} catch (ExecutionException error) {
    Throwable cause = error.getCause();
    System.out.println("Сбой проверки B: " + cause.getClass().getSimpleName());
}
```

Если файла `B.txt` нет, выведется `Сбой проверки B: NoSuchFileException`. После этого `main` может получить результат A как прежде.

Связь видимости здесь можно проследить в обе стороны. Если `main` подготовил данные до `submit(taskB)`, worker увидит их при выполнении B. Когда `futureB.get()` вернул результат, `main` видит действия задачи B и может читать подготовленный ею `Grade`. В Java для такой гарантии порядка и видимости есть название — *happens-before*. Здесь оно связывает подготовку данных с началом проверки, а действия завершившейся задачи — с чтением её результата. Для A аналогичная связь проходит через `futureA.get()`. [Java 21 · ExecutorService](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ExecutorService.html) · [Java 21 · Future](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html)

<a id="completable-future"></a>

## Цепочка вычислений с `CompletableFuture`

Преподаватель хочет получить для отчёта строку `Готово: B=1`. Для этого сначала нужно проверить работу B и сохранить оценку. Затем по готовой оценке можно составить строку. Пусть `futureB` — это `Future<Grade>`, который `main` получил при отправке B в пул. Пока оценка не готова, `main` остановится на первой строке.

```java
Grade grade = futureB.get();                 // здесь main может ждать
String line = "Готово: " + grade.asLine();
```

Теперь хотим поручить подготовку отчёта отдельному методу. Он должен вернуть управление, даже если worker ещё читает файл. Можно ли уже сейчас указать, **что сделать с оценкой, когда она появится**, а в код печати передать один объект для получения готовой строки?

### Два результата — оценка и строка

`CompletableFuture<T>` — класс, который реализует интерфейс `Future<T>`. Его можно завершить, передав значение, а к результату можно привязать следующий шаг вычисления. Сначала разберём это в одном потоке, чтобы видеть точный порядок событий. [Java SE 21 · CompletableFuture](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html)

```java
CompletableFuture<Grade> gradeB = new CompletableFuture<>();
CompletableFuture<String> lineB = gradeB.thenApply(grade -> "Готово: " + grade.asLine());

gradeB.complete(new Grade("B", 1));
System.out.println(lineB.join());  // Готово: B=1
```

[![В одном потоке main вызов thenApply связывает gradeB с будущей строкой lineB. Когда main вызывает complete, он передаёт оценку в gradeB и сам выполняет функцию. После этого в lineB уже лежит строка «Готово: B=1» и join возвращает её без ожидания.](../../resources/lectures/2026-fall/concurrent-collections/completable-manual-chain.svg)](../../resources/lectures/2026-fall/concurrent-collections/completable-manual-chain.svg)

1. После `new` объект `gradeB` уже есть, но оценки в нём ещё нет. Вызов `thenApply` связывает с ним функцию форматирования и возвращает **другой объект** — `lineB`. Поток `main` сразу переходит к следующей строке. На этом шаге никто не ждёт.
2. Когда `main` вызывает `gradeB.complete(new Grade("B", 1))`, появляется оценка. В этом однопоточном примере `main` прямо во время `complete` выполняет лямбду. Она возвращает строку, и теперь готов `lineB`. Повторный вызов `gradeB.complete(...)` вернёт `false`. Первая оценка сохранится.
3. К вызову `lineB.join()` строка уже готова. А если переставить `join()` **перед** `complete`? Единственный поток остановится в `join()` и до строки с `complete` уже не дойдёт.

**Предскажите.** Что получит тот же поток, если в последней строке вызвать `gradeB.join().asLine()`? **Ответ.** `B=1`. Приставка `Готово: ` появилась только в результате второго шага.

### Как запустить проверку в пуле

Заменим ручную передачу оценки настоящей проверкой файла. Метод `prepareReportB` получит пути к каталогам и пул от вызывающего кода. Внутри него `checkB` — это `Supplier<Grade>`, функция без аргументов, которая возвращает оценку. Её метод `get()` не объявляет проверяемых исключений. Поэтому ошибку чтения или записи `IOException` передадим как причину исключения `CompletionException`. [Java SE 21 · Supplier](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/function/Supplier.html) · [CompletionException](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletionException.html)

```java
static CompletableFuture<String> prepareReportB(Path input, Path reports, ExecutorService pool) {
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
```

| Вызов | Что принимает | Что получаем в этом примере |
| --- | --- | --- |
| `supplyAsync(checkB, pool)` | Функцию без аргументов и пул для её запуска. | `CompletableFuture<Grade>`. Когда worker успешно закончит `checkB`, результатом станет сохранённая оценка. |
| `gradeB.thenApply(function)` | Функцию от готового `Grade` к `String`. | `CompletableFuture<String>` для строки отчёта. Функция вызывается при успешном завершении проверки. |
| `lineB.join()` | Аргументов нет. | Готовую строку. Если результат ещё не готов, вызывающий поток ждёт. При ошибке проверки вызов выбросит `CompletionException`. |

**Когда начинается проверка файла?** Уже при вызове `supplyAsync(checkB, pool)` пул получает задачу. Как только worker берётся за неё, он вызывает `checkB.get()` и читает файл. Тем временем `main` связывает с оценкой функцию через `thenApply`, выходит из `prepareReportB` и вызывает `lineB.join()`, чтобы напечатать строку. Проследим эти вызовы на одной шкале времени.

[![Два запуска с одинаковой проверкой B. В первом main успевает зарегистрировать лямбду и ждёт в join. Worker завершает проверку, выполняет лямбду и делает строку доступной. Во втором оценка уже готова к вызову thenApply, и main сам форматирует строку и сразу получает её из join.](../../resources/lectures/2026-fall/concurrent-collections/completable-pool-timing.svg)](../../resources/lectures/2026-fall/concurrent-collections/completable-pool-timing.svg)

- **На верхней схеме ждёт `main`.** Он уже вызвал `join()`, а worker ещё читает файл. После записи `B.grade` worker возвращает оценку из `checkB.get()` и в этом запуске сам выполняет лямбду. Пока она форматирует строку, `gradeB` уже готов, а `main` всё ещё ждёт `lineB`. Когда лямбда вернёт строку, `join()` сможет вернуть её для печати.
- **На нижней схеме `join()` ничего не ждёт.** К моменту вызова `thenApply` оценка уже готова. В этом запуске лямбду выполняет `main` прямо внутри `thenApply`. Когда `main` доходит до `join()`, у `lineB` уже есть строка.

Для `thenApply` порядок определён зависимостью между шагами. Функция сможет начать работу после успешного завершения `gradeB`. Конкретный поток для её выполнения не закреплён. В обоих запусках `join()` только получает результат или ждёт его появления. [Java SE 21 · Выполнение зависимых действий](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html)

### Что получит `main` при успехе и при ошибке

`main` создаёт пул и получает от `prepareReportB` объект `lineB`. Когда пора печатать отчёт, `main` вызывает `lineB.join()`. Знакомый `Thread.join()` ждал завершения потока. Здесь `join()` ждёт результат конкретного вычисления и возвращает его. [Полный пример и запуск](#listing-completable)

```java
try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
    CompletableFuture<String> lineB = prepareReportB(input, reports, pool);
    try {
        System.out.println(lineB.join());
    } catch (CompletionException error) {
        System.out.println("Сбой проверки B: " + error.getCause().getClass().getSimpleName());
    }
}
```

[![Два исхода одной проверки B. При успехе gradeB получает оценку, thenApply формирует строку и main печатает «Готово: B=1». Если B.txt отсутствует, gradeB и lineB завершаются с ошибкой. Функция форматирования пропускается, а main извлекает причину из исключения join.](../../resources/lectures/2026-fall/concurrent-collections/completable-report.svg)](../../resources/lectures/2026-fall/concurrent-collections/completable-report.svg)

**Если файла `B.txt` нет, появится ли в отчёте `Готово: B=0`?** Нет. При отсутствии файла worker получает `NoSuchFileException`. Проверка завершилась с ошибкой, поэтому функция, переданная в `thenApply`, не вызывается. Ошибка доходит до `lineB`, и `main` печатает `Сбой проверки B: NoSuchFileException`. Для существующего пустого файла проверка, напротив, успешно вернёт оценку с нулём и получится `Готово: B=0`. [Java SE 21 · Завершение зависимого шага с ошибкой](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletionStage.html)

<a id="questions"></a>

## Проверьте себя

1. **Две попытки `compareAndSet(0, 1)` стартовали с одного нуля. Возможны ли два `true`, если поле только увеличивается?**

   **Ответ.** Нет. После первого успеха значение уже `1`. Для второго увеличения нужно прочитать `1` и попытаться записать `2`.

2. **В очереди на одно показание лежит `18`. Термометр вызвал `offer(19)` и получил `false`. Затем журнал забрал `18`. Что вернёт журналу следующий `poll()`, если термометр больше ничего не передавал?**

   **Ответ.** `null`. Вызов `offer(19)` уже завершился, и `19` в очередь не попало. Если бы термометр вызвал `put(19)`, он дождался бы свободного места. После завершения этого `put` журнал смог бы забрать `19`.

3. **Почему записи в разные ключи могут ждать один и тот же монитор?**

   **Ответ.** В OpenJDK 21 разные ключи могут попасть в один непустой bucket. Обновления его обычной цепочки используют монитор текущего первого узла.

4. **Требуется показать число и имена уже сохранённых работ из одного состояния. Помогут ли отдельные `AtomicInteger.get()` и обход `savedById`?**

   **Ответ.** Между чтениями worker может учесть B. Тогда `main` получит число для одной работы и имена двух. В `Progress` worker обновляет оба поля под одним монитором, а `main` под тем же монитором получает их одним вызовом `snapshot()`.


<a id="demos"></a>

## Приложение. Запуск опытов и полный листинг

Для опытов нужен JDK 21. Сохраните код как `GradingConcurrencyDemo.java` в новом каталоге и запускайте команды там. [Листинг](#full-source) · [GradingConcurrencyDemo.java](../../resources/lectures/2026-fall/concurrent-collections/demos/GradingConcurrencyDemo.java)

```sh
javac --release 21 -encoding UTF-8 GradingConcurrencyDemo.java
mkdir -p data data-only-a
printf 'alpha\n\nbeta\n' > data/A.txt
printf 'gamma\n' > data/B.txt
cp data/A.txt data-only-a/A.txt
```

<a id="listing-sequential"></a>

**Последовательная проверка.** `java GradingConcurrencyDemo sequential data reports-sequential` создаёт оба файла и выводит `A=2`, затем `B=1`.

<a id="listing-atomic"></a>

**Атомарный счётчик.** В режиме `java GradingConcurrencyDemo atomic` два worker увеличивают один счётчик по одному разу. Версия с монитором печатает `synchronized: 2 из 2`, версия с библиотечным инкрементом — `incrementAndGet: 2 из 2`. В третьем опыте оба worker успевают выполнить `get()` до любого `set()` и получается `get + set: 1 из 2`.

<a id="listing-anomalies"></a>

**Два worker с общим счётчиком.** `java GradingConcurrencyDemo race data reports-race` запускает две файловые проверки. При двух успешно сохранённых файлах возможны `2 из 2` и `1 из 2`. Если в вашем запуске вышло `2 из 2`, режим `anomalies` ниже воспроизводит порядок, при котором обновление теряется.

**Две аномалии.** `java GradingConcurrencyDemo anomalies` выводит `Группа G: 1 из 2` и `Готова 1 работа: A, B`. Для первой трассы два семафора помогают дать обоим worker прочитать старое число до любой записи. Во второй программа последовательно воспроизводит строки разных потоков в выбранном порядке. Согласованный снимок затем даёт `Готово 2 из 2: A, B`.

<a id="listing-queue"></a>

**Очередь.** `java GradingConcurrencyDemo queue data reports-queue` записывает `A.grade` и `B.grade`. Какая из строк worker появится первой и какой worker возьмёт A, зависит от расписания. После двух `join()` итоговый вывод — `Готово 2 из 2: A, B`.

<a id="listing-map"></a>

**`ConcurrentHashMap`.** `java GradingConcurrencyDemo map` выводит `null` до публикации B, затем `B=1`. В выбранном чередовании `size()` и чтение ключей по-прежнему дают `Готова 1 работа: A, B`. После двух `merge` появляется `Группа G: 2 из 2`.

<a id="listing-future"></a>

**Результат одной задачи.** `java GradingConcurrencyDemo future data reports-future` печатает `B=1` и `A=2`. В этом опыте семафор задерживает проверку A до показа результата B, чтобы воспроизвести одно расписание. `java GradingConcurrencyDemo future data-only-a reports-failure` сообщит `Сбой проверки B: NoSuchFileException`, затем выведет `A=2`. В полном листинге `printResult()` перехватывает `ExecutionException` от B, печатает причину, а затем программа получает A. В коротком фрагменте лекции исключение передаётся вызывающему коду. Итоговая сводка полной программы учитывает только сохранённые результаты.

<a id="listing-completable"></a>

**Строка отчёта через `CompletableFuture`.** Из каталога с подготовленными выше файлами выполните `java GradingConcurrencyDemo completable data reports-completable`. Программа сохранит в `B.grade` строку `B=1` и выведет `Готово: B=1`. Для проверки ошибки запустите `java GradingConcurrencyDemo completable data-only-a reports-completable-failure`. При отсутствии `B.txt` вывод будет `Сбой проверки B: NoSuchFileException`.

<a id="full-source"></a>

### GradingConcurrencyDemo.java

```java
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
```
