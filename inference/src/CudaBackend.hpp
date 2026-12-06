#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>

namespace scp {

enum class Weight : std::uint32_t { F32 = 0, F16 = 1, Q8_0 = 8, Q6_K = 14, BF16 = 30 };

// CUDA keeps packed matrices resident. CPU attention and the KV cache remain shared
// with the regular transformer, so GPU memory does not grow with context length.
class CudaBackend {
public:
    CudaBackend(std::size_t max_input, std::size_t max_output);
    ~CudaBackend();
    void upload(const void* data, std::size_t bytes);
    void multiply(const void* weights, Weight type, std::size_t stride, std::size_t width,
                  std::size_t rows, const float* input, float* output, std::size_t batch);

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

} // namespace scp
