cmake_minimum_required(VERSION 3.22)
project(GameboosterMasterDaemon LANGUAGES CXX)

# Rust vpn_core staticlib (.a) is the single source of truth for IPC framing,
# SO_PEERCRED validation, subsystem policy, VPN data-plane, and ADB wireless.
# Both gb_masterd (PIE daemon) and libgb_vpn_core.so (single JNI DSO) link it.
option(GB_VPN_USE_CORROSION "Build vpn_core through Corrosion instead of a prebuilt archive" OFF)
set(VPN_CORE_ARCHIVE "" CACHE FILEPATH "cargo-ndk output: libvpn_core.a")
set(VPN_CORE_CXX_INCLUDE_DIR "" CACHE PATH "Exported cxxbridge include directory from vpn_core")

if(GB_VPN_USE_CORROSION)
    include(FetchContent)
    FetchContent_Declare(
        Corrosion
        GIT_REPOSITORY https://github.com/corrosion-rs/corrosion.git
        GIT_TAG v0.6
    )
    FetchContent_MakeAvailable(Corrosion)
    if(CMAKE_BUILD_TYPE STREQUAL "Debug")
        set(GB_VPN_CORROSION_PROFILE "dev")
    else()
        set(GB_VPN_CORROSION_PROFILE "release")
    endif()
    set(GB_VPN_CXX_INCLUDE_DIR "${CMAKE_CURRENT_BINARY_DIR}/gb_cxx_include")
    file(MAKE_DIRECTORY "${GB_VPN_CXX_INCLUDE_DIR}")
    corrosion_import_crate(
        MANIFEST_PATH "${CMAKE_CURRENT_SOURCE_DIR}/vpn_core/Cargo.toml"
        CRATES vpn_core
        CRATE_TYPES staticlib
        PROFILE "${GB_VPN_CORROSION_PROFILE}"
    )
    corrosion_set_env_vars(vpn_core "GB_VPN_CXX_EXPORT_DIR=${GB_VPN_CXX_INCLUDE_DIR}")
    set(GB_VPN_RUST_TARGET vpn_core)
else()
    if(NOT VPN_CORE_ARCHIVE OR NOT EXISTS "${VPN_CORE_ARCHIVE}")
        message(FATAL_ERROR
            "Set VPN_CORE_ARCHIVE to the cargo-ndk libvpn_core.a, or enable GB_VPN_USE_CORROSION.")
    endif()
    if(NOT VPN_CORE_CXX_INCLUDE_DIR OR NOT EXISTS "${VPN_CORE_CXX_INCLUDE_DIR}/vpn_core/src/ipc/cxx_bridge.rs.h")
        message(FATAL_ERROR
            "Set VPN_CORE_CXX_INCLUDE_DIR to the exported cxxbridge include directory from vpn_core.")
    endif()
    add_library(vpn_core_archive STATIC IMPORTED GLOBAL)
    set_target_properties(vpn_core_archive PROPERTIES
        IMPORTED_LOCATION "${VPN_CORE_ARCHIVE}"
    )
    set(GB_VPN_RUST_TARGET vpn_core_archive)
    set(GB_VPN_CXX_INCLUDE_DIR "${VPN_CORE_CXX_INCLUDE_DIR}")
endif()

add_executable(gb_masterd
    main.cpp
    core/EpollReactor.cpp
    core/ThreadPoolManager.cpp
    core/NativeLogger.cpp
    core/SafeStringOps.cpp
    core/FsUtil.cpp
    core/HardwareTopologyProbe.cpp
    core/NodeSafetyValidator.cpp
    ipc/LocalSocketServer.cpp
    ipc/CommandDispatcher.cpp
    ipc/SubsystemCommandPolicy.cpp
    subsystems/01_cpu_daemon/CpuSubsystem.cpp
    subsystems/01_cpu_daemon/domain/GovernorPolicy.cpp
    subsystems/01_cpu_daemon/drivers/CpuFreqDriver.cpp
    subsystems/01_cpu_daemon/drivers/CgroupTaskDriver.cpp
    subsystems/02_io_daemon/IoSubsystem.cpp
    subsystems/02_io_daemon/domain/IoQueuePolicy.cpp
    subsystems/02_io_daemon/drivers/BlockQueueDriver.cpp
    subsystems/03_power_daemon/PowerSubsystem.cpp
    subsystems/03_power_daemon/domain/BypassRules.cpp
    subsystems/03_power_daemon/drivers/PowerSupplyDriver.cpp
    subsystems/04_mem_daemon/MemorySubsystem.cpp
    subsystems/04_mem_daemon/domain/PsiPressureMath.cpp
    subsystems/04_mem_daemon/drivers/VmCacheDriver.cpp
    subsystems/05_vmem_daemon/VirtualMemorySubsystem.cpp
    subsystems/05_vmem_daemon/domain/ZramSwapPolicy.cpp
    subsystems/05_vmem_daemon/drivers/ZramSysFsDriver.cpp
    subsystems/06_freezer_daemon/FreezerSubsystem.cpp
    subsystems/06_freezer_daemon/domain/FreezeTargetList.cpp
    subsystems/06_freezer_daemon/drivers/CgroupFreezerDriver.cpp
    subsystems/07_input_daemon/InputSubsystem.cpp
    subsystems/07_input_daemon/domain/TouchMapperMath.cpp
    subsystems/07_input_daemon/domain/GamepadAxisFilter.cpp
    subsystems/07_input_daemon/drivers/EvdevReader.cpp
    subsystems/07_input_daemon/drivers/UinputInjector.cpp
    subsystems/07_input_daemon/drivers/GamepadDeadZoneFilter.cpp
    subsystems/08_gfx_daemon/GraphicsSubsystem.cpp
    subsystems/08_gfx_daemon/domain/FramePacingMath.cpp
    subsystems/09_net_daemon/NetworkSubsystem.cpp
    subsystems/09_net_daemon/domain/QosPacketRules.cpp
    subsystems/09_net_daemon/drivers/EbpfTcLoader.cpp
    subsystems/09_net_daemon/drivers/IptablesDriver.cpp
    subsystems/10_audio_daemon/AudioSubsystem.cpp
    subsystems/10_audio_daemon/domain/FootstepFilterMath.cpp
    subsystems/10_audio_daemon/drivers/AlsaDirectDriver.cpp
    subsystems/11_telemetry_daemon/TelemetrySubsystem.cpp
    subsystems/11_telemetry_daemon/drivers/ThermalZoneReader.cpp
    subsystems/11_telemetry_daemon/drivers/SurfaceFlingerProbe.cpp
    subsystems/12_adaptive_daemon/AdaptiveSubsystem.cpp
    subsystems/12_adaptive_daemon/domain/ThermalPredictor.cpp
    subsystems/12_adaptive_daemon/drivers/NnapiRuntimeDriver.cpp
    subsystems/13_isolation_daemon/IsolationSubsystem.cpp
    subsystems/13_isolation_daemon/drivers/ProcessCloaker.cpp
    subsystems/13_isolation_daemon/drivers/NamespaceIsolator.cpp
    subsystems/14_kernel_daemon/KernelSubsystem.cpp
    subsystems/14_kernel_daemon/drivers/ModuleSyscallLoader.cpp
    subsystems/15_modem_daemon/ModemSubsystem.cpp
    subsystems/15_modem_daemon/drivers/RilPagingDriver.cpp
    subsystems/16_tee_daemon/TeeSubsystem.cpp
    subsystems/16_tee_daemon/drivers/TeeClientDriver.cpp
    subsystems/17_hypervisor_daemon/HypervisorSubsystem.cpp
    subsystems/17_hypervisor_daemon/drivers/KvmPartitionDriver.cpp
)

# The Android Gradle variant asset task builds this PIE executable with
# NDK r28, Android API 24 and the ABI-specific Android toolchain.
# Keep a deterministic output path for both NDK configurations and the
# generated assets manifest. No host binary is ever used as an APK payload.
set_target_properties(gb_masterd PROPERTIES
    OUTPUT_NAME "gb_masterd"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}"
    POSITION_INDEPENDENT_CODE ON
)
target_compile_features(gb_masterd PRIVATE cxx_std_20)
target_compile_options(gb_masterd PRIVATE
    -Wall -Wextra -Wpedantic
    -ffunction-sections -fdata-sections
)
target_include_directories(gb_masterd PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${GB_VPN_CXX_INCLUDE_DIR}"
)
target_link_libraries(gb_masterd PRIVATE ${GB_VPN_RUST_TARGET})

if(ANDROID)
    # Android requires PIE. Explicitly align both 32-bit and 64-bit
    # PT_LOAD ELF segments for 16 KiB pages (also works with 4 KiB pages).
    # NDK r28 defaults differ by ABI; do not rely on linker defaults.
    target_link_options(gb_masterd PRIVATE
        "-pie" "-Wl,-z,relro" "-Wl,-z,now"
        "-Wl,--gc-sections"
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")
    target_link_libraries(gb_masterd PRIVATE log dl c++_static)
else()
    target_link_options(gb_masterd PRIVATE "-Wl,--gc-sections")
    target_link_libraries(gb_masterd PRIVATE pthread dl m)
endif()

# Single JNI shared object (libgb_vpn_core.so) linking the same Rust staticlib (.a).
if(ANDROID)
    add_library(gb_vpn_core SHARED
        jni/vpn_core_jni.cpp
        jni/adb_core_jni.cpp
        jni/ipc_codec_jni.cpp
    )
    target_compile_features(gb_vpn_core PRIVATE cxx_std_20)
    target_compile_options(gb_vpn_core PRIVATE
        -Wall -Wextra -Wpedantic
        -ffunction-sections -fdata-sections
    )
    target_include_directories(gb_vpn_core PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}"
        "${GB_VPN_CXX_INCLUDE_DIR}"
    )
    target_link_libraries(gb_vpn_core PRIVATE
        ${GB_VPN_RUST_TARGET}
        log
        dl
        c++_static
    )
    set_target_properties(gb_vpn_core PROPERTIES
        OUTPUT_NAME "gb_vpn_core"
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}"
        POSITION_INDEPENDENT_CODE ON
    )
    target_link_options(gb_vpn_core PRIVATE
        "-Wl,-z,relro" "-Wl,-z,now"
        "-Wl,--gc-sections"
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384"
    )
endif()
