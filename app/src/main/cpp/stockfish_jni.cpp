#include <jni.h>
#include <android/log.h>
#include <sys/resource.h>
#include <unistd.h>
#include <fcntl.h>

#include <atomic>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <iostream>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <utility>

#if STOCKFISH_HAS_ATTACKS_H
#include "attacks.h"
#else
#include "bitboard.h"
#endif
#include "misc.h"
#include "position.h"
#include "tune.h"
#include "uci.h"

#if !STOCKFISH_HAS_UCI_ENGINE
#include "search.h"
#include "thread.h"
#if STOCKFISH_HAS_PSQT
#include "psqt.h"
#endif
#endif

namespace {

constexpr const char* kLogTag = "StockfishJNI";

std::mutex gLifecycleMutex;
std::mutex gWriteMutex;
std::mutex gReadMutex;

int gInWriteFd = -1;
int gOutReadFd = -1;
std::atomic<bool> gInitialized{false};
std::thread gUciThread;

// Persistent read buffer for buffered line extraction on gOutReadFd.
constexpr size_t kReadBufferSize = 4096;
char gReadBuffer[kReadBufferSize];
size_t gReadPos = 0;
size_t gReadLen = 0;

void closeFdSafely(int& fd) {
    if (fd >= 0) {
        close(fd);
        fd = -1;
    }
}

void runStockfishLoop() {
    // Yield gently (+5) to UI RenderThread, touch input, and vision recognition while staying
    // inside Android's foreground cpuset (< 10) for full big-core NNUE throughput.
    setpriority(PRIO_PROCESS, 0, 5);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Stockfish UCI thread started");

    std::ios::sync_with_stdio(true);
    std::cin.clear();
    std::cout.clear();

    int argc = 1;
    char progName[] = "stockfish";
    char* argv[] = { progName, nullptr };

#if STOCKFISH_HAS_UCI_ENGINE
    std::cout << Stockfish::engine_info() << std::endl;
#if STOCKFISH_HAS_ATTACKS_H
    Stockfish::Attacks::init();
    Stockfish::Position::init();
    auto cli = Stockfish::CommandLine(argc, argv);
    auto uci = std::make_unique<Stockfish::UCIEngine>(std::move(cli));
    Stockfish::Tune::init(uci->engine_options());
    uci->loop();
#else
    Stockfish::Bitboards::init();
    Stockfish::Position::init();
    Stockfish::UCIEngine uci(argc, argv);
    Stockfish::Tune::init(uci.engine_options());
    uci.loop();
#endif
#else
    std::cout << Stockfish::engine_info() << std::endl;
    Stockfish::UCI::init(Stockfish::Options);
    Stockfish::Tune::init();
#if STOCKFISH_HAS_PSQT
    Stockfish::PSQT::init();
#endif
    Stockfish::Bitboards::init();
    Stockfish::Position::init();
    Stockfish::Threads.set(size_t(Stockfish::Options["Threads"]));
    Stockfish::Search::clear();
    Stockfish::UCI::loop(argc, argv);
    Stockfish::Threads.set(0);
#endif

    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Stockfish UCI thread exiting");
    gInitialized.store(false);
}

bool writeAll(int fd, const char* data, size_t length) {
    size_t totalWritten = 0;
    while (totalWritten < length) {
        ssize_t written = write(fd, data + totalWritten, length - totalWritten);
        if (written > 0) {
            totalWritten += static_cast<size_t>(written);
        } else if (written == -1 && errno == EINTR) {
            continue;
        } else {
            return false;
        }
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_android_casipong_chesstify_engine_StockfishNativeBridge_nativeInit(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
    if (gInitialized.load()) {
        return JNI_TRUE;
    }

    if (gUciThread.joinable()) {
        gUciThread.join();
    }

    int inPipe[2] = {-1, -1};
    int outPipe[2] = {-1, -1};

    if (pipe(inPipe) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to create stdin pipe: %s", strerror(errno));
        return JNI_FALSE;
    }

    if (pipe(outPipe) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to create stdout pipe: %s", strerror(errno));
        close(inPipe[0]);
        close(inPipe[1]);
        return JNI_FALSE;
    }

    if (dup2(inPipe[0], STDIN_FILENO) == -1) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "dup2 stdin failed: %s", strerror(errno));
        close(inPipe[0]);
        close(inPipe[1]);
        close(outPipe[0]);
        close(outPipe[1]);
        return JNI_FALSE;
    }

    if (dup2(outPipe[1], STDOUT_FILENO) == -1) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "dup2 stdout failed: %s", strerror(errno));
        close(inPipe[0]);
        close(inPipe[1]);
        close(outPipe[0]);
        close(outPipe[1]);
        return JNI_FALSE;
    }

    // Close duplicated pipe ends; STDIN_FILENO and STDOUT_FILENO now own them.
    close(inPipe[0]);
    close(outPipe[1]);

    // Disable stdio buffering so UCI lines flush immediately across pipes.
    setvbuf(stdin, nullptr, _IONBF, 0);
    setvbuf(stdout, nullptr, _IONBF, 0);

    {
        std::lock_guard<std::mutex> writeLock(gWriteMutex);
        closeFdSafely(gInWriteFd);
        gInWriteFd = inPipe[1];
    }

    {
        std::lock_guard<std::mutex> readLock(gReadMutex);
        closeFdSafely(gOutReadFd);
        gOutReadFd = outPipe[0];
        gReadPos = 0;
        gReadLen = 0;
    }

    gInitialized.store(true);
    gUciThread = std::thread(runStockfishLoop);
    gUciThread.detach();

    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_android_casipong_chesstify_engine_StockfishNativeBridge_nativeSendCommand(
    JNIEnv* env,
    jobject /* thiz */,
    jstring command
) {
    if (command == nullptr) {
        return JNI_FALSE;
    }

    const char* rawChars = env->GetStringUTFChars(command, nullptr);
    if (rawChars == nullptr) {
        return JNI_FALSE;
    }

    std::string payload(rawChars);
    env->ReleaseStringUTFChars(command, rawChars);

    if (payload.empty() || payload.back() != '\n') {
        payload.push_back('\n');
    }

    std::lock_guard<std::mutex> lock(gWriteMutex);
    if (gInWriteFd < 0 || !gInitialized.load()) {
        return JNI_FALSE;
    }

    const bool ok = writeAll(gInWriteFd, payload.data(), payload.size());
    if (!ok) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "write to stdin pipe failed: %s", strerror(errno));
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_android_casipong_chesstify_engine_StockfishNativeBridge_nativeReadLine(
    JNIEnv* env,
    jobject /* thiz */
) {
    std::lock_guard<std::mutex> lock(gReadMutex);
    if (gOutReadFd < 0) {
        return nullptr;
    }

    constexpr size_t kMaxLineLength = 64 * 1024;
    std::string line;
    line.reserve(256);

    while (true) {
        if (gReadPos >= gReadLen) {
            ssize_t bytesRead = read(gOutReadFd, gReadBuffer, kReadBufferSize);
            if (bytesRead > 0) {
                gReadPos = 0;
                gReadLen = static_cast<size_t>(bytesRead);
            } else if (bytesRead == -1 && errno == EINTR) {
                continue;
            } else {
                // EOF or pipe closed.
                if (!line.empty()) {
                    break;
                }
                return nullptr;
            }
        }

        const char ch = gReadBuffer[gReadPos++];
        if (ch == '\n') {
            break;
        }
        if (ch != '\r') {
            if (line.size() >= kMaxLineLength) {
                break;
            }
            line.push_back(ch);
        }
    }

    return env->NewStringUTF(line.c_str());
}

}  // extern "C"
