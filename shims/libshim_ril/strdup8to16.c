/*
 * R dropped strdup8to16() from libcutils; the stock Pie libsec-ril(-dsds) still imports it.
 * Same contract as Pie's libcutils/strdup8to16.c: UTF-8 -> newly malloc'd UTF-16 buffer,
 * NOT NUL-terminated, length (in char16_t units) returned through out_len.
 */
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <uchar.h>

static size_t decode(const unsigned char* s, char16_t* out) {
    size_t n = 0;
    while (*s) {
        uint32_t c = *s++;
        int extra = 0;
        if (c >= 0xf0) { c &= 0x07; extra = 3; }
        else if (c >= 0xe0) { c &= 0x0f; extra = 2; }
        else if (c >= 0xc0) { c &= 0x1f; extra = 1; }
        else if (c >= 0x80) { c = 0xfffd; } /* stray continuation byte */
        while (extra-- > 0 && (*s & 0xc0) == 0x80) c = (c << 6) | (*s++ & 0x3f);
        if (c > 0xffff) {
            c -= 0x10000;
            if (out) { out[n] = 0xd800 | (c >> 10); out[n + 1] = 0xdc00 | (c & 0x3ff); }
            n += 2;
        } else {
            if (out) out[n] = (char16_t)c;
            n += 1;
        }
    }
    return n;
}

char16_t* strdup8to16(const char* s, size_t* out_len) {
    if (s == NULL) return NULL;
    size_t len = decode((const unsigned char*)s, NULL);
    if (len && SIZE_MAX / len < sizeof(char16_t)) return NULL;
    char16_t* ret = malloc(sizeof(char16_t) * (len ? len : 1));
    if (ret == NULL) return NULL;
    decode((const unsigned char*)s, ret);
    if (out_len) *out_len = len;
    return ret;
}
