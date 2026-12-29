// Finds the code in Facebook's libcoldstart.so that chooses how an encrypted chat
// is marked as read, with helpers for the other patches. No Android dependencies, so it can be run
// against a pulled copy of the library on a PC.
#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace receipts {

inline uint32_t word(const uint8_t* base, size_t at) {
    uint32_t w;
    memcpy(&w, base + at, 4);
    return w;
}

inline int64_t signExtend(uint64_t value, int bits) {
    const uint64_t sign = 1ull << (bits - 1);
    return (int64_t) ((value ^ sign) - sign);
}

// Target of an ADRP at `at` followed by ADD (immediate) on the same register.
inline bool adrpAdd(const uint8_t* base, size_t at, size_t size, size_t* target) {
    const uint32_t adrp = word(base, at), add = word(base, at + 4);
    if ((adrp & 0x9f000000) != 0x90000000 || (add & 0xffc00000) != 0x91000000) return false;
    if (((add >> 5) & 31) != (adrp & 31)) return false;
    const int64_t pages = signExtend((((adrp >> 5) & 0x7ffff) << 2) | ((adrp >> 29) & 3), 21);
    const int64_t result = (int64_t) (at & ~(size_t) 0xfff) + pages * 4096 + ((add >> 10) & 0xfff);
    if (result < 0 || (size_t) result >= size) return false;
    *target = (size_t) result;
    return true;
}

inline bool isBl(uint32_t w) { return (w >> 26) == 0x25; }

// The built-in Messenger picks "read" (3) or "read-self" (4) with `cinc type, three, condition`
// from the chat's own read-receipt setting, then stores it. Read-self marks the
// chat as read for the account without telling the sender. Registers and
// offsets can be any. Returns the offset of that instruction, or 0 when it
// isn't found exactly once; `replacement` makes the type always 4.
inline size_t findReadType(const uint8_t* base, size_t start, size_t size, uint32_t* replacement) {
    size_t result = 0;
    for (size_t at = start + 24; at + 0x80 <= size; at += 4) {
        const uint32_t w = word(base, at), three = (w >> 5) & 31, type = w & 31;
        if ((w & 0xffe00c00) != 0x1a800400 || three != ((w >> 16) & 31) || three == 31 || type == 31) continue;  // cinc
        bool loaded = false, tested = false, stored = false;
        for (size_t before = at - 24; before < at; before += 4) {
            loaded |= word(base, before) == (0x52800060 | three);           // mov three, #3
            tested |= (word(base, before) & 0xfffffc1f) == 0x72001c1f;      // tst w??, #0xff
        }
        if (!loaded || !tested) continue;
        for (size_t next = at + 4; next < at + 0x80; next += 4) stored |= (word(base, next) & 0xffc0001f) == (0xb9000000 | type);  // str type, [x??, #??]
        if (!stored) continue;
        if (result) return 0;
        result = at;
        *replacement = 0x52800080 | type;  // mov type, #4
    }
    return result;
}

}  // namespace receipts
