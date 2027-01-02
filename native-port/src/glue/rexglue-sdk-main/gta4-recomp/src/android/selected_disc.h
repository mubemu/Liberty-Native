#pragma once
#if defined(__ANDROID__)
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <memory>
#include <rex/filesystem/devices/disc_image_device.h>

namespace gta4::install {
// Java keeps the user-granted descriptor alive for the duration of the JNI call.
// A mapping owns only its view. Never derive a path from a document id.
class SelectedImage final : public rex::memory::MappedMemory {
 public:
  SelectedImage(void* data, size_t size) : MappedMemory(data, size) {}
  ~SelectedImage() override { munmap(data_, size_); }
  static std::unique_ptr<SelectedImage> Map(int fd) {
    struct stat st{};
    int flags = fcntl(fd, F_GETFL);
    if (flags < 0 || (flags & O_ACCMODE) != O_RDONLY || fstat(fd, &st) != 0 ||
        !S_ISREG(st.st_mode) || st.st_size <= 0 || st.st_size > (9LL << 30)) return {};
    size_t bytes = static_cast<size_t>(st.st_size);
    if (static_cast<off_t>(bytes) != st.st_size) return {};
    void* mapped = mmap(nullptr, bytes, PROT_READ, MAP_PRIVATE, fd, 0);
    if (mapped == MAP_FAILED) return {};
    return std::make_unique<SelectedImage>(mapped, bytes);
  }
};
inline std::unique_ptr<rex::filesystem::DiscImageDevice> OpenSelectedImage(
    int fd, std::string_view mount = "selected:") {
  auto mapping = SelectedImage::Map(fd);
  if (!mapping) return {};
  auto image = std::make_unique<rex::filesystem::DiscImageDevice>(mount, "selected.iso");
  if (!image->InitializeMapped(std::move(mapping))) return {};
  return image;
}
}  // namespace gta4::install
#endif
