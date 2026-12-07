#include "Core.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <iostream>
#include <random>

namespace {
void expect(bool value, const char* explanation) {
    if (!value) throw std::runtime_error(explanation);
}

void quantization() {
    constexpr std::size_t blocks = 32;
    std::vector<std::byte> packed(1 + blocks * 210);
    std::vector<float> expected(blocks * 256), input(expected.size()), decoded(expected.size());
    std::mt19937 random(1875);
    for (std::size_t b = 0; b < blocks; ++b) {
        auto* bytes = packed.data() + 1 + b * 210;
        // Pack independent reference samples into the published Q6_K layout.
        for (unsigned i = 0; i < 16; ++i) bytes[192 + i] = std::byte(static_cast<unsigned char>(static_cast<int>(random() % 255) - 127));
        const std::uint16_t half_scale = 0x2400; // 1/64
        std::memcpy(bytes + 208, &half_scale, sizeof(half_scale));
        for (unsigned index = 0; index < 256; ++index) {
            const unsigned quant = random() % 64;
            const unsigned half_block = index / 128;
            const unsigned within = index % 128;
            const unsigned lane = within % 32;
            const unsigned quarter = within / 32;
            bytes[half_block * 64 + ((quarter % 2) * 32) + lane] |= std::byte((quant & 15) << ((quarter / 2) * 4));
            bytes[128 + half_block * 32 + lane] |= std::byte((quant >> 4) << (quarter * 2));
            std::int8_t scale;
            std::memcpy(&scale, bytes + 192 + index / 16, 1);
            expected[b * 256 + index] = (static_cast<int>(quant) - 32) * scale / 64.f;
            input[b * 256 + index] = (static_cast<int>(random() % 213) - 106) / 107.f;
        }
    }
    double oracle = 0;
    for (std::size_t index = 0; index < input.size(); ++index)
        oracle += static_cast<double>(expected[index]) * input[index];
    for (bool simd : {false, scp::cpu_has_avx2()}) {
        std::fill(decoded.begin(), decoded.end(), 0.f);
        scp::unpack_row(scp::Weight::Q6_K, packed.data() + 1, decoded, simd);
        expect(decoded == expected, "Q6_K reconstruction mismatch");
        const auto result = scp::row_dot(scp::Weight::Q6_K, packed.data() + 1, input, simd);
        expect(std::abs(result - oracle) < 0.07, "Q6_K dot differs from double precision reference");
    }
    expect(scp::half(0x0001) == 0x1p-24f && scp::half(0xbc00) == -1, "FP16 value mismatch");
    try {
        scp::row_bytes(scp::Weight::Q6_K, 255);
        throw std::runtime_error("Incomplete Q6_K block was accepted");
    } catch (const std::invalid_argument&) {}
}

void workers() {
    scp::Workers pool(4);
    std::vector<int> written(103);
    for (int trial = 0; trial < 10; ++trial)
        pool.run(written.size(), [&](std::size_t first, std::size_t last) {
            for (; first < last; ++first) ++written[first];
        });
    expect(std::all_of(written.begin(), written.end(), [](int times) { return times == 10; }), "Worker partition failure");
    const std::atomic_bool cancelled{true};
    try {
        pool.run(20, [&](std::size_t, std::size_t) { scp::check_cancelled(cancelled); });
        throw std::logic_error("Cancellation was ignored");
    } catch (const std::runtime_error&) {}
    pool.run(20, [](std::size_t, std::size_t) {});
}

void json() {
    const auto answer = scp::validate_dialogue(R"({"dialogue":"Your knight moved.","mood":"curious","reaction":"observation"})");
    expect(!answer.empty(), "Dialogue rejected");
    const auto entries = scp::parse_context(R"({"version":1,"messages":[{"role":"user","content":"Hello"}]})");
    expect(entries.size() == 1, "Context rejected");
    try {
        scp::validate_dialogue(R"({"dialogue":"Hi","mood":"curious","reaction":"reply","move":"e2e4"})");
        throw std::logic_error("Additional fields accepted");
    } catch (const std::invalid_argument&) {}
}
} // namespace

int main() {
    try {
        quantization();
        workers();
        json();
        return 0;
    } catch (const std::exception& failure) {
        std::cerr << failure.what() << '\n';
        return 1;
    }
}
