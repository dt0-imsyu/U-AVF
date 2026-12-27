#include "sub54.h"
#define UAVF_QR_RUNTIME_STORAGE_VIEW 1

/* Conservative observer of classic descriptor state, not itself a
 * completion oracle or a CPU/GPU ownership policy. */
#include "vkb_client.h"
#include "gen/vkb_client_gen.h"
#include <string.h>
#include <stdlib.h>
#include "write62_descriptor.h"

#define SETN 32768u
#define OBJN 2048u
#define CBN 512u
#define SETS 8u
#define BINDINGS 24u
#define SLOTS 48u
#define MEMENTOS 16u
#define EXTRA62_CAP 512u
#define EXTRA62_BLOCKS 64u
#define DYNS 24u
#define WRITES (W62_TICKET_MAX*SLOTS)
#ifdef UAVF_QR_RUNTIME_STORAGE_VIEW
/* Renderer integration supplies current image/view and canonical memory
 * ownership; absent in this standalone descriptor observer. */
int qr_runtime_storage_view_target(vkb_device*,VkImageView,w61_batch*);
#endif
enum {RO=0, RODYN, BUF, BUFDYN, TEXEL, IMG, BAD};
typedef struct {vkb_device *dev;uint64_t id,born;} id62;
typedef struct {uint32_t index,count,base;VkDescriptorType type;unsigned kind;} bind62;
typedef struct {id62 id;uint32_t n,slots,dyns;unsigned valid,writer;bind62 a[BINDINGS];} dsl62;
typedef struct {id62 id;uint32_t count;unsigned valid;id62 set[SETS];} pl62;
typedef struct {id62 id;VkShaderStageFlags stages;unsigned reject;} sh62;
typedef struct {id62 id;unsigned valid,why;VkPipelineBindPoint bank;id62 pl;} pp62;
typedef struct {uint64_t handle,off,size;unsigned known;} value62;
typedef struct {
    id62 id,layout;
    VkDescriptorPool pool;
    uint64_t revision;
    unsigned pending,poison;
    value62 vals[SLOTS];
} ds62;
typedef struct {id62 id;uint32_t n,dyn[DYNS];} bound62;
typedef struct {id62 pipe,pl;bound62 set[SETS];unsigned invalid,why;} state62;
typedef struct {vkb_cmdbuf *cb;state62 cur[2],draw[MEMENTOS];uint32_t n;unsigned unknown;unsigned extra;} cb62;
typedef struct {value62 val;uint32_t kind,dyn;} writer62;
static SRWLOCK l62=SRWLOCK_INIT;
static uint64_t births;
static dsl62 dsls[OBJN];
static pl62 pls[OBJN];
static sh62 shaders[OBJN];
static pp62 pipes[OBJN];
static ds62 sets[SETN];
static cb62 cbs[CBN];
/* .85: keep the original first sixteen states per CB. Spare backing
 * is bounded and never evicted from a live CB. All ownership transitions
 * occur under exclusive l62; snapshots hold shared l62 through the copy.
 * Device identity is stored separately; never dereference a stale CB. */
static struct {cb62 *owner; vkb_device *dev;} extra62[EXTRA62_BLOCKS];
static state62 spill62[EXTRA62_BLOCKS][EXTRA62_CAP];
static void drop62(cb62 *c){
    if(c->extra){
        unsigned k=c->extra-1;
        if(k<EXTRA62_BLOCKS && extra62[k].owner==c){
            extra62[k].owner=NULL;extra62[k].dev=NULL;
        }
        c->extra=0;
    }
}
static state62 *slot62(cb62 *c,unsigned i){
    if(i<MEMENTOS)return c->draw+i;
    const unsigned k=c->extra-1;
    if(i-MEMENTOS>=EXTRA62_CAP||k>=EXTRA62_BLOCKS||extra62[k].owner!=c)return NULL;
    return &spill62[k][i-MEMENTOS];
}
static int append62(cb62 *c,const state62 *key){
    if(c->n==MEMENTOS&&!c->extra){
        for(unsigned k=0;k<EXTRA62_BLOCKS;k++)if(!extra62[k].owner){
            extra62[k].owner=c;extra62[k].dev=c->cb->device;c->extra=k+1;break;
        }
    }
    state62 *dst=slot62(c,c->n);
    if(!dst)return 0;
    *dst=*key;++c->n;return 1;
}
static int id_eq(id62 a,id62 b){return a.dev==b.dev&&a.id==b.id&&a.born==b.born&&a.born;}
static unsigned hash62(const void *d,uint64_t id,unsigned n){
    uint64_t x=((uintptr_t)d>>4)^id;
    x^=x>>30;x*=UINT64_C(0xbf58476d1ce4e5b9);x^=x>>27;
    x*=UINT64_C(0x94d049bb133111eb);x^=x>>31;return (unsigned)(x%n);
}
/* Probe through deletion holes; an eviction can only make
 * old references fail their generation checks. Never reuse births. */
#define OBJFUN(fn,ty,arr,n) \
static ty *fn(vkb_device *d,uint64_t h){ \
 if(!h)return NULL;unsigned first=hash62(d,h,n); \
 for(unsigned i=0;i<16;i++){ty*x=(arr)+(first+i)%n; \
 if(x->id.dev==d&&x->id.id==h)return x;}return NULL;} \
static ty *fn##_new(vkb_device *d,uint64_t h){ \
 ty*x=fn(d,h);if(!x){unsigned first=hash62(d,h,n);x=(arr)+first; \
 for(unsigned i=0;i<16;i++){ty*y=(arr)+(first+i)%n; \
 if(!y->id.id){x=y;break;}if(y->id.born<x->id.born)x=y;}} \
 *x=(ty){.id={d,h,births==UINT64_MAX?0:++births}};return x;}
OBJFUN(dsl_find,dsl62,dsls,OBJN)
OBJFUN(pl_find,pl62,pls,OBJN)
OBJFUN(sh_find,sh62,shaders,OBJN)
OBJFUN(pp_find,pp62,pipes,OBJN)
OBJFUN(ds_find,ds62,sets,SETN)
static cb62 *cb_find(vkb_cmdbuf *p){if(!p)return NULL;
 unsigned h=hash62(NULL,(uintptr_t)p,CBN);
 for(unsigned i=0;i<8;i++){cb62*c=cbs+(h+i)%CBN;if(c->cb==p)return c;}
 return NULL;}
static unsigned kind62(VkDescriptorType t){
    switch(t){
    case VK_DESCRIPTOR_TYPE_SAMPLER:case VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER:
    case VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE:case VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER:
    case VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER:case VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT:return RO;
    case VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC:return RODYN;
    case VK_DESCRIPTOR_TYPE_STORAGE_BUFFER:return BUF;
    case VK_DESCRIPTOR_TYPE_STORAGE_BUFFER_DYNAMIC:return BUFDYN;
    case VK_DESCRIPTOR_TYPE_STORAGE_TEXEL_BUFFER:return TEXEL;
    case VK_DESCRIPTOR_TYPE_STORAGE_IMAGE:return IMG;
    default:return BAD;
    }
}
static int dsl_complete(dsl62 *o,const VkDescriptorSetLayoutCreateInfo *ci){
    if(!ci||ci->flags||ci->bindingCount>BINDINGS||(ci->bindingCount&&!ci->pBindings))return 0;
    for(const VkBaseInStructure *n=ci->pNext;n;n=n->pNext){
        if(n->sType!=VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_BINDING_FLAGS_CREATE_INFO||n->pNext)return 0;
        const VkDescriptorSetLayoutBindingFlagsCreateInfo *fl=(const VkDescriptorSetLayoutBindingFlagsCreateInfo*)n;
        if(fl->bindingCount!=ci->bindingCount||(fl->bindingCount&&!fl->pBindingFlags))return 0;
        for(uint32_t i=0;i<fl->bindingCount;++i)if(fl->pBindingFlags[i])return 0;
    }
    for(uint32_t i=0;i<ci->bindingCount;++i){
        const VkDescriptorSetLayoutBinding *b=ci->pBindings+i;
        unsigned kind=kind62(b->descriptorType);
        if(kind==BAD||!b->descriptorCount||b->descriptorCount>SLOTS-o->slots)return 0;
        uint32_t j=o->n++;
        while(j&&o->a[j-1].index>b->binding){o->a[j]=o->a[j-1];--j;}
        if(j&&o->a[j-1].index==b->binding)return 0;
        o->a[j]=(bind62){b->binding,b->descriptorCount,0,b->descriptorType,kind};
        o->slots+=b->descriptorCount;
        if(kind==RODYN||kind==BUFDYN)o->dyns+=b->descriptorCount;
        if(kind!=RO&&kind!=RODYN)o->writer=1;
    }
    uint32_t base=0;
    for(uint32_t i=0;i<o->n;++i){o->a[i].base=base;base+=o->a[i].count;}
    return o->dyns<=DYNS;
}
void w62_dsl_create(vkb_device*d,VkDescriptorSetLayout h,const VkDescriptorSetLayoutCreateInfo *ci){
    if(!h)return;
    AcquireSRWLockExclusive(&l62);
    dsl62 *o=dsl_find_new(d,(uint64_t)h);
    o->valid=dsl_complete(o,ci);
    ReleaseSRWLockExclusive(&l62);
}
void w62_dsl_destroy(vkb_device*d,VkDescriptorSetLayout h){
    AcquireSRWLockExclusive(&l62);dsl62*x=dsl_find(d,(uint64_t)h);if(x)x->id.id=0;ReleaseSRWLockExclusive(&l62);
}
void w62_pl_create(vkb_device*d,VkPipelineLayout h,const VkPipelineLayoutCreateInfo *ci){
    if(!h)return;
    AcquireSRWLockExclusive(&l62);pl62*x=pl_find_new(d,(uint64_t)h);
    if(ci&&!ci->pNext&&!ci->flags&&ci->setLayoutCount<=SETS&&(!ci->setLayoutCount||ci->pSetLayouts)){
        x->valid=1;x->count=ci->setLayoutCount;
        for(uint32_t i=0;i<x->count;++i){
            dsl62*s=dsl_find(d,(uint64_t)ci->pSetLayouts[i]);
            if(!s||!s->valid){x->valid=0;break;}
            x->set[i]=s->id;
        }
    }
    ReleaseSRWLockExclusive(&l62);
}
void w62_pl_destroy(vkb_device*d,VkPipelineLayout h){
    AcquireSRWLockExclusive(&l62);pl62*x=pl_find(d,(uint64_t)h);if(x)x->id.id=0;ReleaseSRWLockExclusive(&l62);
}
static int str62(const uint32_t *w,size_t n,const char *s){
    size_t l=strlen(s)+1;
    return n>0&&n<=32&&l<=n*4&&memcmp(w,s,l)==0;
}
static _Thread_local unsigned q58_reject;
static VkShaderStageFlags logical_shader(const uint32_t*w,size_t bytes){
    /* Vulkan-valid SPIR-V prerequisite: module has only baseline logical
     * address space and simple graphics/compute entry points; every unsupported capability,
     * extension or external instruction set is rejected. All shader-side
     * external writes in this family are bounded by classic descriptors.
     * This is NOT dynamic shader store instrumentation. */
    q58_reject=41001;
    if(!w||bytes<20||bytes%4||bytes>(8u<<20)||w[0]!=UINT32_C(0x07230203)||
       w[1]<UINT32_C(0x10000)||w[1]>UINT32_C(0x10600)||!w[3]||w[4])return 0;
    size_t n=bytes/4;unsigned model=0,vulkan=0,shader=0;VkShaderStageFlags stages=0;
    for(size_t i=5;i<n;){
        uint32_t op=w[i]&0xffff, cnt=w[i]>>16;
        if(!cnt||cnt>n-i)return 0;
        switch(op){
        case 17: /* OpCapability */
            if(cnt!=2)return 0;
            switch(w[i+1]){
             case 5345:vulkan=1;break; /* VulkanMemoryModel, not physical addresses */
             case 4464:case 4465:case 4466:case 4467:case 4468: /* FP precision modes */
             case 4427:case 5379:break; /* DrawParameters and DemoteToHelperInvocation */
             case 0:case 1:case 2:case 3:case 9:case 10:case 11:case 22:case 24:case 25:case 26:case 27:case 53:case 54:case 58:case 59:case 60:case 61:case 5301:case 5346:
             case 28:case 29:case 30:case 31:case 32:case 33:case 34:case 35:
             case 36:case 37:case 39:case 40:case 41:case 42:case 43:case 44:case 45:
             case 46:case 47:case 48:case 49:case 50:case 51:case 52:case 55:case 56:case 57:break;
             default:q58_reject=60000+(w[i+1]<10000?w[i+1]:9999);return 0;
            }
            if(w[i+1]==1)shader=1;
            break;
        case 10: /* OpExtension */
            if(!str62(w+i+1,cnt-1,"SPV_KHR_storage_buffer_storage_class")&&
               !str62(w+i+1,cnt-1,"SPV_KHR_float_controls")){q58_reject=41002;return 0;}
            break;
        case 11: /* OpExtInstImport */
            if(cnt<3||!str62(w+i+2,cnt-2,"GLSL.std.450")){q58_reject=41003;return 0;}
            break;
        case 14: /* Logical addressing only. Ordering semantics do not extend the address space. */
            if(cnt!=3||w[i+1]!=0||model){q58_reject=41004;return 0;}
            if(vulkan?(w[i+2]!=3||w[1]<UINT32_C(0x10500)):w[i+2]!=1){q58_reject=41005;return 0;}
            model=1;break;
        case 15: /* OpEntryPoint */
            if(cnt<4)return 0;
            if(w[i+1]==0)stages|=VK_SHADER_STAGE_VERTEX_BIT;
            else if(w[i+1]==1)stages|=VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
            else if(w[i+1]==2)stages|=VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
            else if(w[i+1]==3)stages|=VK_SHADER_STAGE_GEOMETRY_BIT;
            else if(w[i+1]==4)stages|=VK_SHADER_STAGE_FRAGMENT_BIT;
            else if(w[i+1]==5)stages|=VK_SHADER_STAGE_COMPUTE_BIT;
            else return 0;
            break;
        default:break;
        }
        i+=cnt;
    }
    q58_reject=model&&shader&&stages?0:41006;return model&&shader?stages:0;
}
void w62_shader_create(vkb_device*d,VkShaderModule h,const VkShaderModuleCreateInfo *ci){
    if(!h)return;
    q58_reject=41007;
    VkShaderStageFlags stages=ci&&!ci->pNext&&!ci->flags?logical_shader(ci->pCode,ci->codeSize):0;
    AcquireSRWLockExclusive(&l62);
    sh62*slot=sh_find_new(d,(uint64_t)h);slot->stages=stages;slot->reject=q58_reject;
    ReleaseSRWLockExclusive(&l62);
}
void w62_shader_destroy(vkb_device*d,VkShaderModule h){
    AcquireSRWLockExclusive(&l62);sh62*x=sh_find(d,(uint64_t)h);if(x)x->id.id=0;ReleaseSRWLockExclusive(&l62);
}
void w62_pipeline_create(vkb_device*d,VkPipeline h,const VkComputePipelineCreateInfo *ci){
    if(!h)return;
    AcquireSRWLockExclusive(&l62);
    pp62*x=pp_find_new(d,(uint64_t)h);
    if(ci&&!ci->pNext&&!ci->flags&&!ci->stage.pNext&&!ci->stage.flags&&!ci->stage.pSpecializationInfo&&
       ci->stage.stage==VK_SHADER_STAGE_COMPUTE_BIT&&ci->stage.pName){
        pl62*p=pl_find(d,(uint64_t)ci->layout);
        sh62*s=sh_find(d,(uint64_t)ci->stage.module);
        if(p&&p->valid&&s&&(s->stages&VK_SHADER_STAGE_COMPUTE_BIT)){
            x->valid=1;x->pl=p->id;x->bank=VK_PIPELINE_BIND_POINT_COMPUTE;
        }
    }
    ReleaseSRWLockExclusive(&l62);
}

static int q55_spec(const VkSpecializationInfo*s){
 if(!s)return 1;
 if(s->mapEntryCount>128||(s->mapEntryCount&&(!s->pMapEntries||!s->pData)))return 0;
 for(uint32_t i=0;i<s->mapEntryCount;i++){
  const VkSpecializationMapEntry*v=s->pMapEntries+i;
  if(v->size!=4||v->offset>s->dataSize||v->size>s->dataSize-v->offset)return 0;
  for(uint32_t j=0;j<i;j++)if(s->pMapEntries[j].constantID==v->constantID)return 0;
 }
 return 1;
}
static int q55_rs(const void*n){
 const VkBaseInStructure*b=n;
 return !b||(b->sType==VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_DEPTH_CLIP_STATE_CREATE_INFO_EXT&&!b->pNext);
}
static int classic_graphics(const VkGraphicsPipelineCreateInfo*ci){
    if(!ci||ci->flags||ci->renderPass||ci->subpass||!ci->pStages||ci->stageCount<1||ci->stageCount>5||
       (ci->pTessellationState&&ci->pTessellationState->pNext)||
       (ci->pVertexInputState&&ci->pVertexInputState->pNext)||
       (ci->pInputAssemblyState&&ci->pInputAssemblyState->pNext)||
       (ci->pViewportState&&ci->pViewportState->pNext)||
       (ci->pRasterizationState&&!q55_rs(ci->pRasterizationState->pNext))||
       (ci->pMultisampleState&&ci->pMultisampleState->pNext)||
       (ci->pDepthStencilState&&ci->pDepthStencilState->pNext)||
       (ci->pColorBlendState&&ci->pColorBlendState->pNext)||
       (ci->pDynamicState&&ci->pDynamicState->pNext))return 0;
    const VkBaseInStructure*n=ci->pNext;
    if(!n||n->sType!=VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO||n->pNext)return 0;
    const VkPipelineRenderingCreateInfo*r=(const VkPipelineRenderingCreateInfo*)n;
    if(r->viewMask||r->colorAttachmentCount>8||(r->colorAttachmentCount&&!r->pColorAttachmentFormats))return 0;
    VkShaderStageFlags seen=0;
    for(uint32_t j=0;j<ci->stageCount;++j){
        const VkPipelineShaderStageCreateInfo*s=ci->pStages+j;
        if(s->pNext){
            const VkShaderModuleCreateInfo*m=s->pNext;
            if(m->sType!=VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO||m->pNext||m->flags)return 0;
        }
        if(s->flags||!q55_spec(s->pSpecializationInfo)||!s->pName||
           !(s->stage&(VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT|VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT|VK_SHADER_STAGE_GEOMETRY_BIT|VK_SHADER_STAGE_FRAGMENT_BIT))||
           (seen&s->stage))return 0;
        seen|=s->stage;
    }
    return (seen&VK_SHADER_STAGE_VERTEX_BIT)!=0;
}
void w62_graphics_create(vkb_device*d,VkPipeline h,const VkGraphicsPipelineCreateInfo*ci){
    if(!h)return;
    AcquireSRWLockExclusive(&l62);
    pp62*p=pp_find_new(d,(uint64_t)h);p->why=40002;
    if(ci){
      if(ci->flags)p->why=40101;
      else if(ci->renderPass||ci->subpass)p->why=40102;
      else if(ci->stageCount<1||ci->stageCount>5||!ci->pStages)p->why=40103;
      else if(ci->pTessellationState&&ci->pTessellationState->pNext)p->why=40104;
      else if(ci->pVertexInputState&&ci->pVertexInputState->pNext)p->why=40105;
      else if(ci->pRasterizationState&&!q55_rs(ci->pRasterizationState->pNext))p->why=40106;
      else if(!ci->pNext||((const VkBaseInStructure*)ci->pNext)->sType!=VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO||((const VkBaseInStructure*)ci->pNext)->pNext)p->why=40107;
      else { for(uint32_t j=0;j<ci->stageCount;++j) if(!q55_spec(ci->pStages[j].pSpecializationInfo)){p->why=40108;break;} }
    }
    if(classic_graphics(ci)){p->why=40003;
        pl62*l=pl_find(d,(uint64_t)ci->layout);
        if(l&&l->valid){
            p->valid=1;
            for(uint32_t i=0;i<ci->stageCount;++i){
                const VkPipelineShaderStageCreateInfo*c=ci->pStages+i;
                sh62*s=sh_find(d,(uint64_t)c->module);
                /* DXVK can supply BOTH a module handle and chained SPIR-V. Each
                   candidate must prove classic logical addressing on its own. */
                if(c->module&&(!s||!(s->stages&c->stage))){p->why=!s?40004:s->reject?s->reject:40005;p->valid=0;break;}
                if(c->pNext){
                    const VkShaderModuleCreateInfo*m=c->pNext;
                    if(!(logical_shader(m->pCode,m->codeSize)&c->stage)){p->why=q58_reject?q58_reject:40013;p->valid=0;break;}
                }else if(!c->module){p->why=40014;p->valid=0;break;}
            }
            if(p->valid){p->pl=l->id;p->bank=VK_PIPELINE_BIND_POINT_GRAPHICS;}
        }
    }
    ReleaseSRWLockExclusive(&l62);
}
void w62_pipeline_destroy(vkb_device*d,VkPipeline h){
    AcquireSRWLockExclusive(&l62);pp62*x=pp_find(d,(uint64_t)h);if(x)x->id.id=0;ReleaseSRWLockExclusive(&l62);
}
void w62_sets_allocated(vkb_device*d,const VkDescriptorSetAllocateInfo *ai,const VkDescriptorSet *out){
    if(!ai||!out)return;
    AcquireSRWLockExclusive(&l62);
    for(uint32_t i=0;i<ai->descriptorSetCount;++i)if(out[i]){
        ds62*s=ds_find_new(d,(uint64_t)out[i]);s->pool=ai->descriptorPool;s->revision=1;
        dsl62*l=ai->pSetLayouts?dsl_find(d,(uint64_t)ai->pSetLayouts[i]):NULL;
        if(!ai->pNext&&l&&l->valid)s->layout=l->id;
        else s->poison=1;
    }
    ReleaseSRWLockExclusive(&l62);
}
void w62_sets_forget(vkb_device*d,uint32_t n,const VkDescriptorSet *in){
    if(!in)return;
    AcquireSRWLockExclusive(&l62);
    for(uint32_t i=0;i<n;++i){ds62*s=ds_find(d,(uint64_t)in[i]);if(s)s->id.id=0;}
    ReleaseSRWLockExclusive(&l62);
}
void w62_pool_forget(vkb_device*d,VkDescriptorPool pool){
    if(!pool)return;
    AcquireSRWLockExclusive(&l62);
    for(uint32_t i=0;i<SETN;++i)if(sets[i].id.dev==d&&sets[i].pool==pool)sets[i].id.id=0;
    ReleaseSRWLockExclusive(&l62);
}
static void pending_update(vkb_device*d,VkDescriptorSet id){
    ds62*s=ds_find(d,(uint64_t)id);
    if(s){if(++s->revision==0)s->poison=1;if(s->pending<UINT32_MAX)++s->pending;else s->poison=1;}
}
void w62_update_begin(vkb_device*d,uint32_t n,const VkWriteDescriptorSet*w,uint32_t m,const VkCopyDescriptorSet*c){
    AcquireSRWLockExclusive(&l62);
    if(w)for(uint32_t i=0;i<n;++i)pending_update(d,w[i].dstSet);
    if(c)for(uint32_t i=0;i<m;++i)pending_update(d,c[i].dstSet);
    ReleaseSRWLockExclusive(&l62);
}
static int commit62(ds62*s,const VkWriteDescriptorSet*w){
    dsl62*l=dsl_find(s->id.dev,s->layout.id);
    if(!l||!id_eq(l->id,s->layout)||!l->valid||w->pNext||!w->descriptorCount)return 0;
    const bind62*b=NULL;
    for(uint32_t i=0;i<l->n;++i)if(l->a[i].index==w->dstBinding){b=l->a+i;break;}
    if(!b||w->descriptorType!=b->type||w->dstArrayElement>=b->count||
       w->descriptorCount>b->count-w->dstArrayElement)return 0; /* no cross-binding write */
    if(b->kind==RO||b->kind==RODYN)return 1; /* these cannot write */
    for(uint32_t i=0;i<w->descriptorCount;++i){
        value62 v={0};
        if((b->kind==BUF||b->kind==BUFDYN)&&w->pBufferInfo){
            const VkDescriptorBufferInfo*x=w->pBufferInfo+i;
            v=(value62){(uint64_t)x->buffer,x->offset,x->range,!!x->buffer&&!!x->range};
        }else if(b->kind==TEXEL&&w->pTexelBufferView)
            v=(value62){.handle=(uint64_t)w->pTexelBufferView[i],.known=!!w->pTexelBufferView[i]};
        else if(b->kind==IMG&&w->pImageInfo)
            v=(value62){.handle=(uint64_t)w->pImageInfo[i].imageView,
                        .known=!!w->pImageInfo[i].imageView&&w->pImageInfo[i].imageLayout==VK_IMAGE_LAYOUT_GENERAL};
        else return 0;
        s->vals[b->base+w->dstArrayElement+i]=v;
    }
    return 1;
}

/* Only a read-only binding needs no acknowledgement for the coherence
 * ledger. Use the existing validator on an RO binding (no value writes).
 * Copies, lifetime ambiguity and writable bindings keep their round trip. */
static int readonly99(ds62 *set, const VkWriteDescriptorSet *write) {
    if (!set || set->poison || !set->pending) return 0;
    dsl62 *layout = dsl_find(set->id.dev, set->layout.id);
    if (!layout || !layout->valid || !id_eq(layout->id, set->layout)) return 0;
    for (uint32_t i = 0; i < layout->n; ++i) {
        const bind62 *binding = &layout->a[i];
        if (binding->index == write->dstBinding)
            return (binding->kind == RO || binding->kind == RODYN) && commit62(set, write);
    }
    return 0;
}
int qa99_readonly_updates(vkb_device *d, uint32_t n, const VkWriteDescriptorSet *w) {
    if (!d || !n || !w) return 0;
    AcquireSRWLockShared(&l62);
    uint32_t i=0;
    while (i<n && readonly99(ds_find(d,(uint64_t)w[i].dstSet),w+i)) ++i;
    ReleaseSRWLockShared(&l62);
    return i==n;
}
void qa99_end_readonly(vkb_device *d,uint32_t n,const VkWriteDescriptorSet *w,int queued) {
    AcquireSRWLockExclusive(&l62);
    for (uint32_t i=0; i<n; ++i) {
        ds62 *set=ds_find(d,(uint64_t)w[i].dstSet);
        if (!set) continue;
        if (!queued || !readonly99(set,w+i)) set->poison=1;
        if (set->pending) --set->pending;
    }
    ReleaseSRWLockExclusive(&l62);
}
void w62_update_end(vkb_device*d,uint32_t n,const VkWriteDescriptorSet*w,uint32_t m,const VkCopyDescriptorSet*c,int ack){
    AcquireSRWLockExclusive(&l62);
    if(w)for(uint32_t i=0;i<n;++i){
        ds62*s=ds_find(d,(uint64_t)w[i].dstSet);
        if(!s)continue;
        if(!s->pending||!ack||!commit62(s,w+i))s->poison=1;
        if(s->pending)--s->pending;
    }
    if(c)for(uint32_t i=0;i<m;++i){
        ds62*s=ds_find(d,(uint64_t)c[i].dstSet);
        if(!s)continue;
        s->poison=1; /* no proof for copies/alias interpretation */
        if(s->pending)--s->pending;
    }
    ReleaseSRWLockExclusive(&l62);
}
void w62_update_template(vkb_device *d, VkDescriptorSet id, uint32_t n,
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
void w62_poison_set(vkb_device*d,VkDescriptorSet id){
    AcquireSRWLockExclusive(&l62);
    ds62*s=ds_find(d,(uint64_t)id);
    if(s){s->poison=1;++s->revision;}
    ReleaseSRWLockExclusive(&l62);
}
void w62_dev_dead(vkb_device*d){
    AcquireSRWLockExclusive(&l62);
    for(unsigned i=0;i<EXTRA62_BLOCKS;i++)if(extra62[i].owner&&extra62[i].dev==d){
        cb62 *c=extra62[i].owner;
        c->unknown=1;drop62(c);
    }
    for(uint32_t i=0;i<SETN;++i)if(sets[i].id.dev==d)sets[i].id.id=0;
    for(uint32_t i=0;i<OBJN;++i){
        if(dsls[i].id.dev==d)dsls[i].id.id=0;
        if(pls[i].id.dev==d)pls[i].id.id=0;
        if(shaders[i].id.dev==d)shaders[i].id.id=0;
        if(pipes[i].id.dev==d)pipes[i].id.id=0;
    }
    ReleaseSRWLockExclusive(&l62);
}
void w62_begin_cb(vkb_cmdbuf*cb){
    AcquireSRWLockExclusive(&l62);cb62*c=cb_find(cb);
    if(!c){unsigned h=hash62(NULL,(uintptr_t)cb,CBN);c=cbs+h;
      for(unsigned i=0;i<8;i++)if(!cbs[(h+i)%CBN].cb){c=cbs+(h+i)%CBN;break;}}
    drop62(c);c->cb=cb;c->n=c->unknown=0;memset(c->cur,0,sizeof c->cur);ReleaseSRWLockExclusive(&l62);
}
void w62_forget_cb(vkb_cmdbuf*cb){
    AcquireSRWLockExclusive(&l62);cb62*s=cb_find(cb);if(s){drop62(s);s->cb=NULL;}ReleaseSRWLockExclusive(&l62);
}
static int bank62(VkPipelineBindPoint point){
    return point==VK_PIPELINE_BIND_POINT_COMPUTE?1:point==VK_PIPELINE_BIND_POINT_GRAPHICS?0:-1;
}
void w62_bind_pipeline(vkb_cmdbuf*cb,VkPipelineBindPoint kind,VkPipeline h){
    int bank=bank62(kind);if(bank<0)return;
    AcquireSRWLockExclusive(&l62);
    cb62*c=cb_find(cb);pp62*p=pp_find(cb->device,(uint64_t)h);
    if(c)c->cur[bank].why=p?p->why:40001;
    if(c)c->cur[bank].pipe=p&&p->valid&&p->bank==kind?p->id:(id62){0};
    ReleaseSRWLockExclusive(&l62);
}
void w62_bind_sets(vkb_cmdbuf*cb,VkPipelineBindPoint kind,VkPipelineLayout h,uint32_t first,uint32_t n,
                   const VkDescriptorSet *v,uint32_t dyns,const uint32_t *dyn){
    int bank=bank62(kind);if(bank<0)return;
    AcquireSRWLockExclusive(&l62);
    cb62*c=cb_find(cb);pl62*p=pl_find(cb->device,(uint64_t)h);
    if(!c)goto done;
    state62*cur=c->cur+bank;
    if(!p||!p->valid||!n||!v||first>=p->count||n>p->count-first||(dyns&&!dyn)){
        cur->invalid=1;goto done;
    }
    if(!id_eq(p->id,cur->pl)){memset(cur->set,0,sizeof(cur->set));cur->pl=p->id;}
    uint32_t di=0;
    for(uint32_t i=0;i<n;++i){
        dsl62*l=dsl_find(cb->device,p->set[first+i].id);
        if(!l||!l->valid||!id_eq(l->id,p->set[first+i])||l->dyns>dyns-di){cur->invalid=1;goto done;}
        ds62*s=ds_find(cb->device,(uint64_t)v[i]);
        bound62 b={.n=l->dyns};
        if(s&&id_eq(s->layout,l->id))b.id=s->id;
        /* An untracked but read-only descriptor set does not create a write hazard. */
        for(uint32_t j=0;j<l->dyns;++j)b.dyn[j]=dyn[di++];
        cur->set[first+i]=b;
    }
    if(di!=dyns)cur->invalid=1;
done:
    ReleaseSRWLockExclusive(&l62);
}
void w62_push(vkb_cmdbuf*cb,VkPipelineBindPoint k){
    int bank=bank62(k);if(bank<0)return;
    AcquireSRWLockExclusive(&l62);cb62*c=cb_find(cb);if(c)c->cur[bank].invalid=1;ReleaseSRWLockExclusive(&l62);
}
static int stateeq(const state62*x,const state62*y){
    if(!id_eq(x->pipe,y->pipe)||!id_eq(x->pl,y->pl)||x->invalid!=y->invalid)return 0;
    for(unsigned i=0;i<SETS;++i){
        const bound62*a=x->set+i,*b=y->set+i;
        if((a->id.born||b->id.born)&&!id_eq(a->id,b->id))return 0;
        if(a->n!=b->n||memcmp(a->dyn,b->dyn,a->n*sizeof(uint32_t)))return 0;
    }
    return 1;
}
/* Only the graphics write certificate, not Vulkan layout compatibility.
 * l62 held. Require two distinct, live layout identities; never reuse
 * old set state to infer anything about the expected pipeline. */
static int readonly_mismatch62(vkb_device*d,const state62*cur,const pl62*l,int bank){
    if(bank||!cur->pl.born||!cur->pl.id||cur->pl.id==l->id.id||
       !l->count||l->count>SETS)return 0;
    const pl62*old=pl_find(d,cur->pl.id);
    if(!old||!old->valid||!id_eq(old->id,cur->pl))return 0;
    for(uint32_t k=0;k<l->count;++k){
        const dsl62*dl=dsl_find(d,l->set[k].id);
        if(!dl||!dl->valid||!id_eq(dl->id,l->set[k])||dl->writer)return 0;
    }
    return 1;
}
static int record62(vkb_cmdbuf*cb,int bank){
    q54_op=40007;
    if(!cb->recording||(cb->level!=VK_COMMAND_BUFFER_LEVEL_PRIMARY&&!(bank==0&&cb->level==VK_COMMAND_BUFFER_LEVEL_SECONDARY)))return 0;
    int ok=0;
    AcquireSRWLockExclusive(&l62);
    cb62*c=cb_find(cb);
    state62*cur=c?c->cur+bank:NULL;
    q54_op=!cur?40008:cur->invalid?40009:c->unknown?40010:!cur->pipe.born?cur->why:40011;
    if(cur&&!cur->invalid&&!c->unknown&&cur->pipe.born){
        pp62*p=pp_find(cb->device,cur->pipe.id);
        pl62*l=p?pl_find(cb->device,p->pl.id):NULL;
        if(p&&p->valid&&id_eq(p->id,cur->pipe)&&l&&l->valid&&id_eq(l->id,p->pl)&&
           (!l->count||id_eq(l->id,cur->pl)||readonly_mismatch62(cb->device,cur,l,bank))){
            if(!l->count)cur->pl=l->id;
            uint32_t i=0;
            /* Retain pipeline/layout birth. snapshot62 never consumes
             * non-writer sets. Skip only proven non-writers from identity;
             * every writable dynamic offset and id remains in the key. */
            state62 key=*cur;
            key.pl=l->id; /* local only: preserve bindings for a later writer */
            for(unsigned k=0;k<SETS;k++){
              if(k>=l->count){key.set[k]=(bound62){0};continue;}
              dsl62*dl=dsl_find(cb->device,l->set[k].id);
              if(dl&&dl->valid&&id_eq(dl->id,l->set[k])&&!dl->writer)
                 key.set[k]=(bound62){0};
            }
            for(;i<c->n;++i){
                const state62 *old=slot62(c,i);
                if(!old){c->unknown=1;break;}
                if(stateeq(&key,old))break;
            }
            if(!c->unknown&&(i<c->n||append62(c,&key)))ok=1;
            else {c->unknown=1;q54_op=40012;}
        }
    }
    ReleaseSRWLockExclusive(&l62);
    return ok;
}
int w62_record_dispatch(vkb_cmdbuf*cb){return record62(cb,1);}
int w62_record_draw(vkb_cmdbuf*cb){
#ifdef UAVF_QR_RUNTIME_RENDER
    extern int w61_render_scope_ready(vkb_cmdbuf*);
    q54_op=40006;return w61_render_scope_ready(cb)&&record62(cb,0);
#else
    (void)cb;
    return 0;
#endif
}
static int attach_ticket(w62_tickets*t,ds62*s){
    if(s->pending||s->poison||!s->revision)return 0;
    for(uint32_t i=0;i<t->n;++i)if(t->a[i].dev==s->id.dev&&(uint64_t)t->a[i].id==s->id.id)
        return t->a[i].birth==s->id.born&&t->a[i].revision==s->revision;
    if(t->n==W62_TICKET_MAX)return 0;
    t->a[t->n++]=(w62_ticket){s->id.dev,(VkDescriptorSet)s->id.id,s->id.born,s->revision};return 1;
}
static int snapshot62(vkb_device*d,const state62*c,w62_tickets*t,writer62*writers,uint32_t*count){
    pp62*p=pp_find(d,c->pipe.id);
    pl62*pl=p?pl_find(d,p->pl.id):NULL;
    if(!p||!p->valid||!id_eq(p->id,c->pipe)||!pl||!pl->valid||!id_eq(pl->id,c->pl)||!id_eq(p->pl,pl->id))return 0;
    for(uint32_t i=0;i<pl->count;++i){
        dsl62*l=dsl_find(d,pl->set[i].id);
        if(!l||!l->valid||!id_eq(l->id,pl->set[i]))return 0;
        if(!l->writer)continue;
        const bound62*b=c->set+i;
        ds62*s=ds_find(d,b->id.id);
        if(!s||!id_eq(s->id,b->id)||!id_eq(s->layout,l->id)||b->n!=l->dyns||!attach_ticket(t,s))return 0;
        uint32_t di=0;
        for(uint32_t j=0;j<l->n;++j){
            const bind62*binding=l->a+j;
            for(uint32_t k=0;k<binding->count;++k){
                unsigned dyn=0,kind=binding->kind;
                if(kind==RODYN||kind==BUFDYN)dyn=b->dyn[di++];
                if(kind==RO||kind==RODYN)continue;
                value62 v=s->vals[binding->base+k];
                if(!v.known||*count>=WRITES)return 0;
#ifndef UAVF_QR_RUNTIME_STORAGE_VIEW
                if(kind==IMG)return 0;
#endif
                writers[(*count)++]=(writer62){v,kind,dyn};
            }
        }
        if(di!=b->n)return 0;
    }
    return 1;
}
int w62_join_tickets(w62_tickets *dst,const w62_tickets *src){
    if(!dst||!src||dst->n>W62_TICKET_MAX||src->n>W62_TICKET_MAX)return 0;
    w62_tickets copy=*dst;
    for(uint32_t i=0;i<src->n;++i){
        const w62_ticket*s=src->a+i;uint32_t j=0;
        if(!s->dev||!s->id||!s->birth||!s->revision)return 0;
        for(;j<copy.n;++j){
            const w62_ticket*t=copy.a+j;
            if(t->dev==s->dev&&t->id==s->id){
                if(t->birth!=s->birth||t->revision!=s->revision)return 0;
                break;
            }
        }
        if(j==copy.n){if(copy.n==W62_TICKET_MAX)return 0;copy.a[copy.n++]=*s;}
    }
    *dst=copy;return 1;
}
int w62_validate_lock(const w62_tickets*t){
    if(!t||t->n>W62_TICKET_MAX)return 0;
    AcquireSRWLockShared(&l62);
    for(uint32_t i=0;i<t->n;++i){
        const w62_ticket*q=t->a+i;ds62*s=ds_find(q->dev,(uint64_t)q->id);
        if(!s||s->pending||s->poison||s->id.born!=q->birth||s->revision!=q->revision){
            ReleaseSRWLockShared(&l62);return 0;
        }
    }
    return 1;
}
void w62_validate_unlock(void){ReleaseSRWLockShared(&l62);}
int w62_snapshot_cb(vkb_cmdbuf*cb,w61_batch*batch,w62_tickets*t){
    extern int w61_snapshot_cb_with_children(vkb_cmdbuf*,w61_batch*,int*,vkb_cmdbuf**,uint32_t*,uint32_t);
    int late=0;
    vkb_cmdbuf *children[128];
    uint32_t nchild=0;
    *t=(w62_tickets){0};
    if(!w61_snapshot_cb_with_children(cb,batch,&late,children,&nchild,128))return 0;
    if(!late)return 1;
    /* Capped temporary plan outside the Win32 stack; no q47 or view locks
       under l62. A stale ticket forbids precise publication. */
    writer62 *w=malloc(WRITES*sizeof(*w));
    if(!w)return w61_fail(batch);
    uint32_t n=0;int ok=1;uint32_t seen_any=0;
    AcquireSRWLockShared(&l62);
    for(uint32_t ci=0;ok&&ci<=nchild;++ci){
        vkb_cmdbuf *cur=(ci==0)?cb:children[ci-1];
        cb62*c=cb_find(cur);
        if(!c||c->unknown){ok=0;break;}
        if(c->n){
            seen_any=1;
            for(uint32_t i=0;i<c->n;++i){
                const state62 *key=slot62(c,i);
                if(!key||!snapshot62(cb->device,key,t,w,&n)){ok=0;break;}
            }
        }
    }
    if(!seen_any)ok=0;
    ReleaseSRWLockShared(&l62);
    for(uint32_t i=0;ok&&i<n;++i){
        q60_src|=16;const writer62*x=w+i;w61_binding b;uint64_t birth,usage;
        if(x->kind==TEXEL){
            w61_texel_view v;
            if(!w61_storage_texel_view_snapshot(cb->device,(VkBufferView)x->val.handle,&v))ok=0;
            else ok=w61_storage_candidate(batch,&v.binding,W61_STORAGE_TEXEL,v.offset,v.range,0,1);
        }else if(x->kind==IMG){
#ifdef UAVF_QR_RUNTIME_STORAGE_VIEW
            ok=qr_runtime_storage_view_target(cb->device,(VkImageView)x->val.handle,batch);
#else
            ok=0;
#endif
        }else{
            if(!w61_buffer_snapshot(cb->device,(VkBuffer)x->val.handle,&b,&birth,&usage)||
               !(usage&VK_BUFFER_USAGE_STORAGE_BUFFER_BIT))ok=0;
            else ok=w61_storage_candidate(batch,&b,W61_STORAGE_BUFFER,x->val.off,x->val.size,x->dyn,1);
        }
    }
    free(w);
    if(ok&&w62_validate_lock(t))w62_validate_unlock();else ok=0;
    if(!ok){if(!q54_op)q54_op=99002;*t=(w62_tickets){0};return w61_fail(batch);}
    return 1;
}
