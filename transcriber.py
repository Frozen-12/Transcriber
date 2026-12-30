# Транскрибатор – быстрый перевод аудио/видео в текст (faster-whisper, GigaAM-v4, TinyASR).
# Выбор модели, файлы вручную или слежение за папкой, оценка времени,
# перенос исходника и результатов в папку проекта, трей, автозапуск.

import os, sys, json, re, time, threading, queue, shutil, ctypes, subprocess, traceback, uuid, hashlib
import urllib.request, urllib.error
from pathlib import Path

# В оконной сборке PyInstaller sys.stdout/sys.stderr = None, а tqdm (загрузка моделей
# huggingface_hub) вызывает file.write и падает. Подменяем на пустой поток.
if sys.stdout is None or sys.stderr is None:
    class _NullStream:
        encoding = "utf-8"

        def write(self, s):
            return len(s)

        def flush(self):
            pass

        def isatty(self):
            return False

        def fileno(self):
            raise OSError("no console")

    if sys.stdout is None:
        sys.stdout = _NullStream()
    if sys.stderr is None:
        sys.stderr = _NullStream()

IS_WIN = sys.platform.startswith("win")
IS_MAC = sys.platform == "darwin"

# ---------- пути и окружение ----------

def app_dir() -> Path:
    if getattr(sys, "frozen", False):
        if IS_MAC:
            # .app-бандл нельзя редактировать — конфиг и модели в Application Support
            d = Path.home() / "Library/Application Support/Transcriber"
            d.mkdir(parents=True, exist_ok=True)
            return d
        return Path(sys.executable).parent
    return Path(__file__).resolve().parent

BASE = app_dir()
MODELS_DIR = BASE / "models"
MODELS_DIR.mkdir(exist_ok=True)  # модели всегда рядом с программой (portable)
os.environ.setdefault("HF_HOME", str(MODELS_DIR))
os.environ.setdefault("HF_HUB_DISABLE_SYMLINKS_WARNING", "1")

CFG_PATH = BASE / "transcriber_config.json"
LOG_PATH = BASE / "transcriber.log"
PRIVATE_DIR = BASE / "private"
KEY_PATH = PRIVATE_DIR / "kimi_key"
GO_KEY_PATH = PRIVATE_DIR / "go_key"

def open_file(path):
    """Открыть файл штатным приложением ОС."""
    if IS_WIN:
        os.startfile(str(path))
    elif IS_MAC:
        subprocess.Popen(["open", str(path)])
    else:
        subprocess.Popen(["xdg-open", str(path)])

# ----- защищённое хранение ключа Kimi Code (отдельно от конфига) -----

def save_key(key: str):
    """Атомарно записать ключ; доступ только у текущего пользователя."""
    PRIVATE_DIR.mkdir(exist_ok=True)
    tmp = KEY_PATH.with_suffix(".tmp")
    tmp.write_text(key.strip(), encoding="utf-8")
    os.replace(tmp, KEY_PATH)
    try:  # доступ к ключу только у текущего пользователя
        if IS_WIN:
            subprocess.run(["icacls", str(KEY_PATH), "/inheritance:r", "/grant:r",
                            f"{os.environ.get('USERDOMAIN', '')}\\{os.environ.get('USERNAME', '')}:F"],
                           capture_output=True, creationflags=0x08000000)  # CREATE_NO_WINDOW
        else:
            os.chmod(KEY_PATH, 0o600)
    except Exception as e:
        log("права на ключ:", e)

def load_key() -> str:
    try:
        return KEY_PATH.read_text(encoding="utf-8").strip()
    except Exception:
        return ""

def delete_key():
    try:
        KEY_PATH.unlink(missing_ok=True)
    except Exception:
        pass

def migrate_key(cfg: dict):
    """Перенести ключ из старого конфига в защищённое хранилище."""
    old = (cfg.get("ai_key") or "").strip()
    if old:
        if not load_key():
            try:
                save_key(old)
            except Exception as e:
                log("миграция ключа:", e)
        cfg.pop("ai_key", None)
        try:
            CFG_PATH.write_text(json.dumps(cfg, ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:
            pass

MEDIA_EXT = {
    # аудио
    ".mp3", ".mp2", ".wav", ".m4a", ".m4b", ".aac", ".flac", ".ogg", ".opus",
    ".wma", ".aiff", ".aif", ".caf", ".amr", ".ac3", ".mka", ".wv", ".ape",
    # видео
    ".mp4", ".m4v", ".mkv", ".avi", ".mov", ".webm", ".wmv", ".asf", ".flv",
    ".f4v", ".mpg", ".mpeg", ".mpe", ".m2v", ".ts", ".mts", ".m2ts", ".m2t",
    ".3gp", ".3g2", ".vob", ".ogv", ".rm", ".rmvb", ".divx", ".dv", ".mxf",
}

MODEL_LIST = ["large-v3-turbo", "large-v3", "distil-large-v3", "medium", "small", "base", "tiny",
              "GigaAM-v4", "TinyASR"]
TINYASR_NAME = "TinyASR"   # лёгкая модель TinyASR (процессор, ~45 МБ; языки en/ru/uk)
GIGAAM_NAME = "GigaAM-v4"  # GigaAM-v4 (процессор, ~240 МБ; лучшая для русского языка)

def is_tinyasr(model_name) -> bool:
    return model_name == TINYASR_NAME

def is_gigaam(model_name) -> bool:
    return model_name == GIGAAM_NAME

def is_cpu_model(model_name) -> bool:
    """Модели, которые всегда работают на процессоре (TinyASR, GigaAM)."""
    return model_name in (TINYASR_NAME, GIGAAM_NAME)

# примерная скорость распознавания, «во сколько раз быстрее длительности записи»
# (после первого файла уточняется реальным замером на этом компьютере)
SPEED = {
    ("large-v3-turbo", "cuda"): 20.0, ("large-v3", "cuda"): 12.0,
    ("distil-large-v3", "cuda"): 28.0, ("medium", "cuda"): 45.0,
    ("small", "cuda"): 75.0, ("base", "cuda"): 130.0, ("tiny", "cuda"): 200.0,
    ("large-v3-turbo", "cpu"): 2.5, ("large-v3", "cpu"): 1.5,
    ("distil-large-v3", "cpu"): 3.0, ("medium", "cpu"): 5.0,
    ("small", "cpu"): 9.0, ("base", "cpu"): 15.0, ("tiny", "cpu"): 25.0,
    ("TinyASR", "cpu"): 50.0, ("GigaAM-v4", "cpu"): 20.0,
}
OVERHEAD_S = 4.0  # накладные расходы на файл (открытие, VAD и т.п.)

def log(*a):
    try:
        with open(LOG_PATH, "a", encoding="utf-8") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + " ".join(str(x) for x in a) + "\n")
    except Exception:
        pass

def add_cuda_dlls():
    """Подсказать Windows, где лежат pip-установленные DLL CUDA (cuBLAS, cuDNN)."""
    roots = []
    if getattr(sys, "frozen", False):
        roots.append(Path(getattr(sys, "_MEIPASS", BASE)))
        roots.append(BASE / "_internal")
    roots.append(Path(sys.prefix) / "Lib" / "site-packages")
    roots.append(BASE)
    for r in roots:
        nv = r / "nvidia"
        if not nv.is_dir():
            continue
        for sub in ("cublas", "cudnn", "cuda_runtime", "cuda_nvrtc"):
            d = nv / sub / "bin"
            if d.is_dir():
                os.environ["PATH"] = str(d) + os.pathsep + os.environ["PATH"]
                try:
                    os.add_dll_directory(str(d))
                except Exception:
                    pass

def cuda_available() -> bool:
    try:
        add_cuda_dlls()
        import ctranslate2
        return ctranslate2.get_cuda_device_count() > 0
    except Exception:
        return False

def enable_dpi_awareness():
    """Чёткие шрифты на мониторах с масштабированием (Windows)."""
    if not IS_WIN:
        return
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)  # PER_MONITOR_DPI_AWARE
    except Exception:
        try:
            ctypes.windll.user32.SetProcessDPIAware()
        except Exception:
            pass

def dark_titlebar(root):
    """Тёмный заголовок окна (Windows 10 1809+ / 11)."""
    if not IS_WIN:
        return
    try:
        root.update_idletasks()
        hwnd = ctypes.windll.user32.GetParent(root.winfo_id()) or root.winfo_id()
        val = ctypes.c_int(1)
        for attr in (20, 19):  # DWMWA_USE_IMMERSIVE_DARK_MODE
            ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, attr, ctypes.byref(val), 4)
    except Exception as e:
        log("titlebar:", e)

def autostart_link() -> Path:
    return Path(os.environ["APPDATA"]) / r"Microsoft\Windows\Start Menu\Programs\Startup\Transcriber.lnk"

def autostart_plist() -> Path:
    return Path.home() / "Library/LaunchAgents/ai.frozen12.transcriber.plist"

def autostart_enabled() -> bool:
    if IS_MAC:
        return autostart_plist().exists()
    try:
        return autostart_link().exists()
    except Exception:
        return False

def set_autostart(enable: bool):
    """Автозапуск: ярлык в Startup (Windows) или LaunchAgents (macOS)."""
    try:
        if IS_MAC:
            pl = autostart_plist()
            if enable:
                pl.parent.mkdir(parents=True, exist_ok=True)
                pl.write_text("""<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>Label</key><string>ai.frozen12.transcriber</string>
<key>ProgramArguments</key><array><string>{}</string></array>
<key>WorkingDirectory</key><string>{}</string>
<key>RunAtLoad</key><true/>
</dict></plist>
""".format(Path(sys.executable).resolve(), BASE), encoding="utf-8")
            else:
                pl.unlink(missing_ok=True)
            return
        lnk = autostart_link()
        if enable:
            target = str(Path(sys.executable).resolve())
            ps = ("$s=New-Object -ComObject WScript.Shell;"
                  f"$l=$s.CreateShortcut('{lnk}');$l.TargetPath='{target}';"
                  f"$l.WorkingDirectory='{BASE}';$l.Description='Транскрибатор';$l.Save()")
            subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True)
        else:
            lnk.unlink(missing_ok=True)
    except Exception as e:
        log("автозапуск:", e)

# ----- Unicode drag&drop для Tk (Windows) -----
# У каждого Tk-виджета свой HWND; Explorer отправляет WM_DROPFILES окну под
# курсором. Штатный windnd читает ANSI-имена (ломает кириллицу), поэтому
# регистрируем свой WndProc и читаем DragQueryFileW.

_DROP_HOOKS = []   # (hwnd, old_proc, new_proc) — держим ссылки, иначе ctypes освободит callback
_DROP_HWNDS = set()
_DROP_QUEUE = queue.Queue()   # пути из WM_DROPFILES ждут разбора в главном потоке Tk

def drain_dropped_files():
    """Забрать пути, принесённые drag&drop. Вызывать только из главного потока Tk."""
    out = []
    while True:
        try:
            out.append(_DROP_QUEUE.get_nowait())
        except queue.Empty:
            return out

def hook_dropfiles_unicode(widget):
    """Разрешить перетаскивание файлов на виджет; пути попадают в _DROP_QUEUE."""
    if not IS_WIN:
        return False
    from ctypes import wintypes
    try:
        hwnd = int(widget.winfo_id())
    except Exception:
        return False
    if hwnd in _DROP_HWNDS:
        return True
    WM_DROPFILES = 0x0233
    GWL_WNDPROC = -4
    user32 = ctypes.windll.user32
    shell32 = ctypes.windll.shell32
    WNDPROC = ctypes.WINFUNCTYPE(ctypes.c_ssize_t, wintypes.HWND, wintypes.UINT,
                                 wintypes.WPARAM, wintypes.LPARAM)
    user32.GetWindowLongPtrW.restype = ctypes.c_void_p
    user32.GetWindowLongPtrW.argtypes = [wintypes.HWND, ctypes.c_int]
    user32.SetWindowLongPtrW.restype = ctypes.c_void_p
    user32.SetWindowLongPtrW.argtypes = [wintypes.HWND, ctypes.c_int, ctypes.c_void_p]
    user32.CallWindowProcW.restype = ctypes.c_ssize_t
    user32.CallWindowProcW.argtypes = [ctypes.c_void_p, wintypes.HWND, wintypes.UINT,
                                       wintypes.WPARAM, wintypes.LPARAM]
    shell32.DragQueryFileW.restype = wintypes.UINT
    shell32.DragQueryFileW.argtypes = [wintypes.HANDLE, wintypes.UINT,
                                       wintypes.LPWSTR, wintypes.UINT]
    shell32.DragFinish.argtypes = [wintypes.HANDLE]
    shell32.DragAcceptFiles.argtypes = [wintypes.HWND, wintypes.BOOL]

    old_proc = user32.GetWindowLongPtrW(hwnd, GWL_WNDPROC)

    def wndproc(h, msg, wp, lp):
        if msg == WM_DROPFILES:
            hdrop = wintypes.HANDLE(wp)
            try:
                count = shell32.DragQueryFileW(hdrop, 0xFFFFFFFF, None, 0)
                files = []
                for i in range(count):
                    n = shell32.DragQueryFileW(hdrop, i, None, 0)
                    if not n:
                        continue
                    buf = ctypes.create_unicode_buffer(n + 1)
                    shell32.DragQueryFileW(hdrop, i, buf, n + 1)
                    files.append(buf.value)
            except Exception as e:
                log("drag&drop чтение:", e)
                files = []
            finally:
                shell32.DragFinish(hdrop)
            if files:
                # Внутри WndProc нельзя обращаться к Tk/Tcl: Проводник присылает
                # WM_DROPFILES, пока Tk ждёт сообщения, и повторный вход в Tcl
                # роняет процесс (0xc0000409). Поэтому только кладём пути в
                # очередь — разберёт её poll() в главном потоке.
                try:
                    _DROP_QUEUE.put(files)
                except Exception as e:
                    log("drag&drop очередь:", e)
        return user32.CallWindowProcW(old_proc, h, msg, wp, lp)

    proc = WNDPROC(wndproc)
    user32.SetWindowLongPtrW(hwnd, GWL_WNDPROC, ctypes.cast(proc, ctypes.c_void_p))
    shell32.DragAcceptFiles(hwnd, True)
    _DROP_HOOKS.append((hwnd, old_proc, proc))
    _DROP_HWNDS.add(hwnd)
    return True

def hook_dropfiles_tree(widget):
    """Повесить приём файлов на виджет и всех его потомков."""
    if not IS_WIN:
        return
    def hook_all(w):
        try:
            hook_dropfiles_unicode(w)
        except Exception as e:
            log("drag&drop hook:", w, e)
        try:
            children = w.winfo_children()
        except Exception:
            children = []
        for child in children:
            hook_all(child)
    hook_all(widget)

def probe_duration(path: Path):
    """Длительность файла в секундах через PyAV (ffmpeg не нужен)."""
    try:
        import av
        c = av.open(str(path))
        try:
            if c.duration:
                return c.duration / 1_000_000.0
        finally:
            c.close()
    except Exception as e:
        log("длительность не определена:", path.name, e)
    return None

def fmt_time(sec) -> str:
    if sec is None:
        return "—"
    sec = max(0, int(round(sec)))
    h, sec = divmod(sec, 3600)
    m, s = divmod(sec, 60)
    if h:
        return f"{h} ч {m:02d} мин"
    if m:
        return f"{m} мин {s:02d} с"
    return f"{s} с"

def fmt_dur(sec) -> str:
    if sec is None:
        return "?"
    m, s = divmod(int(round(sec)), 60)
    h, m = divmod(m, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"

def srt_ts(t: float) -> str:
    ms = int(round(t * 1000))
    h, ms = divmod(ms, 3600000)
    m, ms = divmod(ms, 60000)
    s, ms = divmod(ms, 1000)
    return f"{h:02d}:{m:02d}:{s:02d},{ms:03d}"


class ProcessingStopped(Exception):
    """Обработка остановлена пользователем («Остановить обработку»)."""


def speaker_label(spk) -> str:
    return f"Участник {spk + 1}" if spk is not None else ""


def _seg_texts(segs):
    """Нормализовать фразы: [(start, end, text, speaker|None)]."""
    out = []
    for s in segs:
        a, b, t = s[0], s[1], s[2]
        spk = s[3] if len(s) > 3 else None
        out.append((a, b, " ".join(str(t).split()), spk))
    return out


def format_segments_plain(segs) -> str:
    """Обычный текст. Если есть участники — реплики подряд идущих фраз одного
    участника склеиваются в строку «Участник N: …»."""
    items = _seg_texts(segs)
    has_spk = any(s[3] is not None for s in items)
    if not has_spk:
        return " ".join(s[2] for s in items if s[2]).strip()
    lines, cur_spk, cur = [], object(), []
    for a, b, t, spk in items:
        if not t:
            continue
        if spk != cur_spk:
            if cur:
                lines.append((speaker_label(cur_spk) + ": " if cur_spk is not None else "") + " ".join(cur))
            cur_spk, cur = spk, [t]
        else:
            cur.append(t)
    if cur:
        lines.append((speaker_label(cur_spk) + ": " if cur_spk is not None else "") + " ".join(cur))
    return "\n".join(lines)


def format_segments_structured(segs) -> str:
    items = _seg_texts(segs)
    lines = []
    for a, b, t, spk in items:
        if not t:
            continue
        pref = (speaker_label(spk) + ": ") if spk is not None else ""
        lines.append(f"[{fmt_dur(a)} – {fmt_dur(b)}] {pref}{t}")
    return "\n".join(lines)


def format_segments_srt(segs) -> str:
    items = _seg_texts(segs)
    out, idx = [], 1
    for a, b, t, spk in items:
        if not t:
            continue
        pref = (speaker_label(spk) + ": ") if spk is not None else ""
        out.append(f"{idx}\n{srt_ts(a)} --> {srt_ts(b)}\n{pref}{t}\n")
        idx += 1
    return "\n".join(out)


# ----- краткая тема встречи из ответа ИИ (добавляется в имена файлов) -----

TOPIC_INSTRUCTION = (
    "Дополнительно к конспекту: в самом начале ответа отдельной строкой напиши "
    "«Тема: <краткая тема встречи, 2–6 слов, без кавычек и точки в конце>», затем пустую строку и сам конспект. "
    "Если в тексте есть реплики «Участник 1», «Участник 2» и т.п., перечисли в конспекте участников и их вероятные роли."
)
_TOPIC_RE = re.compile(r"^\s*[*#>_`]*\s*(?:тема(?:\s+встречи)?|topic)\s*[*_`]*\s*[:\-—]\s*(.+?)\s*$", re.I)
_TOPIC_FALLBACK_RE = re.compile(r"(?i)^\s*[*#>_`]*\s*(?:тема(?:\s+встречи)?|topic)\s*[*_`]*\s*[:\-—]\s*")


def sanitize_topic(raw: str) -> str:
    """Краткая тема, пригодная для имени файла (Windows/Android)."""
    s = str(raw or "").strip()
    s = re.sub(r"[*#`]+", "", s)
    s = s.strip(" \t\r\n\"'«»„“”„.-—–:;,")
    s = re.sub(r"[\\/:*?\"<>|\r\n\t]+", " ", s)
    s = re.sub(r"\s+", " ", s).strip(" .-—–")
    if len(s) > 60:
        s = s[:60]
        if " " in s:
            s = s.rsplit(" ", 1)[0]
        s = s.rstrip(" .-—–")
    return s


def _fallback_topic(body: str) -> str:
    for line in str(body or "").splitlines():
        line = re.sub(r"^\s*[-•*\d.)]+\s*", "", line).strip()
        if not line:
            continue
        line = re.split(r"(?<=[.!?])\s", line, maxsplit=1)[0]
        words = line.split()[:10]
        return sanitize_topic(" ".join(words))
    return ""


def split_ai_topic(text: str) -> tuple:
    """Ответ ИИ -> (тема, текст конспекта без строки «Тема: …»). Тема всегда непустая,
    если ответ непустой (запасной вариант — первая фраза конспекта)."""
    raw = str(text or "").replace("\r\n", "\n").replace("\r", "\n")
    lines = raw.split("\n")
    topic = ""
    out_lines = []
    removed = False
    non_empty_seen = 0
    for i, line in enumerate(lines):
        if not removed and non_empty_seen < 6:
            m = _TOPIC_RE.match(line)
            if m:
                topic = sanitize_topic(m.group(1))
                removed = True
                continue
        if line.strip():
            non_empty_seen += 1
        out_lines.append(line)
    body = "\n".join(out_lines).strip()
    # на случай «Тема: …» без переноса строки в начале
    if not topic and body:
        body2 = _TOPIC_FALLBACK_RE.sub("", body, count=1).strip()
        if body2 != body:
            first, _, rest = body2.partition("\n")
            topic = sanitize_topic(first)
            body = rest.strip()
    if not topic:
        topic = _fallback_topic(body)
    return topic, body


def ai_prompt_with_topic(prompt: str) -> str:
    p = (prompt or "").strip()
    return (p + "\n\n" + TOPIC_INSTRUCTION) if p else TOPIC_INSTRUCTION


# ----- готовые шаблоны промпта для ИИ-конспекта -----
# (id, название, подсказка, текст промпта); тексты совпадают с Android-версией (PromptTemplates.kt)

AI_PROMPT_STYLE_TAIL = (
    "Отвечай по-русски. Не используй в выводе разделители \"*\", \"|\", \"#\". "
    "Используй простые текстовые подзаголовки с двоеточием, без ## и ###."
)

DEFAULT_AI_PROMPT = (
    "Сделай структурированный конспект: основные тезисы, принятые решения, "
    "поручения с ответственными. " + AI_PROMPT_STYLE_TAIL
)

AI_PROMPT_TEMPLATES = [
    (
        "universal",
        "Универсальный конспект",
        "Основные тезисы, решения и поручения — подходит для большинства записей.",
        DEFAULT_AI_PROMPT,
    ),
    (
        "protocol",
        "Протокол заседания",
        "Официальный протокол для госорганов и совещаний: повестка дня, присутствовали, "
        "слушали, постановили, поручения с ответственными и сроками.",
        "Составь классический протокол заседания (совещания) в официально-деловом стиле, "
        "от третьего лица, без разговорных выражений. Структура: Повестка дня: вопросы, "
        "которые рассматривались; Присутствовали: перечисли участников (по именам из текста "
        "или «Участник 1», «Участник 2»…), без домыслов; Слушали: по каждому вопросу — суть "
        "доклада и основные выступления; Постановили (решили): чёткие решения по пунктам; "
        "Поручения: что сделать — ответственный (если назван) — срок (если назван). "
        "Не добавляй сведения, которых нет в тексте; если ответственный или срок не названы, "
        "так и укажи. " + AI_PROMPT_STYLE_TAIL,
    ),
    (
        "followup",
        "Корпоративный фоллоу-ап",
        "Короткие итоги встречи для команды или клиента: договорённости, задачи, риски, "
        "следующие шаги.",
        "Составь короткий корпоративный фоллоу-ап после встречи или созвона. Структура: "
        "Итог встречи: 2–4 предложения о главном; Ключевые договорённости: список; Задачи: "
        "что сделать — ответственный (если назван) — срок (если назван); Открытые вопросы "
        "и риски: что осталось нерешённым; Следующие шаги: 2–5 пунктов. Пиши деловым, но "
        "живым языком, короткими пунктами, пригодными для письма команде или клиенту. "
        "Не выдумывай ответственных, сроки и факты. " + AI_PROMPT_STYLE_TAIL,
    ),
    (
        "dialogue",
        "Разговор собеседников",
        "Для беседы нескольких человек: участники и их позиции, темы, мнения, итог — "
        "без официоза и лишних поручений.",
        "Это запись разговора нескольких собеседников. Составь понятный конспект разговора. "
        "Структура: Участники и их позиции: кто участвовал и какую роль играл в разговоре "
        "(по репликам «Участник 1», «Участник 2»… или по смыслу); Темы разговора: по каждой "
        "теме — краткая суть обсуждения и к чему пришли; Мнения и договорённости: кто что "
        "предложил, с чем согласились или поспорили; Итог: 2–3 предложения. Не превращай "
        "разговор в официальный протокол и не придумывай поручений, которых не было. "
        "Передавай смысл своими словами без дословной стенограммы. " + AI_PROMPT_STYLE_TAIL,
    ),
    (
        "boss",
        "Разговор с руководителем",
        "Поручения руководителя, приоритеты, замечания и следующие шаги сотрудника.",
        "Составь выжимку разговора сотрудника с руководителем. Структура: Поручения: "
        "список «что нужно сделать — срок (если назван) — подробности», максимально точно "
        "и без домыслов; Договорённости и приоритеты: о чём договорились, что важно и что "
        "отложено; Замечания и риски: на что руководитель обратил внимание; Открытые вопросы: "
        "что осталось неясным; Следующие шаги сотрудника: что сделать первым. Пиши кратко "
        "и по делу, от лица сотрудника, который получил поручения. " + AI_PROMPT_STYLE_TAIL,
    ),
    (
        "client",
        "Переговоры с клиентом",
        "Потребности клиента, обсуждение условий, возражения, договорённости и следующие шаги.",
        "Составь итоги встречи или переговоров с клиентом (партнёром). Структура: Запрос "
        "и потребности клиента; Что обсуждали: предложение, условия, сроки и цены — только "
        "названные в тексте; Возражения и сомнения клиента; Договорённости; Следующие шаги "
        "и ответственные; Риски и открытые вопросы. Пиши кратко и предметно, не придумывай "
        "цифры, даты и обещания. " + AI_PROMPT_STYLE_TAIL,
    ),
    (
        "lecture",
        "Лекция или выступление",
        "План, ключевые тезисы, термины, примеры и выводы выступления.",
        "Составь конспект лекции или выступления. Структура: Тема и главная мысль; План "
        "выступления: основные блоки; Ключевые тезисы: по пунктам с короткими пояснениями; "
        "Термины и определения: важные понятия; Примеры: приведённые в выступлении; Выводы "
        "и рекомендации; Вопросы и ответы: если обсуждались. Сохраняй логику изложения, "
        "сокращай воду и не добавляй факты от себя. " + AI_PROMPT_STYLE_TAIL,
    ),
    (
        "tasks",
        "Только поручения и задачи",
        "Без пересказа разговора: список задач с ответственными и сроками, договорённости, "
        "контрольные точки.",
        "Выдели из разговора только поручения, задачи и договорённости — без пересказа "
        "всего разговора. Структура: Поручения и задачи: список «что сделать — ответственный "
        "(если назван) — срок (если назван) — контекст/детали»; Договорённости: о чём именно "
        "договорились; Сроки и контрольные точки: все упомянутые даты и дедлайны; Открытые "
        "вопросы: что требует уточнения. Если поручений и задач нет, так и напиши. "
        "Не придумывай задачи, ответственных и сроки. " + AI_PROMPT_STYLE_TAIL,
    ),
]
AI_PROMPT_CUSTOM_LABEL = "Свой промпт"


def ai_prompt_template_by_id(tid):
    for t in AI_PROMPT_TEMPLATES:
        if t[0] == tid:
            return t
    return None


def ai_prompt_template_id_for(prompt):
    """id шаблона, текст которого совпадает с промптом, иначе 'custom'."""
    p = str(prompt or "").strip()
    for t in AI_PROMPT_TEMPLATES:
        if t[3].strip() == p:
            return t[0]
    return "custom"


def resolve_ai_template(saved_id, prompt):
    """Восстановить выбранный шаблон: сохранённый 'custom' остаётся 'custom', иначе
    проверяем совпадение текста с шаблоном и при расхождении ищем совпадение."""
    if saved_id == "custom":
        return "custom"
    p = str(prompt or "").strip()
    t = ai_prompt_template_by_id(saved_id)
    if t and t[3].strip() == p:
        return t[0]
    return ai_prompt_template_id_for(p)


def move_to_project(paths, project_dir):
    """Перенести файлы в папку проекта.
    Возвращает ({старый путь: новый путь}, [(путь, ошибка), ...]).
    Один занятый/недоступный файл не срывает перенос остальных."""
    dst_dir = Path(project_dir)
    dst_dir.mkdir(parents=True, exist_ok=True)
    moved, errors = {}, []
    for p in paths:
        p = Path(p)
        if not p.exists():
            continue
        dst = dst_dir / p.name
        try:
            if dst.exists() and os.path.samefile(p, dst):
                moved[str(p)] = str(dst)  # уже в этой папке — не плодим копии с «_1»
                continue
        except OSError:
            pass
        if dst.exists():
            n = 1
            while (dst_dir / f"{p.stem}_{n}{p.suffix}").exists():
                n += 1
            dst = dst_dir / f"{p.stem}_{n}{p.suffix}"
        try:
            shutil.move(str(p), str(dst))
        except Exception as e:
            errors.append((str(p), str(e)))
            continue
        moved[str(p)] = str(dst)
    return moved, errors

GO_MODELS_URL = "https://opencode.ai/inference/go/v1/models"
GO_MODELS_DEFAULT = ["qwen3.8-flash", "deepseek-v4.1-flash", "glm-5.3-flash",
                     "kimi-k3", "kimi-k2.7-code", "minimax-m3.1-flash", "hy3"]

def save_go_key(key: str):
    """Ключ подписки OpenCode Go — в защищённое хранилище; в конфиг и логи не попадает."""
    PRIVATE_DIR.mkdir(exist_ok=True)
    tmp = GO_KEY_PATH.with_suffix(".tmp")
    tmp.write_text(key.strip(), encoding="utf-8")
    os.replace(tmp, GO_KEY_PATH)
    try:
        if IS_WIN:
            subprocess.run(["icacls", str(GO_KEY_PATH), "/inheritance:r", "/grant:r",
                            f"{os.environ.get('USERDOMAIN', '')}\\{os.environ.get('USERNAME', '')}:F"],
                           capture_output=True, creationflags=0x08000000)
        else:
            os.chmod(GO_KEY_PATH, 0o600)
    except Exception as e:
        log("права на ключ Go:", e)

def load_go_key() -> str:
    try:
        return GO_KEY_PATH.read_text(encoding="utf-8").strip()
    except Exception:
        return ""

def delete_go_key():
    try:
        GO_KEY_PATH.unlink(missing_ok=True)
    except Exception:
        pass

def go_fetch_catalog(key: str):
    """Список моделей подписки Go с уровнями рассуждения.
    Возвращает [{"id": "...", "efforts": ["low", ...]}]. Требует собственный User-Agent (models.dev отдаёт 403 без него)."""
    import urllib.request
    import urllib.error
    hdr = {"User-Agent": "Transcriber/1.2 (+https://github.com/Frozen-12/Transcriber)"}
    if key:
        hdr["Authorization"] = "Bearer " + key
    try:
        r = urllib.request.Request(GO_MODELS_URL, headers=hdr)
        with urllib.request.urlopen(r, timeout=45) as resp:
            data = json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        if e.code in (401, 403):
            raise RuntimeError("ключ OpenCode Go не принят каталогом (" + str(e.code) + ")")
        raise RuntimeError("каталог моделей недоступен (" + str(e.code) + ")")
    except Exception as e:
        raise RuntimeError("нет доступа к списку моделей: " + str(e)[:100])
    items = data.get("data", data) if isinstance(data, dict) else data
    out = []
    for m in items if isinstance(items, list) else []:
        if not isinstance(m, dict) or not m.get("id"):
            continue
        efforts = []
        caps = m.get("capabilities") or {}
        rea = caps.get("reasoning") or {}
        eff = rea.get("effort")
        if isinstance(eff, list):
            efforts = [str(x) for x in eff]
        elif isinstance(eff, dict):
            vals = eff.get("values") or eff.get("levels") or []
            efforts = [str(x) for x in vals if isinstance(vals, list)]
        out.append({"id": str(m["id"]), "efforts": efforts})
    return out or [{"id": x, "efforts": []} for x in GO_MODELS_DEFAULT]

def _go_error_map(err):
    """Ответ OpenCode Go с ошибкой → человекочитаемая причина."""
    et = str(err.get("type") or "")
    status = err.get("status")
    msg = str(err.get("message") or "")
    low = (et + " " + msg).lower()
    if status == 401 or "auth" in low or "credential" in low:
        return "ключ отклонён (401) — проверьте ключ OpenCode Go в opencode.ai/console"
    if status == 402 or "payment" in low or "subscription" in low:
        return "нет доступа по подписке (402) — проверьте тариф Go в opencode.ai/console"
    if status == 403 or "region" in low:
        return "доступ запрещён (403) — модель недоступна для вашего региона/настроек приватности"
    if status == 429 or "quota" in low or "usage limit" in low or "allowance" in low:
        return "лимит тарифа исчерпан (429) — см. Usage в opencode.ai/console"
    if "unavailable" in low or "not found" in low:
        return "модель недоступна — выберите другую из списка"
    return "ошибка OpenCode Go: " + (msg or et or "неизвестно")[:160]

GO_API_URL = "https://opencode.ai/inference/go/openai/v1/chat/completions"
GO_UA = "Transcriber/1.4 (+https://github.com/Frozen-12/Transcriber)"

def _go_http_error(status: int, raw: bytes) -> RuntimeError:
    """HTTP-ошибка OpenCode Go → понятная причина."""
    data = None
    try:
        data = json.loads(raw.decode("utf-8", "replace"))
    except Exception:
        pass
    err = {}
    if isinstance(data, dict):
        err = data.get("error") if isinstance(data.get("error"), dict) else data
        if not err.get("message") and data.get("message"):
            err["message"] = data["message"]
    msg = str((err or {}).get("message") or raw[:200].decode("utf-8", "replace"))
    return RuntimeError(_go_error_map({"type": (err or {}).get("type") or "",
                                       "status": status, "message": msg}))

def run_opencode_go(model_id: str, effort: str, prompt: str, text: str, timeout=1800):
    """Один вызов OpenCode Go напрямую по API-ключу (OpenAI-совместимый endpoint).
    CLI не требуется. Возвращает текст конспекта."""
    key = load_go_key()
    if not key:
        raise RuntimeError("ключ OpenCode Go не задан (Настройки → OpenCode Go)")
    mid = (model_id or "").strip() or "qwen3.8-flash"
    if "/" in mid:
        mid = mid.split("/", 1)[1]  # на случай opencode-go/model или provider/model
    if "#" in mid:
        mid, embedded_effort = mid.split("#", 1)
        effort = effort or embedded_effort
    body_text = (prompt + "\n\n" + text) if prompt else text
    payload = {
        "model": mid,
        "messages": [{"role": "user", "content": body_text}],
        "stream": False,
        "max_tokens": 8192,
    }
    if effort:
        payload["reasoning_effort"] = effort
    req = urllib.request.Request(
        GO_API_URL,
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        method="POST",
        headers={
            "Authorization": "Bearer " + key,
            "Content-Type": "application/json",
            "User-Agent": GO_UA,
            # OpenCode Go просит стабильный идентификатор разговора для маршрутизации
            "x-opencode-session": uuid.uuid4().hex,
        })
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
    except urllib.error.HTTPError as e:
        raise _go_http_error(e.code, e.read()) from None
    except TimeoutError:
        raise RuntimeError("OpenCode Go не ответил за " + str(timeout // 60) + " минут") from None
    except Exception as e:
        raise RuntimeError("нет связи с OpenCode Go: " + str(e)[:160]) from None
    try:
        reply = json.loads(raw.decode("utf-8", "replace"))
    except Exception:
        raise RuntimeError("неожиданный ответ OpenCode Go") from None
    choices = reply.get("choices") if isinstance(reply, dict) else None
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], dict):
        raise RuntimeError("OpenCode Go вернул ответ без текста")
    message = choices[0].get("message") or {}
    content = message.get("content")
    if isinstance(content, list):  # часть провайдеров отдаёт массив частей
        content = "".join(str(c.get("text") or "") for c in content if isinstance(c, dict))
    out = content.strip() if isinstance(content, str) else ""
    if not out:
        raise RuntimeError("пустой ответ модели OpenCode Go")
    usage = reply.get("usage") or {}
    details = usage.get("completion_tokens_details") or {}
    log("go usage:", usage.get("prompt_tokens"), "->", usage.get("completion_tokens"),
        "reasoning:", details.get("reasoning_tokens"), "модель:", mid)
    return out

def run_ai(command: str, prompt: str, text: str):
    """Отправить промпт + текст команде через stdin, вернуть ответ или None."""
    try:
        proc = subprocess.run(command, input=(prompt + "\n\n" + text) if prompt else text,
                              shell=True, capture_output=True, timeout=900,
                              encoding="utf-8", errors="replace")
        out = (proc.stdout or "").strip()
        if proc.returncode != 0:
            log("ИИ-команда завершилась с кодом", proc.returncode, (proc.stderr or "")[:500])
        return out or None
    except Exception as e:
        log("ИИ-обработка:", e)
        return None

def find_opencode_cli() -> str:
    """Полный путь к opencode CLI, если установлен (desktop-версия не добавляет его в PATH)."""
    cands = []
    if IS_WIN:
        local = Path(os.environ.get("LOCALAPPDATA", ""))
        cands.append(local / r"Programs\ai.opencode.desktop\resources\opencode-cli.exe")
        cands.append(local / r"Programs\OpenCode\resources\opencode-cli.exe")
    else:
        cands.append(Path("/usr/local/bin/opencode"))
        cands.append(Path.home() / ".opencode/bin/opencode")
        cands.append(Path.home() / ".local/bin/opencode")
    for p in cands:
        try:
            if p.is_file():
                return str(p)
        except OSError:
            pass
    for name in ("opencode-cli.exe", "opencode"):
        found = shutil.which(name)
        if found:
            return found
    return ""

def run_opencode(cli_path: str, model: str, prompt: str, text: str):
    """Свежая сессия OpenCode на вызов: CLI читает stdin и печатает ответ в stdout."""
    cmd = [cli_path, "run", "--auto", "--title", "Транскрибатор", "--format", "default"]
    if model.strip():
        cmd += ["--model", model.strip()]
    try:
        proc = subprocess.run(cmd, input=(prompt + "\n\n" + text) if prompt else text,
                              capture_output=True, timeout=1800,
                              encoding="utf-8", errors="replace")
        out = (proc.stdout or "").strip()
        if proc.returncode != 0:
            log("OpenCode завершился с кодом", proc.returncode, (proc.stderr or "")[:500])
        return out or None
    except Exception as e:
        log("OpenCode-обработка:", e)
        return None

def run_opencode_server(base_url: str, key: str, model_spec: str, prompt: str, text: str):
    """Конспект через OpenCode Server API: свежая сессия, prompt, опрос ответа.
    model_spec вида provider/model[#variant]; пусто = модель по умолчанию сервера.
    Возвращает текст ответа или None."""
    import urllib.request
    import urllib.error
    base = base_url.strip().rstrip("/")
    if not base.startswith("http"):
        base = "http://" + base
    hdr = {"Content-Type": "application/json"}
    if key:
        import base64
        tok = base64.b64encode(("opencode:" + key).encode("utf-8")).decode()
        hdr["Authorization"] = "Basic " + tok

    def req(method, path, body=None, timeout=60):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        r = urllib.request.Request(base + path, data=data, method=method, headers=hdr)
        with urllib.request.urlopen(r, timeout=timeout) as resp:
            raw = resp.read()
            return json.loads(raw) if raw else None

    def unwrap(x):
        return x.get("data", x) if isinstance(x, dict) else x

    try:
        sid = unwrap(req("POST", "/api/session", {"title": "Транскрибатор"})).get("id")
        if not sid:
            raise RuntimeError("сервер не вернул id сессии")
        if model_spec.strip():
            spec = model_spec.strip()
            provider_id, model_id = spec.split("/", 1) if "/" in spec else ("", spec)
            model_id, variant = model_id.split("#", 1) if "#" in model_id else (model_id, "")
            ref = {"id": model_id}
            if provider_id:
                ref["providerID"] = provider_id
            if variant:
                ref["variant"] = variant
            try:
                req("POST", "/api/session/" + sid + "/model", {"model": ref})
            except Exception as e:
                log("OpenCode server: смена модели не удалась:", e)
        full_text = (prompt + "\n\n" + text) if prompt else text
        req("POST", "/api/session/" + sid + "/prompt", {"text": full_text}, timeout=120)
        t0 = time.time()
        while time.time() - t0 < 1800:
            time.sleep(3)
            try:
                items = unwrap(req("GET", "/api/session/" + sid + "/message")) or []
            except Exception:
                continue
            assistants = [m for m in items if isinstance(m, dict) and m.get("type") == "assistant"]
            if assistants:
                last = assistants[-1]
                if (last.get("time") or {}).get("completed"):
                    parts = [c.get("text", "") for c in last.get("content", [])
                             if isinstance(c, dict) and c.get("type") == "text"]
                    out = "\n\n".join(p for p in parts if p.strip()).strip()
                    req("DELETE", "/api/session/" + sid, timeout=30)  # не копить сессии
                    return out or None
        log("OpenCode server: ожидание ответа прервано (timeout)")
        try:
            req("POST", "/api/session/" + sid + "/interrupt", None, timeout=30)
            req("DELETE", "/api/session/" + sid, timeout=30)
        except Exception:
            pass
        return None
    except Exception as e:
        log("OpenCode server:", e)
        return None

# ----- защищённое хранение ключа сервера OpenCode -----
OC_KEY_PATH = PRIVATE_DIR / "oc_server_key"

def save_oc_key(key: str):
    PRIVATE_DIR.mkdir(exist_ok=True)
    tmp = OC_KEY_PATH.with_suffix(".tmp")
    tmp.write_text(key.strip(), encoding="utf-8")
    os.replace(tmp, OC_KEY_PATH)
    try:
        if not IS_WIN:
            os.chmod(OC_KEY_PATH, 0o600)
    except Exception:
        pass

def load_oc_key() -> str:
    try:
        return OC_KEY_PATH.read_text(encoding="utf-8").strip()
    except Exception:
        return ""

def delete_oc_key():
    try:
        OC_KEY_PATH.unlink(missing_ok=True)
    except Exception:
        pass

KIMI_ERRORS = {
    "KIMI_API_INVALID_KEY": "ключ не задан или некорректен (Настройки → API-ключ)",
    "KIMI_API_AUTH_REQUIRED": "ключ отклонён (401) — проверьте ключ в Kimi Code Console",
    "KIMI_API_ACCESS_DENIED": "доступ запрещён (403) — у ключа нет доступа к этой модели",
    "KIMI_API_USAGE_LIMIT": "превышена квота (429) — попробуйте позже",
    "KIMI_API_BAD_REQUEST": "запрос отклонён (400) — проверьте модель и настройки",
    "KIMI_API_TIMEOUT": "истекло время ожидания ответа",
    "KIMI_API_UNAVAILABLE": "сервис недоступен — проверьте интернет и регион",
    "KIMI_API_INVALID_RESPONSE": "неожиданный ответ сервиса",
    "KIMI_API_INCOMPLETE_RESPONSE": "ответ оборвался (finish_reason != stop)",
    "KIMI_API_UNEXPECTED_TOOL_CALL": "модель вернула tool_call вместо текста",
}

def run_kimi_text(region: str, model: str, prompt: str, text: str):
    """Один вызов Kimi Code API: вернуть текст ответа или None. Ключ — из защищённого хранилища."""
    try:
        import kimi_code_api as kca
        key = load_key()
        payload = {
            "model": model,
            "messages": [{"role": "user", "content": ((prompt + "\n\n") if prompt else "") + text}],
            "stream": False, "max_tokens": 8192,
            "thinking": {"type": "enabled"},
        }
        reply = kca.http_json(region, key, "/chat/completions", payload, timeout=600)
        choices = reply.get("choices")
        if not isinstance(choices, list) or len(choices) != 1 or not isinstance(choices[0], dict):
            raise ValueError("KIMI_API_INVALID_RESPONSE")
        choice = choices[0]
        message = choice.get("message")
        if not isinstance(message, dict):
            raise ValueError("KIMI_API_INVALID_RESPONSE")
        if message.get("tool_calls") or message.get("function_call"):
            raise ValueError("KIMI_API_UNEXPECTED_TOOL_CALL")
        if choice.get("finish_reason") != "stop":
            raise ValueError("KIMI_API_INCOMPLETE_RESPONSE")
        content = message.get("content")
        if not isinstance(content, str) or not content.strip():
            raise ValueError("KIMI_API_INVALID_RESPONSE")
        usage = reply.get("usage")
        if isinstance(usage, dict):
            log("kimi usage:", usage.get("prompt_tokens"), "->", usage.get("completion_tokens"),
                "модель:", reply.get("model"))
        return content.strip()
    except ValueError as e:
        code = str(e)
        log("Kimi API:", code)
        raise RuntimeError(KIMI_ERRORS.get(code, "ошибка Kimi API: " + code)) from None
    except Exception as e:
        log("Kimi API:", e)
        return None

# ---------- ядро распознавания ----------

class Engine:
    def __init__(self):
        self.model = None
        self.key = None
        self.tiny = None   # TinyASR (если выбрана модель TinyASR)
        self.giga = None   # GigaAM-v4 (если выбрана модель GigaAM-v4)

    def _release_extra(self):
        """Освободить CPU-движки TinyASR/GigaAM (при переходе на другую модель)."""
        if self.tiny is not None:
            self.tiny.close()
            self.tiny = None
        if self.giga is not None:
            self.giga.close()
            self.giga = None

    def ensure(self, model_name: str, device: str, status=print):
        if is_gigaam(model_name) or is_tinyasr(model_name):
            key = (model_name, "cpu")  # TinyASR и GigaAM работают только на процессоре
            cur = self.giga if is_gigaam(model_name) else self.tiny
            if cur is not None and self.key == key:
                return "cpu"
            self.model = None  # освободить Whisper, если был загружен
            self._release_extra()
            if is_gigaam(model_name):
                status("Загрузка GigaAM-v4 (процессор)… при первом запуске модель скачивается "
                       "из интернета (~240 МБ)")
                from gigaam_engine import GigaAM
                eng = GigaAM()
                try:
                    eng.ensure(status=status)
                except Exception:
                    eng.close()
                    raise
                self.giga = eng
            else:
                status("Загрузка TinyASR (процессор)… при первом запуске модель скачивается "
                       "из интернета (~45 МБ)")
                from tinyasr_engine import TinyASR, tinyasr_model_dir
                eng = TinyASR(tinyasr_model_dir(BASE))
                try:
                    eng.ensure(status=status)
                except Exception:
                    eng.close()
                    raise
                self.tiny = eng
            self.key = key
            status("Модель готова")
            return "cpu"
        self._release_extra()
        dev = device
        if dev == "auto":
            dev = "cuda" if cuda_available() else "cpu"
        key = (model_name, dev)
        if self.model is not None and self.key == key:
            return dev
        status(f"Загрузка модели {model_name} ({'видеокарта' if dev == 'cuda' else 'процессор'})… "
               "при первом запуске модель скачивается из интернета")
        add_cuda_dlls()
        from faster_whisper import WhisperModel
        self.model = None  # освободить старую
        if dev == "cuda":
            try:
                self.model = WhisperModel(model_name, device="cuda", compute_type="float16")
            except Exception as e:
                log("CUDA не завелась, перехожу на процессор:", e)
                status("Видеокарта недоступна — продолжаю на процессоре")
                dev = "cpu"
        if self.model is None:
            threads = max(2, (os.cpu_count() or 4) - 1)
            self.model = WhisperModel(model_name, device="cpu", compute_type="int8", cpu_threads=threads)
        self.key = (model_name, dev)
        status("Модель готова")
        return dev

    def transcribe(self, path: Path, language, progress=None, prompt=None):
        if self.tiny is not None:
            return self.tiny.transcribe(path, language, progress=progress)
        if self.giga is not None:
            return self.giga.transcribe(path, language, progress=progress)
        segs, info = self.model.transcribe(
            str(path), language=language, beam_size=5, vad_filter=True,
            initial_prompt=prompt or None, condition_on_previous_text=False)
        total = getattr(info, "duration", None)
        out = []
        for s in segs:
            out.append((s.start, s.end, s.text.strip()))
            if progress and total:
                progress(min(1.0, s.end / total))
        if progress:
            progress(1.0)
        return out

# ---------- самопроверка без GUI: transcriber.py --selftest файл.wav ----------

def selftest():
    i = sys.argv.index("--selftest")
    wav = Path(sys.argv[i + 1])
    model = sys.argv[i + 2] if len(sys.argv) > i + 2 else "large-v3-turbo"
    try:
        eng = Engine()
        dev = eng.ensure(model, "auto")
        t0 = time.time()
        segs = eng.transcribe(wav, "ru")
        dt = time.time() - t0
        dur = probe_duration(wav)
        text = " ".join(s[2] for s in segs)
        res = (f"OK model={model} device={dev} duration={dur:.1f}s transcribe={dt:.1f}s\n{text}\n")
    except Exception:
        res = "ERROR model=%s\n%s\n" % (model, traceback.format_exc())
    (BASE / "selftest_result.txt").write_text(res, encoding="utf-8")
    print(res)

# ---------- тема оформления ----------
# Дизайн-система: тёмная «графитовая» тема, единая с Android-версией:
# сиреневый акцент, мятный успех, коралловые ошибки, карточки с мягкой рамкой.

FAM = "Segoe UI" if IS_WIN else ("Helvetica Neue" if IS_MAC else "Noto Sans")
MONO = "Consolas" if IS_WIN else ("SF Mono" if IS_MAC else "DejaVu Sans Mono")

C = {
    # поверхности
    "bg": "#0D0E14",          # холст окна
    "nav": "#14151E",         # нижняя панель действий
    "panel": "#1B1C27",       # карточки
    "panel2": "#262837",      # поля ввода, вторичные кнопки
    "panel3": "#393354",      # hover / выбранные элементы
    "soft": "#2C2940",        # мягкая акцентная кнопка
    "softBorder": "#4B436E",
    # границы
    "border": "#333542",      # hairline 1px (структурные разделители)
    "borderStrong": "#4A4D63",
    "field": "#888BA2",       # рамка полей ввода: ≥3:1 на панелях (WCAG non-text)
    # текст
    "fg": "#F6F5FF",
    "muted": "#AFB1C5",
    # акценты
    "accent": "#B4A3FF",      # фокус, выделение, главная кнопка
    "accent2": "#C6BBFF",     # hover акцента
    "accentStrong": "#7051D6",
    "onAccent": "#211643",    # тёмный текст на сиреневой кнопке
    "accentSel": "#5D46B8",   # фон выделенной строки (белый текст ≥ 4.5:1)
    "green": "#76E1C1",       # успех / готово
    "greenHover": "#90EAD0",
    "onGreen": "#0D2B23",
    "red": "#FF9198",         # ошибки (текст: ≥4.5:1 на panel)
    "redFill": "#C6314E",     # сплошная кнопка остановки (белый текст ≥ 4.5:1)
    "yellow": "#FFCD86",      # предупреждения
}

# шкала отступов (4/8px) и типографика
S = {"xs": 4, "s": 8, "m": 12, "l": 16, "xl": 24, "xxl": 32}
F = {
    "brand": (FAM, 20, "bold"),
    "title": (FAM, 14, "bold"),
    "cardTitle": (FAM, 13, "bold"),
    "section": (FAM, 11, "bold"),
    "body": (FAM, 10),
    "small": (FAM, 9),
    "kicker": (FAM, 8, "bold"),
    "mono": (MONO, 9),
    "btnBold": (FAM, 10, "bold"),
}

def apply_theme(root):
    root.configure(bg=C["bg"])
    root.option_add("*TCombobox*Listbox.background", C["panel2"])
    root.option_add("*TCombobox*Listbox.foreground", C["fg"])
    root.option_add("*TCombobox*Listbox.selectBackground", C["accentSel"])
    root.option_add("*TCombobox*Listbox.selectForeground", "#FFFFFF")
    root.option_add("*Menu*background", C["panel2"])
    root.option_add("*Menu*foreground", C["fg"])
    from tkinter import ttk
    st = ttk.Style(root)
    st.theme_use("clam")

    # база: единый шрифт, цвета и hairline-границы вместо 3D-скосов clam
    st.configure(".", background=C["bg"], foreground=C["fg"], font=F["body"],
                 bordercolor=C["border"], lightcolor=C["bg"], darkcolor=C["bg"],
                 focuscolor=C["accent"], troughcolor=C["panel2"])

    # --- фреймы-карточки: фон панели + граница 1px (структура рамкой, не тенью) ---
    st.configure("TFrame", background=C["bg"])
    st.configure("Card.TFrame", background=C["panel"], relief="solid", borderwidth=1,
                 lightcolor=C["border"], darkcolor=C["border"])
    st.configure("Inner.TFrame", background=C["panel"])
    st.configure("Dock.TFrame", background=C["nav"], relief="solid", borderwidth=1,
                 lightcolor=C["border"], darkcolor=C["border"])

    # --- надписи ---
    st.configure("TLabel", background=C["bg"], foreground=C["fg"], font=F["body"])
    st.configure("Card.TLabel", background=C["panel"], foreground=C["fg"], font=F["body"])
    st.configure("Muted.TLabel", background=C["bg"], foreground=C["muted"])
    st.configure("CardMuted.TLabel", background=C["panel"], foreground=C["muted"], font=F["small"])
    st.configure("Kicker.TLabel", background=C["bg"], foreground=C["muted"], font=F["kicker"])
    st.configure("CardKicker.TLabel", background=C["panel"], foreground=C["muted"], font=F["kicker"])
    st.configure("Title.TLabel", background=C["bg"], foreground=C["fg"], font=F["brand"])
    st.configure("Sub.TLabel", background=C["bg"], foreground=C["muted"], font=F["body"])
    st.configure("Section.TLabel", background=C["panel"], foreground=C["fg"], font=F["section"])
    st.configure("CardTitle.TLabel", background=C["panel"], foreground=C["fg"], font=F["cardTitle"])
    st.configure("CardSub.TLabel", background=C["panel"], foreground=C["muted"], font=F["small"])
    st.configure("Pill.TLabel", background=C["panel2"], foreground=C["accent2"],
                 font=F["small"], padding=(12, 4))
    st.configure("Status.TLabel", background=C["nav"], foreground=C["muted"], font=F["body"])
    st.configure("DockStatus.TLabel", background=C["nav"], foreground=C["fg"], font=F["body"])
    st.configure("DockMuted.TLabel", background=C["nav"], foreground=C["muted"], font=F["small"])
    st.configure("Mono.TLabel", background=C["bg"], foreground=C["fg"], font=F["mono"])

    # --- кнопки: вторичные (панель + граница) и основная (сиреневая, тёмный текст) ---
    st.configure("TButton", background=C["panel2"], foreground=C["fg"],
                 padding=(14, 7), borderwidth=1, relief="flat",
                 lightcolor=C["border"], darkcolor=C["border"],
                 focuscolor=C["accent"], cursor="hand2")
    st.map("TButton",
           background=[("active", C["panel3"]), ("pressed", C["border"]), ("disabled", C["panel"])],
           foreground=[("disabled", C["muted"])],
           bordercolor=[("active", C["borderStrong"]), ("focus", C["accent"])])

    st.configure("Accent.TButton", background=C["accent"], foreground=C["onAccent"],
                 font=F["btnBold"], padding=(18, 9), borderwidth=1,
                 lightcolor=C["accent"], darkcolor=C["accent"], focuscolor=C["fg"])
    st.map("Accent.TButton",
           background=[("active", C["accent2"]), ("pressed", "#9F8DFA"), ("disabled", C["panel2"])],
           foreground=[("disabled", C["muted"])])

    st.configure("Ghost.TButton", background=C["bg"], foreground=C["muted"],
                 borderwidth=0, lightcolor=C["bg"], darkcolor=C["bg"])
    st.map("Ghost.TButton",
           background=[("active", C["panel2"]), ("pressed", C["panel3"])],
           foreground=[("active", C["fg"])])

    st.configure("GhostCard.TButton", background=C["panel"], foreground=C["muted"],
                 borderwidth=0, lightcolor=C["panel"], darkcolor=C["panel"])
    st.map("GhostCard.TButton",
           background=[("active", C["panel2"]), ("pressed", C["panel3"])],
           foreground=[("active", C["fg"])])
    st.configure("ActiveGhostCard.TButton", background=C["panel"], foreground=C["green"],
                 font=F["btnBold"], borderwidth=0, lightcolor=C["panel"], darkcolor=C["panel"])
    st.map("ActiveGhostCard.TButton",
           background=[("active", C["panel2"]), ("pressed", C["panel3"])],
           foreground=[("active", C["green"])])

    # мягкая акцентная кнопка для основного действия в карточке («Выбрать файлы…»)
    st.configure("Soft.TButton", background=C["soft"], foreground=C["accent2"],
                 font=F["btnBold"], borderwidth=1, padding=(16, 9),
                 lightcolor=C["softBorder"], darkcolor=C["softBorder"], focuscolor=C["accent"])
    st.map("Soft.TButton",
           background=[("active", C["panel3"]), ("pressed", C["accentSel"]), ("disabled", C["panel2"])],
           foreground=[("disabled", C["muted"])],
           bordercolor=[("focus", C["accent"])])

    # кнопка в шапке: компактная, с тонкой рамкой
    st.configure("HeaderBtn.TButton", background=C["panel"], foreground=C["fg"],
                 padding=(12, 6), borderwidth=1,
                 lightcolor=C["border"], darkcolor=C["border"])
    st.map("HeaderBtn.TButton",
           background=[("active", C["panel2"]), ("pressed", C["panel3"])],
           bordercolor=[("active", C["borderStrong"]), ("focus", C["accent"])])

    # тихие кнопки на нижней панели действий (фон панели, без рамки)
    st.configure("Dock.TButton", background=C["nav"], foreground=C["muted"],
                 borderwidth=0, padding=(10, 7),
                 lightcolor=C["nav"], darkcolor=C["nav"])
    st.map("Dock.TButton",
           background=[("active", C["panel2"]), ("pressed", C["panel3"])],
           foreground=[("active", C["fg"])])

    # вторичная кнопка-«напарник» основной: тот же полужирный шрифт → одинаковая
    # ширина при одинаковом width (единицы ширины ttk зависят от шрифта)
    st.configure("Peer.TButton", font=F["btnBold"], padding=(18, 9))

    # кнопка немедленной остановки обработки (красная, белый текст ≥ 4.5:1)
    st.configure("Danger.TButton", background=C["redFill"], foreground="#FFFFFF",
                 font=F["btnBold"], padding=(18, 9), borderwidth=1,
                 lightcolor=C["redFill"], darkcolor=C["redFill"], focuscolor=C["fg"])
    st.map("Danger.TButton",
           background=[("active", "#D8485F"), ("pressed", "#A62842"), ("disabled", C["panel2"])],
           foreground=[("disabled", C["muted"])])

    # --- чекбоксы: индикатор подсвечивается при отметке ---
    for style_, bgv in (("TCheckbutton", C["bg"]), ("Card.TCheckbutton", C["panel"]),
                        ("TRadiobutton", C["bg"]), ("Card.TRadiobutton", C["panel"])):
        st.configure(style_, background=bgv, foreground=C["fg"], font=F["body"],
                     indicatorcolor=C["panel2"], focuscolor=C["accent"], cursor="hand2")
        st.map(style_, background=[("active", bgv)],
               indicatorcolor=[("selected", C["accent"]), ("active", C["panel3"])])

    # --- поля ввода: рамка не ниже 3:1, при фокусе — акцент ---
    st.configure("TEntry", fieldbackground=C["panel2"], foreground=C["fg"],
                 insertcolor=C["fg"], bordercolor=C["field"], padding=(8, 6),
                 lightcolor=C["field"], darkcolor=C["field"])
    st.map("TEntry",
           bordercolor=[("focus", C["accent"]), ("disabled", C["panel"])],
           lightcolor=[("focus", C["accent"]), ("disabled", C["panel"])],
           darkcolor=[("focus", C["accent"]), ("disabled", C["panel"])],
           foreground=[("disabled", C["muted"])])

    st.configure("TCombobox", fieldbackground=C["panel2"], background=C["panel2"],
                 foreground=C["fg"], arrowcolor=C["accent2"], bordercolor=C["field"],
                 padding=(8, 6), lightcolor=C["field"], darkcolor=C["field"],
                 arrowsize=14, cursor="hand2")
    st.map("TCombobox",
           bordercolor=[("focus", C["accent"])],
           lightcolor=[("focus", C["accent"])], darkcolor=[("focus", C["accent"])],
           fieldbackground=[("readonly", C["panel2"]), ("disabled", C["panel"])],
           foreground=[("readonly", C["fg"]), ("disabled", C["muted"])],
           selectbackground=[("readonly", C["panel2"])],
           selectforeground=[("readonly", C["fg"])],
           arrowcolor=[("pressed", C["fg"]), ("hover", C["fg"])])

    # --- разделители и прокрутка в тёмной теме ---
    st.configure("TSeparator", background=C["border"], relief="flat")
    for sb in ("Vertical.TScrollbar", "Horizontal.TScrollbar"):
        st.configure(sb, background=C["panel3"], troughcolor=C["bg"],
                     bordercolor=C["bg"], arrowcolor=C["muted"],
                     relief="flat", borderwidth=0, arrowsize=12)
        st.map(sb, background=[("active", C["borderStrong"]), ("pressed", C["accent"])],
               arrowcolor=[("active", C["fg"])])

    # --- очередь (дерево) ---
    st.configure("Treeview", background=C["panel"], fieldbackground=C["panel"],
                 foreground=C["fg"], rowheight=36, borderwidth=0,
                 lightcolor=C["panel"], darkcolor=C["panel"], font=F["body"])
    st.configure("Treeview.Heading", background=C["panel2"], foreground=C["muted"],
                 font=F["kicker"], relief="flat", borderwidth=0, padding=(10, 8),
                 lightcolor=C["panel2"], darkcolor=C["panel2"])
    st.map("Treeview",
           background=[("selected", C["accentSel"])],
           foreground=[("selected", "#FFFFFF")])
    st.map("Treeview.Heading", background=[("active", C["panel3"])])

    # --- прогресс ---
    st.configure("accent.Horizontal.TProgressbar", troughcolor=C["panel2"],
                 background=C["accent"], bordercolor=C["nav"],
                 lightcolor=C["accent"], darkcolor=C["accent"],
                 borderwidth=0, thickness=6)

# ---------- графический интерфейс ----------

def run_gui():
    import tkinter as tk
    from tkinter import ttk, filedialog, messagebox, simpledialog

    cfg = {}
    if CFG_PATH.exists():
        try:
            cfg = json.loads(CFG_PATH.read_text(encoding="utf-8"))
        except Exception:
            pass
    migrate_key(cfg)  # если ключ лежал в конфиге — увезти в защищённое хранилище

    root = tk.Tk()
    root.title("Транскрибатор — аудио/видео в текст")
    # нижняя панель действий и карточки не дают очереди схлопнуться ниже ~900 px
    _min_h = min(900, max(680, root.winfo_screenheight() - 100))
    root.minsize(1300, _min_h)

    def _restore_geom(key, default_w, default_h):
        sw, sh = root.winfo_screenwidth(), root.winfo_screenheight()
        need_h = min(960, max(_min_h, sh - 100))
        g = str(cfg.get(key) or "")
        try:
            w, h = g.lower().split("x", 1)
            w, h = int(w), int(h)
            if w <= 100 or h <= 100 or w > sw or h > sh:
                raise ValueError
            w = max(w, 1300)
            h = min(max(h, need_h), max(600, sh - 80))
            root.geometry(f"{w}x{h}")
        except Exception:
            root.geometry(f"{default_w}x{min(default_h, max(600, sh - 80))}")

    _restore_geom("window_size", 1380, 980)
    apply_theme(root)
    dark_titlebar(root)

    q = queue.Queue()          # события из рабочих потоков в GUI
    engine = Engine()
    state = {
        "busy": False, "stop": False, "stop_now": False, "watching": False,
        "watch_dir": cfg.get("watch_dir", ""), "seen": set(),
        "measured": cfg.get("measured", {}),  # "model|device" -> фактор скорости
        "results": {},           # iid -> путь к .txt
        "artifacts": {},         # iid -> {"src","txt","srt","ai"} с текущими путями
        "topics": {},            # iid -> краткая тема встречи из саммари (для имени файла)
        "last_move_dir": "",     # куда последний раз переносили через окно завершения
        "auto_batch": False,     # текущая порция запущена автоматически (слежение)
        "auto_items": [],        # файлы авто-порции: {"iid","name","files"}
        "cb_kmodel": None,       # combobox моделей в настройках (для обновления каталога)
        "window_size": cfg.get("window_size"),    # "ШхВ" главного окна (пусто = дефолт)
        "settings_size": cfg.get("settings_size"),  # "ШхВ" окна настроек
        "go_catalog": [],        # кэш каталога моделей Go: [{"id","efforts"}]
        "go_verified": False,    # отдельно: «ключ сохранён» и «модельный вызов проверен»
        "last_dir": cfg.get("last_dir", ""),  # последняя папка в диалогах выбора
    }

    v_model = tk.StringVar(value=cfg.get("model", "large-v3-turbo"))
    v_dev = tk.StringVar(value={"auto": "Авто", "cuda": "Видеокарта", "cpu": "Процессор"}.get(cfg.get("device", "auto"), "Авто"))
    v_lang = tk.StringVar(value={"ru": "Русский", "auto": "Авто", "en": "Английский"}.get(cfg.get("language", "ru"), "Русский"))
    v_srt = tk.BooleanVar(value=bool(cfg.get("srt", False)))
    v_struct = tk.BooleanVar(value=bool(cfg.get("structured", True)))
    v_diar = tk.BooleanVar(value=bool(cfg.get("diarization", False)))
    v_auto = tk.BooleanVar(value=bool(cfg.get("auto_process", True)))
    v_autostart = tk.BooleanVar(value=autostart_enabled())
    v_minimized = tk.BooleanVar(value=bool(cfg.get("start_minimized", False)))
    v_watch = tk.StringVar(value=state["watch_dir"])
    v_project = tk.StringVar(value=cfg.get("project_dir", ""))
    v_ai_on = tk.BooleanVar(value=bool(cfg.get("ai_enabled", False)))
    v_ai_cmd = tk.StringVar(value=cfg.get("ai_command", ""))
    v_ai_mode = tk.StringVar(value=cfg.get("ai_mode", "api"))       # api | cli
    v_ai_region = tk.StringVar(value=cfg.get("ai_region", "global"))  # global | mainland-cn
    v_ai_key_new = tk.StringVar(value="")   # поле ввода ключа: всегда пустое, ключ не показывается
    v_ai_model = tk.StringVar(value=cfg.get("ai_model", "kimi-for-coding"))
    v_oc_cli = tk.StringVar(value=cfg.get("oc_cli") or find_opencode_cli())
    v_oc_model = tk.StringVar(value=cfg.get("oc_model", ""))  # пусто = модель из конфига OpenCode
    v_oc_conn = tk.StringVar(value=cfg.get("oc_conn", "cli"))  # cli | server (server — через конфиг)
    v_oc_url = tk.StringVar(value=cfg.get("oc_url", "http://127.0.0.1:4096"))  # скрытая настройка
    v_oc_variant = tk.StringVar(value=cfg.get("oc_variant", ""))  # глубина рассуждения ("" = как в модели/по умолчанию)
    v_go_model = tk.StringVar(value=cfg.get("go_model", "qwen3.8-flash"))
    v_go_key_new = tk.StringVar(value="")  # поле ввода ключа Go: всегда пустое, ключ не показывается
    v_go_effort = tk.StringVar(value=cfg.get("go_effort", ""))  # уровень рассуждения Go ('' = по умолчанию модели)

    KIMI_MODELS = ["kimi-for-coding", "kimi-for-coding-highspeed",
                   "k3.1-pro", "k3.1-pro-highspeed", "k3", "k3-256k"]

    DEFAULT_WHISPER_PROMPT = ("DevOps, CI/CD, Kubernetes, K8s, Docker, Helm, Terraform, Ansible, "
                              "Jenkins, GitLab, GitHub, Git, ArgoCD, Prometheus, Grafana, Alertmanager, "
                              "Loki, ELK, Elasticsearch, Kibana, Kafka, RabbitMQ, Nginx, Traefik, HAProxy, "
                              "PostgreSQL, MySQL, Redis, MongoDB, ClickHouse, S3, MinIO, Vault, Consul, "
                              "Linux, Ubuntu, Debian, CentOS, Bash, Python, Go, YAML, JSON, API, REST, "
                              "gRPC, OAuth, SSL, TLS, DNS, VPN, Docker Hub, AWS, Azure, Google Cloud, "
                              "Yandex Cloud, Selectel, VK Cloud, 1С, Битрикс24, amoCRM, ELMA365, Kaiten, "
                              "Jira, Confluence, Notion, SLA, on-call")
    AI_PRESETS = {"Kimi CLI": "kimi --print", "Ollama": "ollama run llama3.1", "Своя команда": ""}
    _saved_prompt = cfg.get("ai_prompt") or DEFAULT_AI_PROMPT
    _saved_tid = resolve_ai_template(cfg.get("ai_prompt_template") or "", _saved_prompt)
    _saved_tpl = ai_prompt_template_by_id(_saved_tid)
    ai_prompt_text = {"v": _saved_prompt}
    ai_template_id = {"v": _saved_tid}
    v_prompt_tpl = tk.StringVar(value=(_saved_tpl[1] if _saved_tpl else AI_PROMPT_CUSTOM_LABEL))
    v_tpl_hint = tk.StringVar(value=(_saved_tpl[2] if _saved_tpl else
                                     "Свой текст промпта — отредактируйте поле ниже."))
    whisper_prompt_text = {"v": cfg.get("whisper_prompt") or DEFAULT_WHISPER_PROMPT}

    DEV_MAP = {"Авто": "auto", "Видеокарта": "cuda", "Процессор": "cpu"}
    LANG_MAP = {"Русский": "ru", "Авто": None, "Английский": "en"}

    def _cur_geom():
        try:
            w, h = root.winfo_width(), root.winfo_height()
            if w > 100 and h > 100:  # до первой разметки winfo возвращает 1
                state["window_size"] = f"{w}x{h}"
        except Exception:
            pass

    def save_cfg(*_):
        try:
            _cur_geom()
            CFG_PATH.write_text(json.dumps({
                "model": v_model.get(), "device": DEV_MAP[v_dev.get()],
                "language": v_lang.get() if v_lang.get() != "Авто" else "auto",
                "srt": v_srt.get(), "structured": v_struct.get(),
                "diarization": v_diar.get(),
                "start_minimized": v_minimized.get(),
                "auto_process": v_auto.get(), "watch_dir": state["watch_dir"],
                "watching": state["watching"],
                "project_dir": v_project.get().strip(),
                "ai_enabled": v_ai_on.get(), "ai_command": v_ai_cmd.get(),
                "ai_mode": v_ai_mode.get(), "ai_region": v_ai_region.get(),
                "ai_model": v_ai_model.get().strip(),
                "oc_cli": v_oc_cli.get().strip(), "oc_model": v_oc_model.get().strip(),
                "oc_conn": v_oc_conn.get(), "oc_url": v_oc_url.get().strip(),
                "oc_variant": v_oc_variant.get().strip(),
                "go_model": v_go_model.get().strip(), "go_effort": v_go_effort.get().strip(),
                "ai_prompt": ai_prompt_text["v"], "ai_prompt_template": ai_template_id["v"],
                "whisper_prompt": whisper_prompt_text["v"],
                "measured": state["measured"],
                "last_dir": state.get("last_dir") or "",
                "window_size": state.get("window_size") or "1380x980",
                "settings_size": state.get("settings_size") or "760x820",
            }, ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:
            pass

    def resolved_dev():
        if is_cpu_model(v_model.get()):
            return "cpu"  # TinyASR и GigaAM работают на процессоре
        d = DEV_MAP[v_dev.get()]
        if d == "auto":
            d = "cuda" if cuda_available() else "cpu"
        return d

    def estimate(model, dev, dur):
        if dur is None:
            return None
        key = f"{model}|{dev}"
        f = state["measured"].get(key) or SPEED.get((model, dev), 10.0)
        overhead = 1.0 if is_cpu_model(model) else OVERHEAD_S
        return dur / f + overhead

    def on_autostart_toggle():
        set_autostart(v_autostart.get())
        save_cfg()
        status("Автозапуск " + ("включён — программа стартует вместе с Windows" if v_autostart.get()
                                else "выключен"))

    def open_settings():
        win = tk.Toplevel(root)
        win.title("Настройки")
        win.configure(bg=C["bg"])
        win.transient(root)
        win.minsize(720, 680)
        win.withdraw()  # не показывать, пока не займём итоговое положение (не «прыгает» из угла)
        dark_titlebar(win)

        # нижняя закреплённая полоса с кнопкой «Готово» — видна всегда
        bar_s = ttk.Frame(win)
        bar_s.pack(side="bottom", fill="x", padx=S["l"], pady=(0, S["m"]))

        # прокручиваемая область: содержимое настроек выше окна не обрезается
        outer = ttk.Frame(win)
        outer.pack(side="top", fill="both", expand=True, padx=S["l"], pady=(S["l"], 0))
        canvas = tk.Canvas(outer, bg=C["bg"], highlightthickness=0, bd=0)
        vsb = ttk.Scrollbar(outer, orient="vertical", command=canvas.yview)
        canvas.configure(yscrollcommand=vsb.set)
        vsb.pack(side="right", fill="y")
        canvas.pack(side="left", fill="both", expand=True)
        frame = ttk.Frame(canvas, style="Card.TFrame", padding=(S["xl"], S["l"]))
        _wid = canvas.create_window((0, 0), window=frame, anchor="nw")
        canvas.bind("<Configure>", lambda e: canvas.itemconfigure(_wid, width=e.width))
        frame.bind("<Configure>", lambda e: canvas.configure(scrollregion=canvas.bbox("all")))
        if IS_MAC:
            def _wheel(e):
                canvas.yview_scroll(-1 * e.delta, "units")
            win.bind_all("<MouseWheel>", _wheel)
        else:
            def _wheel(e):
                canvas.yview_scroll(int(-1 * (e.delta / 120)), "units")
            win.bind_all("<Button-4>", lambda e: canvas.yview_scroll(-3, "units"))
            win.bind_all("<Button-5>", lambda e: canvas.yview_scroll(3, "units"))
            win.bind_all("<MouseWheel>", _wheel)
        win.bind("<Destroy>", lambda e: (canvas.unbind_all("<MouseWheel>"),
                                         canvas.unbind_all("<Button-4>"),
                                         canvas.unbind_all("<Button-5>")) if e.widget is win else None)

        def close_settings():
            state["settings_size"] = f"{win.winfo_width()}x{win.winfo_height()}"
            ai_prompt_text["v"] = txt_prompt.get("1.0", "end").strip()
            if ai_template_id["v"] != "custom":
                _t = ai_prompt_template_by_id(ai_template_id["v"])
                if not _t or _t[3].strip() != ai_prompt_text["v"]:
                    ai_template_id["v"] = ai_prompt_template_id_for(ai_prompt_text["v"])
            whisper_prompt_text["v"] = txt_whisper.get("1.0", "end").strip()
            state["_sync_settings_prompt"] = None
            for _k in ("go_model_box_real", "upd_go_efforts", "refresh_go_state"):
                state[_k] = None  # виджеты уничтожаются — poll их трогать не должен
            save_cfg()
            win.destroy()

        win.bind("<Escape>", lambda e: close_settings())  # Esc закрывает диалог

        ttk.Button(bar_s, text="Готово", style="Accent.TButton",
                   command=lambda: close_settings()).pack(side="right")

        def scrolled_text(parent, height):
            """Текстовое поле с вертикальной прокруткой в тёмной теме."""
            holder = ttk.Frame(parent, style="Inner.TFrame")
            sb = ttk.Scrollbar(holder, orient="vertical")
            txt = tk.Text(holder, height=height, wrap="word", bg=C["panel2"], fg=C["fg"],
                          insertbackground=C["fg"], relief="flat", font=F["body"],
                          padx=8, pady=6, highlightthickness=0, selectbackground=C["accentSel"],
                          yscrollcommand=sb.set)
            sb.config(command=txt.yview)
            txt.pack(side="left", fill="both", expand=True, padx=(6, 0), pady=6)
            sb.pack(side="right", fill="y", pady=6, padx=(0, 6))
            return holder, txt

        ttk.Checkbutton(frame, text="Запускать программу вместе с Windows",
                        variable=v_autostart, style="Card.TCheckbutton",
                        command=on_autostart_toggle).pack(anchor="w")
        ttk.Checkbutton(frame, text="Запускать свёрнутой в трей (окно не показывать)",
                        variable=v_minimized, style="Card.TCheckbutton",
                        command=save_cfg).pack(anchor="w", pady=(S["xs"], 0))
        ttk.Separator(frame).pack(fill="x", pady=S["m"])

        # --- подсказка для распознавания ---
        ttk.Label(frame, text="Распознавание (Whisper)",
                  style="Section.TLabel").pack(anchor="w")
        ttk.Label(frame, style="CardMuted.TLabel", wraplength=620, justify="left",
                  text="Подсказка распознаванию — перечислите термины, названия сервисов и брендов "
                       "как они должны писаться (например: Kimi, Whisper, CUDA, Bitrix24). "
                       "Whisper подстроит написание под подсказку.").pack(anchor="w", pady=(S["xs"], S["xs"]))
        w_holder, txt_whisper = scrolled_text(frame, 4)
        w_holder.pack(fill="x", pady=(0, S["xs"]))
        txt_whisper.insert("1.0", whisper_prompt_text["v"])
        ttk.Separator(frame).pack(fill="x", pady=S["m"])

        # --- нейросеть для постобработки ---
        ttk.Label(frame, text="Обработка результата нейросетью",
                  style="Section.TLabel").pack(anchor="w")
        ttk.Label(frame, style="CardMuted.TLabel", justify="left", wraplength=640,
                  text="ИИ-саммари включается в главном окне: «Формат вывода» → «саммари (конспект) нейросетью» "
                       "рядом с субтитрами и таймкодами. Там же выбирается шаблон промпта.").pack(
            anchor="w", pady=(S["xs"], S["s"]))

        row = ttk.Frame(frame, style="Inner.TFrame")
        row.pack(fill="x")
        ttk.Label(row, text="Способ:", style="CardMuted.TLabel").pack(side="left")
        MODES = ["Kimi API (ключ)", "OpenCode Go (ключ)", "OpenCode (CLI)", "Kimi CLI", "Ollama", "Своя команда"]
        cb_mode = ttk.Combobox(row, values=MODES, width=18, state="readonly")
        cb_mode.pack(side="left", padx=(S["s"], 0))
        cb_mode.set("Kimi API (ключ)" if v_ai_mode.get() == "api"
                    else ("OpenCode Go (ключ)" if v_ai_mode.get() == "go"
                          else ("OpenCode (CLI)" if v_ai_mode.get() == "opencode"
                                else ("Kimi CLI" if "kimi" in v_ai_cmd.get()
                                      else "Ollama" if "ollama" in v_ai_cmd.get() else "Своя команда"))))

        api_frame = ttk.Frame(frame, style="Inner.TFrame")
        ttk.Label(api_frame, text="Регион:", style="CardMuted.TLabel").grid(row=0, column=0, sticky="w")
        cb_region = ttk.Combobox(api_frame, textvariable=v_ai_region, state="readonly",
                                 values=["global", "mainland-cn"], width=15)
        cb_region.grid(row=0, column=1, sticky="w", padx=(S["s"], 0))
        ttk.Label(api_frame, text="API-ключ:", style="CardMuted.TLabel").grid(row=1, column=0, sticky="w", pady=(S["s"], 0))
        key_row = ttk.Frame(api_frame, style="Inner.TFrame")
        key_row.grid(row=1, column=1, sticky="w", padx=(S["s"], 0), pady=(S["s"], 0))
        ttk.Entry(key_row, textvariable=v_ai_key_new, width=30, show="•").pack(side="left")
        ttk.Button(key_row, text="Сохранить ключ", command=lambda: on_save_key()).pack(side="left", padx=(S["s"], 0))
        ttk.Button(key_row, text="Удалить", command=lambda: on_delete_key()).pack(side="left", padx=(S["s"], 0))
        lbl_key_state = ttk.Label(api_frame, style="CardMuted.TLabel")
        lbl_key_state.grid(row=2, column=1, sticky="w", padx=(S["s"], 0), pady=(S["xs"], 0))
        ttk.Label(api_frame, text="Модель:", style="CardMuted.TLabel").grid(row=3, column=0, sticky="w", pady=(S["s"], 0))
        model_row = ttk.Frame(api_frame, style="Inner.TFrame")
        model_row.grid(row=3, column=1, sticky="w", padx=(S["s"], 0), pady=(S["s"], 0))
        cb_kmodel = ttk.Combobox(model_row, textvariable=v_ai_model, values=KIMI_MODELS, width=28)
        cb_kmodel.pack(side="left")
        state["cb_kmodel"] = cb_kmodel
        ttk.Button(model_row, text="Обновить каталог", command=lambda: on_refresh_models()).pack(side="left", padx=(S["s"], 0))

        def refresh_key_state():
            if load_key():
                lbl_key_state.config(text="✓ ключ сохранён (в общих настройках не хранится)",
                                     foreground=C["green"])
            else:
                lbl_key_state.config(text="ключ не задан — вставьте и нажмите «Сохранить ключ»",
                                     foreground=C["yellow"])

        def on_save_key():
            k = v_ai_key_new.get().strip()
            if not k:
                status("Введите ключ из Kimi Code Console")
                return
            try:
                save_key(k)
                v_ai_key_new.set("")
                refresh_key_state()
                status("Ключ Kimi Code сохранён (доступ к файлу только у вас)")
            except Exception as e:
                log("сохранение ключа:", e)
                status("Не удалось сохранить ключ: " + str(e)[:80])

        def on_delete_key():
            if load_key() and not messagebox.askyesno(
                    "Удалить API-ключ?",
                    "Ключ Kimi Code будет удалён с этого компьютера. ИИ-обработка перестанет работать, "
                    "пока вы не вставите ключ заново.", parent=win):
                return
            delete_key()
            v_ai_key_new.set("")
            refresh_key_state()
            status("Ключ удалён")

        def on_refresh_models():
            if not load_key():
                status("Сначала сохраните API-ключ")
                return
            status("Запрашиваю каталог моделей…")
            region = v_ai_region.get()
            def job():
                try:
                    import kimi_code_api as kca
                    models = kca.discover_models(region, load_key())
                    q.put(("kimi_models", models, None))
                except ValueError as e:
                    q.put(("kimi_models", None, KIMI_ERRORS.get(str(e), str(e))))
                except Exception as e:
                    q.put(("kimi_models", None, str(e)[:120]))
            threading.Thread(target=job, daemon=True).start()

        refresh_key_state()
        for v in (v_ai_region, v_ai_model):
            v.trace_add("write", save_cfg)

        cmd_frame = ttk.Frame(frame, style="Inner.TFrame")
        ttk.Label(cmd_frame, text="Команда (текст уходит в stdin):", style="CardMuted.TLabel").pack(anchor="w")
        ttk.Entry(cmd_frame, textvariable=v_ai_cmd, width=64).pack(anchor="w", pady=(S["xs"], 0))
        v_ai_cmd.trace_add("write", save_cfg)

        # --- OpenCode: CLI (тот же фоновый сервер OpenCode, просто без ручных URL) ---
        # Скрытая возможность для продвинутых: "oc_conn":"server" + "oc_url" в
        # transcriber_config.json, пароль сервера — файлом private/oc_server_key.
        oc_frame = ttk.Frame(frame, style="Inner.TFrame")
        oc_frame.columnconfigure(2, weight=1)

        oc_cli_row = ttk.Frame(oc_frame, style="Inner.TFrame")
        ttk.Label(oc_frame, text="CLI:", style="CardMuted.TLabel").grid(row=0, column=0, sticky="w")
        oc_cli_row.grid(row=0, column=1, columnspan=2, sticky="ew", padx=(S["s"], 0))
        ttk.Entry(oc_cli_row, textvariable=v_oc_cli).pack(side="left", fill="x", expand=True)
        ttk.Button(oc_cli_row, text="Найти", command=lambda: on_oc_find()).pack(side="left", padx=(S["s"], 0))
        v_oc_cli.trace_add("write", save_cfg)

        ttk.Label(oc_frame, text="Модель:", style="CardMuted.TLabel").grid(row=1, column=0, sticky="w", pady=(S["s"], 0))
        oc_model_row = ttk.Frame(oc_frame, style="Inner.TFrame")
        oc_model_row.grid(row=1, column=1, sticky="ew", padx=(S["s"], 0), pady=(S["s"], 0))
        oc_box = ttk.Combobox(oc_model_row, textvariable=v_oc_model, values=[], width=30)
        oc_box.pack(side="left")  # можно вписать свою модель или выбрать из списка
        state["oc_model_box"] = oc_box
        ttk.Button(oc_model_row, text="Список моделей", command=lambda: on_oc_models()).pack(side="left", padx=(S["s"], 0))
        v_oc_model.trace_add("write", save_cfg)

        ttk.Label(oc_frame, text="Рассуждение:", style="CardMuted.TLabel").grid(row=2, column=0, sticky="w", pady=(S["s"], 0))
        oc_var_row = ttk.Frame(oc_frame, style="Inner.TFrame")
        oc_var_row.grid(row=2, column=1, sticky="w", padx=(S["s"], 0), pady=(S["s"], 0))
        VARIANTS = ["", "none", "minimal", "low", "medium", "high", "max"]
        VAR_LABELS = {"": "по умолчанию", "none": "выключено", "minimal": "минимальная",
                      "low": "низкая", "medium": "средняя", "high": "высокая", "max": "максимальная"}
        cb_variant = ttk.Combobox(oc_var_row, textvariable=v_oc_variant,
                                  values=[""] + [VAR_LABELS[v] for v in VARIANTS[1:]],
                                  state="readonly", width=16)
        cb_variant.pack(side="left")
        lbl_variant = ttk.Label(oc_var_row, text="", style="CardMuted.TLabel")
        lbl_variant.pack(side="left", padx=(S["s"], 0))
        v_oc_variant.trace_add("write", lambda *_: (save_cfg(), upd_variant_label()))

        def upd_variant_label():
            i = cb_variant.current()
            real = VARIANTS[i] if i >= 0 else ""
            if real and "#" in v_oc_model.get():
                lbl_variant.config(text="модель уже содержит #variant — глубина из модели")
            elif real:
                lbl_variant.config(text="итого: " + (v_oc_model.get() or "модель") + "#" + real)
            else:
                lbl_variant.config(text="")
        cb_variant.set(VAR_LABELS.get(v_oc_variant.get().strip(), "по умолчанию"))
        upd_variant_label()

        lbl_oc_state = ttk.Label(oc_frame, style="CardMuted.TLabel", wraplength=560, justify="left")
        lbl_oc_state.grid(row=3, column=1, columnspan=2, sticky="w", padx=(S["s"], 0), pady=(S["xs"], 0))

        def refresh_oc_state():
            p = v_oc_cli.get().strip()
            if not p:
                lbl_oc_state.config(text="CLI не найден — установите OpenCode или укажите путь вручную",
                                   foreground=C["yellow"])
            elif not Path(p).is_file():
                lbl_oc_state.config(text="файл не найден — проверьте путь", foreground=C["yellow"])
            else:
                lbl_oc_state.config(text="✓ " + p, foreground=C["green"])
            upd_variant_label()

        def on_oc_find():
            p = find_opencode_cli()
            if p:
                v_oc_cli.set(p)
                status("OpenCode найден: " + p)
            else:
                status("OpenCode не найден — впишите путь к opencode вручную")
            refresh_oc_state()

        def on_oc_models():
            if v_oc_conn.get() == "server":
                status("Запрашиваю каталог моделей OpenCode (server)…")
                base = v_oc_url.get().strip().rstrip("/")
                key = load_oc_key()
                def job():
                    try:
                        import urllib.request
                        import base64
                        b = base if base.startswith("http") else "http://" + base
                        hdr = {}
                        if key:
                            tok = base64.b64encode(("opencode:" + key).encode()).decode()
                            hdr["Authorization"] = "Basic " + tok
                        r = urllib.request.Request(b + "/api/provider", headers=hdr)
                        with urllib.request.urlopen(r, timeout=30) as resp:
                            data = json.loads(resp.read()).get("data", [])
                        ids = []
                        for pr in data:
                            for m in (pr.get("models") or {}).values() if isinstance(pr.get("models"), dict) else []:
                                mid = m.get("id") or ""
                                pid = pr.get("id") or ""
                                if mid and pid:
                                    ids.append(pid + "/" + mid)
                        q.put(("oc_models", ids or None, None if ids else "пустой каталог"))
                    except Exception as e:
                        q.put(("oc_models", None, str(e)[:120]))
                threading.Thread(target=job, daemon=True).start()
                return
            if not Path(v_oc_cli.get().strip()).is_file():
                status("Сначала укажите путь к CLI OpenCode")
                return
            status("Запрашиваю список моделей OpenCode…")
            cli = v_oc_cli.get().strip()
            def job():
                try:
                    proc = subprocess.run([cli, "models"], capture_output=True, timeout=120,
                                          encoding="utf-8", errors="replace")
                    lines = []
                    for ln in (proc.stdout or "").splitlines():
                        ln = ln.strip()
                        if ln and "/" in ln:
                            lines.append(ln.split()[0])
                    q.put(("oc_models", lines or None, None if lines else (proc.stderr or "")[:120]))
                except Exception as e:
                    q.put(("oc_models", None, str(e)[:120]))
            threading.Thread(target=job, daemon=True).start()

        refresh_oc_state()

        # --- OpenCode Go: подписка через официальный CLI (контракт как в эталонном проекте) ---
        go_frame = ttk.Frame(frame, style="Inner.TFrame")
        ttk.Label(go_frame, text="API-ключ Go:", style="CardMuted.TLabel").grid(row=0, column=0, sticky="w")
        go_key_row = ttk.Frame(go_frame, style="Inner.TFrame")
        go_key_row.grid(row=0, column=1, sticky="ew", padx=(S["s"], 0))
        go_frame.columnconfigure(1, weight=1)
        ttk.Entry(go_key_row, textvariable=v_go_key_new, show="•", width=28).pack(side="left")
        ttk.Button(go_key_row, text="Сохранить", command=lambda: on_go_save_key()).pack(side="left", padx=(S["s"], 0))
        ttk.Button(go_key_row, text="Забыть", command=lambda: on_go_forget()).pack(side="left", padx=(S["s"], 0))
        lbl_go_key = ttk.Label(go_frame, style="CardMuted.TLabel")
        lbl_go_key.grid(row=1, column=1, sticky="w", padx=(S["s"], 0), pady=(S["xs"], 0))
        ttk.Label(go_frame, text="Модель:", style="CardMuted.TLabel").grid(row=2, column=0, sticky="w", pady=(S["s"], 0))
        go_model_row = ttk.Frame(go_frame, style="Inner.TFrame")
        go_model_row.grid(row=2, column=1, sticky="ew", padx=(S["s"], 0), pady=(S["s"], 0))
        go_mbox = ttk.Combobox(go_model_row, textvariable=v_go_model, values=GO_MODELS_DEFAULT, width=26)
        go_mbox.pack(side="left")
        ttk.Button(go_model_row, text="Список моделей", command=lambda: on_go_models()).pack(side="left", padx=(S["s"], 0))
        ttk.Button(go_model_row, text="Проверить связь", command=lambda: on_go_verify()).pack(side="left", padx=(S["s"], 0))
        ttk.Label(go_frame, text="Рассуждение:", style="CardMuted.TLabel").grid(row=3, column=0, sticky="w", pady=(S["s"], 0))
        go_eff_row = ttk.Frame(go_frame, style="Inner.TFrame")
        go_eff_row.grid(row=3, column=1, sticky="w", padx=(S["s"], 0), pady=(S["s"], 0))
        go_ebox = ttk.Combobox(go_eff_row, values=["по умолчанию модели"], state="readonly", width=20)
        go_ebox.pack(side="left")
        go_ebox.set("по умолчанию модели")
        lbl_go_eff = ttk.Label(go_eff_row, text="", style="CardMuted.TLabel")
        lbl_go_eff.pack(side="left", padx=(S["s"], 0))
        lbl_go_state = ttk.Label(go_frame, style="CardMuted.TLabel", wraplength=560, justify="left")
        lbl_go_state.grid(row=4, column=1, sticky="w", padx=(S["s"], 0), pady=(S["xs"], 0))
        v_go_model.trace_add("write", lambda *_: (save_cfg(), upd_go_efforts()))
        v_go_effort.trace_add("write", save_cfg)

        def refresh_go_state():
            k = load_go_key()
            if k and state.get("go_verified"):
                lbl_go_key.config(text="✓ ключ сохранён, связь с моделью проверена", foreground=C["green"])
            elif k:
                lbl_go_key.config(text="ключ сохранён — нажмите «Проверить связь»", foreground=C["yellow"])
            else:
                lbl_go_key.config(text="ключ не задан — возьмите его в opencode.ai/console (Go → API key)",
                                  foreground=C["muted"])
            lbl_go_state.config(text="запросы идут напрямую через API OpenCode Go — OpenCode CLI не нужен",
                               foreground=C["muted"])

        def upd_go_efforts(*_):
            mid = v_go_model.get().strip().split("/", 1)[-1]
            efforts = []
            for m in state.get("go_catalog") or []:
                if m["id"] == mid:
                    efforts = m.get("efforts") or []
                    break
            go_ebox.config(values=["по умолчанию модели"] + efforts)
            cur = v_go_effort.get() or "по умолчанию модели"
            go_ebox.set(cur if cur in (["по умолчанию модели"] + efforts) else "по умолчанию модели")
            lbl_go_eff.config(text="" if efforts else "у этой модели уровней нет")

        def on_go_effort_sel(*_):
            sel = go_ebox.get()
            v_go_effort.set("" if sel.startswith("по умолчанию") else sel)
        go_ebox.bind("<<ComboboxSelected>>", on_go_effort_sel)

        def on_go_save_key():
            k = v_go_key_new.get().strip()
            if not k:
                status("Вставьте ключ из opencode.ai/console (раздел Go)")
                return
            try:
                save_go_key(k)
                v_go_key_new.set("")
                state["go_verified"] = False
                refresh_go_state()
                status("Ключ OpenCode Go сохранён (доступ к файлу только у вас)")
                on_go_models()  # подтянем каталог с реальными уровнями
            except Exception as e:
                log("сохранение ключа Go:", e)
                status("Не удалось сохранить ключ: " + str(e)[:80])

        def on_go_forget():
            if load_go_key() and not messagebox.askyesno(
                    "Забыть ключ OpenCode Go?",
                    "Ключ будет удалён с этого компьютера; обработка через Go перестанет работать, "
                    "пока вы не вставите ключ заново.", parent=win):
                return
            delete_go_key()
            v_go_key_new.set("")
            state["go_verified"] = False
            refresh_go_state()
            status("Ключ OpenCode Go удалён")

        def on_go_models():
            key = load_go_key()
            status("Загружаю каталог моделей OpenCode Go…")
            def job():
                try:
                    q.put(("go_catalog", go_fetch_catalog(key), None))
                except RuntimeError as e:
                    q.put(("go_catalog", None, str(e)))
                except Exception as e:
                    q.put(("go_catalog", None, str(e)[:120]))
            threading.Thread(target=job, daemon=True).start()

        def on_go_verify():
            if not load_go_key():
                status("Сначала сохраните ключ OpenCode Go")
                return
            status("Проверяю связь с моделью (без данных проекта)…")
            mid = v_go_model.get().strip()
            def job():
                try:
                    out = run_opencode_go(mid, "", 'Ответь ровно: {"ok":true}', "")
                    q.put(("go_verify", '"ok"' in out.lower().replace(" ", ""), None))
                except RuntimeError as e:
                    q.put(("go_verify", False, str(e)))
                except Exception as e:
                    q.put(("go_verify", False, str(e)[:150]))
            threading.Thread(target=job, daemon=True).start()

        refresh_go_state()
        upd_go_efforts()
        state["go_model_box_real"] = go_mbox
        state["upd_go_efforts"] = upd_go_efforts
        state["refresh_go_state"] = refresh_go_state

        def on_mode_change(*_):
            m = cb_mode.get()
            if m == "Kimi API (ключ)":
                v_ai_mode.set("api")
                cmd_frame.pack_forget()
                oc_frame.pack_forget()
                go_frame.pack_forget()
                api_frame.pack(fill="x", pady=(8, 0))
            elif m == "OpenCode Go (ключ)":
                v_ai_mode.set("go")
                api_frame.pack_forget()
                cmd_frame.pack_forget()
                oc_frame.pack_forget()
                go_frame.pack(fill="x", pady=(8, 0))
            elif m == "OpenCode (CLI)":
                v_ai_mode.set("opencode")
                api_frame.pack_forget()
                cmd_frame.pack_forget()
                go_frame.pack_forget()
                oc_frame.pack(fill="x", pady=(8, 0))
            else:
                v_ai_mode.set("cli")
                api_frame.pack_forget()
                oc_frame.pack_forget()
                go_frame.pack_forget()
                cmd_frame.pack(fill="x", pady=(8, 0))
                v_ai_cmd.set(AI_PRESETS.get(m, v_ai_cmd.get()))
            save_cfg()

        cb_mode.bind("<<ComboboxSelected>>", on_mode_change)
        on_mode_change()

        ttk.Label(frame, style="CardMuted.TLabel", justify="left", wraplength=640,
                  text="Ответ сохранится в файл <имя>.ai.txt и переедет в папку проекта вместе с остальными"
                  ).pack(anchor="w", pady=(S["s"], S["s"]))

        ttk.Label(frame, text="Шаблон промпта:", style="CardKicker.TLabel").pack(anchor="w")
        cb_prompt_tpl = ttk.Combobox(
            frame, textvariable=v_prompt_tpl, state="readonly", width=52,
            values=[t[1] for t in AI_PROMPT_TEMPLATES] + [AI_PROMPT_CUSTOM_LABEL])
        cb_prompt_tpl.pack(anchor="w", pady=(S["xs"], S["xs"]))
        ttk.Label(frame, style="CardMuted.TLabel", justify="left", wraplength=640,
                  textvariable=v_tpl_hint).pack(anchor="w", pady=(0, S["s"]))

        ttk.Label(frame, text="Промпт (можно отредактировать):", style="CardKicker.TLabel").pack(anchor="w")
        p_holder, txt_prompt = scrolled_text(frame, 6)
        p_holder.pack(fill="x", pady=(S["xs"], S["m"]))
        _prompt_busy = [False]
        txt_prompt.insert("1.0", ai_prompt_text["v"])
        txt_prompt.edit_modified(False)

        def _set_tpl_hint(tid):
            t = ai_prompt_template_by_id(tid)
            v_tpl_hint.set(t[2] if t else "Свой текст промпта — отредактируйте поле ниже.")

        def _set_prompt_text_silent(text):
            _prompt_busy[0] = True
            txt_prompt.delete("1.0", "end")
            txt_prompt.insert("1.0", text)
            txt_prompt.edit_modified(False)
            _prompt_busy[0] = False

        # главное окно может сменить шаблон, пока окно настроек открыто — обновляем поле промпта
        state["_sync_settings_prompt"] = _set_prompt_text_silent

        def _on_tpl_change(*_):
            label = v_prompt_tpl.get()
            t = next((x for x in AI_PROMPT_TEMPLATES if x[1] == label), None)
            if not t:
                ai_template_id["v"] = "custom"
                _set_tpl_hint("custom")
                save_cfg()
                return
            ai_template_id["v"] = t[0]
            _set_tpl_hint(t[0])
            ai_prompt_text["v"] = t[3]
            _set_prompt_text_silent(t[3])
            save_cfg()

        def _on_prompt_edit(*_):
            if _prompt_busy[0]:
                return
            if not txt_prompt.edit_modified():
                return
            txt_prompt.edit_modified(False)
            cur = txt_prompt.get("1.0", "end").strip()
            ai_prompt_text["v"] = cur
            tid = ai_prompt_template_id_for(cur)
            ai_template_id["v"] = tid
            t = ai_prompt_template_by_id(tid)
            v_prompt_tpl.set(t[1] if t else AI_PROMPT_CUSTOM_LABEL)
            _set_tpl_hint(tid)

        cb_prompt_tpl.bind("<<ComboboxSelected>>", _on_tpl_change)
        txt_prompt.bind("<<Modified>>", _on_prompt_edit)

        def _tpl_wheel(e):
            # колесо над списком шаблонов прокручивает настройки, а не меняет выбранный шаблон
            canvas.yview_scroll(int(-1 * (e.delta / 120)), "units")
            return "break"

        cb_prompt_tpl.bind("<MouseWheel>", _tpl_wheel)
        cb_prompt_tpl.bind("<Button-4>", lambda e: (canvas.yview_scroll(-3, "units"), "break")[1])
        cb_prompt_tpl.bind("<Button-5>", lambda e: (canvas.yview_scroll(3, "units"), "break")[1])

        win.protocol("WM_DELETE_WINDOW", close_settings)
        _sg = (state.get("settings_size") or "760x820").lower().split("x", 1)
        try:
            _sw, _sh = int(_sg[0]), int(_sg[1])
        except Exception:
            _sw, _sh = 760, 820
        center_on_root(win, _sw, _sh)
        win.deiconify()  # окно появляется сразу по центру
        win.focus_set()

    # ----- шапка -----
    head = ttk.Frame(root, padding=(S["xxl"], S["l"], S["xxl"], S["m"]))
    head.pack(fill="x")
    brand = ttk.Frame(head)
    brand.pack(side="left")
    logo = tk.Canvas(brand, width=42, height=42, bg=C["bg"], highlightthickness=0, bd=0)
    logo.pack(side="left", padx=(0, S["m"]))
    logo.create_oval(2, 2, 40, 40, fill=C["accentStrong"], outline="")
    for _x, _h in ((11, 8), (16, 16), (21, 22), (26, 14), (31, 8)):
        logo.create_line(_x, 21 - _h / 2, _x, 21 + _h / 2, fill="#FFFFFF", width=3, capstyle="round")
    brand_text = ttk.Frame(brand)
    brand_text.pack(side="left")
    ttk.Label(brand_text, text="Транскрибатор", style="Title.TLabel").pack(anchor="w")
    ttk.Label(brand_text, text="Аудио и видео → текст · локально на устройстве",
              style="Sub.TLabel").pack(anchor="w", pady=(1, 0))
    head_actions = ttk.Frame(head)
    head_actions.pack(side="right")
    ttk.Button(head_actions, text="Настройки", style="HeaderBtn.TButton",
               command=lambda: open_settings()).pack(side="right")
    if IS_WIN:
        ttk.Button(head_actions, text="В трей", style="Ghost.TButton",
                   command=lambda: root.withdraw()).pack(side="right", padx=(0, S["xs"]))
    lbl_engine = ttk.Label(head_actions, text="", style="Pill.TLabel")  # появится, когда движок определён

    # ----- распознавание и формат вывода: две отдельные карточки -----
    top = ttk.Frame(root)
    top.pack(fill="x", padx=S["xxl"], pady=(0, S["m"]))
    top.columnconfigure(0, weight=5, uniform="top")
    top.columnconfigure(1, weight=7, uniform="top")
    card_recog = ttk.Frame(top, style="Card.TFrame", padding=(S["l"], S["m"]))
    card_recog.grid(row=0, column=0, sticky="nsew", padx=(0, S["m"]))
    card_fmt = ttk.Frame(top, style="Card.TFrame", padding=(S["l"], S["m"]))
    card_fmt.grid(row=0, column=1, sticky="nsew")

    ttk.Label(card_recog, text="Распознавание", style="CardTitle.TLabel").grid(
        row=0, column=0, columnspan=3, sticky="w")
    ttk.Label(card_recog, text="Модель, устройство и язык", style="CardSub.TLabel").grid(
        row=1, column=0, columnspan=3, sticky="w", pady=(2, S["s"]))
    card_recog.columnconfigure(0, weight=3)
    card_recog.columnconfigure(1, weight=2)
    card_recog.columnconfigure(2, weight=2)
    ttk.Label(card_recog, text="МОДЕЛЬ", style="CardKicker.TLabel").grid(row=2, column=0, sticky="w")
    ttk.Label(card_recog, text="УСТРОЙСТВО", style="CardKicker.TLabel").grid(
        row=2, column=1, sticky="w", padx=(S["m"], 0))
    ttk.Label(card_recog, text="ЯЗЫК", style="CardKicker.TLabel").grid(
        row=2, column=2, sticky="w", padx=(S["m"], 0))
    cb_model = ttk.Combobox(card_recog, textvariable=v_model, values=MODEL_LIST, width=18, state="readonly")
    cb_model.grid(row=3, column=0, sticky="ew", pady=(S["xs"], 0), padx=(0, S["m"]))
    cb_dev = ttk.Combobox(card_recog, textvariable=v_dev, values=list(DEV_MAP), width=12, state="readonly")
    cb_dev.grid(row=3, column=1, sticky="ew", pady=(S["xs"], 0), padx=(0, S["m"]))
    cb_lang = ttk.Combobox(card_recog, textvariable=v_lang, values=list(LANG_MAP), width=11, state="readonly")
    cb_lang.grid(row=3, column=2, sticky="ew", pady=(S["xs"], 0))
    ttk.Label(card_recog, text="ЛОКАЛЬНАЯ ОБРАБОТКА", style="CardKicker.TLabel").grid(
        row=5, column=0, columnspan=3, sticky="w", pady=(S["m"], 0))
    ttk.Label(card_recog, style="CardSub.TLabel", justify="left", wraplength=380,
              text="Аудио и видео остаются на компьютере. Модель загрузится при первом запуске.").grid(
        row=6, column=0, columnspan=3, sticky="w", pady=(S["xs"], 0))

    ttk.Label(card_fmt, text="Формат вывода", style="CardTitle.TLabel").grid(
        row=0, column=0, columnspan=2, sticky="w")
    ttk.Label(card_fmt, text="Что сохранить рядом с расшифровкой", style="CardSub.TLabel").grid(
        row=1, column=0, columnspan=2, sticky="w", pady=(2, S["s"]))
    card_fmt.columnconfigure(0, weight=1)
    card_fmt.columnconfigure(1, weight=1)
    ttk.Checkbutton(card_fmt, text=".txt с таймкодами (структурированный)", variable=v_struct,
                    style="Card.TCheckbutton", command=save_cfg).grid(
        row=2, column=0, columnspan=2, sticky="w", pady=(0, S["xs"]))
    ttk.Checkbutton(card_fmt, text="субтитры .srt", variable=v_srt,
                    style="Card.TCheckbutton", command=save_cfg).grid(
        row=3, column=0, sticky="w", pady=(0, S["xs"]))
    ttk.Checkbutton(card_fmt, text="разделять по участникам (диаризация)", variable=v_diar,
                    style="Card.TCheckbutton", command=save_cfg).grid(
        row=3, column=1, sticky="w", pady=(0, S["xs"]), padx=(S["m"], 0))

    def on_main_ai_toggle():
        """Включение ИИ-саммари прямо в блоке «Формат вывода» главного окна."""
        save_cfg()
        if v_ai_on.get():
            status("ИИ-саммари включено · шаблон: " + v_prompt_tpl.get() + " (текст — в «Настройках»)")
        else:
            status("ИИ-саммари выключено")

    ttk.Checkbutton(card_fmt, text="саммари (конспект) нейросетью", variable=v_ai_on,
                    style="Card.TCheckbutton", command=on_main_ai_toggle).grid(
        row=4, column=0, columnspan=2, sticky="w", pady=(0, S["xs"]))

    def on_main_tpl(*_):
        """Смена шаблона промпта прямо в главном окне (без захода в настройки)."""
        label = v_prompt_tpl.get()
        t = next((x for x in AI_PROMPT_TEMPLATES if x[1] == label), None)
        if not t:
            ai_template_id["v"] = "custom"
            v_tpl_hint.set("Свой текст промпта — отредактируйте поле ниже.")
            status("Свой текст промпта можно изменить в «Настройках»")
            save_cfg()
            return
        ai_template_id["v"] = t[0]
        ai_prompt_text["v"] = t[3]
        v_tpl_hint.set(t[2])
        _sync = state.get("_sync_settings_prompt")
        if callable(_sync):
            _sync(t[3])
        status("Шаблон промпта: " + t[1] + " (текст промпта — в «Настройках»)")
        save_cfg()

    ttk.Label(card_fmt, text="ШАБЛОН ПРОМПТА (ИИ)", style="CardKicker.TLabel").grid(
        row=5, column=0, columnspan=2, sticky="w", pady=(S["m"], 0))
    cb_tpl_main = ttk.Combobox(
        card_fmt, textvariable=v_prompt_tpl, state="readonly", width=30,
        values=[t[1] for t in AI_PROMPT_TEMPLATES] + [AI_PROMPT_CUSTOM_LABEL])
    cb_tpl_main.grid(row=6, column=0, columnspan=2, sticky="ew", pady=(S["xs"], 0))
    cb_tpl_main.bind("<<ComboboxSelected>>", on_main_tpl)
    cb_tpl_main.bind("<MouseWheel>", lambda e: "break")  # колесо не должно случайно менять шаблон

    cb_dev.bind("<<ComboboxSelected>>", save_cfg)
    cb_lang.bind("<<ComboboxSelected>>", save_cfg)

    # ----- добавление файлов -----
    card2 = ttk.Frame(root, style="Card.TFrame", padding=(S["l"], S["m"]))
    card2.pack(fill="x", padx=S["xxl"], pady=(0, S["m"]))
    card2.columnconfigure(0, weight=1)

    def dialog_dir():
        """Стартовая папка диалогов: последняя выбранная, слежение, проект или «Видео»."""
        for cand in (state.get("last_dir"), state.get("watch_dir"), v_project.get().strip(),
                     str(Path.home() / "Videos")):
            try:
                if cand and Path(cand).is_dir():
                    return str(cand)
            except OSError:
                pass
        return str(Path.home())

    def add_files(paths, report=True):
        added, skipped, dup = 0, 0, 0
        skipped_ext = set()
        for p in paths:
            p = Path(p)
            if not p.exists():
                skipped += 1
                continue
            if p.suffix.lower() not in MEDIA_EXT:
                skipped += 1
                if p.suffix:
                    skipped_ext.add(p.suffix.lower())
                continue
            key = str(p)
            if tree.exists(key):
                dup += 1
                continue
            dur = probe_duration(p)
            est = estimate(v_model.get(), resolved_dev(), dur)
            tree.insert("", "end", iid=key, values=(
                p.name, fmt_dur(dur), "≈ " + fmt_time(est) if est else "?", "ожидает", ""),
                tags=("wait",))
            added += 1
        if added:
            update_total()
        if report:
            if added:
                extra = []
                if skipped:
                    extra.append("пропущено: " + str(skipped))
                if dup:
                    extra.append("уже в очереди: " + str(dup))
                status("Добавлено файлов: " + str(added) +
                       (" (" + ", ".join(extra) + ")" if extra else ""))
            elif dup:
                status("Эти файлы уже есть в очереди")
            elif skipped:
                exts = ", ".join(sorted(skipped_ext)) or "неизвестные"
                status("Файлы не добавлены — неподдерживаемый формат: " + exts)
            else:
                status("Файлы не выбраны")
        return added, skipped, dup

    def pick_files():
        paths = filedialog.askopenfilenames(
            parent=root,
            title="Выберите аудио/видео файлы",
            initialdir=dialog_dir(),
            filetypes=[("Все файлы", "*.*"),
                       ("Аудио и видео", " ".join("*" + e for e in sorted(MEDIA_EXT)))])
        if paths:
            state["last_dir"] = str(Path(paths[0]).parent)
            save_cfg()
            add_files(paths)

    def pick_folder_files():
        d = filedialog.askdirectory(parent=root, title="Папка с файлами для обработки",
                                    initialdir=dialog_dir())
        if d:
            state["last_dir"] = d
            save_cfg()
            add_files(sorted(Path(d).iterdir()))

    row_add = ttk.Frame(card2, style="Inner.TFrame")
    row_add.grid(row=0, column=0, sticky="ew")
    b_files = ttk.Button(row_add, text="Выбрать файлы…", style="Soft.TButton", command=pick_files)
    b_folder = ttk.Button(row_add, text="Обработать папку…", command=pick_folder_files)
    b_files.pack(side="left")
    b_folder.pack(side="left", padx=(S["s"], 0))
    ttk.Label(row_add, text="или перетащите файлы в окно",
              style="CardMuted.TLabel").pack(side="left", padx=(S["m"], 0))
    folders_panel = ttk.Frame(card2, style="Inner.TFrame")
    folders_open = {"v": False}
    btn_folders = ttk.Button(row_add, text="Папки и слежение ▾", style="GhostCard.TButton",
                             command=lambda: set_folders_visible(not folders_open["v"]))
    btn_folders.pack(side="right")

    # ----- слежение и папка проекта (компактный раскрывающийся блок) -----
    row_watch = ttk.Frame(folders_panel, style="Inner.TFrame")
    row_watch.pack(fill="x", pady=(S["m"], 0))
    ttk.Label(row_watch, text="СЛЕЖЕНИЕ ЗА ПАПКОЙ", style="CardKicker.TLabel").pack(
        side="left", padx=(0, S["m"]))
    ent_watch = ttk.Entry(row_watch, textvariable=v_watch)
    ent_watch.pack(side="left", fill="x", expand=True)

    def pick_watch():
        d = filedialog.askdirectory(title="Папка для слежения")
        if d:
            v_watch.set(d)
            save_cfg()
            update_folders_label()

    def toggle_watch():
        if state["watching"]:
            state["watching"] = False
            btn_watch.config(text="▶  Возобновить")
            status("Слежение остановлено")
            save_cfg()
            update_folders_label()
            return
        d = Path(v_watch.get().strip())
        if not d.is_dir():
            messagebox.showwarning("Транскрибатор", "Выберите существующую папку для слежения.")
            return
        state["watch_dir"] = str(d)
        state["seen"] = {str(p) for p in d.iterdir() if p.is_file()}
        state["watching"] = True
        btn_watch.config(text="Остановить")
        status(f"Слежу за {d} — новые файлы попадут в очередь")
        save_cfg()
        update_folders_label()
        threading.Thread(target=watch_loop, args=(d,), daemon=True).start()

    def file_ready(p: Path, prev_size) -> bool:
        """Файл готов: размер не менялся между проверками и он не занят другим процессом."""
        try:
            size = p.stat().st_size
        except OSError:
            return False
        if prev_size is None or size != prev_size or size == 0:
            return False
        try:
            os.rename(str(p), str(p))  # на Windows упадёт, если файл открыт без share (OBS и т.п.)
        except OSError:
            return False
        try:
            with open(p, "ab"):  # дополнительная проверка доступа на запись
                pass
        except OSError:
            return False
        return True

    def watch_loop(d: Path):
        stable = {}  # путь -> (размер, сколько проверок подряд размер не менялся)
        while state["watching"]:
            try:
                seen_now = set()
                for p in d.iterdir():
                    key = str(p)
                    if not p.is_file() or p.suffix.lower() not in MEDIA_EXT or key in state["seen"]:
                        continue
                    seen_now.add(key)
                    try:
                        size = p.stat().st_size
                    except OSError:
                        continue
                    prev = stable.get(key)
                    if prev and file_ready(p, prev[0]) and prev[1] >= 2:
                        # размер стабилен 3 проверки подряд (~6 сек) и файл не занят
                        stable.pop(key, None)
                        state["seen"].add(key)
                        q.put(("add", p))
                    elif prev and prev[0] == size:
                        stable[key] = (size, prev[1] + 1)
                    else:
                        stable[key] = (size, 1)
                # убрать из ожидания исчезнувшие файлы
                for key in [k for k in stable if k not in seen_now]:
                    stable.pop(key, None)
            except Exception as e:
                log("watch:", e)
            time.sleep(2)

    ttk.Button(row_watch, text="Обзор…", width=8, command=pick_watch).pack(side="left", padx=(S["s"], S["s"]))
    btn_watch = ttk.Button(row_watch, text="▶  Начать слежение", width=19, command=toggle_watch)
    btn_watch.pack(side="left")
    ttk.Checkbutton(row_watch, text="обрабатывать автоматически", variable=v_auto,
                    style="Card.TCheckbutton", command=save_cfg).pack(side="left", padx=S["m"])

    row_proj = ttk.Frame(folders_panel, style="Inner.TFrame")
    row_proj.pack(fill="x", pady=(S["s"], 0))
    ttk.Label(row_proj, text="ПАПКА ПРОЕКТА", style="CardKicker.TLabel").pack(
        side="left", padx=(0, S["m"]))
    ent_proj = ttk.Entry(row_proj, textvariable=v_project)
    ent_proj.pack(side="left", fill="x", expand=True)

    def pick_project():
        d = filedialog.askdirectory(title="Куда переносить файл и результаты после обработки")
        if d:
            v_project.set(d)
            save_cfg()
            update_folders_label()

    def clear_project():
        v_project.set("")
        save_cfg()
        update_folders_label()

    ttk.Button(row_proj, text="Обзор…", width=8, command=pick_project).pack(side="left", padx=(S["s"], S["s"]))
    ttk.Button(row_proj, text="✕  Не переносить", command=clear_project).pack(side="left")
    ttk.Label(row_proj, style="CardMuted.TLabel",
              text="пусто — рядом с исходником"
              ).pack(side="left", padx=S["m"])

    def update_folders_label():
        if folders_open["v"]:
            btn_folders.config(text="Свернуть папки ▴", style="GhostCard.TButton")
        elif state["watching"]:
            btn_folders.config(text="● Слежение включено ▾", style="ActiveGhostCard.TButton")
        elif v_watch.get().strip() or v_project.get().strip():
            btn_folders.config(text="Папки настроены ▾", style="GhostCard.TButton")
        else:
            btn_folders.config(text="Папки и слежение ▾", style="GhostCard.TButton")

    def set_folders_visible(show):
        folders_open["v"] = bool(show)
        if show:
            folders_panel.grid(row=1, column=0, sticky="ew")
            folders_panel.tkraise()
        else:
            folders_panel.grid_remove()
        update_folders_label()

    # Блок папок по умолчанию свёрнут, чтобы очередь была просторной;
    # активное слежение видно по зелёной метке на кнопке.
    set_folders_visible(False)

    # ----- нижняя панель действий (пакуем первой, чтобы не обрезалась) -----
    bottom = ttk.Frame(root, style="Dock.TFrame", padding=(S["xxl"], S["m"], S["xxl"], S["m"]))
    bottom.pack(side="bottom", fill="x")
    btns = ttk.Frame(bottom, style="Dock.TFrame")   # сетка из 6 равных колонок
    btns.pack(fill="x")
    for _c in range(6):
        btns.columnconfigure(_c, weight=1, uniform="act", pad=0)

    def status(t):
        lbl_status.config(text=t)
        root.update_idletasks()

    def clear_done():
        for iid in list(tree.get_children()):
            if tree.item(iid, "values")[3].startswith("готово"):
                tree.delete(iid)
        update_total()

    def artifact_path(iid, key):
        """Актуальный путь файла строки (txt/srt/ai/src).
        Если запомненный файл исчез, ищем его в папке последнего переноса."""
        rec = dict(state["artifacts"].get(iid) or {})
        if state["results"].get(iid):
            rec.setdefault("txt", state["results"][iid])
        if key != "txt" and not rec.get(key) and rec.get("txt"):
            # строки без учёта файлов: путь выводим из .txt, но только если файл существует
            suffix = {"ai": ".ai.txt", "srt": ".srt"}.get(key, "")
            if suffix:
                derived = Path(rec["txt"]).with_suffix(suffix)
                if derived.exists():
                    rec[key] = str(derived)
        cand = [Path(rec[key])] if rec.get(key) else []
        last = state.get("last_move_dir")
        if last:
            for c in list(cand):
                cand.append(Path(last) / c.name)
                for n in range(1, 6):
                    cand.append(Path(last) / f"{c.stem}_{n}{c.suffix}")
        for c in cand:
            try:
                if c.exists():
                    return c
            except OSError:
                pass
        return cand[0] if cand else None

    def try_open(path):
        """Открыть файл/папку и, если система отказала, сказать почему (вместо тишины)."""
        try:
            open_file(path)
        except Exception as e:
            log("открытие:", path, e)
            messagebox.showinfo("Транскрибатор",
                                "Не удалось открыть:\n" + str(path) + "\n\n" + str(e))

    def open_result():
        sel = tree.selection()
        if not sel:
            messagebox.showinfo("Транскрибатор", "Выберите обработанный файл в списке.")
            return
        txt = artifact_path(sel[0], "txt")
        if txt and txt.exists():
            try_open(txt)
        elif txt:
            messagebox.showinfo("Транскрибатор", "Файл результата не найден:\n" + str(txt) +
                                "\n\nВозможно, его перенесли вне программы.")
        else:
            messagebox.showinfo("Транскрибатор", "Для этого файла результат ещё не готов.")

    def open_ai():
        """Открыть конспект нейросети (.ai.txt) для выбранного файла."""
        sel = tree.selection()
        if not sel:
            messagebox.showinfo("Транскрибатор", "Выберите обработанный файл в списке.")
            return
        ai = artifact_path(sel[0], "ai")
        if ai and ai.exists():
            try_open(ai)
        elif ai:
            messagebox.showinfo("Транскрибатор", "Файл конспекта не найден:\n" + str(ai))
        else:
            messagebox.showinfo("Транскрибатор",
                                "Конспекта пока нет — включите «отправлять текст нейросети» в настройках.")

    def open_folder():
        """Открыть папку, где лежит результат выбранного файла."""
        sel = tree.selection()
        if not sel:
            messagebox.showinfo("Транскрибатор", "Выберите файл в списке.")
            return
        txt = artifact_path(sel[0], "txt")
        folder = txt.parent if txt else Path(sel[0]).parent
        if folder.exists():
            try_open(folder)
        else:
            messagebox.showinfo("Транскрибатор", "Папка не найдена: " + str(folder))

    # строки действий — в одной сетке из 6 равных колонок (uniform), поэтому
    # кнопки во всех рядах имеют строго одинаковую ширину
    def remove_selected():
        """Убрать выбранные строки из очереди (только те, что ещё не в работе)."""
        removed, skipped = 0, 0
        for iid in tree.selection():
            vals = tree.item(iid, "values")
            if vals[3] == "обрабатываю…":
                skipped += 1
                continue
            state["seen"].add(str(iid))  # слежение не должно добавить его снова
            state["results"].pop(iid, None)
            state["artifacts"].pop(iid, None)
            state["topics"].pop(iid, None)
            tree.delete(iid)
            removed += 1
        if removed:
            update_total()
            status(f"Убрано из очереди: {removed}" + (f", пропущено (уже в работе): {skipped}" if skipped else ""))
        elif skipped:
            status("Файл уже обрабатывается — дождитесь завершения или нажмите «Остановить обработку»")

    def stop_now():
        if not state["busy"]:
            status("Обработка не идёт")
            return
        state["stop_now"] = True
        state["stop"] = True
        status("Останавливаю обработку…")

    def retry_selected():
        """Сбросить выбранные строки в «ожидает» и запустить обработку заново
        (например, с другой моделью распознавания или другими настройками ИИ)."""
        if state["busy"]:
            status("Идёт обработка — сначала остановите её или дождитесь завершения")
            return
        sel = tree.selection()
        if not sel:
            status("Выберите в очереди файлы для повторной обработки")
            return
        n = 0
        for iid in sel:
            vals = list(tree.item(iid, "values"))
            if vals[3] == "обрабатываю…":
                continue
            p = Path(iid)
            dur = probe_duration(p)
            est = estimate(v_model.get(), resolved_dev(), dur)
            vals[0] = p.name
            vals[2] = "≈ " + fmt_time(est) if est else "?"
            vals[3] = "ожидает"
            vals[4] = ""
            tree.item(iid, values=vals, tags=("wait",))
            state["results"].pop(iid, None)
            state["artifacts"].pop(iid, None)
            state["topics"].pop(iid, None)
            n += 1
        if n:
            status(f"Повторная обработка: {n} файл(ов) — запускаю…")
            start_processing(auto=False)
        else:
            status("Выбранные файлы сейчас обрабатываются")

    def play_selected():
        sel = tree.selection()
        if not sel:
            messagebox.showinfo("Транскрибатор", "Выберите файл в списке.")
            return
        p = Path(sel[0])
        if p.exists():
            try_open(p)
        else:
            messagebox.showinfo("Транскрибатор", "Файл не найден:\n" + str(p))

    def rename_selected():
        sel = tree.selection()
        if len(sel) != 1:
            status("Для переименования выберите один файл в очереди")
            return
        iid = sel[0]
        if tree.item(iid, "values")[3] == "обрабатываю…":
            status("Файл обрабатывается — переименование недоступно")
            return
        old = Path(iid)
        new_stem = simpledialog.askstring("Переименовать", "Новое имя файла (без расширения):",
                                          initialvalue=old.stem, parent=root)
        if new_stem is None:
            return
        new_stem = re.sub(r'[\\/:*?"<>|\r\n\t]+', " ", new_stem).strip(" .")
        if not new_stem:
            messagebox.showwarning("Транскрибатор", "Имя файла не может быть пустым.")
            return
        new = old.with_name(new_stem + old.suffix)
        if new == old:
            return
        if new.exists():
            messagebox.showwarning("Транскрибатор", "Файл с таким именем уже существует:\n" + str(new))
            return
        try:
            old.rename(new)
        except OSError as e:
            messagebox.showwarning("Транскрибатор", "Не удалось переименовать файл:\n" + str(e))
            return
        vals = list(tree.item(iid, "values"))
        tags = tree.item(iid, "tags")
        idx = tree.index(iid)
        topic = state["topics"].get(iid)
        vals[0] = new.name + (f" — {topic}" if topic else "")
        tree.delete(iid)
        tree.insert("", idx, iid=str(new), values=vals, tags=tags)
        for store in ("results", "artifacts", "topics"):
            if iid in state[store]:
                state[store][str(new)] = state[store].pop(iid)
        art = state["artifacts"].get(str(new))
        if isinstance(art, dict) and str(art.get("src", "")) == str(old):
            art["src"] = str(new)
        state["seen"].add(str(new))
        state["seen"].add(str(old))
        tree.selection_set(str(new))
        status(f"Переименовано: {old.name} → {new.name}")

    def delete_selected():
        sel = list(tree.selection())
        if not sel:
            status("Выберите файлы в очереди для удаления")
            return
        todo = [iid for iid in sel if tree.item(iid, "values")[3] != "обрабатываю…"]
        if not todo:
            status("Файл обрабатывается — удаление недоступно")
            return
        names = "\n".join("• " + Path(iid).name for iid in todo[:10])
        if len(todo) > 10:
            names += f"\n… и ещё {len(todo) - 10}"
        if not messagebox.askyesno("Удалить файлы",
                                   "Удалить выбранные файлы с диска?\n\n" + names +
                                   "\n\nРезультаты распознавания останутся на месте.",
                                   parent=root, icon="warning"):
            return
        deleted, failed = 0, []
        for iid in todo:
            p = Path(iid)
            try:
                if p.exists():
                    p.unlink()
                deleted += 1
            except OSError as e:
                failed.append(f"{p.name}: {e}")
                continue
            state["seen"].add(str(iid))
            state["results"].pop(iid, None)
            state["artifacts"].pop(iid, None)
            state["topics"].pop(iid, None)
            tree.delete(iid)
        update_total()
        if failed:
            log("удаление файлов:", failed)
            messagebox.showwarning("Транскрибатор", "Не удалось удалить:\n" + "\n".join(failed[:8]), parent=root)
        status(f"Удалено файлов: {deleted}" + (f", ошибок: {len(failed)}" if failed else ""))

    def send_selected():
        """Скопировать исходник и готовые результаты выбранных строк в выбранную папку."""
        sel = list(tree.selection())
        if not sel:
            status("Выберите файлы в очереди для пересылки")
            return
        d = filedialog.askdirectory(parent=root, title="Куда переслать выбранные файлы",
                                    initialdir=dialog_dir())
        if not d:
            return
        dest = Path(d)
        copied, failed = 0, 0

        def unique_dst(name):
            cand = dest / name
            n = 1
            while cand.exists():
                cand = dest / f"{Path(name).stem} ({n}){Path(name).suffix}"
                n += 1
            return cand

        for iid in sel:
            files = []
            src = Path(iid)
            if src.exists():
                files.append(src)
            for key in ("txt", "srt", "ai"):
                ap = artifact_path(iid, key)
                if ap and ap.exists() and ap not in files:
                    files.append(ap)
            for f in files:
                try:
                    shutil.copy2(f, unique_dst(f.name))
                    copied += 1
                except OSError as e:
                    log("пересылка:", f, e)
                    failed += 1
        status(f"Переслано файлов: {copied} → {dest}" + (f" (ошибок: {failed})" if failed else ""))

    def explorer_selected():
        sel = tree.selection()
        if not sel:
            messagebox.showinfo("Транскрибатор", "Выберите файл в списке.")
            return
        p = Path(sel[0])
        if not p.exists():
            messagebox.showinfo("Транскрибатор", "Файл не найден:\n" + str(p))
            return
        try:
            if IS_WIN:
                subprocess.Popen(["explorer", "/select,", str(p)])
            else:
                try_open(p.parent)
        except Exception as e:
            log("проводник:", e)
            try_open(p.parent)

    btn_start = ttk.Button(btns, text="▶  Начать обработку", style="Accent.TButton",
                           command=lambda: start_processing(auto=False))
    btn_start.grid(row=0, column=0, columnspan=2, sticky="ew", padx=(S["xs"], S["xs"]), pady=(0, S["s"]))
    btn_stop_now = ttk.Button(btns, text="■ Остановить обработку", style="Danger.TButton",
                              command=stop_now)
    btn_stop_now.grid(row=0, column=2, columnspan=2, sticky="ew", padx=(S["xs"], S["xs"]), pady=(0, S["s"]))
    btn_retry = ttk.Button(btns, text="↻  Повторить обработку", style="Peer.TButton",
                           command=retry_selected)
    btn_retry.grid(row=0, column=4, columnspan=2, sticky="ew", padx=(S["xs"], S["xs"]), pady=(0, S["s"]))
    btn_stop = ttk.Button(btns, text="■  Стоп после текущего",
                          command=lambda: state.update(stop=True))
    btn_stop.grid(row=1, column=0, columnspan=2, sticky="ew", padx=(S["xs"], S["xs"]), pady=(0, S["xs"]))
    u_remove = ttk.Button(btns, text="✕  Убрать из очереди", command=remove_selected)
    u_result = ttk.Button(btns, text="Открыть результат", command=open_result)
    u_ai = ttk.Button(btns, text="Открыть конспект", command=open_ai)
    u_folder = ttk.Button(btns, text="Папка с результатом", command=open_folder)
    for _i, _b in enumerate((u_remove, u_result, u_ai, u_folder)):
        _b.grid(row=1, column=2 + _i, sticky="ew", padx=(S["xs"], S["xs"]), pady=(0, S["xs"]))
    u_play = ttk.Button(btns, text="▶  Проиграть", style="Dock.TButton", command=play_selected)
    u_rename = ttk.Button(btns, text="Переименовать", style="Dock.TButton", command=rename_selected)
    u_send = ttk.Button(btns, text="Переслать в папку…", style="Dock.TButton", command=send_selected)
    u_explorer = ttk.Button(btns, text="Показать в папке", style="Dock.TButton", command=explorer_selected)
    u_clean = ttk.Button(btns, text="Очистить готовые", style="Dock.TButton", command=clear_done)
    u_delete = ttk.Button(btns, text="Удалить файл", style="Dock.TButton", command=delete_selected)
    for _i, _b in enumerate((u_play, u_rename, u_send, u_explorer, u_clean, u_delete)):
        _b.grid(row=2, column=_i, sticky="ew", padx=(S["xs"], S["xs"]))

    bar = ttk.Progressbar(bottom, mode="determinate", style="accent.Horizontal.TProgressbar")
    bar.pack(fill="x", pady=(0, S["m"]), before=btns)
    statusrow = ttk.Frame(bottom, style="Dock.TFrame")
    statusrow.pack(fill="x", pady=(S["s"], 0))
    lbl_status = ttk.Label(statusrow, text="Готов к работе", style="DockStatus.TLabel")
    lbl_status.pack(side="left")
    lbl_total = ttk.Label(statusrow, text="", style="DockMuted.TLabel", font=F["mono"])
    lbl_total.pack(side="right")

    # ----- очередь -----
    qcard = ttk.Frame(root, style="Card.TFrame", padding=(S["l"], S["m"], S["l"], S["l"]))
    qcard.pack(fill="both", expand=True, padx=S["xxl"], pady=(0, S["m"]))
    qhead = ttk.Frame(qcard, style="Inner.TFrame")
    qhead.pack(fill="x", pady=(0, S["s"]))
    ttk.Label(qhead, text="Очередь", style="CardTitle.TLabel").pack(side="left")
    lbl_qcount = ttk.Label(qhead, text="", style="CardSub.TLabel")
    lbl_qcount.pack(side="right")
    tree_holder = ttk.Frame(qcard, style="Inner.TFrame")
    tree_holder.pack(fill="both", expand=True)
    cols = ("file", "dur", "est", "status", "real")
    tsb = ttk.Scrollbar(tree_holder, orient="vertical")
    tsb.pack(side="right", fill="y")
    tree = ttk.Treeview(tree_holder, columns=cols, show="headings", height=10, yscrollcommand=tsb.set)
    tsb.config(command=tree.yview)
    tree.heading("file", text="ФАЙЛ")
    tree.heading("dur", text="ДЛИТЕЛЬНОСТЬ")
    tree.heading("est", text="ОЦЕНКА ВРЕМЕНИ")
    tree.heading("status", text="СТАТУС")
    tree.heading("real", text="ФАКТИЧЕСКИ")
    tree.column("file", width=400, minwidth=200, anchor="w", stretch=True)
    tree.column("dur", width=130, anchor="center", stretch=False)
    tree.column("est", width=160, anchor="center", stretch=False)
    tree.column("status", width=250, anchor="w", stretch=True)
    tree.column("real", width=120, anchor="center", stretch=False)
    tree.tag_configure("done", foreground=C["green"])
    tree.tag_configure("busy", foreground=C["accent2"])
    tree.tag_configure("error", foreground=C["red"])
    tree.tag_configure("wait", foreground=C["muted"])
    tree.pack(side="left", fill="both", expand=True)
    q_empty = ttk.Frame(tree_holder, style="Inner.TFrame")
    q_empty_title = ttk.Label(q_empty, text="Очередь пока пуста", style="CardTitle.TLabel")
    q_empty_title.pack()
    q_empty_sub = ttk.Label(q_empty, text="Добавьте аудио или видео кнопкой выше — файлы можно перетащить прямо в окно.",
                            style="CardSub.TLabel")
    q_empty_sub.pack(pady=(4, 0))

    def update_queue_empty():
        if tree.get_children():
            q_empty.place_forget()
            return
        h = tree_holder.winfo_height()
        if h > 1 and h < 185:
            if q_empty_sub.winfo_manager():
                q_empty_sub.pack_forget()
            q_empty.place(relx=0.5, rely=0.66, anchor="center")
        else:
            if not q_empty_sub.winfo_manager():
                q_empty_sub.pack(pady=(4, 0))
            q_empty.place(relx=0.5, rely=0.56, anchor="center")

    tree_holder.bind("<Configure>", lambda e: update_queue_empty())

    def on_double(event):
        sel = tree.selection()
        txt = artifact_path(sel[0], "txt") if sel else None
        if txt and txt.exists():
            try_open(txt)

    tree.bind("<Double-1>", on_double)
    tree.bind("<Return>", lambda e: on_double(e))
    tree.bind("<Delete>", lambda e: remove_selected())

    # ----- перетаскивание файлов в окно (Windows) -----
    # WndProc только складывает пути в очередь, разбирает их poll().
    if IS_WIN:
        try:
            hook_dropfiles_tree(root)
        except Exception as e:
            log("drag&drop:", e)

    def row_tag(status_text: str) -> str:
        if status_text.startswith("готово"):
            return "done"
        if status_text.startswith("ошибка"):
            return "error"
        if status_text == "обрабатываю…":
            return "busy"
        return "wait"

    def refresh_estimates(*_):
        dev = resolved_dev()
        for iid in tree.get_children():
            vals = list(tree.item(iid, "values"))
            if vals[3] == "ожидает":
                dur = probe_duration(Path(iid))
                est = estimate(v_model.get(), dev, dur)
                vals[2] = "≈ " + fmt_time(est) if est else "?"
                tree.item(iid, values=vals)
        update_total()
        save_cfg()

    cb_model.bind("<<ComboboxSelected>>", refresh_estimates)

    def update_total():
        total = 0.0
        have = False
        children = tree.get_children()
        lbl_qcount.config(text=f"Файлов: {len(children)}")
        update_queue_empty()
        for iid in children:
            vals = tree.item(iid, "values")
            if vals[3] == "ожидает":
                dur = probe_duration(Path(iid))
                est = estimate(v_model.get(), resolved_dev(), dur)
                if est:
                    total += est
                    have = True
        lbl_total.config(text=("В очереди: ≈ " + fmt_time(total)) if have
                         else "Очередь пуста — добавьте файлы или включите слежение")

    # ----- обработка -----
    def start_processing(auto=False):
        if state["busy"]:
            status("Обработка уже идёт — дождитесь завершения или нажмите «Стоп после текущего»")
            return
        pending = [iid for iid in tree.get_children() if tree.item(iid, "values")[3] == "ожидает"]
        if not pending:
            if not tree.get_children():
                status("Очередь пуста — добавьте файлы кнопкой «Выбрать файлы…» "
                       "или перетащите их в окно")
            else:
                status("Нет файлов в статусе «ожидает» — они уже обработаны или находятся в работе")
            return
        # фиксируем настройки до запуска потока (tkinter-переменные из потока читать нельзя)
        opts = {
            "model": v_model.get(), "device": DEV_MAP[v_dev.get()],
            "lang": LANG_MAP[v_lang.get()], "srt": v_srt.get(),
            "structured": v_struct.get(), "project_dir": v_project.get().strip(),
            "ai_on": v_ai_on.get(), "ai_cmd": v_ai_cmd.get(), "ai_prompt": ai_prompt_text["v"],
            "ai_mode": v_ai_mode.get(), "ai_region": v_ai_region.get(),
            "ai_model": v_ai_model.get().strip(),
            "oc_cli": v_oc_cli.get(), "oc_model": v_oc_model.get(),
            "oc_conn": v_oc_conn.get(), "oc_url": v_oc_url.get().strip(),
            "oc_key": load_oc_key(), "oc_variant": v_oc_variant.get().strip(),
            "go_model": v_go_model.get().strip(), "go_effort": v_go_effort.get().strip(),
            "whisper_prompt": whisper_prompt_text["v"], "diar": v_diar.get(),
        }
        state["busy"] = True
        state["stop"] = False
        state["stop_now"] = False
        state["auto_batch"] = auto
        state["auto_items"] = []
        btn_start.config(state="disabled")
        save_cfg()
        threading.Thread(target=worker, args=(pending, opts), daemon=True).start()

    def worker(pending, opts):
        try:
            dev = engine.ensure(opts["model"], opts["device"],
                                status=lambda t: q.put(("status", t)))
            q.put(("engine", dev))
            lang = opts["lang"]
            proj = opts["project_dir"]
            diar_ok = bool(opts.get("diar"))
            if diar_ok:
                try:
                    from diarization import ensure_diarization_models
                    ensure_diarization_models(BASE, status=lambda t: q.put(("status", t)))
                except Exception as e:
                    log("диаризация (модели):", traceback.format_exc())
                    diar_ok = False
                    q.put(("status", "Диаризация недоступна: " + str(e)[:110]))
            ai_prompt_eff = ai_prompt_with_topic(opts["ai_prompt"])
            stopped_now = False
            for iid in pending:
                if state.get("stop_now"):
                    stopped_now = True
                    break
                if state["stop"]:
                    q.put(("row", iid, "пропущен"))
                    continue
                p = Path(iid)
                q.put(("row", iid, "обрабатываю…"))
                q.put(("status", f"Распознаю: {p.name}"))
                t0 = time.time()
                try:
                    dur = probe_duration(p)

                    def _prog(f):
                        if state.get("stop_now"):
                            raise ProcessingStopped()
                        q.put(("progress", f))

                    segs3 = engine.transcribe(p, lang, progress=_prog, prompt=opts["whisper_prompt"])
                    if state.get("stop_now"):
                        raise ProcessingStopped()
                    segs = [(a, b, t, None) for (a, b, t) in segs3]
                    if diar_ok and any(str(t).strip() for a, b, t, spk in segs):
                        try:
                            q.put(("status", f"Определяю участников: {p.name}"))
                            from audio_utils import decode_audio_16k
                            from diarization import diarize_samples, label_segments
                            pcm = decode_audio_16k(p)
                            if state.get("stop_now"):
                                raise ProcessingStopped()
                            diar = diarize_samples(
                                pcm, BASE, status=lambda t: q.put(("status", t)),
                                should_stop=lambda: bool(state.get("stop_now")))
                            if state.get("stop_now"):
                                raise ProcessingStopped()
                            segs = label_segments(segs, diar)
                            q.put(("progress", 1.0))
                        except ProcessingStopped:
                            raise
                        except Exception as e:
                            log("диаризация:", traceback.format_exc())
                            q.put(("status", "Диаризация не удалась: " + str(e)[:110]))
                    dt = time.time() - t0
                    plain_text = format_segments_plain(segs)
                    ai_out = None
                    topic = ""
                    ai_body = None
                    if opts["ai_on"] and plain_text:
                        if state.get("stop_now"):
                            raise ProcessingStopped()
                        if opts["ai_mode"] == "api" and load_key():
                            q.put(("status", f"ИИ-обработка ({opts['ai_model']}): {p.name}"))
                            try:
                                ai_out = run_kimi_text(opts["ai_region"], opts["ai_model"],
                                                       ai_prompt_eff, plain_text)
                            except RuntimeError as e:
                                ai_out = None
                                q.put(("status", "Kimi API: " + str(e)))
                        elif opts["ai_mode"] == "go":
                            lvl = "#" + opts["go_effort"] if opts["go_effort"] else ""
                            q.put(("status", f"OpenCode Go ({opts['go_model']}{lvl}): {p.name}"))
                            try:
                                ai_out = run_opencode_go(opts["go_model"],
                                                         opts["go_effort"], ai_prompt_eff, plain_text)
                            except RuntimeError as e:
                                ai_out = None
                                msg = str(e)
                                q.put(("status", "OpenCode Go: " + msg))
                                if "402" in msg or "429" in msg or "лимит" in msg or "подписк" in msg:
                                    state["stop"] = True  # исчерпан тариф — нет смысла жечь оставшуюся очередь
                        elif opts["ai_mode"] == "opencode" and opts["oc_conn"] == "server" and opts["oc_url"].strip():
                            model_full = opts["oc_model"].strip()
                            if opts["oc_variant"] and "#" not in model_full:
                                model_full = model_full + "#" + opts["oc_variant"]
                            q.put(("status", f"OpenCode server ({model_full or 'модель по умолчанию'}): {p.name}"))
                            ai_out = run_opencode_server(opts["oc_url"], opts["oc_key"],
                                                         model_full, ai_prompt_eff, plain_text)
                        elif opts["ai_mode"] == "opencode" and opts["oc_cli"].strip():
                            model_full = opts["oc_model"].strip()
                            if opts["oc_variant"] and "#" not in model_full:
                                model_full = model_full + "#" + opts["oc_variant"]
                            q.put(("status", f"OpenCode ({model_full or 'модель по умолчанию'}): {p.name}"))
                            ai_out = run_opencode(opts["oc_cli"].strip(), model_full,
                                                  ai_prompt_eff, plain_text)
                        elif opts["ai_mode"] != "api" and opts["ai_cmd"].strip():
                            q.put(("status", f"ИИ-обработка: {p.name}"))
                            ai_out = run_ai(opts["ai_cmd"], ai_prompt_eff, plain_text)
                        else:
                            ai_out = None
                            q.put(("status", "ИИ-обработка включена, но не задан ключ/команда — пропускаю"))
                        if state.get("stop_now"):
                            raise ProcessingStopped()
                        if ai_out:
                            topic, ai_body = split_ai_topic(ai_out)
                    stem = p.stem + (f" — {topic}" if topic else "")
                    txt_path = p.with_name(stem + ".txt")
                    if opts["structured"]:
                        txt_path.write_text(format_segments_structured(segs) + "\n", encoding="utf-8")
                    else:
                        txt_path.write_text(plain_text + "\n", encoding="utf-8")
                    srt_path = None
                    if opts["srt"]:
                        srt_path = p.with_name(stem + ".srt")
                        srt_path.write_text(format_segments_srt(segs), encoding="utf-8")
                    ai_path = None
                    if ai_out:
                        ai_path = p.with_name(stem + ".ai.txt")
                        ai_text = (f"Тема: {topic}\n\n" if topic else "") + (ai_body or ai_out).strip() + "\n"
                        ai_path.write_text(ai_text, encoding="utf-8")
                    moved_note = ""
                    artifacts = {"src": p, "txt": txt_path}
                    if srt_path:
                        artifacts["srt"] = srt_path
                    if ai_path:
                        artifacts["ai"] = ai_path
                    if proj:
                        moved, move_errors = move_to_project(list(artifacts.values()), proj)
                        artifacts = {k: Path(moved.get(str(v), str(v))) for k, v in artifacts.items()}
                        txt_path = artifacts["txt"]
                        moved_note = " → проект"
                        if move_errors:
                            moved_note = " → проект (перенесено не всё)"
                            log("перенос в проект:", move_errors)
                    # уточняем калибровку скорости
                    if dur and dt > 0:
                        key = f"{opts['model']}|{dev}"
                        # у TinyASR/GigaAM почти нет накладных расходов на файл (модель уже в памяти)
                        overhead = 0.5 if is_cpu_model(opts["model"]) else OVERHEAD_S
                        f_new = dur / max(dt - overhead, 0.5)
                        old = state["measured"].get(key)
                        state["measured"][key] = round(f_new if old is None else (old + f_new) / 2, 2)
                        save_cfg()
                    q.put(("done", iid, dt, str(txt_path), moved_note,
                           {k: str(v) for k, v in artifacts.items()}, topic))
                except ProcessingStopped:
                    q.put(("row", iid, "ожидает"))
                    q.put(("status", "Обработка остановлена"))
                    stopped_now = True
                    break
                except Exception as e:
                    log(traceback.format_exc())
                    q.put(("row", iid, "ошибка: " + str(e)[:60]))
            if not stopped_now:
                q.put(("status", "Обработка завершена"))
        except Exception as e:
            log(traceback.format_exc())
            msg = str(e)
            low = msg.lower()
            if isinstance(e, ImportError):
                msg = "не удалось загрузить движок распознавания: " + msg
            elif any(k in low for k in ("connection", "connect", "timed out", "timeout",
                                         "download", "huggingface", "certificate", "ssl")):
                msg += " — проверьте интернет: при первом запуске модель скачивается"
            q.put(("status", "Ошибка запуска: " + msg))
        finally:
            q.put(("idle",))

    # ----- трей -----
    tray_icon = {"obj": None}

    def start_tray():
        if IS_MAC:
            return  # pystray на macOS требует Cocoa-цикл в главном потоке — трей отключаем,
                     # приложение живёт в Dock, закрытие окна = выход
        try:
            import pystray
            from PIL import Image, ImageDraw
            # зелёный круг с документом — отличается от синего микрофона «Диктовки»
            img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
            d = ImageDraw.Draw(img)
            d.ellipse((2, 2, 62, 62), fill=C["green"])
            d.rounded_rectangle((20, 12, 44, 52), 4, fill="white")
            for y in (23, 32, 41):
                d.line((26, y, 38, y), fill=C["green"], width=3)

            def show(icon, item):
                q.put(("toggle_window",))

            def quit_(icon, item):
                icon.stop()
                q.put(("quit",))

            icon = pystray.Icon("transcriber", img, "Транскрибатор", menu=pystray.Menu(
                pystray.MenuItem("Показать / скрыть", show, default=True),
                pystray.MenuItem("Выход", quit_)))
            tray_icon["obj"] = icon
            icon.run_detached()
        except Exception as e:
            log("трей:", e)

    def toggle_window():
        if root.state() == "withdrawn":
            root.deiconify()
            root.lift()
        else:
            root.withdraw()

    def center_on_root(win, w, h):
        """Расположить окно по центру главного окна программы."""
        root.update_idletasks()
        x = root.winfo_x() + max((root.winfo_width() - w) // 2, 0)
        y = root.winfo_y() + max((root.winfo_height() - h) // 2, 0)
        win.geometry(f"{w}x{h}+{max(x, 0)}+{max(y, 0)}")

    def show_done_dialog(items):
        """Всплывающее окно после автообработки: куда деть готовые файлы."""
        win = tk.Toplevel(root)
        win.title("Транскрибация завершена")
        win.configure(bg=C["bg"])
        win.transient(root)
        win.withdraw()  # появится сразу по центру, без «прыжка» из левого верхнего угла
        dark_titlebar(win)
        win.bind("<Escape>", lambda e: win.destroy())
        frame = ttk.Frame(win, style="Card.TFrame", padding=(S["xl"], S["l"]))
        frame.pack(fill="both", expand=True, padx=S["l"], pady=S["l"])

        def cur_dir():
            return Path(next(iter(items[0]["files"].values()))).parent

        # ряд действий — снизу, одним блоком: при любом шрифте/масштабе он остаётся
        # внутри окна (окно подстраивается под содержимое ниже)
        rowb = ttk.Frame(frame, style="Inner.TFrame")
        rowb.pack(side="bottom", fill="x", pady=(S["m"], 0))

        ttk.Label(frame, text=f"Обработано файлов: {len(items)}",
                  style="Section.TLabel", font=F["title"]).pack(anchor="w")
        lst = tk.Listbox(frame, height=min(6, max(3, len(items))), bg=C["panel2"],
                         fg=C["fg"], relief="flat", highlightthickness=0, font=F["body"],
                         activestyle="none", selectbackground=C["accentSel"],
                         selectforeground="#FFFFFF")
        for it in items:
            lst.insert("end", "•  " + it["name"])
        lst.pack(fill="both", expand=True, pady=(S["m"], S["s"]))
        lbl_loc = ttk.Label(frame, style="CardMuted.TLabel", wraplength=520, justify="left")
        lbl_loc.pack(anchor="w")

        def refresh_loc():
            lbl_loc.config(text="Сейчас файлы лежат:\n" + str(cur_dir()), font=F["mono"])

        refresh_loc()

        def move_all():
            d = filedialog.askdirectory(parent=win, title="Куда переместить готовые файлы")
            if not d:
                return
            failed = []
            for it in items:
                moved, errors = move_to_project(list(it["files"].values()), d)
                it["files"] = {k: moved.get(v, v) for k, v in it["files"].items()}
                failed.extend(errors)
                # что реально перенеслось — запоминаем сразу, даже если часть файлов
                # осталась на месте (иначе кнопки «Открыть…» ищут старый путь)
                state["artifacts"][it["iid"]] = dict(it["files"])
                if "txt" in it["files"]:
                    state["results"][it["iid"]] = it["files"]["txt"]
            state["last_move_dir"] = d
            refresh_loc()
            if failed:
                log("перенос из окна завершения:", failed)
                messagebox.showwarning(
                    "Транскрибатор",
                    f"Перенесено не всё: {len(failed)} файл(ов) осталось на прежнем месте.\n"
                    "Подробности — в transcriber.log", parent=win)
                status("Перенос завершён с ошибками — подробности в transcriber.log")
            else:
                status("Файлы перенесены в " + d)

        def open_loc():
            try_open(cur_dir())

        ttk.Button(rowb, text="Переместить в папку…", style="Accent.TButton",
                   command=move_all).pack(side="left")
        ttk.Button(rowb, text="Открыть расположение", command=open_loc).pack(side="left", padx=(S["s"], 0))
        ttk.Button(rowb, text="Оставить как есть", command=win.destroy).pack(side="right")

        # размер — по содержимому (а не 600x380): иначе при масштабе 125–150 %
        # кнопки и текст не помещаются в окно
        win.update_idletasks()
        w = max(620, win.winfo_reqwidth())
        h = max(360, win.winfo_reqheight())
        center_on_root(win, w, h)
        win.minsize(min(w, 560), min(h, 320))
        win.deiconify()
        win.focus_set()

    # ----- события из потоков -----
    def poll():
        quit_after = False
        try:
            # файлы, принесённые перетаскиванием (WndProc пишет их в очередь)
            for files in drain_dropped_files():
                add_files(files)
            while True:
                ev = q.get_nowait()
                kind = ev[0]
                if kind == "add":
                    add_files([ev[1]], report=False)
                    if v_auto.get():
                        start_processing(auto=True)
                elif kind == "row":
                    vals = list(tree.item(ev[1], "values"))
                    vals[3] = ev[2]
                    tree.item(ev[1], values=vals, tags=(row_tag(ev[2]),))
                    if str(ev[2]).startswith("ошибка"):
                        status("Файл не обработан — подробности в transcriber.log")
                elif kind == "done":
                    _, iid, dt, txt, note, files, topic = ev
                    topic = topic or ""
                    vals = list(tree.item(iid, "values"))
                    # в поле «ФАЙЛ» добавляется краткая тема встречи из саммари — проще искать
                    vals[0] = Path(iid).name + (f" — {topic}" if topic else "")
                    vals[3] = "готово → " + Path(txt).name + note
                    vals[4] = fmt_time(dt)
                    tree.item(iid, values=vals, tags=("done",))
                    state["results"][iid] = txt
                    state["artifacts"][iid] = dict(files)
                    if topic:
                        state["topics"][iid] = topic
                    else:
                        state["topics"].pop(iid, None)
                    if state["auto_batch"]:
                        state["auto_items"].append({"iid": iid, "name": vals[0], "files": files})
                    status(f"Готово: {Path(iid).name} за {fmt_time(dt)} — двойной клик открывает текст")
                    bar["value"] = 0
                elif kind == "progress":
                    bar["value"] = ev[1] * 100
                elif kind == "status":
                    status(ev[1])
                elif kind == "go_catalog":
                    _, models, err = ev
                    if models:
                        state["go_catalog"] = models
                        ids = [m["id"] for m in models]
                        try:
                            box = state.get("go_model_box_real")
                            if box is not None and box.winfo_exists():
                                box.config(values=ids)
                                if v_go_model.get() not in ids:
                                    v_go_model.set(ids[0])
                            upd = state.get("upd_go_efforts")
                            if callable(upd):
                                upd()
                        except tk.TclError:
                            pass  # окно настроек уже закрыто — каталог останется в state
                        status("Каталог OpenCode Go: " + str(len(ids)) + " моделей")
                    elif err:
                        status("Каталог Go: " + err)
                elif kind == "go_verify":
                    ok, err = ev[1], ev[2]
                    state["go_verified"] = bool(ok)
                    if ok:
                        status("OpenCode Go: связь с моделью подтверждена ✓")
                    else:
                        status("OpenCode Go: " + (err or "проверка не прошла"))
                    try:
                        rf = state.get("refresh_go_state")
                        if callable(rf):
                            rf()
                    except tk.TclError:
                        pass
                elif kind == "kimi_models":
                    _, models, err = ev
                    if models:
                        cb = state.get("cb_kmodel")
                        if cb is not None and cb.winfo_exists():
                            cb.config(values=models)
                        if v_ai_model.get() not in models:
                            v_ai_model.set(models[0])
                        save_cfg()
                        status("Каталог моделей обновлён: " + ", ".join(models))
                    else:
                        status("Не удалось получить каталог: " + (err or "?"))
                elif kind == "oc_models":
                    _, models, err = ev
                    if models:
                        oc_box = state.get("oc_model_box")
                        if oc_box is not None and oc_box.winfo_exists():
                            oc_box.config(values=models)
                        status("OpenCode: доступных моделей — " + str(len(models)))
                    else:
                        status("Список моделей OpenCode не получен: " + (err or "?"))
                elif kind == "engine":
                    lbl_engine.config(text="движок: видеокарта (CUDA)" if ev[1] == "cuda" else "движок: процессор")
                    if not lbl_engine.winfo_ismapped():
                        lbl_engine.pack(side="right", padx=S["l"])
                elif kind == "toggle_window":
                    toggle_window()
                elif kind == "quit":
                    on_close()
                    quit_after = True
                    break
                elif kind == "idle":
                    state["busy"] = False
                    state["stop_now"] = False
                    btn_start.config(state="normal")
                    update_total()
                    # если за время обработки в очередь упали новые файлы — продолжить автоматически
                    pending_left = [iid for iid in tree.get_children()
                                    if tree.item(iid, "values")[3] == "ожидает"]
                    if pending_left and v_auto.get() and not state["stop"]:
                        root.after(300, lambda: start_processing(auto=True))
                    # всплывающее окно после автоматической обработки из отслеживаемой папки
                    if state["auto_batch"] and state["auto_items"]:
                        items = state["auto_items"]
                        state["auto_items"] = []
                        if root.state() == "withdrawn":
                            root.deiconify()
                        show_done_dialog(items)
                    state["auto_batch"] = False
        except queue.Empty:
            pass
        except Exception:
            # одно неудачное событие не должно останавливать опрос очереди
            log("poll:", traceback.format_exc())
        if not quit_after:
            root.after(100, poll)

    def on_close():
        state["window_size"] = f"{root.winfo_width()}x{root.winfo_height()}"  # запоминаем размер
        save_cfg()  # сначала сохранить (watching=True уйдёт в конфиг)...
        state["watching"] = False  # ...и только потом остановить поток слежения
        try:
            if tray_icon["obj"]:
                tray_icon["obj"].stop()
        except Exception:
            pass
        root.destroy()

    root.protocol("WM_DELETE_WINDOW", on_close)
    # горячие клавиши основного экрана (2.1.1: каждый указательный путь — с клавиатурным)
    def _hot(fn):
        def h(e):
            if isinstance(e.widget, tk.Text):
                return  # в текстовых полях Ctrl+O остаётся штатным
            fn()
        return h
    root.bind_all("<Control-o>", _hot(pick_files))
    root.bind_all("<Control-O>", _hot(pick_folder_files))
    # штатная кнопка сворачивания Windows — прячет окно в трей, а не в панель задач
    def on_minimize(_e):
        if IS_WIN and root.state() == "iconic":
            root.after(30, root.withdraw)
    root.bind("<Unmap>", on_minimize)
    start_tray()
    update_total()
    # запуск свёрнутой в трей, если так настроено
    if cfg.get("start_minimized") and tray_icon["obj"] is not None:
        root.after(400, root.withdraw)
    # возобновить слежение, если оно было включено до перезапуска
    if cfg.get("watching") and Path(v_watch.get().strip()).is_dir():
        root.after(800, toggle_watch)
    poll()
    root.mainloop()

def already_running() -> bool:
    """Защита от второй копии: мьютекс (Windows) или блокировка файла (macOS/Linux).
    На Windows при обнаружении копии выводит её окно наверх."""
    if IS_WIN:
        _ERROR_ALREADY_EXISTS = 183
        ctypes.windll.kernel32.CreateMutexW(None, False, "Local\\TranscriberSingleInstance")
        if ctypes.windll.kernel32.GetLastError() == _ERROR_ALREADY_EXISTS:
            _hwnd = ctypes.windll.user32.FindWindowW(None, "Транскрибатор — аудио/видео в текст")
            if _hwnd:
                ctypes.windll.user32.ShowWindow(_hwnd, 9)          # SW_RESTORE
                ctypes.windll.user32.SetForegroundWindow(_hwnd)
            return True
        return False
    try:
        import fcntl
        _lock = open(BASE / ".single_lock", "wb")
        fcntl.flock(_lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        return False
    except (ImportError, OSError):
        return True  # не смогли проверить — не мешаем запуску

if __name__ == "__main__":
    enable_dpi_awareness()
    if "--selftest" in sys.argv:
        selftest()
    else:
        try:
            if not already_running():
                run_gui()
        except Exception:
            log(traceback.format_exc())
            raise
