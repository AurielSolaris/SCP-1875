#include "Core.hpp"

#define PCRE2_CODE_UNIT_WIDTH 8
#include <pcre2.h>

#include <algorithm>
#include <limits>
#include <queue>

namespace scp {
namespace {
constexpr std::string_view dbrx_pattern =
    R"((?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\r\n\p{L}\p{N}]?\p{L}+|\p{N}{1,3}| ?[^\s\p{L}\p{N}]+[\r\n]*|\s*[\r\n]+|\s+(?!\S)|\s+)";

std::string utf8(unsigned codepoint) {
    if (codepoint < 128) return std::string(1, static_cast<char>(codepoint));
    return {static_cast<char>(0xc0 | (codepoint >> 6)), static_cast<char>(0x80 | (codepoint & 63))};
}

std::uint64_t pair_key(std::uint32_t left, std::uint32_t right) {
    return (static_cast<std::uint64_t>(left) << 32) | right;
}

constexpr auto end = std::numeric_limits<std::size_t>::max();
} // namespace

struct Tokenizer::Pattern {
    Pattern() {
        int error;
        PCRE2_SIZE offset;
        code = pcre2_compile(reinterpret_cast<PCRE2_SPTR>(dbrx_pattern.data()), dbrx_pattern.size(),
                            PCRE2_UTF | PCRE2_UCP, &error, &offset, nullptr);
        require(code != nullptr, "Could not compile Granite pre-tokenizer");
    }
    ~Pattern() { pcre2_code_free(code); }
    pcre2_code* code{};
};

Tokenizer::Tokenizer(const Json& meta) : pattern_(std::make_unique<Pattern>()) {
    require(meta.value("tokenizer.ggml.model", "") == "gpt2" && meta.value("tokenizer.ggml.pre", "") == "dbrx",
            "Expected Granite's DBRX byte-level BPE tokenizer");
    require(!meta.value("tokenizer.ggml.add_bos_token", true), "Unexpected Granite BOS policy");
    const auto templ = meta.at("tokenizer.chat_template").get<std::string>();
    require(templ.find("<|start_of_role|>system<|end_of_role|>") != std::string::npos &&
            templ.find("<|start_of_role|>assistant<|end_of_role|>") != std::string::npos &&
            templ.find("<|end_of_text|>") != std::string::npos, "Incompatible Granite chat template");

    const auto& vocab = meta.at("tokenizer.ggml.tokens");
    types_ = meta.at("tokenizer.ggml.token_type").get<std::vector<int>>();
    require(vocab.is_array() && vocab.size() > 256 && vocab.size() == types_.size(), "Invalid tokenizer vocabulary");
    decoded_.resize(vocab.size());
    for (std::uint32_t id = 0; id < vocab.size(); ++id) {
        const auto token = vocab[id].get<std::string>();
        // Some GGUF vocabularies use placeholder strings for unused slots.
        if (!ids_.emplace(token, id).second) require(types_[id] != 1, "Duplicate tokenizer token");
        if (types_[id] == 3 || types_[id] == 4) special_.emplace_back(token, id);
    }

    std::unordered_map<std::string, char> inverse;
    unsigned next = 256;
    for (unsigned b = 0; b < 256; ++b) {
        const bool printable = (b >= 33 && b <= 126) || (b >= 161 && b <= 172) || b >= 174;
        const auto encoded = utf8(printable ? b : next++);
        const auto found = ids_.find(encoded);
        require(found != ids_.end() && types_[found->second] == 1, "Missing byte token");
        bytes_[b] = found->second;
        inverse.emplace(encoded, static_cast<char>(b));
    }
    for (std::uint32_t id = 0; id < vocab.size(); ++id) {
        const auto& token = vocab[id].get_ref<const std::string&>();
        if (types_[id] != 1) {
            decoded_[id] = token;
            continue;
        }
        for (std::size_t offset = 0; offset < token.size();) {
            const auto length = (static_cast<unsigned char>(token[offset]) < 128) ? 1U : 2U;
            const auto found = inverse.find(token.substr(offset, length));
            require(found != inverse.end(), "Invalid byte encoding in vocabulary");
            decoded_[id].push_back(found->second);
            offset += length;
        }
    }

    const auto& merges = meta.at("tokenizer.ggml.merges");
    require(merges.is_array(), "Invalid tokenizer merge table");
    for (std::uint32_t rank = 0; rank < merges.size(); ++rank) {
        const auto& merge = merges[rank].get_ref<const std::string&>();
        const auto space = merge.find(' ');
        require(space != std::string::npos && space > 0 && space + 1 < merge.size(), "Invalid BPE merge");
        const auto left = merge.substr(0, space);
        const auto right = merge.substr(space + 1);
        const auto a = ids_.find(left), b = ids_.find(right), target = ids_.find(left + right);
        require(a != ids_.end() && b != ids_.end() && target != ids_.end(), "Merge references unknown token");
        merges_.try_emplace(pair_key(a->second, b->second), rank, target->second);
    }
    role_start_ = ids_.at("<|start_of_role|>");
    role_end_ = ids_.at("<|end_of_role|>");
    eos_ = meta.at("tokenizer.ggml.eos_token_id").get<std::uint32_t>();
    require(eos_ == ids_.at("<|end_of_text|>") && !normal(eos_) && !normal(role_start_) && !normal(role_end_),
            "Unexpected Granite special tokens");
    std::sort(special_.begin(), special_.end(), [](const auto& a, const auto& b) { return a.first.size() > b.first.size(); });
}

Tokenizer::~Tokenizer() = default;

std::vector<std::uint32_t> Tokenizer::encode(std::string_view text, bool special_tokens) const {
    require(text.size() <= (2U << 20), "Tokenizer input exceeds 2 MiB");
    std::vector<std::uint32_t> tokens;
    if (text.empty()) return tokens;

    struct ByteToken { std::uint32_t id; std::size_t previous, next; bool live = true; };
    struct Pair {
        std::uint32_t rank, merged, left_id, right_id;
        std::size_t left, right;
        bool operator<(const Pair& other) const {
            return rank != other.rank ? rank > other.rank : left > other.left;
        }
    };
    auto bpe = [&](std::string_view piece) {
        if (piece.size() == 1) {
            tokens.push_back(bytes_[static_cast<unsigned char>(piece[0])]);
            return;
        }
        std::vector<ByteToken> nodes;
        nodes.reserve(piece.size());
        for (std::size_t i = 0; i < piece.size(); ++i) {
            nodes.push_back({bytes_[static_cast<unsigned char>(piece[i])], i == 0 ? end : i - 1,
                             i + 1 == piece.size() ? end : i + 1});
        }
        std::priority_queue<Pair> tasks;
        auto queue = [&](std::size_t left) {
            if (left == end) return;
            const auto right = nodes[left].next;
            if (right == end) return;
            const auto a = nodes[left].id, b = nodes[right].id;
            if (const auto it = merges_.find(pair_key(a, b)); it != merges_.end()) {
                tasks.push({it->second.first, it->second.second, a, b, left, right});
            }
        };
        for (std::size_t i = 0; i < nodes.size(); ++i) queue(i);
        while (!tasks.empty()) {
            const auto pair = tasks.top();
            tasks.pop();
            auto& left = nodes[pair.left];
            auto& right = nodes[pair.right];
            if (!left.live || !right.live || left.next != pair.right ||
                left.id != pair.left_id || right.id != pair.right_id) continue;
            left.id = pair.merged;
            left.next = right.next;
            right.live = false;
            if (left.next != end) nodes[left.next].previous = pair.left;
            queue(left.previous);
            queue(pair.left);
        }
        for (std::size_t i = 0; i != end; i = nodes[i].next) tokens.push_back(nodes[i].id);
    };

    const auto release = [](pcre2_match_data* data) { pcre2_match_data_free(data); };
    std::unique_ptr<pcre2_match_data, decltype(release)> match(pcre2_match_data_create_from_pattern(pattern_->code, nullptr), release);
    require(match != nullptr, "Could not allocate tokenizer match data");
    auto plain = [&](std::string_view part) {
        for (std::size_t start = 0; start < part.size();) {
            const auto result = pcre2_match(pattern_->code, reinterpret_cast<PCRE2_SPTR>(part.data()),
                part.size(), start, PCRE2_ANCHORED | (start ? PCRE2_NO_UTF_CHECK : 0), match.get(), nullptr);
            require(result > 0, "Tokenizer received invalid UTF-8 or unmatched input");
            const auto* offsets = pcre2_get_ovector_pointer(match.get());
            require(offsets[1] > start, "Empty pre-tokenizer match");
            bpe(part.substr(start, offsets[1] - start));
            start = offsets[1];
        }
    };

    if (!special_tokens) {
        plain(text);
        return tokens;
    }
    std::size_t from = 0;
    for (std::size_t i = text.find('<'); i != std::string_view::npos; i = text.find('<', i + 1)) {
        const auto found = std::find_if(special_.begin(), special_.end(),
            [&](const auto& marker) { return !marker.first.empty() && text.substr(i).starts_with(marker.first); });
        if (found == special_.end()) continue;
        plain(text.substr(from, i - from));
        tokens.push_back(found->second);
        from = i + found->first.size();
        i = from - 1;
    }
    plain(text.substr(from));
    return tokens;
}

std::string Tokenizer::decode(std::span<const std::uint32_t> tokens) const {
    std::string output;
    for (const auto token : tokens) {
        require(token < decoded_.size(), "Invalid token ID");
        output += decoded_[token];
    }
    return output;
}

std::vector<std::uint32_t> Tokenizer::chat(std::string_view system, std::span<const Message> messages) const {
    require(!system.empty(), "A nonempty system prompt is required");
    std::vector<std::uint32_t> tokens;
    auto text = [&](std::string_view value) {
        const auto ordinary = encode(value, false);
        tokens.insert(tokens.end(), ordinary.begin(), ordinary.end());
    };
    auto role = [&](std::string_view name) {
        tokens.push_back(role_start_);
        text(name);
        tokens.push_back(role_end_);
    };
    auto turn = [&](std::string_view name, std::string_view content) {
        role(name);
        text(content);
        tokens.push_back(eos_);
        text("\n");
    };
    turn("system", system);
    for (const auto& message : messages) {
        require(message.role == "user" || message.role == "assistant", "Unsupported dialogue role");
        turn(message.role, message.text);
    }
    role("assistant");
    return tokens;
}
} // namespace scp
