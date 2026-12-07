#pragma once

#include "Inference.hpp"
#include "CudaBackend.hpp"

#include <condition_variable>
#include <functional>
#include <mutex>
#include <stdexcept>
#include <thread>
#include <unordered_map>
#include <nlohmann/json.hpp>

namespace scp {
using Json = nlohmann::json;

float half(std::uint16_t value);
std::size_t row_bytes(Weight type, std::size_t width);
void unpack_row(Weight type, const std::byte* bytes, std::span<float> output, bool avx2 = false);
float row_dot(Weight type, const std::byte* bytes, std::span<const float> input, bool avx2);
float vector_dot(const float* a, const float* b, std::size_t size, bool avx2);
bool cpu_has_avx2();

struct Tensor {
    std::size_t width;
    std::size_t rows;
    Weight type;
    const std::byte* data;
    const std::byte* row(std::size_t index) const { return data + index * row_bytes(type, width); }
};

class Gguf {
public:
    explicit Gguf(const std::string& path);
    ~Gguf();
    Gguf(const Gguf&) = delete;
    Gguf& operator=(const Gguf&) = delete;

    Json metadata;
    std::unordered_map<std::string, Tensor> tensors;
private:
    struct Mapping;
    std::unique_ptr<Mapping> mapping_;
};

class Workers {
public:
    explicit Workers(unsigned count);
    ~Workers();
    unsigned count() const { return static_cast<unsigned>(threads_.size() + 1); }
    void run(std::size_t size, const std::function<void(std::size_t, std::size_t)>& job);

private:
    std::vector<std::thread> threads_;
    std::mutex mutex_;
    std::condition_variable ready_, done_;
    std::size_t epoch_ = 0, remaining_ = 0, size_ = 0;
    bool stopping_ = false;
    const std::function<void(std::size_t, std::size_t)>* job_ = nullptr;
    std::exception_ptr failure_;
};

class Tokenizer {
public:
    explicit Tokenizer(const Json& meta);
    ~Tokenizer();
    std::vector<std::uint32_t> encode(std::string_view text, bool special_tokens = true) const;
    std::string decode(std::span<const std::uint32_t> tokens) const;
    std::vector<std::uint32_t> chat(std::string_view system, std::span<const Message> messages) const;
    std::uint32_t eos() const { return eos_; }
    bool normal(std::size_t token) const { return types_[token] == 1; }
    std::size_t size() const { return decoded_.size(); }
    std::string_view piece(std::size_t token) const { return decoded_[token]; }

private:
    struct Pattern;
    std::unique_ptr<Pattern> pattern_;
    std::unordered_map<std::string, std::uint32_t> ids_;
    std::unordered_map<std::uint64_t, std::pair<std::uint32_t, std::uint32_t>> merges_;
    std::vector<std::string> decoded_;
    std::vector<int> types_;
    std::vector<std::pair<std::string, std::uint32_t>> special_;
    std::uint32_t bytes_[256]{};
    std::uint32_t role_start_{}, role_end_{}, eos_{};
    std::uint32_t think_open_{}, think_close_{};
    bool im_chat_ = false;
    bool qwen_chat_ = false;
    bool qwen_no_thinking_ = false;
};

void require(bool condition, std::string_view explanation);
void check_cancelled(const std::atomic_bool& cancelled);

} // namespace scp
