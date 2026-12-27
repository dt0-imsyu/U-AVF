#include "q1545.h"
#include "window2.h"
extern int q1548lane(void*);
extern void* q1478lane(void);
extern int q1478lane_ok(vkb_call *,void *);
typedef struct {vkb_device *dev;void *lane;vkb_enc req[Q1542_MAXCOUNT];unsigned used,bytes;uint32_t sizes1554[Q1542_MAXCOUNT];
 qs1542*stream;VkResult failure;q1545job*front;} q1478fifo;
#include "pack1554.inc"
#include "upl1542.inc"
#include "upl1571.inc"
#include "upl1545.inc"
static int q1478drain(q1478fifo *q){
 if(q&&q->front)return q1545drain(q);
 if(!q||!q->used)return 1;
 if(q->stream)return q1542drain(q);
 if(q->used>2||!q->lane||q1478lane()!=q->lane)return 0;
 const uint64_t dev=q->dev->obj.remote;uint32_t ranges[2]={0};
 for(unsigned i=0;i<q->used;i++){
  vkb_enc*e=q->req+i;
  if(e->oom||e->nfds||!q1478record(e->buf,e->len,dev,&ranges[i]))return 0;
 }
 static uint64_t serial; /* callers hold the process coherent mapping lock */
 if(serial==UINT64_MAX)return 0;
 const uint64_t cookie=++serial;
 uint32_t a=(uint32_t)q->req[0].len,b=(uint32_t)q->req[1].len;
 vkb_call c;vkb_call_begin(&c,VKB_CMD_vkbAvfMemoryCopy,q->dev->obj.table);
 if(!q1478lane_ok(&c,q->lane))c.e.oom=1;
 if(q->used==2){
  vkb_enc_u64(&c.e,dev);vkb_enc_u64(&c.e,Q1478_CAP);vkb_enc_u64(&c.e,cookie);
  vkb_enc_u32(&c.e,a+b);vkb_enc_u8(&c.e,Q1478_OP);
  vkb_enc_u32(&c.e,a);vkb_enc_u32(&c.e,b);
 }
 for(unsigned i=0;i<q->used;i++)vkb_enc_bytes(&c.e,q->req[i].buf,q->req[i].len);
 if(!vkb_call_exec(&c))return 0;
 int ok=!c.d.err&&!c.d.pos&&!c.d.nfds&&(q->used==2?
   q1478ack(c.d.buf,c.d.len,cookie,a,b):q1478inner(c.d.buf,c.d.len,ranges[0]));
 if(ok)c.d.pos=c.d.len;
 vkb_call_end(&c);
 if(ok){vkb_enc_reset(q->req);vkb_enc_reset(q->req+1);q->used=0;}
 return ok;
}
static int q1478append(q1478fifo*q,VkDeviceMemory handle,const uint8_t*base,uint64_t off,uint32_t n,const q78list*l){
 if(!q||!q->lane||q1478lane()!=q->lane)return 0;
#ifdef Q1555_CAPTURE
 Q79 q98={0};
#endif
 if(q->stream){
  const uint32_t lim=q1548lane(q->lane)?Q1542_LIMIT:Q1542_OLD;
  const uint32_t h=29u+(l?4u+8u*l->count:0u);
  if((l&&l->count>Q78_MAX)||!n||n>lim-h||q->bytes>lim)return 0;
  if(n+h>lim-q->bytes&&!q1478drain(q))return 0;
  if(q->used>=Q1542_MAXCOUNT)return 0;
  if(q1542lane(q->lane)!=q->stream)return 0;
#ifdef Q1555_CAPTURE
  uint32_t cap=q->req[0].cap;
  unsigned idle=!cap&&q->stream->scratch;
  if(idle)cap=q->stream->available;
  q98=(Q79){begin79(),0,98,n,((q->bytes+n+h>cap)?1:0)|(idle?2:0),0,0,q->bytes};
#endif
  if(!q1554reserve(q,n+h))return 0;
 }else if(q->used>=2)return 0;
 vkb_enc*e=q->req+(q->stream?0:q->used);q->used++;
 vkb_enc_u64(e,q->dev->obj.remote);vkb_enc_u64(e,(uint64_t)handle);vkb_enc_u64(e,off);
 vkb_enc_u32(e,n);vkb_enc_u8(e,l?10:1);
 if(l){
  vkb_enc_bytes(e,l,4+8*l->count);
  for(unsigned i=0;i<l->count;i++)vkb_enc_bytes(e,base+off+l->r[i].rel,l->r[i].size);
 }else vkb_enc_bytes(e,base+off,n);
#ifdef Q1555_CAPTURE
 if(q98.start)end79(&q98);
#endif
 return !e->oom&&(!q->stream||e->len==q->bytes)&&(q->used<(q->stream?Q1542_MAXCOUNT:2)||q1478drain(q));
}
static VkResult q1478span(q1478fifo*q,vkb_device*d,VkDeviceMemory h,uint8_t*base,uint64_t off,
                          uint64_t n,VkDeviceSize atom,const char*why){
 /* A complete watch window used to drain, then send two raw 2MiB
  * requests and wait on each. Keep both original ordered flushes; only
  * the acknowledged carrier changes. The count, atom and mapping checks
  * are still enforced. No sparse bytes, stale destination or app filter. */
 if(q&&q->stream&&q1548lane(q->lane)&&why&&!strcmp(why,"Q68full")&&
    n==4194304u&&!(off%4096)&&off<=UINT64_MAX-n&&atom&&!(4096%atom)){
  if(!q1478append(q,h,base,off,2097152u,NULL))return VK_ERROR_DEVICE_LOST;
  return q1478append(q,h,base,off+2097152u,2097152u,NULL)?VK_SUCCESS:VK_ERROR_DEVICE_LOST;
 }
 if(q&&!why&&n&&n<=(q->stream?4194304u:Q78_SUM)&&!(off%4096)&&!(n%4096)&&atom&&!(4096%atom))
  return q1478append(q,h,base,off,(uint32_t)n,NULL)?VK_SUCCESS:VK_ERROR_DEVICE_LOST;
 if(!q1478drain(q))return VK_ERROR_DEVICE_LOST;
 return win32_avf_copy_span(d,h,base,off,n,1,atom,NULL,why);
}
