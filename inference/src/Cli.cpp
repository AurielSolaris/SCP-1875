#include "Inference.hpp"

#include <chrono>
#include <iostream>
#include <iterator>
#include <nlohmann/json.hpp>

int main(int argc, char** argv) {
    using Json = nlohmann::json;
    using Clock = std::chrono::steady_clock;
    try {
        if (argc < 3 || argc > 5) throw std::invalid_argument(
            "Usage: scp-infer MODEL {backend|tokens|detokenize|chat-tokens|logits|logits-stepped|generate|raw|benchmark} [threads] [scalar]");
        const auto load_start = Clock::now();
        scp::Runtime runtime(argv[1], argc > 3 ? static_cast<unsigned>(std::stoul(argv[3])) : 0,
                             argc > 4 && std::string_view(argv[4]) == "scalar");
        const auto loaded = Clock::now();
        const std::string_view mode = argv[2];
        const std::string input(std::istreambuf_iterator<char>(std::cin), {});
        const std::atomic_bool cancelled{false};
        if (mode == "backend") {
            std::cout << runtime.backend() << '\n';
        } else if (mode == "tokens") {
            std::cout << Json(runtime.tokenize(input)).dump() << '\n';
        } else if (mode == "detokenize") {
            const auto tokens = Json::parse(input).get<std::vector<std::uint32_t>>();
            std::cout << runtime.detokenize(tokens);
        } else if (mode == "benchmark") {
            const auto sizes = Json::parse(input).get<std::vector<std::size_t>>();
            auto elapsed = [](auto first, auto last) { return std::chrono::duration<double>(last - first).count(); };
            std::cout << "load_seconds=" << elapsed(load_start, loaded) << " threads=" << runtime.threads()
                      << " avx2=" << runtime.avx2() << " backend=" << runtime.backend() << '\n';
            const auto example = runtime.tokenize("The position is unchanged. ");
            for (auto size : sizes) {
                if (size == 0 || size > scp::context_limit) throw std::invalid_argument("Invalid benchmark size");
                runtime.reset();
                std::vector<std::uint32_t> tokens;
                for (std::size_t i = 0; i < size; ++i) tokens.push_back(example[i % example.size()]);
                const auto start = Clock::now();
                runtime.logits(tokens, cancelled);
                const auto prefill = Clock::now();
                tokens.push_back(example.front());
                if (size < scp::context_limit) runtime.logits(tokens, cancelled);
                std::cout << "tokens=" << size << " prefill_seconds=" << elapsed(start, prefill);
                if (size < scp::context_limit) std::cout << " next_token_seconds=" << elapsed(prefill, Clock::now());
                std::cout << std::endl;
            }
        } else {
            const auto data = Json::parse(input);
            if (mode == "logits" || mode == "logits-stepped") {
                const auto tokens = data.get<std::vector<std::uint32_t>>();
                if (mode == "logits-stepped") {
                    for (std::size_t i = 1; i < tokens.size(); ++i)
                        runtime.logits(std::span(tokens).first(i), cancelled);
                }
                std::cout << Json(runtime.logits(tokens, cancelled)).dump() << '\n';
            } else {
                const auto system = data.at("system").get<std::string>();
                const auto messages = scp::parse_context(input);
                if (mode == "chat-tokens") {
                    std::cout << Json(runtime.chat_tokens(system, messages)).dump() << '\n';
                } else {
                    if (mode != "generate" && mode != "raw") throw std::invalid_argument("Unknown CLI mode");
                    const auto response = runtime.generate(system, messages, data.value("max_tokens", 128), cancelled, mode == "generate");
                    std::cout << (mode == "generate" ? scp::validate_dialogue(response) : response) << '\n';
                }
            }
        }
    } catch (const std::exception& failure) {
        std::cerr << failure.what() << '\n';
        return 1;
    }
}
