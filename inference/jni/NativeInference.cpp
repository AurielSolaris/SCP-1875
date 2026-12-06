#include "Inference.hpp"

#include <jni.h>
#include <limits>
#include <mutex>
#include <stdexcept>
#include <unordered_map>

namespace {
struct Session {
    Session(const std::string& path, unsigned workers) : runtime(path, workers) {}
    scp::Runtime runtime;
    std::mutex lifecycle;
    std::atomic_bool cancelled{false};
    bool busy = false;
    bool closed = false;
};

std::mutex registry_mutex;
std::unordered_map<jlong, std::shared_ptr<Session>> sessions;
jlong next_handle = 1;

std::shared_ptr<Session> lookup(jlong handle) {
    std::lock_guard lock(registry_mutex);
    const auto entry = sessions.find(handle);
    if (entry == sessions.end()) throw std::invalid_argument("Invalid native inference handle");
    return entry->second;
}

std::string read(JNIEnv* env, jbyteArray input, jsize maximum) {
    if (!input) throw std::invalid_argument("Required UTF-8 argument is missing");
    const auto size = env->GetArrayLength(input);
    if (size > maximum) throw std::invalid_argument("Native inference argument exceeds its size limit");
    std::string value(size, '\0');
    env->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte*>(value.data()));
    if (env->ExceptionCheck()) throw std::runtime_error("Could not read UTF-8 argument");
    return value;
}

void java_error(JNIEnv* env, const char* type, const char* message) noexcept {
    if (!env->ExceptionCheck()) {
        if (auto cls = env->FindClass(type)) env->ThrowNew(cls, message);
    }
}

template <typename T, typename F>
T call(JNIEnv* env, T fallback, F&& operation) noexcept {
    try {
        return operation();
    } catch (const std::bad_alloc&) {
        java_error(env, "java/lang/OutOfMemoryError", "Insufficient memory for native inference");
    } catch (const std::invalid_argument& failure) {
        java_error(env, "java/lang/IllegalArgumentException", failure.what());
    } catch (const std::exception& failure) {
        java_error(env, "java/lang/IllegalStateException", failure.what());
    } catch (...) {
        java_error(env, "java/lang/IllegalStateException", "Unknown native inference error");
    }
    return fallback;
}

struct Generation {
    explicit Generation(Session& s) : session(s) {
        std::lock_guard lock(session.lifecycle);
        if (session.closed || session.busy) throw std::runtime_error("Inference session is closed or busy");
        session.cancelled.store(false, std::memory_order_relaxed);
        session.busy = true;
    }
    ~Generation() {
        std::lock_guard lock(session.lifecycle);
        session.busy = false;
    }
    Session& session;
};
} // namespace

extern "C" JNIEXPORT jlong JNICALL Java_chess_NativeInference_loadNative(
    JNIEnv* env, jobject, jbyteArray path, jint workers) {
    return call<jlong>(env, 0, [&] {
        if (workers < 0 || workers > 64) throw std::invalid_argument("Worker count must be between 0 and 64");
        auto session = std::make_shared<Session>(read(env, path, 65536), static_cast<unsigned>(workers));
        std::lock_guard lock(registry_mutex);
        if (next_handle == std::numeric_limits<jlong>::max()) throw std::runtime_error("Inference handles exhausted");
        const auto handle = next_handle++;
        sessions.emplace(handle, std::move(session));
        return handle;
    });
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_chess_NativeInference_generateNative(
    JNIEnv* env, jobject, jlong handle, jbyteArray system, jbyteArray context, jint max_tokens) {
    return call<jbyteArray>(env, nullptr, [&] {
        if (max_tokens < 1 || max_tokens > 4096) throw std::invalid_argument("Output budget must be between 1 and 4096 tokens");
        const auto session = lookup(handle);
        Generation generation(*session);
        const auto prompt = read(env, system, 128 << 10);
        const auto messages = scp::parse_context(read(env, context, 2 << 20));
        const auto response = scp::validate_dialogue(
            session->runtime.generate(prompt, messages, max_tokens, session->cancelled, true));
        if (session->cancelled.load(std::memory_order_relaxed)) throw std::runtime_error("Generation cancelled");
        auto result = env->NewByteArray(static_cast<jsize>(response.size()));
        if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(response.size()),
                                            reinterpret_cast<const jbyte*>(response.data()));
        return result;
    });
}

extern "C" JNIEXPORT jstring JNICALL Java_chess_NativeInference_backendNative(JNIEnv* env, jobject, jlong handle) {
    return call<jstring>(env, nullptr, [&] {
        const auto session = lookup(handle);
        return env->NewStringUTF(session->runtime.backend().c_str());
    });
}

extern "C" JNIEXPORT void JNICALL Java_chess_NativeInference_cancelNative(JNIEnv* env, jobject, jlong handle) {
    call<int>(env, 0, [&] {
        const auto session = lookup(handle);
        std::lock_guard lock(session->lifecycle);
        if (session->busy) session->cancelled.store(true, std::memory_order_relaxed);
        return 0;
    });
}

extern "C" JNIEXPORT void JNICALL Java_chess_NativeInference_resetNative(JNIEnv* env, jobject, jlong handle) {
    call<int>(env, 0, [&] {
        const auto session = lookup(handle);
        std::lock_guard lock(session->lifecycle);
        if (session->closed || session->busy) throw std::runtime_error("Cannot reset a closed or busy session");
        session->runtime.reset();
        return 0;
    });
}

extern "C" JNIEXPORT void JNICALL Java_chess_NativeInference_unloadNative(JNIEnv* env, jobject, jlong handle) {
    call<int>(env, 0, [&] {
        std::shared_ptr<Session> session;
        {
            std::lock_guard lock(registry_mutex);
            const auto entry = sessions.find(handle);
            if (entry == sessions.end()) throw std::invalid_argument("Invalid native inference handle");
            session = std::move(entry->second);
            sessions.erase(entry);
        }
        std::lock_guard lock(session->lifecycle);
        session->closed = true;
        session->cancelled.store(true, std::memory_order_relaxed);
        return 0; // An in-flight call owns its session until it returns.
    });
}
