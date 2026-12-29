// Encrypted chats: before sending a file, Messenger looks for the same file
// among those sent in that chat in the last days, and reuses the upload. That
// also brings back a compressed one. The question is a line of SQL in
// libcoldstart.so; asking for files sent since some days from now, instead of
// some days ago, never finds any. No Android dependencies, so it can be run
// against a pulled copy of the library on a PC.
#pragma once
#include "receipt_patch.h"

namespace reuse {

// Returns the number of such questions; `at` is the offset of the character to
// change from '-' to '+' and only valid when that is exactly 1.
inline int findSign(const uint8_t* base, size_t start, size_t size, size_t* at) {
    static const char first[] = "SELECT CA.pk, CA.local_plaintext_hash FROM client_attachments AS CA ";
    static const char last[] = " - ? * (60 * 60 * 24 * 1000)";
    constexpr size_t firstLength = sizeof first - 1;
    int found = 0;
    for (size_t i = start; i + firstLength < size; ++i) {
        const void* const next = memchr(base + i, 'S', size - firstLength - i);
        if (!next) break;
        i = (size_t) (static_cast<const uint8_t*>(next) - base);
        if (memcmp(base + i, first, firstLength) != 0) continue;
        const size_t most = size - i < 4096 ? size - i : 4096;
        const void* const end = memchr(base + i, 0, most);
        if (!end) continue;
        const size_t length = (size_t) (static_cast<const uint8_t*>(end) - base) - i;
        if (length < firstLength + sizeof last || memcmp(base + i + length + 1 - sizeof last, last, sizeof last) != 0) continue;
        *at = i + length + 1 - sizeof last + 1;
        ++found;
    }
    return found;
}

// The aligned instruction-sized word at `at & ~3` with the new sign in it.
inline uint32_t changed(const uint8_t* base, size_t at) {
    uint32_t word = receipts::word(base, at & ~(size_t) 3);
    reinterpret_cast<uint8_t*>(&word)[at & 3] = '+';
    return word;
}

}  // namespace reuse
