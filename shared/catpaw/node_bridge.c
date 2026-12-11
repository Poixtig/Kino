// Copyright (C) 2026 Kino. SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>

extern int node_start_embedded(int, char **) __asm__("_ZN4node5StartEiPPc");

JNIEXPORT jint JNICALL Java_com_pilipala_catpaw_NodeRuntime_run(
        JNIEnv *env, jclass type, jstring script, jstring root, jstring ready) {
    (void)type;
    jstring input[3] = {script, root, ready};
    char storage[16384];
    char *argv[8];
    int used = 0;
    const char *args_template[7] = {
        "node",
        "--max-old-space-size=96",
        "--optimize-for-size",
        NULL,
        NULL,
        NULL,
        "--embedded"
    };
    for (int i = 0; i < 7; i++) {
        int is_java_arg = (i >= 3 && i <= 5);
        const char *value = is_java_arg
            ? (*env)->GetStringUTFChars(env, input[i - 3], 0)
            : args_template[i];
        if (!value) return -1;
        argv[i] = storage + used;
        int j = 0;
        while (value[j] && used < (int)sizeof(storage) - 1) storage[used++] = value[j++];
        int overflow = value[j] != 0;
        if (is_java_arg) (*env)->ReleaseStringUTFChars(env, input[i - 3], value);
        if (overflow) return -2;
        storage[used++] = 0;
    }
    argv[7] = 0;
    return node_start_embedded(7, argv);
}
