// SPDX-License-Identifier: GPL-3.0-or-later
// Startup provenance only; no loader behavior or rendering policy depends on it.
#pragma once

#include <climits>
#include <cstdio>
#include <cstring>
#include <string_view>
#include <sys/stat.h>
#include <sys/sysmacros.h>

namespace thor_driver_identity {
inline bool SameExecutableMapping(const char* line, std::string_view canonical_path,
                                const struct stat& file) {
  unsigned long long start = 0, end = 0, offset = 0, inode = 0;
  unsigned int dev_major = 0, dev_minor = 0;
  char perms[5]{};
  int path_begin = 0;
  if (std::sscanf(line, "%llx-%llx %4s %llx %x:%x %llu %n", &start, &end,
                  perms, &offset, &dev_major, &dev_minor, &inode, &path_begin) != 7 ||
      path_begin == 0 || start >= end || perms[2] != 'x' || inode == 0 ||
      inode != static_cast<unsigned long long>(file.st_ino) ||
      dev_major != major(file.st_dev) || dev_minor != minor(file.st_dev)) return false;
  std::string_view path(line + path_begin);
  if (!path.empty() && path.back() == '\n') path.remove_suffix(1);
  return path == canonical_path;
}

inline bool RecordedMapping(const char* canonical_path, struct stat& exact_file) {
  if (!canonical_path || canonical_path[0] != '/' ||
      stat(canonical_path, &exact_file) != 0 || !S_ISREG(exact_file.st_mode)) return false;
  auto* maps = std::fopen("/proc/self/maps", "r");
  if (!maps) return false;
  char line[PATH_MAX + 256];
  bool matched = false;
  // The maps file is kernel-provided. Bound even a pathological process.
  for (unsigned i = 0; i < 16384 && std::fgets(line, sizeof(line), maps); ++i) {
    if (std::strchr(line, '\n') && SameExecutableMapping(line, canonical_path, exact_file)) {
      matched = true;
      break;
    }
  }
  std::fclose(maps);
  return matched;
}
}  // namespace thor_driver_identity
