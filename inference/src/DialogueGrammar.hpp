#pragma once

#include <array>
#include <cctype>
#include <cstdint>
#include <string_view>

namespace scp {

inline constexpr std::array<std::string_view, 6> dialogue_moods{
    "curious", "calm", "concerned", "amused", "focused", "uneasy",
};
inline constexpr std::array<std::string_view, 6> dialogue_reactions{
    "recognition", "observation", "warning", "reflection", "reply", "none",
};

// An incremental grammar over decoded token bytes. It permits only the dialogue object,
 // while the model still chooses the dialogue text and the two enumerated values.
class DialogueGrammar {
public:
    [[nodiscard]] bool done() const { return phase_ == Phase::Done; }

    bool append(std::string_view piece, bool finish_soon) {
        if (piece.empty()) return false;
        for (const unsigned char byte : piece) {
            switch (phase_) {
                case Phase::Start:
                    if (!literal(byte, R"({"dialogue":")", Phase::Dialogue)) return false;
                    break;
                case Phase::Dialogue:
                    if (!dialogue(byte, finish_soon)) return false;
                    break;
                case Phase::MoodKey:
                    if (!literal(byte, R"(,"mood":")", Phase::Mood)) return false;
                    break;
                case Phase::Mood:
                    if (!choice(byte, dialogue_moods, Phase::ReactionKey)) return false;
                    break;
                case Phase::ReactionKey:
                    if (!literal(byte, R"(,"reaction":")", Phase::Reaction)) return false;
                    break;
                case Phase::Reaction:
                    if (!choice(byte, dialogue_reactions, Phase::Close)) return false;
                    break;
                case Phase::Close:
                    if (!literal(byte, "}", Phase::Done)) return false;
                    break;
                case Phase::Done:
                    if (!whitespace(byte)) return false;
                    break;
            }
        }
        return true;
    }

private:
    enum class Phase { Start, Dialogue, MoodKey, Mood, ReactionKey, Reaction, Close, Done };
    Phase phase_ = Phase::Start;
    std::size_t offset_ = 0, text_bytes_ = 0;
    unsigned whitespace_count_ = 0, unicode_digits_ = 0, continuation_ = 0;
    std::uint32_t choices_ = ~0U;
    bool in_quotes_ = false, escaped_ = false, meaningful_ = false;

    static bool whitespace(unsigned char byte) {
        return byte == ' ' || byte == '\t' || byte == '\r' || byte == '\n';
    }

    void advance(Phase next) {
        phase_ = next;
        offset_ = 0;
        whitespace_count_ = 0;
        choices_ = ~0U;
        in_quotes_ = false;
    }

    bool literal(unsigned char byte, std::string_view expected, Phase next) {
        if (!in_quotes_ && whitespace(byte)) return ++whitespace_count_ <= 2;
        if (byte != static_cast<unsigned char>(expected[offset_])) return false;
        if (byte == '"') in_quotes_ = !in_quotes_;
        whitespace_count_ = 0;
        if (++offset_ == expected.size()) advance(next);
        return true;
    }

    bool dialogue(unsigned char byte, bool finish_soon) {
        if (continuation_) {
            --continuation_;
            return (byte & 0xc0) == 0x80;
        }
        if (unicode_digits_) {
            --unicode_digits_;
            return std::isxdigit(byte) != 0;
        }
        if (escaped_) {
            escaped_ = false;
            if (byte == 'u') unicode_digits_ = 4;
            return std::string_view(R"("\/bfnrtu)").find(static_cast<char>(byte)) != std::string_view::npos;
        }
        if (byte == '"') {
            if (!meaningful_) return false;
            advance(Phase::MoodKey);
            return true;
        }
        if (byte < 32 || (meaningful_ && (finish_soon || text_bytes_ >= 480))) return false;
        ++text_bytes_;
        meaningful_ = meaningful_ || byte != ' ';
        if (byte == '\\') escaped_ = true;
        if (byte >= 0xc2 && byte <= 0xdf) continuation_ = 1;
        else if (byte >= 0xe0 && byte <= 0xef) continuation_ = 2;
        else if (byte >= 0xf0 && byte <= 0xf4) continuation_ = 3;
        else if (byte >= 0x80) return false;
        return true;
    }

    template<std::size_t N>
    bool choice(unsigned char byte, const std::array<std::string_view, N>& values, Phase next) {
        std::uint32_t remaining = 0;
        for (std::size_t i = 0; i < N; ++i) {
            if ((choices_ & (1U << i)) == 0) continue;
            if (byte == '"' && offset_ == values[i].size()) {
                advance(next);
                return true;
            }
            if (offset_ < values[i].size() && byte == static_cast<unsigned char>(values[i][offset_]))
                remaining |= 1U << i;
        }
        choices_ = remaining;
        ++offset_;
        return remaining != 0;
    }
};

} // namespace scp
