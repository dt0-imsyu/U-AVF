#define COBJMACROS
#include <windows.h>
#include <d3d11.h>
#include <dxgi1_2.h>
#include <stdio.h>

static LRESULT CALLBACK wp(HWND h, UINT m, WPARAM w, LPARAM l) {
    if (m == WM_DESTROY) { PostQuitMessage(0); return 0; }
    return DefWindowProcA(h, m, w, l);
}

static void run_win(const char *title, int x, int y, DXGI_SWAP_EFFECT eff, DXGI_FORMAT fmt, float r, float g, float b) {
    WNDCLASSA wc = {0};
    wc.lpfnWndProc = wp;
    wc.hInstance = GetModuleHandleA(NULL);
    wc.lpszClassName = title;
    RegisterClassA(&wc);
    HWND hwnd = CreateWindowA(title, title, WS_OVERLAPPEDWINDOW | WS_VISIBLE,
                              x, y, 420, 320, NULL, NULL, wc.hInstance, NULL);
    DXGI_SWAP_CHAIN_DESC sd = {0};
    sd.BufferCount = 2;
    sd.BufferDesc.Width = 400;
    sd.BufferDesc.Height = 300;
    sd.BufferDesc.Format = fmt;
    sd.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    sd.OutputWindow = hwnd;
    sd.SampleDesc.Count = 1;
    sd.Windowed = TRUE;
    sd.SwapEffect = eff;
    ID3D11Device *dev = NULL; ID3D11DeviceContext *ctx = NULL; IDXGISwapChain *sc = NULL;
    D3D_FEATURE_LEVEL fl = 0;
    D3D_FEATURE_LEVEL fls[] = { D3D_FEATURE_LEVEL_11_0 };
    HRESULT hr = D3D11CreateDeviceAndSwapChain(NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, 0,
                                               fls, 1, D3D11_SDK_VERSION, &sd, &sc, &dev, &fl, &ctx);
    printf("%s create hr=0x%08lx\n", title, (unsigned long)hr);
    if (FAILED(hr)) return;
    ID3D11Texture2D *bb = NULL;
    IDXGISwapChain_GetBuffer(sc, 0, &IID_ID3D11Texture2D, (void **)&bb);
    ID3D11RenderTargetView *rtv = NULL;
    ID3D11Device_CreateRenderTargetView(dev, (ID3D11Resource *)bb, NULL, &rtv);
    float col[4] = { r, g, b, 1.0f };
    for (int i = 0; i < 60; i++) {
        MSG msg;
        while (PeekMessageA(&msg, NULL, 0, 0, PM_REMOVE)) { TranslateMessage(&msg); DispatchMessageA(&msg); }
        ID3D11DeviceContext_ClearRenderTargetView(ctx, rtv, col);
        IDXGISwapChain_Present(sc, 1, 0);
        Sleep(40);
    }
    ID3D11RenderTargetView_Release(rtv);
    ID3D11Texture2D_Release(bb);
    IDXGISwapChain_Release(sc);
    ID3D11DeviceContext_Release(ctx);
    ID3D11Device_Release(dev);
    DestroyWindow(hwnd);
}

int main(void) {
    run_win("X86_DISCARD_RGBA", 100, 100, DXGI_SWAP_EFFECT_DISCARD, DXGI_FORMAT_R8G8B8A8_UNORM, 0.0f, 1.0f, 0.0f);
    run_win("X86_FLIP_RGBA", 560, 100, DXGI_SWAP_EFFECT_FLIP_DISCARD, DXGI_FORMAT_R8G8B8A8_UNORM, 0.0f, 0.4f, 1.0f);
    return 0;
}
