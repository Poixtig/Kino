// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <stddef.h>

extern int node_start_embedded(int argc, char **argv) __asm__("_ZN4node5StartEiPPc");

static int copy_arg(char *dst, size_t capacity, size_t *cursor, const char *src, char **slot) {
    if (!src || *cursor >= capacity) return -2;
    *slot = dst + *cursor;
    size_t pos = 0;
    while (src[pos] != '\0') {
        if (*cursor + 1 >= capacity) return -2;
        dst[(*cursor)++] = src[pos++];
    }
    dst[(*cursor)++] = '\0';
    return 0;
}

JNIEXPORT jint JNICALL Java_com_poixtig_kino_catpaw_NodeRuntime_run(
        JNIEnv *env, jclass clazz, jstring script, jstring root, jstring ready) {
    (void)clazz;
    if (!script || !root || !ready) return -1;

    char arena[16384];
    char *argv[6];
    size_t cursor = 0;
    jstring jargs[3] = {script, root, ready};

    if (copy_arg(arena, sizeof(arena), &cursor, "node", &argv[0]) != 0) return -2;

    for (int i = 0; i < 3; i++) {
        const char *utf = (*env)->GetStringUTFChars(env, jargs[i], NULL);
        if (!utf) return -1;
        int rc = copy_arg(arena, sizeof(arena), &cursor, utf, &argv[i + 1]);
        (*env)->ReleaseStringUTFChars(env, jargs[i], utf);
        if (rc != 0) return rc;
    }

    if (copy_arg(arena, sizeof(arena), &cursor, "--embedded", &argv[4]) != 0) return -2;
    argv[5] = NULL;
    return node_start_embedded(5, argv);
}
