
/* Scratch observer. No ack implies execution or completion. */
#include "write61_capture.h"
#include "render1390_live.h"
#include "obs130.h"
#define W61_RENDER_REFS 256u
#define W61_CB_SLOTS 256
#define W61_CHILD_MAX 128
#define W61_BUFREF_MAX 128
#define W61_IMAGE_SLOTS 8192
typedef struct {vkb_cmdbuf *cb;uint64_t epoch;} w61_child;
typedef struct {
    VkBuffer handle;
    uint64_t birth,tag,base,length;
    VkDeviceMemory memory;
} w61_saved_binding;
typedef struct {
    vkb_cmdbuf *cb;
    uint64_t epoch;
    uint32_t defect,mask,source; uint32_t conditional, child_count, ref_count, executable, late_descriptor;
    w61_batch ranges;
    ops130 obs130;
    uint32_t render_active,render_continue,render_count;
    qr_write *render_ref;
    w61_child children[W61_CHILD_MAX];
    w61_saved_binding refs[W61_BUFREF_MAX];
} w61_cbslot;
typedef struct {vkb_device *dev;VkImage image;w61_copy_format format;} w61_islot;
static w61_cbslot w61_cbslots[W61_CB_SLOTS];
/* Bound the per-buffer table without clearing stale entries at each begin.
 * q47_lock protects the slot. Only [0,render_count) belongs to this epoch. */
static qr_write render_storage[W61_CB_SLOTS][W61_RENDER_REFS];
static w61_islot w61_images[W61_IMAGE_SLOTS];
static uint64_t w61_epoch;

static w61_cbslot* w61_slot(vkb_cmdbuf *cb)
{
    if(!cb)return NULL;
    uintptr_t u=(uintptr_t)cb;
    w61_cbslot *s=w61_cbslots+((u>>4)^(u>>14))%W61_CB_SLOTS;
    for(unsigned k=0;k<8;k++,s=s+1==w61_cbslots+W61_CB_SLOTS?w61_cbslots:s+1)
        if(s->cb==cb)return s;
    return NULL;
}
#include "cb.inc"
#include "domain130.inc"
void w61_cb_begin(vkb_cmdbuf *cb)
{
    AcquireSRWLockExclusive(&q47_lock);
    uintptr_t u=(uintptr_t)cb;
    w61_cbslot *s=w61_cbslots+((u>>4)^(u>>14))%W61_CB_SLOTS;
    w61_cbslot *matched=w61_slot(cb);
    if(matched)s=matched;
    else for(unsigned k=0;k<8;k++){
        w61_cbslot*t=w61_cbslots+(((u>>4)^(u>>14))+k)%W61_CB_SLOTS;
        if(!t->cb){s=t;break;}
        if(t->epoch<s->epoch)s=t;
    }
    *s=(w61_cbslot){.cb=cb,.epoch=++w61_epoch,.render_ref=render_storage[s-w61_cbslots]};
    if(!s->epoch)s->ranges.unknown=1;
    ReleaseSRWLockExclusive(&q47_lock);
}
void w61_cb_reset(vkb_cmdbuf *cb)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *s=w61_slot(cb);
    if(s)s->cb=NULL; /* reuse cannot retain previous instructions */
    ReleaseSRWLockExclusive(&q47_lock);
}
void w61_cb_end(vkb_cmdbuf *cb,int ack)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *s=w61_slot(cb);
    if(s){s->executable=!!ack;if(s->conditional||s->render_active)s->ranges.unknown=1;}
    ReleaseSRWLockExclusive(&q47_lock);
}
void w61_expect(vkb_cmdbuf *cb,uint32_t op,int valid)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *s=w61_slot(cb);
    if(s&&cb->recording){
        if(!valid||(s->conditional&&s->conditional!=op)){
         if((op==VKB_CMD_vkCmdDraw||op==VKB_CMD_vkCmdDrawIndexed||op==VKB_CMD_vkCmdDrawIndirect||op==VKB_CMD_vkCmdDrawIndexedIndirect||op==VKB_CMD_vkCmdDispatch)&&q54_op>=40000)
          s->mask|=1u<<(q54_op<40015?q54_op-40000:15);
         if(!s->defect&&(op==VKB_CMD_vkCmdDraw||op==VKB_CMD_vkCmdDrawIndexed||op==VKB_CMD_vkCmdDrawIndirect||op==VKB_CMD_vkCmdDrawIndexedIndirect||op==VKB_CMD_vkCmdDispatch)&&q54_op>=40000)s->defect=q54_op;
         s->ranges.unknown=1;
        }
        s->conditional=op;
    }
    ReleaseSRWLockExclusive(&q47_lock);
}


/* This is appended after w61_slot and before w61_cmd_seen in write61_capture.inc.
 * Never hold sr_lock while taking q47_lock; qr_runtime_render_begin copies
 * input handles/snapshots before the capture lock and holds neither on return. */
void w61_render_begin(vkb_cmdbuf*cb,const VkRenderingInfo*info){
 qr_scope snap=qr_runtime_render_begin(cb->device,info);
 AcquireSRWLockExclusive(&q47_lock);
 w61_cbslot*s=w61_slot(cb);
 if(s&&cb->recording){
  if(!snap.known)s->mask|=1u<<31;
  if(!snap.known||s->render_active||(s->conditional&&s->conditional!=VKB_CMD_vkCmdBeginRendering))s->ranges.unknown=1;
  else{
   s->render_active=1;
   for(unsigned j=0;j<snap.count;j++){
    const qr_write*t=&snap.target[j];unsigned k=0;
    for(;k<s->render_count;k++)
     if(s->render_ref[k].view==t->view&&s->render_ref[k].view_gen==t->view_gen&&
        s->render_ref[k].memory_gen==t->memory_gen)break;
    if(k==s->render_count){
     if(k==W61_RENDER_REFS){if(!s->defect)s->defect=41001;s->ranges.unknown=1;break;}
     s->render_ref[s->render_count++]=*t;
    }
   }
  }
  s->conditional=VKB_CMD_vkCmdBeginRendering;
 }
 ReleaseSRWLockExclusive(&q47_lock);
}
/* Image transitions, copies, resolves and clears may write. Track the entire
 * proven destination allocation extent, never assume the layout is inert. */
void q54_image_write(vkb_cmdbuf*cb,uint32_t op,VkImage image){
 extern qr_write q54_image_target(vkb_device*,VkImage);
 qr_write v=q54_image_target(cb->device,image);
 AcquireSRWLockExclusive(&q47_lock);
 w61_cbslot*s=w61_slot(cb);
 if(s&&cb->recording){
  if(v.mode==QR_UNKNOWN&&v.image_gen==4)x82mark(s,image,op);
  if(v.mode==QR_UNKNOWN)s->mask|=1u<<(16+(v.image_gen<15?(unsigned)v.image_gen:0));
  if(v.mode==QR_UNKNOWN)s->ranges.unknown=1;
  else if(s->conditional&&s->conditional!=op){
   if(!s->defect)s->defect=41002;
   s->ranges.unknown=1;
  }
  else{
   unsigned j=0;
   for(;j<s->render_count;j++){
    const qr_write *t=s->render_ref+j;
    if(!t->view&&t->image==v.image&&t->image_gen==v.image_gen&&t->memory_gen==v.memory_gen&&t->epoch==v.epoch)break;
   }
   if(j==s->render_count){if(j==W61_RENDER_REFS){if(!s->defect)s->defect=41003;s->ranges.unknown=1;}else s->render_ref[s->render_count++]=v;}
  }
  if(s->ranges.unknown&&!s->defect)s->defect=v.mode==QR_UNKNOWN&&v.image_gen?50000+(unsigned)v.image_gen:op+(v.mode==QR_UNKNOWN?10000:20000);
  s->conditional=op;
 }
 ReleaseSRWLockExclusive(&q47_lock);
}
void w61_render_end(vkb_cmdbuf*cb){
 AcquireSRWLockExclusive(&q47_lock);
 w61_cbslot*s=w61_slot(cb);
 if(s&&cb->recording){
  if(!s->render_active||(s->conditional&&s->conditional!=VKB_CMD_vkCmdEndRendering))s->ranges.unknown=1;
  s->render_active=0;s->conditional=VKB_CMD_vkCmdEndRendering;
 }
 ReleaseSRWLockExclusive(&q47_lock);
}
void w61_set_render_continue(vkb_cmdbuf*cb,int enable){
 AcquireSRWLockExclusive(&q47_lock);w61_cbslot*s=w61_slot(cb);
 if(s&&cb->recording&&cb->level==VK_COMMAND_BUFFER_LEVEL_SECONDARY)s->render_continue=!!enable;
 ReleaseSRWLockExclusive(&q47_lock);
}
int w61_render_scope_ready(vkb_cmdbuf*cb){
 AcquireSRWLockShared(&q47_lock);w61_cbslot*s=w61_slot(cb);
 int ok=s&&cb->recording&&!s->ranges.unknown&&
   ((cb->level==VK_COMMAND_BUFFER_LEVEL_PRIMARY&&s->render_active)||
    (cb->level==VK_COMMAND_BUFFER_LEVEL_SECONDARY&&s->render_continue));
 ReleaseSRWLockShared(&q47_lock);return ok;
}
/* Caller already holds q47_lock, do not call the lock-taking generation API.
 * Take the attachment registry lock only to copy/revalidate. Ordinary Vulkan
 * external lifetime synchronization covers the interval until submit. */
static int w61_render_append(vkb_device*d,w61_batch*b,const w61_cbslot*s){
 for(unsigned j=0;j<s->render_count;j++){
  const qr_write*t=&s->render_ref[j];
  if(!qr_runtime_revalidate(d,t))return w61_fail(b);
  if(t->mode==QR_PRIVATE_REMOTE)continue;
#ifdef _WIN64
  q47_m*m=q47_mem(d,(VkDeviceMemory)(uintptr_t)t->memory);
#else
  q47_m*m=q47_mem(d,(VkDeviceMemory)t->memory);
#endif
  if(t->mode!=QR_AVF_SHADOW||!m||!m->eligible||m->opaque||t->hi>m->n||!m->tag)return w61_fail(b);
  q60_src|=8;if(!w61_append(b,&(w61_range){t->memory,m->tag,t->lo,t->hi,W61_BOUNDED}))return 0;
 }
 return 1;
}

void w61_cmd_seen(vkb_cmdbuf *cb,uint32_t op)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *s=w61_slot(cb);
    if(s){
        note130(&s->obs130,op);
        if(s->conditional){
            if(s->conditional!=op)s->ranges.unknown=1;
            else if(op==VKB_CMD_vkCmdDispatch || op==VKB_CMD_vkCmdDispatchBase ||
                    op==VKB_CMD_vkCmdDispatchIndirect||
                    op==VKB_CMD_vkCmdDraw || op==VKB_CMD_vkCmdDrawIndexed ||
                    op==VKB_CMD_vkCmdDrawIndirect || op==VKB_CMD_vkCmdDrawIndexedIndirect)s->late_descriptor=1;
            s->conditional=0;
        }else switch(op){
        case VKB_CMD_vkBeginCommandBuffer:
        case VKB_CMD_vkCmdBindPipeline:
        case VKB_CMD_vkCmdBindDescriptorSets:
        /* No mapped-memory destination: state changes, index binding and
         * query pool-only operations. CopyQueryPoolResults remains opaque. */
        case VKB_CMD_vkCmdBindIndexBuffer2:
        case VKB_CMD_vkCmdSetDepthClipEnableEXT:
        case VKB_CMD_vkCmdSetAlphaToCoverageEnableEXT:
        case VKB_CMD_vkCmdSetRasterizationSamplesEXT:
        case VKB_CMD_vkCmdSetSampleMaskEXT:
        case VKB_CMD_vkCmdBeginQuery:
        case VKB_CMD_vkCmdEndQuery:
        case VKB_CMD_vkCmdResetQueryPool:
        case VKB_CMD_vkCmdWriteTimestamp:
        case VKB_CMD_vkCmdWriteTimestamp2:
        case VKB_CMD_vkCmdSetEvent:
        case VKB_CMD_vkCmdResetEvent:
        case VKB_CMD_vkCmdResetEvent2:
        case VKB_CMD_vkCmdBindIndexBuffer:
        case VKB_CMD_vkCmdBindVertexBuffers:
        case VKB_CMD_vkCmdSetBlendConstants:
        case VKB_CMD_vkCmdSetDepthBias:
        case VKB_CMD_vkCmdSetDepthBounds:
        case VKB_CMD_vkCmdSetDepthBoundsTestEnable:
        case VKB_CMD_vkCmdSetDepthCompareOp:
        case VKB_CMD_vkCmdSetDepthTestEnable:
        case VKB_CMD_vkCmdSetDepthWriteEnable:
        case VKB_CMD_vkCmdSetCullMode:
        case VKB_CMD_vkCmdSetFrontFace:
        case VKB_CMD_vkCmdSetLineWidth:
        case VKB_CMD_vkCmdSetPrimitiveRestartEnable:
        case VKB_CMD_vkCmdSetPrimitiveTopology:
        case VKB_CMD_vkCmdSetRasterizerDiscardEnable:
        case VKB_CMD_vkCmdSetScissorWithCount:
        case VKB_CMD_vkCmdSetStencilCompareMask:
        case VKB_CMD_vkCmdSetStencilOp:
        case VKB_CMD_vkCmdSetStencilReference:
        case VKB_CMD_vkCmdSetStencilTestEnable:
        case VKB_CMD_vkCmdSetStencilWriteMask:
        case VKB_CMD_vkCmdSetViewportWithCount:
        case VKB_CMD_vkCmdBindVertexBuffers2:
        case VKB_CMD_vkCmdSetViewport:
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
           break;
        default:
           /* Any unseen command variant, draws/dispatch, images,
            * untracked descriptors, raw/pNext controls, etc. */
           s->ranges.unknown=1;
        }
        if(s->ranges.unknown&&!s->defect)s->defect=op;
    }
    ReleaseSRWLockExclusive(&q47_lock);
}
static w61_binding w61_resolve(w61_cbslot *s,vkb_device *d,VkBuffer b)
{
    q47_b *x=q47_buf(d,b);
    q47_m *m=x?q47_mem(d,x->m):NULL;
    if(!m||!m->eligible||m->opaque||x->opaque||!x->w61_birth||x->tag!=m->tag)return(w61_binding){0};
    uint32_t j=0;
    for(;j<s->ref_count;++j)
        if(s->refs[j].handle==b){
            const w61_saved_binding *t=s->refs+j;
            if(t->birth!=x->w61_birth||t->tag!=x->tag||t->base!=x->off||t->length!=x->n||t->memory!=x->m)
                return(w61_binding){0};
            break;
        }
    if(j==s->ref_count){
        if(j==W61_BUFREF_MAX)return(w61_binding){0};
        s->refs[s->ref_count++]=(w61_saved_binding){b,x->w61_birth,x->tag,x->off,x->n,x->m};
    }
    return(w61_binding){.owner=(uint64_t)x->m,.generation=m->tag,
        .memory_size=m->n,.base=x->off,.resource_size=x->n,.eligible=1};
}
int w61_buffer_snapshot(vkb_device *d,VkBuffer h,w61_binding *out,uint64_t *birth,uint64_t *usage)
{
    int ok=0;
    *out=(w61_binding){0};
    AcquireSRWLockExclusive(&q47_lock);
    q47_b *x=q47_buf(d,h);
    q47_m *m=x?q47_mem(d,x->m):NULL;
    if(m&&m->eligible&&!m->opaque&&!x->opaque&&x->tag==m->tag&&x->w61_birth){
        *out=(w61_binding){.owner=(uint64_t)x->m,.generation=m->tag,.memory_size=m->n,
                           .base=x->off,.resource_size=x->n,.eligible=1};
        *birth=x->w61_birth;
        *usage=x->usage;
        ok=w61_binding_valid(out);
    }
    ReleaseSRWLockExclusive(&q47_lock);
    return ok;
}

void w61_record_buffer(vkb_cmdbuf *cb,uint32_t op,VkBuffer dst,
                       VkDeviceSize off,VkDeviceSize len,int known)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *s=w61_slot(cb);
    if(s&&cb->recording){
        if(s->conditional&&s->conditional!=op)s->ranges.unknown=1;
        s->conditional=op;
        w61_binding v=w61_resolve(s,cb->device,dst);
        s->source|=1;if(!known)s->ranges.unknown=1;
        else if(op==VKB_CMD_vkCmdFillBuffer)w61_fill_buffer(&s->ranges,&v,off,len);
        else if(op==VKB_CMD_vkCmdUpdateBuffer)w61_update_buffer(&s->ranges,&v,off,len);
        else if(op==VKB_CMD_vkCmdCopyBuffer||op==VKB_CMD_vkCmdCopyBuffer2)
            w61_copy_buffer(&s->ranges,&v,off,len,1);
        else s->ranges.unknown=1;
    }
    ReleaseSRWLockExclusive(&q47_lock);
}
static w61_copy_format w61_format_of(VkFormat f)
{
    switch(f) {
    case VK_FORMAT_R8_UNORM:case VK_FORMAT_R8_SNORM:case VK_FORMAT_R8_UINT:case VK_FORMAT_R8_SINT:
        return(w61_copy_format){1,1,1,1,W61_COLOR,1};
    case VK_FORMAT_R8G8_UNORM:case VK_FORMAT_R8G8_SNORM:case VK_FORMAT_R8G8_UINT:case VK_FORMAT_R8G8_SINT:
    case VK_FORMAT_R16_UNORM:case VK_FORMAT_R16_SNORM:case VK_FORMAT_R16_UINT:case VK_FORMAT_R16_SINT:
    case VK_FORMAT_R16_SFLOAT:case VK_FORMAT_B5G6R5_UNORM_PACK16:case VK_FORMAT_R5G6B5_UNORM_PACK16:
    case VK_FORMAT_A1R5G5B5_UNORM_PACK16:case VK_FORMAT_B4G4R4A4_UNORM_PACK16:
        return(w61_copy_format){1,1,1,2,W61_COLOR,1};
    case VK_FORMAT_R8G8B8A8_UNORM:case VK_FORMAT_R8G8B8A8_SNORM:case VK_FORMAT_R8G8B8A8_SRGB:
    case VK_FORMAT_R8G8B8A8_UINT:case VK_FORMAT_R8G8B8A8_SINT:
    case VK_FORMAT_B8G8R8A8_UNORM:case VK_FORMAT_B8G8R8A8_SRGB:
    case VK_FORMAT_R16G16_UNORM:case VK_FORMAT_R16G16_SNORM:case VK_FORMAT_R16G16_UINT:
    case VK_FORMAT_R16G16_SINT:case VK_FORMAT_R16G16_SFLOAT:
    case VK_FORMAT_R32_UINT:case VK_FORMAT_R32_SINT:case VK_FORMAT_R32_SFLOAT:
    case VK_FORMAT_A2B10G10R10_UNORM_PACK32:case VK_FORMAT_A2B10G10R10_UINT_PACK32:
    case VK_FORMAT_B10G11R11_UFLOAT_PACK32:case VK_FORMAT_E5B9G9R9_UFLOAT_PACK32:
        return(w61_copy_format){1,1,1,4,W61_COLOR,1};
    case VK_FORMAT_R16G16B16A16_SFLOAT:case VK_FORMAT_R16G16B16A16_UNORM:
    case VK_FORMAT_R16G16B16A16_SNORM:case VK_FORMAT_R16G16B16A16_UINT:case VK_FORMAT_R16G16B16A16_SINT:
    case VK_FORMAT_R32G32_UINT:case VK_FORMAT_R32G32_SINT:case VK_FORMAT_R32G32_SFLOAT:
        return(w61_copy_format){1,1,1,8,W61_COLOR,1};
    case VK_FORMAT_R32G32B32A32_UINT:case VK_FORMAT_R32G32B32A32_SINT:case VK_FORMAT_R32G32B32A32_SFLOAT:
        return(w61_copy_format){1,1,1,16,W61_COLOR,1};
    case VK_FORMAT_BC1_RGB_UNORM_BLOCK:case VK_FORMAT_BC1_RGB_SRGB_BLOCK:
    case VK_FORMAT_BC1_RGBA_UNORM_BLOCK:case VK_FORMAT_BC1_RGBA_SRGB_BLOCK:
    case VK_FORMAT_BC4_UNORM_BLOCK:case VK_FORMAT_BC4_SNORM_BLOCK:
        return(w61_copy_format){4,4,1,8,W61_COLOR,1};
    case VK_FORMAT_BC2_UNORM_BLOCK:case VK_FORMAT_BC2_SRGB_BLOCK:
    case VK_FORMAT_BC3_UNORM_BLOCK:case VK_FORMAT_BC3_SRGB_BLOCK:
    case VK_FORMAT_BC5_UNORM_BLOCK:case VK_FORMAT_BC5_SNORM_BLOCK:
    case VK_FORMAT_BC6H_UFLOAT_BLOCK:case VK_FORMAT_BC6H_SFLOAT_BLOCK:
    case VK_FORMAT_BC7_UNORM_BLOCK:case VK_FORMAT_BC7_SRGB_BLOCK:
        return(w61_copy_format){4,4,1,16,W61_COLOR,1};
    default:return(w61_copy_format){0};
    }
}
static size_t w61_image_slot(vkb_device *d,VkImage i)
{
    uint64_t k=(uint64_t)i^((uintptr_t)d>>4);
    return ((k>>4)^(k>>15))%W61_IMAGE_SLOTS;
}
/* Metadata only, under q47_lock with primary. No inference after miss.
 * A new lifetime INVALIDATES old metadata even on unsupported create shape. */
#define Q71_NV 1024u
static w61_islot q71_victim[Q71_NV];
static unsigned q71_next;
static void q71_forget(vkb_device*d,VkImage i){
 for(unsigned j=0;j<Q71_NV;j++)
  if(q71_victim[j].dev==d&&(!i||q71_victim[j].image==i))q71_victim[j]=(w61_islot){0};
}
static w61_islot *q71_find(vkb_device*d,VkImage i,unsigned*source){
 w61_islot*s=w61_images+w61_image_slot(d,i);
 if(s->dev==d&&s->image==i)return s;
 if(i)for(unsigned j=0;j<Q71_NV;j++){
  w61_islot*v=q71_victim+j;
  if(v->dev==d&&v->image==i){*source|=64u;return v;}
 }
 return s; /* original identity check below is mandatory */
}
static int copy_shape60(const VkImageCreateInfo*ci){
 if(!ci||(ci->flags&~(VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT|VK_IMAGE_CREATE_EXTENDED_USAGE_BIT|VK_IMAGE_CREATE_2D_ARRAY_COMPATIBLE_BIT|VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT|VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT)))return 0;
 unsigned seen=0;
 for(const VkBaseInStructure*b=ci->pNext;b;b=b->pNext){
  unsigned bit=0;
  if(b->sType==VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO)bit=1;
  else if(b->sType==VK_STRUCTURE_TYPE_IMAGE_STENCIL_USAGE_CREATE_INFO)bit=2;
  else if(b->sType==VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO&&
          ((const VkExternalMemoryImageCreateInfo*)b)->handleTypes==VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT)bit=4;
  else return 0;
  if(seen&bit)return 0;
  seen|=bit;
 }
 return 1;
}
void w61_image_created(vkb_device *d,VkImage i,const VkImageCreateInfo *ci)
{
    if(!i)return;
    AcquireSRWLockExclusive(&q47_lock);
    w61_islot *s=w61_images+w61_image_slot(d,i);
    q71_forget(d,i);
    if(s->image&&(s->dev!=d||s->image!=i)){
        q71_forget(s->dev,s->image);
        q71_victim[q71_next++%Q71_NV]=*s;
    }
    *s=(w61_islot){.dev=d,.image=i};
    if(copy_shape60(ci)&&ci->samples==VK_SAMPLE_COUNT_1_BIT&&
       (ci->tiling==VK_IMAGE_TILING_OPTIMAL||ci->tiling==VK_IMAGE_TILING_LINEAR))
        s->format=w61_format_of(ci->format);
    ReleaseSRWLockExclusive(&q47_lock);
}
void w61_image_destroyed(vkb_device *d,VkImage i)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_islot *s=w61_images+w61_image_slot(d,i);
    if(i)q71_forget(d,i);
    if(s->dev==d&&s->image==i)*s=(w61_islot){0};
    ReleaseSRWLockExclusive(&q47_lock);
}
void w61_images_device_dead(vkb_device *d)
{
    AcquireSRWLockExclusive(&q47_lock);
    q71_forget(d,VK_NULL_HANDLE);
    for(unsigned i=0;i<W61_IMAGE_SLOTS;++i)
        if(w61_images[i].dev==d)w61_images[i].image=VK_NULL_HANDLE;
    ReleaseSRWLockExclusive(&q47_lock);
}
void w61_record_image(vkb_cmdbuf *cb,uint32_t op,VkImage i,VkBuffer dst,
                       const VkBufferImageCopy *region,int known)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *s=w61_slot(cb);
    if(s&&cb->recording){
        if(s->conditional&&s->conditional!=op)s->ranges.unknown=1;
        s->conditional=op;
        w61_islot *is=q71_find(cb->device,i,&s->source);
        if(!known||!region||!i)s->ranges.unknown=1;
        else if(!s->ranges.unknown){
            w61_binding v=w61_resolve(s,cb->device,dst);
            w61_batch plan={0};
            w61_copy_image g={region->bufferOffset,region->bufferRowLength,region->bufferImageHeight,
                region->imageExtent.width,region->imageExtent.height,region->imageExtent.depth,
                region->imageSubresource.layerCount,W61_COLOR,1};
            if(is->dev==cb->device&&is->image==i&&region->imageSubresource.aspectMask==VK_IMAGE_ASPECT_COLOR_BIT&&
               w61_copy_image_buffer(&plan,&v,&is->format,&g)){
                s->source|=2;
                if(region->imageExtent.width==1920&&region->imageExtent.height==1200&&
                   plan.n==1&&plan.a[0].end-plan.a[0].begin==9216000)s->source|=32;
                for(unsigned a=0;a<plan.n;a++)if(!w61_append(&s->ranges,plan.a+a))break;
            }else if((s->source|=4u|(is->dev!=cb->device||is->image!=i?128u:
                !is->format.known_plane?256u:region->imageSubresource.aspectMask!=VK_IMAGE_ASPECT_COLOR_BIT?512u:1024u)),!w61_bind_range(&s->ranges,&v,0,v.resource_size,W61_BOUNDED)&&!s->defect){
                s->defect=30000+op;
            }
        }
    }
    ReleaseSRWLockExclusive(&q47_lock);
}
void w61_cb_secondary(vkb_cmdbuf *parent,uint32_t n,const VkCommandBuffer *arr)
{
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *p=w61_slot(parent);
    if(p&&parent->recording){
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
    }
    ReleaseSRWLockExclusive(&q47_lock);
}
static int w61_addslot(vkb_device *dev,w61_batch *out,const w61_cbslot *s)
{
    if(!s||!s->executable||s->ranges.unknown||s->render_active){
     q57_bits|=s?s->mask:0; q54_op=!s?98001:!s->executable?98002:s->defect?s->defect:98003;return w61_fail(out);}
    q60_src|=s->source;if(!w61_render_append(dev,out,s)){q54_op=98004;return 0;}
    for(uint32_t i=0;i<s->ref_count;++i){
        const w61_saved_binding *t=s->refs+i;
        q47_b *x=q47_buf(dev,t->handle);
        if(!x||x->opaque||x->w61_birth!=t->birth||x->tag!=t->tag||x->off!=t->base||
           x->n!=t->length||x->m!=t->memory)return w61_fail(out);
    }
    for(uint32_t i=0;i<s->ranges.n;++i) {
        const w61_range *q=s->ranges.a+i;
        q47_m *m=q47_mem(dev,(VkDeviceMemory)q->owner);
        if(!m||!m->eligible||m->opaque||m->tag!=q->generation||q->end>m->n)
            return w61_fail(out);
        if(!w61_append(out,q))return 0;
    }
    return 1;
}
/* Consumers copy the immutable value snapshot under this lock BEFORE sending
 * submit, and associate it with a locally tracked accepted submission.
 * Never call it on its own to infer completion. */
static int w61_snapshot_core(vkb_cmdbuf *cb,w61_batch *out,int *late,
                             vkb_cmdbuf **children_out,uint32_t *nchild_out,uint32_t max_children)
{
    *out=(w61_batch){0};
    if(late)*late=0;
    if(nchild_out)*nchild_out=0;
    if(!cb)return w61_fail(out);
    AcquireSRWLockExclusive(&q47_lock);
    w61_cbslot *s=w61_slot(cb);
    if(w61_addslot(cb->device,out,s))
        for(uint32_t i=0;i<s->child_count;++i){
            w61_cbslot *child=w61_slot(s->children[i].cb);
            if(!child||child->epoch!=s->children[i].epoch||
               (child->late_descriptor&&(!late||!children_out||!nchild_out||*nchild_out>=max_children))||
               !w61_addslot(cb->device,out,child)){out->unknown=1;break;}
            if(child->late_descriptor&&children_out&&nchild_out)
                children_out[(*nchild_out)++]=s->children[i].cb;
        }
    if(s&&s->late_descriptor){
        if(late)*late=1;
        else out->unknown=1;
    }
    int ok=!out->unknown;if(!ok&&!q54_op)q54_op=98005;
    ReleaseSRWLockExclusive(&q47_lock);
    return ok;
}
int w61_snapshot_cb(vkb_cmdbuf *cb,w61_batch *out)
{
    return w61_snapshot_core(cb,out,NULL,NULL,NULL,0);
}
int w61_snapshot_cb_with_late(vkb_cmdbuf *cb,w61_batch *out,int *late)
{
    return w61_snapshot_core(cb,out,late,NULL,NULL,0);
}
int w61_snapshot_cb_with_children(vkb_cmdbuf *cb,w61_batch *out,int *late,
                                  vkb_cmdbuf **children_out,uint32_t *nchild_out,uint32_t max_children)
{
    return w61_snapshot_core(cb,out,late,children_out,nchild_out,max_children);
}
int w61_memory_generation(vkb_device *d,VkDeviceMemory memory,uint64_t *generation,uint64_t *size)
{
    int ok=0;
    if(!d||!memory||!generation||!size)return 0;
    AcquireSRWLockShared(&q47_lock);
    q47_m *m=q47_mem(d,memory);
    if(m&&m->eligible&&!m->opaque&&m->tag&&m->n){
        *generation=m->tag;*size=m->n;ok=1;
    }
    ReleaseSRWLockShared(&q47_lock);
    return ok;
}
