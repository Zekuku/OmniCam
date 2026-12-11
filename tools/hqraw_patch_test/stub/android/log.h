// Host-side stub of <android/log.h> for tools/hqraw_patch_test: the native patch files are compiled
// unchanged on the PC so their decision-config edits can be checked without a device.
#pragma once

#include <cstdarg>
#include <cstdio>

enum {
    ANDROID_LOG_UNKNOWN = 0,
    ANDROID_LOG_DEFAULT,
    ANDROID_LOG_VERBOSE,
    ANDROID_LOG_DEBUG,
    ANDROID_LOG_INFO,
    ANDROID_LOG_WARN,
    ANDROID_LOG_ERROR,
    ANDROID_LOG_FATAL,
    ANDROID_LOG_SILENT,
};

static inline int __android_log_print(int, const char *tag, const char *fmt, ...) {
    std::fprintf(stderr, "[%s] ", tag ? tag : "?");
    va_list args;
    va_start(args, fmt);
    std::vfprintf(stderr, fmt, args);
    va_end(args);
    std::fputc('\n', stderr);
    return 0;
}
