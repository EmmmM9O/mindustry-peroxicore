#include "peroxicore.h"
#include "common_tools.h"
#include <fstream>
#include <optional>
#include <regex>
#include <string>

#if defined(_WIN32)
#include <string_view>
#include <vector>
#include <windows.h>
#include <psapi.h>

// JNI encodes each UTF-16 code unit separately, including surrogate pairs.
static std::string to_modified_utf8(std::wstring_view value) {
  std::string result;
  result.reserve(value.size());
  for (auto ch : value) {
    if (ch > 0 && ch < 0x80) {
      result += static_cast<char>(ch);
    } else if (ch < 0x800) {
      result += static_cast<char>(0xc0 | (ch >> 6));
      result += static_cast<char>(0x80 | (ch & 0x3f));
    } else {
      result += static_cast<char>(0xe0 | (ch >> 12));
      result += static_cast<char>(0x80 | ((ch >> 6) & 0x3f));
      result += static_cast<char>(0x80 | (ch & 0x3f));
    }
  }
  return result;
}
#endif

std::optional<std::string> find_lib_path(const std::string &pattern) try {
#if defined(__linux__)
  std::ifstream maps("/proc/self/maps");
  if (!maps)
    return std::nullopt;

  std::regex re(pattern, std::regex::extended);
  std::string line;
  while (std::getline(maps, line)) {
    if (!std::regex_search(line, re))
      continue;

    auto pos = line.find('/');
    if (pos == std::string::npos)
      continue;
    return line.substr(pos);
  }
  return std::nullopt;
#elif defined(_WIN32)
  std::regex re(pattern, std::regex::extended | std::regex::icase);
  std::vector<HMODULE> modules(128);
  for (;;) {
    auto size = static_cast<DWORD>(modules.size() * sizeof(HMODULE));
    DWORD needed;
    if (!EnumProcessModules(GetCurrentProcess(), modules.data(), size, &needed))
      return std::nullopt;
    modules.resize(needed / sizeof(HMODULE));
    if (needed <= size)
      break;
  }

  std::vector<wchar_t> path(32768);
  for (auto module : modules) {
    auto length = GetModuleFileNameW(module, path.data(), static_cast<DWORD>(path.size()));
    if (!length || length == path.size())
      continue;

    auto name = to_modified_utf8({path.data(), length});
    if (std::regex_search(name, re))
      return name;
  }
  return std::nullopt;
#else
  return std::nullopt;
#endif
} catch (const std::regex_error &) {
  return std::nullopt;
}

EXTERN_C_ENTER

JNIEXPORT jstring JNICALL Java_peroxicore_lwjgl_LibraryUtil_findLibpath(
    JNIEnv *env, jclass, jstring pattern) {
  const char *pat = env->GetStringUTFChars(pattern, nullptr);
  if (!pat)
    return nullptr;
  std::optional<std::string> result;
  try {
    result = find_lib_path(pat);
  } catch (...) {
    // Keep native failures inside JNI and release the borrowed string below.
  }
  env->ReleaseStringUTFChars(pattern, pat);
  if (!result.has_value())
    return nullptr;
  return env->NewStringUTF(result.value().c_str());
}

EXTERN_C_EXIT
