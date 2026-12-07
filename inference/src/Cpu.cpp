#include "Core.hpp"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstring>

#if (defined(__x86_64__) || defined(__i386__)) && (defined(__GNUC__) || defined(__clang__))
#define SCP_AVX2 1
#include <immintrin.h>
#endif

namespace scp {
namespace {
template<typename T> T load(const std::byte* bytes) {
    T result;
    std::memcpy(&result, bytes, sizeof(result));
    return result;
}

constexpr std::size_t q6_width = 256;
constexpr std::size_t q6_bytes = 210;

struct Q6Group {
    const std::byte* low;
    const std::byte* high;
    unsigned low_shift;
    unsigned high_shift;
    float multiplier;
};

Q6Group group(const std::byte* block, unsigned ordinal, float scale) {
    const auto half_block = ordinal / 8;
    const auto plane = (ordinal % 8) / 2;
    const auto offset = (ordinal % 2) * 16;
    return {block + half_block * 64 + (plane % 2) * 32 + offset,
            block + 128 + half_block * 32 + offset,
            plane >= 2 ? 4U : 0U, plane * 2,
            scale * load<std::int8_t>(block + 192 + ordinal)};
}

float q6_value(const Q6Group& group, unsigned index) {
    const auto low = (std::to_integer<unsigned>(group.low[index]) >> group.low_shift) & 15;
    const auto high = (std::to_integer<unsigned>(group.high[index]) >> group.high_shift) & 3;
    return group.multiplier * (static_cast<int>(low | (high << 4)) - 32);
}

float scalar_value(Weight type, const std::byte* data, std::size_t index) {
    switch (type) {
        case Weight::F32: return load<float>(data + index * 4);
        case Weight::BF16: return std::bit_cast<float>(static_cast<std::uint32_t>(load<std::uint16_t>(data + index * 2)) << 16);
        case Weight::F16: return half(load<std::uint16_t>(data + index * 2));
        case Weight::Q8_0: {
            const auto* block = data + (index / 32) * 34;
            return half(load<std::uint16_t>(block)) * load<std::int8_t>(block + 2 + index % 32);
        }
        default: throw std::invalid_argument("Unsupported weight type");
    }
}

#if defined(SCP_AVX2)
__attribute__((target("avx2"))) float sum8(__m256 sum) {
    alignas(32) float lanes[8];
    _mm256_store_ps(lanes, sum);
    float result = 0;
    for (float lane : lanes) result += lane;
    return result;
}

struct Q6Vectors {
    __m256 low, high;
};

__attribute__((target("avx2"), always_inline)) inline Q6Vectors unpack_q6_avx2(const Q6Group& layout) {
    const auto low = _mm_loadu_si128(reinterpret_cast<const __m128i*>(layout.low));
    const auto high = _mm_loadu_si128(reinterpret_cast<const __m128i*>(layout.high));
    const auto low_bits = _mm_and_si128(_mm_srl_epi16(low, _mm_cvtsi32_si128(layout.low_shift)), _mm_set1_epi8(15));
    const auto high_bits = _mm_and_si128(_mm_srl_epi16(high, _mm_cvtsi32_si128(layout.high_shift)), _mm_set1_epi8(3));
    const auto q = _mm_sub_epi8(_mm_or_si128(low_bits, _mm_slli_epi16(high_bits, 4)), _mm_set1_epi8(32));
    const auto multiplier = _mm256_set1_ps(layout.multiplier);
    return {
        _mm256_mul_ps(_mm256_cvtepi32_ps(_mm256_cvtepi8_epi32(q)), multiplier),
        _mm256_mul_ps(_mm256_cvtepi32_ps(_mm256_cvtepi8_epi32(_mm_srli_si128(q, 8))), multiplier)
    };
}

__attribute__((target("avx2"))) void unpack_q6_row_avx2(const std::byte* data, std::span<float> output) {
    for (std::size_t offset = 0; offset < output.size(); offset += q6_width, data += q6_bytes) {
        const float scale = half(load<std::uint16_t>(data + 208));
        for (unsigned ordinal = 0; ordinal < 16; ++ordinal) {
            const auto weights = unpack_q6_avx2(group(data, ordinal, scale));
            auto* destination = output.data() + offset + ordinal * 16;
            _mm256_storeu_ps(destination, weights.low);
            _mm256_storeu_ps(destination + 8, weights.high);
        }
    }
}

__attribute__((target("avx2"))) float q6_avx2(const std::byte* data, const float* input, std::size_t width) {
    auto sum = _mm256_setzero_ps();
    for (std::size_t offset = 0; offset < width; offset += q6_width, data += q6_bytes) {
        const float scale = half(load<std::uint16_t>(data + 208));
        for (unsigned ordinal = 0; ordinal < 16; ++ordinal) {
            const auto weights = unpack_q6_avx2(group(data, ordinal, scale));
            const auto* x = input + offset + ordinal * 16;
            sum = _mm256_add_ps(sum, _mm256_mul_ps(weights.low, _mm256_loadu_ps(x)));
            sum = _mm256_add_ps(sum, _mm256_mul_ps(weights.high, _mm256_loadu_ps(x + 8)));
        }
    }
    return sum8(sum);
}

__attribute__((target("avx2"))) float dot_avx2(const float* a, const float* b, std::size_t size) {
    auto sum = _mm256_setzero_ps();
    std::size_t i = 0;
    for (; i + 8 <= size; i += 8) {
        sum = _mm256_add_ps(sum, _mm256_mul_ps(_mm256_loadu_ps(a + i), _mm256_loadu_ps(b + i)));
    }
    float result = sum8(sum);
    for (; i < size; ++i) result += a[i] * b[i];
    return result;
}
#endif
} // namespace

float half(std::uint16_t value) {
    const auto sign = static_cast<std::uint32_t>(value & 0x8000) << 16;
    const auto exponent = (value >> 10) & 31U;
    const auto mantissa = value & 1023U;
    if (exponent == 0) return std::copysign(static_cast<float>(mantissa) * 0x1p-24f,
                                           (sign != 0) ? -1.0f : 1.0f);
    const auto float_exp = exponent == 31 ? 255U : exponent + 112U;
    return std::bit_cast<float>(sign | (float_exp << 23) | (mantissa << 13));
}

std::size_t row_bytes(Weight type, std::size_t width) {
    switch (type) {
        case Weight::F32: return width * 4;
        case Weight::F16:
        case Weight::BF16: return width * 2;
        case Weight::Q8_0:
            require(width % 32 == 0, "Incomplete Q8_0 block");
            return width / 32 * 34;
        case Weight::Q6_K:
            require(width % q6_width == 0, "Incomplete Q6_K block");
            return width / q6_width * q6_bytes;
        default: throw std::invalid_argument("Unsupported GGUF tensor type: " +
                                            std::to_string(static_cast<std::uint32_t>(type)));
    }
}

void unpack_row(Weight type, const std::byte* data, std::span<float> output, bool avx2) {
    row_bytes(type, output.size());
#if defined(SCP_AVX2)
    if (avx2 && type == Weight::Q6_K) {
        unpack_q6_row_avx2(data, output);
        return;
    }
#else
    (void)avx2;
#endif
    if (type != Weight::Q6_K) {
        for (std::size_t i = 0; i < output.size(); ++i) output[i] = scalar_value(type, data, i);
        return;
    }
    for (std::size_t offset = 0; offset < output.size(); offset += q6_width, data += q6_bytes) {
        const float scale = half(load<std::uint16_t>(data + 208));
        for (unsigned ordinal = 0; ordinal < 16; ++ordinal) {
            const auto layout = group(data, ordinal, scale);
            for (unsigned i = 0; i < 16; ++i) output[offset + ordinal * 16 + i] = q6_value(layout, i);
        }
    }
}

float row_dot(Weight type, const std::byte* data, std::span<const float> input, bool avx2) {
    row_bytes(type, input.size());
#if defined(SCP_AVX2)
    if (avx2 && type == Weight::Q6_K) return q6_avx2(data, input.data(), input.size());
#else
    (void)avx2;
#endif
    float sum = 0;
    if (type != Weight::Q6_K) {
        for (std::size_t i = 0; i < input.size(); ++i) sum += scalar_value(type, data, i) * input[i];
        return sum;
    }
    for (std::size_t offset = 0; offset < input.size(); offset += q6_width, data += q6_bytes) {
        const float scale = half(load<std::uint16_t>(data + 208));
        for (unsigned ordinal = 0; ordinal < 16; ++ordinal) {
            const auto layout = group(data, ordinal, scale);
            for (unsigned i = 0; i < 16; ++i) sum += q6_value(layout, i) * input[offset + ordinal * 16 + i];
        }
    }
    return sum;
}

float vector_dot(const float* a, const float* b, std::size_t size, bool avx2) {
#if defined(SCP_AVX2)
    if (avx2) return dot_avx2(a, b, size);
#else
    (void)avx2;
#endif
    float sum = 0;
    for (std::size_t i = 0; i < size; ++i) sum += a[i] * b[i];
    return sum;
}

bool cpu_has_avx2() {
#if defined(SCP_AVX2)
    return __builtin_cpu_supports("avx2");
#else
    return false;
#endif
}

Workers::Workers(unsigned count) {
    require(count >= 1 && count <= 64, "Worker count must be between 1 and 64");
    threads_.reserve(count - 1);
    try {
        for (unsigned id = 1; id < count; ++id) {
            threads_.emplace_back([this, id, count] {
                std::size_t seen = 0;
                std::unique_lock lock(mutex_);
                while (true) {
                    ready_.wait(lock, [&] { return stopping_ || seen != epoch_; });
                    if (stopping_) return;
                    seen = epoch_;
                    const auto size = size_;
                    const auto* job = job_;
                    lock.unlock();
                    std::exception_ptr error;
                    try {
                        (*job)(size * id / count, size * (id + 1) / count);
                    } catch (...) {
                        error = std::current_exception();
                    }
                    lock.lock();
                    if (error && !failure_) failure_ = error;
                    if (--remaining_ == 0) done_.notify_one();
                }
            });
        }
    } catch (...) {
        {
            std::lock_guard lock(mutex_);
            stopping_ = true;
        }
        ready_.notify_all();
        for (auto& thread : threads_) thread.join();
        throw;
    }
}

Workers::~Workers() {
    {
        std::lock_guard lock(mutex_);
        stopping_ = true;
    }
    ready_.notify_all();
    for (auto& thread : threads_) thread.join();
}

void Workers::run(std::size_t size, const std::function<void(std::size_t, std::size_t)>& job) {
    if (threads_.empty() || size < count()) {
        job(0, size);
        return;
    }
    {
        std::lock_guard lock(mutex_);
        size_ = size;
        job_ = &job;
        failure_ = nullptr;
        remaining_ = threads_.size();
        ++epoch_;
    }
    ready_.notify_all();
    std::exception_ptr local_failure;
    try {
        job(0, size / count());
    } catch (...) {
        local_failure = std::current_exception();
    }
    std::unique_lock lock(mutex_);
    done_.wait(lock, [&] { return remaining_ == 0; });
    job_ = nullptr;
    if (local_failure) std::rethrow_exception(local_failure);
    if (failure_) std::rethrow_exception(failure_);
}

void check_cancelled(const std::atomic_bool& cancelled) {
    if (cancelled.load(std::memory_order_relaxed)) throw std::runtime_error("Generation cancelled");
}
} // namespace scp
