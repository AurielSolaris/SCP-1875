#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace scp {

struct Message {
    std::string role;
    std::string text;
};

inline constexpr std::size_t context_limit = 32768;

class Runtime {
public:
    Runtime(const std::string& path, unsigned threads = 0, bool scalar = false);
    ~Runtime();
    Runtime(const Runtime&) = delete;
    Runtime& operator=(const Runtime&) = delete;

    std::vector<std::uint32_t> tokenize(std::string_view text) const;
    std::string detokenize(std::span<const std::uint32_t> tokens) const;
    std::vector<std::uint32_t> chat_tokens(std::string_view system, std::span<const Message> messages) const;
    std::string generate(std::string_view system, std::span<const Message> messages, std::size_t max_tokens,
                         const std::atomic_bool& cancelled, bool structured = false);
    // Runs the same forward pass as generation and returns the last token's logits.
    std::vector<float> logits(std::span<const std::uint32_t> tokens, const std::atomic_bool& cancelled);
    void reset();
    unsigned threads() const;
    bool avx2() const;
    const std::string& backend() const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

std::vector<Message> parse_context(std::string_view json);
std::string validate_dialogue(std::string_view json);

} // namespace scp
