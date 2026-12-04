# Демонстрации к лекции 10

Понадобится JDK 21. Команды запускаются из каталога с файлами `.java`. В `data/A.txt` две непустые строки, в `data/B.txt` одна. Временный каталог отделяет файлы каждого опыта.

```sh
javac --release 21 -encoding UTF-8 *.java
reports=$(mktemp -d)
```

## Три варианта проверки A и B

```sh
java GradingPair sequential data "$reports/sequential"

java GradingPair one data "$reports/processes" A > "$reports/process-A.log" &
process_a=$!
java GradingPair one data "$reports/processes" B > "$reports/process-B.log" &
process_b=$!
wait "$process_a" && wait "$process_b" &&
    cat "$reports/process-A.log" "$reports/process-B.log" \
        "$reports/processes/A.grade" "$reports/processes/B.grade"

java GradingPair threads data "$reports/threads"
```

Во втором опыте оболочка запускает две команды в фоне и ждёт их завершения через `wait`. Сообщения каждого процесса записываем отдельно и читаем после завершения обоих. Те же две команды `java GradingPair one …` можно запустить в соседних терминалах, передав один и тот же абсолютный путь к выходному каталогу. `GradingPair` печатает PID запуска, имя Java-потока при записи каждой работы и сводку в режимах `sequential` и `threads`. Отчёт A содержит `A=2`, отчёт B — `B=1`. Порядок сообщений потоков `worker-1` и `worker-2` может меняться. [GradingPair.java](GradingPair.java)

## Потоки и синхронизация

```sh
java ThreadBasics
java CounterDemo race
java CounterDemo trace
java CounterDemo locked
java ServiceLimitDemo
java SingleSlotDemo
java DeadlockDemo
java DeadlockDemo fixed
```

- [ThreadBasics.java](ThreadBasics.java) показывает два возможных порядка средних строк. Первый прямой вызов выполняется в `main`, а `start()` запускает `worker-1`.
- [CounterDemo.java](CounterDemo.java) сравнивает обычную гонку, два чтения перед двумя записями и счётчик с одной блокировкой. Если в `race` получилось 200000, переключитесь на `trace`. Результат будет 1 из 2.
- [ServiceLimitDemo.java](ServiceLimitDemo.java) проверяет баланс двух разрешений после ошибки и отмены ожидающего запроса. [SingleSlotDemo.java](SingleSlotDemo.java) передаёт A и B потокам `worker-1` и `worker-2` через одну ячейку и закрывает приём. Порядок строк с A и B может меняться. Сообщение «worker-1 и worker-2 завершились» появляется после обеих.
- [DeadlockDemo.java](DeadlockDemo.java) ставит два платформенных daemon-потока в цикл ожидания блокировок буфера и статистики. Диагностика ограничена тремя секундами, затем JVM завершается. В режиме `fixed` оба потока выводят сводки и завершаются.

Для `CounterDemo` и `DeadlockDemo` обвязка задаёт требуемую очередь действий. Её API можно изучить на следующем занятии.

## Пакет побольше

[GradingBatch.java](GradingBatch.java) готовит 1000 временных файлов и проверяет их в одном потоке или в двух рабочих потоках.

```sh
java GradingBatch sequential
java GradingBatch parallel
```

Время зависит от диска, измеряемого этапа и прогрева JVM. Одиночная пара замеров годится для демонстрации поведения программы. Для вывода о скорости нужны повторные замеры.
