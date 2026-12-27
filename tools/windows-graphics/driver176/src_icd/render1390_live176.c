#ifdef _WIN64
#define VK_H64_MEM(v) ((VkDeviceMemory)(uintptr_t)(v))
#else
#define VK_H64_MEM(v) ((VkDeviceMemory)(v))
#endif
#include "vkb_client.h"
#include "render1390_live.h"
#include "write61_capture.h"
#include "domain47.h"
#include "ext.h"
#define QR_DEVICE_MAX 8u
typedef struct {vkb_device*d;qr_reg*r;} sr_entry;
static sr_entry sr_e[QR_DEVICE_MAX];
static SRWLOCK sr_lock=SRWLOCK_INIT;
static uint64_t sr_epoch;
static qr_reg*sr_get(vkb_device*d,int create){
 if(!d)return NULL;
 for(unsigned i=0;i<QR_DEVICE_MAX;i++)if(sr_e[i].d==d)return sr_e[i].r;
 if(!create||sr_epoch==UINT64_MAX)return NULL;
 for(unsigned i=0;i<QR_DEVICE_MAX;i++)if(!sr_e[i].d){
  qr_reg*r=qr_new(++sr_epoch);
  if(r){sr_e[i]=(sr_entry){d,r};return r;}
  return NULL;
 }
 return NULL;
}
void qr_runtime_device_dead(vkb_device*d){
 AcquireSRWLockExclusive(&sr_lock);
 for(unsigned i=0;i<QR_DEVICE_MAX;i++)if(sr_e[i].d==d){qr_destroy(sr_e[i].r);sr_e[i]=(sr_entry){0};break;}
 ReleaseSRWLockExclusive(&sr_lock);
}
#define WRAP_mut(name,fn,create,FORMAL,ARGS) \
void name FORMAL {AcquireSRWLockExclusive(&sr_lock);qr_reg*r=sr_get(d,create);if(r)fn ARGS;ReleaseSRWLockExclusive(&sr_lock);}
WRAP_mut(qr_runtime_mem_new,qr_mem_new,1,(vkb_device*d,VkDeviceMemory m,VkDeviceSize n,uint32_t ty,VkMemoryPropertyFlags f,int a,int s,int p,const void*x),(r,m,n,ty,f,a,s,p,x))
WRAP_mut(qr_runtime_mem_dead,qr_mem_dead,0,(vkb_device*d,VkDeviceMemory m),(r,m))
extern void qr_mem_mapped(qr_reg*,VkDeviceMemory);
void qr_runtime_mem_mapped(vkb_device*d,VkDeviceMemory m){
 AcquireSRWLockExclusive(&sr_lock);
 qr_reg*r=sr_get(d,0);if(r)qr_mem_mapped(r,m);
 ReleaseSRWLockExclusive(&sr_lock);
}
void qr_runtime_mem_opaque(vkb_device*d,VkDeviceMemory m){
 AcquireSRWLockExclusive(&sr_lock);
 qr_reg*r=sr_get(d,0);if(r)qr_mem_opaque(r,m);
 ReleaseSRWLockExclusive(&sr_lock);
 q47_disqualify(d,m);
}
void qr_runtime_image_new(vkb_device*d,VkImage h,const VkImageCreateInfo*c){
 AcquireSRWLockExclusive(&sr_lock);qr_reg*r=sr_get(d,1);if(r)qr_image_new(r,h,c);ReleaseSRWLockExclusive(&sr_lock);
 x82_new(d,h,c);
}
void qr_runtime_image_dead(vkb_device*d,VkImage h){
 AcquireSRWLockExclusive(&sr_lock);qr_reg*r=sr_get(d,0);if(r)qr_image_dead(r,h);ReleaseSRWLockExclusive(&sr_lock);
 x82_dead(d,(uint64_t)h,1);
}
void qr_runtime_image_req(vkb_device*d,VkImage h,const VkMemoryRequirements*m){
 AcquireSRWLockExclusive(&sr_lock);qr_reg*r=sr_get(d,0);if(r)qr_image_req(r,h,m);ReleaseSRWLockExclusive(&sr_lock);
 x82_req(d,h,m);
}
WRAP_mut(qr_runtime_view_new,qr_view_new,0,(vkb_device*d,VkImageView h,const VkImageViewCreateInfo*c),(r,h,c))
WRAP_mut(qr_runtime_view_dead,qr_view_dead,0,(vkb_device*d,VkImageView h),(r,h))
#undef WRAP_mut
int qr_runtime_image_bind(vkb_device*d,VkImage h,VkDeviceMemory m,VkDeviceSize off,const void*next,int verified){
 AcquireSRWLockExclusive(&sr_lock);
 qr_reg*r=sr_get(d,0);int known=0;
 if(r){qr_image_bind(r,h,m,off,next,verified);known=qr_image_target(r,h).mode!=QR_UNKNOWN;}
 ReleaseSRWLockExclusive(&sr_lock);x82_bind(d,h,m,off,next,verified);return known;
}
qr_scope qr_runtime_render_begin(vkb_device*d,const VkRenderingInfo*info){
 AcquireSRWLockShared(&sr_lock);qr_scope s=qr_render_begin(sr_get(d,0),info);ReleaseSRWLockShared(&sr_lock);
 return s;
}
int qr_runtime_revalidate(vkb_device*d,const qr_write*t){
 AcquireSRWLockShared(&sr_lock);int ok=qr_revalidate(sr_get(d,0),t);ReleaseSRWLockShared(&sr_lock);
 return ok;
}
int qr_runtime_storage_view_target(vkb_device*d,VkImageView v,w61_batch*b){
 AcquireSRWLockShared(&sr_lock);qr_write t=qr_storage_view_target(sr_get(d,0),v);ReleaseSRWLockShared(&sr_lock);
 if(t.mode==QR_PRIVATE_REMOTE)return 1;
 uint64_t tag=0,n=0;
 if(t.mode!=QR_AVF_SHADOW||!w61_memory_generation(d,VK_H64_MEM(t.memory),&tag,&n)||
    t.hi>n||!qr_runtime_revalidate(d,&t))return w61_fail(b);
 return w61_append(b,&(w61_range){t.memory,tag,t.lo,t.hi,W61_BOUNDED});
}

qr_write q54_image_target(vkb_device*d,VkImage h){
 AcquireSRWLockShared(&sr_lock);
 qr_write w=qr_image_target(sr_get(d,0),h);
 ReleaseSRWLockShared(&sr_lock);return w;
}

void q55_lease(vkb_device*d,VkImage im){
 extern void q55_lease_change(qr_reg*,VkImage);
 AcquireSRWLockExclusive(&sr_lock);
 q55_lease_change(sr_get(d,!!im),im);
 ReleaseSRWLockExclusive(&sr_lock);
}
