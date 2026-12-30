cmake_minimum_required(VERSION 3.29)
# Portable host hooks only. The game implementation is compiled on the device.
set(ln_install
    src/install/gta4_installer.cpp
    src/install/gta4_source_inspector.cpp
)
add_library(liberty_install SHARED ${ln_install} src/android/android_install_jni.cpp)
target_include_directories(liberty_install PRIVATE src "${SDK}/thirdparty/crypto")
target_link_libraries(liberty_install PRIVATE rex::runtime xxHash::xxhash z log)
add_library(ln_bridge OBJECT
    src/main.cpp
    src/gta4_app.cpp
    src/gta4_frontend_hooks.cpp
    src/gta4_font_selection_trace.cpp
    src/gta4_presentation_options.cpp
    src/gta4_presentation_hooks.cpp
    src/gta4_aspect_hooks.cpp
    src/gta4_quicksave_hooks.cpp
    src/gta4_input_hooks.cpp
    src/gta4_sony_feedback.cpp
    src/gta4_sony_event_hooks.cpp
    src/gta4_loading_parallax_fix.cpp
    src/gta4_motion_bridge.cpp
    src/gta4_motion_hooks.cpp
    src/gta4_motion_vehicle_hooks.cpp
    src/gta4_audio_lifetime_trace.cpp
    src/gta4_audio_ramped_mix.cpp
    src/gta4_lzx_hooks.cpp
    src/gta4_multiplayer_64_hooks.cpp
    src/gta4_online_hooks.cpp
    src/gta4_native_hooks.cpp
    src/gta4_population_hooks.cpp
    src/gta4_hack_registry.cpp
    src/gta4_streaming_diagnostics.cpp
    src/gta4_streaming_hooks.cpp
    src/gta4_touch_coordinator.cpp
    src/gta4_transition_hooks.cpp
    src/install/gta4_install_dialog.cpp
    src/install/gta4_installer.cpp
    src/install/gta4_source_inspector.cpp
    src/legal_screen_trace.cpp
    src/input/text_chat_dialog.cpp
    src/input/context_touch_controls.cpp
    src/input/context_touch_context.cpp
    src/input/context_touch_camera_hooks.cpp
    src/input/context_touch_settings.cpp
    src/input/context_touch_draw.cpp
    src/input/context_touch_layout.cpp
    src/input/context_touch_activity.cpp
    src/input/context_touch_activity_context.cpp
    src/input/context_touch_activity_layout.cpp
    src/input/context_touch_overlay.cpp
    src/input/gamepad_touch_overlay.cpp
    src/gta4_touch_guest_hooks.cpp
    src/network/gta4_voice_audio.cpp
    src/android/android_platform_stubs.cpp
    src/android/android_frame_wait_hook.cpp
    src/android/android_stale_object_guard.cpp
    src/android/android_thread_pinning.cpp
    src/android/android_power.cpp
    "${SDK}/src/ui/windowed_app_main_sdl.cpp"
    "${SDK}/src/ui/rex_app.cpp"
)
target_include_directories(ln_bridge PRIVATE src abi "${SDK}/thirdparty/crypto" "${SDK}/thirdparty/imgui" "${SDK}/thirdparty/inja/third_party/include")
set_property(SOURCE src/gta4_native_hooks.cpp APPEND PROPERTY INCLUDE_DIRECTORIES "${SDK}/src")
set_source_files_properties(src/gta4_sony_feedback.cpp src/gta4_sony_event_hooks.cpp
    PROPERTIES COMPILE_DEFINITIONS GTA4_SONY_PRIMARY_PLAYER_ALIAS)
target_compile_definitions(ln_bridge PRIVATE
    GTA4_TOUCH_PRIMARY_PLAYER_ALIAS=1
    REX_FUSED_VMADDFP=1 REXGLUE_BUILD_CONFIG="Release"
    GTA4_RECOMP_ASSET_XEX="default.xex")
target_link_libraries(ln_bridge PRIVATE rex::runtime xxHash::xxhash SDL3::SDL3 utf8cpp z android log)
target_compile_options(ln_bridge PRIVATE -O3 -fno-char8_t -g0)
file(GENERATE OUTPUT "${CMAKE_BINARY_DIR}/bridge-objects.txt" CONTENT "$<JOIN:$<TARGET_OBJECTS:ln_bridge>,\n>\n")
