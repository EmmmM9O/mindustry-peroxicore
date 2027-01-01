cmake_minimum_required(VERSION 3.24)
project(soloud LANGUAGES C CXX)
include(FetchContent)

# Anuken/soloud 2026.10.01, matching csrc/xmake.lua.
set(archive "https://codeload.github.com/Anuken/soloud/zip/271c043258646f300362c2252f6ff0b2ec556b34")
if(DEFINED ENV{SOLOUD_ARCHIVE})
  file(TO_CMAKE_PATH "$ENV{SOLOUD_ARCHIVE}" archive)
endif()
FetchContent_Declare(soloud_src
  URL "${archive}"
  URL_HASH SHA256=fd549062d6f4f331350447dddabc937596888b4ca2036cb247bebcb759f0e34e
)
FetchContent_MakeAvailable(soloud_src)
set(src "${soloud_src_SOURCE_DIR}/src")

# Export the C API requested by the generated bindings. Missing symbols fail at link time.
file(GLOB bindings "${CMAKE_CURRENT_SOURCE_DIR}/../../build/generated/java/peroxicore/audio/C*.java")
set(exports "")
foreach(binding IN LISTS bindings)
  file(STRINGS "${binding}" lines REGEX "apiGetFunctionAddress\\(SoLoud.getLibrary")
  foreach(line IN LISTS lines)
    string(REGEX MATCH "\"([A-Za-z0-9_]+)\"" symbol "${line}")
    if(NOT symbol)
      message(FATAL_ERROR "Invalid SoLoud binding: ${line}")
    endif()
    string(APPEND exports "  ${CMAKE_MATCH_1}\n")
  endforeach()
endforeach()
if(NOT exports)
  message(FATAL_ERROR "Generate the SoLoud bindings first")
endif()
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/soloud.def" "EXPORTS\n${exports}")

file(GLOB sources
  "${src}/core/*.cpp" "${src}/c_api/*.cpp" "${src}/filter/*.cpp"
  "${src}/audiosource/wav/*.cpp" "${src}/audiosource/wav/*.c"
  "${src}/backend/miniaudio/*.cpp"
)
add_library(soloud SHARED ${sources} soloud_c_arc.cpp "${CMAKE_CURRENT_BINARY_DIR}/soloud.def")
target_compile_features(soloud PRIVATE cxx_std_20 c_std_11)
target_compile_definitions(soloud PRIVATE WITH_MINIAUDIO SOLOUD_MAX_VOICE_COUNT=100)
target_include_directories(soloud PRIVATE
  "${soloud_src_SOURCE_DIR}/include" "${src}/audiosource/wav" "${src}/backend/miniaudio"
)
target_link_libraries(soloud PRIVATE avrt ole32 winmm)
set_target_properties(soloud PROPERTIES MSVC_RUNTIME_LIBRARY MultiThreaded)
