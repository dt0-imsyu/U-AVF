#define COBJMACROS
#include <windows.h>
#include <d3d11.h>
#include <dxgi1_2.h>
#include <stdio.h>

static LRESULT CALLBACK wp(HWND h, UINT m, WPARAM w, LPARAM l) {
    if (m == WM_DESTROY) { PostQuitMessage(0); return 0; }
    return DefWindowProcA(h, m, w, l);
}

typedef struct {
    HWND hwnd; ID3D11Device *dev; ID3D11DeviceContext *ctx;
    IDXGISwapChain *sc; ID3D11RenderTargetView *rtv;
    float col[4];
} WinCtx;

static void make_win(WinCtx *c, const char *title, int x, int y, DXGI_SWAP_EFFECT eff, float r, float g, float b) {
    WNDCLASSA wc = {0};
    wc.lpfnWndProc = wp; wc.hInstance = GetModuleHandleA(NULL); wc.lpszClassName = title;
    RegisterClassA(&wc);
    c->hwnd = CreateWindowA(title, title, WS_OVERLAPPEDWINDOW | WS_VISIBLE, x, y, 420, 320, NULL, NULL, wc.hInstance, NULL);
    DXGI_SWAP_CHAIN_DESC sd = {0};
    sd.BufferCount = 2; sd.BufferDesc.Width = 400; sd.BufferDesc.Height = 300;
    sd.BufferDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
    sd.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    sd.OutputWindow = c->hwnd; sd.SampleDesc.Count = 1; sd.Windowed = TRUE; sd.SwapEffect = eff;
    D3D_FEATURE_LEVEL fl = 0, fls[] = { D3D_FEATURE_LEVEL_11_0 };
    HRESULT hr = D3D11CreateDeviceAndSwapChain(NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, 0,
                                               fls, 1, D3D11_SDK_VERSION, &sd, &c->sc, &c->dev, &fl, &c->ctx);
    printf("%s hr=0x%08lx\n", title, (unsigned long)hr);
    if (SUCCEEDED(hr)) {
        ID3D11Texture2D *bb = NULL;
        IDXGISwapChain_GetBuffer(c->sc, 0, &IID_ID3D11Texture2D, (void **)&bb);
        ID3D11Device_CreateRenderTargetView(c->dev, (ID3D11Resource *)bb, NULL, &c->rtv);
        ID3D11Texture2D_Release(bb);
    }
    c->col[0] = r; c->col[1] = g; c->col[2] = b; c->col[3] = 1.0f;
}

int main(void) {
#if defined(_M_IX86) || defined(__i386__)
    const char *a = "X86";
#else
    const char *a = "ARM64";
#endif
    char t1[64], t2[64];
    snprintf(t1, sizeof(t1), "%s_DISCARD_GREEN", a);
    snprintf(t2, sizeof(t2), "%s_FLIP_BLUE", a);
    WinCtx w1 = {0}, w2 = {0};
    make_win(&w1, t1, 100, 120, DXGI_SWAP_EFFECT_DISCARD, 0.0f, 1.0f, 0.0f);
    make_win(&w2, t2, 560, 120, DXGI_SWAP_EFFECT_FLIP_DISCARD, 0.0f, 0.4f, 1.0f);
    for (int i = 0; i < 60; i++) {
        MSG msg;
        while (PeekMessageA(&msg, NULL, 0, 0, PM_REMOVE)) { TranslateMessage(&msg); DispatchMessageA(&msg); }
        if (w1.sc) { ID3D11DeviceContext_ClearRenderTargetView(w1.ctx, w1.rtv, w1.col); IDXGISwapChain_Present(w1.sc, 1, 0); }
        if (w2.sc) { ID3D11DeviceContext_ClearRenderTargetView(w2.ctx, w2.rtv, w2.col); IDXGISwapChain_Present(w2.sc, 1, 0); }
        Sleep(40);
    }
    return 0;
}
