#include "Core.hpp"

#include <cuda_runtime_api.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <iostream>

int main() {
    int devices = 0;
    const auto status = cudaGetDeviceCount(&devices);
    if (status == cudaErrorNoDevice || status == cudaErrorInsufficientDriver ||
        (status == cudaSuccess && devices == 0)) {
        std::cout << "No usable CUDA device: " << cudaGetErrorString(status) << '\n';
        return 77;
    }
    if (status != cudaSuccess) {
        std::cerr << cudaGetErrorString(status) << '\n';
        return 1;
    }
    try {
        constexpr std::size_t width = 512, rows = 5, batches = 8;
        constexpr std::array formats{scp::Weight::Q6_K, scp::Weight::Q8_0, scp::Weight::F32,
                                     scp::Weight::F16, scp::Weight::BF16};
        scp::CudaBackend backend(width * batches, rows * batches);
        std::array<std::vector<std::byte>, formats.size()> matrices;
        std::vector<float> x(width * batches), y(rows * batches);
        for (std::size_t i = 0; i < x.size(); ++i) x[i] = std::sin(static_cast<float>(i) * 0.59f) * .25f;
        for (std::size_t format = 0; format < formats.size(); ++format) {
            const auto type = formats[format];
            const auto stride = scp::row_bytes(type, width);
            auto& matrix = matrices[format];
            matrix.resize(stride * rows);
            for (std::size_t i = 0; i < matrix.size(); ++i) matrix[i] = std::byte((37 * i + i / 7) & 255);
            for (std::size_t offset = 0; offset < matrix.size();) {
                if (type == scp::Weight::Q6_K) {
                    matrix[offset + 208] = std::byte{0};
                    matrix[offset + 209] = std::byte{0x20};
                    offset += 210;
                } else if (type == scp::Weight::Q8_0) {
                    matrix[offset] = std::byte{0};
                    matrix[offset + 1] = std::byte{0x24};
                    offset += 34;
                } else {
                    // Limit the exponent for the float formats while retaining distinct mantissas.
                    if (type == scp::Weight::F32) {
                        matrix[offset + 2] &= std::byte{0x7f};
                        matrix[offset + 3] = std::byte{0x3d};
                        offset += 4;
                    } else {
                        matrix[offset + 1] = type == scp::Weight::F16 ? std::byte{0x2c} : std::byte{0x3d};
                        offset += 2;
                    }
                }
            }
            backend.upload(matrix.data(), matrix.size());
            for (const std::size_t batch : {1, 3, 8}) {
                backend.multiply(matrix.data(), type, stride, width, rows, x.data(), y.data(), batch);
                for (std::size_t token = 0; token < batch; ++token) {
                    const auto input = std::span(x).subspan(token * width, width);
                    for (std::size_t row = 0; row < rows; ++row) {
                        const auto expected = scp::row_dot(type, matrix.data() + row * stride, input, false);
                        const auto actual = y[token * rows + row];
                        if (!std::isfinite(actual) || std::abs(actual - expected) > 1e-4f * std::max(1.f, std::abs(expected)))
                            throw std::runtime_error("CUDA projection differs from CPU for tensor type " +
                                                     std::to_string(static_cast<unsigned>(type)));
                    }
                }
            }
        }
    } catch (const std::exception& failure) {
        std::cerr << failure.what() << '\n';
        return 1;
    }
}
