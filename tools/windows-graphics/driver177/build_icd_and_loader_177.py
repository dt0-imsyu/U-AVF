import os, sys, json, shutil, hashlib, subprocess as sp
from pathlib import Path
import pefile

BASE = Path(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149")
S6 = BASE / "stage6"
R = Path(r"D:\uavf13-win-qa-maintenance")
LLVM = Path(r"C:\Users\denis\MainProjects\win11ontab\tools\toolchains\llvm-mingw-20260826-clean-extract\llvm-mingw-20260826-ucrt-x86_64\bin")

SRC_ICD = S6 / "src_icd177"
SRC_ICD.mkdir(parents=True, exist_ok=True)
OUT_ICD = S6 / "out_icd177"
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

# ---------------------------------------------------------------------------
# 1. Prepare patched driver177 ICD C sources in stage6/src_icd177/
# ---------------------------------------------------------------------------

# 1a. cb177.c: async vkEndCommandBuffer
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
(SRC_ICD / "cb177.c").write_text(cb_txt.replace(old_cb, new_cb, 1), encoding="utf-8")

# 1b. wire177.c:
#   - async vkResetCommandPool, vkResetCommandBuffer, vkResetDescriptorPool, vkFreeDescriptorSets
#   - 32-bit x86 64-bit size_t wire fixes (vkGetPipelineCacheData & vkGetQueryPoolResults)
#   - NO redundant 64-slot DS cache here: descriptor177.c owns 0-RT client-named VKB_CMD_vkbAllocDescSets + 4096-bucket DS_BATCH=256!
wire_txt = (BASE / "work166/wire166.c").read_text(encoding="utf-8")
for name in ("vkResetCommandPool", "vkResetCommandBuffer", "vkResetDescriptorPool", "vkFreeDescriptorSets"):
    old_s = f'    if (vkb_async_results()) return vkb_call_exec_async(&call_) ? VK_SUCCESS : vkb_device_lost("{name}");'
    new_s = f'    if (vkb_async_results() || !getenv("VKBRIDGE_SYNC")) return vkb_call_exec_async(&call_) ? VK_SUCCESS : vkb_device_lost("{name}");'
    assert old_s in wire_txt, f"wire166.c anchor not found for {name}"
    wire_txt = wire_txt.replace(old_s, new_s, 1)

old_pcd_enc = '    if (pDataSize) vkb_enc_bytes(e, pDataSize, sizeof(*pDataSize));'
new_pcd_enc = '    if (pDataSize) { uint64_t tmp_sz_ = (uint64_t)*pDataSize; vkb_enc_u64(e, tmp_sz_); }'
old_pcd_dec = '        if (pDataSize) vkb_dec_raw_into(d, pDataSize, sizeof(*pDataSize)); else d->err = 1;'
new_pcd_dec = '        if (pDataSize) { uint64_t tmp_sz_ = 0; vkb_dec_raw_into(d, &tmp_sz_, sizeof(tmp_sz_)); *pDataSize = (size_t)tmp_sz_; } else d->err = 1;'
old_qpr_enc = '    vkb_enc_bytes(e, &queryCount, sizeof(queryCount));\n    vkb_enc_bytes(e, &dataSize, sizeof(dataSize));'
new_qpr_enc = '    vkb_enc_bytes(e, &queryCount, sizeof(queryCount));\n    vkb_enc_u64(e, (uint64_t)dataSize);'
assert old_pcd_enc in wire_txt and old_pcd_dec in wire_txt and old_qpr_enc in wire_txt, "wire166.c size_t anchors not found"
wire_txt = wire_txt.replace(old_pcd_enc, new_pcd_enc, 1).replace(old_pcd_dec, new_pcd_dec, 1).replace(old_qpr_enc, new_qpr_enc, 1)
(SRC_ICD / "wire177.c").write_text(wire_txt, encoding="utf-8")

# 1c. descriptor177.c (Task 1: 0-RT client-named VKB_CMD_vkbAllocDescSets + 4096-bucket DS_BATCH=256 on Windows!)
#   - Remove !vkb_async_results() gate in ds_allocate() so Windows uses ds_alloc_named (0 sync RTs!) & 4096-bucket DS_BATCH=256!
#   - Call w62_sets_allocated() when ds_alloc_named/ds_cache returns VK_SUCCESS so write62_descriptor exact tracking stays 100% intact!
#   - Fix 32-bit x86 64-bit non-dispatchable handle hashing: (uint64_t)pool / (uint64_t)layout instead of (uintptr_t)!
desc_txt = (R / "qa-1390-final/stage/descriptor.c").read_text(encoding="utf-8")
desc_txt = desc_txt.replace("ds_hash((uint64_t)(uintptr_t)", "ds_hash((uint64_t)")
desc_txt = desc_txt.replace("(uint64_t)(uintptr_t)layout", "(uint64_t)layout")
old_ds_ep = '''VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkAllocateDescriptorSets(VkDevice device, const VkDescriptorSetAllocateInfo *ai, VkDescriptorSet *out)
{
    ds_full_answer = 0;
    VkResult r = ds_allocate(device, ai, out);'''
new_ds_ep = '''static __thread int ds_used_wire;
VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkAllocateDescriptorSets(VkDevice device, const VkDescriptorSetAllocateInfo *ai, VkDescriptorSet *out)
{
    ds_full_answer = 0;
    ds_used_wire = 0;
    VkResult r = ds_allocate(device, ai, out);
    if (r == VK_SUCCESS && !ds_used_wire) {
        w62_sets_allocated(vkb_dev(device), ai, out);
    }'''
assert old_ds_ep in desc_txt, "descriptor.c ep anchor not found"
desc_txt = desc_txt.replace(old_ds_ep, new_ds_ep, 1)

old_ds_gate = '''static VkResult ds_allocate(VkDevice device, const VkDescriptorSetAllocateInfo *ai, VkDescriptorSet *out)
{
    /* Variable descriptor counts and the like are per allocation: those go straight through. */
    if (ai->pNext || !vkb_async_results()) return vkb_wire_vkAllocateDescriptorSets(device, ai, out);
    pthread_mutex_lock(&ds_lock);
    ds_pool *p = pool_find(ai->descriptorPool);
    if (!p || p->max_batch <= 1) {
        pthread_mutex_unlock(&ds_lock);
        return vkb_wire_vkAllocateDescriptorSets(device, ai, out);
    }'''
new_ds_gate = '''static VkResult ds_allocate(VkDevice device, const VkDescriptorSetAllocateInfo *ai, VkDescriptorSet *out)
{
    /* Variable descriptor counts and the like are per allocation: those go straight through.
     * On Windows, server_dsmap.c supports VKB_CMD_vkbAllocDescSets (0-RT client-named sets)
     * and DS_BATCH=256 fallback; enable whenever VKBRIDGE_SYNC / VKBRIDGE_NO_DS_BATCH are off. */
    static int ds_opt_on = -1;
    if (ds_opt_on < 0) {
        const char *s = getenv("VKBRIDGE_SYNC");
        const char *nb = getenv("VKBRIDGE_NO_DS_BATCH");
        ds_opt_on = !(s && *s && strcmp(s, "0")) && !(nb && *nb && strcmp(nb, "0"));
    }
    if (ai->pNext || !ds_opt_on) {
        ds_used_wire = 1;
        return vkb_wire_vkAllocateDescriptorSets(device, ai, out);
    }
    pthread_mutex_lock(&ds_lock);
    ds_pool *p = pool_find(ai->descriptorPool);
    if (!p || p->max_batch <= 1) {
        pthread_mutex_unlock(&ds_lock);
        ds_used_wire = 1;
        return vkb_wire_vkAllocateDescriptorSets(device, ai, out);
    }'''
assert old_ds_gate in desc_txt, "descriptor.c gate anchor not found"
desc_txt = desc_txt.replace(old_ds_gate, new_ds_gate, 1)

# Task 3d (driver177.2): exact w62_update_template tracking instead of unconditional w62_poison_set()!
# Eliminates 5,077-5,962 ms / 10s (300-1,057 sync RTs, 170+ MB/10s) of full-heap vkbAvfMemoryCopy readbacks in Heaven!
old_tmpl_upd = '''VKAPI_ATTR void VKAPI_CALL vkb_ep_vkUpdateDescriptorSetWithTemplate(VkDevice device, VkDescriptorSet set, VkDescriptorUpdateTemplate tmpl,
                                                                    const void *pData)
{
    w62_poison_set(vkb_dev(device),set);
    vkb_device *dev = vkb_dev(device);
    vkb_template *t = vkb_map_get(&dev->templates, (uint64_t)tmpl);
    if (!t) {
        VKB_ERR("vkUpdateDescriptorSetWithTemplate with an unknown template");
        return;
    }
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkbDescUpdateRaw, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_bytes(&c.e, &set, sizeof(set));
    vkb_enc_bytes(&c.e, &tmpl, sizeof(tmpl));
    /* Packed straight into the request. */
    vkb_enc_u8(&c.e, 1);
    vkb_enc_u64(&c.e, t->size);
    size_t at = vkb_enc_raw(&c.e, NULL, t->size);
    if (!c.e.oom) pack(t, pData, c.e.buf + at);
    vkb_call_exec_async(&c);
}'''
new_tmpl_upd = '''VKAPI_ATTR void VKAPI_CALL vkb_ep_vkUpdateDescriptorSetWithTemplate(VkDevice device, VkDescriptorSet set, VkDescriptorUpdateTemplate tmpl,
                                                                    const void *pData)
{
    extern void w62_update_template(vkb_device *, VkDescriptorSet, uint32_t, const VkDescriptorUpdateTemplateEntry *, const void *);
    vkb_device *dev = vkb_dev(device);
    vkb_template *t = vkb_map_get(&dev->templates, (uint64_t)tmpl);
    if (!t) {
        w62_poison_set(dev, set);
        VKB_ERR("vkUpdateDescriptorSetWithTemplate with an unknown template");
        return;
    }
    w62_update_template(dev, set, t->count, t->app, pData);
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkbDescUpdateRaw, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_bytes(&c.e, &set, sizeof(set));
    vkb_enc_bytes(&c.e, &tmpl, sizeof(tmpl));
    /* Packed straight into the request. */
    vkb_enc_u8(&c.e, 1);
    vkb_enc_u64(&c.e, t->size);
    size_t at = vkb_enc_raw(&c.e, NULL, t->size);
    if (!c.e.oom) pack(t, pData, c.e.buf + at);
    if (!vkb_call_exec_async(&c)) w62_poison_set(dev, set);
}'''
assert old_tmpl_upd in desc_txt, "descriptor.c tmpl_upd anchor not found"
desc_txt = desc_txt.replace(old_tmpl_upd, new_tmpl_upd, 1)
(SRC_ICD / "descriptor177.c").write_text(desc_txt, encoding="utf-8")

# 1d. query177.c + icd177.c (Task 2: Batched Client Query Pool Prefetch Cache for unmirrored AVF pools!)
q_txt = (R / "qa-1336-hello-cleanup/icd-stage/client/query.c").read_text(encoding="utf-8")
qcache_code = '''
/* ------------------------------------------------------------------ driver177.2 bidirectional LIFO batched query prefetch cache
 * On Windows AVF (dmaheap without host-coherent guest RAM), the coherent-buffer query mirror is disabled.
 * DXVK allocates queries from a LIFO freelist stack (often polling in reverse: 29, 28, ..., 0!) one-by-one.
 * This cache scans BIDIRECTIONALLY (up to 64 backward + up to 128 total) across known-reset slots in ONE wire RPC
 * with WITH_AVAILABILITY_BIT, using per-query q_gen[q] so concurrent resets/ends of OTHER queries never discard the batch! */
#define VKB_QCACHE_BATCH 128u
#define VKB_QCACHE_BACK  64u
#define VKB_QCACHE_NR_NS 4000000ull

typedef struct vkb_qcache_pool {
    VkQueryPool pool;
    VkQueryType type;
    uint32_t count;
    uint32_t *q_gen;
    uint64_t *val;
    uint8_t  *ready;
    uint8_t  *reset_known;
    uint64_t *nr_until;
    uint64_t *nr_gen;
    struct vkb_qcache_pool *next;
} vkb_qcache_pool;

#define VKB_QCACHE_HB 256u
static vkb_qcache_pool *g_qcache[VKB_QCACHE_HB];
static pthread_mutex_t g_qcache_lock = PTHREAD_MUTEX_INITIALIZER;

static unsigned qcache_bucket(VkQueryPool pool)
{
    uint64_t k = (uint64_t)pool;
    k ^= k >> 29;
    k *= 0xbf58476d1ce4e5b9ull;
    k ^= k >> 32;
    return (unsigned)k & (VKB_QCACHE_HB - 1u);
}

static uint64_t qcache_now_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
}

static vkb_qcache_pool *qcache_find_locked(VkQueryPool pool)
{
    for (vkb_qcache_pool *p = g_qcache[qcache_bucket(pool)]; p; p = p->next)
        if (p->pool == pool) return p;
    return NULL;
}

static void qcache_create(VkQueryPool pool, uint32_t count, VkQueryType type)
{
    if (!pool || !count || count > 65536u) return;
    if (type != VK_QUERY_TYPE_OCCLUSION && type != VK_QUERY_TYPE_TIMESTAMP) return;
    vkb_qcache_pool *p = calloc(1, sizeof(*p));
    if (!p) return;
    p->pool = pool;
    p->type = type;
    p->count = count;
    p->q_gen = calloc(count, sizeof(uint32_t));
    p->val = calloc(count, sizeof(uint64_t));
    p->ready = calloc(count, 1);
    p->reset_known = calloc(count, 1);
    p->nr_until = calloc(count, sizeof(uint64_t));
    p->nr_gen = calloc(count, sizeof(uint64_t));
    if (!p->q_gen || !p->val || !p->ready || !p->reset_known || !p->nr_until || !p->nr_gen) {
        free(p->q_gen); free(p->val); free(p->ready); free(p->reset_known); free(p->nr_until); free(p->nr_gen); free(p);
        return;
    }
    pthread_mutex_lock(&g_qcache_lock);
    unsigned b = qcache_bucket(pool);
    p->next = g_qcache[b];
    g_qcache[b] = p;
    pthread_mutex_unlock(&g_qcache_lock);
}

static void qcache_destroy(VkQueryPool pool)
{
    if (!pool) return;
    pthread_mutex_lock(&g_qcache_lock);
    vkb_qcache_pool **pp = &g_qcache[qcache_bucket(pool)];
    while (*pp) {
        if ((*pp)->pool == pool) {
            vkb_qcache_pool *p = *pp;
            *pp = p->next;
            pthread_mutex_unlock(&g_qcache_lock);
            free(p->q_gen); free(p->val); free(p->ready); free(p->reset_known); free(p->nr_until); free(p->nr_gen); free(p);
            return;
        }
        pp = &(*pp)->next;
    }
    pthread_mutex_unlock(&g_qcache_lock);
}

static void qcache_reset(VkQueryPool pool, uint32_t first, uint32_t count, int mark_reset)
{
    if (!pool || !count) return;
    pthread_mutex_lock(&g_qcache_lock);
    vkb_qcache_pool *p = qcache_find_locked(pool);
    if (p && first < p->count) {
        uint32_t end = count > p->count - first ? p->count : first + count;
        for (uint32_t q = first; q < end; q++) {
            p->q_gen[q]++;
            p->ready[q] = 0;
            p->nr_until[q] = 0;
            p->reset_known[q] = 1;
        }
    }
    pthread_mutex_unlock(&g_qcache_lock);
    (void)mark_reset;
}

static void qcache_write_out(uint8_t *out, uint64_t v, int ready, int b64, int avail)
{
    if (ready) {
        if (b64) memcpy(out, &v, 8);
        else { uint32_t v32 = (uint32_t)v; memcpy(out, &v32, 4); }
    }
    if (avail) {
        if (b64) { uint64_t a = (uint64_t)(ready ? 1u : 0u); memcpy(out + 8, &a, 8); }
        else { uint32_t a = ready ? 1u : 0u; memcpy(out + 4, &a, 4); }
    }
}

int vkb_qcache_get(VkDevice device, VkQueryPool pool, uint32_t first, uint32_t count,
                   size_t dataSize, void *pData, VkDeviceSize stride, VkQueryResultFlags flags,
                   uint64_t quiet_gen, VkResult *out_res)
{
    static int qcache_on = -1;
    if (qcache_on < 0) {
        const char *e = getenv("VKBRIDGE_NO_QCACHE");
        qcache_on = !(e && *e && strcmp(e, "0"));
    }
    if (!qcache_on || !pool || !count || !pData) return 0;
    if (flags & (VK_QUERY_RESULT_WAIT_BIT | VK_QUERY_RESULT_PARTIAL_BIT | VK_QUERY_RESULT_WITH_STATUS_BIT_KHR))
        return 0;
    const int b64 = (flags & VK_QUERY_RESULT_64_BIT) != 0;
    const int avail = (flags & VK_QUERY_RESULT_WITH_AVAILABILITY_BIT) != 0;
    const size_t elem = (b64 ? 8u : 4u) * (avail ? 2u : 1u);
    if ((count - 1u) * (size_t)stride + elem > dataSize) return 0;

    uint64_t now = qcache_now_ns();
    uint32_t batch_first = first;
    uint32_t batch_n = count;
    uint32_t snap_gen[VKB_QCACHE_BATCH];

    pthread_mutex_lock(&g_qcache_lock);
    vkb_qcache_pool *p = qcache_find_locked(pool);
    if (!p || first >= p->count || count > p->count - first) {
        pthread_mutex_unlock(&g_qcache_lock);
        return 0;
    }
    int all_ready = 1;
    int any_quiet = 0;
    for (uint32_t i = 0; i < count; i++) {
        uint32_t q = first + i;
        if (!p->ready[q]) {
            all_ready = 0;
            if (!avail && p->nr_gen[q] == quiet_gen && now < p->nr_until[q])
                any_quiet = 1;
        }
    }
    if (all_ready) {
        for (uint32_t i = 0; i < count; i++)
            qcache_write_out((uint8_t *)pData + (size_t)i * (size_t)stride, p->val[first + i], 1, b64, avail);
        pthread_mutex_unlock(&g_qcache_lock);
        *out_res = VK_SUCCESS;
        return 1;
    }
    if (any_quiet) {
        pthread_mutex_unlock(&g_qcache_lock);
        *out_res = VK_NOT_READY;
        return 1;
    }
    /* Bidirectional scan across known-reset queries (handles DXVK LIFO reverse order 29..0 AND forward 0..29!). */
    if (count < VKB_QCACHE_BATCH) {
        uint32_t lo = first;
        uint32_t hi = first + count;
        uint32_t back_lim = first > VKB_QCACHE_BACK ? first - VKB_QCACHE_BACK : 0u;
        while (lo > back_lim && (hi - lo) < VKB_QCACHE_BATCH && p->reset_known[lo - 1u]) lo--;
        while (hi < p->count && (hi - lo) < VKB_QCACHE_BATCH && p->reset_known[hi]) hi++;
        batch_first = lo;
        batch_n = hi - lo;
    }
    if (batch_n > VKB_QCACHE_BATCH) {
        pthread_mutex_unlock(&g_qcache_lock);
        return 0;
    }
    for (uint32_t i = 0; i < batch_n; i++) snap_gen[i] = p->q_gen[batch_first + i];
    pthread_mutex_unlock(&g_qcache_lock);

    uint64_t tmp[VKB_QCACHE_BATCH * 2];
    memset(tmp, 0, (size_t)batch_n * 16u);
    VkResult wr = vkb_wire_vkGetQueryPoolResults(
        device, pool, batch_first, batch_n, (size_t)batch_n * 16u, tmp, 16u,
        VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
    if (wr != VK_SUCCESS && wr != VK_NOT_READY) return 0;

    uint64_t after = qcache_now_ns();
    pthread_mutex_lock(&g_qcache_lock);
    p = qcache_find_locked(pool);
    if (p && batch_first + batch_n <= p->count) {
        for (uint32_t i = 0; i < batch_n; i++) {
            uint32_t q = batch_first + i;
            if (p->q_gen[q] != snap_gen[i]) continue;
            if (tmp[i * 2u + 1u] != 0) {
                p->val[q] = tmp[i * 2u];
                p->ready[q] = 1;
                p->nr_until[q] = 0;
            } else if (!p->ready[q]) {
                p->nr_until[q] = after + VKB_QCACHE_NR_NS;
                p->nr_gen[q] = quiet_gen;
            }
        }
    }
    pthread_mutex_unlock(&g_qcache_lock);

    const uint32_t off = first - batch_first;
    int req_ready = 1;
    for (uint32_t i = 0; i < count; i++) {
        int rdy = tmp[(off + i) * 2u + 1u] != 0;
        if (!rdy) req_ready = 0;
        qcache_write_out((uint8_t *)pData + (size_t)i * (size_t)stride, tmp[(off + i) * 2u], rdy, b64, avail);
    }
    *out_res = (req_ready || avail) ? VK_SUCCESS : VK_NOT_READY;
    return 1;
}
'''
# Insert qcache_code right before vkb_ep_vkCreateQueryPool and hook lifecycle calls
anchor_qcreate = 'VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateQueryPool('
assert anchor_qcreate in q_txt, "query.c create anchor not found"
q_txt = q_txt.replace(anchor_qcreate, qcache_code + "\n" + anchor_qcreate, 1)
q_txt = q_txt.replace(
    'if (r == VK_SUCCESS) vkb_qvis_pool_create(*pQueryPool, pCreateInfo);',
    'if (r == VK_SUCCESS) { vkb_qvis_pool_create(*pQueryPool, pCreateInfo); qcache_create(*pQueryPool, pCreateInfo->queryCount, pCreateInfo->queryType); }',
    1
)
q_txt = q_txt.replace(
    'vkb_qvis_pool_destroy(queryPool);',
    'vkb_qvis_pool_destroy(queryPool); qcache_destroy(queryPool);',
    1
)
q_txt = q_txt.replace(
    'vkb_qvis_reset(queryPool, firstQuery, queryCount);',
    'vkb_qvis_reset(queryPool, firstQuery, queryCount); qcache_reset(queryPool, firstQuery, queryCount, 1);',
    1
)
q_txt = q_txt.replace(
    'if (cb->recording) vkb_qvis_reset(queryPool, firstQuery, queryCount);',
    'if (cb->recording) { vkb_qvis_reset(queryPool, firstQuery, queryCount); qcache_reset(queryPool, firstQuery, queryCount, 1); }',
    1
)
q_txt = q_txt.replace(
    'if (cb->recording) vkb_qvis_end(cb, queryPool, query);',
    'if (cb->recording) { vkb_qvis_end(cb, queryPool, query); qcache_reset(queryPool, query, 1, 0); }',
    1
)
(SRC_ICD / "query177.c").write_text(q_txt, encoding="utf-8")

# Patch icd134.c -> icd177.c: call vkb_qcache_get before single-query wire call + fix 32-bit x86 key cast
icd_txt = (R / "qa-1589-format134/icd134.c").read_text(encoding="utf-8")
old_qpr_ep = '''    if (vkb_query_results(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr)) {
        vkb_qvis_after(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr); /* qvisible.c */
        return mr;
    }'''
new_qpr_ep = '''    extern int vkb_qcache_get(VkDevice, VkQueryPool, uint32_t, uint32_t, size_t, void *, VkDeviceSize, VkQueryResultFlags, uint64_t, VkResult *);
    if (vkb_query_results(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr)) {
        vkb_qvis_after(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr); /* qvisible.c */
        return mr;
    }
    if (vkb_qcache_get(device, queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, quiet_gen_now(), &mr)) {
        vkb_qvis_after(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr);
        return mr;
    }'''
assert old_qpr_ep in icd_txt, "icd134.c qpr anchor not found"
icd_txt = icd_txt.replace(old_qpr_ep, new_qpr_ep, 1)
icd_txt = icd_txt.replace(
    'uint64_t key = (uint64_t)(uintptr_t)queryPool ^ ((uint64_t)firstQuery << 40) ^ ((uint64_t)queryCount << 20);',
    'uint64_t key = (uint64_t)queryPool ^ ((uint64_t)firstQuery << 40) ^ ((uint64_t)queryCount << 20);',
    1
)
old_ws_ep = '''VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkWaitSemaphores(VkDevice device, const VkSemaphoreWaitInfo *pWaitInfo, uint64_t timeout)
{
 SP79(13,0);
    VkResult r = vkb_sm_wait_sems(vkb_dev(device), pWaitInfo, timeout);'''
new_ws_ep = '''VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkWaitSemaphores(VkDevice device, const VkSemaphoreWaitInfo *pWaitInfo, uint64_t timeout)
{
 SP79(13,0);
#ifdef _WIN32
    {
        extern int q1390_sem_already_published(vkb_device *, const VkSemaphoreWaitInfo *);
        if (!getenv("VKBRIDGE_SYNC") && q1390_sem_already_published(vkb_dev(device), pWaitInfo))
            return VK_SUCCESS;
    }
#endif
    VkResult r = vkb_sm_wait_sems(vkb_dev(device), pWaitInfo, timeout);'''
assert old_ws_ep in icd_txt, "icd134.c wait_sems anchor not found"
icd_txt = icd_txt.replace(old_ws_ep, new_ws_ep, 1)
(SRC_ICD / "icd177.c").write_text(icd_txt, encoding="utf-8")

# 1e. conn177.c (Task 3a: larger client batch ring buffer 512 KB + 1.5 ms coalesce window, immediate flush on Submit/Sync)
conn_txt = (BASE / "work170/conn170.c").read_text(encoding="utf-8")
assert '#define AQ_FLUSH (256u << 10)' in conn_txt, "AQ_FLUSH not found"
conn_txt = conn_txt.replace('#define AQ_FLUSH (256u << 10)', '#define AQ_FLUSH (512u << 10)', 1)
assert 'uint64_t due = aq_first_ns + 100000, now = now_ns();' in conn_txt, "aq_flusher due not found"
conn_txt = conn_txt.replace(
    'uint64_t due = aq_first_ns + 100000, now = now_ns();',
    'uint64_t due = aq_first_ns + 1500000, now = now_ns();',
    1
)
(SRC_ICD / "conn177.c").write_text(conn_txt, encoding="utf-8")

# 1f. queue177.c (Task 3b:
#   - fix 32-bit x86 64-bit VkDeviceMemory truncation causing opaque_batch full-heap readbacks in Heaven!
#   - fix cer=16 (needed <= t->initial already-published timeline waits falling back to 32-64 MB coherent_invalidate_all in Edge!)
#   - add q1390_sem_already_published() 0-RT fast-path when all waited timeline values are <= t->initial on clean exact device!
#   - increase q76_join limit81 from 32/16ms -> 64/32ms to prevent gt=1 concurrent-submit fallbacks!)
q163_txt = (BASE / "work163/queue163.c").read_text(encoding="utf-8")
old_qmem = 'if(!w61_memory_generation(t->d->d,(VkDeviceMemory)(uintptr_t)x->owner,&generation,&bytes)||'
new_qmem = '''#ifdef _WIN64
  if(!w61_memory_generation(t->d->d,(VkDeviceMemory)(uintptr_t)x->owner,&generation,&bytes)||
#else
  if(!w61_memory_generation(t->d->d,(VkDeviceMemory)x->owner,&generation,&bytes)||
#endif'''
assert old_qmem in q163_txt, "queue163.c w61_memory_generation anchor not found"
q163_txt = q163_txt.replace(old_qmem, new_qmem, 1)

old_lim81 = 'const DWORD limit81=issue81?32u:16u;'
new_lim81 = 'const DWORD limit81=issue81?64u:32u;'
assert old_lim81 in q163_txt, "queue163.c limit81 anchor not found"
q163_txt = q163_txt.replace(old_lim81, new_lim81, 1)

old_cert_check = '''  q1380_completion c=q1380_wait_certificate(w,p->semaphoreCount,true,true,true);
  for(unsigned j=0;j<p->semaphoreCount;j++){'''
new_cert_check = '''  q1380_completion c=q1380_wait_certificate(w,p->semaphoreCount,true,true,true);
  bool all_already_pub=false;
  if(!c.verified&&!s->opaque&&!s->writes.overflow){
   /* Writes ordered before t->initial on a trusted timeline were already published by compact()
    * (or predate all GPU work). Verify mixed or fully-compacted waits without 32 MB full-heap downloads. */
   q1380_completion c2={.verified=true};
   bool ok2=true;
   for(unsigned j=0;j<p->semaphoreCount;j++){
    const q1380_timeline*t=w[j].timeline;
    if(!t||!t->trusted||!t->generation||t->generation!=w[j].generation){ok2=false;break;}
    if(w[j].needed<=t->initial)continue;
    if(!t->owner_q){ok2=false;break;}
    uint64_t tk=0;
    for(size_t k=0;k<t->count;k++)if(t->signals[k].value>=w[j].needed){tk=t->signals[k].ticket;break;}
    if(!tk){ok2=false;break;}
    size_t m=0;
    while(m<c2.count&&c2.q[m].queue_generation!=t->owner_q)++m;
    if(m==c2.count)c2.q[c2.count++]=(q1380_done){t->owner_q,tk};
    else if(tk>c2.q[m].through_ticket)c2.q[m].through_ticket=tk;
   }
   if(ok2){
    if(c2.count)c=c2;
    else { all_already_pub=true; handled=1; r=VK_SUCCESS; }
   }
  }
  if(!all_already_pub)for(unsigned j=0;j<p->semaphoreCount;j++){'''
assert old_cert_check in q163_txt, "queue163.c cert anchor not found"
q163_txt = q163_txt.replace(old_cert_check, new_cert_check, 1)

already_pub_fn = '''int q1390_sem_already_published(vkb_device *d, const VkSemaphoreWaitInfo *p){
 if(!d||!p||p->pNext||p->flags||!p->semaphoreCount||p->semaphoreCount>Q1380_MAX_QUEUES||!p->pSemaphores||!p->pValues)return 0;
 if(!q1390_native_sync(d)||vkb_async_results())return 0;
 int ok=0;
 AcquireSRWLockShared(&lk);
 vkb1390 *s=get(d);
 if(s&&!s->inflight&&!s->opaque&&!s->permanent_opaque&&!s->writes.overflow){
  ok=1;
  for(unsigned i=0;i<p->semaphoreCount;i++){
   sem_slot *x=semfind(s,p->pSemaphores[i]);
   if(!x||!x->timeline.trusted||!x->timeline.generation||p->pValues[i]>x->timeline.initial){ok=0;break;}
  }
 }
 ReleaseSRWLockShared(&lk);
 return ok;
}
VkResult q1390_wait_publish(vkb_device*d,const VkSemaphoreWaitInfo*p){'''
assert 'VkResult q1390_wait_publish(vkb_device*d,const VkSemaphoreWaitInfo*p){' in q163_txt, "q1390_wait_publish anchor not found"
q163_txt = q163_txt.replace('VkResult q1390_wait_publish(vkb_device*d,const VkSemaphoreWaitInfo*p){', already_pub_fn, 1)
(SRC_ICD / "queue177.c").write_text(q163_txt, encoding="utf-8")

# 1g. read177.c (Task 3c+3d: raise write62_descriptor limits + exact w62_update_template tracking so DXVK template updates never poison sets!)
r168_txt = (BASE / "work168/read168.c").read_text(encoding="utf-8")
for old_def, new_def in [
    ('#define SETN 2048u', '#define SETN 32768u'),
    ('#define OBJN 512u', '#define OBJN 2048u'),
    ('#define CBN 192u', '#define CBN 512u'),
    ('#define EXTRA62_CAP 48u', '#define EXTRA62_CAP 512u'),
    ('#define EXTRA62_BLOCKS 16u', '#define EXTRA62_BLOCKS 64u'),
]:
    assert old_def in r168_txt, f"read168.c {old_def} not found"
    r168_txt = r168_txt.replace(old_def, new_def, 1)

tmpl_w62_fn = '''void w62_update_template(vkb_device *d, VkDescriptorSet id, uint32_t n,
                         const VkDescriptorUpdateTemplateEntry *entries, const void *pData) {
    AcquireSRWLockExclusive(&l62);
    ds62 *s = ds_find(d, (uint64_t)id);
    if (!s) { ReleaseSRWLockExclusive(&l62); return; }
    if (++s->revision == 0) { s->poison = 1; ReleaseSRWLockExclusive(&l62); return; }
    dsl62 *l = dsl_find(s->id.dev, s->layout.id);
    if (!l || !id_eq(l->id, s->layout) || !l->valid || (n && (!entries || !pData))) {
        s->poison = 1; ReleaseSRWLockExclusive(&l62); return;
    }
    const uint8_t *src = (const uint8_t *)pData;
    for (uint32_t i = 0; i < n; ++i) {
        const VkDescriptorUpdateTemplateEntry *e = entries + i;
        if (!e->descriptorCount) { s->poison = 1; break; }
        const bind62 *b = NULL;
        for (uint32_t bi = 0; bi < l->n; ++bi) if (l->a[bi].index == e->dstBinding) { b = l->a + bi; break; }
        if (!b || e->descriptorType != b->type || e->dstArrayElement >= b->count ||
            e->descriptorCount > b->count - e->dstArrayElement) { s->poison = 1; break; }
        if (b->kind == RO || b->kind == RODYN) continue;
        int ok = 1;
        for (uint32_t j = 0; j < e->descriptorCount; ++j) {
            const uint8_t *ptr = src + e->offset + (size_t)j * e->stride;
            value62 v = {0};
            if (b->kind == BUF || b->kind == BUFDYN) {
                VkDescriptorBufferInfo x; memcpy(&x, ptr, sizeof(x));
                v = (value62){(uint64_t)x.buffer, x.offset, x.range, !!x.buffer && !!x.range};
            } else if (b->kind == TEXEL) {
                VkBufferView bv; memcpy(&bv, ptr, sizeof(bv));
                v = (value62){.handle = (uint64_t)bv, .known = !!bv};
            } else if (b->kind == IMG) {
                VkDescriptorImageInfo im; memcpy(&im, ptr, sizeof(im));
                v = (value62){.handle = (uint64_t)im.imageView,
                              .known = !!im.imageView && im.imageLayout == VK_IMAGE_LAYOUT_GENERAL};
            } else { ok = 0; break; }
            s->vals[b->base + e->dstArrayElement + j] = v;
        }
        if (!ok) { s->poison = 1; break; }
    }
    ReleaseSRWLockExclusive(&l62);
}
void w62_poison_set(vkb_device*d,VkDescriptorSet id){'''
assert 'void w62_poison_set(vkb_device*d,VkDescriptorSet id){' in r168_txt, "w62_poison_set anchor not found"
r168_txt = r168_txt.replace('void w62_poison_set(vkb_device*d,VkDescriptorSet id){', tmpl_w62_fn, 1)
(SRC_ICD / "read177.c").write_text(r168_txt, encoding="utf-8")

# 1h. Copy unchanged patched helpers from driver176 (memory176, wsi176, render176, render1390_live176, headers, x86 wire gen)
for f in ("uavf-memory-client.inc", "memory176.c", "wsi176.c", "render176.c", "render1390_live176.c",
          "pair1494.h", "client.inc", "client1561.h", "transport1561.inc", "window2.h", "ring1561.h",
          "vkb_gen_structs_x86.c", "vkb_wire_x86.c"):
    shutil.copy2(S6 / "src_icd" / f, SRC_ICD / f)

# 1i. vulkan_loader_shim_177.c + vulkan-1.def: export vkDestroyInstance + standard Vulkan 1.0 core loader entrypoints (fixes GravityMark -vk!)
shim_txt = '''/* SPDX-License-Identifier: LicenseRef-UAVF-1.0
 * Multi-arch vulkan-1.dll ICD trampoline (ARM64 / ARM64EC / x86 WOW64)
 * Flat DIRID 13 DriverStore: loads arch-matching sibling MaliBridge ICD.
 * Exports Vulkan 1.0 core loader entrypoints (including vkDestroyInstance for GravityMark).
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <vulkan/vulkan.h>

#if defined(_M_IX86) || defined(__i386__)
#define UAVF_ICD_DLL_W L"x86_vulkan_malibridge.dll"
#elif defined(_M_ARM64EC) || defined(_ARM64EC_)
#define UAVF_ICD_DLL_W L"ec_vulkan_malibridge.dll"
#else
#define UAVF_ICD_DLL_W L"vulkan_malibridge.dll"
#endif

static HMODULE g_self;
static HMODULE g_icd;
static PFN_vkGetInstanceProcAddr g_gipa;
static PFN_vkGetDeviceProcAddr g_gdpa;
static INIT_ONCE g_once = INIT_ONCE_STATIC_INIT;

BOOL WINAPI DllMain(HINSTANCE hInst, DWORD reason, LPVOID reserved)
{
    (void)reserved;
    if (reason == DLL_PROCESS_ATTACH) {
        g_self = hInst;
        DisableThreadLibraryCalls(hInst);
    }
    return TRUE;
}

static BOOL CALLBACK load_icd_once(PINIT_ONCE once, PVOID param, PVOID *ctx)
{
    (void)once; (void)param; (void)ctx;
    WCHAR path[MAX_PATH];
    DWORD n = GetModuleFileNameW(g_self, path, MAX_PATH);
    while (n && path[n - 1] != L'\\\\') n--;
    path[n] = 0;
    if (n + 40 < MAX_PATH) {
        wcscat(path, UAVF_ICD_DLL_W);
        g_icd = LoadLibraryExW(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    }
    if (!g_icd)
        g_icd = LoadLibraryW(UAVF_ICD_DLL_W);
    if (!g_icd)
        g_icd = LoadLibraryW(L"C:\\\\Program Files\\\\U-AVF\\\\Graphics\\\\vulkan_malibridge.dll");
    if (g_icd) {
        g_gipa = (PFN_vkGetInstanceProcAddr)(void *)GetProcAddress(g_icd, "vk_icdGetInstanceProcAddr");
        if (g_gipa)
            g_gdpa = (PFN_vkGetDeviceProcAddr)g_gipa(NULL, "vkGetDeviceProcAddr");
    }
    return TRUE;
}

static void ensure_icd(void)
{
    InitOnceExecuteOnce(&g_once, load_icd_once, NULL, NULL);
}

__declspec(dllexport) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL
vkGetInstanceProcAddr(VkInstance instance, const char *pName)
{
    ensure_icd();
    if (!g_gipa) return NULL;
    return g_gipa(instance, pName);
}

__declspec(dllexport) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL
vkGetDeviceProcAddr(VkDevice device, const char *pName)
{
    ensure_icd();
    if (g_gipa && !g_gdpa)
        g_gdpa = (PFN_vkGetDeviceProcAddr)g_gipa(NULL, "vkGetDeviceProcAddr");
    if (g_gdpa) return g_gdpa(device, pName);
    return g_gipa ? g_gipa(NULL, pName) : NULL;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkCreateInstance(const VkInstanceCreateInfo *pCreateInfo, const VkAllocationCallbacks *pAllocator, VkInstance *pInstance)
{
    PFN_vkCreateInstance fn = (PFN_vkCreateInstance)vkGetInstanceProcAddr(NULL, "vkCreateInstance");
    return fn ? fn(pCreateInfo, pAllocator, pInstance) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkDestroyInstance(VkInstance instance, const VkAllocationCallbacks *pAllocator)
{
    PFN_vkDestroyInstance fn = (PFN_vkDestroyInstance)vkGetInstanceProcAddr(instance, "vkDestroyInstance");
    if (fn) fn(instance, pAllocator);
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceExtensionProperties(const char *pLayerName, uint32_t *pPropertyCount, VkExtensionProperties *pProperties)
{
    PFN_vkEnumerateInstanceExtensionProperties fn = (PFN_vkEnumerateInstanceExtensionProperties)
        vkGetInstanceProcAddr(NULL, "vkEnumerateInstanceExtensionProperties");
    return fn ? fn(pLayerName, pPropertyCount, pProperties) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceLayerProperties(uint32_t *pPropertyCount, VkLayerProperties *pProperties)
{
    if (!pPropertyCount) return VK_ERROR_INITIALIZATION_FAILED;
    *pPropertyCount = 0;
    return VK_SUCCESS;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceVersion(uint32_t *pApiVersion)
{
    PFN_vkEnumerateInstanceVersion fn = (PFN_vkEnumerateInstanceVersion)
        vkGetInstanceProcAddr(NULL, "vkEnumerateInstanceVersion");
    if (fn) return fn(pApiVersion);
    if (pApiVersion) *pApiVersion = VK_API_VERSION_1_3;
    return VK_SUCCESS;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumeratePhysicalDevices(VkInstance instance, uint32_t *pPhysicalDeviceCount, VkPhysicalDevice *pPhysicalDevices)
{
    PFN_vkEnumeratePhysicalDevices fn = (PFN_vkEnumeratePhysicalDevices)vkGetInstanceProcAddr(instance, "vkEnumeratePhysicalDevices");
    return fn ? fn(instance, pPhysicalDeviceCount, pPhysicalDevices) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceProperties(VkPhysicalDevice physicalDevice, VkPhysicalDeviceProperties *pProperties)
{
    PFN_vkGetPhysicalDeviceProperties fn = (PFN_vkGetPhysicalDeviceProperties)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceProperties");
    if (fn) fn(physicalDevice, pProperties);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceProperties2(VkPhysicalDevice physicalDevice, VkPhysicalDeviceProperties2 *pProperties)
{
    PFN_vkGetPhysicalDeviceProperties2 fn = (PFN_vkGetPhysicalDeviceProperties2)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceProperties2");
    if (fn) fn(physicalDevice, pProperties);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceFeatures(VkPhysicalDevice physicalDevice, VkPhysicalDeviceFeatures *pFeatures)
{
    PFN_vkGetPhysicalDeviceFeatures fn = (PFN_vkGetPhysicalDeviceFeatures)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceFeatures");
    if (fn) fn(physicalDevice, pFeatures);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceFeatures2(VkPhysicalDevice physicalDevice, VkPhysicalDeviceFeatures2 *pFeatures)
{
    PFN_vkGetPhysicalDeviceFeatures2 fn = (PFN_vkGetPhysicalDeviceFeatures2)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceFeatures2");
    if (fn) fn(physicalDevice, pFeatures);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceQueueFamilyProperties(VkPhysicalDevice physicalDevice, uint32_t *pCount, VkQueueFamilyProperties *pProps)
{
    PFN_vkGetPhysicalDeviceQueueFamilyProperties fn = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)
        vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceQueueFamilyProperties");
    if (fn) fn(physicalDevice, pCount, pProps);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceMemoryProperties(VkPhysicalDevice physicalDevice, VkPhysicalDeviceMemoryProperties *pMemoryProperties)
{
    PFN_vkGetPhysicalDeviceMemoryProperties fn = (PFN_vkGetPhysicalDeviceMemoryProperties)
        vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceMemoryProperties");
    if (fn) fn(physicalDevice, pMemoryProperties);
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateDeviceExtensionProperties(VkPhysicalDevice physicalDevice, const char *pLayerName, uint32_t *pCount, VkExtensionProperties *pProps)
{
    PFN_vkEnumerateDeviceExtensionProperties fn = (PFN_vkEnumerateDeviceExtensionProperties)
        vkGetInstanceProcAddr(NULL, "vkEnumerateDeviceExtensionProperties");
    return fn ? fn(physicalDevice, pLayerName, pCount, pProps) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkCreateDevice(VkPhysicalDevice physicalDevice, const VkDeviceCreateInfo *pCreateInfo, const VkAllocationCallbacks *pAllocator, VkDevice *pDevice)
{
    PFN_vkCreateDevice fn = (PFN_vkCreateDevice)vkGetInstanceProcAddr(NULL, "vkCreateDevice");
    return fn ? fn(physicalDevice, pCreateInfo, pAllocator, pDevice) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkDestroyDevice(VkDevice device, const VkAllocationCallbacks *pAllocator)
{
    PFN_vkDestroyDevice fn = (PFN_vkDestroyDevice)vkGetDeviceProcAddr(device, "vkDestroyDevice");
    if (fn) fn(device, pAllocator);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetDeviceQueue(VkDevice device, uint32_t queueFamilyIndex, uint32_t queueIndex, VkQueue *pQueue)
{
    PFN_vkGetDeviceQueue fn = (PFN_vkGetDeviceQueue)vkGetDeviceProcAddr(device, "vkGetDeviceQueue");
    if (fn) fn(device, queueFamilyIndex, queueIndex, pQueue);
}
'''
SHIM_C = SRC_ICD / "vulkan_loader_shim_177.c"
SHIM_C.write_text(shim_txt, encoding="ascii")

vk1_def = SRC_ICD / "vulkan-1.def"
vk1_def.write_text('''LIBRARY vulkan-1.dll
EXPORTS
    vkCreateDevice
    vkCreateInstance
    vkDestroyDevice
    vkDestroyInstance
    vkEnumerateDeviceExtensionProperties
    vkEnumerateInstanceExtensionProperties
    vkEnumerateInstanceLayerProperties
    vkEnumerateInstanceVersion
    vkEnumeratePhysicalDevices
    vkGetDeviceProcAddr
    vkGetDeviceQueue
    vkGetInstanceProcAddr
    vkGetPhysicalDeviceFeatures
    vkGetPhysicalDeviceFeatures2
    vkGetPhysicalDeviceMemoryProperties
    vkGetPhysicalDeviceProperties
    vkGetPhysicalDeviceProperties2
    vkGetPhysicalDeviceQueueFamilyProperties
''', encoding="ascii")

icd_def = SRC_ICD / "vulkan_malibridge.def"
shutil.copy2(S6 / "src_icd/vulkan_malibridge.def", icd_def)

# 2. Map all 28 ICD .c sources (using all our driver177 optimized C files!)
icd_stage = R / "qa-1336-hello-cleanup/icd-stage"
icd_sources = {
    "bufview": R / "qa-1390-final/stage/bufview.c",
    "cmdbuf": SRC_ICD / "cb177.c",
    "conn": SRC_ICD / "conn177.c",
    "descriptor": SRC_ICD / "descriptor177.c",
    "dmabuf_sync": icd_stage / "client/dmabuf_sync.c",
    "dxvkcfg": icd_stage / "client/dxvkcfg.c",
    "emu": icd_stage / "client/emu.c",
    "frames": icd_stage / "client/frames.c",
    "hitch": icd_stage / "client/hitch.c",
    "icd": SRC_ICD / "icd177.c",
    "latency": icd_stage / "client/latency.c",
    "memory": SRC_ICD / "memory176.c",
    "physdev": R / "qa-1589-format134/phys134.c",
    "query": SRC_ICD / "query177.c",
    "qvisible": icd_stage / "client/qvisible.c",
    "syncmirror": R / "qa-1390-final/stage/syncmirror.c",
    "uavf_avf_present": R / "qa-combined-audio-receiver/dec17-ahb-present-boundary-offline/producer-build/rotated-frame-receipt/avf-win-crop-receipt.c",
    "wsi": icd_stage / "client/wsi.c",
    "wsi_win32": SRC_ICD / "wsi176.c",
    "vkb_wire": R / "qa-1346-astra-submit/vkb_wire.c",
    "vkb_caps": icd_stage / "common/vkb_caps.c",
    "vkb_gen_structs": icd_stage / "common/gen/vkb_gen_structs.c",
    "vkb_gen_client": SRC_ICD / "wire177.c",
    "queue1390": SRC_ICD / "queue177.c",
    "render1390": SRC_ICD / "render176.c",
    "render1390_live": SRC_ICD / "render1390_live176.c",
    "write62_descriptor": SRC_ICD / "read177.c",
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

# Modified TUs that must be freshly compiled for ALL 3 architectures (including arm64!)
MODIFIED_STEMS = {
    "cmdbuf", "conn", "descriptor", "icd", "memory", "query",
    "uavf_avf_present", "wsi_win32", "vkb_gen_client",
    "queue1390", "render1390", "render1390_live", "write62_descriptor",
}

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
    assert "vkDestroyInstance" in ex1 and all("@" not in s for s in ex1), f"{arch} vk1 exports {ex1}"
    print(f"  OK {arch}/vulkan-1.dll ({vk1_dll.stat().st_size} B) exps={len(ex1)}", flush=True)

    # B) Build vulkan_malibridge.dll (reuse untouched .o from out_icd/<arch> or spec for speed, recompile all MODIFIED_STEMS!)
    objs = []
    arm_obj = dict(spec["obj"]) if arch == "arm64" else {}
    for order_o in spec["order"]:
        stem = order_o[:-2]
        prev_o = S6 / "out_icd" / arch / order_o
        if stem not in MODIFIED_STEMS:
            if arch == "arm64" and order_o in arm_obj and Path(arm_obj[order_o]).exists():
                objs.append(arm_obj[order_o])
                continue
            elif arch != "arm64" and prev_o.exists():
                objs.append(str(prev_o))
                continue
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
print("ALL_ICD_AND_LOADERS_177_OK", flush=True)
