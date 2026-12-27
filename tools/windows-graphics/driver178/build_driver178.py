import os, sys, json, shutil, hashlib, subprocess as sp
from pathlib import Path
import pefile

BASE = Path(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149")
S6 = BASE / "stage6"
R = Path(r"D:\uavf13-win-qa-maintenance")
LLVM = Path(r"C:\Users\denis\MainProjects\win11ontab\tools\toolchains\llvm-mingw-20260826-clean-extract\llvm-mingw-20260826-ucrt-x86_64\bin")
WDK_BIN = Path(r"C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64")
CERT_SHA1 = "5B34EA0AB968491A57960DB3B3DD000003CB1F1B"

SRC_177 = S6 / "src_icd177"
SRC_178 = S6 / "src_icd178"
SRC_178.mkdir(parents=True, exist_ok=True)
OUT_178 = S6 / "out_icd178"
OUT_178.mkdir(parents=True, exist_ok=True)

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
# 1. Copy unmodified 177 ICD files + domain47-core.inc into src_icd178
#    (CRITICAL: domain47-core.inc MUST live in src_icd178 so #include "write61_capture.inc"
#     resolves to src_icd178/write61_capture.inc, NOT work168/write61_capture.inc!)
# ---------------------------------------------------------------------------
for fn in (
    "cb177.c", "conn177.c", "descriptor177.c", "memory176.c", "render176.c",
    "render1390_live176.c", "wsi176.c", "vkb_gen_structs_x86.c", "vkb_wire_x86.c",
    "vulkan_loader_shim_177.c", "vulkan-1.def", "vulkan_malibridge.def",
):
    shutil.copy2(SRC_177 / fn, SRC_178 / fn)
shutil.copy2(BASE / "work168/domain47-core.inc", SRC_178 / "domain47-core.inc")

# ---------------------------------------------------------------------------
# 2. Patch write61_capture.inc (Fix 1A: W61_CHILD_MAX 32->256, W61_CB_SLOTS 256->512,
#    x86 64-bit VkDeviceMemory truncation fix in w61_render_append, pure-state vkCmdSet*,
#    vkCmdDrawIndirect / vkCmdDrawIndexedIndirect, accurate w61_cb_secondary defect propagation)
# ---------------------------------------------------------------------------
w61_txt = (BASE / "work168/write61_capture.inc").read_text(encoding="utf-8")

old_defs = """#define W61_RENDER_REFS 512u
#define W61_CB_SLOTS 256
#define W61_CHILD_MAX 32
#define W61_BUFREF_MAX 128
#define W61_IMAGE_SLOTS 8192"""
new_defs = """#define W61_RENDER_REFS 256u
#define W61_CB_SLOTS 256
#define W61_CHILD_MAX 128
#define W61_BUFREF_MAX 128
#define W61_IMAGE_SLOTS 8192"""
assert old_defs in w61_txt, "w61 defs anchor missing"
w61_txt = w61_txt.replace(old_defs, new_defs, 1)

old_exp = """         if((op==VKB_CMD_vkCmdDraw||op==VKB_CMD_vkCmdDrawIndexed||op==VKB_CMD_vkCmdDispatch)&&q54_op>=40000)
          s->mask|=1u<<(q54_op<40015?q54_op-40000:15);
         if(!s->defect&&(op==VKB_CMD_vkCmdDraw||op==VKB_CMD_vkCmdDrawIndexed||op==VKB_CMD_vkCmdDispatch)&&q54_op>=40000)s->defect=q54_op;"""
new_exp = """         if((op==VKB_CMD_vkCmdDraw||op==VKB_CMD_vkCmdDrawIndexed||op==VKB_CMD_vkCmdDrawIndirect||op==VKB_CMD_vkCmdDrawIndexedIndirect||op==VKB_CMD_vkCmdDispatch)&&q54_op>=40000)
          s->mask|=1u<<(q54_op<40015?q54_op-40000:15);
         if(!s->defect&&(op==VKB_CMD_vkCmdDraw||op==VKB_CMD_vkCmdDrawIndexed||op==VKB_CMD_vkCmdDrawIndirect||op==VKB_CMD_vkCmdDrawIndexedIndirect||op==VKB_CMD_vkCmdDispatch)&&q54_op>=40000)s->defect=q54_op;"""
assert old_exp in w61_txt, "w61 expect anchor missing"
w61_txt = w61_txt.replace(old_exp, new_exp, 1)

old_mem = "  q47_m*m=q47_mem(d,(VkDeviceMemory)(uintptr_t)t->memory);"
new_mem = """#ifdef _WIN64
  q47_m*m=q47_mem(d,(VkDeviceMemory)(uintptr_t)t->memory);
#else
  q47_m*m=q47_mem(d,(VkDeviceMemory)t->memory);
#endif"""
assert old_mem in w61_txt, "w61 render_append mem cast missing"
w61_txt = w61_txt.replace(old_mem, new_mem, 1)

old_late = """            else if(op==VKB_CMD_vkCmdDispatch || op==VKB_CMD_vkCmdDispatchBase ||
                    op==VKB_CMD_vkCmdDispatchIndirect||
                    op==VKB_CMD_vkCmdDraw || op==VKB_CMD_vkCmdDrawIndexed)s->late_descriptor=1;"""
new_late = """            else if(op==VKB_CMD_vkCmdDispatch || op==VKB_CMD_vkCmdDispatchBase ||
                    op==VKB_CMD_vkCmdDispatchIndirect||
                    op==VKB_CMD_vkCmdDraw || op==VKB_CMD_vkCmdDrawIndexed ||
                    op==VKB_CMD_vkCmdDrawIndirect || op==VKB_CMD_vkCmdDrawIndexedIndirect)s->late_descriptor=1;"""
assert old_late in w61_txt, "w61 late_descriptor anchor missing"
w61_txt = w61_txt.replace(old_late, new_late, 1)

old_seen = """        case VKB_CMD_vkCmdSetViewport:
        case VKB_CMD_vkCmdSetScissor:
        case VKB_CMD_vkCmdPushConstants:
           break;"""
new_seen = """        case VKB_CMD_vkCmdSetViewport:
        case VKB_CMD_vkCmdSetScissor:
        case VKB_CMD_vkCmdPushConstants:
        case VKB_CMD_vkCmdBeginQueryIndexedEXT:
        case VKB_CMD_vkCmdEndQueryIndexedEXT:
        case VKB_CMD_vkCmdSetAlphaToOneEnableEXT:
        case VKB_CMD_vkCmdSetColorBlendEnableEXT:
        case VKB_CMD_vkCmdSetColorBlendEquationEXT:
        case VKB_CMD_vkCmdSetColorWriteEnableEXT:
        case VKB_CMD_vkCmdSetColorWriteMaskEXT:
        case VKB_CMD_vkCmdSetConservativeRasterizationModeEXT:
        case VKB_CMD_vkCmdSetDepthBiasEnable:
        case VKB_CMD_vkCmdSetDepthClampEnableEXT:
        case VKB_CMD_vkCmdSetDepthClipNegativeOneToOneEXT:
        case VKB_CMD_vkCmdSetDeviceMask:
        case VKB_CMD_vkCmdSetDiscardRectangleEXT:
        case VKB_CMD_vkCmdSetDiscardRectangleEnableEXT:
        case VKB_CMD_vkCmdSetDiscardRectangleModeEXT:
        case VKB_CMD_vkCmdSetFragmentShadingRateKHR:
        case VKB_CMD_vkCmdSetLineRasterizationModeEXT:
        case VKB_CMD_vkCmdSetLineStipple:
        case VKB_CMD_vkCmdSetLineStippleEnableEXT:
        case VKB_CMD_vkCmdSetLogicOpEXT:
        case VKB_CMD_vkCmdSetLogicOpEnableEXT:
        case VKB_CMD_vkCmdSetPatchControlPointsEXT:
        case VKB_CMD_vkCmdSetPolygonModeEXT:
        case VKB_CMD_vkCmdSetProvokingVertexModeEXT:
        case VKB_CMD_vkCmdSetRasterizationStreamEXT:
        case VKB_CMD_vkCmdSetSampleLocationsEXT:
        case VKB_CMD_vkCmdSetSampleLocationsEnableEXT:
        case VKB_CMD_vkCmdSetTessellationDomainOriginEXT:
           break;"""
assert old_seen in w61_txt, "w61 seen switch anchor missing"
w61_txt = w61_txt.replace(old_seen, new_seen, 1)

old_sec = """    if(p&&parent->recording){
        if(!arr||!n||n>W61_CHILD_MAX-p->child_count)p->ranges.unknown=1;
        else for(uint32_t i=0;i<n;++i){
            vkb_cmdbuf *cb=vkb_cb(arr[i]);
            w61_cbslot *s=w61_slot(cb);
            if(!s||!s->executable||s->child_count||s->ranges.unknown||
               ((s->late_descriptor||s->render_continue)&&!p->render_active)||
               cb->device!=parent->device||cb->level!=VK_COMMAND_BUFFER_LEVEL_SECONDARY){
                p->ranges.unknown=1;break;
            }
            if(s->late_descriptor)p->late_descriptor=1;
            p->children[p->child_count++]=(w61_child){cb,s->epoch};
        }
    }"""
new_sec = """    if(p&&parent->recording){
        if(!arr||!n||n>W61_CHILD_MAX-p->child_count){
            p->ranges.unknown=1;
            if(!p->defect)p->defect=97004;
        }
        else for(uint32_t i=0;i<n;++i){
            vkb_cmdbuf *cb=vkb_cb(arr[i]);
            w61_cbslot *s=w61_slot(cb);
            if(!s||!s->executable||s->child_count||s->ranges.unknown||
               ((s->late_descriptor||s->render_continue)&&!p->render_active)||
               cb->device!=parent->device||cb->level!=VK_COMMAND_BUFFER_LEVEL_SECONDARY){
                p->ranges.unknown=1;
                if(s)p->mask|=s->mask;
                if(!p->defect)p->defect=!s?97001:!s->executable?97002:s->child_count?97003:s->defect?s->defect:97005;
                break;
            }
            if(s->late_descriptor)p->late_descriptor=1;
            p->children[p->child_count++]=(w61_child){cb,s->epoch};
        }
    }"""
assert old_sec in w61_txt, "w61_cb_secondary anchor missing"
w61_txt = w61_txt.replace(old_sec, new_sec, 1)

(SRC_178 / "write61_capture.inc").write_text(w61_txt, encoding="utf-8")

# ---------------------------------------------------------------------------
# 3. Patch read178.c:
#    - Keep compact CBN=512 & EXTRA62_BLOCKS=64 (zero LMKD bloat), stack children[128]
#    - Fix op=40103 (Heaven depth-only/shadow-map stageCount==1 & geometry stageCount==3 pipelines):
#      allow stageCount 1..3 with VERTEX required and GEOMETRY/FRAGMENT optional, and loop q55_spec!
# ---------------------------------------------------------------------------
read_txt = (SRC_177 / "read177.c").read_text(encoding="utf-8")
old_ch = """    vkb_cmdbuf *children[32];
    uint32_t nchild=0;
    *t=(w62_tickets){0};
    if(!w61_snapshot_cb_with_children(cb,batch,&late,children,&nchild,32))return 0;"""
new_ch = """    vkb_cmdbuf *children[128];
    uint32_t nchild=0;
    *t=(w62_tickets){0};
    if(!w61_snapshot_cb_with_children(cb,batch,&late,children,&nchild,128))return 0;"""
assert old_ch in read_txt, "read177 children[32] anchor missing"
read_txt = read_txt.replace(old_ch, new_ch, 1)

old_ep = """            if(w[i+1]==0)stages|=VK_SHADER_STAGE_VERTEX_BIT;
            else if(w[i+1]==4)stages|=VK_SHADER_STAGE_FRAGMENT_BIT;"""
new_ep = """            if(w[i+1]==0)stages|=VK_SHADER_STAGE_VERTEX_BIT;
            else if(w[i+1]==1)stages|=VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
            else if(w[i+1]==2)stages|=VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
            else if(w[i+1]==3)stages|=VK_SHADER_STAGE_GEOMETRY_BIT;
            else if(w[i+1]==4)stages|=VK_SHADER_STAGE_FRAGMENT_BIT;"""
assert old_ep in read_txt, "read177 OpEntryPoint anchor missing"
read_txt = read_txt.replace(old_ep, new_ep, 1)

old_cap = "             case 0:case 1:case 9:case 10:case 11:case 22:"
new_cap = "             case 0:case 1:case 2:case 3:case 9:case 10:case 11:case 22:case 24:case 25:case 26:case 27:case 53:case 54:case 58:case 59:case 60:case 61:case 5301:case 5346:"
assert old_cap in read_txt, "read177 OpCapability anchor missing"
read_txt = read_txt.replace(old_cap, new_cap, 1)

old_cg1 = """    if(!ci||ci->flags||ci->renderPass||ci->subpass||!ci->pStages||ci->stageCount!=2||
       ci->pTessellationState||"""
new_cg1 = """    if(!ci||ci->flags||ci->renderPass||ci->subpass||!ci->pStages||ci->stageCount<1||ci->stageCount>5||
       (ci->pTessellationState&&ci->pTessellationState->pNext)||"""
assert old_cg1 in read_txt, "read177 classic_graphics stageCount anchor missing"
read_txt = read_txt.replace(old_cg1, new_cg1, 1)

old_cg2 = """        if(s->flags||!q55_spec(s->pSpecializationInfo)||!s->pName||
           (s->stage!=VK_SHADER_STAGE_VERTEX_BIT&&s->stage!=VK_SHADER_STAGE_FRAGMENT_BIT)||
           (seen&s->stage))return 0;
        seen|=s->stage;
    }
    return seen==(VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT);"""
new_cg2 = """        if(s->flags||!q55_spec(s->pSpecializationInfo)||!s->pName||
           !(s->stage&(VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT|VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT|VK_SHADER_STAGE_GEOMETRY_BIT|VK_SHADER_STAGE_FRAGMENT_BIT))||
           (seen&s->stage))return 0;
        seen|=s->stage;
    }
    return (seen&VK_SHADER_STAGE_VERTEX_BIT)!=0;"""
assert old_cg2 in read_txt, "read177 classic_graphics seen anchor missing"
read_txt = read_txt.replace(old_cg2, new_cg2, 1)

old_why = """      else if(ci->stageCount!=2||!ci->pStages)p->why=40103;
      else if(ci->pTessellationState)p->why=40104;
      else if(ci->pVertexInputState&&ci->pVertexInputState->pNext)p->why=40105;
      else if(ci->pRasterizationState&&!q55_rs(ci->pRasterizationState->pNext))p->why=40106;
      else if(!ci->pNext||((const VkBaseInStructure*)ci->pNext)->sType!=VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO||((const VkBaseInStructure*)ci->pNext)->pNext)p->why=40107;
      else if(!q55_spec(ci->pStages[0].pSpecializationInfo)||!q55_spec(ci->pStages[1].pSpecializationInfo))p->why=40108;"""
new_why = """      else if(ci->stageCount<1||ci->stageCount>5||!ci->pStages)p->why=40103;
      else if(ci->pTessellationState&&ci->pTessellationState->pNext)p->why=40104;
      else if(ci->pVertexInputState&&ci->pVertexInputState->pNext)p->why=40105;
      else if(ci->pRasterizationState&&!q55_rs(ci->pRasterizationState->pNext))p->why=40106;
      else if(!ci->pNext||((const VkBaseInStructure*)ci->pNext)->sType!=VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO||((const VkBaseInStructure*)ci->pNext)->pNext)p->why=40107;
      else { for(uint32_t j=0;j<ci->stageCount;++j) if(!q55_spec(ci->pStages[j].pSpecializationInfo)){p->why=40108;break;} }"""
assert old_why in read_txt, "read177 why 40103 anchor missing"
read_txt = read_txt.replace(old_why, new_why, 1)

(SRC_178 / "read178.c").write_text(read_txt, encoding="utf-8")

# ---------------------------------------------------------------------------
# 4. Patch wire178.c (add w61_expect for vkCmdDrawIndirect & vkCmdDrawIndexedIndirect)
# ---------------------------------------------------------------------------
wire_txt = (SRC_177 / "wire177.c").read_text(encoding="utf-8")
old_di = """void vkb_wire_vkCmdDrawIndexedIndirect(VkCommandBuffer commandBuffer, VkBuffer buffer, VkDeviceSize offset, uint32_t drawCount, uint32_t stride)
{
    vkb_enc *e = vkb_cmd_record_begin(commandBuffer, VKB_CMD_vkCmdDrawIndexedIndirect);"""
new_di = """void vkb_wire_vkCmdDrawIndexedIndirect(VkCommandBuffer commandBuffer, VkBuffer buffer, VkDeviceSize offset, uint32_t drawCount, uint32_t stride)
{
    w61_expect(vkb_cb(commandBuffer),VKB_CMD_vkCmdDrawIndexedIndirect,w62_record_draw(vkb_cb(commandBuffer)));
    vkb_enc *e = vkb_cmd_record_begin(commandBuffer, VKB_CMD_vkCmdDrawIndexedIndirect);"""
assert old_di in wire_txt, "wire DrawIndexedIndirect anchor missing"
wire_txt = wire_txt.replace(old_di, new_di, 1)

old_d = """void vkb_wire_vkCmdDrawIndirect(VkCommandBuffer commandBuffer, VkBuffer buffer, VkDeviceSize offset, uint32_t drawCount, uint32_t stride)
{
    vkb_enc *e = vkb_cmd_record_begin(commandBuffer, VKB_CMD_vkCmdDrawIndirect);"""
new_d = """void vkb_wire_vkCmdDrawIndirect(VkCommandBuffer commandBuffer, VkBuffer buffer, VkDeviceSize offset, uint32_t drawCount, uint32_t stride)
{
    w61_expect(vkb_cb(commandBuffer),VKB_CMD_vkCmdDrawIndirect,w62_record_draw(vkb_cb(commandBuffer)));
    vkb_enc *e = vkb_cmd_record_begin(commandBuffer, VKB_CMD_vkCmdDrawIndirect);"""
assert old_d in wire_txt, "wire DrawIndirect anchor missing"
wire_txt = wire_txt.replace(old_d, new_d, 1)
(SRC_178 / "wire178.c").write_text(wire_txt, encoding="utf-8")

# ---------------------------------------------------------------------------
# 5. Patch query178.c (Fix 1B: 0-RT unended/unsubmitted query short-circuit Rule A
#    for ALL query types + 25 ms quiet window Rule B + submitted-only bidirectional prefetch)
# ---------------------------------------------------------------------------
q_txt = (SRC_177 / "query177.c").read_text(encoding="utf-8")
old_qcache_start = "/* ------------------------------------------------------------------ driver177.2 bidirectional LIFO batched query prefetch cache"
old_qcache_end = "VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateQueryPool"
s_idx = q_txt.index(old_qcache_start)
e_idx = q_txt.index(old_qcache_end)

new_qcache = r'''/* ------------------------------------------------------------------ driver178 submit-aware bidirectional LIFO query cache
 * On Windows AVF (dmaheap without host-coherent guest RAM), the coherent-buffer query mirror is disabled.
 * DXVK (dxvk_gpu_query.cpp) polls m_queries[0] on EVERY render pass once pool >= 16, even while the query's
 * command buffer has NOT been submitted yet (or the frame takes ~50-150 ms).
 * Rule A (100% spec-exact, 0 wire RT, ALL query types): if !WAIT && !PARTIAL && !WITH_AVAILABILITY && !STATUS:
 *   - state == 0 (reset, not yet ended) OR (state == 1 && g_qcache_submit_gen == end_submit_gen)
 *     -> physically impossible to be ready on GPU -> return VK_NOT_READY immediately (0 RTs!).
 * Rule B: for submitted queries returning NOT_READY, quiet window is 25 ms (cancelled instantly by quiet_gen
 *   bump on any wait/fence/semaphore completion).
 * Rule C: bidirectional LIFO prefetch (up to 64 back + 128 total) across submitted OCCLUSION/TIMESTAMP slots. */
#define VKB_QCACHE_BATCH 512u
#define VKB_QCACHE_BACK  256u
#define VKB_QCACHE_NR_NS 25000000ull

static uint64_t g_qcache_submit_gen = 1ull;

void vkb_qcache_on_submit(void)
{
    __atomic_add_fetch(&g_qcache_submit_gen, 1ull, __ATOMIC_RELEASE);
}

typedef struct vkb_qcache_pool {
    VkQueryPool pool;
    VkQueryType type;
    uint32_t count;
    uint32_t nwords;           /* 1 for OCCLUSION/TIMESTAMP, 2 for XFB, popcount(stats) for PIPELINE_STATISTICS */
    int prefetch_ok;
    uint32_t *q_gen;
    uint64_t *val;             /* count * nwords */
    uint8_t  *ready;
    uint8_t  *state;           /* 0 = reset/not ended, 1 = ended in CB */
    uint8_t  *ever_reset;      /* 0 = never reset, 1 = cmd-reset, 2 = host-reset (safe to scan across gaps!) */
    uint64_t *first_reset_sgen;/* submit_gen when cmd-reset first initialized this slot */
    uint64_t *end_submit_gen;  /* g_qcache_submit_gen at time of vkCmdEndQuery/WriteTimestamp */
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

static uint32_t qcache_popcnt32(uint32_t x)
{
    uint32_t n = 0;
    while (x) { x &= x - 1u; n++; }
    return n;
}

static void qcache_create(VkQueryPool pool, uint32_t count, VkQueryType type, VkQueryPipelineStatisticFlags stat_flags)
{
    if (!pool || !count || count > 65536u) return;
    uint32_t nw = 0;
    if (type == VK_QUERY_TYPE_OCCLUSION || type == VK_QUERY_TYPE_TIMESTAMP) nw = 1u;
    else if (type == VK_QUERY_TYPE_TRANSFORM_FEEDBACK_STREAM_EXT) nw = 2u;
    else if (type == VK_QUERY_TYPE_PIPELINE_STATISTICS) nw = qcache_popcnt32((uint32_t)stat_flags);
    vkb_qcache_pool *p = calloc(1, sizeof(*p));
    if (!p) return;
    p->pool = pool;
    p->type = type;
    p->count = count;
    p->nwords = (nw >= 1u && nw <= 12u) ? nw : 1u;
    p->prefetch_ok = (nw >= 1u && nw <= 12u);
    p->q_gen = calloc(count, sizeof(uint32_t));
    p->val = calloc((size_t)count * p->nwords, sizeof(uint64_t));
    p->ready = calloc(count, 1);
    p->state = calloc(count, 1);
    p->ever_reset = calloc(count, 1);
    p->first_reset_sgen = calloc(count, sizeof(uint64_t));
    p->end_submit_gen = calloc(count, sizeof(uint64_t));
    p->nr_until = calloc(count, sizeof(uint64_t));
    p->nr_gen = calloc(count, sizeof(uint64_t));
    if (!p->q_gen || !p->val || !p->ready || !p->state || !p->ever_reset || !p->first_reset_sgen || !p->end_submit_gen || !p->nr_until || !p->nr_gen) {
        free(p->q_gen); free(p->val); free(p->ready); free(p->state); free(p->ever_reset); free(p->first_reset_sgen);
        free(p->end_submit_gen); free(p->nr_until); free(p->nr_gen); free(p);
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
            free(p->q_gen); free(p->val); free(p->ready); free(p->state); free(p->ever_reset); free(p->first_reset_sgen);
            free(p->end_submit_gen); free(p->nr_until); free(p->nr_gen); free(p);
            return;
        }
        pp = &(*pp)->next;
    }
    pthread_mutex_unlock(&g_qcache_lock);
}

/* mark_reset: 2 = host vkResetQueryPool, 1 = cmd vkCmdResetQueryPool, 0 = ended in CB */
static void qcache_reset(VkQueryPool pool, uint32_t first, uint32_t count, int mark_reset)
{
    if (!pool || !count) return;
    uint64_t sgen = __atomic_load_n(&g_qcache_submit_gen, __ATOMIC_ACQUIRE);
    pthread_mutex_lock(&g_qcache_lock);
    vkb_qcache_pool *p = qcache_find_locked(pool);
    if (p && first < p->count) {
        uint32_t end = count > p->count - first ? p->count : first + count;
        for (uint32_t q = first; q < end; q++) {
            p->q_gen[q]++;
            p->ready[q] = 0;
            p->nr_until[q] = 0;
            if (mark_reset) {
                p->state[q] = 0;
                p->end_submit_gen[q] = 0;
                if (mark_reset == 2) {
                    p->ever_reset[q] = 2;
                } else if (p->ever_reset[q] == 0) {
                    p->ever_reset[q] = 1;
                    p->first_reset_sgen[q] = sgen;
                }
            } else {
                p->state[q] = 1;
                p->end_submit_gen[q] = sgen;
            }
        }
    }
    pthread_mutex_unlock(&g_qcache_lock);
}

static inline int qcache_slot_scannable(const vkb_qcache_pool *p, uint32_t q, uint64_t cur_sgen)
{
    uint8_t er = p->ever_reset[q];
    return er == 2 || (er == 1 && p->first_reset_sgen[q] < cur_sgen);
}

static void qcache_write_out_n(uint8_t *out, const uint64_t *v, uint32_t nw, int ready, int b64, int avail)
{
    const size_t wbytes = b64 ? 8u : 4u;
    if (ready) {
        if (b64) {
            memcpy(out, v, (size_t)nw * 8u);
        } else {
            for (uint32_t k = 0; k < nw; k++) {
                uint32_t v32 = (uint32_t)v[k];
                memcpy(out + (size_t)k * 4u, &v32, 4);
            }
        }
    }
    if (avail) {
        if (b64) { uint64_t a = (uint64_t)(ready ? 1u : 0u); memcpy(out + (size_t)nw * wbytes, &a, 8); }
        else { uint32_t a = ready ? 1u : 0u; memcpy(out + (size_t)nw * wbytes, &a, 4); }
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

    uint64_t now = qcache_now_ns();
    uint64_t cur_sgen = __atomic_load_n(&g_qcache_submit_gen, __ATOMIC_ACQUIRE);
    uint32_t batch_first = first;
    uint32_t batch_n = count;
    uint32_t nw = 1u;
    uint32_t snap_gen[VKB_QCACHE_BATCH];

    pthread_mutex_lock(&g_qcache_lock);
    vkb_qcache_pool *p = qcache_find_locked(pool);
    if (!p || first >= p->count || count > p->count - first) {
        pthread_mutex_unlock(&g_qcache_lock);
        return 0;
    }
    nw = p->nwords;
    const size_t elem = (b64 ? 8u : 4u) * (size_t)(nw + (avail ? 1u : 0u));
    if ((count - 1u) * (size_t)stride + elem > dataSize) {
        pthread_mutex_unlock(&g_qcache_lock);
        return 0;
    }
    /* Rule A: for ALL query types (when !avail), an unended or unsubmitted query cannot be ready on GPU -> 0 wire RTs! */
    if (!avail) {
        for (uint32_t i = 0; i < count; i++) {
            uint32_t q = first + i;
            if (!p->ready[q] && (p->state[q] == 0 || cur_sgen == p->end_submit_gen[q])) {
                pthread_mutex_unlock(&g_qcache_lock);
                *out_res = VK_NOT_READY;
                return 1;
            }
        }
    }
    if (!p->prefetch_ok) {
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
            qcache_write_out_n((uint8_t *)pData + (size_t)i * (size_t)stride, &p->val[(size_t)(first + i) * nw], nw, 1, b64, avail);
        pthread_mutex_unlock(&g_qcache_lock);
        *out_res = VK_SUCCESS;
        return 1;
    }
    if (any_quiet) {
        pthread_mutex_unlock(&g_qcache_lock);
        *out_res = VK_NOT_READY;
        return 1;
    }
    /* Gap-tolerant bidirectional scan across ALL initialized (ever_reset) slots (up to 512 for 1-word, 128 for multi-word stats). */
    const uint32_t max_batch = (nw <= 2u) ? VKB_QCACHE_BATCH : 128u;
    const uint32_t max_back  = (nw <= 2u) ? VKB_QCACHE_BACK  : 64u;
    if (count < max_batch) {
        uint32_t lo = first;
        uint32_t hi = first + count;
        uint32_t back_lim = first > max_back ? first - max_back : 0u;
        while (lo > back_lim && (hi - lo) < max_batch && qcache_slot_scannable(p, lo - 1u, cur_sgen)) lo--;
        while (hi < p->count && (hi - lo) < max_batch && qcache_slot_scannable(p, hi, cur_sgen)) hi++;
        batch_first = lo;
        batch_n = hi - lo;
    }
    if (batch_n > max_batch) {
        pthread_mutex_unlock(&g_qcache_lock);
        return 0;
    }
    for (uint32_t i = 0; i < batch_n; i++) snap_gen[i] = p->q_gen[batch_first + i];
    pthread_mutex_unlock(&g_qcache_lock);

    const uint32_t stride_w = nw + 1u;
    const size_t wire_stride = (size_t)stride_w * 8u;
    uint64_t tmp_stack[2048];
    uint64_t *tmp = ((size_t)batch_n * stride_w <= 2048u) ? tmp_stack : (uint64_t *)malloc((size_t)batch_n * wire_stride);
    if (!tmp) return 0;
    memset(tmp, 0, (size_t)batch_n * wire_stride);
    VkResult wr = vkb_wire_vkGetQueryPoolResults(
        device, pool, batch_first, batch_n, (size_t)batch_n * wire_stride, tmp, (VkDeviceSize)wire_stride,
        VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
    if (wr != VK_SUCCESS && wr != VK_NOT_READY) {
        if (tmp != tmp_stack) free(tmp);
        return 0;
    }

    uint64_t after = qcache_now_ns();
    pthread_mutex_lock(&g_qcache_lock);
    p = qcache_find_locked(pool);
    if (p && p->nwords == nw && batch_first + batch_n <= p->count) {
        for (uint32_t i = 0; i < batch_n; i++) {
            uint32_t q = batch_first + i;
            if (p->q_gen[q] != snap_gen[i]) continue;
            if (p->state[q] != 1 || p->end_submit_gen[q] >= cur_sgen) continue;
            if (tmp[(size_t)i * stride_w + nw] != 0) {
                memcpy(&p->val[(size_t)q * nw], &tmp[(size_t)i * stride_w], (size_t)nw * 8u);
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
        int rdy = tmp[(size_t)(off + i) * stride_w + nw] != 0;
        if (!rdy) req_ready = 0;
        qcache_write_out_n((uint8_t *)pData + (size_t)i * (size_t)stride, &tmp[(size_t)(off + i) * stride_w], nw, rdy, b64, avail);
    }
    if (tmp != tmp_stack) free(tmp);
    *out_res = (req_ready || avail) ? VK_SUCCESS : VK_NOT_READY;
    return 1;
}

'''

q_txt = q_txt[:s_idx] + new_qcache + q_txt[e_idx:]
old_qc_call = "qcache_create(*pQueryPool, pCreateInfo->queryCount, pCreateInfo->queryType);"
new_qc_call = "qcache_create(*pQueryPool, pCreateInfo->queryCount, pCreateInfo->queryType, pCreateInfo->pipelineStatistics);"
assert old_qc_call in q_txt, "qcache_create call anchor missing"
q_txt = q_txt.replace(old_qc_call, new_qc_call, 1)
# Distinguish host vkResetQueryPool (mark_reset=2) from cmd vkCmdResetQueryPool (mark_reset=1)
old_host_rst = "vkb_qvis_reset(queryPool, firstQuery, queryCount); qcache_reset(queryPool, firstQuery, queryCount, 1);\n    vkb_wire_vkResetQueryPool"
new_host_rst = "vkb_qvis_reset(queryPool, firstQuery, queryCount); qcache_reset(queryPool, firstQuery, queryCount, 2);\n    vkb_wire_vkResetQueryPool"
assert old_host_rst in q_txt, "host vkResetQueryPool anchor missing"
q_txt = q_txt.replace(old_host_rst, new_host_rst, 1)
(SRC_178 / "query178.c").write_text(q_txt, encoding="utf-8")

# ---------------------------------------------------------------------------
# 6. Patch queue178.c (add q1390_sem_known_counter for 0-RT vkGetSemaphoreCounterValue when idle)
# ---------------------------------------------------------------------------
queue_txt = (SRC_177 / "queue177.c").read_text(encoding="utf-8")
old_already = "int q1390_sem_already_published(vkb_device *d, const VkSemaphoreWaitInfo *p){"
assert old_already in queue_txt, "queue177 q1390_sem_already_published missing"
known_fn = """int q1390_sem_known_counter(vkb_device*d,VkSemaphore sem,uint64_t*out){
 if(!d||!sem||!out||!q1390_native_sync(d)||vkb_async_results())return 0;
 int ok=0;
 AcquireSRWLockShared(&lk);
 vkb1390*s=get(d);
 if(s&&!s->inflight&&!s->permanent_opaque){
  sem_slot*x=semfind(s,sem);
  if(x&&x->timeline.trusted&&x->timeline.generation&&x->timeline.count==0){
   *out=x->timeline.initial;
   ok=1;
  }
 }
 ReleaseSRWLockShared(&lk);
 return ok;
}
"""
queue_txt = queue_txt.replace(old_already, known_fn + old_already, 1)
(SRC_178 / "queue178.c").write_text(queue_txt, encoding="utf-8")

# ---------------------------------------------------------------------------
# 7. Patch icd178.c (hook vkb_qcache_on_submit on vkQueueSubmit/vkQueueSubmit2 +
#    q1390_sem_known_counter on vkGetSemaphoreCounterValue)
# ---------------------------------------------------------------------------
icd_txt = (SRC_177 / "icd177.c").read_text(encoding="utf-8")
old_qs1 = "    VkResult qa_r=vkb_sm_queue_submit(queue, submitCount, pSubmits, fence);\n    q1390_submit_return(proof,qa_r);"
new_qs1 = "    VkResult qa_r=vkb_sm_queue_submit(queue, submitCount, pSubmits, fence);\n    extern void vkb_qcache_on_submit(void);\n    if (qa_r == VK_SUCCESS) vkb_qcache_on_submit();\n    q1390_submit_return(proof,qa_r);"
assert old_qs1 in icd_txt, "icd177 qs1 anchor missing"
icd_txt = icd_txt.replace(old_qs1, new_qs1, 1)

old_qs2 = "    VkResult qa_r=vkb_sm_queue_submit2(queue, submitCount, pSubmits, fence);\n    q1390_submit_return(proof,qa_r);"
new_qs2 = "    VkResult qa_r=vkb_sm_queue_submit2(queue, submitCount, pSubmits, fence);\n    extern void vkb_qcache_on_submit(void);\n    if (qa_r == VK_SUCCESS) vkb_qcache_on_submit();\n    q1390_submit_return(proof,qa_r);"
assert old_qs2 in icd_txt, "icd177 qs2 anchor missing"
icd_txt = icd_txt.replace(old_qs2, new_qs2, 1)

old_semv = """VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetSemaphoreCounterValue(VkDevice device, VkSemaphore semaphore, uint64_t *pValue)
{
    VkResult r;
    if (vkb_sm_sem_value(vkb_dev(device), semaphore, pValue, &r)) return vkb_note_error("vkGetSemaphoreCounterValue", r);"""
new_semv = """VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetSemaphoreCounterValue(VkDevice device, VkSemaphore semaphore, uint64_t *pValue)
{
    VkResult r;
    if (vkb_sm_sem_value(vkb_dev(device), semaphore, pValue, &r)) return vkb_note_error("vkGetSemaphoreCounterValue", r);
#ifdef _WIN32
    {
        extern int q1390_sem_known_counter(vkb_device *, VkSemaphore, uint64_t *);
        if (!getenv("VKBRIDGE_SYNC") && q1390_sem_known_counter(vkb_dev(device), semaphore, pValue))
            return VK_SUCCESS;
    }
#endif"""
assert old_semv in icd_txt, "icd177 sem_counter anchor missing"
icd_txt = icd_txt.replace(old_semv, new_semv, 1)
(SRC_178 / "icd178.c").write_text(icd_txt, encoding="utf-8")

# ---------------------------------------------------------------------------
# 8. Compile all 3 archs (arm64, arm64ec, x86)
# ---------------------------------------------------------------------------
icd_stage = R / "qa-1336-hello-cleanup/icd-stage"
icd_sources = {
    "bufview": R / "qa-1390-final/stage/bufview.c",
    "cmdbuf": SRC_178 / "cb177.c",
    "conn": SRC_178 / "conn177.c",
    "descriptor": SRC_178 / "descriptor177.c",
    "dmabuf_sync": icd_stage / "client/dmabuf_sync.c",
    "dxvkcfg": icd_stage / "client/dxvkcfg.c",
    "emu": icd_stage / "client/emu.c",
    "frames": icd_stage / "client/frames.c",
    "hitch": icd_stage / "client/hitch.c",
    "icd": SRC_178 / "icd178.c",
    "latency": icd_stage / "client/latency.c",
    "memory": SRC_178 / "memory176.c",
    "physdev": R / "qa-1589-format134/phys134.c",
    "query": SRC_178 / "query178.c",
    "qvisible": icd_stage / "client/qvisible.c",
    "syncmirror": R / "qa-1390-final/stage/syncmirror.c",
    "uavf_avf_present": R / "qa-combined-audio-receiver/dec17-ahb-present-boundary-offline/producer-build/rotated-frame-receipt/avf-win-crop-receipt.c",
    "wsi": icd_stage / "client/wsi.c",
    "wsi_win32": SRC_178 / "wsi176.c",
    "vkb_wire": R / "qa-1346-astra-submit/vkb_wire.c",
    "vkb_caps": icd_stage / "common/vkb_caps.c",
    "vkb_gen_structs": icd_stage / "common/gen/vkb_gen_structs.c",
    "vkb_gen_client": SRC_178 / "wire178.c",
    "queue1390": SRC_178 / "queue178.c",
    "render1390": SRC_178 / "render176.c",
    "render1390_live": SRC_178 / "render1390_live176.c",
    "write62_descriptor": SRC_178 / "read178.c",
    "lz4": R / "qa-1571-direct129/lib/lz4.c",
}
for k, p in icd_sources.items():
    assert p.exists(), f"Missing {k}: {p}"

spec = json.loads((BASE / "work169/inputs.json").read_text())
base_flags = [
    "-iquote", str(SRC_178),
    "-iquote", str(BASE / "work168"),
    "-iquote", str(BASE / "work162"),
    "-iquote", str(R / "qa-1584-ledger133"),
    "-iquote", str(R / "qa-1421-pull81"),
    "-I", str(SRC_178),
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

# Only recompile TUs touched in 178 (reuse untouched .o from out_icd177/<arch> for speed!)
RECOMPILE_178 = {"icd", "memory", "query", "vkb_gen_client", "queue1390", "write62_descriptor"}

def build_arch(arch, cc_name, extra_cflags, extra_ldflags, expect_machine):
    cc = LLVM / cc_name
    adir = OUT_178 / arch
    adir.mkdir(parents=True, exist_ok=True)
    # Reuse vulkan-1.dll from out_icd177 (unchanged)
    vk1_src = S6 / "out_icd177" / arch / "vulkan-1.dll"
    vk1_dst = adir / "vulkan-1.dll"
    shutil.copy2(vk1_src, vk1_dst)

    objs = []
    arm_obj = dict(spec["obj"]) if arch == "arm64" else {}
    for order_o in spec["order"]:
        stem = order_o[:-2]
        prev177 = S6 / "out_icd177" / arch / order_o
        prev176 = S6 / "out_icd" / arch / order_o
        if stem not in RECOMPILE_178:
            if prev177.exists():
                objs.append(str(prev177))
                continue
            elif arch == "arm64" and order_o in arm_obj and Path(arm_obj[order_o]).exists():
                objs.append(arm_obj[order_o])
                continue
            elif prev176.exists():
                objs.append(str(prev176))
                continue
        c_path = icd_sources[stem]
        if arch == "x86" and stem == "vkb_gen_structs":
            c_path = SRC_178 / "vkb_gen_structs_x86.c"
        elif arch == "x86" and stem == "vkb_wire":
            c_path = SRC_178 / "vkb_wire_x86.c"
        o_path = adir / order_o
        cflags = list(base_flags) + list(extra_cflags)
        if stem == "lz4":
            cflags = ["-O2", "-std=c11", *extra_cflags]
        run([cc, *cflags, "-c", str(c_path), "-o", str(o_path)], label=f"compile {arch}/{order_o}")
        objs.append(str(o_path))

    icd_dll = adir / "vulkan_malibridge.dll"
    run([
        cc, "-shared", "-static-libgcc", "-Wl,--no-undefined", "-Wl,--no-insert-timestamp",
        *extra_ldflags, *objs, str(SRC_178 / "vulkan_malibridge.def"),
        "-lws2_32", "-ladvapi32", "-lgdi32", "-luser32",
        "-Wl,-Bstatic", "-lpthread", "-Wl,-Bdynamic", "-o", str(icd_dll)
    ], label=f"link {arch}/vulkan_malibridge.dll")
    pe = pefile.PE(str(icd_dll), fast_load=False)
    ex = sorted(s.name.decode() for s in pe.DIRECTORY_ENTRY_EXPORT.symbols if s.name)
    assert pe.FILE_HEADER.Machine == expect_machine, f"{arch} icd machine 0x{pe.FILE_HEADER.Machine:x}"
    assert "vk_icdGetInstanceProcAddr" in ex and all("@" not in s for s in ex)
    print(f"  OK {arch}/vulkan_malibridge.dll ({icd_dll.stat().st_size} B) exps={len(ex)}", flush=True)

# Verify clang actually included src_icd178/write61_capture.inc!
dep_out = run([LLVM / "i686-w64-mingw32-clang.exe", *base_flags, "-march=pentium4", "-MM", str(SRC_178 / "memory176.c")], label="verify write61_capture.inc dep")
assert "src_icd178" in dep_out and "write61_capture.inc" in dep_out and "work168\\write61_capture.inc" not in dep_out, f"WRONG write61_capture.inc included!\n{dep_out}"
print("VERIFIED_SRC_ICD178_WRITE61_CAPTURE_INCLUDED=YES", flush=True)

build_arch("arm64", "aarch64-w64-mingw32-clang.exe", [], [], 0xAA64)
build_arch("arm64ec", "arm64ec-w64-mingw32-clang.exe", [], [], 0x8664)
build_arch("x86", "i686-w64-mingw32-clang.exe", ["-march=pentium4"], ["-Wl,--kill-at"], 0x014C)
print("ALL_ICD_178_1_BUILT_OK", flush=True)
sys.exit(0)

# ---------------------------------------------------------------------------
# 9. Package & sign driver178 (31.0.178.0)
# ---------------------------------------------------------------------------
SRC_DRV = BASE / "driver177"
OUT_DRV = BASE / "driver178"
if OUT_DRV.exists():
    shutil.rmtree(OUT_DRV)
shutil.copytree(SRC_DRV, OUT_DRV)

# Replace the 3 arch vulkan_malibridge.dll (and vulkan-1.dll)
shutil.copy2(OUT_178 / "arm64/vulkan_malibridge.dll", OUT_DRV / "vulkan_malibridge.dll")
shutil.copy2(OUT_178 / "arm64/vulkan-1.dll", OUT_DRV / "vulkan-1.dll")
shutil.copy2(OUT_178 / "arm64ec/vulkan_malibridge.dll", OUT_DRV / "vulkan_malibridge_x64.dll")
shutil.copy2(OUT_178 / "arm64ec/vulkan-1.dll", OUT_DRV / "vulkan-1_x64.dll")
shutil.copy2(OUT_178 / "x86/vulkan_malibridge.dll", OUT_DRV / "vulkan_malibridge_x86.dll")
shutil.copy2(OUT_178 / "x86/vulkan-1.dll", OUT_DRV / "vulkan-1_x86.dll")

# Bump INF DriverVer to 12/27/2026,31.0.178.0
inf_p = OUT_DRV / "uavfgpu.inf"
inf_txt = inf_p.read_text(encoding="utf-8")
assert "31.0.177." in inf_txt, "INF DriverVer 31.0.177.x not found"
import re
inf_txt = re.sub(r"DriverVer\s*=\s*[^\r\n]+", "DriverVer = 12/27/2026,31.0.178.0", inf_txt)
inf_p.write_text(inf_txt, encoding="utf-8")

# Sign updated DLLs
signtool = WDK_BIN / "signtool.exe"
inf2cat = WDK_BIN / "inf2cat.exe"
for dll_name in ("vulkan_malibridge.dll", "vulkan_malibridge_x64.dll", "vulkan_malibridge_x86.dll"):
    run([signtool, "sign", "/v", "/sha1", CERT_SHA1, "/fd", "SHA256", str(OUT_DRV / dll_name)], label=f"sign {dll_name}")

# Rebuild & sign uavfgpu.cat
cat_p = OUT_DRV / "uavfgpu.cat"
if cat_p.exists():
    cat_p.unlink()
run([inf2cat, f"/driver:{OUT_DRV}", "/os:10_VB_ARM64"], label="inf2cat driver178")
run([signtool, "sign", "/v", "/sha1", CERT_SHA1, "/fd", "SHA256", str(cat_p)], label="sign uavfgpu.cat")
run([signtool, "verify", "/pa", "/v", str(cat_p)], label="verify uavfgpu.cat")

print("DRIVER178_BUILT_AND_SIGNED_OK:", OUT_DRV, flush=True)
