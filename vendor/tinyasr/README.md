# tinyasr — движок распознавания для Windows (DLL)

`tinyasr_dll.dll` — собраная под Windows x64 разделяемая библиотека с C API движка
[TinyASR](https://github.com/dkaraush/tinyasr) (Telegram Messenger): компактные
INT4-модели Zipformer2 + Silero VAD, распознавание на процессоре. Из неё Transcriber
берёт функции `tinyasr_*` и `tinylid_*` через `ctypes` (см. `tinyasr_engine.py`).

## Что внутри

- `tinyasr_dll.dll` — сама библиотека (только системные зависимости: KERNEL32, msvcrt, ntdll).
- `src/lib.rs`, `Cargo.toml` — обёртка-cdylib, через которую собирается DLL.
- `LICENSE-tinyasr-GPL-3.0.txt` — лицензия движка.

Движок и модели распространяются под **GPL-3.0-or-later**; исходный код движка открыт:
<https://github.com/dkaraush/tinyasr> (crate `tinyasr` 0.1.0 на crates.io).
Модели (`en-ru-uk.tzf`, `silero_vad.onnx`, `tinylid.bin`, `tinypar.tpar`) в репозиторий
не входят — программа скачивает их при первом использовании модели «TinyASR»
в `models/tinyasr/` рядом с `.exe` (около 40 МБ, сжатые `.gz`).

## Как пересобрать DLL

Нужен Rust (edition 2024; проверено на rustc 1.101) и целевая платформа
`x86_64-pc-windows-gnu` (самодостаточный линкер, Visual Studio не требуется):

```powershell
rustup default stable-x86_64-pc-windows-gnu
cd vendor\tinyasr
cargo build --release --target x86_64-pc-windows-gnu
copy target\x86_64-pc-windows-gnu\release\tinyasr_dll.dll tinyasr_dll.dll
```

Сборка занимает около минуты; внешних крейтов, кроме `tinyasr = "=0.1.0"`, нет.
Версия C API (`tinyasr_version()`) — 9; `tinyasr_engine.py` проверяет её при загрузке.
После пересборки DLL автоматически попадает в portable-сборку программы
(`Transcriber.spec` / команда из README с `--add-binary "vendor\tinyasr\tinyasr_dll.dll;."`).
