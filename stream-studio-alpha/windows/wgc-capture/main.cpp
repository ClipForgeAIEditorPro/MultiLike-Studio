#include <windows.h>
#include <d3d11.h>
#include <dxgi.h>
#include <windows.graphics.capture.interop.h>

#include <winrt/base.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Graphics.h>
#include <winrt/Windows.Graphics.Capture.h>
#include <winrt/Windows.Graphics.DirectX.h>
#include <winrt/Windows.Graphics.DirectX.Direct3D11.h>

#include "direct3d11.interop.h"

#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <iomanip>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include <fcntl.h>
#include <io.h>

using namespace winrt;
using namespace Windows::Graphics;
using namespace Windows::Graphics::Capture;
using namespace Windows::Graphics::DirectX;
using namespace Windows::Graphics::DirectX::Direct3D11;

namespace {
    constexpr const wchar_t* kVersion = L"MultiLike WGC capture helper 0.1.0";

    struct Options {
        bool probe = false;
        bool capture = false;
        HWND hwnd = nullptr;
        int fps = 30;
        int width = 0;
        int height = 0;
    };

    HANDLE g_stopEvent = nullptr;

    BOOL WINAPI ConsoleControlHandler(DWORD controlType) {
        if (controlType == CTRL_C_EVENT ||
            controlType == CTRL_BREAK_EVENT ||
            controlType == CTRL_CLOSE_EVENT ||
            controlType == CTRL_SHUTDOWN_EVENT) {
            if (g_stopEvent) {
                SetEvent(g_stopEvent);
            }
            return TRUE;
        }
        return FALSE;
    }

    void PrintUsage() {
        std::wcout
            << L"Usage:\n"
            << L"  multilike-capture-wgc.exe --version\n"
            << L"  multilike-capture-wgc.exe --probe --hwnd <decimal-hwnd>\n"
            << L"  multilike-capture-wgc.exe --capture --hwnd <decimal-hwnd> "
            << L"--fps <10..60> --width <pixels> --height <pixels>\n"
            << L"\n"
            << L"Capture mode writes fixed-size BGRA raw video frames to stdout.\n"
            << L"Diagnostics and errors are written to stderr.\n";
    }

    bool TryParseUnsigned(const wchar_t* value, unsigned long long& output) {
        if (!value || !*value) return false;
        wchar_t* end = nullptr;
        const auto parsed = _wcstoui64(value, &end, 10);
        if (end == value || !end || *end != L'\0') return false;
        output = parsed;
        return true;
    }

    bool ParseOptions(int argc, wchar_t** argv, Options& options) {
        if (argc == 2 && std::wstring(argv[1]) == L"--version") {
            std::wcout << kVersion << std::endl;
            return false;
        }
        if (argc == 2 && std::wstring(argv[1]) == L"--help") {
            PrintUsage();
            return false;
        }

        for (int i = 1; i < argc; ++i) {
            const std::wstring key = argv[i];
            if (key == L"--probe") {
                options.probe = true;
            } else if (key == L"--capture") {
                options.capture = true;
            } else if ((key == L"--hwnd" || key == L"--fps" ||
                        key == L"--width" || key == L"--height") && i + 1 < argc) {
                const wchar_t* value = argv[++i];
                unsigned long long parsed = 0;
                if (!TryParseUnsigned(value, parsed)) {
                    std::wcerr << L"Invalid numeric value for " << key << L".\n";
                    return false;
                }
                if (key == L"--hwnd") {
                    options.hwnd = reinterpret_cast<HWND>(static_cast<ULONG_PTR>(parsed));
                } else if (key == L"--fps") {
                    options.fps = static_cast<int>(parsed);
                } else if (key == L"--width") {
                    options.width = static_cast<int>(parsed);
                } else if (key == L"--height") {
                    options.height = static_cast<int>(parsed);
                }
            } else {
                std::wcerr << L"Unknown or incomplete option: " << key << L"\n";
                PrintUsage();
                return false;
            }
        }

        if (options.probe == options.capture || !options.hwnd || !IsWindow(options.hwnd)) {
            std::wcerr << L"Choose exactly one mode and provide a valid HWND.\n";
            PrintUsage();
            return false;
        }
        if (options.capture &&
            (options.fps < 10 || options.fps > 60 ||
             options.width < 1 || options.width > 8192 ||
             options.height < 1 || options.height > 8192)) {
            std::wcerr << L"Invalid capture dimensions or FPS.\n";
            return false;
        }
        return true;
    }

    GraphicsCaptureItem CreateItemForWindow(HWND hwnd) {
        auto factory = get_activation_factory<GraphicsCaptureItem>();
        auto interop = factory.as<IGraphicsCaptureItemInterop>();
        GraphicsCaptureItem item{ nullptr };
        check_hresult(interop->CreateForWindow(
            hwnd,
            guid_of<ABI::Windows::Graphics::Capture::IGraphicsCaptureItem>(),
            reinterpret_cast<void**>(put_abi(item))
        ));
        return item;
    }

    com_ptr<ID3D11Device> CreateHardwareD3DDevice(
        com_ptr<ID3D11DeviceContext>& context) {
        com_ptr<ID3D11Device> device;
        const HRESULT hr = D3D11CreateDevice(
            nullptr,
            D3D_DRIVER_TYPE_HARDWARE,
            nullptr,
            D3D11_CREATE_DEVICE_BGRA_SUPPORT,
            nullptr,
            0,
            D3D11_SDK_VERSION,
            device.put(),
            nullptr,
            context.put()
        );
        check_hresult(hr);
        return device;
    }

    IDirect3DDevice CreateWinRtD3DDevice(ID3D11Device* device) {
        com_ptr<IDXGIDevice> dxgiDevice;
        check_hresult(device->QueryInterface(guid_of<IDXGIDevice>(), dxgiDevice.put_void()));

        com_ptr<IInspectable> inspectable;
        check_hresult(CreateDirect3D11DeviceFromDXGIDevice(
            dxgiDevice.get(),
            inspectable.put()
        ));
        return inspectable.as<IDirect3DDevice>();
    }

    int ProbeWindow(const Options& options) {
        if (!GraphicsCaptureSession::IsSupported()) {
            std::wcerr << L"Windows.Graphics.Capture is not supported on this device.\n";
            return 20;
        }

        auto item = CreateItemForWindow(options.hwnd);
        const auto size = item.Size();
        if (size.Width <= 0 || size.Height <= 0) {
            std::wcerr << L"The selected window returned an empty capture size.\n";
            return 21;
        }

        // Machine-readable output for the PowerShell worker.
        std::wcout << size.Width << L" " << size.Height << std::endl;
        return 0;
    }

    int CaptureWindow(const Options& options) {
        if (!GraphicsCaptureSession::IsSupported()) {
            std::wcerr << L"Windows.Graphics.Capture is not supported on this device.\n";
            return 20;
        }

        if (IsIconic(options.hwnd)) {
            std::wcerr << L"The selected window is minimized. Restore it before capture.\n";
            return 22;
        }

        auto item = CreateItemForWindow(options.hwnd);
        const auto size = item.Size();
        if (size.Width != options.width || size.Height != options.height) {
            std::wcerr << L"The selected window changed size after the probe. Restart the source.\n";
            return 23;
        }

        com_ptr<ID3D11DeviceContext> context;
        auto d3dDevice = CreateHardwareD3DDevice(context);
        auto winRtDevice = CreateWinRtD3DDevice(d3dDevice.get());

        D3D11_TEXTURE2D_DESC stagingDesc{};
        stagingDesc.Width = static_cast<UINT>(options.width);
        stagingDesc.Height = static_cast<UINT>(options.height);
        stagingDesc.MipLevels = 1;
        stagingDesc.ArraySize = 1;
        stagingDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        stagingDesc.SampleDesc.Count = 1;
        stagingDesc.Usage = D3D11_USAGE_STAGING;
        stagingDesc.BindFlags = 0;
        stagingDesc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        stagingDesc.MiscFlags = 0;

        com_ptr<ID3D11Texture2D> stagingTexture;
        check_hresult(d3dDevice->CreateTexture2D(&stagingDesc, nullptr, stagingTexture.put()));

        auto framePool = Direct3D11CaptureFramePool::CreateFreeThreaded(
            winRtDevice,
            DirectXPixelFormat::B8G8R8A8UIntNormalized,
            2,
            size
        );
        auto session = framePool.CreateCaptureSession(item);
        session.IsCursorCaptureEnabled(true);

        const size_t frameBytes =
            static_cast<size_t>(options.width) *
            static_cast<size_t>(options.height) * 4U;
        std::vector<uint8_t> latestFrame(frameBytes, 0);
        std::vector<uint8_t> outputFrame(frameBytes, 0);
        std::mutex frameMutex;
        bool hasFrame = false;
        bool hasNewFrame = false;
        std::atomic<int> captureError{ 0 };
        std::atomic<uint64_t> capturedFrameCount{ 0 };

        g_stopEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (!g_stopEvent) {
            std::wcerr << L"Could not create capture stop event.\n";
            return 24;
        }
        SetConsoleCtrlHandler(ConsoleControlHandler, TRUE);
        _setmode(_fileno(stdout), _O_BINARY);

        auto closedRevoker = item.Closed(auto_revoke,
            [&](const GraphicsCaptureItem&, const winrt::Windows::Foundation::IInspectable&) {
                SetEvent(g_stopEvent);
            });

        auto frameArrivedRevoker = framePool.FrameArrived(auto_revoke,
            [&](const Direct3D11CaptureFramePool& sender, const winrt::Windows::Foundation::IInspectable&) {
                try {
                    auto frame = sender.TryGetNextFrame();
                    if (!frame) return;

                    const auto contentSize = frame.ContentSize();
                    if (contentSize.Width != options.width ||
                        contentSize.Height != options.height) {
                        captureError.store(23);
                        SetEvent(g_stopEvent);
                        return;
                    }

                    auto sourceTexture = frame.Surface().as<IDirect3DDxgiInterfaceAccess>();
                    com_ptr<ID3D11Texture2D> source;
                    check_hresult(sourceTexture->GetInterface(
                        guid_of<ID3D11Texture2D>(),
                        source.put_void()
                    ));

                    D3D11_TEXTURE2D_DESC sourceDesc{};
                    source->GetDesc(&sourceDesc);
                    if (sourceDesc.Width != stagingDesc.Width ||
                        sourceDesc.Height != stagingDesc.Height ||
                        sourceDesc.Format != stagingDesc.Format) {
                        captureError.store(25);
                        SetEvent(g_stopEvent);
                        return;
                    }

                    context->CopyResource(stagingTexture.get(), source.get());
                    D3D11_MAPPED_SUBRESOURCE mapped{};
                    check_hresult(context->Map(
                        stagingTexture.get(),
                        0,
                        D3D11_MAP_READ,
                        0,
                        &mapped
                    ));

                    {
                        std::lock_guard<std::mutex> lock(frameMutex);
                        auto* sourceBytes = static_cast<const uint8_t*>(mapped.pData);
                        const size_t rowBytes = static_cast<size_t>(options.width) * 4U;
                        for (int row = 0; row < options.height; ++row) {
                            std::memcpy(
                                latestFrame.data() + static_cast<size_t>(row) * rowBytes,
                                sourceBytes + static_cast<size_t>(row) * mapped.RowPitch,
                                rowBytes
                            );
                        }
                        hasFrame = true;
                        hasNewFrame = true;
                    }

                    context->Unmap(stagingTexture.get(), 0);
                    capturedFrameCount.fetch_add(1, std::memory_order_relaxed);
                }
                catch (const hresult_error& error) {
                    std::wcerr << L"WGC frame error: " << error.message().c_str() << L"\n";
                    captureError.store(26);
                    SetEvent(g_stopEvent);
                }
                catch (...) {
                    std::wcerr << L"Unexpected WGC frame error.\n";
                    captureError.store(27);
                    SetEvent(g_stopEvent);
                }
            });

        try {
            session.StartCapture();
        }
        catch (...) {
            frameArrivedRevoker.revoke();
            closedRevoker.revoke();
            session.Close();
            framePool.Close();
            SetConsoleCtrlHandler(ConsoleControlHandler, FALSE);
            CloseHandle(g_stopEvent);
            g_stopEvent = nullptr;
            throw;
        }

        std::thread outputThread([&]() {
            // Use an absolute cadence. Sleeping for one full frame AFTER each
            // write adds processing time to every period and silently lowers FPS.
            const auto frameDuration = std::chrono::microseconds(1000000 / options.fps);
            auto nextFrame = std::chrono::steady_clock::now();
            auto lastCaptureReport = nextFrame;
            uint64_t lastCaptureCount = 0;
            while (WaitForSingleObject(g_stopEvent, 0) == WAIT_TIMEOUT) {
                bool ready = false;
                {
                    std::lock_guard<std::mutex> lock(frameMutex);
                    if (hasNewFrame) {
                        // Swap the published frame into the output buffer instead
                        // of copying every pixel on every output tick. The old
                        // output buffer becomes the next capture buffer.
                        outputFrame.swap(latestFrame);
                        hasNewFrame = false;
                    }
                    ready = hasFrame;
                }

                if (ready) {
                    if (std::fwrite(outputFrame.data(), 1, outputFrame.size(), stdout) != outputFrame.size()) {
                        captureError.store(28);
                        SetEvent(g_stopEvent);
                        break;
                    }
                    std::fflush(stdout);
                }

                const auto reportNow = std::chrono::steady_clock::now();
                const double reportElapsed = std::chrono::duration<double>(
                    reportNow - lastCaptureReport
                ).count();
                if (reportElapsed >= 2.0) {
                    const uint64_t currentCaptureCount =
                        capturedFrameCount.load(std::memory_order_relaxed);
                    const double capturedFps =
                        static_cast<double>(currentCaptureCount - lastCaptureCount) / reportElapsed;
                    std::cerr << "captured_fps=" << std::fixed << std::setprecision(2)
                        << capturedFps << "\n";
                    std::cerr.flush();
                    lastCaptureCount = currentCaptureCount;
                    lastCaptureReport = reportNow;
                }

                nextFrame += frameDuration;
                const auto now = std::chrono::steady_clock::now();
                // If downstream backpressure made us miss a deadline, do not
                // burst stale frames to catch up; resume on the next future slot.
                if (nextFrame < now) nextFrame = now + frameDuration;
                std::this_thread::sleep_until(nextFrame);
            }
        });

        WaitForSingleObject(g_stopEvent, INFINITE);
        if (outputThread.joinable()) outputThread.join();

        frameArrivedRevoker.revoke();
        closedRevoker.revoke();
        session.Close();
        framePool.Close();

        const int result = captureError.load();
        SetConsoleCtrlHandler(ConsoleControlHandler, FALSE);
        CloseHandle(g_stopEvent);
        g_stopEvent = nullptr;

        if (result != 0) {
            std::wcerr << L"WGC capture stopped with error code " << result << L".\n";
            return result;
        }
        return 0;
    }
}

int wmain(int argc, wchar_t** argv) {
    if (argc == 2 && std::wstring(argv[1]) == L"--version") {
        std::wcout << kVersion << std::endl;
        return 0;
    }
    if (argc == 2 && std::wstring(argv[1]) == L"--help") {
        PrintUsage();
        return 0;
    }

    Options options;
    if (!ParseOptions(argc, argv, options)) return 2;

    try {
        init_apartment(apartment_type::multi_threaded);
        return options.probe ? ProbeWindow(options) : CaptureWindow(options);
    }
    catch (const hresult_error& error) {
        std::wcerr << L"WGC initialization failed: " << error.message().c_str()
            << L" (0x" << std::hex << static_cast<unsigned long>(error.code()) << L")\n";
        return 30;
    }
    catch (const std::exception& error) {
        std::cerr << "WGC initialization failed: " << error.what() << "\n";
        return 31;
    }
    catch (...) {
        std::wcerr << L"WGC initialization failed with an unknown error.\n";
        return 32;
    }
}
