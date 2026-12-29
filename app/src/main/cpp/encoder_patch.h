// Finds where the voice recorder creates its Opus encoder. No Android
// dependencies, so it can be run against a pulled copy of the library on a PC.
#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace encoder {

// opus_encoder_create(48000, 1, OPUS_APPLICATION_VOIP, &error): the call mode is
// fixed there, whatever the settings say, and filters low frequencies out.
constexpr uint32_t audioMode = 0x52810022;  // mov w2, #2049 (OPUS_APPLICATION_AUDIO)

// Returns the number of matches; `site` is the offset of the instruction that
// loads the mode and only valid when that is exactly 1. The arguments can be
// loaded in any order, with a few other instructions between them.
inline int findVoipMode(const uint8_t* base, size_t start, size_t size, size_t* site) {
    static const uint32_t arguments[3] = {0x52977000, 0x52800021, 0x52810002};  // mov w0, #48000; mov w1, #1; mov w2, #2048
    int found = 0;
    for (size_t call = start + 28; call + 4 <= size; call += 4) {
        uint32_t w[8];
        memcpy(w, base + call - 28, sizeof w);
        if ((w[7] >> 26) != 0x25) continue;  // bl
        size_t at[3] = {};
        // Back to the previous call: arguments don't survive it.
        for (int i = 6; i >= 0 && (w[i] >> 26) != 0x25; --i) {
            for (int k = 0; k < 3; ++k) if (w[i] == arguments[k] && !at[k]) at[k] = call - 28 + i * 4;
        }
        if (!at[0] || !at[1] || !at[2]) continue;
        *site = at[2];
        ++found;
    }
    return found;
}

}  // namespace encoder
