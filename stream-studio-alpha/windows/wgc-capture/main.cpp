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

#include <algorithm>
#include <array>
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
    constexpr const wchar_t* kVersion = L"MultiLike WGC capture helper 0.2.0";

    struct Options {
        bool probe = false;
        bool capture = false;
        HWND hwnd = nullptr;
        int fps = 30;
        int width = 0;
        int height = 0;
        int targetHeight = 720;
        int outputWidth = 0;
        int outputHeight = 0;
    };

    struct VideoProcessorPipeline {
        com_ptr<ID3D11VideoDevice> device;
        com_ptr<ID3D11VideoContext> context;
        com_ptr<ID3D11VideoProcessorEnumerator> enumerator;
        com_ptr<ID3D11VideoProcessor> processor;
    };

    struct ReadbackSlot {
        com_ptr<ID3D11Texture2D> texture;
        com_ptr<ID3D11Texture2D> processInputTexture;
        com_ptr<ID3D11VideoProcessorInputView> inputView;
        com_ptr<ID3D11Texture2D> processTexture;
        com_ptr<ID3D11VideoProcessorOutputView> outputView;
        com_ptr<ID3D11Query> completion;
        bool pending = false;
        uint64_t sequence = 0;
    };

    constexpr size_t kReadbackSlotCount = 3;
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
            << L"  multilike-capture-wgc.exe --probe --hwnd <decimal-hwnd> --target-height <pixels>\n"
            << L"  multilike-capture-wgc.exe --capture --hwnd <decimal-hwnd> "
            << L"--fps <10..60> --width <pixels> --height <pixels> "
            << L"--out-width <pixels> --out-height <pixels>\n"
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
                        key == L"--width" || key == L"--height" ||
                        key == L"--target-height" || key == L"--out-width" ||
                        key == L"--out-height") && i + 1 < argc) {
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
                } else if (key == L"--target-height") {
                    options.targetHeight = static_cast<int>(parsed);
                } else if (key == L"--out-width") {
                    options.outputWidth = static_cast<int>(parsed);
                } else if (key == L"--out-height") {
                    options.outputHeight = static_cast<int>(parsed);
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
        if (options.targetHeight < 360 || options.targetHeight > 1080) {
            std::wcerr << L"Invalid target output height.\n";
            return false;
        }
        if (options.capture &&
            (options.fps < 10 || options.fps > 60 ||
             options.width < 1 || options.width > 8192 ||
             options.height < 1 || options.height > 8192 ||
             options.outputWidth < 1 || options.outputWidth > options.width ||
             options.outputHeight < 1 || options.outputHeight > options.height)) {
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

    bool TryCreateVideoProcessorPipeline(
        ID3D11Device* d3dDevice,
        ID3D11DeviceContext* d3dContext,
        int inputWidth,
        int inputHeight,
        int outputWidth,
        int outputHeight,
        int fps,
        VideoProcessorPipeline& pipeline) {
        if (outputWidth >= inputWidth && outputHeight >= inputHeight) return false;

        if (FAILED(d3dDevice->QueryInterface(
                guid_of<ID3D11VideoDevice>(), pipeline.device.put_void())) ||
            FAILED(d3dContext->QueryInterface(
                guid_of<ID3D11VideoContext>(), pipeline.context.put_void()))) {
            return false;
        }

        D3D11_VIDEO_PROCESSOR_CONTENT_DESC contentDesc{};
        contentDesc.InputFrameFormat = D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE;
        contentDesc.InputFrameRate.Numerator = static_cast<UINT>(fps);
        contentDesc.InputFrameRate.Denominator = 1;
        contentDesc.InputWidth = static_cast<UINT>(inputWidth);
        contentDesc.InputHeight = static_cast<UINT>(inputHeight);
        contentDesc.OutputFrameRate.Numerator = static_cast<UINT>(fps);
        contentDesc.OutputFrameRate.Denominator = 1;
        contentDesc.OutputWidth = static_cast<UINT>(outputWidth);
        contentDesc.OutputHeight = static_cast<UINT>(outputHeight);
        contentDesc.Usage = D3D11_VIDEO_USAGE_PLAYBACK_NORMAL;

        if (FAILED(pipeline.device->CreateVideoProcessorEnumerator(
                &contentDesc, pipeline.enumerator.put()))) {
            return false;
        }

        UINT inputSupport = 0;
        UINT outputSupport = 0;
        if (FAILED(pipeline.enumerator->CheckVideoProcessorFormat(
                DXGI_FORMAT_B8G8R8A8_UNORM, &inputSupport)) ||
            FAILED(pipeline.enumerator->CheckVideoProcessorFormat(
                DXGI_FORMAT_B8G8R8A8_UNORM, &outputSupport))) {
            return false;
        }
        if ((inputSupport & D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_INPUT) == 0 ||
            (outputSupport & D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_OUTPUT) == 0) {
            return false;
        }

        if (FAILED(pipeline.device->CreateVideoProcessor(
                pipeline.enumerator.get(), 0, pipeline.processor.put()))) {
            return false;
        }

        // Test the actual BGRA input/output views during negotiation. Format
        // support alone does not guarantee that this concrete pipeline can
        // create the required D3D11 resources on the current driver.
        D3D11_TEXTURE2D_DESC inputDesc{};
        inputDesc.Width = static_cast<UINT>(inputWidth);
        inputDesc.Height = static_cast<UINT>(inputHeight);
        inputDesc.MipLevels = 1;
        inputDesc.ArraySize = 1;
        inputDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        inputDesc.SampleDesc.Count = 1;
        inputDesc.Usage = D3D11_USAGE_DEFAULT;
        inputDesc.BindFlags = D3D11_BIND_RENDER_TARGET;
        inputDesc.CPUAccessFlags = 0;

        com_ptr<ID3D11Texture2D> probeInputTexture;
        if (FAILED(d3dDevice->CreateTexture2D(
                &inputDesc, nullptr, probeInputTexture.put()))) {
            return false;
        }

        D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC inputViewDesc{};
        inputViewDesc.ViewDimension = D3D11_VPIV_DIMENSION_TEXTURE2D;
        inputViewDesc.Texture2D.MipSlice = 0;
        inputViewDesc.Texture2D.ArraySlice = 0;
        com_ptr<ID3D11VideoProcessorInputView> probeInputView;
        if (FAILED(pipeline.device->CreateVideoProcessorInputView(
                probeInputTexture.get(),
                pipeline.enumerator.get(),
                &inputViewDesc,
                probeInputView.put()))) {
            return false;
        }

        D3D11_TEXTURE2D_DESC outputDesc = inputDesc;
        outputDesc.Width = static_cast<UINT>(outputWidth);
        outputDesc.Height = static_cast<UINT>(outputHeight);
        outputDesc.BindFlags = D3D11_BIND_RENDER_TARGET;
        com_ptr<ID3D11Texture2D> probeOutputTexture;
        if (FAILED(d3dDevice->CreateTexture2D(
                &outputDesc, nullptr, probeOutputTexture.put()))) {
            return false;
        }

        D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC outputViewDesc{};
        outputViewDesc.ViewDimension = D3D11_VPOV_DIMENSION_TEXTURE2D;
        outputViewDesc.Texture2D.MipSlice = 0;
        com_ptr<ID3D11VideoProcessorOutputView> probeOutputView;
        if (FAILED(pipeline.device->CreateVideoProcessorOutputView(
                probeOutputTexture.get(),
                pipeline.enumerator.get(),
                &outputViewDesc,
                probeOutputView.put()))) {
            return false;
        }

        // The default stream destination rectangle is empty, which produces
        // no pixels. Set full-frame rectangles so every output pixel is written.
        const RECT sourceRect{ 0, 0, inputWidth, inputHeight };
        const RECT streamDestRect{ 0, 0, outputWidth, outputHeight };
        const RECT outputTargetRect{ 0, 0, outputWidth, outputHeight };
        pipeline.context->VideoProcessorSetStreamFrameFormat(
            pipeline.processor.get(), 0, D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE
        );
        pipeline.context->VideoProcessorSetStreamAutoProcessingMode(
            pipeline.processor.get(), 0, FALSE
        );
        pipeline.context->VideoProcessorSetStreamSourceRect(
            pipeline.processor.get(), 0, TRUE, &sourceRect
        );
        pipeline.context->VideoProcessorSetStreamDestRect(
            pipeline.processor.get(), 0, TRUE, &streamDestRect
        );
        pipeline.context->VideoProcessorSetOutputTargetRect(
            pipeline.processor.get(), TRUE, &outputTargetRect
        );
        return true;
    }

    bool ResolveOutputSize(
        int inputWidth,
        int inputHeight,
        int targetHeight,
        int fps,
        ID3D11Device* d3dDevice,
        ID3D11DeviceContext* d3dContext,
        int& outputWidth,
        int& outputHeight) {
        outputWidth = inputWidth;
        outputHeight = inputHeight;
        if (inputHeight <= targetHeight) return false;

        const int candidateHeight = targetHeight & ~1;
        const int candidateWidth = static_cast<int>(
            (static_cast<int64_t>(inputWidth) * candidateHeight) / inputHeight
        ) & ~1;
        if (candidateWidth < 2 || candidateHeight < 2) return false;

        VideoProcessorPipeline pipeline;
        if (!TryCreateVideoProcessorPipeline(
                d3dDevice, d3dContext,
                inputWidth, inputHeight,
                candidateWidth, candidateHeight,
                fps, pipeline)) {
            return false;
        }
        outputWidth = candidateWidth;
        outputHeight = candidateHeight;
        return true;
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

        int outputWidth = size.Width;
        int outputHeight = size.Height;
        if (size.Height > options.targetHeight) {
            try {
                com_ptr<ID3D11DeviceContext> context;
                auto device = CreateHardwareD3DDevice(context);
                if (!ResolveOutputSize(
                        size.Width, size.Height, options.targetHeight, options.fps,
                        device.get(), context.get(), outputWidth, outputHeight)) {
                    std::wcerr << L"GPU scaling is unavailable; using the original window size.\n";
                }
            }
            catch (...) {
                outputWidth = size.Width;
                outputHeight = size.Height;
                std::wcerr << L"GPU scaling probe failed; using the original window size.\n";
            }
        }

        // Input dimensions and selected pipe dimensions are both machine-readable.
        std::wcout << size.Width << L" " << size.Height << L" "
            << outputWidth << L" " << outputHeight << std::endl;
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

        const bool useGpuScale =
            options.outputWidth != options.width || options.outputHeight != options.height;
        com_ptr<ID3D11DeviceContext> context;
        auto d3dDevice = CreateHardwareD3DDevice(context);
        auto winRtDevice = CreateWinRtD3DDevice(d3dDevice.get());
        VideoProcessorPipeline videoProcessor;
        if (useGpuScale && !TryCreateVideoProcessorPipeline(
                d3dDevice.get(), context.get(),
                options.width, options.height,
                options.outputWidth, options.outputHeight,
                options.fps, videoProcessor)) {
            std::wcerr << L"The GPU scaling capability changed after the probe. Restart the source.\n";
            return 33;
        }

        D3D11_TEXTURE2D_DESC stagingDesc{};
        stagingDesc.Width = static_cast<UINT>(options.outputWidth);
        stagingDesc.Height = static_cast<UINT>(options.outputHeight);
        stagingDesc.MipLevels = 1;
        stagingDesc.ArraySize = 1;
        stagingDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        stagingDesc.SampleDesc.Count = 1;
        stagingDesc.Usage = D3D11_USAGE_STAGING;
        stagingDesc.BindFlags = 0;
        stagingDesc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        stagingDesc.MiscFlags = 0;

        // Several staging slots let the GPU finish copies without blocking the
        // Windows Graphics Capture callback on a synchronous CPU Map.
        std::array<ReadbackSlot, kReadbackSlotCount> readbackSlots{};
        D3D11_QUERY_DESC completionQueryDesc{};
        completionQueryDesc.Query = D3D11_QUERY_EVENT;
        for (auto& slot : readbackSlots) {
            check_hresult(d3dDevice->CreateTexture2D(
                &stagingDesc, nullptr, slot.texture.put()
            ));
            if (useGpuScale) {
                D3D11_TEXTURE2D_DESC processInputDesc{};
                processInputDesc.Width = static_cast<UINT>(options.width);
                processInputDesc.Height = static_cast<UINT>(options.height);
                processInputDesc.MipLevels = 1;
                processInputDesc.ArraySize = 1;
                processInputDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
                processInputDesc.SampleDesc.Count = 1;
                processInputDesc.Usage = D3D11_USAGE_DEFAULT;
                processInputDesc.BindFlags = D3D11_BIND_RENDER_TARGET;
                processInputDesc.CPUAccessFlags = 0;
                processInputDesc.MiscFlags = 0;
                check_hresult(d3dDevice->CreateTexture2D(
                    &processInputDesc, nullptr, slot.processInputTexture.put()
                ));

                D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC inputViewDesc{};
                inputViewDesc.ViewDimension = D3D11_VPIV_DIMENSION_TEXTURE2D;
                inputViewDesc.Texture2D.MipSlice = 0;
                inputViewDesc.Texture2D.ArraySlice = 0;
                check_hresult(videoProcessor.device->CreateVideoProcessorInputView(
                    slot.processInputTexture.get(),
                    videoProcessor.enumerator.get(),
                    &inputViewDesc,
                    slot.inputView.put()
                ));

                D3D11_TEXTURE2D_DESC processDesc = stagingDesc;
                processDesc.Usage = D3D11_USAGE_DEFAULT;
                processDesc.BindFlags = D3D11_BIND_RENDER_TARGET;
                processDesc.CPUAccessFlags = 0;
                check_hresult(d3dDevice->CreateTexture2D(
                    &processDesc, nullptr, slot.processTexture.put()
                ));

                D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC outputViewDesc{};
                outputViewDesc.ViewDimension = D3D11_VPOV_DIMENSION_TEXTURE2D;
                outputViewDesc.Texture2D.MipSlice = 0;
                check_hresult(videoProcessor.device->CreateVideoProcessorOutputView(
                    slot.processTexture.get(),
                    videoProcessor.enumerator.get(),
                    &outputViewDesc,
                    slot.outputView.put()
                ));
            }
            check_hresult(d3dDevice->CreateQuery(
                &completionQueryDesc, slot.completion.put()
            ));
        }

        auto framePool = Direct3D11CaptureFramePool::CreateFreeThreaded(
            winRtDevice,
            DirectXPixelFormat::B8G8R8A8UIntNormalized,
            2,
            size
        );
        auto session = framePool.CreateCaptureSession(item);
        session.IsCursorCaptureEnabled(true);

        const size_t frameBytes =
            static_cast<size_t>(options.outputWidth) *
            static_cast<size_t>(options.outputHeight) * 4U;
        std::vector<uint8_t> latestFrame(frameBytes, 0);
        std::vector<uint8_t> outputFrame(frameBytes, 0);
        std::mutex d3dContextMutex;
        std::mutex frameMutex;
        bool hasFrame = false;
        bool hasNewFrame = false;
        uint64_t nextFrameSequence = 1;
        std::atomic<int> captureError{ 0 };
        std::atomic<uint64_t> capturedFrameCount{ 0 };
        std::atomic<uint64_t> readbackQueueDrops{ 0 };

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
                    if (sourceDesc.Width != static_cast<UINT>(options.width) ||
                        sourceDesc.Height != static_cast<UINT>(options.height) ||
                        sourceDesc.Format != DXGI_FORMAT_B8G8R8A8_UNORM) {
                        captureError.store(25);
                        SetEvent(g_stopEvent);
                        return;
                    }

                    {
                        std::lock_guard<std::mutex> contextLock(d3dContextMutex);
                        const auto freeSlot = std::find_if(
                            readbackSlots.begin(),
                            readbackSlots.end(),
                            [](const ReadbackSlot& slot) { return !slot.pending; }
                        );
                        if (freeSlot == readbackSlots.end()) {
                            // The output side is behind. Drop this input frame
                            // rather than blocking the WGC callback or growing a queue.
                            readbackQueueDrops.fetch_add(1, std::memory_order_relaxed);
                            return;
                        }

                        if (useGpuScale) {
                            // Copy WGC's surface into a processor-compatible
                            // DEFAULT texture. The input view is created once per
                            // readback slot and reused for every captured frame.
                            context->CopyResource(
                                freeSlot->processInputTexture.get(), source.get()
                            );
                            D3D11_VIDEO_PROCESSOR_STREAM stream{};
                            stream.Enable = TRUE;
                            stream.pInputSurface = freeSlot->inputView.get();
                            check_hresult(videoProcessor.context->VideoProcessorBlt(
                                videoProcessor.processor.get(),
                                freeSlot->outputView.get(),
                                static_cast<UINT>(nextFrameSequence),
                                1,
                                &stream
                            ));
                            context->CopyResource(
                                freeSlot->texture.get(),
                                freeSlot->processTexture.get()
                            );
                        } else {
                            context->CopyResource(freeSlot->texture.get(), source.get());
                        }
                        context->End(freeSlot->completion.get());
                        freeSlot->sequence = nextFrameSequence++;
                        freeSlot->pending = true;
                    }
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
            uint64_t lastReadbackDropCount = 0;
            uint64_t lastPublishedSequence = 0;
            while (WaitForSingleObject(g_stopEvent, 0) == WAIT_TIMEOUT) {
                // Poll completion events without waiting for the GPU. Only map a
                // staging texture after its copy has completed; DO_NOT_WAIT keeps
                // the CPU side from stalling if the driver has not made it visible.
                {
                    std::lock_guard<std::mutex> contextLock(d3dContextMutex);
                    bool submittedCommandsThisPoll = false;
                    for (auto& slot : readbackSlots) {
                        if (!slot.pending) continue;

                        BOOL completed = FALSE;
                        // The first pending query in each polling pass is allowed
                        // to flush queued GPU commands. Subsequent slots avoid
                        // repeating that cost. Using DONOTFLUSH for every query
                        // can strand commands in the driver's buffer indefinitely.
                        const UINT queryFlags = submittedCommandsThisPoll
                            ? D3D11_ASYNC_GETDATA_DONOTFLUSH
                            : 0;
                        const HRESULT queryResult = context->GetData(
                            slot.completion.get(),
                            &completed,
                            sizeof(completed),
                            queryFlags
                        );
                        submittedCommandsThisPoll = true;
                        if (FAILED(queryResult)) {
                            captureError.store(29);
                            SetEvent(g_stopEvent);
                            break;
                        }
                        if (queryResult != S_OK || !completed) continue;

                        D3D11_MAPPED_SUBRESOURCE mapped{};
                        const HRESULT mapResult = context->Map(
                            slot.texture.get(),
                            0,
                            D3D11_MAP_READ,
                            D3D11_MAP_FLAG_DO_NOT_WAIT,
                            &mapped
                        );
                        if (mapResult == DXGI_ERROR_WAS_STILL_DRAWING) continue;
                        if (FAILED(mapResult)) {
                            captureError.store(30);
                            SetEvent(g_stopEvent);
                            break;
                        }

                        if (slot.sequence > lastPublishedSequence) {
                            {
                                std::lock_guard<std::mutex> frameLock(frameMutex);
                                auto* sourceBytes = static_cast<const uint8_t*>(mapped.pData);
                                const size_t rowBytes = static_cast<size_t>(options.outputWidth) * 4U;
                                for (int row = 0; row < options.outputHeight; ++row) {
                                    std::memcpy(
                                        latestFrame.data() + static_cast<size_t>(row) * rowBytes,
                                        sourceBytes + static_cast<size_t>(row) * mapped.RowPitch,
                                        rowBytes
                                    );
                                }
                                hasFrame = true;
                                hasNewFrame = true;
                            }
                            lastPublishedSequence = slot.sequence;
                            capturedFrameCount.fetch_add(1, std::memory_order_relaxed);
                        }

                        context->Unmap(slot.texture.get(), 0);
                        slot.pending = false;
                    }
                }
                if (captureError.load(std::memory_order_relaxed) != 0) break;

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
                    const uint64_t currentReadbackDrops =
                        readbackQueueDrops.load(std::memory_order_relaxed);
                    std::cerr << "captured_fps=" << std::fixed << std::setprecision(2)
                        << capturedFps << "\n";
                    std::cerr << "readback_drops="
                        << (currentReadbackDrops - lastReadbackDropCount) << "\n";
                    std::cerr.flush();
                    lastCaptureCount = currentCaptureCount;
                    lastReadbackDropCount = currentReadbackDrops;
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
