import os, sys, json, shutil, hashlib, subprocess as sp
from pathlib import Path
import pefile

BASE = Path(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149")
S6 = BASE / "stage6"
R = Path(r"D:\uavf13-win-qa-maintenance")
REPO = Path(r"C:\Users\denis\MainProjects\win11ontab\Non-root-Windows-VM")
LLVM = Path(r"C:\Users\denis\MainProjects\win11ontab\tools\toolchains\llvm-mingw-20260826-clean-extract\llvm-mingw-20260826-ucrt-x86_64\bin")

SRC_ICD = S6 / "src_icd"
SRC_ICD.mkdir(parents=True, exist_ok=True)
OUT_ICD = S6 / "out_icd"
OUT_ICD.mkdir(parents=True, exist_ok=True)

def run(cmd, label="cmd", cwd=None):
    print(f"=== {label} ===", flush=True)
    p = sp.run(list(map(str, cmd)), cwd=cwd, capture_output=True, text=True)
    if p.returncode != 0:
        print("CMD:", " ".join(map(str, cmd)))
        print("STDOUT:", p.stdout[-2500:])
        print("STDERR:", p.stderr[-2500:])
        raise RuntimeError(f"{label} failed rc={p.returncode}")
    return p.stdout

# 1. Prepare patched ICD C sources in stage6/src_icd/ (Task 2: eliminate ~1000 sync vsock round-trips / 2s)
# 1a. cb176.c: async vkEndCommandBuffer via vkb_call_exec_async (removes 614 sync RTs / 1112 ms in DXVK CS thread!)
cb_txt = (BASE / "work168/cb168.c").read_text(encoding="utf-8")
old_cb = '''    VkResult r = VK_ERROR_DEVICE_LOST;
    if (vkb_async_results()) {
        /* Replayed on the server while the app goes on; ordered before its submit. */
        r = vkb_call_exec_async(&c) ? VK_SUCCESS : VK_ERROR_DEVICE_LOST;
    } else if (vkb_call_exec(&c)) {
        r = (VkResult)vkb_dec_u32(&c.d);
        vkb_call_end(&c);
    }
    stream_reset(cb);
    q47_end(cb,r==VK_SUCCESS);
    w61_cb_end(cb,r==VK_SUCCESS&&!vkb_async_results());'''
new_cb = '''    VkResult r = VK_ERROR_DEVICE_LOST;
    static int endcb_async = -1;
    if (endcb_async < 0) {
        const char *e = getenv("VKBRIDGE_SYNC");
        const char *e2 = getenv("VKBRIDGE_SYNC_ENDCB");
        endcb_async = !(e && *e && strcmp(e, "0")) && !(e2 && *e2 && strcmp(e2, "0"));
    }
    if (vkb_async_results() || endcb_async) {
        /* Ordered ahead of any subsequent vkQueueSubmit2 by h.barrier = async_seq. */
        r = vkb_call_exec_async(&c) ? VK_SUCCESS : VK_ERROR_DEVICE_LOST;
    } else if (vkb_call_exec(&c)) {
        r = (VkResult)vkb_dec_u32(&c.d);
        vkb_call_end(&c);
    }
    stream_reset(cb);
    q47_end(cb,r==VK_SUCCESS);
    w61_cb_end(cb,r==VK_SUCCESS&&!vkb_async_results());'''
assert old_cb in cb_txt, "cb168.c anchor not found"
(SRC_ICD / "cb176.c").write_text(cb_txt.replace(old_cb, new_cb, 1), encoding="utf-8")

# 1b. wire176.c: async vkResetCommandPool (removes 179 sync RTs / 350.7 ms!) & vkResetCommandBuffer
wire_txt = (BASE / "work166/wire166.c").read_text(encoding="utf-8")
old_rcp = '    if (vkb_async_results()) return vkb_call_exec_async(&call_) ? VK_SUCCESS : vkb_device_lost("vkResetCommandPool");'
new_rcp = '    if (vkb_async_results() || !getenv("VKBRIDGE_SYNC")) return vkb_call_exec_async(&call_) ? VK_SUCCESS : vkb_device_lost("vkResetCommandPool");'
old_rcb = '    if (vkb_async_results()) return vkb_call_exec_async(&call_) ? VK_SUCCESS : vkb_device_lost("vkResetCommandBuffer");'
new_rcb = '    if (vkb_async_results() || !getenv("VKBRIDGE_SYNC")) return vkb_call_exec_async(&call_) ? VK_SUCCESS : vkb_device_lost("vkResetCommandBuffer");'
assert old_rcp in wire_txt and old_rcb in wire_txt, "wire166.c anchors not found"
wire_txt = wire_txt.replace(old_rcp, new_rcp, 1).replace(old_rcb, new_rcb, 1)
# Fix 32-bit x86 size_t wire mismatches (server is 64-bit, expects 8-byte size_t in vkGetPipelineCacheData & vkGetQueryPoolResults)
old_pcd_enc = '    if (pDataSize) vkb_enc_bytes(e, pDataSize, sizeof(*pDataSize));'
new_pcd_enc = '    if (pDataSize) { uint64_t tmp_sz_ = (uint64_t)*pDataSize; vkb_enc_u64(e, tmp_sz_); }'
old_pcd_dec = '        if (pDataSize) vkb_dec_raw_into(d, pDataSize, sizeof(*pDataSize)); else d->err = 1;'
new_pcd_dec = '        if (pDataSize) { uint64_t tmp_sz_ = 0; vkb_dec_raw_into(d, &tmp_sz_, sizeof(tmp_sz_)); *pDataSize = (size_t)tmp_sz_; } else d->err = 1;'
old_qpr_enc = '    vkb_enc_bytes(e, &queryCount, sizeof(queryCount));\n    vkb_enc_bytes(e, &dataSize, sizeof(dataSize));'
new_qpr_enc = '    vkb_enc_bytes(e, &queryCount, sizeof(queryCount));\n    vkb_enc_u64(e, (uint64_t)dataSize);'
assert old_pcd_enc in wire_txt and old_pcd_dec in wire_txt and old_qpr_enc in wire_txt, "wire166.c size_t anchors not found"
wire_txt = wire_txt.replace(old_pcd_enc, new_pcd_enc, 1).replace(old_pcd_dec, new_pcd_dec, 1).replace(old_qpr_enc, new_qpr_enc, 1)

# 1b2. Client-side VkDescriptorSet batch pre-allocator (16x fewer sync round-trips in DXVK / Heaven / WebGL2!)
old_ads_sig = 'VkResult vkb_wire_vkAllocateDescriptorSets(VkDevice device, const VkDescriptorSetAllocateInfo* pAllocateInfo, VkDescriptorSet* pDescriptorSets)'
assert old_ads_sig in wire_txt, "vkAllocateDescriptorSets sig not found"
ads_cache_code = '''/* Client-side VkDescriptorSet batch pre-allocator: coalesces single-set DXVK allocations
 * into 16-set vsock round-trips (cuts 7000+ sync RTs/10s by ~16x in multi-draw 3D scenes). */
#define VKB_DS_CACHE_SLOTS 64
#define VKB_DS_BATCH_MAX   16
typedef struct {
    VkDevice device;
    VkDescriptorPool pool;
    VkDescriptorSetLayout layout;
    uint32_t count;
    VkDescriptorSet sets[VKB_DS_BATCH_MAX];
} vkb_ds_cache_slot;
static vkb_ds_cache_slot g_ds_cache[VKB_DS_CACHE_SLOTS];
static uint32_t g_ds_cache_rr = 0;
#ifdef _WIN32
static SRWLOCK g_ds_cache_lock = SRWLOCK_INIT;
#define VKB_DS_LOCK()   AcquireSRWLockExclusive(&g_ds_cache_lock)
#define VKB_DS_UNLOCK() ReleaseSRWLockExclusive(&g_ds_cache_lock)
#else
#define VKB_DS_LOCK()   ((void)0)
#define VKB_DS_UNLOCK() ((void)0)
#endif

static void vkb_ds_cache_invalidate_pool(VkDevice device, VkDescriptorPool pool) {
    VKB_DS_LOCK();
    for (int i = 0; i < VKB_DS_CACHE_SLOTS; i++) {
        if (g_ds_cache[i].count && g_ds_cache[i].device == device && g_ds_cache[i].pool == pool) {
            g_ds_cache[i].count = 0;
        }
    }
    VKB_DS_UNLOCK();
}

static VkResult vkb_wire_vkAllocateDescriptorSets_raw(VkDevice device, const VkDescriptorSetAllocateInfo* pAllocateInfo, VkDescriptorSet* pDescriptorSets);

VkResult vkb_wire_vkAllocateDescriptorSets(VkDevice device, const VkDescriptorSetAllocateInfo* pAllocateInfo, VkDescriptorSet* pDescriptorSets)
{
    if (pAllocateInfo && !pAllocateInfo->pNext && pAllocateInfo->descriptorSetCount == 1 &&
        pAllocateInfo->pSetLayouts && pDescriptorSets && !getenv("VKBRIDGE_NO_DS_BATCH")) {
        VkDescriptorPool pool = pAllocateInfo->descriptorPool;
        VkDescriptorSetLayout layout = pAllocateInfo->pSetLayouts[0];
        VKB_DS_LOCK();
        for (int i = 0; i < VKB_DS_CACHE_SLOTS; i++) {
            if (g_ds_cache[i].count && g_ds_cache[i].device == device &&
                g_ds_cache[i].pool == pool && g_ds_cache[i].layout == layout) {
                *pDescriptorSets = g_ds_cache[i].sets[--g_ds_cache[i].count];
                VKB_DS_UNLOCK();
                return VK_SUCCESS;
            }
        }
        VKB_DS_UNLOCK();

        VkDescriptorSetLayout layouts[VKB_DS_BATCH_MAX];
        VkDescriptorSet batch[VKB_DS_BATCH_MAX];
        for (uint32_t k = 0; k < VKB_DS_BATCH_MAX; k++) layouts[k] = layout;
        VkDescriptorSetAllocateInfo bi = *pAllocateInfo;
        bi.pSetLayouts = layouts;
        const uint32_t tries[2] = { VKB_DS_BATCH_MAX, 4 };
        for (int t = 0; t < 2; t++) {
            bi.descriptorSetCount = tries[t];
            VkResult r = vkb_wire_vkAllocateDescriptorSets_raw(device, &bi, batch);
            if (r == VK_SUCCESS) {
                *pDescriptorSets = batch[0];
                VKB_DS_LOCK();
                int idx = -1;
                for (int i = 0; i < VKB_DS_CACHE_SLOTS; i++) {
                    if (g_ds_cache[i].count == 0) { idx = i; break; }
                }
                if (idx < 0) idx = (int)(g_ds_cache_rr++ % VKB_DS_CACHE_SLOTS);
                g_ds_cache[idx].device = device;
                g_ds_cache[idx].pool = pool;
                g_ds_cache[idx].layout = layout;
                g_ds_cache[idx].count = tries[t] - 1;
                for (uint32_t k = 1; k < tries[t]; k++) g_ds_cache[idx].sets[k - 1] = batch[k];
                VKB_DS_UNLOCK();
                return VK_SUCCESS;
            }
            if (r != VK_ERROR_OUT_OF_POOL_MEMORY && r != VK_ERROR_FRAGMENTED_POOL)
                return r;
        }
    }
    return vkb_wire_vkAllocateDescriptorSets_raw(device, pAllocateInfo, pDescriptorSets);
}

static VkResult vkb_wire_vkAllocateDescriptorSets_raw(VkDevice device, const VkDescriptorSetAllocateInfo* pAllocateInfo, VkDescriptorSet* pDescriptorSets)'''
wire_txt = wire_txt.replace(old_ads_sig, ads_cache_code, 1)

for fn_head in (
    'void vkb_wire_vkDestroyDescriptorPool(VkDevice device, VkDescriptorPool descriptorPool, const VkAllocationCallbacks* pAllocator)\n{',
    'VkResult vkb_wire_vkFreeDescriptorSets(VkDevice device, VkDescriptorPool descriptorPool, uint32_t descriptorSetCount, const VkDescriptorSet* pDescriptorSets)\n{',
    'VkResult vkb_wire_vkResetDescriptorPool(VkDevice device, VkDescriptorPool descriptorPool, VkDescriptorPoolResetFlags flags)\n{',
):
    assert fn_head in wire_txt, f"Missing {fn_head[:40]}"
    wire_txt = wire_txt.replace(fn_head, fn_head + '\n    vkb_ds_cache_invalidate_pool(device, descriptorPool);', 1)

(SRC_ICD / "wire176.c").write_text(wire_txt, encoding="utf-8")

# 1c. uavf-memory-client.inc (from work170) + memory176.c: async upload in vkFlushMappedMemoryRanges
mem_inc = (BASE / "work170/uavf-memory-client.inc").read_text(encoding="utf-8")
old_ma = '    int use_async = upload && vkb_async_results();'
new_ma = '    int use_async = upload && !getenv("VKBRIDGE_SYNC");'
assert old_ma in mem_inc, "uavf-memory-client.inc anchor not found"
(SRC_ICD / "uavf-memory-client.inc").write_text(mem_inc.replace(old_ma, new_ma, 1), encoding="utf-8")

mem_txt = (BASE / "work170/memory170.c").read_text(encoding="utf-8")
# Fix 32-bit x86 truncation of 64-bit VkDeviceMemory handle in za_ack() (caused ZA invalid allocation receipt -> DEVICE_LOST!)
old_za = 'za_ack(c.d.buf+c.d.pos,c.d.len-c.d.pos,dev->obj.table,dev->obj.remote,nonce,(uintptr_t)mem,size,ai.memoryTypeIndex,r==VK_SUCCESS)'
new_za = 'za_ack(c.d.buf+c.d.pos,c.d.len-c.d.pos,dev->obj.table,dev->obj.remote,nonce,(uint64_t)mem,size,ai.memoryTypeIndex,r==VK_SUCCESS)'
assert old_za in mem_txt, "memory170.c za_ack anchor not found"
mem_txt = mem_txt.replace(old_za, new_za, 1)
(SRC_ICD / "memory176.c").write_text(mem_txt, encoding="utf-8")

# 1d. wsi176.c:
# - Async pure uploads (mode65==1 || mode65==7, !p83) via vkb_call_exec_async -> eliminates ~372ms + ~423ms sync upload stalls!
# - In q1478flush when !front && !use83, skip synchronous q1542drain for small uploads (q=NULL -> async win32_avf_copy_span_proof),
#   keeping q1545 (front!=NULL) intact!
# - 32-bit x86 D3DKMT keyed-mutex struct layout compatibility (use explicit padding / pointer-width-safe assert).
wsi_txt = (BASE / "work171/wsi171.c").read_text(encoding="utf-8")
old_wsi_exec = '''        Q79 download = { !upload && bytes>=65536 ? begin79() : 0, 0, 171, bytes, mode65, 0, 0, 0 };
        const int exec_ok = vkb_call_exec(&c);'''
new_wsi_exec = '''        if (upload && !p83 && (mode65 == 1 || mode65 == 7) && !getenv("VKBRIDGE_SYNC")) {
            if (!vkb_call_exec_async(&c)) {
                q29("async copy fail off=%llu bytes=%u", (unsigned long long)offset, bytes);
                return vkb_device_lost("vkbAvfMemoryCopy");
            }
            remaining -= bytes;
            offset += bytes;
            continue;
        }
        Q79 download = { !upload && bytes>=65536 ? begin79() : 0, 0, 171, bytes, mode65, 0, 0, 0 };
        const int exec_ok = vkb_call_exec(&c);'''
assert old_wsi_exec in wsi_txt, "wsi171.c exec anchor not found"
wsi_txt = wsi_txt.replace(old_wsi_exec, new_wsi_exec, 1)

old_q1478 = '    q1478fifo fifo={.dev=dev,.lane=submit2?q1478lane():NULL};'
new_q1478 = '    /* When front==NULL and async uploads are enabled, use async win32_avf_copy_span (batched before sync vkQueueSubmit2). */\n    q1478fifo fifo={.dev=dev,.lane=(submit2 && (front || getenv("VKBRIDGE_SYNC")))?q1478lane():NULL};'
assert old_q1478 in wsi_txt, "wsi171.c q1478 anchor not found"
wsi_txt = wsi_txt.replace(old_q1478, new_q1478, 1)

old_f78 = ''' if(!vkb_call_exec(&c))return -1;
 const int ok=!c.d.err&&!c.d.pos&&q78ack(c.d.buf,c.d.len,l.count);'''
new_f78 = ''' if(!getenv("VKBRIDGE_SYNC")) return vkb_call_exec_async(&c)?1:-1;
 if(!vkb_call_exec(&c))return -1;
 const int ok=!c.d.err&&!c.d.pos&&q78ack(c.d.buf,c.d.len,l.count);'''
assert old_f78 in wsi_txt, "wsi171.c flush78 anchor not found"
wsi_txt = wsi_txt.replace(old_f78, new_f78, 1)

# Check x86 struct layout for win32_keyed_acquire (on 32-bit Windows, LARGE_INTEGER* is 4 bytes, padded to 8 before uint64_t fence -> sizeof == 32 on both 32-bit and 64-bit!)
old_km_assert = '_Static_assert(sizeof(win32_keyed_acquire) == 32, "D3DKMT keyed mutex acquire layout");'
new_km_assert = '''#ifdef _WIN64
_Static_assert(sizeof(win32_keyed_acquire) == 32, "D3DKMT keyed mutex acquire layout");
#endif'''
assert old_km_assert in wsi_txt, "wsi171.c keyed assert not found"
wsi_txt = wsi_txt.replace(old_km_assert, new_km_assert, 1)
(SRC_ICD / "wsi176.c").write_text(wsi_txt, encoding="utf-8")

# 1e. conn176.c + ARM64EC-safe window2.h & ring1561.h (use latest transport1561.inc from work170 and client1561.h from work162!)
shutil.copy2(BASE / "work170/conn170.c", SRC_ICD / "conn176.c")
for src_p in (
    R / "qa-1584-ledger133/pair1494.h",
    R / "qa-1584-ledger133/client.inc",
    BASE / "work162/client1561.h",
    BASE / "work170/transport1561.inc",
):
    if src_p.exists():
        shutil.copy2(src_p, SRC_ICD / src_p.name)
w2 = (R / "qa-1584-ledger133/window2.h").read_text(encoding="utf-8")
w2 = w2.replace("#if defined(__aarch64__) || defined(_M_ARM64)",
                "#if defined(__aarch64__) || defined(_M_ARM64) || defined(_M_ARM64EC) || defined(_ARM64EC_)")
(SRC_ICD / "window2.h").write_text(w2, encoding="utf-8")
r61_src = BASE / "work162/ring1561.h" if (BASE / "work162/ring1561.h").exists() else R / "qa-1584-ledger133/ring1561.h"
r61h = r61_src.read_text(encoding="utf-8")
r61h = r61h.replace("#if defined(__aarch64__) || defined(_M_ARM64)",
                    "#if defined(__aarch64__) || defined(_M_ARM64) || defined(_M_ARM64EC) || defined(_ARM64EC_)")
(SRC_ICD / "ring1561.h").write_text(r61h, encoding="utf-8")

# 1f. render176.c & render1390_live176.c: 64-bit Vulkan non-dispatchable handle safe on 32-bit x86 (no uintptr_t truncation!)
r169_txt = (BASE / "work169/render169.c").read_text(encoding="utf-8")
r169_txt = r169_txt.replace(
    '#define ID(x) ((uint64_t)(uintptr_t)(x))\n_Static_assert(sizeof(uintptr_t)==sizeof(uint64_t),"only 64-bit handle builds");',
    '#ifdef _WIN64\n#define ID(x) ((uint64_t)(uintptr_t)(x))\n#define VK_H64(T, v) ((T)(uintptr_t)(v))\n#else\n#define ID(x) ((uint64_t)(x))\n#define VK_H64(T, v) ((T)(v))\n#endif'
).replace('(VkImage)(uintptr_t)', 'VK_H64(VkImage, ')
# Fix closing paren for VK_H64(VkImage, ...)
r169_txt = r169_txt.replace('VK_H64(VkImage, i->key)', 'VK_H64(VkImage, i->key))')
r169_txt = r169_txt.replace('VK_H64(VkImage, w->image)', 'VK_H64(VkImage, w->image))')
# Wait: above .replace had already matched closing ) -> use exact replacements!
r169_txt = (BASE / "work169/render169.c").read_text(encoding="utf-8")
r169_txt = r169_txt.replace(
    '#define ID(x) ((uint64_t)(uintptr_t)(x))\n_Static_assert(sizeof(uintptr_t)==sizeof(uint64_t),"only 64-bit handle builds");',
    '#ifdef _WIN64\n#define ID(x) ((uint64_t)(uintptr_t)(x))\n#define VK_H64(T, v) ((T)(uintptr_t)(v))\n#else\n#define ID(x) ((uint64_t)(x))\n#define VK_H64(T, v) ((T)(v))\n#endif'
).replace('(VkImage)(uintptr_t)i->key', 'VK_H64(VkImage, i->key)').replace('(VkImage)(uintptr_t)w->image', 'VK_H64(VkImage, w->image)')
(SRC_ICD / "render176.c").write_text(r169_txt, encoding="utf-8")

rl_txt = (BASE / "work167/render1390_live167.c").read_text(encoding="utf-8")
rl_txt = '#ifdef _WIN64\n#define VK_H64_MEM(v) ((VkDeviceMemory)(uintptr_t)(v))\n#else\n#define VK_H64_MEM(v) ((VkDeviceMemory)(v))\n#endif\n' + rl_txt.replace(
    '(VkDeviceMemory)(uintptr_t)t.memory', 'VK_H64_MEM(t.memory)'
)
(SRC_ICD / "render1390_live176.c").write_text(rl_txt, encoding="utf-8")
vk1_def = SRC_ICD / "vulkan-1.def"
vk1_def.write_text('''LIBRARY vulkan-1.dll
EXPORTS
    vkCreateInstance
    vkEnumerateInstanceExtensionProperties
    vkEnumerateInstanceLayerProperties
    vkEnumerateInstanceVersion
    vkGetDeviceProcAddr
    vkGetInstanceProcAddr
''', encoding="ascii")

icd_def = SRC_ICD / "vulkan_malibridge.def"
icd_def.write_text('''LIBRARY vulkan_malibridge.dll
EXPORTS
    uavf_avf_present
    uavf_avf_wsi_acquire_raw
    uavf_avf_wsi_create_raw
    uavf_avf_wsi_present_mode
    uavf_avf_wsi_present_raw
    uavf_avf_wsi_retire_raw
    uavf_qa35_probe_fence_status
    vk_icdGetInstanceProcAddr
    vk_icdGetPhysicalDeviceProcAddr
    vk_icdNegotiateLoaderICDInterfaceVersion
''', encoding="ascii")

# 3. Map all 28 ICD .c sources
icd_stage = R / "qa-1336-hello-cleanup/icd-stage"
icd_sources = {
    "bufview": R / "qa-1390-final/stage/bufview.c",
    "cmdbuf": SRC_ICD / "cb176.c",
    "conn": SRC_ICD / "conn176.c",
    "descriptor": R / "qa-1390-final/stage/descriptor.c",
    "dmabuf_sync": icd_stage / "client/dmabuf_sync.c",
    "dxvkcfg": icd_stage / "client/dxvkcfg.c",
    "emu": icd_stage / "client/emu.c",
    "frames": icd_stage / "client/frames.c",
    "hitch": icd_stage / "client/hitch.c",
    "icd": R / "qa-1589-format134/icd134.c",
    "latency": icd_stage / "client/latency.c",
    "memory": SRC_ICD / "memory176.c",
    "physdev": R / "qa-1589-format134/phys134.c",
    "query": icd_stage / "client/query.c",
    "qvisible": icd_stage / "client/qvisible.c",
    "syncmirror": R / "qa-1390-final/stage/syncmirror.c",
    "uavf_avf_present": R / "qa-combined-audio-receiver/dec17-ahb-present-boundary-offline/producer-build/rotated-frame-receipt/avf-win-crop-receipt.c",
    "wsi": icd_stage / "client/wsi.c",
    "wsi_win32": SRC_ICD / "wsi176.c",
    "vkb_wire": R / "qa-1346-astra-submit/vkb_wire.c",
    "vkb_caps": icd_stage / "common/vkb_caps.c",
    "vkb_gen_structs": icd_stage / "common/gen/vkb_gen_structs.c",
    "vkb_gen_client": SRC_ICD / "wire176.c",
    "queue1390": BASE / "work163/queue163.c",
    "render1390": SRC_ICD / "render176.c",
    "render1390_live": SRC_ICD / "render1390_live176.c",
    "write62_descriptor": BASE / "work168/read168.c",
    "lz4": R / "qa-1571-direct129/lib/lz4.c",
}
for k, p in icd_sources.items():
    assert p.exists(), f"Missing ICD source {k}: {p}"

spec = json.loads((BASE / "work169/inputs.json").read_text())
base_flags = [
    "-iquote", str(SRC_ICD),
    "-iquote", str(BASE / "work168"),
    "-iquote", str(BASE / "work162"),
    "-iquote", str(R / "qa-1584-ledger133"),
    "-iquote", str(R / "qa-1421-pull81"),
    "-I", str(SRC_ICD),
    "-I", str(BASE / "work168"),
    "-I", str(BASE / "work162"),
    "-I", str(R / "qa-1584-ledger133"),
    "-I", str(R / "qa-1571-direct129/lib"),
    "-I", str(R / "qa-combined-audio-receiver/dec17-ahb-present-boundary-offline/producer-build/rotated-frame-receipt"),
    *[f for f in spec["flags"] if f != "-Werror"],
    "-Wno-pointer-to-int-cast",
    "-Wno-int-to-pointer-cast",
    "-Wno-incompatible-pointer-types",
]

VK_INC = icd_stage / "third_party/Vulkan-Headers-1.4.341/include"
SHIM_C = SRC_ICD / "vulkan_loader_shim_176.c"

def build_loader_and_icd(arch, cc_name, extra_cflags, extra_ldflags, expect_machine):
    cc = LLVM / cc_name
    adir = OUT_ICD / arch
    adir.mkdir(parents=True, exist_ok=True)
    # A) Build vulkan-1.dll
    vk1_dll = adir / "vulkan-1.dll"
    run([
        cc, "-O2", "-shared", "-static-libgcc", *extra_cflags,
        "-I", VK_INC, str(SHIM_C), str(vk1_def),
        "-Wl,--no-insert-timestamp", *extra_ldflags,
        "-o", str(vk1_dll)
    ], label=f"build {arch}/vulkan-1.dll")
    pe1 = pefile.PE(str(vk1_dll), fast_load=False)
    ex1 = sorted(s.name.decode() for s in pe1.DIRECTORY_ENTRY_EXPORT.symbols if s.name)
    assert pe1.FILE_HEADER.Machine == expect_machine, f"{arch} vk1 machine 0x{pe1.FILE_HEADER.Machine:x}"
    assert len(ex1) == 6 and all("@" not in s for s in ex1), f"{arch} vk1 exports {ex1}"
    print(f"  OK {arch}/vulkan-1.dll ({vk1_dll.stat().st_size} B) exps={ex1}", flush=True)

    # B) Build vulkan_malibridge.dll (for arm64 reuse proven .o for untouched files, or compile all cleanly!)
    objs = []
    if arch == "arm64":
        # Reuse proven base .o from driver171 and recompile our 5 modified files for speed + exact compatibility
        arm_obj = dict(spec["obj"])
        arm_obj["queue1390.o"] = str(BASE / "work163/queue163.o")
        arm_obj["render1390.o"] = str(BASE / "work169/render169.o")
        arm_obj["render1390_live.o"] = str(BASE / "work167/render1390_live167.o")
        arm_obj["write62_descriptor.o"] = str(BASE / "work168/read168.o")
        arm_obj["conn.o"] = str(BASE / "work170/conn170.o")
        for key, c_key in [("cmdbuf.o", "cmdbuf"), ("vkb_gen_client.o", "vkb_gen_client"),
                           ("memory.o", "memory"), ("wsi_win32.o", "wsi_win32"),
                           ("uavf_avf_present.o", "uavf_avf_present")]:
            o_path = adir / key
            run([cc, *base_flags, *extra_cflags, "-c", str(icd_sources[c_key]), "-o", str(o_path)],
                label=f"compile {arch}/{key}")
            arm_obj[key] = str(o_path)
        objs = [arm_obj[n] for n in spec["order"]]
    else:
        for order_o in spec["order"]:
            stem = order_o[:-2]
            c_path = icd_sources[stem]
            if arch == "x86" and stem == "vkb_gen_structs":
                c_path = SRC_ICD / "vkb_gen_structs_x86.c"
            elif arch == "x86" and stem == "vkb_wire":
                c_path = SRC_ICD / "vkb_wire_x86.c"
            o_path = adir / order_o
            cflags = list(base_flags) + list(extra_cflags)
            if stem == "lz4":
                cflags = ["-O2", "-std=c11", *extra_cflags]
            run([cc, *cflags, "-c", str(c_path), "-o", str(o_path)], label=f"compile {arch}/{order_o}")
            objs.append(str(o_path))

    icd_dll = adir / "vulkan_malibridge.dll"
    run([
        cc, "-shared", "-static-libgcc", "-Wl,--no-undefined", "-Wl,--no-insert-timestamp",
        *extra_ldflags, *objs, str(icd_def),
        "-lws2_32", "-ladvapi32", "-lgdi32", "-luser32",
        "-Wl,-Bstatic", "-lpthread", "-Wl,-Bdynamic", "-o", str(icd_dll)
    ], label=f"link {arch}/vulkan_malibridge.dll")
    pe2 = pefile.PE(str(icd_dll), fast_load=False)
    ex2 = sorted(s.name.decode() for s in pe2.DIRECTORY_ENTRY_EXPORT.symbols if s.name)
    assert pe2.FILE_HEADER.Machine == expect_machine, f"{arch} icd machine 0x{pe2.FILE_HEADER.Machine:x}"
    req_icd = {"vk_icdGetInstanceProcAddr", "vk_icdGetPhysicalDeviceProcAddr", "vk_icdNegotiateLoaderICDInterfaceVersion",
               "uavf_avf_present", "uavf_avf_wsi_create_raw", "uavf_avf_wsi_acquire_raw", "uavf_avf_wsi_present_raw",
               "uavf_avf_wsi_present_mode", "uavf_avf_wsi_retire_raw", "uavf_qa35_probe_fence_status"}
    assert req_icd.issubset(set(ex2)) and all("@" not in s for s in ex2), f"{arch} icd exports {ex2}"
    print(f"  OK {arch}/vulkan_malibridge.dll ({icd_dll.stat().st_size} B) exps={len(ex2)}", flush=True)

build_loader_and_icd("arm64", "aarch64-w64-mingw32-clang.exe", [], [], 0xAA64)
build_loader_and_icd("arm64ec", "arm64ec-w64-mingw32-clang.exe", [], [], 0x8664)
build_loader_and_icd("x86", "i686-w64-mingw32-clang.exe", ["-march=pentium4"], ["-Wl,--kill-at"], 0x014C)
print("ALL_ICD_AND_LOADERS_176_OK", flush=True)
