#define COBJMACROS
#include <windows.h>
#include <d3d11.h>
#include <dxgi.h>
#include <stdio.h>

int main(void) {
#if defined(_M_IX86) || defined(__i386__)
    const char *arch = "x86-WOW64";
#elif defined(_M_X64) || defined(__x86_64__)
    const char *arch = "x64-Prism";
#else
    const char *arch = "ARM64";
#endif
    ID3D11Device *dev = NULL;
    ID3D11DeviceContext *ctx = NULL;
    D3D_FEATURE_LEVEL fl = 0;
    D3D_FEATURE_LEVEL fls[] = { D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0, D3D_FEATURE_LEVEL_10_1, D3D_FEATURE_LEVEL_10_0 };
    HRESULT hr = D3D11CreateDevice(NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, 0, fls, 4, D3D11_SDK_VERSION, &dev, &fl, &ctx);
    if (FAILED(hr) || !dev) {
        printf("PROBE[%s] FAIL D3D11CreateDevice hr=0x%08lx\n", arch, (unsigned long)hr);
        return 1;
    }
    IDXGIDevice *dxgiDev = NULL;
    IDXGIAdapter *adap = NULL;
    DXGI_ADAPTER_DESC desc;
    ZeroMemory(&desc, sizeof(desc));
    if (SUCCEEDED(ID3D11Device_QueryInterface(dev, &IID_IDXGIDevice, (void **)&dxgiDev)) && dxgiDev) {
        if (SUCCEEDED(IDXGIDevice_GetAdapter(dxgiDev, &adap)) && adap) {
            IDXGIAdapter_GetDesc(adap, &desc);
            IDXGIAdapter_Release(adap);
        }
        IDXGIDevice_Release(dxgiDev);
    }
    // Also test CreateTexture2D + CreateRenderTargetView + Clear + Flush!
    D3D11_TEXTURE2D_DESC td = {0};
    td.Width = 256; td.Height = 256; td.MipLevels = 1; td.ArraySize = 1;
    td.Format = DXGI_FORMAT_B8G8R8A8_UNORM; td.SampleDesc.Count = 1;
    td.Usage = D3D11_USAGE_DEFAULT; td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    ID3D11Texture2D *tex = NULL;
    HRESULT thr = ID3D11Device_CreateTexture2D(dev, &td, NULL, &tex);
    ID3D11RenderTargetView *rtv = NULL;
    if (SUCCEEDED(thr) && tex) {
        ID3D11Device_CreateRenderTargetView(dev, (ID3D11Resource *)tex, NULL, &rtv);
        if (rtv) {
            float col[4] = {0.1f, 0.8f, 0.2f, 1.0f};
            ID3D11DeviceContext_ClearRenderTargetView(ctx, rtv, col);
            ID3D11DeviceContext_Flush(ctx);
            ID3D11RenderTargetView_Release(rtv);
        }
        ID3D11Texture2D_Release(tex);
    }
    printf("PROBE[%s] PASS fl=0x%x tex_hr=0x%08lx vendor=0x%04x dev=0x%04x adapter=%ls\n",
           arch, (unsigned)fl, (unsigned long)thr, desc.VendorId, desc.DeviceId, desc.Description);
    ID3D11DeviceContext_Release(ctx);
    ID3D11Device_Release(dev);
    return 0;
}
