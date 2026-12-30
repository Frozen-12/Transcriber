# Сравнение шумоподавления перед распознаванием

Отдельный эксперимент для Android 1.9.0. [Результаты и рекомендации](results.md).
Отдельно проверен [программный фильтр Android 15 (AOSP) на тех же файлах](aosp-results.md).
Скрипты запускаются вручную; в APK не входят ни тестовые данные, ни модели очистки.

## Повторить на Windows

Понадобятся Python 3.12, `curl`, окружение сборки Android и модели из раздела
[«Тесты на обычной JVM»](../../README.md#тесты-на-обычной-jvm). В `test.properties`
достаточно задать пути к моделям, препроцессору и DLL; `pcm.ru` и `pcm.en` здесь не нужны.
Используйте отдельный каталог для данных и отдельное виртуальное окружение Python.

```powershell
# Из каталога android/
$android = $PWD.Path
$bench = "$android/benchmarks/denoise"
$models = "C:/path/to/android-testdata"  # каталог с test.properties
$data = New-Item -ItemType Directory -Path "$env:TEMP/transcriber-denoise" -Force
Set-Location $data
python -m venv .venv
$py = "$($data.FullName)/.venv/Scripts/python.exe"
& $py -m pip install numpy==2.5.4 scipy==1.18.1 sherpa-onnx==2.0.4
& $py "$bench/fetch.py"
& $py "$bench/prepare.py" --workers 4
Set-Location $android
.\gradlew.bat -I benchmarks/denoise/bench.gradle :app:testDebugUnitTest --tests '*DenoiseBenchmark' `
  "-Dtranscriber.test.data=$models" "-Ddenoise.dir=$($data.FullName)/cases" --rerun --console=plain
Set-Location $data
& $py "$bench/score.py"
```

`fetch.py` пропускает существующие файлы. У архивов FLEURS скачивается только начало
(24 МиБ на язык, если сервер поддерживает Range). Этого хватает для выбранных фраз;
для полной распаковки эти части не предназначены. Обе модели проверяются по SHA-256.

`cases/input.tsv` содержит идентификаторы, условия и эталонный текст. `giga.tsv` и `tiny.tsv`
содержат расшифровки. `errors.csv` — количества ошибок по примерам, `summary.csv` — сводка,
`acoustics.csv` — SI-SDR по отношению к исходной речи после удаления постоянной составляющей
и медиана парных изменений SI-SDR в дБ (не разность двух медиан).
В итоговые таблицы не копируются аудио, модели и тексты. Результаты не следует смешивать
с другими прогонами: при изменении выборки или моделей начните с пустого каталога.

## Протокол

- Из FLEURS dev берутся первые разные по ID фразы длиной 4–10 с в порядке архива,
  по 8 записей на каждую метку FEMALE/MALE для русского и по 6 для английского.
  Это баланс записей по разметке корпуса, число уникальных дикторов не установлено.
- `clean` — исходная запись, у неё уже может быть собственный фон. `keys`, `rain`, `engine` —
  четыре записи ESC-50 каждого вида. Ресемплинг с 44,1 до 16 кГц полифазным фильтром;
  один фрагмент на пример, циклический сдвиг и повтор. Уровни +10 и 0 дБ задаются по RMS
  всей фразы вместе с паузами. Если пик превышает 0,99, снижается громкость всей смеси.
  `speech` — другая фраза того же языка из второй группы, +5 дБ в пользу целевой речи.
  Эталон в этом режиме содержит только основную фразу: это проверка помехи, а не стенограммы
  с разделением говорящих. `noise` объединяет только шесть вариантов с неречевым шумом.
- Один и тот же PCM16 подаётся без фильтра и через потоковый `OnlineSpeechDenoiser`
  (sherpa-onnx 2.0.4, один поток CPU, 16 кГц, блоки по 100 мс, `reset` и `flush` на фразу).
  При сравнении с исходной речью по максимуму взаимной корреляции для DPDFNet2 обнаружен
  сдвиг на 640 отсчётов. Перед подачей добавляется столько же нулей в конец, после `flush`
  первые 640 отсчётов удаляются. Для GTCRN сдвиг нулевой. Результат снова квантуется в PCM16.
- Kotlin-классы приложения вызываются на JVM: `GigaAmEngine` (GigaAM-v4 INT8 с Silero VAD)
  и `TinyAsrEngine` (Windows DLL, API v9, потоковая сессия через `LivePcmQueue`, блок 320 мс,
  `beam=4`, `lowCpu=true`, известный язык, итог после `finish`). При ускоренном воспроизведении
  увеличена только вместимость очереди. Системное шумоподавление Android не применяется.
- WER = сумма расстояний Левенштейна по словам / число эталонных слов, в процентах.
  CER — аналогично по символам без пробелов. Нормализация: NFKC, нижний регистр, ё→е,
  внутренние апострофы удаляются, дефисы и прочая пунктуация разделяют слова.
  Цифры не переводятся в слова. Пустая гипотеза учитывается как пропуск всей фразы.
  `lo_*`, `hi_*` — 2,5-й и 97,5-й процентили разницы WER с исходным сигналом в п.п.,
  5000 парных повторных выборок с возвращением по исходным записям внутри каждого языка.
  Все шумовые версии одной фразы остаются вместе. `better_*` / `worse_*` считают примеры с
  меньшим / большим числом ошибок в словах. Интервалы не учитывают смену набора шумов.

## Контроль Android

`DeviceCheck.java` для отдельной проверки фильтров на Android. Из `app/libs/sherpa-onnx-2.0.4.aar`
нужны `classes.jar` и `jni/x86_64/libsherpa-onnx-jni.so`. В отдельном каталоге с ними
задайте `$sdk`, `$tools` (build-tools), `$stdlib` (путь к `kotlin-stdlib-2.2.20.jar`).
Пример для тестового эмулятора x86_64, без установки APK и без доступа к микрофону:

```powershell
$jar = "$sdk/platforms/android-37.0/android.jar"
$adb = "$sdk/platform-tools/adb.exe"
$dst = "/data/local/tmp/transcriber_denoise_190"
javac --release 11 -cp "classes.jar;$jar" -d . "$bench/DeviceCheck.java"
& "$tools/d8.bat" --min-api 29 --lib $jar --output check.jar DeviceCheck.class classes.jar $stdlib
& $adb -s emulator-5554 shell mkdir $dst
& $adb -s emulator-5554 push check.jar jni/x86_64/libsherpa-onnx-jni.so `
  "$data/gtcrn_simple.onnx" "$data/dpdfnet2.onnx" "$dst/"
& $adb -s emulator-5554 push "$data/cases/006-raw.pcm" "$dst/input.pcm"
& $adb -s emulator-5554 shell "CLASSPATH=$dst/check.jar app_process -Djava.library.path=$dst /system/bin DeviceCheck $dst"
& $adb -s emulator-5554 pull "$dst/gtcrn.pcm" .
& $adb -s emulator-5554 pull "$dst/dpdfnet2.pcm" .
```

Сравните полученные файлы с `cases/006-{gtcrn,dpdfnet2}.pcm` как знаковые 16-битные
целые little-endian. RTF — время обработки, делённое на длительность звука, без загрузки модели.

## Дополнительный прогон AOSP Noise Suppression

Сначала выполните основной эксперимент. Контрольные гипотезы `raw` берутся из его
`giga.tsv` и `tiny.tsv`. В каталоге `$data/cases` должны оставаться те же входные PCM.
Нужны NDK, 7-Zip, тестовый эмулятор с Android 15 x86_64 и образ SDK
`system-images;android-35;default;x86_64` ревизии 2. Тест использует отдельную копию
`libaudiopreprocessing.so` из образа SDK. Сам образ и настройки Android не меняются.
Сборка приложения не использует этот код или извлечённую библиотеку.

```powershell
Set-Location $data
$sdk = "$env:LOCALAPPDATA/Android/Sdk"
$ndk = "$sdk/ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin"
$adb = "$sdk/platform-tools/adb.exe"
$dst = "/data/local/tmp/transcriber_aosp_190"
7z e "$sdk/system-images/android-35/default/x86_64/vendor.img" 'lib64\soundfx\libaudiopreprocessing.so'
if ((Get-FileHash libaudiopreprocessing.so).Hash -ne '454B726A3CCEE8CCDD5A19D1ED7ED3E6F1B030CF5E6CE9785DA9CACC5A1DACD6') {
    throw "Проверьте версию образа SDK"
}
& "$ndk/x86_64-linux-android35-clang.cmd" -Wall -Wextra -Werror -O2 "$bench/aosp_ns.c" -ldl -o aosp_ns
& $py "$bench/aosp.py" pack full.in
& $adb -s emulator-5554 shell mkdir $dst
& $adb -s emulator-5554 push aosp_ns libaudiopreprocessing.so full.in "$dst/"
& $adb -s emulator-5554 shell chmod 700 "$dst/aosp_ns"
& $adb -s emulator-5554 shell "$dst/aosp_ns" "$dst/libaudiopreprocessing.so" "$dst/full.in" "$dst/full.out"
& $adb -s emulator-5554 pull "$dst/full.out" .
& $py "$bench/aosp.py" unpack full.out
Set-Location $android
.\gradlew.bat -I benchmarks/denoise/bench.gradle :app:testDebugUnitTest --tests '*DenoiseBenchmark' `
  "-Dtranscriber.test.data=$models" "-Ddenoise.dir=$($data.FullName)/cases" `
  "-Ddenoise.aospOnly=true" --rerun --console=plain
Set-Location $data
& $py "$bench/score.py" --aosp
```

Для каждой записи создаётся отдельный экземпляр эффекта через API библиотеки AOSP.
`aosp_ns.c` проверяет тип, UUID и статусы команд, подаёт по 160 отсчётов (10 мс) и
добавляет нулевой блок в конце. `aosp.py` удаляет задержку 96 отсчётов, проверяет
размер и отклоняет пустые или идентичные входу результаты. Выходные файлы:
`cases/{giga,tiny}-aosp.tsv` и `cases/aosp-{summary,errors,acoustics}.csv`.
В `aosp-acoustics.csv` дополнительно измерены изменения уровня сигнала в дБ
на самых тихих 10% и самых громких 25% неперекрывающихся окон по 20 мс.
Окна выбираются по речи до наложения шума. Сравнивается средняя мощность на этих
же окнах в смеси с фильтром и без него, затем берётся медиана изменений по записям.

## Материалы

- [FLEURS, Conneau и др.](https://huggingface.co/datasets/google/fleurs) — CC BY 4.0, `ru_ru`, `en_us`.
- [ESC-50, Karol J. Piczak](https://github.com/karolpiczak/ESC-50) — CC BY-NC 3.0,
  [авторы отдельных записей](https://github.com/karolpiczak/ESC-50/blob/master/LICENSE).
  Здесь используются только для исследовательского сравнения. Идентификаторы в `prepare.py`.
- [GTCRN](https://github.com/Xiaobin-Rong/gtcrn) — MIT; [DPDFNet](https://github.com/ceva-ip/DPDFNet)
  — Apache 2.0 по лицензиям исходных репозиториев. [ONNX-файлы для sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx/releases/tag/speech-enhancement-models).
  Перед распространением весов в приложении нужно отдельно проверить условия для конкретных файлов.
