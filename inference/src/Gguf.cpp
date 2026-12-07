#include "Core.hpp"

#include <algorithm>
#include <bit>
#include <cstring>
#include <limits>
#include <system_error>

#ifdef _WIN32
#define NOMINMAX
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <filesystem>
#else
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

namespace scp {

void require(bool condition, std::string_view explanation) {
    if (!condition) throw std::invalid_argument(std::string(explanation));
}

struct Gguf::Mapping {
    explicit Mapping(const std::string& path) {
        require(!path.empty() && path.find('\0') == std::string::npos, "Invalid model path");
#ifdef _WIN32
        const auto native_path = std::filesystem::u8path(path);
        HANDLE file = CreateFileW(native_path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_DELETE,
                                  nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
        if (file == INVALID_HANDLE_VALUE)
            throw std::system_error(GetLastError(), std::system_category(), "Open model");
        LARGE_INTEGER length{};
        if (GetFileType(file) != FILE_TYPE_DISK || !GetFileSizeEx(file, &length) || length.QuadPart < 24 ||
            static_cast<std::uint64_t>(length.QuadPart) > std::numeric_limits<std::size_t>::max()) {
            CloseHandle(file);
            throw std::invalid_argument("Invalid GGUF file size or type");
        }
        size = static_cast<std::size_t>(length.QuadPart);
        HANDLE mapping = CreateFileMappingW(file, nullptr, PAGE_READONLY, 0, 0, nullptr);
        const auto mapping_error = GetLastError();
        CloseHandle(file);
        if (!mapping) throw std::system_error(mapping_error, std::system_category(), "Create model mapping");
        data = static_cast<const std::byte*>(MapViewOfFile(mapping, FILE_MAP_READ, 0, 0, 0));
        const auto view_error = GetLastError();
        CloseHandle(mapping);
        if (!data) throw std::system_error(view_error, std::system_category(), "Map model");
#else
        const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd == -1) throw std::system_error(errno, std::generic_category(), "Open model");
        struct stat status{};
        if (fstat(fd, &status) == -1) {
            const auto error = errno;
            close(fd);
            throw std::system_error(error, std::generic_category(), "Read model size");
        }
        if (!S_ISREG(status.st_mode) || status.st_size < 24 ||
            static_cast<std::uintmax_t>(status.st_size) > std::numeric_limits<std::size_t>::max()) {
            close(fd);
            throw std::invalid_argument("Invalid GGUF file size or type");
        }
        size = static_cast<std::size_t>(status.st_size);
        auto* mapped = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
        const auto error = errno;
        close(fd);
        if (mapped == MAP_FAILED) throw std::system_error(error, std::generic_category(), "Map model");
        data = static_cast<const std::byte*>(mapped);
#endif
    }
    ~Mapping() {
#ifdef _WIN32
        UnmapViewOfFile(data);
#else
        munmap(const_cast<std::byte*>(data), size);
#endif
    }

    const std::byte* data{};
    std::size_t size{};
};

namespace {
class Header {
public:
    Header(const std::byte* data, std::size_t size) : data_(data), limit_(std::min(size, std::size_t{128} << 20)) {}

    template<typename T> T read() {
        static_assert(std::endian::native == std::endian::little);
        bounds(sizeof(T));
        T value;
        std::memcpy(&value, data_ + offset, sizeof(T));
        offset += sizeof(T);
        return value;
    }

    std::string string() {
        const auto size = read<std::uint64_t>();
        require(size <= (1U << 20), "GGUF string exceeds metadata limit");
        bounds(size);
        std::string value(reinterpret_cast<const char*>(data_ + offset), size);
        offset += size;
        return value;
    }

    Json value(std::uint32_t type, bool allow_array = true) {
        switch (type) {
            case 0: return read<std::uint8_t>();
            case 1: return read<std::int8_t>();
            case 2: return read<std::uint16_t>();
            case 3: return read<std::int16_t>();
            case 4: return read<std::uint32_t>();
            case 5: return read<std::int32_t>();
            case 6: return read<float>();
            case 7: {
                const auto v = read<std::uint8_t>();
                require(v <= 1, "Invalid GGUF boolean");
                return v == 1;
            }
            case 8: return string();
            case 9: {
                require(allow_array, "Nested GGUF arrays are unsupported");
                const auto element = read<std::uint32_t>();
                const auto size = read<std::uint64_t>();
                require(size <= 1U << 20, "GGUF array exceeds metadata limit");
                auto result = Json::array();
                for (std::uint64_t index = 0; index < size; ++index) result.push_back(value(element, false));
                return result;
            }
            case 10: return read<std::uint64_t>();
            case 11: return read<std::int64_t>();
            case 12: return read<double>();
            default: throw std::invalid_argument("Unsupported GGUF metadata type");
        }
    }

    std::size_t offset = 0;
private:
    const std::byte* data_;
    std::size_t limit_;
    void bounds(std::size_t size) const {
        require(size <= limit_ - offset, "Truncated or oversized GGUF header");
    }
};
} // namespace

Gguf::Gguf(const std::string& path) : metadata(Json::object()), mapping_(std::make_unique<Mapping>(path)) {
    Header input(mapping_->data, mapping_->size);
    require(input.read<std::uint32_t>() == 0x46554747, "Not a GGUF file");
    require(input.read<std::uint32_t>() == 3, "Only little-endian GGUF v3 is supported");
    const auto tensor_count = input.read<std::uint64_t>();
    const auto metadata_count = input.read<std::uint64_t>();
    require(tensor_count > 0 && tensor_count <= 4096 && metadata_count <= 4096, "Invalid GGUF header counts");
    for (std::uint64_t i = 0; i < metadata_count; ++i) {
        auto name = input.string();
        require(!metadata.contains(name), "Duplicate GGUF metadata key");
        metadata[std::move(name)] = input.value(input.read<std::uint32_t>());
    }
    const auto architecture = metadata.value("general.architecture", "");
    require(architecture == "granite" || architecture == "qwen2" || architecture == "qwen3",
            "Unsupported GGUF architecture: " + architecture + ". Expected dense Granite, Qwen2, or Qwen3");
    const auto alignment = metadata.value("general.alignment", std::size_t{32});
    require(alignment >= 8 && alignment <= 4096 && (alignment & (alignment - 1)) == 0, "Invalid GGUF alignment");
    struct Entry {
        std::string name;
        std::size_t width, rows, offset, bytes;
        Weight type;
    };
    std::vector<Entry> entries;
    entries.reserve(tensor_count);
    for (std::uint64_t index = 0; index < tensor_count; ++index) {
        auto name = input.string();
        const auto dims = input.read<std::uint32_t>();
        require(dims == 1 || dims == 2, "Dense model tensors must be vectors or matrices");
        const auto width = input.read<std::uint64_t>();
        const auto rows = dims == 2 ? input.read<std::uint64_t>() : 1;
        require(width >= 1 && width <= (1U << 20) && rows >= 1 && rows <= (1U << 20), "Invalid GGUF tensor dimension");
        const auto type = static_cast<Weight>(input.read<std::uint32_t>());
        const auto offset = input.read<std::uint64_t>();
        const auto stride = row_bytes(type, width);
        require(rows <= mapping_->size / stride && offset % alignment == 0 && offset <= mapping_->size,
                "Invalid GGUF tensor layout");
        entries.push_back({std::move(name), width, rows, offset, stride * rows, type});
    }
    const auto start = (input.offset + alignment - 1) & ~(alignment - 1);
    require(start <= mapping_->size, "Truncated GGUF tensor data");
    const auto available = mapping_->size - start;
    std::sort(entries.begin(), entries.end(), [](const Entry& a, const Entry& b) { return a.offset < b.offset; });
    std::size_t previous_end = 0;
    for (const auto& entry : entries) {
        require(entry.offset >= previous_end && entry.offset <= available && entry.bytes <= available - entry.offset,
                "Overlapping or truncated GGUF tensors");
        require(tensors.emplace(entry.name, Tensor{entry.width, entry.rows, entry.type,
                mapping_->data + start + entry.offset}).second, "Duplicate tensor name");
        previous_end = entry.offset + entry.bytes;
    }
}

Gguf::~Gguf() = default;

} // namespace scp
