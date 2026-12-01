# MuPDF static build (kiftd vendor integration)
# Source lists generated from platform/win32/*.vcxproj (see cmake/sources.cmake).
# Paths are relative to the mupdf root.
set(MUPDF_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/..)
include(${CMAKE_CURRENT_SOURCE_DIR}/sources.cmake)

set(MUPDF_THIRDPARTY_INCLUDES
    ${MUPDF_ROOT}/scripts/freetype
    ${MUPDF_ROOT}/scripts/libjpeg
    ${MUPDF_ROOT}/thirdparty/lcms2/include
    ${MUPDF_ROOT}/thirdparty/jbig2dec
    ${MUPDF_ROOT}/thirdparty/libjpeg
    ${MUPDF_ROOT}/thirdparty/openjpeg/src/lib/openjp2
    ${MUPDF_ROOT}/thirdparty/zlib
    ${MUPDF_ROOT}/thirdparty/freetype/include
    ${MUPDF_ROOT}/thirdparty/freetype/include/freetype
    ${MUPDF_ROOT}/thirdparty/gumbo-parser/src
    ${MUPDF_ROOT}/include
    ${MUPDF_ROOT}/include/mupdf
)
if(MSVC)
    # MSVC-only shims (e.g. gumbo's strings.h mapping strcasecmp to _stricmp);
    # must not be on the include path on real POSIX platforms
    list(APPEND MUPDF_THIRDPARTY_INCLUDES ${MUPDF_ROOT}/thirdparty/gumbo-parser/visualc/include)
endif()

# --- Bundled third-party C libraries (freetype/zlib/libjpeg/openjpeg/jbig2dec/lcms2/gumbo/mujs) ---
list(TRANSFORM MUPDF_THIRDPARTY_SOURCES PREPEND ${MUPDF_ROOT}/)
# mujs's one.c is an amalgamation of all js*.c — keep only the individual files
# (MSVC's linker silently picks the first definition, ELF ld errors out)
list(FILTER MUPDF_THIRDPARTY_SOURCES EXCLUDE REGEX ".*/mujs/one\\.c$")
add_library(mupdf_thirdparty STATIC ${MUPDF_THIRDPARTY_SOURCES})
target_include_directories(mupdf_thirdparty PRIVATE ${MUPDF_THIRDPARTY_INCLUDES})
if(NOT MSVC)
    # openjpeg's opj_config.h ships with OPJ_HAVE_STDINT_H commented out for the
    # MSVC Win32-type fallback; real platforms (Linux) must use <stdint.h>
    target_compile_definitions(mupdf_thirdparty PRIVATE OPJ_HAVE_STDINT_H=1 OPJ_HAVE_INTTYPES_H=1)
endif()
# NOTE: the libjpeg-only `verbose=-1` define must NOT leak into libextract
# sources (it macro-clangs their `int verbose` parameters).

# --- libextract (required by mupdf's docx/odt output writers) ---
file(GLOB MUPDF_EXTRACT_SOURCES ${MUPDF_ROOT}/thirdparty/extract/src/*.c)
list(FILTER MUPDF_EXTRACT_SOURCES EXCLUDE REGEX ".*(test|extract-exe)\\.c$")
add_library(mupdf_extract STATIC ${MUPDF_EXTRACT_SOURCES})
target_include_directories(mupdf_extract PRIVATE
    ${MUPDF_ROOT}/thirdparty/extract/include
    ${MUPDF_ROOT}/thirdparty/extract/src
    ${MUPDF_ROOT}/thirdparty/zlib)
if(MSVC)
    target_compile_definitions(mupdf_extract PRIVATE _CRT_SECURE_NO_WARNINGS)
endif()
target_compile_definitions(mupdf_thirdparty PRIVATE
    FT2_BUILD_LIBRARY OPJ_STATIC USE_JPIP=1
    FT_CONFIG_MODULES_H="slimftmodules.h"
    FT_CONFIG_OPTIONS_H="slimftoptions.h"
    verbose=-1
)
if(MSVC)
    target_compile_definitions(mupdf_thirdparty PRIVATE _CRT_SECURE_NO_WARNINGS)
    if(CMAKE_SIZEOF_VOID_P EQUAL 8)
        target_compile_definitions(mupdf_thirdparty PRIVATE WIN64)
    endif()
endif()

# --- HarfBuzz (C++ third-party, text shaping) ---
# Exclude the amalgamation TUs (harfbuzz.cc / harfbuzz-subset.cc #include all
# the other .cc files) — compiling them alongside the individual files yields
# duplicate-symbol link errors on ELF.
file(GLOB MUPDF_HARFBUZZ_SOURCES ${MUPDF_ROOT}/thirdparty/harfbuzz/src/*.cc)
list(FILTER MUPDF_HARFBUZZ_SOURCES EXCLUDE REGEX ".*(harfbuzz|amalgamation)\\.cc$")
add_library(mupdf_harfbuzz STATIC ${MUPDF_HARFBUZZ_SOURCES})
target_include_directories(mupdf_harfbuzz PRIVATE
    ${MUPDF_ROOT}/thirdparty/harfbuzz/src
    ${MUPDF_ROOT}/thirdparty/freetype/include)
target_compile_definitions(mupdf_harfbuzz PRIVATE HAVE_OT=1 HAVE_FREETYPE HB_NO_MT
    hb_malloc_impl=fz_hb_malloc hb_calloc_impl=fz_hb_calloc
    hb_realloc_impl=fz_hb_realloc hb_free_impl=fz_hb_free)
if(MSVC)
    target_compile_definitions(mupdf_harfbuzz PRIVATE _USE_MATH_DEFINES NOMINMAX)
endif()

# --- libmupdf core (fitz + pdf + document handlers) ---
# Generated font embeds (urw base14 + symbol/dingbat) from the release tree
file(GLOB MUPDF_FONT_SOURCES ${MUPDF_ROOT}/generated/resources/fonts/**/*.c)
list(TRANSFORM MUPDF_LIB_SOURCES PREPEND ${MUPDF_ROOT}/)
add_library(mupdf STATIC ${MUPDF_LIB_SOURCES} ${MUPDF_FONT_SOURCES})
target_include_directories(mupdf PRIVATE
    ${MUPDF_THIRDPARTY_INCLUDES}
    ${MUPDF_ROOT}/thirdparty/mujs
    ${MUPDF_ROOT}/thirdparty/harfbuzz/src
    ${MUPDF_ROOT}/thirdparty/harfbuzz/src/OT
    ${MUPDF_ROOT}/thirdparty/extract/include
)
target_compile_definitions(mupdf PRIVATE OPJ_STATIC HAVE_LCMS2MT=1
    # Skip the 100MB+ Noto/SIL font collection; keep urw base14 + Droid CJK
    # fallback (glyph fallback for CJK text PDFs still works, latin uses urw)
    TOFU_NOTO TOFU_SIL TOFU_CJK_LANG)
if(NOT MSVC)
    # openjpeg's opj_config.h ships with OPJ_HAVE_STDINT_H commented out for the
    # MSVC Win32-type fallback; real platforms (Linux) must use <stdint.h>
    target_compile_definitions(mupdf PRIVATE OPJ_HAVE_STDINT_H=1 OPJ_HAVE_INTTYPES_H=1)
endif()
if(MSVC)
    if(CMAKE_SIZEOF_VOID_P EQUAL 8)
        target_compile_definitions(mupdf PRIVATE WIN64)
    endif()
endif()

# Silence warnings: upstream code is noisy and we don't maintain it
if(MSVC)
    target_compile_options(mupdf_thirdparty PRIVATE /w /utf-8)
    target_compile_options(mupdf_extract PRIVATE /w /utf-8)
    target_compile_options(mupdf_harfbuzz PRIVATE /w /utf-8)
    target_compile_options(mupdf PRIVATE /w /utf-8)
else()
    target_compile_options(mupdf_thirdparty PRIVATE -w)
    target_compile_options(mupdf_extract PRIVATE -w)
    target_compile_options(mupdf_harfbuzz PRIVATE -w)
    target_compile_options(mupdf PRIVATE -w)
endif()

# mupdf's public headers are what our code includes
target_include_directories(mupdf PUBLIC ${MUPDF_ROOT}/include)
