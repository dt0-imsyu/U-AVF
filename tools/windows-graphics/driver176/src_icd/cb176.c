/* SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 ASEbrahim and MaliBridge contributors
 *
 * Command buffers: vkCmd* calls are encoded into the command buffer's own stream (no round trip
 * each); vkEndCommandBuffer sends the stream in one message and the server replays it.
 *
 * Stream entry: u32 command id, u32 payload bytes, payload (8-aligned), padded to 8.
 */
#define _GNU_SOURCE
#include "vkb_client.h"
#include "gen/vkb_client_gen.h"

#include <stdlib.h>
#include <string.h>
#include "domain47.h"
#include "write61_capture.h"
#include "write62_descriptor.h"

static __thread vkb_cmdbuf *tls_encoding;

int vkb_cb_begin_is_secondary(const VkCommandBufferBeginInfo *s)
{
    (void)s;
    return tls_encoding && tls_encoding->level == VK_COMMAND_BUFFER_LEVEL_SECONDARY;
}

vkb_enc *vkb_cmd_record_begin(VkCommandBuffer commandBuffer, uint32_t cmd)
{
    vkb_cmdbuf *cb = vkb_cb(commandBuffer);
    if (!cb->recording) {
        VKB_ONCE(VKB_LOG_WARN, "%s on a command buffer that is not recording (ignored; logged once)", vkb_cmd_names[cmd]);
        return NULL;
    }
    w61_cmd_seen(cb,cmd);
    vkb_enc *e = &cb->stream;
    /* entries start 8-aligned */
    while (e->len & 7) vkb_enc_u8(e, 0);
    vkb_enc_u32(e, cmd);
    vkb_enc_u32(e, 0);
    cb->entry = e->len;
    return e;
}

void vkb_cmd_record_end(VkCommandBuffer commandBuffer)
{
    vkb_cmdbuf *cb = vkb_cb(commandBuffer);
    vkb_enc *e = &cb->stream;
    if (e->oom) {
        cb->broken = 1;
        return;
    }
    if (e->nfds) {
        VKB_ERR("internal: a recorded command carries a file descriptor");
        cb->broken = 1;
        e->nfds = 0;
    }
    uint32_t n = (uint32_t)(e->len - cb->entry);
    memcpy(e->buf + cb->entry - 4, &n, 4);
}

static void stream_reset(vkb_cmdbuf *cb)
{
    if (cb->stream.cap > (8u << 20)) {
        vkb_enc_free(&cb->stream);
        vkb_enc_init(&cb->stream);
    } else {
        vkb_enc_reset(&cb->stream);
    }
    cb->recording = 0;
    cb->broken = 0;
}

/* ------------------------------------------------------------------ pools */

static vkb_cmdpool *pool_get(vkb_device *dev, VkCommandPool pool, int create)
{
    vkb_cmdpool *p = vkb_map_get(&dev->pools, (uint64_t)pool);
    if (!p && create) {
        p = calloc(1, sizeof(*p));
        p->family = UINT32_MAX;
        vkb_map_put(&dev->pools, (uint64_t)pool, p);
    }
    return p;
}

static void cmdbuf_free(vkb_cmdbuf *cb)
{
    w61_cb_reset(cb);
    w62_forget_cb(cb);
    vkb_enc_free(&cb->stream);
    free(cb->qops);
    free(cb->evops);
    free(cb);
}

void vkb_cmdpool_free(vkb_cmdpool *p)
{
    vkb_cmdbuf *cb = p->head;
    while (cb) {
        vkb_cmdbuf *n = cb->pool_next;
        cmdbuf_free(cb);
        cb = n;
    }
    free(p);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateCommandPool(VkDevice device, const VkCommandPoolCreateInfo *pCreateInfo,
                                                          const VkAllocationCallbacks *pAllocator, VkCommandPool *pCommandPool)
{
    VkResult r = vkb_wire_vkCreateCommandPool(device, pCreateInfo, pAllocator, pCommandPool);
    if (r != VK_SUCCESS) return r;
    vkb_device *dev = vkb_dev(device);
    pthread_mutex_lock(&dev->lock);
    vkb_cmdpool *p = pool_get(dev, *pCommandPool, 1);
    if (p) p->family = pCreateInfo->queueFamilyIndex;
    pthread_mutex_unlock(&dev->lock);
    return r;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkAllocateCommandBuffers(VkDevice device, const VkCommandBufferAllocateInfo *pAllocateInfo,
                                                               VkCommandBuffer *pCommandBuffers)
{
    VkResult r = vkb_wire_vkAllocateCommandBuffers(device, pAllocateInfo, pCommandBuffers);
    if (r != VK_SUCCESS) {
        for (uint32_t i = 0; i < pAllocateInfo->commandBufferCount; i++) pCommandBuffers[i] = VK_NULL_HANDLE;
        return r;
    }
    vkb_device *dev = vkb_dev(device);
    pthread_mutex_lock(&dev->lock);
    vkb_cmdpool *p = pool_get(dev, pAllocateInfo->commandPool, 1);
    for (uint32_t i = 0; i < pAllocateInfo->commandBufferCount; i++) {
        vkb_cmdbuf *cb = vkb_cb(pCommandBuffers[i]);
        if (!cb) continue;
        cb->pool = pAllocateInfo->commandPool;
        cb->level = pAllocateInfo->level;
        cb->family = p->family;
        cb->pool_next = p->head;
        cb->pool_prev = NULL;
        if (p->head) p->head->pool_prev = cb;
        p->head = cb;
    }
    pthread_mutex_unlock(&dev->lock);
    return VK_SUCCESS;
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkFreeCommandBuffers(VkDevice device, VkCommandPool commandPool, uint32_t commandBufferCount,
                                                       const VkCommandBuffer *pCommandBuffers)
{
    vkb_wire_vkFreeCommandBuffers(device, commandPool, commandBufferCount, pCommandBuffers);
    vkb_device *dev = vkb_dev(device);
    pthread_mutex_lock(&dev->lock);
    vkb_cmdpool *p = pool_get(dev, commandPool, 0);
    for (uint32_t i = 0; i < commandBufferCount; i++) {
        vkb_cmdbuf *cb = vkb_cb(pCommandBuffers[i]);
        if (!cb) continue;
        if (p) {
            if (cb->pool_prev) cb->pool_prev->pool_next = cb->pool_next;
            else if (p->head == cb) p->head = cb->pool_next;
            if (cb->pool_next) cb->pool_next->pool_prev = cb->pool_prev;
        }
        cmdbuf_free(cb);
    }
    pthread_mutex_unlock(&dev->lock);
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkDestroyCommandPool(VkDevice device, VkCommandPool commandPool, const VkAllocationCallbacks *pAllocator)
{
    if (!commandPool) return;
    vkb_wire_vkDestroyCommandPool(device, commandPool, pAllocator);
    vkb_device *dev = vkb_dev(device);
    pthread_mutex_lock(&dev->lock);
    vkb_cmdpool *p = vkb_map_remove(&dev->pools, (uint64_t)commandPool);
    pthread_mutex_unlock(&dev->lock);
    if (p) vkb_cmdpool_free(p);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkResetCommandPool(VkDevice device, VkCommandPool commandPool, VkCommandPoolResetFlags flags)
{
    VkResult r = vkb_wire_vkResetCommandPool(device, commandPool, flags);
    vkb_device *dev = vkb_dev(device);
    pthread_mutex_lock(&dev->lock);
    vkb_cmdpool *p = pool_get(dev, commandPool, 0);
    for (vkb_cmdbuf *cb = p ? p->head : NULL; cb; cb = cb->pool_next) {
        w61_cb_reset(cb);
        w62_forget_cb(cb);
        stream_reset(cb);
        vkb_query_cb_clear(cb);
        vkb_sm_cb_clear(cb);
    }
    pthread_mutex_unlock(&dev->lock);
    return r;
}

/* ------------------------------------------------------------------ recording */

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBeginCommandBuffer(VkCommandBuffer commandBuffer, const VkCommandBufferBeginInfo *pBeginInfo)
{
    vkb_cmdbuf *cb = vkb_cb(commandBuffer);
    stream_reset(cb);
    vkb_query_cb_clear(cb);
    vkb_sm_cb_clear(cb);
    vkb_qvis_cb_begin(cb);
    q47_begin(cb);
    w61_cb_begin(cb);
    w62_begin_cb(cb);
    cb->recording = 1;
    {
        int cont = pBeginInfo && (pBeginInfo->flags & VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT);
        int inh_ok = !pBeginInfo || !pBeginInfo->pInheritanceInfo || !pBeginInfo->pInheritanceInfo->pNext;
        if (pBeginInfo && pBeginInfo->pInheritanceInfo && pBeginInfo->pInheritanceInfo->pNext) {
            const VkBaseInStructure *inext = pBeginInfo->pInheritanceInfo->pNext;
            if (inext->sType == VK_STRUCTURE_TYPE_COMMAND_BUFFER_INHERITANCE_RENDERING_INFO && !inext->pNext)
                inh_ok = 1;
        }
        int ok = pBeginInfo && !pBeginInfo->pNext && inh_ok &&
                 (!cont || (cb->level == VK_COMMAND_BUFFER_LEVEL_SECONDARY && pBeginInfo->pInheritanceInfo != NULL));
        if (ok && cont) {
            extern void w61_set_render_continue(vkb_cmdbuf *, int);
            w61_set_render_continue(cb, 1);
        }
        w61_expect(cb, VKB_CMD_vkBeginCommandBuffer, ok);
    }
    vkb_enc *e = vkb_cmd_record_begin(commandBuffer, VKB_CMD_vkBeginCommandBuffer);
    vkb_enc_u64(e, cb->obj.remote);
    tls_encoding = cb;
    /* As the generated decoder reads a pointer parameter: present flag, count, elements. Without
     * the count the server decoded garbage (RADV shrugged; Mali crashed in vkBeginCommandBuffer).
     * VKBRIDGE_TEST_BEGIN_NOCOUNT=1 (host tests only, begin_encoding_test.sh) leaves it out again,
     * as the bridge copy of 2026-10-10 did, to check that the server refuses such a begin. */
    static int nocount = -1;
    if (nocount < 0) nocount = getenv("VKBRIDGE_TEST_BEGIN_NOCOUNT") && atoi(getenv("VKBRIDGE_TEST_BEGIN_NOCOUNT")) == 1;
    vkb_enc_u8(e, pBeginInfo != NULL);
    if (pBeginInfo) {
        if (!nocount) vkb_enc_u32(e, 1);
        vkb_enc_VkCommandBufferBeginInfo(e, pBeginInfo);
    }
    tls_encoding = NULL;
    vkb_cmd_record_end(commandBuffer);
    return cb->broken ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEndCommandBuffer(VkCommandBuffer commandBuffer)
{
    vkb_cmdbuf *cb = vkb_cb(commandBuffer);
    if (!cb->recording) return VK_SUCCESS;
    vkb_query_cb_end(cb);
    vkb_sm_cb_end(cb);
    vkb_qvis_cb_end(cb);
    cb->recording = 0;
    if (cb->broken || cb->stream.oom) {
        VKB_ERR("command buffer could not be recorded (out of memory)");
        stream_reset(cb);
        return VK_ERROR_OUT_OF_HOST_MEMORY;
    }
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkEndCommandBuffer, cb->obj.table);
    vkb_enc_u64(&c.e, cb->obj.remote);
    vkb_enc_blob(&c.e, cb->stream.buf ? cb->stream.buf : (const void *)"", cb->stream.len);
    VkResult r = VK_ERROR_DEVICE_LOST;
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
    w61_cb_end(cb,r==VK_SUCCESS&&!vkb_async_results());
    return vkb_note_lost("vkEndCommandBuffer", r);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkResetCommandBuffer(VkCommandBuffer commandBuffer, VkCommandBufferResetFlags flags)
{
    w61_cb_reset(vkb_cb(commandBuffer));
    w62_forget_cb(vkb_cb(commandBuffer));
    stream_reset(vkb_cb(commandBuffer));
    vkb_query_cb_clear(vkb_cb(commandBuffer));
    vkb_sm_cb_clear(vkb_cb(commandBuffer));
    return vkb_wire_vkResetCommandBuffer(commandBuffer, flags);
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkCmdExecuteCommands(VkCommandBuffer commandBuffer, uint32_t commandBufferCount,
                                                       const VkCommandBuffer *pCommandBuffers)
{
    w61_expect(vkb_cb(commandBuffer),VKB_CMD_vkCmdExecuteCommands,1);
    vkb_wire_vkCmdExecuteCommands(commandBuffer, commandBufferCount, pCommandBuffers);
    w61_cb_secondary(vkb_cb(commandBuffer),commandBufferCount,pCommandBuffers);
    for (uint32_t i = 0; i < commandBufferCount; i++)
        if (pCommandBuffers[i]) {
            vkb_query_cb_execute(vkb_cb(commandBuffer), vkb_cb(pCommandBuffers[i]));
            vkb_sm_cb_execute(vkb_cb(commandBuffer), vkb_cb(pCommandBuffers[i]));
            vkb_qvis_cb_execute(vkb_cb(commandBuffer), vkb_cb(pCommandBuffers[i]));
            q47_secondary(vkb_cb(commandBuffer),vkb_cb(pCommandBuffers[i]));
        }
}

/* Debug labels never reach the driver. */
VKAPI_ATTR void VKAPI_CALL vkb_ep_vkCmdBeginDebugUtilsLabelEXT(VkCommandBuffer commandBuffer, const VkDebugUtilsLabelEXT *pLabelInfo)
{
    (void)commandBuffer;
    (void)pLabelInfo;
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkCmdEndDebugUtilsLabelEXT(VkCommandBuffer commandBuffer)
{
    (void)commandBuffer;
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkCmdInsertDebugUtilsLabelEXT(VkCommandBuffer commandBuffer, const VkDebugUtilsLabelEXT *pLabelInfo)
{
    (void)commandBuffer;
    (void)pLabelInfo;
}

#include "q1545.h"
extern void* q1478lane(void);
extern int q1545lane(void*);
/* A globally configured visibility fallback is not itself a query.
 * Accept only streams with no query, conditional, secondary or event commands;
 * always preserve vkb_qvis_cb_end and the normal vkb_qvis_submit path. */
#ifdef QA79_CAPTURE
#include "etw79.h"
static void q1551mark(uint32_t status){
 Q79 m={begin79(),0,96,status,(ULONG)vkb_qvis_on(),0,0,0};end79(&m);
}
#else
static void q1551mark(uint32_t status){(void)status;}
#endif
static int q1545csop(uint32_t op){
 switch(op){
  case VKB_CMD_vkCmdBeginConditionalRenderingEXT:
  case VKB_CMD_vkCmdBeginQuery:
  case VKB_CMD_vkCmdBeginQueryIndexedEXT:
  case VKB_CMD_vkCmdCopyQueryPoolResults:
  case VKB_CMD_vkCmdEndConditionalRenderingEXT:
  case VKB_CMD_vkCmdEndQuery:
  case VKB_CMD_vkCmdEndQueryIndexedEXT:
  case VKB_CMD_vkCmdExecuteCommands:
  case VKB_CMD_vkCmdResetEvent:
  case VKB_CMD_vkCmdResetEvent2:
  case VKB_CMD_vkCmdResetQueryPool:
  case VKB_CMD_vkCmdSetEvent:
  case VKB_CMD_vkCmdSetEvent2:
  case VKB_CMD_vkCmdWaitEvents:
  case VKB_CMD_vkCmdWaitEvents2:
  case VKB_CMD_vkCmdWriteTimestamp:
  case VKB_CMD_vkCmdWriteTimestamp2:
   return 0;
  default:return 1;
 }
}
static int q1545rec(vkb_device*d,VkCommandBuffer h,q1545record*r){
 if(!d||!h||!r)return 0;
 vkb_cmdbuf*cb=vkb_cb(h);
 if(cb->level!=VK_COMMAND_BUFFER_LEVEL_PRIMARY||cb->device!=d||cb->obj.table!=d->obj.table||
    !cb->recording||cb->broken||cb->stream.oom||cb->stream.nfds||cb->stream.len>Q1545_CBMAX||
    !cb->stream.buf||cb->nqops||cb->nevops||cb->rendering_suspends)return 0;
 *r=(q1545record){cb->stream.buf,(uint32_t)cb->stream.len,cb->obj.remote};
 return q1545shape(r,VKB_CMD_vkBeginCommandBuffer,VKB_CMD_COUNT,q1545csop);
}
VkBool32 VKAPI_CALL uavfVkCanSubmitPair1545(VkDevice device,VkCommandBuffer a,VkCommandBuffer b){
 unsigned why=0;
 q1545record x,y;
 if(!device||!a||!b||a==b)why=1;
 else if(vkb_async_results())why=2;
 else if(!q1545lane(q1478lane()))why=3;
 else if(!q1545rec(vkb_dev(device),a,&x))why=4;
 else if(!q1545rec(vkb_dev(device),b,&y))why=5;
 else if(x.remote==y.remote||vkb_cb(a)->family!=vkb_cb(b)->family)why=6;
 q1551mark(why);
 return why==0?VK_TRUE:VK_FALSE;
}
int q1545prepare(vkb_queue*q,VkCommandBuffer a,VkCommandBuffer b,q1545job*j){
 if(!q||!q->device||!j||!a||!b||a==b||vkb_async_results()||!q1545lane(q1478lane())){q1551mark(7);return 0;}
 if(!q1545rec(q->device,a,&j->rec[0])||!q1545rec(q->device,b,&j->rec[1])||
    j->rec[0].remote==j->rec[1].remote||vkb_cb(a)->family!=q->family||vkb_cb(b)->family!=q->family){q1551mark(8);return 0;}
 /* Eligible recordings have no query/event fixups and no visibility probe;
  * keep the end callbacks in the original order nevertheless. */
 for(int k=0;k<2;k++){
  vkb_cmdbuf*cb=vkb_cb(k?b:a);vkb_query_cb_end(cb);vkb_sm_cb_end(cb);vkb_qvis_cb_end(cb);
  cb->recording=0;
 }
 return 1;
}
void q1545publish(q1545job*j,VkCommandBuffer a,VkCommandBuffer b){
 for(unsigned k=0;k<2;k++){
  vkb_cmdbuf*cb=vkb_cb(k?b:a);
  int ok=j->checked&&j->done>k;
  stream_reset(cb);q47_end(cb,ok);w61_cb_end(cb,ok);
 }
}

