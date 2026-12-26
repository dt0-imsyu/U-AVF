/* SPDX-License-Identifier: LicenseRef-UAVF-1.0 */
#define WIN32_LEAN_AND_MEAN
#define COBJMACROS
#include <windows.h>
#include <d3d11_4.h>
#include <d3dcompiler.h>
#include <stdint.h>
#include <stdio.h>
#include <wchar.h>

static void fail(UINT line, const char *check, HRESULT hr)
{
    fprintf(stderr, "FAIL line=%u hr=%08lx %s\n", line, (unsigned long)hr, check);
    ExitProcess(1);
}

#define CHECK(expr) do { if (!(expr)) fail(__LINE__, #expr, E_FAIL); } while (0)
#define OK(call) do { HRESULT hr_ = (call); if (hr_ != S_OK) fail(__LINE__, #call, hr_); } while (0)

enum { SURFACE_EDGE = 8, TIMEOUT = 7000 };
static const float shared_color[4] = {0.25f, 0.5f, 0.75f, 0.5f};
static const float border_color[4] = {0.75f, 0.25f, 0.5f, 1.0f};
static const uint8_t shared_pixel[4] = {64, 128, 191, 128};
static const uint8_t border_pixel[4] = {191, 64, 128, 255};

static ID3D11Texture2D *surface(ID3D11Device *device, BOOL shared, BOOL staging)
{
    D3D11_TEXTURE2D_DESC desc = {
        .Width = SURFACE_EDGE, .Height = SURFACE_EDGE, .MipLevels = 1, .ArraySize = 1,
        .Format = DXGI_FORMAT_R8G8B8A8_UNORM, .SampleDesc = { .Count = 1 },
        .Usage = staging ? D3D11_USAGE_STAGING : D3D11_USAGE_DEFAULT,
        .BindFlags = staging ? 0 : D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE,
        .CPUAccessFlags = staging ? D3D11_CPU_ACCESS_READ : 0,
        .MiscFlags = shared ? D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX : 0,
    };
    ID3D11Texture2D *texture = NULL;
    OK(ID3D11Device_CreateTexture2D(device, &desc, NULL, &texture));
    return texture;
}

static void clear_surface(ID3D11Device *device, ID3D11DeviceContext *context,
                          ID3D11Texture2D *texture, const float color[4])
{
    ID3D11RenderTargetView *view = NULL;
    OK(ID3D11Device_CreateRenderTargetView(device, (ID3D11Resource *)texture, NULL, &view));
    ID3D11DeviceContext_ClearRenderTargetView(context, view, color);
    ID3D11RenderTargetView_Release(view);
}

static void wait_gpu(ID3D11Device *device, ID3D11DeviceContext *context)
{
    ID3D11Device5 *device5 = NULL;
    ID3D11DeviceContext4 *context4 = NULL;
    ID3D11Fence *fence = NULL;
    OK(ID3D11Device_QueryInterface(device, &IID_ID3D11Device5, (void **)&device5));
    OK(ID3D11DeviceContext_QueryInterface(context, &IID_ID3D11DeviceContext4, (void **)&context4));
    OK(ID3D11Device5_CreateFence(device5, 0, D3D11_FENCE_FLAG_NONE, &IID_ID3D11Fence, (void **)&fence));
    HANDLE reached = CreateEventW(NULL, FALSE, FALSE, NULL);
    CHECK(reached && ID3D11Fence_GetCompletedValue(fence) == 0);
    OK(ID3D11DeviceContext4_Signal(context4, fence, 1));
    OK(ID3D11Fence_SetEventOnCompletion(fence, 1, reached));
    ID3D11DeviceContext_Flush(context);
    CHECK(WaitForSingleObject(reached, TIMEOUT) == WAIT_OBJECT_0);
    CHECK(ID3D11Fence_GetCompletedValue(fence) == 1);
    CloseHandle(reached);
    ID3D11Fence_Release(fence);
    ID3D11DeviceContext4_Release(context4);
    ID3D11Device5_Release(device5);
}

static void check_alpha_blend(ID3D11Device *device, ID3D11DeviceContext *context)
{
    static const char shader[] =
        "float4 vertex(uint id : SV_VertexID) : SV_Position {"
        "  return float4(id == 1 ? 3 : -1, id == 2 ? -3 : 1, 0, 1);"
        "}"
        "float4 pixel() : SV_Target { return float4(0.25, 0.5, 0.75, 0.5); }";
    ID3DBlob *vs = NULL, *ps = NULL;
    OK(D3DCompile(shader, sizeof(shader) - 1, NULL, NULL, NULL, "vertex", "vs_4_0", 0, 0, &vs, NULL));
    OK(D3DCompile(shader, sizeof(shader) - 1, NULL, NULL, NULL, "pixel", "ps_4_0", 0, 0, &ps, NULL));
    ID3D11VertexShader *vertex = NULL;
    ID3D11PixelShader *pixel = NULL;
    OK(ID3D11Device_CreateVertexShader(device, ID3D10Blob_GetBufferPointer(vs), ID3D10Blob_GetBufferSize(vs),
                                      NULL, &vertex));
    OK(ID3D11Device_CreatePixelShader(device, ID3D10Blob_GetBufferPointer(ps), ID3D10Blob_GetBufferSize(ps),
                                     NULL, &pixel));
    ID3D10Blob_Release(vs);
    ID3D10Blob_Release(ps);

    ID3D11Texture2D *destination = surface(device, FALSE, FALSE);
    ID3D11Texture2D *staging = surface(device, FALSE, TRUE);
    ID3D11RenderTargetView *target = NULL;
    OK(ID3D11Device_CreateRenderTargetView(device, (ID3D11Resource *)destination, NULL, &target));
    const float background[4] = {0.75f, 0.25f, 0.5f, 0.25f};
    ID3D11DeviceContext_ClearRenderTargetView(context, target, background);
    const D3D11_BLEND_DESC blend = { .RenderTarget = {{
        .BlendEnable = TRUE,
        .SrcBlend = D3D11_BLEND_SRC_ALPHA, .DestBlend = D3D11_BLEND_INV_SRC_ALPHA,
        .BlendOp = D3D11_BLEND_OP_ADD, .SrcBlendAlpha = D3D11_BLEND_ONE,
        .DestBlendAlpha = D3D11_BLEND_INV_SRC_ALPHA, .BlendOpAlpha = D3D11_BLEND_OP_ADD,
        .RenderTargetWriteMask = D3D11_COLOR_WRITE_ENABLE_ALL,
    }} };
    ID3D11BlendState *state = NULL;
    OK(ID3D11Device_CreateBlendState(device, &blend, &state));
    const D3D11_VIEWPORT viewport = {0, 0, SURFACE_EDGE, SURFACE_EDGE, 0, 1};
    ID3D11DeviceContext_RSSetViewports(context, 1, &viewport);
    ID3D11DeviceContext_IASetPrimitiveTopology(context, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    ID3D11DeviceContext_VSSetShader(context, vertex, NULL, 0);
    ID3D11DeviceContext_PSSetShader(context, pixel, NULL, 0);
    ID3D11DeviceContext_OMSetRenderTargets(context, 1, &target, NULL);
    ID3D11DeviceContext_OMSetBlendState(context, state, NULL, UINT32_MAX);
    ID3D11DeviceContext_Draw(context, 3, 0);
    ID3D11DeviceContext_OMSetRenderTargets(context, 0, NULL, NULL);
    ID3D11DeviceContext_CopyResource(context, (ID3D11Resource *)staging, (ID3D11Resource *)destination);
    wait_gpu(device, context);

    D3D11_MAPPED_SUBRESOURCE mapped;
    OK(ID3D11DeviceContext_Map(context, (ID3D11Resource *)staging, 0, D3D11_MAP_READ, 0, &mapped));
    CHECK(mapped.pData && mapped.RowPitch >= SURFACE_EDGE * 4);
    const uint8_t expected[] = {128, 96, 159, 159};
    for (unsigned y = 0; y < SURFACE_EDGE; ++y) {
        const uint8_t *row = (const uint8_t *)mapped.pData + y * mapped.RowPitch;
        for (unsigned x = 0; x < SURFACE_EDGE; ++x) {
            for (unsigned c = 0; c < ARRAYSIZE(expected); ++c) {
                int delta = (int)row[x * 4 + c] - expected[c];
                if (delta < -1 || delta > 1) {
                    fprintf(stderr, "blend pixel (%u,%u) channel=%u expected=%u actual=%u\n",
                            x, y, c, expected[c], row[x * 4 + c]);
                    fail(__LINE__, "Shader alpha blend readback", E_FAIL);
                }
            }
        }
    }
    ID3D11DeviceContext_Unmap(context, (ID3D11Resource *)staging, 0);
    ID3D11DeviceContext_ClearState(context);
    ID3D11BlendState_Release(state);
    ID3D11VertexShader_Release(vertex);
    ID3D11PixelShader_Release(pixel);
    ID3D11RenderTargetView_Release(target);
    ID3D11Texture2D_Release(staging);
    ID3D11Texture2D_Release(destination);
    puts("D3D11_SHADER_ALPHA_BLEND=PASS pixels=64");
}

static void consume(ID3D11Device *device, ID3D11DeviceContext *context, HANDLE share)
{
    ID3D11Texture2D *texture = NULL;
    IDXGIKeyedMutex *mutex = NULL;
    OK(ID3D11Device_OpenSharedResource(device, share, &IID_ID3D11Texture2D, (void **)&texture));
    CHECK(texture);
    D3D11_TEXTURE2D_DESC desc;
    ID3D11Texture2D_GetDesc(texture, &desc);
    CHECK(desc.Width == SURFACE_EDGE && desc.Height == SURFACE_EDGE && desc.Format == DXGI_FORMAT_R8G8B8A8_UNORM);
    OK(ID3D11Texture2D_QueryInterface(texture, &IID_IDXGIKeyedMutex, (void **)&mutex));
    CHECK(IDXGIKeyedMutex_AcquireSync(mutex, 1, 0) == WAIT_TIMEOUT);
    OK(IDXGIKeyedMutex_AcquireSync(mutex, 7, TIMEOUT));

    ID3D11Texture2D *destination = surface(device, FALSE, FALSE);
    ID3D11Texture2D *staging = surface(device, FALSE, TRUE);
    clear_surface(device, context, destination, border_color);
    const D3D11_BOX src = {1, 2, 0, 5, 6, 1};
    ID3D11DeviceContext_CopySubresourceRegion(context, (ID3D11Resource *)destination, 0, 2, 1, 0,
                                              (ID3D11Resource *)texture, 0, &src);
    ID3D11DeviceContext_CopyResource(context, (ID3D11Resource *)staging, (ID3D11Resource *)destination);
    wait_gpu(device, context);

    D3D11_MAPPED_SUBRESOURCE mapped;
    OK(ID3D11DeviceContext_Map(context, (ID3D11Resource *)staging, 0, D3D11_MAP_READ, 0, &mapped));
    CHECK(mapped.pData && mapped.RowPitch >= SURFACE_EDGE * 4);
    for (unsigned y = 0; y < SURFACE_EDGE; ++y) {
        const uint8_t *row = (const uint8_t *)mapped.pData + y * mapped.RowPitch;
        for (unsigned x = 0; x < SURFACE_EDGE; ++x) {
            const uint8_t *expected = x >= 2 && x < 6 && y >= 1 && y < 5 ? shared_pixel : border_pixel;
            for (unsigned channel = 0; channel < 4; ++channel) {
                int delta = (int)row[x * 4 + channel] - expected[channel];
                if (delta < -1 || delta > 1) {
                    fprintf(stderr, "pixel (%u,%u) channel=%u expected=%u actual=%u\n",
                            x, y, channel, expected[channel], row[x * 4 + channel]);
                    fail(__LINE__, "GPU subrectangle and alpha readback", E_FAIL);
                }
            }
        }
    }
    ID3D11DeviceContext_Unmap(context, (ID3D11Resource *)staging, 0);
    OK(IDXGIKeyedMutex_ReleaseSync(mutex, 11));
    ID3D11Texture2D_Release(staging);
    ID3D11Texture2D_Release(destination);
    IDXGIKeyedMutex_Release(mutex);
    ID3D11Texture2D_Release(texture);
    puts("D3D11_SHARED_SURFACE_PIXELS=PASS copied=16 border=48");
}

static void publish(ID3D11Device *device, ID3D11DeviceContext *context, const wchar_t *library)
{
    ID3D11Texture2D *texture = surface(device, TRUE, FALSE);
    IDXGIKeyedMutex *mutex = NULL;
    IDXGIResource *resource = NULL;
    HANDLE share = NULL;
    OK(ID3D11Texture2D_QueryInterface(texture, &IID_IDXGIKeyedMutex, (void **)&mutex));
    OK(ID3D11Texture2D_QueryInterface(texture, &IID_IDXGIResource, (void **)&resource));
    OK(IDXGIResource_GetSharedHandle(resource, &share));
    CHECK(share && share != INVALID_HANDLE_VALUE);
    OK(IDXGIKeyedMutex_AcquireSync(mutex, 0, TIMEOUT));
    clear_surface(device, context, texture, shared_color);
    OK(IDXGIKeyedMutex_ReleaseSync(mutex, 7));

    wchar_t self[MAX_PATH], command[2 * MAX_PATH + 60];
    DWORD length = GetModuleFileNameW(NULL, self, ARRAYSIZE(self));
    CHECK(length && length < ARRAYSIZE(self));
    int chars = swprintf(command, ARRAYSIZE(command), L"\"%ls\" \"%ls\" %llu",
                         self, library, (unsigned long long)(uintptr_t)share);
    CHECK(chars > 0 && chars < (int)ARRAYSIZE(command));
    STARTUPINFOW startup = { .cb = sizeof(startup) };
    PROCESS_INFORMATION child;
    CHECK(CreateProcessW(self, command, NULL, NULL, FALSE, 0, NULL, NULL, &startup, &child));
    CloseHandle(child.hThread);
    const DWORD result = WaitForSingleObject(child.hProcess, 3 * TIMEOUT);
    if (result == WAIT_TIMEOUT) TerminateProcess(child.hProcess, 1);
    DWORD exit_code;
    CHECK(result == WAIT_OBJECT_0 && GetExitCodeProcess(child.hProcess, &exit_code) && exit_code == 0);
    CloseHandle(child.hProcess);
    OK(IDXGIKeyedMutex_AcquireSync(mutex, 11, TIMEOUT));
    OK(IDXGIKeyedMutex_ReleaseSync(mutex, 0));
    IDXGIResource_Release(resource);
    IDXGIKeyedMutex_Release(mutex);
    ID3D11Texture2D_Release(texture);
    puts("D3D11_CROSS_PROCESS_KEYED_MUTEX_AND_FENCE=PASS");
}

int wmain(int argc, wchar_t **argv)
{
    if (argc != 2 && argc != 3) {
        fputs("Usage: uavf-d3d11-surface-probe.exe <candidate-dxvk_d3d11.dll>\n", stderr);
        return 2;
    }
    wchar_t library[MAX_PATH];
    DWORD length = GetFullPathNameW(argv[1], ARRAYSIZE(library), library, NULL);
    CHECK(length && length < ARRAYSIZE(library));
    HMODULE module = LoadLibraryExW(library, NULL, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    CHECK(module);
    PFN_D3D11_CREATE_DEVICE create = (void *)GetProcAddress(module, "D3D11CreateDevice");
    CHECK(create);
    ID3D11Device *device = NULL;
    ID3D11DeviceContext *context = NULL;
    OK(create(NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, 0, NULL, 0, D3D11_SDK_VERSION, &device, NULL, &context));
    if (argc == 3) {
        wchar_t *end;
        unsigned long long id = wcstoull(argv[2], &end, 10);
        CHECK(id && id <= UINT32_MAX && !*end);
        consume(device, context, (HANDLE)(uintptr_t)id);
    } else {
        check_alpha_blend(device, context);
        publish(device, context, library);
    }
    ID3D11DeviceContext_Release(context);
    ID3D11Device_Release(device);
    FreeLibrary(module);
    return 0;
}
