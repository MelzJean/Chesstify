cmake_minimum_required(VERSION 3.22.1)
project(chesstify_stockfish LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(STOCKFISH_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/stockfish/src")

file(GLOB_RECURSE STOCKFISH_SOURCES CONFIGURE_DEPENDS
    "${STOCKFISH_SRC_DIR}/*.cpp"
)
list(FILTER STOCKFISH_SOURCES EXCLUDE REGEX ".*/main\\.cpp$")
list(FILTER STOCKFISH_SOURCES EXCLUDE REGEX ".*/universal/.*")

if(EXISTS "${STOCKFISH_SRC_DIR}/attacks.h")
    set(SF_HAS_ATTACKS_H 1)
else()
    set(SF_HAS_ATTACKS_H 0)
endif()

if(EXISTS "${STOCKFISH_SRC_DIR}/engine.h")
    set(SF_HAS_UCI_ENGINE 1)
else()
    set(SF_HAS_UCI_ENGINE 0)
endif()

if(EXISTS "${STOCKFISH_SRC_DIR}/psqt.h")
    set(SF_HAS_PSQT 1)
else()
    set(SF_HAS_PSQT 0)
endif()

file(GLOB STOCKFISH_NNUE_FILES "${STOCKFISH_SRC_DIR}/*.nnue")

add_library(stockfish_jni SHARED
    stockfish_jni.cpp
    ${STOCKFISH_SOURCES}
)

target_include_directories(stockfish_jni PRIVATE
    "${STOCKFISH_SRC_DIR}"
)

target_compile_definitions(stockfish_jni PRIVATE
    IS_64BIT
    USE_POPCNT
    NDEBUG
    STOCKFISH_HAS_UCI_ENGINE=${SF_HAS_UCI_ENGINE}
    STOCKFISH_HAS_PSQT=${SF_HAS_PSQT}
    STOCKFISH_HAS_ATTACKS_H=${SF_HAS_ATTACKS_H}
)

if(NOT STOCKFISH_NNUE_FILES)
    target_compile_definitions(stockfish_jni PRIVATE NNUE_EMBEDDING_OFF)
else()
    target_compile_options(stockfish_jni PRIVATE "-Wa,-I${STOCKFISH_SRC_DIR}")
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(stockfish_jni PRIVATE
        USE_NEON=8
        USE_NEON_DOTPROD
    )
    target_compile_options(stockfish_jni PRIVATE
        -O3
        -funroll-loops
        -march=armv8.2-a+dotprod
        -fomit-frame-pointer
        -Wno-unused-parameter
    )
elseif(ANDROID_ABI STREQUAL "x86_64")
    target_compile_definitions(stockfish_jni PRIVATE
        USE_SSE2
        USE_SSSE3
        USE_SSE41
    )
    target_compile_options(stockfish_jni PRIVATE
        -O3
        -funroll-loops
        -msse4.1
        -mpopcnt
        -fomit-frame-pointer
        -Wno-unused-parameter
    )
else()
    target_compile_options(stockfish_jni PRIVATE
        -O3
        -funroll-loops
        -Wno-unused-parameter
    )
endif()

find_library(LOG_LIB log)
find_library(ANDROID_LIB android)

target_link_libraries(stockfish_jni PRIVATE
    ${LOG_LIB}
    ${ANDROID_LIB}
    atomic
)
