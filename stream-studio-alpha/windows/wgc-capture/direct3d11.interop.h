#pragma once

#include <unknwn.h>
#include <inspectable.h>
#include <d3d11.h>
#include <dxgi.h>

// Windows Runtime projection helpers used to bridge a D3D11 device and
// Windows.Graphics.Capture frame surfaces.
extern "C" HRESULT __stdcall CreateDirect3D11DeviceFromDXGIDevice(
    IDXGIDevice* dxgiDevice,
    IInspectable** graphicsDevice
);

struct __declspec(uuid("A9B3D012-3DF2-4EE3-B8D1-8695F457D3C1"))
IDirect3DDxgiInterfaceAccess : IUnknown {
    virtual HRESULT __stdcall GetInterface(REFIID id, void** object) = 0;
};
