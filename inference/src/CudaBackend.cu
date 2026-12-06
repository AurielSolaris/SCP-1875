#include "CudaBackend.hpp"

#include <cuda_fp16.h>
#include <cuda_runtime.h>
#include <stdexcept>
#include <string>
#include <type_traits>
#include <unordered_map>

namespace scp {
namespace {
void check(cudaError_t result, const char* operation) {
    if (result != cudaSuccess)
        throw std::runtime_error(std::string("CUDA ") + operation + ": " + cudaGetErrorString(result));
}

struct DeviceBuffer {
    void* data = nullptr;
    explicit DeviceBuffer(std::size_t bytes) { check(cudaMalloc(&data, bytes), "allocate device memory"); }
    ~DeviceBuffer() { if (data) cudaFree(data); }
    DeviceBuffer(const DeviceBuffer&) = delete;
    DeviceBuffer& operator=(const DeviceBuffer&) = delete;
};

struct Stream {
    cudaStream_t value{};
    Stream() { check(cudaStreamCreateWithFlags(&value, cudaStreamNonBlocking), "create stream"); }
    ~Stream() { cudaStreamDestroy(value); }
    Stream(const Stream&) = delete;
    Stream& operator=(const Stream&) = delete;
};

__device__ float read_half(const unsigned char* bytes) {
    return __half2float(__ushort_as_half(static_cast<unsigned short>(bytes[0] | (bytes[1] << 8))));
}

__device__ int signed_byte(unsigned char value) {
    return static_cast<int>(value) - (value >= 128 ? 256 : 0);
}

template<Weight type>
__device__ float coefficient(const unsigned char* row, std::size_t i) {
    if constexpr (type == Weight::Q6_K) {
        const auto* block = row + (i / 256) * 210;
        const auto within = static_cast<unsigned>(i % 256);
        const auto half = within / 128;
        const auto plane = (within % 128) / 32;
        const auto offset = within % 32;
        const auto low = (block[half * 64 + (plane % 2) * 32 + offset] >> ((plane / 2) * 4)) & 15;
        const auto high = (block[128 + half * 32 + offset] >> (2 * plane)) & 3;
        const auto scale = signed_byte(block[192 + within / 16]);
        return read_half(block + 208) * scale * ((low | (high << 4)) - 32);
    } else if constexpr (type == Weight::Q8_0) {
        const auto* block = row + (i / 32) * 34;
        return read_half(block) * signed_byte(block[2 + i % 32]);
    } else if constexpr (type == Weight::F16) {
        return read_half(row + 2 * i);
    } else if constexpr (type == Weight::BF16) {
        const auto* bytes = row + 2 * i;
        return __uint_as_float((static_cast<unsigned>(bytes[1]) << 24) | (static_cast<unsigned>(bytes[0]) << 16));
    } else {
        // GGUF aligns F32 tensors and every F32 row is a multiple of sizeof(float).
        return reinterpret_cast<const float*>(row)[i];
    }
}

constexpr unsigned threads_per_row = 128;

template<Weight type>
__global__ void project(const unsigned char* weights, std::size_t stride, std::size_t width, std::size_t rows,
                        const float* input, float* output, unsigned batch) {
    const auto* row = weights + blockIdx.x * stride;
    // Index the batch in the inner loop so prefill can reuse the unpacked weight.
    float sums[8]{};
    for (std::size_t i = threadIdx.x; i < width; i += blockDim.x) {
        const float weight = coefficient<type>(row, i);
        for (unsigned token = 0; token < batch; ++token)
            sums[token] += weight * input[token * width + i];
    }
    __shared__ float partial[8][threads_per_row / 32];
    for (unsigned token = 0; token < batch; ++token) {
        for (int step = 16; step; step /= 2)
            sums[token] += __shfl_down_sync(0xffffffffU, sums[token], step);
        if (threadIdx.x % 32 == 0) partial[token][threadIdx.x / 32] = sums[token];
    }
    __syncthreads();
    if (threadIdx.x < batch) {
        const auto* parts = partial[threadIdx.x];
        output[threadIdx.x * rows + blockIdx.x] = parts[0] + parts[1] + parts[2] + parts[3];
    }
}

int find_device() {
    int count = 0;
    check(cudaGetDeviceCount(&count), "find devices");
    if (count == 0) throw std::runtime_error("CUDA found no compute devices");
    int device = 0;
    check(cudaGetDevice(&device), "select device");
    check(cudaSetDevice(device), "activate device");
    return device;
}
} // namespace

struct CudaBackend::Impl {
    Impl(std::size_t max_input, std::size_t max_output)
        : device(find_device()), input_limit(max_input), output_limit(max_output),
          input(max_input * sizeof(float)), output(max_output * sizeof(float)) {}

    int device;
    std::size_t input_limit, output_limit;
    Stream stream;
    DeviceBuffer input, output;
    std::unordered_map<const void*, std::unique_ptr<DeviceBuffer>> matrices;
};

CudaBackend::CudaBackend(std::size_t max_input, std::size_t max_output)
    : impl_(std::make_unique<Impl>(max_input, max_output)) {}

CudaBackend::~CudaBackend() { cudaSetDevice(impl_->device); }

void CudaBackend::upload(const void* data, std::size_t bytes) {
    if (impl_->matrices.count(data)) return;
    auto buffer = std::make_unique<DeviceBuffer>(bytes);
    check(cudaMemcpy(buffer->data, data, bytes, cudaMemcpyHostToDevice), "upload packed weights");
    impl_->matrices.emplace(data, std::move(buffer));
}

void CudaBackend::multiply(const void* weights, Weight type, std::size_t stride, std::size_t width,
                           std::size_t rows, const float* input, float* output, std::size_t batch) {
    if (batch == 0 || batch > 8 || width > impl_->input_limit / batch || rows > impl_->output_limit / batch)
        throw std::invalid_argument("CUDA projection exceeds its workspace");
    if (type != Weight::Q6_K && type != Weight::Q8_0 && type != Weight::F32 &&
        type != Weight::F16 && type != Weight::BF16)
        throw std::invalid_argument("Unsupported CUDA weight format");
    check(cudaSetDevice(impl_->device), "activate device");
    auto stream = impl_->stream.value;
    const auto* device_weights = static_cast<const unsigned char*>(impl_->matrices.at(weights)->data);
    auto* x = static_cast<float*>(impl_->input.data);
    auto* y = static_cast<float*>(impl_->output.data);
    // On an error, drain the stream before returning ownership of the host buffers.
    try {
        check(cudaMemcpyAsync(x, input, batch * width * sizeof(float), cudaMemcpyHostToDevice, stream), "upload activations");
        auto launch = [&](auto format) {
            project<decltype(format)::value><<<static_cast<unsigned>(rows), threads_per_row, 0, stream>>>(
                device_weights, stride, width, rows, x, y, static_cast<unsigned>(batch));
        };
        switch (type) {
            case Weight::Q6_K: launch(std::integral_constant<Weight, Weight::Q6_K>{}); break;
            case Weight::Q8_0: launch(std::integral_constant<Weight, Weight::Q8_0>{}); break;
            case Weight::F32: launch(std::integral_constant<Weight, Weight::F32>{}); break;
            case Weight::F16: launch(std::integral_constant<Weight, Weight::F16>{}); break;
            case Weight::BF16: launch(std::integral_constant<Weight, Weight::BF16>{}); break;
        }
        check(cudaGetLastError(), "launch projection");
        check(cudaMemcpyAsync(output, y, batch * rows * sizeof(float), cudaMemcpyDeviceToHost, stream), "download activations");
        check(cudaStreamSynchronize(stream), "finish projection");
    } catch (...) {
        cudaStreamSynchronize(stream);
        throw;
    }
}

} // namespace scp
