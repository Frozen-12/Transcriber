// Простая C-обёртка над whisper.cpp (C API) для вызова из Kotlin через JNA.
// Структуры whisper_full_params/whisper_context_params остаются на стороне C:
// наружу — только указатели, строки, числа и функция прогресса.
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "whisper.h"

typedef void (*tw_progress_fn)(int progress);

typedef struct tw_ctx {
    struct whisper_context *ctx;
    int n_segments;
    int lang_id;
    int n_threads;
    tw_progress_fn progress;
} tw_ctx;

static void tw_log_silent(enum ggml_log_level level, const char *text, void *user_data) {
    (void) level;
    (void) text;
    (void) user_data;
}

__attribute__((constructor))
static void tw_ctor(void) {
    whisper_log_set(tw_log_silent, NULL);
}

// Загрузить модель whisper.cpp (ggml .bin). n_threads <= 0 — по умолчанию (4).
tw_ctx *tw_init(const char *model_path, int n_threads) {
    if (!model_path || !model_path[0]) return NULL;
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    struct whisper_context *c = whisper_init_from_file_with_params(model_path, cp);
    if (!c) return NULL;
    tw_ctx *t = (tw_ctx *) calloc(1, sizeof(tw_ctx));
    if (!t) {
        whisper_free(c);
        return NULL;
    }
    t->ctx = c;
    t->n_threads = n_threads > 0 ? n_threads : 4;
    t->lang_id = -1;
    return t;
}

static void tw_progress_cb(struct whisper_context *ctx, struct whisper_state *state,
                           int progress, void *user_data) {
    (void) ctx;
    (void) state;
    tw_ctx *t = (tw_ctx *) user_data;
    if (t && t->progress) t->progress(progress);
}

// Распознать PCM 16 кГц моно float [-1..1]. language: "ru"/"en"/... или NULL/"auto" — автоопределение.
// prompt: начальная подсказка (термины) или NULL. progress: необязательный колбэк 0..100 (вызывается в этом же потоке).
// Возвращает 0 при успехе, иначе код ошибки whisper_full (<0 — ошибка аргументов/инициализации).
int tw_transcribe(tw_ctx *t, const float *pcm, int n_samples, const char *language,
                  const char *prompt, int n_threads, tw_progress_fn progress) {
    if (!t || !pcm || n_samples <= 0) return -1;
    struct whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = n_threads > 0 ? n_threads : t->n_threads;
    p.translate = false;
    p.no_context = true;          // как condition_on_previous_text=False в настольной версии
    p.no_timestamps = false;
    p.single_segment = false;
    p.print_special = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.token_timestamps = false;
    p.suppress_blank = true;
    p.suppress_nst = false;
    p.language = (language && language[0] && strcmp(language, "auto") != 0) ? language : NULL;
    p.initial_prompt = (prompt && prompt[0]) ? prompt : NULL;
    p.progress_callback = tw_progress_cb;
    p.progress_callback_user_data = t;
    t->progress = progress;
    t->n_segments = 0;
    t->lang_id = -1;
    int rc = whisper_full(t->ctx, p, pcm, n_samples);
    t->progress = NULL;
    if (rc != 0) return rc;
    t->n_segments = whisper_full_n_segments(t->ctx);
    t->lang_id = whisper_full_lang_id(t->ctx);
    if (progress) progress(100);
    return 0;
}

int tw_n_segments(tw_ctx *t) {
    return t ? t->n_segments : 0;
}

// Текст сегмента в UTF-8; указатель действителен до следующего вызова tw_transcribe/tw_free.
const char *tw_segment_text(tw_ctx *t, int i) {
    if (!t || i < 0 || i >= t->n_segments) return "";
    const char *s = whisper_full_get_segment_text(t->ctx, i);
    return s ? s : "";
}

long long tw_segment_t0_ms(tw_ctx *t, int i) {
    if (!t || i < 0 || i >= t->n_segments) return 0;
    return (long long) whisper_full_get_segment_t0(t->ctx, i) * 10;
}

long long tw_segment_t1_ms(tw_ctx *t, int i) {
    if (!t || i < 0 || i >= t->n_segments) return 0;
    return (long long) whisper_full_get_segment_t1(t->ctx, i) * 10;
}

int tw_lang_id(tw_ctx *t) {
    return t ? t->lang_id : -1;
}

const char *tw_lang_str(int id) {
    const char *s = whisper_lang_str(id);
    return s ? s : "";
}

void tw_free(tw_ctx *t) {
    if (!t) return;
    whisper_free(t->ctx);
    free(t);
}
