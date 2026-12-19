cmake_minimum_required(VERSION 3.20)
project(multilike_capture_wgc LANGUAGES CXX)

if(NOT WIN32)
    message(FATAL_ERROR "MultiLike WGC capture helper is Windows-only.")
endif()

add_executable(multilike-capture-wgc main.cpp direct3d11.interop.h)
target_compile_features(multilike-capture-wgc PRIVATE cxx_std_17)
target_compile_definitions(multilike-capture-wgc PRIVATE
    WIN32_LEAN_AND_MEAN
    NOMINMAX
    _SILENCE_EXPERIMENTAL_COROUTINE_DEPRECATION_WARNINGS
    _WIN32_WINNT=0x0A00
    WINVER=0x0A00
)
target_link_libraries(multilike-capture-wgc PRIVATE windowsapp d3d11 dxgi)

if(MSVC)
    target_compile_options(multilike-capture-wgc PRIVATE /W4 /permissive- /EHsc /utf-8)
endif()

# Visual Studio normally adds the Windows SDK C++/WinRT include path. Add it
# explicitly as a fallback for CMake-generated desktop projects.
if(DEFINED CMAKE_VS_WINDOWS_TARGET_PLATFORM_VERSION AND DEFINED ENV{WindowsSdkDir})
    file(TO_CMAKE_PATH "$ENV{WindowsSdkDir}" WINDOWS_SDK_ROOT)
    string(REGEX REPLACE "[/\\\\]+$" "" WINDOWS_SDK_VERSION "$ENV{WindowsSDKVersion}")
    if(EXISTS "${WINDOWS_SDK_ROOT}/Include/${WINDOWS_SDK_VERSION}/cppwinrt")
        target_include_directories(multilike-capture-wgc PRIVATE
            "${WINDOWS_SDK_ROOT}/Include/${WINDOWS_SDK_VERSION}/cppwinrt"
        )
    endif()
endif()
