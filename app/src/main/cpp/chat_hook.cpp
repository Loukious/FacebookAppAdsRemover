// Applies receipt_patch.h, reuse_patch.h and encoder_patch.h to the libraries of
// Facebook's built-in Messenger. Each one changes a single instruction or
// character, and only when it is found exactly once.
#include <jni.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cstring>
#include <mutex>

#include "encoder_patch.h"
#include "receipt_patch.h"
#include "reuse_patch.h"

namespace {

// Keep in sync with NativeChat.kt.
enum Result { INSTALLED = 0, NOT_LOADED = 1, NOT_FOUND = 2, AMBIGUOUS = 3, PROTECTED = 4, UNSUPPORTED = 5 };

struct Library {
    const char* name;
    const uint8_t* base = nullptr;
    size_t size = 0;
};

#if defined(__aarch64__)
int findLibrary(dl_phdr_info* info, size_t, void* out) {
    auto* library = static_cast<Library*>(out);
    const size_t length = info->dlpi_name ? strlen(info->dlpi_name) : 0, wanted = strlen(library->name);
    if (length < wanted || strcmp(info->dlpi_name + length - wanted, library->name) != 0) return 0;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const auto& segment = info->dlpi_phdr[i];
        // Code and its constants share the first segment.
        if (segment.p_type != PT_LOAD || segment.p_vaddr != 0 || !(segment.p_flags & PF_X) || !(segment.p_flags & PF_R)) continue;
        library->base = reinterpret_cast<const uint8_t*>(info->dlpi_addr);
        library->size = segment.p_filesz & ~(size_t) 3;
        return 1;
    }
    return 0;
}

// Replaces one aligned word. The page stays executable throughout: other threads may be running it.
bool replaceWord(const uint8_t* base, size_t offset, uint32_t word) {
    static std::mutex oneAtATime;  // two patches can be on the same page
    const std::lock_guard<std::mutex> lock(oneAtATime);
    const uintptr_t at = reinterpret_cast<uintptr_t>(base) + offset, page = (uintptr_t) sysconf(_SC_PAGESIZE);
    void* const target = reinterpret_cast<void*>(at & ~(page - 1));
    if (mprotect(target, page, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    __atomic_store_n(reinterpret_cast<uint32_t*>(at), word, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char*>(at), reinterpret_cast<char*>(at + 4));
    mprotect(target, page, PROT_READ | PROT_EXEC);
    return true;
}
#endif

// `find` returns the number of matches, and the word to write with its offset.
template <typename Find>
int patch([[maybe_unused]] const char* name, [[maybe_unused]] Find find) {
#if defined(__aarch64__)
    Library library{name};
    dl_iterate_phdr(findLibrary, &library);
    if (!library.base) return NOT_LOADED;
    size_t at = 0;
    uint32_t word = 0;
    const int matches = find(library, &at, &word);
    if (matches != 1) return matches ? AMBIGUOUS : NOT_FOUND;
    return replaceWord(library.base, at, word) ? INSTALLED : PROTECTED;
#else
    return UNSUPPORTED;
#endif
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL Java_tn_loukious_facebookappadsremover_hooks_NativeChat_readSelf(JNIEnv*, jobject) {
    return patch("/libcoldstart.so", [](const Library& library, size_t* at, uint32_t* word) {
        *at = receipts::findReadType(library.base, 0x1000, library.size, word);
        return *at ? 1 : 0;
    });
}

JNIEXPORT jint JNICALL Java_tn_loukious_facebookappadsremover_hooks_NativeChat_noReuse(JNIEnv*, jobject) {
    return patch("/libcoldstart.so", [](const Library& library, size_t* at, uint32_t* word) {
        size_t sign = 0;
        const int matches = reuse::findSign(library.base, 0x1000, library.size, &sign);
        if (matches == 1) {
            *word = reuse::changed(library.base, sign);
            *at = sign & ~(size_t) 3;
        }
        return matches;
    });
}

JNIEXPORT jint JNICALL Java_tn_loukious_facebookappadsremover_hooks_NativeChat_audioMode(JNIEnv*, jobject) {
    return patch("/libscrollmerged.so", [](const Library& library, size_t* at, uint32_t* word) {
        *word = encoder::audioMode;
        return encoder::findVoipMode(library.base, 0x1000, library.size, at);
    });
}

}
