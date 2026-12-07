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
constexpr std::string_view qwen_pattern =
    R"((?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\r\n\p{L}\p{N}]?\p{L}+|\p{N}| ?[^\s\p{L}\p{N}]+[\r\n]*|\s*[\r\n]+|\s+(?!\S)|\s+)";
constexpr std::string_view gpt2_pattern =
    R"('(?:s|t|re|ve|m|ll|d)| ?\p{L}+| ?\p{N}+| ?[^\s\p{L}\p{N}]+|\s+(?!\S)|\s+)";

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
    explicit Pattern(std::string_view regex) {
        int error;
        PCRE2_SIZE offset;
        code = pcre2_compile(reinterpret_cast<PCRE2_SPTR>(regex.data()), regex.size(),
                            PCRE2_UTF | PCRE2_UCP, &error, &offset, nullptr);
        require(code != nullptr, "Could not compile model pre-tokenizer");
    }
    ~Pattern() { pcre2_code_free(code); }
    pcre2_code* code{};
};

Tokenizer::Tokenizer(const Json& meta) {
    const auto pre = meta.value("tokenizer.ggml.pre", "");
    const auto architecture = meta.at("general.architecture").get<std::string>();
    qwen_chat_ = architecture == "qwen2" || architecture == "qwen3";
    require(meta.value("tokenizer.ggml.model", "") == "gpt2" &&
            (qwen_chat_ ? pre == "qwen2" : (pre == "dbrx" || pre == "granite-docling")),
            "Unsupported byte-level tokenizer for " + architecture);
    im_chat_ = qwen_chat_ || pre == "granite-docling";
    pattern_ = std::make_unique<Pattern>(qwen_chat_ ? qwen_pattern : im_chat_ ? gpt2_pattern : dbrx_pattern);
    require(!meta.value("tokenizer.ggml.add_bos_token", !im_chat_), "Unexpected model BOS policy");
    const auto templ = meta.at("tokenizer.chat_template").get<std::string>();
    const auto has = [&](std::string_view marker) { return templ.find(marker) != std::string::npos; };
    if (qwen_chat_) {
        require(has("<|im_start|>") && has("<|im_end|>") && has("add_generation_prompt"),
                "Incompatible Qwen chat template");
        qwen_no_thinking_ = architecture == "qwen3" && has("enable_thinking");
    } else {
        require(im_chat_ ? (has("<|im_start|>system") && has("<|im_start|>assistant") &&
                            has("<|im_end|>") && has("<think></think>"))
                         : (has("<|start_of_role|>system<|end_of_role|>") &&
                            has("<|start_of_role|>assistant<|end_of_role|>") && has("<|end_of_text|>")),
                "Incompatible Granite chat template");
    }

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
    role_start_ = ids_.at(im_chat_ ? "<|im_start|>" : "<|start_of_role|>");
    if (!im_chat_) role_end_ = ids_.at("<|end_of_role|>");
    eos_ = meta.at("tokenizer.ggml.eos_token_id").get<std::uint32_t>();
    require(eos_ == ids_.at(im_chat_ ? "<|im_end|>" : "<|end_of_text|>") &&
            !normal(eos_) && !normal(role_start_) && (im_chat_ || !normal(role_end_)),
            "Unexpected chat special tokens");
    if ((im_chat_ && !qwen_chat_) || qwen_no_thinking_) {
        think_open_ = ids_.at("<think>");
        think_close_ = ids_.at("</think>");
        require(!normal(think_open_) && !normal(think_close_), "Unexpected thinking markers");
    }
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
    for (std::size_t i = text.find_first_of("<["); i != std::string_view::npos;
         i = text.find_first_of("<[", i + 1)) {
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
        if (im_chat_) text(std::string(name) + "\n");
        else {
            text(name);
            tokens.push_back(role_end_);
        }
    };
    auto no_thinking = [&] {
        tokens.push_back(think_open_);
        tokens.push_back(think_close_);
    };
    auto turn = [&](std::string_view name, std::string_view content) {
        if (qwen_chat_ || (im_chat_ && name != "assistant")) {
            tokens.push_back(role_start_);
            text(std::string(name) + "\n" + std::string(content));
        } else {
            role(name);
            if (im_chat_) {
                no_thinking();
                constexpr std::string_view whitespace = " \t\r\n\f\v";
                const auto first = content.find_first_not_of(whitespace);
                content = first == std::string_view::npos ? std::string_view{} :
                    content.substr(first, content.find_last_not_of(whitespace) - first + 1);
            }
            text(content);
        }
        tokens.push_back(eos_);
        text("\n");
    };
    turn("system", system);
    for (const auto& message : messages) {
        require(message.role == "user" || message.role == "assistant", "Unsupported dialogue role");
        turn(message.role, message.text);
    }
    role("assistant");
    if (qwen_no_thinking_) {
        tokens.push_back(think_open_);
        text("\n\n");
        tokens.push_back(think_close_);
        text("\n\n");
    } else if (im_chat_ && !qwen_chat_) {
        no_thinking();
    }
    return tokens;
}
} // namespace scp
