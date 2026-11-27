# Демонстрации к лекции 9

Исходники для запуска — [InviteNext.java](InviteNext.java), [ReadExport.java](ReadExport.java), [PreviewExport.java](PreviewExport.java) и [WaitingReport.java](WaitingReport.java). В каталоге `data` лежат [выгрузка заявок](data/registrations.txt) и [выгрузка без ожидающих](data/no-waiting.txt).

Нужен JDK 21. Выполняйте команды из каталога `resources/lectures/2026-fall/exceptions-io/demos` в репозитории курса. Относительный путь `data/registrations.txt` отсчитывается от рабочего каталога процесса. Команды рассчитаны на терминал с синтаксисом `sh`.

```sh
mkdir -p build
javac --release 21 -encoding UTF-8 -d build *.java
```

<a id="memory-queue"></a>

## Начало лекции. Очередь в памяти

```sh
java -cp build InviteNext Борис
java -cp build InviteNext
```

В первом запуске программа печатает `Приглашение: Борис` и `Команда обработана`. Во втором очередь пуста, поэтому метод выбрасывает `NoSuchElementException`. Обе инструкции печати пропускаются. Чтобы сравнить поведение с обработчиком, замените присваивание и обе строки печати в `main` на фрагмент `try/catch/finally` вместе с общей строкой после него. После перекомпиляции на пустой очереди увидите `Лист ожидания пуст`, `Попытка завершена` и `Команда обработана`.

## 1. Прочитать выгрузку и посмотреть на исключение

```sh
java -cp build ReadExport
java -cp build ReadExport data/missing.txt
```

Первый запуск печатает пять заявок. Во втором `ExportReadException` сообщает путь к выгрузке, а `Caused by` показывает исходное исключение. При отсутствующем файле на обычной локальной файловой системе это `NoSuchFileException`.

## 2. Прочитать начало выгрузки

```sh
java -cp build PreviewExport
```

На экране две строки с Анной и Борисом. `BufferedReader` закрывается при выходе из `try-with-resources`.

## 3. Посчитать заявки и сохранить отчёт

```sh
java -cp build WaitingReport data/registrations.txt build/report.txt
cat build/report.txt
java -cp build WaitingReport data/no-waiting.txt build/no-waiting-report.txt
cat build/no-waiting-report.txt
```

В первом отчёте `В листе ожидания: 2`, во втором `В листе ожидания: 0`. Пустая корректная выгрузка тоже даёт `0`.

```sh
: > build/empty.txt
java -cp build WaitingReport build/empty.txt build/empty-report.txt
cat build/empty-report.txt

printf 'WAITING \377\n' > build/broken.txt
java -cp build WaitingReport build/broken.txt build/broken-report.txt
java -cp build WaitingReport data/missing.txt build/missing-report.txt
java -cp build WaitingReport data/registrations.txt build/absent-dir/report.txt
```

В `broken.txt` после префикса есть байт `FF`, который недопустим в UTF-8. `Files.lines` открывает файл, а `filter(...).count()` при чтении получает `UncheckedIOException`. Во втором сценарии сбой возникает при открытии источника. В третьем подсчёт проходит, а запись завершается исключением, потому что родительский каталог отсутствует. При сбое чтения программа не начинает запись отчёта.
