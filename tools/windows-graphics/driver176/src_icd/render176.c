#include "render1390.h"
#include <stdlib.h>
#include <string.h>
#define ARMSTAND 1
#define MBUCKET 1024u
#define IBUCKET 1024u
#define VBUCKET 2048u
#define WAYS 4u
#ifdef _WIN64
#define ID(x) ((uint64_t)(uintptr_t)(x))
#define VK_H64(T, v) ((T)(uintptr_t)(v))
#else
#define ID(x) ((uint64_t)(x))
#define VK_H64(T, v) ((T)(v))
#endif

typedef struct qr_mem {uint64_t key,gen,n,dedicated_image,dedicated_buffer; uint32_t type; enum qr_mode mode; uint8_t kmt_unmapped;} qr_mem;
typedef struct qr_image {uint64_t key,gen,mem,memgen,off,req,align; uint32_t types; unsigned opaque; VkImageUsageFlags usage; VkImageTiling tiling;} qr_image;
typedef struct qr_view {uint64_t key,gen,image,imagegen; VkImageAspectFlags aspects; VkImageUsageFlags usage; unsigned opaque;} qr_view;
struct qr_reg{uint64_t epoch,next,lease,leasegen;qr_mem m[MBUCKET*WAYS];qr_image i[IBUCKET*WAYS];qr_view v[VBUCKET*WAYS];};
_Static_assert(sizeof(qr_reg)<(2u<<20),"registry ceiling");
static size_t bucket(uint64_t k,unsigned bound){
 k^=k>>33;k*=UINT64_C(0xff51afd7ed558ccd);
 k^=k>>33;k*=UINT64_C(0xc4ceb9fe1a85ec53);
 k^=k>>33;return (size_t)(k&(bound-1))*WAYS;
}
#define SLOT_FN(name,field,n,T) \
static const T *find_##name(const qr_reg*r,uint64_t k){\
 if(!r||!k)return NULL; size_t p=bucket(k,n);\
 for(unsigned j=0;j<WAYS;j++)if(r->field[p+j].key==k)return &r->field[p+j];\
 return NULL;\
}\
static T *new_##name(qr_reg*r,uint64_t k){\
 if(!r||!k)return NULL;size_t p=bucket(k,n);\
 for(unsigned j=0;j<WAYS;j++)if(r->field[p+j].key==k)return &r->field[p+j];\
 for(unsigned j=0;j<WAYS;j++)if(!r->field[p+j].key)return &r->field[p+j];\
 return NULL;\
}
SLOT_FN(mem,m,MBUCKET,qr_mem)
SLOT_FN(img,i,IBUCKET,qr_image)
SLOT_FN(view,v,VBUCKET,qr_view)
#undef SLOT_FN
static uint64_t next_gen(qr_reg*r){return r->next==UINT64_MAX?0:++r->next;}
qr_reg *qr_new(uint64_t e){
 if(!e)return NULL;
 qr_reg*r=calloc(1,sizeof(*r));
 if(r)r->epoch=e;
 return r;
}
void qr_destroy(qr_reg*r){free(r);}
static int private_alloc(const void*p,uint64_t*im,uint64_t*buf,int*kmt_export){
 unsigned seen=0;
 *kmt_export=0;
 for(const VkBaseInStructure*s=p;s;s=s->pNext){
  unsigned bit=0;
  switch(s->sType){
   case VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO:{
    const VkMemoryDedicatedAllocateInfo*d=(const void*)s;
    *im=ID(d->image);*buf=ID(d->buffer);
    if(*im&&*buf)return 0;
    bit=1;break;
   }
   case VK_STRUCTURE_TYPE_MEMORY_PRIORITY_ALLOCATE_INFO_EXT:bit=2;break;
   case VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_FLAGS_INFO:{
    const VkMemoryAllocateFlagsInfo*d=(const void*)s;
    if(d->flags||d->deviceMask)return 0; /* address/capture-replay/device mask */
    bit=4;break;
   }
   case VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO:{
    const VkExportMemoryAllocateInfo*e=(const void*)s;
    if(e->handleTypes!=VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT)return 0;
    *kmt_export=1;
    bit=8;break;
   }
   default:return 0; /* other imports, exports, opaque capture, memory-host-pointer, unknown */
  }
  if(seen&bit)return 0;
  seen|=bit;
 }
 return 1;
}
void qr_mem_new(qr_reg*r,VkDeviceMemory h,VkDeviceSize n,uint32_t type,VkMemoryPropertyFlags flags,
                int avf,int shared,int ptr,const void*pnext){
 qr_mem*m=new_mem(r,ID(h));if(!m)return;
 qr_mem a={.key=ID(h),.gen=next_gen(r),.n=n,.type=type};
 unsigned visible=!!(flags&VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT);
 int kmt_export=0;
 if(n&&n!=VK_WHOLE_SIZE&&type<32&&!shared&&a.gen&&!(flags&VK_MEMORY_PROPERTY_PROTECTED_BIT)&&
    private_alloc(pnext,&a.dedicated_image,&a.dedicated_buffer,&kmt_export)){
  if(!kmt_export&&avf&&visible&&ptr)a.mode=QR_AVF_SHADOW;
  else if(kmt_export&&a.dedicated_image&&avf&&visible&&ptr){a.mode=QR_PRIVATE_REMOTE;a.kmt_unmapped=1;}
  else if(!avf&&!visible&&!ptr)a.mode=QR_PRIVATE_REMOTE;
 }
 *m=a;
}
void qr_mem_dead(qr_reg*r,VkDeviceMemory m){
 qr_mem*p=(qr_mem*)find_mem(r,ID(m));if(p)memset(p,0,sizeof(*p));
}
void qr_mem_opaque(qr_reg*r,VkDeviceMemory m){
 qr_mem*p=(qr_mem*)find_mem(r,ID(m));
 /* QR_PRIVATE_REMOTE (pure device-local OR unmapped KMT-exported dedicated image)
  * is not in g_coh_list; qr_mem_mapped() immediately revokes it if ever CPU-mapped. */
 if(p&&p->mode!=QR_PRIVATE_REMOTE)p->mode=QR_UNKNOWN;
}
void qr_mem_mapped(qr_reg*r,VkDeviceMemory m){
 qr_mem*p=(qr_mem*)find_mem(r,ID(m));
 if(p&&p->kmt_unmapped){p->mode=QR_UNKNOWN;p->kmt_unmapped=0;}
}
static int safe_image_chain(const void*p){
 unsigned seen=0;
 for(const VkBaseInStructure*s=p;s;s=s->pNext){
  unsigned bit=0;
  switch(s->sType){
   case VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO:bit=1;break;
   case VK_STRUCTURE_TYPE_IMAGE_STENCIL_USAGE_CREATE_INFO:bit=2;break;
   case VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO:{
    const VkExternalMemoryImageCreateInfo*e=(const void*)s;
    if(e->handleTypes!=VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT)return 0;
    bit=4;break;
   }
   default:return 0;
  }
  if(seen&bit)return 0;
  seen|=bit;
 }
 return 1;
}
/* Only a checked ACQUIRE of a server-owned presentation target, never
 * arbitrary app allocations or KMT imports. Reuse invalidates the old lease. */
void q55_lease_change(qr_reg*r,VkImage im){
 if(!r)return;
 r->lease=r->leasegen=0;
 if(im&&!find_img(r,ID(im))){
  r->leasegen=next_gen(r);
  if(r->leasegen)r->lease=ID(im);
 }
}
void qr_image_new(qr_reg*r,VkImage h,const VkImageCreateInfo*c){
 if(r&&r->lease==ID(h))q55_lease_change(r,VK_NULL_HANDLE);
 qr_image *im=new_img(r,ID(h));if(!im)return;
 const VkImageCreateFlags allowed=
  VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT|VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT|
  VK_IMAGE_CREATE_2D_ARRAY_COMPATIBLE_BIT|VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT|
  VK_IMAGE_CREATE_EXTENDED_USAGE_BIT;
 qr_image a={.key=ID(h),.gen=next_gen(r),.opaque=1};
 if(c&&c->sType==VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO&&!(c->flags&~allowed)&&
    (c->tiling==VK_IMAGE_TILING_OPTIMAL||c->tiling==VK_IMAGE_TILING_LINEAR)&&
    c->mipLevels&&c->arrayLayers&&c->extent.width&&c->extent.height&&c->extent.depth&&
    c->format!=VK_FORMAT_UNDEFINED&&a.gen&&safe_image_chain(c->pNext)){
  a.opaque=0;a.usage=c->usage;a.tiling=c->tiling;
 }
 if(a.opaque&&c){
  if(c->flags&~allowed)a.opaque=2;
  else if(!safe_image_chain(c->pNext)){
   a.opaque=3;
   for(const VkBaseInStructure*x=c->pNext;x;x=x->pNext)
    if(x->sType==VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO)a.opaque=4;
  }
 }
 *im=a;
}
void qr_image_dead(qr_reg*r,VkImage im){
 if(r&&r->lease==ID(im))q55_lease_change(r,VK_NULL_HANDLE);
 qr_image*p=(qr_image*)find_img(r,ID(im));if(p)memset(p,0,sizeof(*p));
}
static int fits(const qr_mem*m,const qr_image*im,uint64_t off){
 if(!m||!m->mode||!m->gen||off>=m->n||m->dedicated_buffer||
    (m->dedicated_image&&(m->dedicated_image!=im->key||off)))return 0;
 if(im->req&&(off%im->align||im->req>m->n-off||!(im->types&(UINT32_C(1)<<m->type))))return 0;
 return 1;
}
void qr_image_req(qr_reg*r,VkImage h,const VkMemoryRequirements*q){
 qr_image*im=(qr_image*)find_img(r,ID(h));
 if(!im||im->opaque)return;
 if(!q||!q->size||q->size==VK_WHOLE_SIZE||!q->alignment||
    (q->alignment&(q->alignment-1))||!q->memoryTypeBits||
    (im->req&&(im->req!=q->size||im->align!=q->alignment||im->types!=q->memoryTypeBits))){
  im->opaque=1;return;
 }
 im->req=q->size;im->align=q->alignment;im->types=q->memoryTypeBits;
 if(im->mem&&!fits(find_mem(r,im->mem),im,im->off))im->opaque=1;
}
void qr_image_bind(qr_reg*r,VkImage h,VkDeviceMemory mem,VkDeviceSize off,const void *pnext,int ack){
 qr_image*im=(qr_image*)find_img(r,ID(h));if(!im||im->opaque)return;
 const qr_mem*m=find_mem(r,ID(mem));
 if(!ack||pnext||im->mem||!fits(m,im,off)){im->opaque=!ack?5:pnext?6:im->mem?7:!m?8:!m->mode?9:10;return;}
 im->mem=ID(mem);im->memgen=m->gen;im->off=off;
}
static int view_usage(const VkImageViewCreateInfo*c,VkImageUsageFlags *out){
 const VkBaseInStructure*b=c->pNext;
 if(!b)return 1;
 if(b->sType!=VK_STRUCTURE_TYPE_IMAGE_VIEW_USAGE_CREATE_INFO||b->pNext)return 0;
 *out=((const VkImageViewUsageCreateInfo *)(const void*)b)->usage;return 1;
}
void qr_view_new(qr_reg*r,VkImageView h,const VkImageViewCreateInfo*c){
 qr_view*v=new_view(r,ID(h));if(!v)return;
 qr_view a={.key=ID(h),.gen=next_gen(r),.opaque=1};
 if(c&&c->sType==VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO&&!c->flags&&
    c->format!=VK_FORMAT_UNDEFINED&&c->subresourceRange.levelCount&&
    c->subresourceRange.layerCount&&a.gen){
  const qr_image*i=find_img(r,ID(c->image));
  if(i&&!i->opaque){
   a.usage=i->usage;
   if(view_usage(c,&a.usage)){
    a.image=i->key;a.imagegen=i->gen;a.aspects=c->subresourceRange.aspectMask;a.opaque=0;
   }
  }
 }
 *v=a;
}
void qr_view_dead(qr_reg*r,VkImageView h){
 qr_view*p=(qr_view*)find_view(r,ID(h));if(p)memset(p,0,sizeof(*p));
}
qr_write qr_image_target(const qr_reg*r,VkImage h){
 if(r&&h&&r->lease==ID(h)&&r->leasegen&&!find_img(r,ID(h)))
  return (qr_write){.epoch=r->epoch,.image=ID(h),.image_gen=r->leasegen,.mode=QR_PRIVATE_REMOTE};
 const qr_image*i=find_img(r,ID(h));if(!i||i->opaque)return (qr_write){.image_gen=i?i->opaque:11};
 const qr_mem*m=find_mem(r,i->mem);
 if(!m||i->memgen!=m->gen||!fits(m,i,i->off))return (qr_write){.image_gen=!i->mem?12:!m?13:14};
 enum qr_mode mode=(i->tiling==VK_IMAGE_TILING_OPTIMAL)?QR_PRIVATE_REMOTE:m->mode;
 qr_write w={.epoch=r->epoch,.image=i->key,.image_gen=i->gen,.memory=m->key,.memory_gen=m->gen,.mode=mode};
 if(mode==QR_AVF_SHADOW){
  /* An acknowledged ordinary binding means a single known allocation.  Without
   * trustworthy per-image req bounds, retire that allocation's whole span. */
  if(i->req){w.lo=i->off;w.hi=i->off+i->req;}
  else w.hi=m->n;
 }
 return w;
}
qr_write qr_view_target(const qr_reg*r,VkImageView h,VkImageAspectFlags aspect){
 const qr_view*v=find_view(r,ID(h));if(!v||v->opaque||!aspect||(v->aspects&aspect)!=aspect)return(qr_write){0};
 const qr_image*i=find_img(r,v->image);if(!i||i->gen!=v->imagegen)return(qr_write){0};
 if((aspect&VK_IMAGE_ASPECT_COLOR_BIT)&&!(v->usage&VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT))return(qr_write){0};
 if((aspect&(VK_IMAGE_ASPECT_DEPTH_BIT|VK_IMAGE_ASPECT_STENCIL_BIT))&&
    !(v->usage&VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT))return(qr_write){0};
 qr_write w=qr_image_target(r,VK_H64(VkImage, i->key));
 if(w.mode){w.view=v->key;w.view_gen=v->gen;}
 return w;
}
qr_write qr_storage_view_target(const qr_reg *r,VkImageView h){
 const qr_view*v=find_view(r,ID(h));
 if(!v||v->opaque||!v->aspects||!(v->usage&VK_IMAGE_USAGE_STORAGE_BIT))return (qr_write){0};
 const qr_image*i=find_img(r,v->image);
 if(!i||i->gen!=v->imagegen)return (qr_write){0};
 qr_write w=qr_image_target(r,VK_H64(VkImage, i->key));
 if(w.mode){w.view=v->key;w.view_gen=v->gen;}
 return w;
}
int qr_revalidate(const qr_reg*r,const qr_write*w){
 if(!r||!w||!w->mode||w->epoch!=r->epoch)return 0;
 if(w->view){
  const qr_view*v=find_view(r,w->view);
  if(!v||v->opaque||v->gen!=w->view_gen||v->image!=w->image||v->imagegen!=w->image_gen)return 0;
 }
 const qr_write n=qr_image_target(r,VK_H64(VkImage, w->image));
 return n.mode==w->mode&&n.image_gen==w->image_gen&&n.memory==w->memory&&n.memory_gen==w->memory_gen&&
        n.lo>=w->lo&&n.hi<=w->hi;
}
static int use_view(qr_scope*s,const qr_reg*r,VkImageView v,VkImageAspectFlags aspect){
 qr_write w=qr_view_target(r,v,aspect);
 if(!w.mode)return 0;
 for(unsigned j=0;j<s->count;j++)if(s->target[j].view==w.view&&s->target[j].view_gen==w.view_gen)return 1;
 if(s->count==QR_TARGET_MAX)return 0;
 s->target[s->count++]=w;
 return 1;
}
static int attachment(qr_scope*s,const qr_reg*r,const VkRenderingAttachmentInfo*a,VkImageAspectFlags aspect){
 if(!a)return 1;
 if(a->sType!=VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO||a->pNext)return 0;
 if(!a->imageView)return !a->resolveImageView&&a->resolveMode==VK_RESOLVE_MODE_NONE;
 if(!use_view(s,r,a->imageView,aspect))return 0;
 switch(a->resolveMode){
  case VK_RESOLVE_MODE_NONE:return !a->resolveImageView;
  case VK_RESOLVE_MODE_SAMPLE_ZERO_BIT:
  case VK_RESOLVE_MODE_AVERAGE_BIT:
  case VK_RESOLVE_MODE_MIN_BIT:
  case VK_RESOLVE_MODE_MAX_BIT:
   return a->resolveImageView&&use_view(s,r,a->resolveImageView,aspect);
  default:return 0;
 }
}
qr_scope qr_render_begin(const qr_reg*r,const VkRenderingInfo*b){
 qr_scope s={0};
 const VkRenderingFlags basic=VK_RENDERING_CONTENTS_SECONDARY_COMMAND_BUFFERS_BIT|
   VK_RENDERING_SUSPENDING_BIT|VK_RENDERING_RESUMING_BIT;
 if(!r||!b||b->sType!=VK_STRUCTURE_TYPE_RENDERING_INFO||b->pNext||(b->flags&~basic)||
    b->colorAttachmentCount>QR_COLOR_MAX||(b->colorAttachmentCount&&!b->pColorAttachments)||
    (!b->layerCount&&!b->viewMask))return s;
 for(unsigned i=0;i<b->colorAttachmentCount;i++)if(!attachment(&s,r,b->pColorAttachments+i,VK_IMAGE_ASPECT_COLOR_BIT))
  return(qr_scope){0};
 if(!attachment(&s,r,b->pDepthAttachment,VK_IMAGE_ASPECT_DEPTH_BIT)||
    !attachment(&s,r,b->pStencilAttachment,VK_IMAGE_ASPECT_STENCIL_BIT))return(qr_scope){0};
 s.known=1;return s;
}
