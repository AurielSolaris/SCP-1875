#include "Core.hpp"
#include "DialogueGrammar.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <limits>

namespace scp {
namespace {

struct Config {
    std::size_t blocks, width, heads, kv_heads, head_width, feed_forward, vocabulary, context, rotated;
    const std::string architecture;
    float theta, epsilon, attention, embedding, residual, logits;

    explicit Config(const Json& meta) : architecture(meta.at("general.architecture").get<std::string>()) {
        auto dimension = [&](const char* suffix, std::size_t maximum, std::size_t fallback = 0) {
            const auto key = architecture + "." + suffix;
            const auto value = meta.value(key, static_cast<std::int64_t>(fallback));
            require(value > 0 && static_cast<std::uint64_t>(value) <= maximum, "Invalid " + key);
            return static_cast<std::size_t>(value);
        };
        auto scale = [&](const char* suffix, float fallback = 0) {
            const auto key = architecture + "." + suffix;
            const auto value = meta.value(key, fallback);
            require(std::isfinite(value) && value > 0, "Invalid " + key);
            return value;
        };
        blocks = dimension("block_count", 128);
        width = dimension("embedding_length", 8192);
        heads = dimension("attention.head_count", 128);
        require(width % heads == 0 || meta.contains(architecture + ".attention.key_length"),
                "Attention width must be divisible by head count when head width is implicit");
        head_width = dimension("attention.key_length", 256, width / heads);
        require(dimension("attention.value_length", 256, head_width) == head_width, "Mismatched key/value head widths");
        const auto& kv = meta.at(architecture + ".attention.head_count_kv");
        if (kv.is_array()) {
            require(kv.size() == blocks, "Invalid layer KV head metadata");
            kv_heads = kv[0].get<std::size_t>();
            require(std::all_of(kv.begin(), kv.end(), [&](const auto& item) {
                return item.template get<std::size_t>() == kv_heads;
            }), "Only homogeneous dense GQA layers are supported");
        } else {
            kv_heads = kv.get<std::size_t>();
        }
        require(kv_heads > 0 && kv_heads <= heads && heads % kv_heads == 0, "Invalid grouped-query configuration");
        feed_forward = dimension("feed_forward_length", 32768);
        vocabulary = dimension("vocab_size", 262144, meta.at("tokenizer.ggml.tokens").size());
        context = std::min(dimension("context_length", 1048576), context_limit);
        rotated = dimension("rope.dimension_count", head_width, head_width);
        require(rotated % 2 == 0, "RoPE dimension must be even");
        require(meta.value(architecture + ".expert_count", 0) == 0 && meta.value(architecture + ".expert_used_count", 0) == 0,
                "Mixture-of-experts checkpoints are unsupported");
        require(meta.value(architecture + ".rope.scaling.type", "none") == "none", "Scaled RoPE is unsupported");
        theta = scale("rope.freq_base");
        epsilon = scale("attention.layer_norm_rms_epsilon");
        if (granite()) {
            attention = scale("attention.scale");
            embedding = scale("embedding_scale");
            residual = scale("residual_scale");
            logits = scale("logit_scale");
        } else {
            require(meta.value(architecture + ".attention.sliding_window", 0) == 0,
                    "Sliding-window Qwen checkpoints are unsupported");
            attention = 1.0f / std::sqrt(static_cast<float>(head_width));
            embedding = residual = logits = 1.0f;
        }
    }

    bool granite() const { return architecture == "granite"; }
    bool qwen2() const { return architecture == "qwen2"; }
    std::size_t q_width() const { return heads * head_width; }
    std::size_t kv_width() const { return kv_heads * head_width; }
};

struct Layer {
    Tensor attention_norm, q, k, v, output;
    Tensor feed_norm, gate, up, down;
    std::vector<float> q_bias, k_bias, v_bias, q_norm, k_norm;
    std::vector<float> keys, values;
};

unsigned worker_count(unsigned requested) {
    if (requested) return requested;
    return std::clamp(std::thread::hardware_concurrency() / 2, 1U, 4U);
}

} // namespace

struct Runtime::Impl {
    Impl(const std::string& path, unsigned threads, bool scalar)
        : file(path), config(file.metadata), tokenizer(file.metadata), pool(worker_count(threads)),
          simd(!scalar && cpu_has_avx2()),
          embeddings(tensor("token_embd.weight", config.width, config.vocabulary)),
          final_norm(tensor("output_norm.weight", config.width, 1)),
          output(file.tensors.contains("output.weight") ?
              tensor("output.weight", config.width, config.vocabulary) : embeddings),
          x(config.width), normalized(config.width), q(config.q_width()), k(config.kv_width()), v(config.kv_width()),
          attended(config.q_width()), projected(config.width), gate(config.feed_forward), up(config.feed_forward),
          logits(config.vocabulary), rope_cos(config.rotated / 2), rope_sin(config.rotated / 2),
          rope_frequency(config.rotated / 2), scores(config.heads * config.context) {
        require(tokenizer.size() == config.vocabulary, "Vocabulary size differs from model metadata");
        require(file.tensors.size() == 2 + config.blocks * (config.granite() ? 9 : config.qwen2() ? 12 : 11) +
                (file.tensors.contains("output.weight") ? 1 : 0), "Unexpected tensors in " + config.architecture + " checkpoint");
        layers.reserve(config.blocks);
        for (std::size_t i = 0; i < config.blocks; ++i) {
            const auto name = "blk." + std::to_string(i) + ".";
            layers.push_back({
                tensor(name + "attn_norm.weight", config.width, 1),
                tensor(name + "attn_q.weight", config.width, config.q_width()),
                tensor(name + "attn_k.weight", config.width, config.kv_width()),
                tensor(name + "attn_v.weight", config.width, config.kv_width()),
                tensor(name + "attn_output.weight", config.q_width(), config.width),
                tensor(name + "ffn_norm.weight", config.width, 1),
                tensor(name + "ffn_gate.weight", config.width, config.feed_forward),
                tensor(name + "ffn_up.weight", config.width, config.feed_forward),
                tensor(name + "ffn_down.weight", config.feed_forward, config.width), {}, {}, {}, {}, {}, {}, {},
            });
            auto& layer = layers.back();
            auto vector = [&](const char* suffix, std::size_t width) {
                const auto weights = tensor(name + suffix, width, 1);
                std::vector<float> result(width);
                unpack_row(weights.type, weights.data, result);
                require(std::all_of(result.begin(), result.end(), [](float v) { return std::isfinite(v); }),
                        name + suffix + " contains non-finite values");
                return result;
            };
            if (config.qwen2()) {
                layer.q_bias = vector("attn_q.bias", config.q_width());
                layer.k_bias = vector("attn_k.bias", config.kv_width());
                layer.v_bias = vector("attn_v.bias", config.kv_width());
            } else if (!config.granite()) {
                layer.q_norm = vector("attn_q_norm.weight", config.head_width);
                layer.k_norm = vector("attn_k_norm.weight", config.head_width);
            }
        }
        for (std::size_t i = 0; i < rope_frequency.size(); ++i)
            rope_frequency[i] = std::pow(static_cast<double>(config.theta), -2.0 * i / config.rotated);
        cached.reserve(config.context);
        const auto* selection = std::getenv("CHESS_INFERENCE_BACKEND");
#ifdef SCP_ENABLE_CUDA
        constexpr std::string_view default_backend = "auto";
#else
        constexpr std::string_view default_backend = "cpu";
#endif
        const std::string_view request = selection && *selection ? selection : default_backend;
        require(request == "cpu" || request == "cuda" || request == "auto",
                "CHESS_INFERENCE_BACKEND must be cpu, cuda, or auto");
        if (scalar || request == "cpu") return;
#ifdef SCP_ENABLE_CUDA
        try {
            const auto batch_activations = prefill_batch * std::max({config.width, config.feed_forward, config.q_width()});
            auto candidate = std::make_unique<CudaBackend>(batch_activations,
                std::max(config.vocabulary, batch_activations));
            auto upload = [&](const Tensor& matrix) {
                candidate->upload(matrix.data, row_bytes(matrix.type, matrix.width) * matrix.rows);
            };
            for (const auto& layer : layers) {
                for (const auto* matrix : {&layer.q, &layer.k, &layer.v, &layer.output, &layer.gate, &layer.up, &layer.down})
                    upload(*matrix);
            }
            upload(output);
            // Check that the selected GPU can execute the supplied device image before
            // reporting CUDA available or committing to it for the session.
            candidate->multiply(output.data, output.type, row_bytes(output.type, output.width), output.width,
                                output.rows, x.data(), logits.data(), 1);
            cuda = std::move(candidate);
            backend = "CUDA";
        } catch (const std::runtime_error& failure) {
            if (request == "cuda") throw;
            backend = std::string("CPU (CUDA unavailable: ") + failure.what() + ")";
        }
#else
        if (request == "cuda") throw std::runtime_error("CUDA backend was not built. Enable SCP_ENABLE_CUDA in CMake.");
        backend = "CPU (CUDA backend was not built)";
#endif
    }

    Gguf file;
    Config config;
    Tokenizer tokenizer;
    Workers pool;
    bool simd;
    std::string backend = "CPU";
#ifdef SCP_ENABLE_CUDA
    std::unique_ptr<CudaBackend> cuda;
#endif
    Tensor embeddings, final_norm, output;
    std::vector<Layer> layers;
    std::vector<float> x, normalized, q, k, v, attended, projected, gate, up, logits;
    std::vector<float> rope_cos, rope_sin, rope_frequency, scores;
    std::vector<std::uint32_t> cached;
    std::size_t capacity = 0;
    bool logits_valid = false;
    std::mutex mutex;

    Tensor tensor(const std::string& name, std::size_t width, std::size_t rows) const {
        const auto entry = file.tensors.find(name);
        require(entry != file.tensors.end(), "Missing tensor " + name);
        require(entry->second.width == width && entry->second.rows == rows, "Unexpected shape for " + name);
        return entry->second;
    }

    void allocate(std::size_t required) {
        require(required <= config.context, "KV cache context limit exceeded");
        if (required <= capacity) return;
        const auto next = std::min(config.context, std::max(required, std::max<std::size_t>(64, capacity * 2)));
        for (auto& layer : layers) {
            layer.keys.resize(next * config.kv_width());
            layer.values.resize(next * config.kv_width());
        }
        capacity = next;
    }

    void matvec(const Tensor& weights, std::span<const float> input, std::span<float> out,
                const std::atomic_bool& cancelled) {
        check_cancelled(cancelled);
#ifdef SCP_ENABLE_CUDA
        if (cuda) {
            cuda->multiply(weights.data, weights.type, row_bytes(weights.type, weights.width), weights.width,
                           weights.rows, input.data(), out.data(), 1);
            check_cancelled(cancelled);
            return;
        }
#endif
        pool.run(weights.rows, [&](std::size_t begin, std::size_t end) {
            for (std::size_t row = begin; row < end; ++row) {
                if ((row & 63) == 0) check_cancelled(cancelled);
                out[row] = row_dot(weights.type, weights.row(row), input, simd);
            }
        });
    }

    void normalize(const Tensor& weights) {
        const auto sum = vector_dot(x.data(), x.data(), x.size(), simd);
        const auto scale = 1.0f / std::sqrt(sum / x.size() + config.epsilon);
        unpack_row(weights.type, weights.data, normalized);
        for (std::size_t i = 0; i < normalized.size(); ++i) normalized[i] *= x[i] * scale;
    }

    void prepare_attention(const Layer& layer) {
        const auto add_bias = [](std::span<float> activations, std::span<const float> bias) {
            for (std::size_t i = 0; i < bias.size(); ++i) activations[i] += bias[i];
        };
        const auto normalize_heads = [&](std::span<float> activations, std::span<const float> weights) {
            if (weights.empty()) return;
            for (std::size_t offset = 0; offset < activations.size(); offset += config.head_width) {
                auto head = activations.subspan(offset, config.head_width);
                const auto sum = vector_dot(head.data(), head.data(), head.size(), simd);
                const auto scale = 1.0f / std::sqrt(sum / head.size() + config.epsilon);
                for (std::size_t i = 0; i < head.size(); ++i) head[i] *= weights[i] * scale;
            }
        };
        add_bias(q, layer.q_bias);
        add_bias(k, layer.k_bias);
        add_bias(v, layer.v_bias);
        normalize_heads(q, layer.q_norm);
        normalize_heads(k, layer.k_norm);
        rotate(q, config.heads);
        rotate(k, config.kv_heads);
    }

    void rotate(std::span<float> features, std::size_t heads) const {
        // Granite GGUF uses adjacent rotary pairs. Dense Qwen uses split head halves.
        for (std::size_t head = 0; head < heads; ++head) {
            auto* channel = features.data() + head * config.head_width;
            for (std::size_t i = 0; i < rope_cos.size(); ++i) {
                const auto first = config.granite() ? 2 * i : i;
                const auto second = config.granite() ? first + 1 : i + rope_cos.size();
                const auto a = channel[first], b = channel[second];
                channel[first] = a * rope_cos[i] - b * rope_sin[i];
                channel[second] = a * rope_sin[i] + b * rope_cos[i];
            }
        }
    }

    void attention(Layer& layer, std::size_t position, const std::atomic_bool& cancelled) {
        const auto stride = config.kv_width();
        std::copy(k.begin(), k.end(), layer.keys.begin() + position * stride);
        std::copy(v.begin(), v.end(), layer.values.begin() + position * stride);
        pool.run(config.heads, [&](std::size_t begin, std::size_t end) {
            for (std::size_t head = begin; head < end; ++head) {
                check_cancelled(cancelled);
                const auto kv_offset = head / (config.heads / config.kv_heads) * config.head_width;
                const auto* query = q.data() + head * config.head_width;
                auto* logits_by_position = scores.data() + head * config.context;
                float maximum = -std::numeric_limits<float>::infinity();
                for (std::size_t t = 0; t <= position; ++t) {
                    if ((t & 255) == 0) check_cancelled(cancelled);
                    const auto* key = layer.keys.data() + t * stride + kv_offset;
                    const auto score = config.attention * vector_dot(query, key, config.head_width, simd);
                    logits_by_position[t] = score;
                    maximum = std::max(maximum, score);
                }
                auto* combined = attended.data() + head * config.head_width;
                std::fill_n(combined, config.head_width, 0.f);
                float total = 0;
                for (std::size_t t = 0; t <= position; ++t) {
                    if ((t & 255) == 0) check_cancelled(cancelled);
                    const auto probability = std::exp(logits_by_position[t] - maximum);
                    const auto* value = layer.values.data() + t * stride + kv_offset;
                    for (std::size_t channel = 0; channel < config.head_width; ++channel)
                        combined[channel] += probability * value[channel];
                    total += probability;
                }
                for (std::size_t channel = 0; channel < config.head_width; ++channel) combined[channel] /= total;
            }
        });
    }

    static constexpr std::size_t prefill_batch = 8;

    void matvec_batch(const Tensor& weights, std::span<const float> input, std::span<float> out,
                      std::size_t batch, const std::atomic_bool& cancelled) {
        check_cancelled(cancelled);
#ifdef SCP_ENABLE_CUDA
        if (cuda) {
            cuda->multiply(weights.data, weights.type, row_bytes(weights.type, weights.width), weights.width,
                           weights.rows, input.data(), out.data(), batch);
            check_cancelled(cancelled);
            return;
        }
#endif
        pool.run(weights.rows, [&](std::size_t begin, std::size_t end) {
            // Each worker reuses one dequantized row across all tokens in the batch.
            thread_local std::vector<float> unpacked;
            unpacked.resize(weights.width);
            for (std::size_t row = begin; row < end; ++row) {
                if ((row & 31) == 0) check_cancelled(cancelled);
                unpack_row(weights.type, weights.row(row), unpacked, simd);
                for (std::size_t token = 0; token < batch; ++token) {
                    out[token * weights.rows + row] = vector_dot(
                        unpacked.data(), input.data() + token * weights.width, weights.width, simd);
                }
            }
        });
    }

    void normalize_batch(const Tensor& weights, std::span<const float> residuals,
                         std::span<float> norms, std::size_t size) {
        unpack_row(weights.type, weights.data, normalized);
        for (std::size_t t = 0; t < size; ++t) {
            const auto* source = residuals.data() + t * config.width;
            const auto sum = vector_dot(source, source, config.width, simd);
            const auto scale = 1.0f / std::sqrt(sum / config.width + config.epsilon);
            for (std::size_t i = 0; i < config.width; ++i) {
                norms[t * config.width + i] = normalized[i] * (source[i] * scale);
            }
        }
    }

    void set_rope(std::size_t position) {
        for (std::size_t i = 0; i < rope_frequency.size(); ++i) {
            const auto angle = static_cast<double>(position) * rope_frequency[i];
            rope_cos[i] = static_cast<float>(std::cos(angle));
            rope_sin[i] = static_cast<float>(std::sin(angle));
        }
    }

    void output_logits(const std::atomic_bool& cancelled) {
        normalize(final_norm);
        matvec(output, normalized, logits, cancelled);
        for (auto& value : logits) value /= config.logits;
        logits_valid = true;
    }

    struct Batch {
        Batch(std::size_t tokens, const Config& conf)
            : residual(tokens * conf.width), norm(residual.size()), query(tokens * conf.q_width()),
              key(tokens * conf.kv_width()), value(key.size()), attended(query.size()),
              projection(residual.size()), gate(tokens * conf.feed_forward), up(gate.size()) {}
        std::vector<float> residual, norm, query, key, value, attended, projection, gate, up;
    };

    void forward_batch(std::span<const std::uint32_t> tokens, Batch& batch, bool want_logits,
                       const std::atomic_bool& cancelled) {
        const auto position = cached.size();
        const auto size = tokens.size();
        const auto width = config.width;
        const auto kv = config.kv_width();
        logits_valid = false;
        allocate(position + size);
        for (std::size_t t = 0; t < size; ++t) {
            require(tokens[t] < config.vocabulary, "Invalid token ID");
            auto residual = std::span(batch.residual).subspan(t * width, width);
            unpack_row(embeddings.type, embeddings.row(tokens[t]), residual);
            for (auto& element : residual) element *= config.embedding;
        }
        auto residual_add = [&] {
            for (std::size_t i = 0; i < size * width; ++i)
                batch.residual[i] += config.residual * batch.projection[i];
        };
        for (auto& layer : layers) {
            normalize_batch(layer.attention_norm, batch.residual, batch.norm, size);
            matvec_batch(layer.q, batch.norm, batch.query, size, cancelled);
            matvec_batch(layer.k, batch.norm, batch.key, size, cancelled);
            matvec_batch(layer.v, batch.norm, batch.value, size, cancelled);
            for (std::size_t t = 0; t < size; ++t) {
                std::copy_n(batch.query.data() + t * q.size(), q.size(), q.data());
                std::copy_n(batch.key.data() + t * kv, kv, k.data());
                std::copy_n(batch.value.data() + t * kv, kv, v.data());
                set_rope(position + t);
                prepare_attention(layer);
                attention(layer, position + t, cancelled);
                std::copy(attended.begin(), attended.end(), batch.attended.begin() + t * attended.size());
            }
            matvec_batch(layer.output, batch.attended, batch.projection, size, cancelled);
            residual_add();

            normalize_batch(layer.feed_norm, batch.residual, batch.norm, size);
            matvec_batch(layer.gate, batch.norm, batch.gate, size, cancelled);
            matvec_batch(layer.up, batch.norm, batch.up, size, cancelled);
            for (std::size_t i = 0; i < size * config.feed_forward; ++i)
                batch.gate[i] = batch.gate[i] / (1.0f + std::exp(-batch.gate[i])) * batch.up[i];
            matvec_batch(layer.down, batch.gate, batch.projection, size, cancelled);
            residual_add();
        }
        if (want_logits) {
            std::copy_n(batch.residual.data() + (size - 1) * width, width, x.data());
            output_logits(cancelled);
        }
        cached.insert(cached.end(), tokens.begin(), tokens.end());
    }

    void forward(std::uint32_t token, bool want_logits, const std::atomic_bool& cancelled) {
        check_cancelled(cancelled);
        require(token < config.vocabulary, "Invalid token ID");
        const auto position = cached.size();
        logits_valid = false;
        allocate(position + 1);
        unpack_row(embeddings.type, embeddings.row(token), x);
        for (auto& element : x) element *= config.embedding;
        set_rope(position);
        for (auto& layer : layers) {
            normalize(layer.attention_norm);
            matvec(layer.q, normalized, q, cancelled);
            matvec(layer.k, normalized, k, cancelled);
            matvec(layer.v, normalized, v, cancelled);
            prepare_attention(layer);
            attention(layer, position, cancelled);
            matvec(layer.output, attended, projected, cancelled);
            for (std::size_t i = 0; i < x.size(); ++i) x[i] += config.residual * projected[i];

            normalize(layer.feed_norm);
            matvec(layer.gate, normalized, gate, cancelled);
            matvec(layer.up, normalized, up, cancelled);
            for (std::size_t i = 0; i < gate.size(); ++i)
                gate[i] = gate[i] / (1.0f + std::exp(-gate[i])) * up[i];
            matvec(layer.down, gate, projected, cancelled);
            for (std::size_t i = 0; i < x.size(); ++i) x[i] += config.residual * projected[i];
        }
        if (want_logits) output_logits(cancelled);
        cached.push_back(token);
    }

    void prefill(std::span<const std::uint32_t> tokens, const std::atomic_bool& cancelled) {
        require(!tokens.empty() && tokens.size() <= config.context, "Input token count exceeds context");
        const auto common = static_cast<std::size_t>(
            std::mismatch(cached.begin(), cached.end(), tokens.begin(), tokens.end()).first - cached.begin());
        if (common == tokens.size() && common == cached.size() && logits_valid) return;

        // Cache only committed token prefixes. Recompute a final token if its logits were skipped or replaced.
        cached.resize(std::min(common, tokens.size() - 1));
        if (tokens.size() - cached.size() == 1) {
            forward(tokens.back(), true, cancelled);
            return;
        }
        Batch batch(std::min(prefill_batch, tokens.size() - cached.size()), config);
        while (cached.size() < tokens.size()) {
            const auto size = std::min(prefill_batch, tokens.size() - cached.size());
            const bool last = cached.size() + size == tokens.size();
            if (size == 1) forward(tokens.back(), true, cancelled);
            else forward_batch(tokens.subspan(cached.size(), size), batch, last, cancelled);
        }
    }

    std::uint32_t sample(DialogueGrammar* grammar = nullptr, bool finish_soon = false) const {
        auto score = -std::numeric_limits<float>::infinity();
        auto best = tokenizer.eos();
        for (std::uint32_t token = 0; token < logits.size(); ++token) {
            if ((tokenizer.normal(token) || (!grammar && token == tokenizer.eos())) && logits[token] > score) {
                if (grammar) {
                    auto candidate = *grammar;
                    if (!candidate.append(tokenizer.piece(token), finish_soon)) continue;
                }
                score = logits[token];
                best = token;
            }
        }
        require(std::isfinite(score), "No valid token could complete the response");
        if (grammar) grammar->append(tokenizer.piece(best), finish_soon);
        return best;
    }
};

Runtime::Runtime(const std::string& path, unsigned threads, bool scalar)
    : impl_(std::make_unique<Impl>(path, threads, scalar)) {}
Runtime::~Runtime() = default;

std::vector<std::uint32_t> Runtime::tokenize(std::string_view text) const { return impl_->tokenizer.encode(text); }
std::string Runtime::detokenize(std::span<const std::uint32_t> tokens) const { return impl_->tokenizer.decode(tokens); }
std::vector<std::uint32_t> Runtime::chat_tokens(std::string_view system, std::span<const Message> messages) const {
    return impl_->tokenizer.chat(system, messages);
}

std::string Runtime::generate(std::string_view system, std::span<const Message> messages, std::size_t max_tokens,
                              const std::atomic_bool& cancelled, bool structured) {
    std::unique_lock lock(impl_->mutex, std::try_to_lock);
    require(lock.owns_lock(), "Inference session is already running");
    require(max_tokens > 0 && max_tokens < impl_->config.context, "Invalid output token budget");
    require(!messages.empty() && messages.back().role == "user", "The latest message must be a user turn");
    auto prompt = chat_tokens(system, messages);
    const auto budget = impl_->config.context - max_tokens;
    while (prompt.size() > budget && messages.size() > 1) {
        messages = messages.subspan(1);
        while (messages.size() > 1 && messages.front().role != "user") messages = messages.subspan(1);
        check_cancelled(cancelled);
        prompt = chat_tokens(system, messages);
    }
    require(prompt.size() <= budget, "System prompt and latest event exceed the available context");
    impl_->prefill(prompt, cancelled);
    std::vector<std::uint32_t> generated;
    generated.reserve(max_tokens);
    DialogueGrammar grammar;
    for (std::size_t index = 0; index < max_tokens; ++index) {
        check_cancelled(cancelled);
        const auto token = impl_->sample(structured ? &grammar : nullptr, max_tokens - index <= 24);
        if (token == impl_->tokenizer.eos()) break;
        generated.push_back(token);
        if (structured && grammar.done()) break;
        if (index + 1 < max_tokens) impl_->forward(token, true, cancelled);
    }
    require(!structured || grammar.done(), "Output token budget ended before the dialogue object was complete");
    return detokenize(generated);
}

std::vector<float> Runtime::logits(std::span<const std::uint32_t> tokens, const std::atomic_bool& cancelled) {
    std::lock_guard lock(impl_->mutex);
    impl_->prefill(tokens, cancelled);
    return impl_->logits;
}

void Runtime::reset() {
    std::lock_guard lock(impl_->mutex);
    impl_->cached.clear();
    impl_->logits_valid = false;
}

unsigned Runtime::threads() const { return impl_->pool.count(); }
bool Runtime::avx2() const { return impl_->simd; }
const std::string& Runtime::backend() const { return impl_->backend; }

std::vector<Message> parse_context(std::string_view input) {
    require(input.size() <= (2U << 20), "Context JSON exceeds 2 MiB");
    const auto value = Json::parse(input);
    require(value.is_object() && value.value("version", 0) == 1, "Unsupported context schema version");
    const auto& entries = value.at("messages");
    require(entries.is_array() && entries.size() <= 64, "Expected up to 64 dialogue messages");
    std::vector<Message> messages;
    for (const auto& entry : entries) {
        auto role = entry.at("role").get<std::string>();
        auto content = entry.at("content").get<std::string>();
        require(role == "user" || role == "assistant", "Unsupported context role");
        require(content.size() <= (128U << 10), "Dialogue message exceeds 128 KiB");
        messages.push_back({std::move(role), std::move(content)});
    }
    return messages;
}

std::string validate_dialogue(std::string_view input) {
    require(input.size() <= (16U << 10), "Dialogue exceeds 16 KiB");
    const auto value = Json::parse(input);
    require(value.is_object() && value.size() == 3 && value.contains("dialogue") &&
            value.contains("mood") && value.contains("reaction"), "Expected exactly dialogue, mood and reaction");
    const auto& dialogue = value.at("dialogue").get_ref<const std::string&>();
    require(dialogue.size() <= 8192 && dialogue.find_first_not_of(" \t\r\n") != std::string::npos,
            "Dialogue must be nonempty and at most 8192 bytes");
    const auto mood = value.at("mood").get<std::string>();
    const auto reaction = value.at("reaction").get<std::string>();
    require(std::find(dialogue_moods.begin(), dialogue_moods.end(), mood) != dialogue_moods.end(), "Unknown response mood");
    require(std::find(dialogue_reactions.begin(), dialogue_reactions.end(), reaction) != dialogue_reactions.end(), "Unknown response reaction");
    return value.dump();
}
} // namespace scp
