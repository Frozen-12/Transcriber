// Standalone SDK-image test, Android 15 x86_64 only. No microphone or system changes.
// ABI: hardware/libhardware/include_all/hardware/audio_effect.h and
// system/media/audio/include/system/audio_effect.h, android-15.0.0_r1.
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
    uint32_t low;
    uint16_t mid, high, clock;
    uint8_t node[6];
} Uuid;
typedef struct {
    Uuid type, uuid;
    uint32_t version, flags;
    uint16_t cpu, memory;
    char name[64], author[64];
} Descriptor;
typedef struct { size_t frames; int16_t *samples; } Buffer;
typedef struct {
    Buffer buffer;
    uint32_t rate, channels;
    void *provider[3];
    uint8_t format, access;
    uint16_t mask;
} Config;
typedef struct Effect **Handle;
struct Effect {
    int (*process)(Handle, Buffer *, Buffer *);
    int (*command)(Handle, uint32_t, uint32_t, void *, uint32_t *, void *);
};
typedef struct {
    uint32_t tag, version;
    const char *name, *author;
    int (*create)(const Uuid *, int32_t, int32_t, Handle *);
    int (*release)(Handle);
    int (*describe)(const Uuid *, Descriptor *);
} Library;

_Static_assert(sizeof(Config) == 56 && sizeof(Descriptor) == 172, "Expected Android LP64");
static const Uuid ns = {0xc06c8400, 0x8e06, 0x11e0, 0x9cb6, {0, 2, 0xa5, 0xd5, 0xc5, 0x1b}};
enum { INIT = 0, SET_CONFIG = 1, ENABLE = 3, DISABLE = 4, FRAME = 160 };

static void check(int status, const char *operation) {
    if (status != 0) {
        fprintf(stderr, "%s: %d\n", operation, status);
        exit(1);
    }
}

static void command(Handle h, uint32_t code, void *data, uint32_t size) {
    int result = -1;
    uint32_t bytes = sizeof(result);
    check((*h)->command(h, code, size, data, &bytes, &result), "command");
    check(result, "effect status");
}

// Each utterance starts a fresh NS instance. Append one silent frame to retain the tail.
static void process(Library *lib, int id, FILE *in, FILE *out, uint32_t samples) {
    Handle h = NULL;
    check(lib->create(&ns, id, id, &h), "create");
    command(h, INIT, NULL, 0);
    Config fmt[2] = {0};
    fmt[0] = (Config){.rate = 16000, .channels = 0x10, .format = 1, .access = 1, .mask = 30};
    fmt[1] = fmt[0];
    fmt[1].access = 0;
    command(h, SET_CONFIG, fmt, sizeof(fmt));
    command(h, ENABLE, NULL, 0);
    int16_t src[FRAME], dst[FRAME];
    Buffer a = {FRAME, src}, b = {FRAME, dst};
    for (uint32_t pos = 0; pos <= samples; pos += FRAME) {
        if (pos == samples) memset(src, 0, sizeof(src));
        else check(fread(src, sizeof(src), 1, in) != 1, "read");
        check((*h)->process(h, &a, &b), "process");
        check(fwrite(dst, sizeof(dst), 1, out) != 1, "write");
    }
    command(h, DISABLE, NULL, 0);
    check(lib->release(h), "release");
}

int main(int argc, char **argv) {
    if (argc != 4) return 2;
    void *so = dlopen(argv[1], RTLD_NOW);
    if (!so) { fprintf(stderr, "%s\n", dlerror()); return 1; }
    Library *lib = dlsym(so, "AELI");
    if (!lib || lib->tag != 0x41454c54 || lib->version >> 16 != 3) return 3;
    Descriptor desc = {0};
    check(lib->describe(&ns, &desc), "descriptor");
    check(desc.type.low != 0x58b4b260 || memcmp(&desc.uuid, &ns, sizeof(ns)), "NS UUID");
    printf("%s (%s)\n", desc.name, desc.author);
    FILE *in = fopen(argv[2], "rb"), *out = fopen(argv[3], "wb");
    if (!in || !out) return 4;
    uint32_t samples;
    int count = 0;
    while (fread(&samples, sizeof(samples), 1, in) == 1) {
        if (!samples || samples > 16000 * 60 || samples % FRAME) return 5;
        process(lib, ++count, in, out, samples);
    }
    check(ferror(in), "input");
    fclose(in);
    check(fclose(out), "output");
    printf("%d sessions\n", count);
    return 0;
}
