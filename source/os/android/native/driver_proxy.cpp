// Source-built Vulkan dispatch adapter for the unchanged official game engine.
// It neither patches libmain.so nor hooks dlopen/dlsym process-wide.
#include <jni.h>
#include <android/log.h>
#include <adrenotools/driver.h>
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <limits.h>

#include "mapped_driver_identity.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <functional>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define EXPORT extern "C" __attribute__((visibility("default")))

EXPORT VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance, const char*);
EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkCreateInstance(const VkInstanceCreateInfo*, const VkAllocationCallbacks*, VkInstance*);
EXPORT VKAPI_ATTR void VKAPI_CALL vkDestroyInstance(VkInstance, const VkAllocationCallbacks*);

EXPORT VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice, const char*);

namespace {
constexpr const char* kTag = "LibertyDriver";
constexpr uint32_t kMaxPhysicalDevices = 16;
std::mutex g_init_mutex;
std::atomic<bool> g_ready{false};
std::atomic<uint32_t> g_game_instances{0};
bool g_attempted = false;
bool g_custom = false;
// Identity of physical device 0 under the stock driver, read before a custom
// one is loaded. Empty when it could not be read.
std::string g_system_identity;
void* g_loader = nullptr; // Deliberately retained until process exit.
PFN_vkGetInstanceProcAddr g_get = nullptr;
PFN_vkDestroyInstance g_destroy = nullptr;
std::string g_arguments;
std::string g_status = "{\"ok\":false,\"error\":\"Driver bridge not initialized\"}";

std::string Quote(const std::string& value) {
  std::string out = "\"";
  for (unsigned char c : value) {
    switch (c) {
      case '\\': out += "\\\\"; break;
      case '"': out += "\\\""; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default:
        if (c < 0x20) {
          constexpr char hex[] = "0123456789abcdef";
          out += "\\u00";
          out += hex[c >> 4];
          out += hex[c & 15];
        } else {
          out += static_cast<char>(c);
        }
    }
  }
  return out + "\"";
}

std::string HexUuid(const uint8_t (&uuid)[VK_UUID_SIZE]) {
  constexpr char hex[] = "0123456789abcdef";
  std::string out;
  for (const uint8_t b: uuid) {
    out += hex[b >> 4];
    out += hex[b & 15];
  }
  if (out.find_first_not_of('0') == std::string::npos) out.clear();
  return out;
}

std::string JavaString(JNIEnv* env, jstring value) {
  if (!value) return {};
  const char* bytes = env->GetStringUTFChars(value, nullptr);
  if (!bytes) return {};
  std::string result(bytes);
  env->ReleaseStringUTFChars(value, bytes);
  return result;
}

std::string CanonicalDirectory(const std::string& value) {
  char resolved[PATH_MAX];
  struct stat st{};
  if (value.empty() || value.front() != '/' || !realpath(value.c_str(), resolved) ||
      stat(resolved, &st) != 0 || !S_ISDIR(st.st_mode)) return {};
  return std::string(resolved) + "/";
}

bool RegularFile(const std::string& path) {
  struct stat st{};
  return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

std::string LoaderPath() {
  Dl_info info{};
  if (g_get && dladdr(reinterpret_cast<void*>(g_get), &info) && info.dli_fname)
    return info.dli_fname;
  return {};
}

std::string Failure(const std::string& why) {
  __android_log_print(ANDROID_LOG_ERROR, kTag, "%s", why.c_str());
  return "{\"ok\":false,\"mode\":" + Quote(g_custom ? "imported" : "system") +
         ",\"error\":" + Quote(why) + ",\"loader_path\":" + Quote(LoaderPath()) + "}";
}

template<typename Fn>
Fn Get(VkInstance instance, const char* name) {
  return reinterpret_cast<Fn>(g_get(instance, name));
}

// What makes one driver distinguishable from another.
//
// Not the GPU name alone - that is the same physical chip either way - and not
// apiVersion, which two builds of the same driver family often share.
// driverVersion, driverName and driverInfo are what actually move between a
// stock driver and one taken from somewhere else.
std::string DeviceIdentity(const VkPhysicalDeviceProperties& basic,
                           const VkPhysicalDeviceDriverProperties& driver) {
  return std::to_string(driver.driverID) + "|" + std::to_string(basic.driverVersion) + "|" +
         std::string(driver.driverName) + "|" + std::string(driver.driverInfo) + "|" +
         std::string(basic.deviceName);
}

// Reads the stock driver's identity, using its own handle and nothing global.
//
// This is what makes supporting a non-Turnip driver possible at all.
// libadrenotools is documented to return a valid pointer and then quietly fall
// back to the original driver when its hook does not take. Compare the driver
// identities before and after applying the hook.
// The apiVersion to ask an instance for. The platform loader of Android 10 to
// 12 reports Vulkan 1.1 even when the driver behind it (Turnip on an Adreno
// 6xx) offers 1.3; a 1.1 loader accepts a higher apiVersion, and the device
// decides which features exist. Match VulkanDevice::kHighestUsedApiMinorVersion
// so a Vulkan 1.3 driver can report core dynamic rendering. Still check devices
// against the game's 1.2 minimum and accept the KHR extension there.
uint32_t ProbeApiVersion(uint32_t loader_api) {
  return loader_api >= VK_API_VERSION_1_1 ? VK_API_VERSION_1_3 : VK_API_VERSION_1_0;
}

bool ProbeSystemIdentity(std::string& identity) {
  void* handle = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
  if (!handle) return false;
  const auto get = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
      dlsym(handle, "vkGetInstanceProcAddr"));
  if (!get) { dlclose(handle); return false; }
  const auto create = reinterpret_cast<PFN_vkCreateInstance>(get(VK_NULL_HANDLE, "vkCreateInstance"));
  const auto enumerate_version = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
      get(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
  if (!create) { dlclose(handle); return false; }
  uint32_t api = VK_API_VERSION_1_0;
  if (enumerate_version && enumerate_version(&api) != VK_SUCCESS) api = VK_API_VERSION_1_0;
  api = ProbeApiVersion(api);

  VkApplicationInfo app{};
  app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
  app.pApplicationName = "Liberty System Driver Probe";
  app.apiVersion = api;
  VkInstanceCreateInfo info{};
  info.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
  info.pApplicationInfo = &app;
  VkInstance instance = VK_NULL_HANDLE;
  if (create(&info, nullptr, &instance) != VK_SUCCESS || instance == VK_NULL_HANDLE) {
    dlclose(handle);
    return false;
  }

  bool found = false;
  const auto enumerate = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(
      get(instance, "vkEnumeratePhysicalDevices"));
  const auto properties = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(
      get(instance, "vkGetPhysicalDeviceProperties"));
  const auto properties2 = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(
      get(instance, "vkGetPhysicalDeviceProperties2"));
  uint32_t count = 0;
  if (enumerate && properties && enumerate(instance, &count, nullptr) == VK_SUCCESS &&
      count > 0 && count <= kMaxPhysicalDevices) {
    std::vector<VkPhysicalDevice> devices(count);
    if (enumerate(instance, &count, devices.data()) == VK_SUCCESS && count > 0) {
      VkPhysicalDeviceProperties basic{};
      properties(devices[0], &basic);
      VkPhysicalDeviceDriverProperties driver{};
      driver.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
      if (api >= VK_API_VERSION_1_1 && basic.apiVersion >= VK_API_VERSION_1_2 && properties2) {
        VkPhysicalDeviceProperties2 extended{};
        extended.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        extended.pNext = &driver;
        properties2(devices[0], &extended);
      }
      // A KGSL device node alone is insufficient evidence for a custom loader.
      if (count == 1 && basic.vendorID == 0x5143u) {
        identity = DeviceIdentity(basic, driver);
        found = true;
      }
    }
  }
  const auto destroy = reinterpret_cast<PFN_vkDestroyInstance>(get(instance, "vkDestroyInstance"));
  if (destroy) destroy(instance, nullptr);
  dlclose(handle);
  return found;
}

// Report support once at startup. Missing queries mean unknown. Device creation
// remains responsible for checking the features it actually enables.
std::string DeviceCapabilities(VkInstance instance, VkPhysicalDevice device, uint32_t api) {
  std::string fields;
  auto flag = [&](const char* key, bool value) {
    fields += "," + Quote(key) + (value ? ":true" : ":false");
  };
  const auto memory = Get<PFN_vkGetPhysicalDeviceMemoryProperties>(instance, "vkGetPhysicalDeviceMemoryProperties");
  if (memory) {
    VkPhysicalDeviceMemoryProperties info{};
    memory(device, &info);
    uint64_t local = 0;
    for (uint32_t i = 0; i < std::min<uint32_t>(info.memoryHeapCount, VK_MAX_MEMORY_HEAPS); ++i) {
      if (info.memoryHeaps[i].flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT)
        local += info.memoryHeaps[i].size;
    }
    fields += ",\"device_local_heap_bytes\":" + std::to_string(local);
    fields += ",\"memory_type_count\":" + std::to_string(info.memoryTypeCount);
  }
  const auto extensions = Get<PFN_vkEnumerateDeviceExtensionProperties>(
      instance, "vkEnumerateDeviceExtensionProperties");
  uint32_t count = 0;
  bool dynamic_extension = false, extensions_complete = false;
  if (extensions && extensions(device, nullptr, &count, nullptr) == VK_SUCCESS && count <= 4096) {
    std::vector<VkExtensionProperties> list(count);
    if (!count || (extensions(device, nullptr, &count, list.data()) == VK_SUCCESS && count <= list.size())) {
      const auto has = [&](const char* name) {
        for (uint32_t i = 0; i < count; ++i)
          if (std::strcmp(list[i].extensionName, name) == 0) return true;
        return false;
      };
      extensions_complete = true;
      flag("swapchain", has(VK_KHR_SWAPCHAIN_EXTENSION_NAME));
      dynamic_extension = has(VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
      flag("google_display_timing", has(VK_GOOGLE_DISPLAY_TIMING_EXTENSION_NAME));
      flag("memory_budget", has(VK_EXT_MEMORY_BUDGET_EXTENSION_NAME));
    }
  }
  if (api >= VK_API_VERSION_1_2) {
    const auto features = Get<PFN_vkGetPhysicalDeviceFeatures2>(instance, "vkGetPhysicalDeviceFeatures2");
    if (features) {
      VkPhysicalDeviceVulkan12Features v12{};
      v12.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
      VkPhysicalDeviceFeatures2 features2{};
      features2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
      VkPhysicalDeviceDynamicRenderingFeatures dynamic{};
      dynamic.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES;
      const bool query_dynamic = dynamic_extension || api >= VK_API_VERSION_1_3;
      if (query_dynamic) v12.pNext = &dynamic;
      features2.pNext = &v12;
      features(device, &features2);
      flag("depth_clamp", features2.features.depthClamp);
      flag("sample_rate_shading", features2.features.sampleRateShading);
      flag("independent_blend", features2.features.independentBlend);
      flag("shader_int64", features2.features.shaderInt64);
      flag("shader_int16", features2.features.shaderInt16);
      flag("shader_float16", v12.shaderFloat16);
      flag("storage_image_extended_formats", features2.features.shaderStorageImageExtendedFormats);
      flag("descriptor_indexing", v12.descriptorIndexing);
      flag("timeline_semaphore", v12.timelineSemaphore);
      flag("buffer_device_address", v12.bufferDeviceAddress);
      flag("runtime_descriptor_array", v12.runtimeDescriptorArray);
      flag("partially_bound", v12.descriptorBindingPartiallyBound);
      if (query_dynamic || extensions_complete)
        flag("dynamic_rendering", query_dynamic && dynamic.dynamicRendering);
    }
  }
  return fields;
}

// Uses only functions from the selected loader, never this proxy's exports.
// A custom selection requires Vulkan 1.2 driver identity support. RP6/T30
// supports this; failing explicitly is safer than guessing from a GPU name.
bool VerifyInstance(VkInstance instance, uint32_t requested_api,
                    std::string& devices_json, std::string& error, bool startup = false) {
  const auto enumerate = Get<PFN_vkEnumeratePhysicalDevices>(instance, "vkEnumeratePhysicalDevices");
  const auto properties = Get<PFN_vkGetPhysicalDeviceProperties>(instance, "vkGetPhysicalDeviceProperties");
  const auto properties2 = Get<PFN_vkGetPhysicalDeviceProperties2>(instance, "vkGetPhysicalDeviceProperties2");
  if (!enumerate || !properties) {
    error = "Selected loader is missing physical-device query functions";
    return false;
  }
  if (g_custom && (requested_api < VK_API_VERSION_1_1 || !properties2)) {
    error = "Custom driver validation requires a Vulkan 1.1 instance and the properties2 query";
    return false;
  }
  uint32_t count = 0;
  VkResult result = enumerate(instance, &count, nullptr);
  if (result != VK_SUCCESS || count == 0 || count > kMaxPhysicalDevices) {
    error = "Physical-device enumeration failed or returned an unsupported count (result=" +
            std::to_string(result) + ", count=" + std::to_string(count) + ")";
    return false;
  }
  std::vector<VkPhysicalDevice> devices(count);
  result = enumerate(instance, &count, devices.data());
  if (result != VK_SUCCESS || count == 0 || count > devices.size()) {
    error = "Physical-device list changed or could not be read";
    return false;
  }
  devices_json = "[";
  for (uint32_t i = 0; i < count; ++i) {
    VkPhysicalDeviceProperties basic{};
    properties(devices[i], &basic);
    VkPhysicalDeviceDriverProperties driver{};
    driver.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
    VkPhysicalDeviceIDProperties ids{};
    ids.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ID_PROPERTIES;
    if (requested_api >= VK_API_VERSION_1_1 && basic.apiVersion >= VK_API_VERSION_1_2 && properties2) {
      VkPhysicalDeviceProperties2 extended{};
      extended.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
      extended.pNext = &driver;
      driver.pNext = &ids;
      properties2(devices[i], &extended);
    }
    // Compare complete identities to catch a silent return to the system driver.
    if (g_custom) {
      const std::string identity = DeviceIdentity(basic, driver);
      if (g_system_identity.empty()) {
        error = "A custom driver was selected, but this device's own driver could not be read "
                "first, so there is no way to tell whether the custom one actually loaded";
        return false;
      }
      if (identity == g_system_identity) {
        error = "The custom driver did not take effect - the loaded driver is identical to this "
                "device's own (" + std::string(basic.deviceName) + ", driverVersion " +
                std::to_string(basic.driverVersion) + ")";
        return false;
      }
    }
    if (i) devices_json += ",";
    devices_json += "{\"name\":" + Quote(basic.deviceName) +
                    ",\"api_version\":" + std::to_string(basic.apiVersion) +
                    ",\"driver_version\":" + std::to_string(basic.driverVersion) +
                    ",\"vendor_id\":" + std::to_string(basic.vendorID) +
                    ",\"device_id\":" + std::to_string(basic.deviceID) +
                    ",\"driver_id\":" + std::to_string(driver.driverID) +
                    ",\"driver_name\":" + Quote(driver.driverName) +
                    ",\"driver_info\":" + Quote(driver.driverInfo) +
                    ",\"driver_uuid\":" + Quote(HexUuid(ids.driverUUID)) +
                    ",\"pipeline_cache_uuid\":" + Quote(HexUuid(basic.pipelineCacheUUID)) +
                    (startup ? DeviceCapabilities(instance, devices[i], std::min(basic.apiVersion, requested_api)) : "") + "}";
  }
  devices_json += "]";
  return true;
}

bool Probe(std::string& devices, std::string& error) {
  const auto create = Get<PFN_vkCreateInstance>(VK_NULL_HANDLE, "vkCreateInstance");
  const auto version = Get<PFN_vkEnumerateInstanceVersion>(VK_NULL_HANDLE, "vkEnumerateInstanceVersion");
  uint32_t api = VK_API_VERSION_1_0;
  if (!create || (version && version(&api) != VK_SUCCESS)) {
    error = "Selected Vulkan loader could not provide instance creation/version";
    return false;
  }
  if (g_custom && api < VK_API_VERSION_1_1) {
    error = "The Vulkan loader of this Android version is older than Vulkan 1.1";
    return false;
  }
  api = ProbeApiVersion(api);
  VkApplicationInfo app{};
  app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
  app.pApplicationName = "Liberty Driver Validation";
  app.apiVersion = api;
  VkInstanceCreateInfo info{};
  info.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
  info.pApplicationInfo = &app;
  VkInstance instance = VK_NULL_HANDLE;
  const VkResult result = create(&info, nullptr, &instance);
  if (result != VK_SUCCESS || instance == VK_NULL_HANDLE) {
    error = "Selected Vulkan driver failed the startup probe (VkResult=" + std::to_string(result) + ")";
    return false;
  }
  const bool valid = VerifyInstance(instance, api, devices, error, true);
  g_destroy(instance, nullptr);
  return valid;
}
} // namespace

// The release passes one scalar memory limit. No frame or event buffers
// cross the JNI boundary, and the caller never loads a renderer on its own.
EXPORT void JNICALL Java_com_libertyrecomp_DriverBridge_setPoolBudget(JNIEnv*, jclass, jint mib) {
  if (mib!=8 && mib!=32 && mib!=64) return;
  if (auto* handle=dlopen("librexgpu-gta4-native.so",RTLD_NOW | RTLD_NOLOAD)) {
    using SetBudget=void(*)(int);
    auto update=reinterpret_cast<SetBudget>(dlsym(handle,"liberty_pool_budget_v1"));
    if (update) update(mib);
    dlclose(handle);
  }
}

EXPORT jlong JNICALL Java_com_libertyrecomp_DriverBridge_shaderProgress(JNIEnv*, jclass) {
  uint64_t state = 0;
  if (auto* handle = dlopen("librexgpu-gta4-native.so", RTLD_NOW | RTLD_NOLOAD)) {
    auto progress = reinterpret_cast<uint64_t(*)()>(dlsym(handle, "liberty_shader_progress_v1"));
    if (progress) state = progress();
    dlclose(handle);
  }
  return static_cast<jlong>(state);
}

// The runtime is loaded by SDL after driver selection. Resolve only already
// loaded objects and keep that loader reference for the duration of each call.
namespace {
template<class Function, typename Result, typename... Args>
Result FrameCall(const char* name, Result fallback, Args... args) {
  void* h = dlopen("librexruntime.so", RTLD_NOW | RTLD_NOLOAD);
  if (!h) return fallback;
  const auto fn = reinterpret_cast<Function>(dlsym(h,name));
  const Result result = fn ? static_cast<Result>(fn(args...)) : fallback;
  dlclose(h);
  return result;
}
}

EXPORT jlong JNICALL Java_com_libertyrecomp_DriverBridge_acceptedPairs(JNIEnv*, jclass) {
  return FrameCall<uint64_t(*)()>("liberty_paired_v1",jlong(-1));
}
EXPORT jlong JNICALL Java_com_libertyrecomp_DriverBridge_originalFrames(JNIEnv*, jclass) {
  return FrameCall<uint64_t(*)()>("liberty_originals_v1",jlong(-1));
}
EXPORT jint JNICALL Java_com_libertyrecomp_DriverBridge_frameStatus(JNIEnv*, jclass) {
  return FrameCall<uint32_t(*)()>("liberty_frames_status_v1",jint(7));
}
EXPORT jint JNICALL Java_com_libertyrecomp_DriverBridge_frameRepair(JNIEnv*, jclass, jint on) {
  return FrameCall<uint32_t(*)(int)>("liberty_trail_v1",jint(0),on);
}
EXPORT jboolean JNICALL Java_com_libertyrecomp_DriverBridge_setFrames(
    JNIEnv*, jclass, jint on, jint fps, jint pacing, jint history,
    jint lead, jint flow, jint quality) {
  using Set = uint32_t(*)(uint32_t,uint32_t,uint32_t,uint32_t,uint32_t,uint32_t,uint32_t);
  return FrameCall<Set>("liberty_frames_v1",0u,on,fps,pacing,history,lead,flow,quality)==1
      ? JNI_TRUE : JNI_FALSE;
}

EXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) { return JNI_VERSION_1_6; }

EXPORT jstring JNICALL Java_com_libertyrecomp_DriverBridge_nativeInit(
    JNIEnv* env, jclass, jstring native_dir_value, jstring driver_dir_value,
    jstring filename_value, jboolean custom_value, jboolean fallback_value) {
  std::lock_guard<std::mutex> lock(g_init_mutex);
  const std::string native_dir_arg = JavaString(env, native_dir_value);
  const std::string driver_dir_arg = JavaString(env, driver_dir_value);
  const std::string filename = JavaString(env, filename_value);
  if (env->ExceptionCheck()) return nullptr;
  const bool custom = custom_value == JNI_TRUE;
  const bool fallback = fallback_value == JNI_TRUE;
  const std::string arguments = Quote(native_dir_arg) + Quote(driver_dir_arg) + Quote(filename) +
                                (custom ? "1" : "0") + (fallback ? "1" : "0");
  if (g_attempted) {
    const std::string response = arguments == g_arguments ? g_status :
        "{\"ok\":false,\"error\":\"Restart the application process before changing drivers\"}";
    return env->NewStringUTF(response.c_str());
  }
  g_attempted = true;
  g_arguments = arguments;
  g_custom = custom;
  const std::string native_dir = CanonicalDirectory(native_dir_arg);
  std::string error;
  if (native_dir.empty()) {
    error = "Native library directory is missing or not an absolute directory";
  } else {
    // Test the exact bare-name lookup that the unchanged engine will make.
    // Absolute preloading is insufficient if another libvulkan was inserted
    // earlier in this same application namespace. Do not guess in that case.
    void* selected = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL | RTLD_NOLOAD);
    const auto selected_get = selected ? reinterpret_cast<PFN_vkGetInstanceProcAddr>(
        dlsym(selected, "vkGetInstanceProcAddr")) : nullptr;
    if (selected_get != &vkGetInstanceProcAddr) {
      error = "The application Vulkan lookup does not resolve to the driver proxy; restart before loading the game";
    }
    if (selected) dlclose(selected);
  }
  const bool proxy_ok = error.empty();
  std::string candidate_driver_path;
  if (error.empty() && custom) {
    const std::string driver_dir = CanonicalDirectory(driver_dir_arg);
    char file_path[PATH_MAX];
    if (driver_dir.empty() || driver_dir.rfind("/data/", 0) != 0) {
      error = "Custom Vulkan driver must be in app-private /data storage";
    } else if (filename.empty() || filename.find('/') != std::string::npos ||
               filename == "." || filename == "..") {
      error = "Custom Vulkan driver filename is invalid";
    } else if (!realpath((driver_dir + filename).c_str(), file_path) ||
               std::string(file_path).rfind(driver_dir, 0) != 0 || !RegularFile(file_path)) {
      error = "Custom Vulkan driver file is missing or escapes its private directory";
    } else if (!RegularFile(native_dir + "libhook_impl.so") || !RegularFile(native_dir + "libmain_hook.so")) {
      error = "Custom driver support libraries are missing; native libraries must be extracted";
    } else {
      if (!ProbeSystemIdentity(g_system_identity)) {
        error = "The system driver did not identify a single Qualcomm GPU. Select System and relaunch.";
      } else {
        candidate_driver_path = file_path;
        g_loader = adrenotools_open_libvulkan(RTLD_NOW | RTLD_LOCAL, ADRENOTOOLS_DRIVER_CUSTOM,
            driver_dir.c_str(), native_dir.c_str(), driver_dir.c_str(), filename.c_str(), nullptr, nullptr);
        if (!g_loader) error = "libadrenotools could not initialize the selected custom driver";
      }
    }
  } else if (error.empty()) {
    // An absolute system path cannot resolve back to this app's proxy by SONAME.
    g_loader = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!g_loader) {
      const char* detail = dlerror();
      error = std::string("System Vulkan loader could not open: ") + (detail ? detail : "unknown error");
    }
  }
  std::string devices;
  if (error.empty()) {
    g_get = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(g_loader, "vkGetInstanceProcAddr"));
    g_destroy = reinterpret_cast<PFN_vkDestroyInstance>(dlsym(g_loader, "vkDestroyInstance"));
    if (!g_get || !g_destroy || g_get == &vkGetInstanceProcAddr || g_destroy == &vkDestroyInstance) {
      error = "Vulkan loader entrypoints are missing or resolve recursively to the proxy";
    } else if (!Probe(devices, error)) {
      // Keep the exact failure for the status below.
    }
  }
  // A custom driver that cannot run this GPU (Turnip on an Adreno 8xx or a
  // non-Adreno GPU) falls back to the device's own driver when the caller
  // allows it; whether that driver is good enough is decided by the caller.
  std::string fallback_from;
  if (!error.empty() && custom && fallback && proxy_ok) {
    __android_log_print(ANDROID_LOG_WARN, kTag, "custom driver failed (%s); trying the system driver",
                        error.c_str());
    fallback_from = error;
    error.clear();
    devices.clear();
    g_custom = false;
    g_get = nullptr;
    g_destroy = nullptr;
    g_loader = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!g_loader) {
      const char* detail = dlerror();
      error = std::string("System Vulkan loader could not open: ") + (detail ? detail : "unknown error");
    } else {
      g_get = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(g_loader, "vkGetInstanceProcAddr"));
      g_destroy = reinterpret_cast<PFN_vkDestroyInstance>(dlsym(g_loader, "vkDestroyInstance"));
      if (!g_get || !g_destroy || g_get == &vkGetInstanceProcAddr || g_destroy == &vkDestroyInstance) {
        error = "Vulkan loader entrypoints are missing or resolve recursively to the proxy";
      } else {
        Probe(devices, error);
      }
    }
    if (!error.empty()) error = fallback_from + "; the system driver failed too: " + error;
  }
  if (!error.empty()) {
    g_status = Failure(error);
  } else {
    struct stat mapped_inode{};
    const bool exact_mapping = g_custom && !candidate_driver_path.empty() &&
        thor_driver_identity::RecordedMapping(candidate_driver_path.c_str(), mapped_inode);
    const std::string mapping = exact_mapping ?
        ",\"mapped_driver_path\":" + Quote(candidate_driver_path) +
        ",\"mapped_driver_dev\":" + std::to_string(static_cast<uint64_t>(mapped_inode.st_dev)) +
        ",\"mapped_driver_inode\":" + std::to_string(static_cast<uint64_t>(mapped_inode.st_ino)) : "";
    g_status = "{\"ok\":true,\"mode\":" + Quote(g_custom ? "imported" : "system") +
        ",\"error\":\"\",\"fallback_from\":" + Quote(fallback_from) +
        ",\"loader_path\":" + Quote(LoaderPath()) +
        ",\"driver_mapping_confirmed\":" + (exact_mapping ? "true" : "false") + mapping +
        ",\"devices\":" + devices + "}";
    g_ready.store(true, std::memory_order_release);
    __android_log_print(ANDROID_LOG_INFO, kTag, "Driver initialized: %s", g_status.c_str());
  }
  return env->NewStringUTF(g_status.c_str());
}

EXPORT jstring JNICALL Java_com_libertyrecomp_DriverBridge_nativeStatus(JNIEnv* env, jclass) {
  std::lock_guard<std::mutex> lock(g_init_mutex);
  return env->NewStringUTF(g_status.c_str());
}

EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkCreateInstance(
    const VkInstanceCreateInfo* info, const VkAllocationCallbacks* allocator, VkInstance* instance) {
  if (!g_ready.load(std::memory_order_acquire)) return VK_ERROR_INITIALIZATION_FAILED;
  const auto create = Get<PFN_vkCreateInstance>(VK_NULL_HANDLE, "vkCreateInstance");
  const VkResult result = create(info, allocator, instance);
  if (result != VK_SUCCESS) return result;
  const uint32_t api = info && info->pApplicationInfo && info->pApplicationInfo->apiVersion ?
      info->pApplicationInfo->apiVersion : VK_API_VERSION_1_0;
  std::string devices, error;
  if (!VerifyInstance(*instance, api, devices, error)) {
    __android_log_print(ANDROID_LOG_ERROR, kTag, "Game Vulkan instance rejected: %s", error.c_str());
    g_destroy(*instance, allocator);
    *instance = VK_NULL_HANDLE;
    return VK_ERROR_INITIALIZATION_FAILED;
  }
  const uint32_t count = g_game_instances.fetch_add(1, std::memory_order_relaxed) + 1;
  if (count <= 8) __android_log_print(ANDROID_LOG_INFO, kTag,
      "Game Vulkan instance %u verified: mode=%s loader=%s devices=%s", count,
      g_custom ? "imported" : "system", LoaderPath().c_str(), devices.c_str());
  return VK_SUCCESS;
}

EXPORT VKAPI_ATTR void VKAPI_CALL vkDestroyInstance(VkInstance instance, const VkAllocationCallbacks* allocator) {
  if (g_ready.load(std::memory_order_acquire)) g_destroy(instance, allocator);
}

EXPORT VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance instance, const char* name) {
  if (!g_ready.load(std::memory_order_acquire) || !name) return nullptr;
  const auto real = g_get(instance, name);
  if (!real) return nullptr;
  if (std::strcmp(name, "vkGetInstanceProcAddr") == 0)
    return reinterpret_cast<PFN_vkVoidFunction>(&vkGetInstanceProcAddr);
  if (std::strcmp(name, "vkCreateInstance") == 0)
    return reinterpret_cast<PFN_vkVoidFunction>(&vkCreateInstance);
  if (std::strcmp(name, "vkDestroyInstance") == 0)
    return reinterpret_cast<PFN_vkVoidFunction>(&vkDestroyInstance);
  return real;
}

EXPORT VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice device, const char* name) {
  if (!g_ready.load(std::memory_order_acquire) || !name) return nullptr;
  auto fn=reinterpret_cast<PFN_vkGetDeviceProcAddr>(dlsym(g_loader,"vkGetDeviceProcAddr"));
  return fn && fn!=&vkGetDeviceProcAddr ? fn(device,name) : nullptr;
}

EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceVersion(uint32_t* version) {
  if (!g_ready.load(std::memory_order_acquire)) return VK_ERROR_INITIALIZATION_FAILED;
  const auto fn = Get<PFN_vkEnumerateInstanceVersion>(VK_NULL_HANDLE, "vkEnumerateInstanceVersion");
  if (fn) return fn(version);
  if (version) *version = VK_API_VERSION_1_0;
  return VK_SUCCESS;
}

EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceExtensionProperties(
    const char* layer, uint32_t* count, VkExtensionProperties* properties) {
  if (!g_ready.load(std::memory_order_acquire)) return VK_ERROR_INITIALIZATION_FAILED;
  const auto fn = Get<PFN_vkEnumerateInstanceExtensionProperties>(VK_NULL_HANDLE, "vkEnumerateInstanceExtensionProperties");
  return fn ? fn(layer, count, properties) : VK_ERROR_INITIALIZATION_FAILED;
}

EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceLayerProperties(uint32_t* count, VkLayerProperties* properties) {
  if (!g_ready.load(std::memory_order_acquire)) return VK_ERROR_INITIALIZATION_FAILED;
  const auto fn = Get<PFN_vkEnumerateInstanceLayerProperties>(VK_NULL_HANDLE, "vkEnumerateInstanceLayerProperties");
  return fn ? fn(count, properties) : VK_ERROR_INITIALIZATION_FAILED;
}
