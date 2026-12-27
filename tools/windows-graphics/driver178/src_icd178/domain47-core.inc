/* All bounds are lifetime SUPERSETS. Never consume at submit or reset on wait. */
#include "domain47.h"
#include "fresh.h"
#define Q47_M 512
#define Q47_B 8192
typedef struct {vkb_device*d; VkBuffer b; VkDeviceMemory m; uint64_t n,usage,flags,off,tag,w61_birth; unsigned opaque,exclusive107;} q47_b;
typedef struct {vkb_device*d; VkDeviceMemory m; uint64_t tag,n,beg,bytes,scans,lo,hi,usage,flags,hlo,hhi,wlo,whi,binds,gaps,hostcalls,writes,off,nbuf,sops,slo,shi; unsigned eligible,opaque;fresh107 f,rw;} q47_m;
static q47_m q47_ms[Q47_M]; static q47_b q47_bs[Q47_B];
static SRWLOCK q47_lock=SRWLOCK_INIT;
static uint64_t q47_seq,w61_buffer_birth;
static void q47_join(uint64_t*lo,uint64_t*hi,uint64_t a,uint64_t z) {if(a<*lo)*lo=a;if(z>*hi)*hi=z;}
static q47_m *q47_mem(vkb_device*d,VkDeviceMemory m) {
 if(!m)return NULL; for(unsigned i=0;i<Q47_M;i++) if(q47_ms[i].d==d && q47_ms[i].m==m)return q47_ms+i;return NULL;
}
static q47_b *q47_buf(vkb_device*d,VkBuffer b) {
 if(!b)return NULL; size_t j=(((uint64_t)b>>4)^((uint64_t)b>>17))%(Q47_B/4);
 for(unsigned k=0;k<4;k++){q47_b*p=q47_bs+4*j+k;if(p->d==d&&p->b==b)return p;}return NULL;
}
#include "rw_priv.inc"
#include "fresh.inc"
#include "submit47-core.inc"
#include "write61_capture.inc"
void q47_alloc(vkb_device*d,VkDeviceMemory m,uint64_t n,int private_shape){
 if(!m||!n||n==UINT64_MAX)return; AcquireSRWLockExclusive(&q47_lock);
 for(unsigned i=0;i<Q47_M;i++)if(!q47_ms[i].m){
  q47_ms[i]=(q47_m){.d=d,.m=m,.n=n,.tag=++q47_seq,.eligible=!!private_shape,.lo=UINT64_MAX,.hlo=UINT64_MAX,.wlo=UINT64_MAX,.slo=UINT64_MAX};break;}
 ReleaseSRWLockExclusive(&q47_lock);
}
void q47_free(vkb_device*d,VkDeviceMemory m){
 AcquireSRWLockExclusive(&q47_lock); q47_m*x=q47_mem(d,m);if(x)*x=(q47_m){0};ReleaseSRWLockExclusive(&q47_lock);
}
void q47_devdead(vkb_device*d){
 AcquireSRWLockExclusive(&q47_lock);
 for(unsigned i=0;i<Q47_M;i++)if(q47_ms[i].d==d)q47_ms[i]=(q47_m){0};
 for(unsigned i=0;i<Q47_B;i++)if(q47_bs[i].d==d)q47_bs[i]=(q47_b){0};ReleaseSRWLockExclusive(&q47_lock);
}
void q47_create(vkb_device*d,VkBuffer b,const VkBufferCreateInfo*ci){
 if(!b||!ci)return;AcquireSRWLockExclusive(&q47_lock);
 size_t j=(((uint64_t)b>>4)^((uint64_t)b>>17))%(Q47_B/4);
 for(unsigned k=0;k<4;k++){q47_b*p=q47_bs+4*j+k;
  if(!p->d){*p=(q47_b){.d=d,.b=b,.n=ci->size,.usage=ci->usage,.flags=ci->flags,.exclusive107=(b==f107created&&ci->sharingMode==VK_SHARING_MODE_EXCLUSIVE),.w61_birth=++w61_buffer_birth,.opaque=!!(ci->pNext||ci->flags)};break;}}
 ReleaseSRWLockExclusive(&q47_lock);
}
void q47_destroy(vkb_device*d,VkBuffer b){
 AcquireSRWLockExclusive(&q47_lock);q47_b*p=q47_buf(d,b);if(p)*p=(q47_b){0};ReleaseSRWLockExclusive(&q47_lock);
}
void q47_disqualify(vkb_device*d,VkDeviceMemory m){
 AcquireSRWLockExclusive(&q47_lock);q47_m*x=q47_mem(d,m);if(x)x->opaque=1;ReleaseSRWLockExclusive(&q47_lock);
}
void q47_all(vkb_device*d,unsigned why){
 AcquireSRWLockExclusive(&q47_lock);
 for(unsigned i=0;i<Q47_M;i++)if(q47_ms[i].d==d){
  if(why==1){q47_ms[i].hlo=0;q47_ms[i].hhi=q47_ms[i].n;q47_ms[i].hostcalls++;}
  else q47_ms[i].opaque=1;}
 ReleaseSRWLockExclusive(&q47_lock);
}
void q47_bind(vkb_device*d,VkDeviceMemory m,VkBuffer b,uint64_t off,int uncertain){
 AcquireSRWLockExclusive(&q47_lock);q47_m*x=q47_mem(d,m);q47_b*p=q47_buf(d,b);
 x82_buffer(d,m,b,p?p->w61_birth:0,p?p->n:0,off,p?p->usage:0,p?p->flags:0,uncertain?1:!p?2:p->opaque?4:0);
 if(x){x->binds++; if(!p||uncertain||p->opaque||off>x->n||p->n>x->n-off)
  x->opaque=1;
  if(p&&off<=x->n&&p->n<=x->n-off){x->usage|=p->usage;x->flags|=p->flags;x->nbuf=p->n;x->off=off;
   q47_join(&x->lo,&x->hi,off,off+p->n);p->m=m;p->tag=x->tag;p->off=off;}
 }
 ReleaseSRWLockExclusive(&q47_lock);
}
static void q47_mark(vkb_device*d,VkBuffer b,uint64_t off,uint64_t n,int host){
 AcquireSRWLockExclusive(&q47_lock);q47_b*p=q47_buf(d,b);
 if(p && p->m){q47_m*x=q47_mem(d,p->m);if(x&&x->tag==p->tag){
  if(off>p->n || (n!=UINT64_MAX && n>p->n-off)){x->opaque=1;}
  else {uint64_t z=p->off+off+(n==UINT64_MAX?p->n-off:n);
  if(host){x->hostcalls++;q47_join(&x->hlo,&x->hhi,p->off+off,z);}
  else{x->writes++;q47_join(&x->wlo,&x->whi,p->off+off,z);}}
 }}
 ReleaseSRWLockExclusive(&q47_lock);
}
void q47_write(vkb_device*d,VkBuffer b,uint64_t o,uint64_t n){q47_mark(d,b,o,n,0);}
void q47_host(vkb_device*d,VkBuffer b,uint64_t o,uint64_t n){q47_mark(d,b,o,n,1);}
int q47_snapshot(vkb_device*d,VkDeviceMemory m,uint64_t off,uint64_t n,unsigned origin,const char*why,q47_line*out){
 if(!why || strcmp(why,"WaitSemaphores")) return 0;
 uint64_t now=GetTickCount64(); int emit=0;AcquireSRWLockExclusive(&q47_lock);q47_m*x=q47_mem(d,m);
 if(x){if(!x->beg)x->beg=now;x->bytes+=n;x->scans++;if(now-x->beg>=4000){
 *out=(q47_line){.tag=x->tag,.allocsize=x->n,.mapsize=n,.raw=off,.origin=origin,.bytes=x->bytes,.pulls=x->scans,.begin=x->beg,.now=now,.usage=x->usage,.flags=x->flags,.br=x->binds,.off=x->off,.nbuf=x->nbuf,.lo=x->hi?x->lo:0,.hi=x->hi,.closed=x->eligible,.opaque=x->opaque,.hostLo=x->hhi?x->hlo:0,.hostHi=x->hhi,.writeLo=x->whi?x->wlo:0,.writeHi=x->whi,.ngen=x->writes,.refs=x->hostcalls,.sops=x->sops,.slo=x->shi?x->slo:0,.shi=x->shi,.slost=q47_lost};
 x->bytes=x->scans=0;x->beg=now;emit=1;}}
 ReleaseSRWLockExclusive(&q47_lock);return emit;
}
