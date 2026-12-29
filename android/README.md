# Транскрибатор для Android

Аналог настольной программы для телефона: аудио и видео → текст **локально на устройстве**,
без интернета (кроме первой загрузки моделей). Две модели распознавания на выбор:

| Модель | Что это | Размер | Языки |
|---|---|---|---|
| **GigaAM-v4** | SaluteDevices / ai-sage, MIT. ONNX-экспорт `istupakov/gigaam-v4-onnx` (RNN-T с E2E-головой: пунктуация, регистр; INT8) + Silero VAD | ~240 МБ | русский, английский |
| **TinyASR** | Telegram Messenger / dkaraush, GPL-3.0. Движок `tinyasr` 0.1.0 (Zipformer2 INT4) через `libtinyasr.so` (JNA) | ~45 МБ | русский, английский, украинский (в «Авто» язык определяется tinylid) |

Обе модели работают на процессоре (CPU, без GPU/NNAPI). Модели скачиваются при первом
использовании в `filesDir/models` (или заранее — кнопкой «Скачать» в настройках).

## Возможности

- Выбор модели (GigaAM-v4 / TinyASR), языка (Русский / Авто / Английский) и формата вывода:
  `.srt` субтитры и `.txt` с таймкодами (структурированный) — как в настольной версии.
- Добавление файлов: кнопка «Выбрать файлы…» (системный выбор аудио/видео, несколько сразу)
  или «Поделиться» аудио/видео из любого приложения (галерея, диктофон, файловый менеджер…).
- Очередь: длительность, оценка времени (калибруется по реальной скорости устройства),
  прогресс по фразе, статусы, «Стоп после текущего», удаление, «Очистить готовые».
- Результаты сохраняются в общую папку **Загрузки/Transcriber** (`Download/Transcriber/`),
  открываются во встроенном просмотрщике, отправляются через «Поделиться».
- Тёмная тема в стиле настольной версии.

## Требования

- Android 10+ (API 29), arm64-v8a (или x86_64 — эмулятор).
- ~250 МБ свободного места для GigaAM-v4 или ~45 МБ для TinyASR; интернет — для первой загрузки модели.
- Форматы аудио/видео: всё, что декодирует система (mp3, m4a/aac, ogg/opus, flac, mp4, m4v, mov,
  3gp, webm, mkv и т.п. — берётся аудиодорожка) плюс WAV (собственный разбор PCM/float).

## Сборка

Нужны JDK 21, Android SDK (platform 37, build-tools 36.1.0, platform-tools) и Android NDK r29 —
только для пересборки `libtinyasr.so` (готовая библиотека уже лежит в `app/src/main/jniLibs/`).

```powershell
# 1. Пересобрать libtinyasr.so (нужен rustup с targets aarch64-linux-android, x86_64-linux-android и NDK)
rustup target add aarch64-linux-android x86_64-linux-android
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\rust\build-android.ps1

# 2. Собрать APK
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"   # или local.properties: sdk.dir=...
.\gradlew.bat :app:assembleDebug
# APK: app\build\outputs\apk\debug\app-debug.apk
```

`local.properties` (путь к SDK) в репозиторий не входит — создайте рядом с `settings.gradle`
или задайте переменную `ANDROID_HOME`.

## Тесты движков на обычной JVM

Ядро распознавания (`GigaAmEngine`, `TinyAsrEngine`, `PcmUtils`) не зависит от Android API,
поэтому проверяется юнит-тестами на JVM: GigaAM — через десктопный `onnxruntime`, TinyASR —
через Windows-DLL `vendor/tinyasr/tinyasr_dll.dll` (тот же C API v9, что и в `libtinyasr.so`).

Подготовьте каталог с `test.properties` (пути к моделям и PCM-файлам 16 кГц float32 LE):

```
gigaam.model.dir=<папка с config.json, v4_rnnt_encoder.int8.onnx, v4_rnnt_e2e_decoder.int8.onnx, v4_rnnt_e2e_joint.int8.onnx, v4_rnnt_e2e_vocab.txt>
gigaam.vad.dir=<папка с silero_vad.onnx>
preprocessor=<путь к android/app/src/main/assets/gigaam_v4.onnx>
tinyasr.lib.dir=<папка с tinyasr_dll.dll (vendor/tinyasr)>
tinyasr.model.dir=<папка с en-ru-uk.tzf, silero_vad.onnx, tinylid.bin, tinypar.tpar>
pcm.ru=<ru_video.f32>   # 16 кГц моно float32
pcm.en=<en_test.f32>
```

```powershell
.\gradlew.bat :app:testDebugUnitTest "-Dtranscriber.test.data=C:/путь/к/каталогу"
```

Без `test.properties` тесты движков пропускаются. Проверяется: распознавание русской и английской
речи GigaAM-v4 и TinyASR (текст и таймкоды совпадают с настольной версией/onnx-asr),
определение языка «Авто», ресемплер (48k/44.1k → 16k), разбор WAV, форматы `.txt`/`.srt`.

## Проверка на эмуляторе

Debug-APK проверен на эмуляторе Android 15 (x86_64, API 35):

- **GigaAM-v4**: скачивание модели (~240 МБ) с прогрессом → декодирование mp4 системным
  MediaCodec → распознавание русской речи → `Download/Transcriber/ru_video.txt`
  (`[0:00 – 0:01] Привет.` …) → просмотр результата в приложении.
- **TinyASR**: скачивание и распаковка модели (~45 МБ) → `libtinyasr.so` через JNA →
  английская речь в режиме «Авто» (язык определён tinylid) → `en_test.txt` и `en_test.srt`
  с теми же таймкодами, что и в настольной версии → «Поделиться» (FileProvider, системный
  Chooser).
- Выбор файлов через системный SAF-пикер (DocumentsUI), экран «Настройки» (размеры
  моделей, «Скачать»/«Удалить»).

Типичные скорости на эмуляторе (2–4 ядра x86_64): GigaAM-v4 ~3–5×, TinyASR ~10–12×
реального времени; на реальном arm64-телефоне — зависит от SoC.

## Как устроено

```
app/src/main/java/com/frozen12/transcriber/
  MainActivity.kt            Activity: выбор файлов (SAF), приём «Поделиться», Compose-UI
  ui/AppViewModel.kt         очередь, настройки, загрузка моделей, обработка (корутины, Dispatchers.IO)
  ui/TranscriberApp.kt       экраны: главный, результат, настройки (Material3, тёмная тема)
  ui/Theme.kt                палитра как в настольной версии
  engine/GigaAmEngine.kt     порт пайплайна onnx-asr: Silero VAD + сегментатор → препроцессор
                             gigaam_v4.onnx → энкодер → жадное RNN-T декодирование
  engine/TinyAsrEngine.kt    JNA-обёртка C API tinyasr (load/file_new/file_next…, tinylid для «Авто»)
  engine/ModelStore.kt       скачивание и распаковка моделей (Hugging Face / GitHub), повторы, прогресс
  engine/Formats.kt          .txt, структурированный .txt, .srt
  audio/AudioDecoder.kt      MediaExtractor + MediaCodec → PCM; WAV — свой парсер
  audio/PcmUtils.kt          потоковый ресемплер в 16 кГц (box для 48k/32k/8k, полифазный sinc для 44.1k)
  audio/WavParser.kt         WAV (PCM 8/16/24/32, float32, многоканальный → моно)
  export/ResultExporter.kt   сохранение в Download/Transcriber через MediaStore, «Поделиться» (FileProvider)
app/src/main/assets/gigaam_v4.onnx   лог-мел препроцессор GigaAM-v4 из onnx-asr (44 КБ)
app/src/main/jniLibs/{arm64-v8a,x86_64}/libtinyasr.so   движок TinyASR (Rust, C API v9)
rust/                        исходники обёртки libtinyasr.so и скрипт сборки под Android
```

Алгоритм GigaAM-v4 повторяет [onnx-asr](https://github.com/istupakov/onnx-asr) один в один
(те же параметры VAD-сегментатора, препроцессор, жадный декодер, словарь `v4_rnnt_e2e_vocab.txt`),
что подтверждается совпадением текста и таймкодов в тестах.

## Ограничения

- Распознавание идёт в корутине ViewModel, пока жив процесс приложения: для долгих записей
  не сворачивайте приложение и не давайте экрану гаснуть (фоновый сервис с уведомлением — в планах).
- Только процессор (CPU); GPU/NNAPI не используются.
- Скорость ориентировочная (12 потоков Ryzen 5 5600, desktop-JVM): GigaAM-v4 ~15–25×, TinyASR ~60–70×
  реального времени; на телефоне зависит от SoC (обычно в 2–4 раза медленнее).
- Лицензии движков: GigaAM-v4 — MIT, ONNX-экспорт onnx-asr — MIT, TinyASR — GPL-3.0-or-later
  (при распространении приложения с ним нужен открытый исходный код), Silero VAD — MIT.
