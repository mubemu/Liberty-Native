# rexgpu-xenos: Xenos GPU emulation plugin (ported from Xenia)
# Namespace: rex::graphics
#
# Runtime-loaded via rex::system::LoadGpuPlugin; consumers never link this
# target. The Xenos format layer is compiled into rexcore.

set(REXGPU_XENOS_SOURCES
    # Core GPU types
    flags.cpp
    register_file.cpp
    registers.cpp
    pipeline/shader/shader.cpp
    format/ucode.cpp
    sampler_info.cpp

    # GPU system
    graphics_system.cpp
    command_processor.cpp
    trace_writer.cpp
    util/draw_extent_estimator.cpp
    util/draw.cpp
    packet_disassembler.cpp
    primitive_processor.cpp
    pipeline/render_target/cache.cpp
    shared_memory.cpp
    pipeline/texture/cache.cpp
    pipeline/shader/interpreter.cpp
    pipeline/shader/translator.cpp
    pipeline/shader/translator_disasm.cpp
)

# SPIR-V shader translation
set(REXGPU_XENOS_SPIRV_SOURCES
    pipeline/shader/spirv_builder.cpp
    pipeline/shader/spirv.cpp
    pipeline/shader/spirv_translator.cpp
    pipeline/shader/spirv_translator_alu.cpp
    pipeline/shader/spirv_translator_fetch.cpp
    pipeline/shader/spirv_translator_memexport.cpp
    pipeline/shader/spirv_translator_rb.cpp
)

# Vulkan backend
set(REXGPU_XENOS_VULKAN_SOURCES
    vulkan/graphics_system.cpp
    vulkan/deferred_command_buffer.cpp
    vulkan/command_processor.cpp
    vulkan/pipeline_cache.cpp
    vulkan/primitive_processor.cpp
    vulkan/render_target_cache.cpp
    vulkan/shader.cpp
    vulkan/shared_memory.cpp
    vulkan/texture_cache.cpp
)

# D3D12 backend
if(REXGLUE_USE_D3D12)
    # DXBC third-party dependency
    set(REXGPU_XENOS_DXBC_THIRDPARTY_SOURCES
        ${REXGLUE_ROOT}/thirdparty/dxbc/DXBCChecksum.cpp
    )

    # DXBC shader translation (required for D3D12)
    set(REXGPU_XENOS_DXBC_SOURCES
        pipeline/shader/dxbc.cpp
        pipeline/shader/dxbc_translator.cpp
        pipeline/shader/dxbc_translator_alu.cpp
        pipeline/shader/dxbc_translator_fetch.cpp
        pipeline/shader/dxbc_translator_memexport.cpp
        pipeline/shader/dxbc_translator_om.cpp
    )

    # D3D12 GPU backend
    set(REXGPU_XENOS_D3D12_SOURCES
        d3d12/graphics_system.cpp
        d3d12/command_processor.cpp
        d3d12/primitive_processor.cpp
        d3d12/render_target_cache.cpp
        d3d12/shader.cpp
        d3d12/shared_memory.cpp
        d3d12/texture_cache.cpp
        d3d12/deferred_command_list.cpp
        d3d12/pipeline_cache.cpp
    )
endif()

if(REXGLUE_USE_VULKAN)
    list(APPEND REXGPU_XENOS_SOURCES ${REXGPU_XENOS_SPIRV_SOURCES} ${REXGPU_XENOS_VULKAN_SOURCES})
endif()

if(REXGLUE_USE_D3D12)
    list(APPEND REXGPU_XENOS_SOURCES
        ${REXGPU_XENOS_DXBC_THIRDPARTY_SOURCES}
        ${REXGPU_XENOS_DXBC_SOURCES}
        ${REXGPU_XENOS_D3D12_SOURCES})
endif()

function(rexgpu_configure_plugin target export_name)
    set_target_properties(${target} PROPERTIES
        EXPORT_NAME ${export_name}
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON
    )

    target_include_directories(${target} PRIVATE
        ${REXGLUE_ROOT}/thirdparty/renderdoc
        ${REXGLUE_ROOT}  # For thirdparty/dxbc/DXBCChecksum.h include
    )

    target_compile_options(${target} PRIVATE -Wno-unused-variable)

    # Everything PRIVATE: plugins have no link-time consumers. Never link the
    # OBJECT libraries (rexcore/rexui) here; rexruntime already contains those
    # objects and relinking them would duplicate global state.
    target_link_libraries(${target} PRIVATE
        rexruntime
        xxHash::xxhash
        snappy
    )

    if(ANDROID)
        # Guest vblanks follow the display through AChoreographer.
        target_link_libraries(${target} PRIVATE android)
    endif()

    if(REXGLUE_USE_VULKAN)
        target_link_libraries(${target} PRIVATE
            volk::volk
            glslang::SPIRV
            GPUOpen::VulkanMemoryAllocator
            glslang
            MachineIndependent
            GenericCodeGen
            OSDependent
            OGLCompiler
        )
    endif()

    if(REXGLUE_USE_D3D12)
        target_link_libraries(${target} PRIVATE
            d3d12
            dxgi
            dxguid
        )
    endif()
endfunction()

add_library(rexgpu-xenos SHARED
    plugin_main.cpp
    ${REXGPU_XENOS_SOURCES}
)
add_library(rex::gpu-xenos ALIAS rexgpu-xenos)
rexgpu_configure_plugin(rexgpu-xenos gpu-xenos)
# Disc-sourced Vulkan renderer, paired with the matching host hook ABI.
set(MOBILE_SHADERS "${CMAKE_CURRENT_SOURCE_DIR}/gta4_native/mobile")
file(READ "${MOBILE_SHADERS}/xenos/shader_common.h" LN_COMMON)
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/common_text.h"
     "#pragma once\ninline constexpr char kCommonText[] = R\"LNshader(${LN_COMMON})LNshader\";\n")
# Invalidate disk programs whenever the translator, flags or interface layout
# changes. A renderer-only change should not force a CPU rebuild or discard SPIR-V.
set(LN_PROGRAM_INPUTS "liberty-spv-v1;dxc-v1.8.2505.1")
foreach(part IN ITEMS disc_shaders.cpp disc_shaders.h interfaces.inc
        xenos/constant_table.h xenos/input.h xenos/shader_code.h xenos/shader_common.h
        xenos/shader_recompiler.cpp xenos/shader_recompiler.h xenos/shader.h)
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${MOBILE_SHADERS}/${part}")
    file(SHA256 "${MOBILE_SHADERS}/${part}" part_hash)
    string(APPEND LN_PROGRAM_INPUTS ";${part_hash}")
endforeach()
string(SHA256 LN_PROGRAM_DIGEST "${LN_PROGRAM_INPUTS}")
string(SUBSTRING "${LN_PROGRAM_DIGEST}" 0 16 LN_PROGRAM_REVISION)
file(APPEND "${CMAKE_CURRENT_BINARY_DIR}/common_text.h"
     "inline constexpr unsigned long long kDiscProgramRevision = 0x${LN_PROGRAM_REVISION}ull;\n")
add_library(rexgpu-gta4-native SHARED
        gta4_native/graphics_system.cpp
        gta4_native/core/font_atlas.cpp
        gta4_native/shader_override_policy.h
        gta4_native/native_buffer_arena.cpp
        gta4_native/native_descriptor_backend.cpp
        gta4_native/native_frame_context.cpp
        gta4_native/native_gpu_attribution.cpp
        gta4_native/native_memory_samples.cpp
        gta4_native/native_performance_samples.cpp
        gta4_native/native_submission_lifetime.cpp
        gta4_native/postfx_resource_pool.cpp
        gta4_native/smaa_pipeline.cpp
        gta4_native/split_postfx_pass.cpp
        gta4_native/sun_shafts_pass.cpp
        gta4_native/temporal/fsr_vulkan.cpp
        gta4_native/temporal/shader_archive.cpp
        gta4_native/temporal/vulkan_scene.cpp
        gta4_native/temporal/vulkan_frame_generation.cpp
        gta4_native/plugin_main.cpp

        gta4_native/mobile/disc_shaders.cpp
        gta4_native/mobile/xenos/shader_recompiler.cpp
)
rexgpu_configure_plugin(rexgpu-gta4-native gpu-gta4-native)
target_include_directories(rexgpu-gta4-native PRIVATE "${MOBILE_SHADERS}" "${CMAKE_CURRENT_BINARY_DIR}")
target_include_directories(rexgpu-gta4-native SYSTEM PRIVATE "${MOBILE_SHADERS}/dxc")
set_source_files_properties(gta4_native/mobile/disc_shaders.cpp
    gta4_native/mobile/xenos/shader_recompiler.cpp PROPERTIES COMPILE_DEFINITIONS GTA4_RECOMP)
target_compile_definitions(rexgpu-gta4-native PRIVATE GTA4_NATIVE_FONT_ASSET_ROOT="/LibertyNative/fonts")
target_link_libraries(rexgpu-gta4-native PRIVATE SPIRV-Headers::SPIRV-Headers dl log)
target_compile_options(rexgpu-gta4-native PRIVATE -flto=thin)
target_link_options(rexgpu-gta4-native PRIVATE -flto=thin -Wl,--thinlto-jobs=6
                    "-Wl,--thinlto-cache-dir=${CMAKE_BINARY_DIR}/thinlto-cache-renderer")
