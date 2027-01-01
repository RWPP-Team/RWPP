/* JNI scalar widths for 64-bit desktop cross builds. Android uses the NDK header. */
#pragma once
#include <stdint.h>
#ifdef _WIN32
#define JNIEXPORT __declspec(dllexport)
#define JNIIMPORT __declspec(dllimport)
#else
#define JNIEXPORT __attribute__((visibility("default")))
#define JNIIMPORT JNIEXPORT
#endif
#define JNICALL
typedef int8_t jbyte;
typedef int32_t jint;
typedef int64_t jlong;
