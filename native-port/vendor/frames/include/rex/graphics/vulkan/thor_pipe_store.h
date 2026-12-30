#pragma once

// Android private Vulkan cache format. The driver's returned payload is always
// written verbatim, outside the app's versioned prefix. No serialized pointers.
#include <algorithm>
#include <array>
#include <bit>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <memory>
#include <new>
#include <string>
#include <system_error>
#include <rex/hash.h>
#if defined(__ANDROID__)
#include <fcntl.h>
#include <unistd.h>
#elif defined(THOR_PIPE_TEST) && defined(_WIN32)
#include <io.h>
#endif

namespace rex::graphics::vulkan::thor_pipe {
namespace fs = std::filesystem;

static_assert(std::endian::native == std::endian::little);
static_assert(VK_UUID_SIZE == 16);
constexpr size_t kHeader = 96;
constexpr size_t kMinBytes = 32;
constexpr size_t kMaxBytes = 32u * 1024u * 1024u;
constexpr uint32_t kFormat = 1;
constexpr uint32_t kRendererEpoch = 1;
using Header = std::array<uint8_t, kHeader>;

struct Identity {
  uint32_t title, vendor, device, driver, api, driver_id, recipe, translator, render_path;
  std::array<uint8_t, VK_UUID_SIZE> uuid;
};

struct Blob {
  std::unique_ptr<uint8_t[]> bytes;
  size_t length = 0;
  uint64_t checksum = 0;
};

template <class U>
inline U Load(const uint8_t* address) {
  U value;
  std::memcpy(&value, address, sizeof(value));
  return value;
}
template <class U>
inline void Store(uint8_t* address, U value) {
  std::memcpy(address, &value, sizeof(value));
}

inline Header Prefix(const Identity& id, size_t length, uint64_t checksum) {
  Header h{};
  std::memcpy(h.data(), "THORPIPE", 8);
  const uint32_t metadata[] = {kFormat, kHeader, id.title, id.vendor, id.device, id.driver,
                               id.api, id.driver_id, id.recipe, id.translator, id.render_path,
                               kRendererEpoch};
  static_assert(sizeof(metadata) == 48);
  std::memcpy(h.data() + 8, metadata, sizeof(metadata));
  std::memcpy(h.data() + 56, id.uuid.data(), VK_UUID_SIZE);
  Store<uint64_t>(h.data() + 72, length);
  Store<uint64_t>(h.data() + 80, checksum);
  Store<uint64_t>(h.data() + 88, XXH3_64bits(h.data(), 88));
  return h;
}

// Reject unknown header versions and header-only outputs. Vulkan v1 fields
// have fixed little-endian byte offsets regardless of compiler struct packing.
inline bool Compatible(const Identity& id, const uint8_t* p, size_t size) {
  return p && size > kMinBytes && size <= kMaxBytes &&
         Load<uint32_t>(p) == kMinBytes &&
         Load<uint32_t>(p + 4) == VK_PIPELINE_CACHE_HEADER_VERSION_ONE &&
         Load<uint32_t>(p + 8) == id.vendor && Load<uint32_t>(p + 12) == id.device &&
         std::memcmp(p + 16, id.uuid.data(), VK_UUID_SIZE) == 0;
}

inline bool Within(const fs::path& parent, const fs::path& child) {
  auto it = child.begin();
  for (const auto& part : parent) {
    if (it == child.end() || *it != part) return false;
    ++it;
  }
  return true;
}

inline fs::path SelectPath(const fs::path& supplied, const fs::path& configured,
                           const fs::path& game, const Identity& id,
                           const char* selected = std::getenv("THOR_CUSTOM_DRIVER")) {
  if (!id.title || !supplied.is_absolute() || !configured.is_absolute() ||
      !game.is_absolute() || std::all_of(id.uuid.begin(), id.uuid.end(),
                                       [](uint8_t c) { return c == 0; })) return {};
  std::error_code ec;
  const auto root = fs::canonical(supplied, ec);
  if (ec || !fs::is_directory(root, ec) || ec) return {};
  const auto expected = fs::canonical(configured, ec);
  if (ec || expected != root) return {};
  const auto content = fs::canonical(game, ec);
  if (ec || !fs::is_directory(content, ec) || ec ||
      Within(content, root) || Within(root, content)) return {};
  // The launcher places this root under noBackup/graphics/<shader schema digest>.
  char name[80];
  std::snprintf(name, sizeof(name), "thor-%08x-%08x-%08x-%u.vkc",
                id.title, id.vendor, id.device, id.render_path);
  // Keep the existing system path. A different driver can identify as the
  // same hardware. Do not evict the other driver's valid native blob.
  if (id.driver_id == 18u) {
    // The source builds share the Mesa version and device ID. Keep
    // their caches independent from each other and from TurnipZ. These
    // literal prefixes never bypass the identity and UUID check on read.
    const char* prefix = "turnip-";
    if (selected && !std::strcmp(selected, "mesa2633")) prefix = "turnip-control-";
    if (selected && !std::strcmp(selected, "mubemu360-1")) prefix = "mubemu-360-v1-";
    return root / (std::string(prefix) + name);
  }
  return root / name;
}

using File = std::unique_ptr<std::FILE, decltype(&std::fclose)>;

inline File OpenFile(const fs::path& path, bool writing) {
  std::FILE* fp = nullptr;
#if defined(__ANDROID__)
  const int mode = writing ? (O_EXCL | O_CREAT | O_WRONLY) : (O_RDONLY | O_NONBLOCK);
  const int fd = ::open(path.c_str(), mode | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (fd >= 0) {
    fp = ::fdopen(fd, writing ? "wb" : "rb");
    if (!fp) ::close(fd);
  }
#elif defined(THOR_PIPE_TEST) && defined(_WIN32)
  fp = ::_wfopen(path.c_str(), writing ? L"wbx" : L"rb");
#elif defined(THOR_PIPE_TEST)
  fp = std::fopen(path.c_str(), writing ? "wbx" : "rb");
#else
#error "Thor driver cache is Android-only"
#endif
  return File(fp, &std::fclose);
}

inline const char* ReadBlob(const fs::path& path, const Identity& id, Blob& result) {
  result = {};
  if (path.empty()) return "volatile";
  std::error_code ec;
  const auto status = fs::symlink_status(path, ec);
  if (!fs::exists(status)) return "cold";
  if (ec || !fs::is_regular_file(status)) return "not_regular";
  const uintmax_t size = fs::file_size(path, ec);
  if (ec || size <= kHeader + kMinBytes || size > kHeader + kMaxBytes) return "size";
  File file = OpenFile(path, false);
  Header header{};
  if (!file || std::fread(header.data(), 1, header.size(), file.get()) != header.size())
    return "read_header";
  const auto length = size_t(size - kHeader);
  const uint64_t checksum = Load<uint64_t>(header.data() + 80);
  if (header != Prefix(id, length, checksum)) return "identity";
  auto bytes = std::unique_ptr<uint8_t[]>(new (std::nothrow) uint8_t[length]);
  if (!bytes) return "memory";
  if (std::fread(bytes.get(), 1, length, file.get()) != length ||
      std::fgetc(file.get()) != EOF || std::ferror(file.get())) return "read_data";
  if (!Compatible(id, bytes.get(), length)) return "driver_header";
  if (XXH3_64bits(bytes.get(), length) != checksum) return "checksum";
  result = {std::move(bytes), length, checksum};
  return "valid";
}

// Read only from the slot selected by the initialized Vulkan device.
// Even adjacent revisions must pass the driver UUID and translator schema checks.
struct CacheStart { const char* state = "volatile"; };

inline CacheStart StartCache(const fs::path& supplied, const fs::path& configured,
                             const fs::path& game, const Identity& id, unsigned active_driver,
                             fs::path& destination, Blob& initial) {
  destination.clear();
  initial = {};
  if (active_driver && id.driver_id != 18u) return {};
  const char* slot = active_driver == 6 ? "mubemu360-1" :
                     active_driver == 3 ? "mesa2633" :
                     active_driver == 1 ? "turnipz050" : nullptr;
  destination = SelectPath(supplied, configured, game, id, slot);
  return {ReadBlob(destination, id, initial)};
}

inline bool Publish(const fs::path& path, const Identity& id, const uint8_t* bytes,
                    size_t length, uint64_t checksum) {
  if (path.empty() || !Compatible(id, bytes, length)) return false;
  const Header header = Prefix(id, length, checksum);
  auto pending = path;
  pending += ".part";
  std::error_code ec;
  // The Android launcher serializes title sessions. An interrupted session
  // may have left its own unpublished temporary file in this private root.
  const auto status = fs::symlink_status(pending, ec);
  if (fs::exists(status) && (!fs::is_regular_file(status) || !fs::remove(pending, ec) || ec))
    return false;
  File file = OpenFile(pending, true);
  if (!file) return false;
  bool ok = std::fwrite(header.data(), 1, header.size(), file.get()) == header.size() &&
            std::fwrite(bytes, 1, length, file.get()) == length && !std::fflush(file.get());
#if defined(__ANDROID__)
  if (ok) ok = !::fsync(::fileno(file.get()));
#elif defined(THOR_PIPE_TEST) && defined(_WIN32)
  if (ok) ok = !::_commit(::_fileno(file.get()));
#endif
  if (std::fclose(file.release())) ok = false;
  if (ok) {
    fs::rename(pending, path, ec);
    if (!ec) return true;
  }
  fs::remove(pending, ec);
  return false;
}
}  // namespace rex::graphics::vulkan::thor_pipe
