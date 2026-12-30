# The Vulkan driver proxy

Taken from andrewnakas/skate3-android (MIT), which carries it byte-identical
from AlanConstantino/skate3-pocket at `c9868d4`. Changes here: the JNI entry
points are renamed for `com.libertyrecomp.DriverBridge`, the log tag and probe
application names say Liberty, and the CMake project is renamed.

`vendor/libadrenotools` is <https://github.com/bylaws/libadrenotools> (BSD-2)
at `8fae8ce254dfc1344527e05301e43f37dea2df80`, with `lib/linkernsbypass`
(<https://github.com/bylaws/liblinkernsbypass>) at
`aa3975893d83ef1bc84c321ec60c65fbf1287887`.

## How it takes over

librexruntime.so opens Vulkan by bare name (`rex::platform::lib_names::
kVulkanLoader`, used from `src/ui/vulkan/vulkan_instance.cpp`). The APK ships
this proxy as `libvulkan.so` in nativeLibraryDir; `DriverBridge` loads it with
`System.load` before SDL loads libmain.so, so the runtime's later
`dlopen("libvulkan.so")` returns the proxy. `nativeInit` verifies that with
`RTLD_NOLOAD`.

The default path forwards to Android's own /system/lib64/libvulkan.so.
An explicit custom selection uses libadrenotools with an app-private copy
after validating the package and checking the device. The proxy compares
the active and stock driver identities to catch silent fallback. The launch
probe also reports memory, swapchain, timing and shader capabilities. Older
prebuilt proxies may omit those additional fields. See
[the driver guide](../../../../MUBEMU_TURNIP_360.md) for import and validation limits.

The app sets `android:extractNativeLibs="true"`. The
adrenotools hook libraries `libmain_hook.so` and `libhook_impl.so` have to be
real files in nativeLibraryDir.
