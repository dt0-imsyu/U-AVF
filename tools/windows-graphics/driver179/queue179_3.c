
#include "vkb_client.h"
#include "ext.h"
#include "etw79.h"
#include "obs130.h"
#ifdef _WIN32
#include "queue1390.h"
#include "qa_origin.h"
#include "write61_capture.h"
extern int w61_memory_generation(vkb_device*,VkDeviceMemory,uint64_t*,uint64_t*);
#ifdef QA1390_DESCRIPTOR_READY
#include "write62_descriptor.h"
#endif
#include <inttypes.h>
#include <stddef.h>
#include <errno.h>

/* Relay 52 already tails this file. Ordinary q29 remains limited to
 * 32 events per TU and 8 MiB. Q73: bounded extension to 24 MiB; exclude concurrent writers, never follow a final reparse point.
 * Never seek/truncate/rename or request broader permissions. */
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
void q53_wait_log(const char *fmt,...){
 char buf[640];
 int pos=snprintf(buf,sizeof buf,"[%llu pid=%lu tid=%lu] ICD53: ",
     (unsigned long long)GetTickCount64(),GetCurrentProcessId(),GetCurrentThreadId());
 if(pos<0||(size_t)pos>=sizeof(buf)-3)return;
 va_list args;va_start(args,fmt);
 int n=vsnprintf(buf+pos,sizeof(buf)-pos-2,fmt,args);
 va_end(args);
 if(n<0||(size_t)n>=sizeof(buf)-pos-2)return;
 pos+=n;buf[pos++]='\r';buf[pos++]='\n';
 WCHAR path[MAX_PATH];UINT k=GetWindowsDirectoryW(path,MAX_PATH);
 if(!k||k>=MAX_PATH-24)return;
 wcscat(path,L"\\Temp\\uavf_umd.log");
 HANDLE file=CreateFileW(path,FILE_APPEND_DATA|FILE_READ_ATTRIBUTES,
            FILE_SHARE_READ,NULL,OPEN_EXISTING,FILE_FLAG_OPEN_REPARSE_POINT,NULL);
 if(file==INVALID_HANDLE_VALUE)return;
 LARGE_INTEGER len;DWORD written;
 if(GetFileSizeEx(file,&len)&&len.QuadPart>=0&&len.QuadPart<=25165824-pos)
  (void)WriteFile(file,buf,(DWORD)pos,&written,NULL);
 CloseHandle(file);
}

#include "sub54.h"
_Thread_local unsigned q54_fail,q54_op,q54_extra,q57_bits,q60_src;
/* QA counters only. One bounded slot per active table on each thread.
 * Carries no submit/certificate state; logging runs after the existing locks. */
enum { Q1391_EXACT=5, Q1391_OUTSIDE_PUBLISH=6, Q1391_UNKNOWN=7, Q1391_BINS=8 };
typedef struct {
 uint64_t start, calls, reason[Q1391_BINS]; unsigned hist[16],op,mb,maxlive,mask,cer,gt,left,sigs,source;uint64_t eb,sb;
 uint32_t table;
 bool used;
} q1391_wait_win;
static _Thread_local unsigned q59_cert,q59_gate,q59_left,q59_maxsig;
static _Thread_local uint64_t q59_exactbytes, q59_stockbytes;
void q59_read(unsigned n,int precise){if(precise)q59_exactbytes+=n;else q59_stockbytes+=n;}
static _Thread_local q1391_wait_win q1391_windows[8];
static void q1391_note_wait(vkb_device *d, unsigned bin) {
 DWORD saved_error=GetLastError();
 int saved_errno=errno;
 const uint64_t now=GetTickCount64();
 const uint32_t table=d->obj.table;
 q1391_wait_win *w=NULL,*empty=NULL;
 for(unsigned i=0;i<8;i++){
  q1391_wait_win *c=&q1391_windows[i];
  if(c->used && c->table==table){w=c;break;}
  if(!c->used && !empty)empty=c;
 }
 if(!w && empty){w=empty;w->table=table;w->start=now;w->used=true;}
 if(w){
  ++w->calls;
  w->source|=q60_src;w->cer|=q59_cert;w->gt|=q59_gate;
  if(q59_left>w->left)w->left=q59_left;
  if(q59_maxsig>w->sigs)w->sigs=q59_maxsig;
  w->eb+=q59_exactbytes;w->sb+=q59_stockbytes;
  q59_exactbytes=q59_stockbytes=0;q59_cert=q59_gate=q59_left=q59_maxsig=0;
  if((bin==2||bin==3||bin==4)&&q54_fail<16){++w->hist[q54_fail];w->mask|=q57_bits;if(q54_op)w->op=q54_op;if(q54_extra)w->mb=q54_extra;}
  ++w->reason[bin<Q1391_BINS?bin:Q1391_UNKNOWN];
  if(now-w->start>=2000){
   q53_wait_log("QA1391_WAITWIN build=q79 table=%u begin_ms=%" PRIu64 " end_ms=%" PRIu64
       " wait_calls=%" PRIu64 " exact=%" PRIu64 " gate=%" PRIu64 " cert=%" PRIu64
       " desc=%" PRIu64 " range=%" PRIu64 " reconcile=%" PRIu64
       " outside_publish=%" PRIu64 " unclassified=%" PRIu64
       " sub=%u,%u,%u,%u,%u,%u,%u,%u,%u,%u,%u,%u,%u,%u,%u,%u op=%u mb=%u mask=%u cer=%u gt=%u left=%u sigs=%u ek=%llu sk=%llu src=%u",
       table,w->start,now,w->calls,w->reason[Q1391_EXACT],
       w->reason[0],w->reason[1],w->reason[2],w->reason[3],w->reason[4],
       w->reason[Q1391_OUTSIDE_PUBLISH],w->reason[Q1391_UNKNOWN],w->hist[0],w->hist[1],w->hist[2],w->hist[3],w->hist[4],w->hist[5],w->hist[6],w->hist[7],w->hist[8],w->hist[9],w->hist[10],w->hist[11],w->hist[12],w->hist[13],w->hist[14],w->hist[15],w->op,w->mb,w->mask,w->cer,w->gt,w->left,w->sigs,(unsigned long long)(w->eb>>10),(unsigned long long)(w->sb>>10),w->source);
   *w=(q1391_wait_win){0};
  }
 }
 errno=saved_errno;
 SetLastError(saved_error);
}
void q1391_note_wait_outside_publish(vkb_device *d){
 q1391_note_wait(d,Q1391_OUTSIDE_PUBLISH);
}


enum {DEVICES=8,SEMS=128,QUEUES=32,TXNS=16,MAX_BATCHES=12,MAX_SIGNALS=16,MAX_REFS=256};
typedef struct {VkSemaphore key;q1380_timeline timeline;} sem_slot;
typedef struct {uint64_t remote,generation,last_ticket,done_ticket;} queue_slot;
enum q1390_reason { Q1390_GATE_IDX=0, Q1390_CERT_IDX, Q1390_DESC_IDX, Q1390_RANGE_IDX, Q1390_RECONCILE_IDX, Q1390_REASON_COUNT };
typedef struct vkb1390 {
 vkb_device*d;
 uint64_t unique,issue,stock,exact;
 uint64_t reasons[Q1390_REASON_COUNT];
 unsigned inflight; HANDLE join76; int64_t cool76;
 bool opaque;
 bool permanent_opaque;
 q1380_state writes;
 sem_slot sems[SEMS];
 queue_slot queues[QUEUES];
#ifdef QA1390_DESCRIPTOR_READY
 struct {uint64_t q,t;w62_tickets refs;} ref[MAX_REFS];
 unsigned nref;
#endif
} vkb1390;
typedef struct {
 uint64_t ticket;
 uint32_t n;
 struct {uint64_t gen,value;VkSemaphore sem;bool complete;} signal[MAX_SIGNALS];
#ifdef QA1390_DESCRIPTOR_READY
 w62_tickets refs;
#endif
} sub_batch;
#include "render1390_live.h"
struct q1390_tx {
 DWORD tid81;volatile LONG sent81;qr_write lease81;
 vkb1390 *d;
 uint64_t queue;
 bool opaque;
 bool bad_signals;
 unsigned n;
 sub_batch sb[MAX_BATCHES];
 q1380_state provisional;
 batch130 obs;
};
static SRWLOCK lk=SRWLOCK_INIT;
static vkb1390 *devices[DEVICES];
static struct q1390_tx txns[TXNS];
static uint64_t epochs;
static vkb1390 *get(vkb_device*d){
 for(unsigned i=0;i<DEVICES;i++)if(devices[i]&&devices[i]->d==d)return devices[i];
 return NULL;
}
#include "ahb81.inc"
void q1390_device_birth(vkb_device*d){
 AcquireSRWLockExclusive(&lk);
 for(unsigned i=0;i<DEVICES;i++)if(!devices[i]&&epochs!=UINT64_MAX){
  vkb1390 *s=calloc(1,sizeof(*s));
  if(s){s->d=d;s->unique=++epochs;devices[i]=s;}break;
 }
 ReleaseSRWLockExclusive(&lk);
}
void q1390_device_death(vkb_device*d){
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=get(d);
 if(s){
  if(s->join76){SetEvent(s->join76);s->join76=NULL;}
  s->d=NULL;s->opaque=true;
  if(!s->inflight)for(unsigned i=0;i<DEVICES;i++)if(devices[i]==s){devices[i]=NULL;free(s);break;}
 }
 ReleaseSRWLockExclusive(&lk);
}
static sem_slot *semfind(vkb1390*s,VkSemaphore k){
 if(!k)return NULL;
 for(unsigned i=0;i<SEMS;i++)if(s->sems[i].key==k)return s->sems+i;
 return NULL;
}
void q1390_sem_create(vkb_device*d,VkSemaphore k,const VkSemaphoreCreateInfo *ci){
 if(!ci||ci->flags||!ci->pNext||!k)return;
 const VkSemaphoreTypeCreateInfo *ti=ci->pNext;
 if(ti->sType!=VK_STRUCTURE_TYPE_SEMAPHORE_TYPE_CREATE_INFO||ti->pNext||ti->semaphoreType!=VK_SEMAPHORE_TYPE_TIMELINE)return;
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=get(d);
 if(s&&epochs!=UINT64_MAX){
  sem_slot*x=semfind(s,k);
  if(!x)for(unsigned i=0;i<SEMS;i++)if(!s->sems[i].key){x=s->sems+i;break;}
  if(x){x->key=k;x->timeline=q1380_timeline_start(++epochs,ti->initialValue,true);}
 }
 ReleaseSRWLockExclusive(&lk);
}
void q1390_sem_external(vkb_device*d,VkSemaphore k){
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=get(d);
 sem_slot*x=s?semfind(s,k):NULL;if(x)q1380_timeline_invalidate(&x->timeline);
 ReleaseSRWLockExclusive(&lk);
}
void q1390_sem_destroy(vkb_device*d,VkSemaphore k){
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=get(d);
 sem_slot*x=s?semfind(s,k):NULL;if(x)memset(x,0,sizeof(*x));
 ReleaseSRWLockExclusive(&lk);
}
void q1390_opaque_device(vkb_device*d){
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=get(d);if(s){s->opaque=true;s->permanent_opaque=true;}
 ReleaseSRWLockExclusive(&lk);
}
static uint64_t qgen(vkb1390*d,uint64_t remote){
 if(!remote)return 0;
 for(unsigned i=0;i<QUEUES;i++)if(d->queues[i].remote==remote)return d->queues[i].generation;
 if(epochs==UINT64_MAX)return 0;
 for(unsigned i=0;i<QUEUES;i++)if(!d->queues[i].remote){
  uint64_t e=++epochs;d->queues[i]=(queue_slot){remote,e,0,0};return e;
 }
 return 0;
}
static struct q1390_tx *begin(vkb_queue*q,uint32_t n){
 f107attempt();x82_attempt();
 // Caller holds lock; even uncertified wire submits are registered as opaque.
 vkb1390*d=get(q->device);if(!d)return NULL;
 struct q1390_tx*t=NULL;
 for(unsigned i=0;i<TXNS;i++)if(!txns[i].d){t=txns+i;break;}
 if(!t){d->opaque=true;d->permanent_opaque=true;return NULL;}
 uint64_t qid=qgen(d,q->obj.remote);
 memset(t,0,offsetof(struct q1390_tx,obs));t->d=d;t->queue=qid;
 t->obs.serial=0;t->obs.count=t->obs.more=0;
 if(begin79())new130(&t->obs,d->unique);
 d->inflight++;
 if(!qid||!n||n>MAX_BATCHES||d->issue>UINT64_MAX-n||
    !q1390_native_sync(q->device)||vkb_async_results()){t->opaque=true;t->bad_signals=true;return t;}
 t->n=n;
 for(unsigned i=0;i<n;i++)t->sb[i].ticket=++d->issue;
 return t;
}
static void opaque_batch(struct q1390_tx*t,sub_batch*b){
 if(!q1380_record(&t->provisional,t->queue,b->ticket,0,0,0,0,false))t->opaque=true;
 else t->provisional.w[t->provisional.count-1].range.lo=((uint64_t)q57_bits<<32)|(q54_op?q54_op:99999);
}
static void capture_cb(struct q1390_tx*t,sub_batch*b,VkCommandBuffer cb){
 w61_batch w={0};q54_op=q57_bits=q60_src=0;
 if(!cb){opaque_batch(t,b);return;}
#ifdef QA1390_DESCRIPTOR_READY
 w62_tickets one={0};
 if(!w62_snapshot_cb(vkb_cb(cb),&w,&one)||w.unknown||!w62_join_tickets(&b->refs,&one)){
   if(t->obs.serial)cb130(vkb_cb(cb),&t->obs,t->queue,b->ticket,q54_op,0);
   if(q54_op==50004)x82_submit(vkb_cb(cb),t->queue,b->ticket);
   if(!q54_op)q54_op=99001;opaque_batch(t,b);return;
 }
#else
 if(!w61_snapshot_cb(vkb_cb(cb),&w)||w.unknown){opaque_batch(t,b);return;}
#endif
 if(t->obs.serial)cb130(vkb_cb(cb),&t->obs,t->queue,b->ticket,0,1);
 for(unsigned i=0;i<w.n;i++){
  w61_range*x=w.a+i;
  // Recheck live owner/generation and the allocation bound at submit snapshot, not raw handle.
  uint64_t generation=0,bytes=0;
  #ifdef _WIN64
  if(!w61_memory_generation(t->d->d,(VkDeviceMemory)(uintptr_t)x->owner,&generation,&bytes)||
#else
  if(!w61_memory_generation(t->d->d,(VkDeviceMemory)x->owner,&generation,&bytes)||
#endif
     generation!=x->generation||x->begin>=x->end||x->end>bytes){
   opaque_batch(t,b);return;
  }
  if(!q1380_record(&t->provisional,t->queue,b->ticket,generation,bytes,x->begin,x->end-x->begin,true))
   t->opaque=true;else t->provisional.w[t->provisional.count-1].source|=q60_src;
 }
}
static void signal_one(struct q1390_tx*t,sub_batch*b,VkSemaphore sem,uint64_t val,bool full){
 sem_slot*x=semfind(t->d,sem);if(!x)return;
 if(b->n==MAX_SIGNALS){t->opaque=true;t->bad_signals=true;return;}
 unsigned i=b->n++;b->signal[i].gen=x->timeline.generation;
 b->signal[i].value=val;b->signal[i].sem=sem;b->signal[i].complete=full;
}
struct q1390_tx *q1390_submit1_begin(vkb_queue*q,uint32_t n,const VkSubmitInfo*p){
 AcquireSRWLockExclusive(&lk);
 struct q1390_tx*t=begin(q,n);
 if(t&&!t->opaque)for(unsigned i=0;i<n;i++){
  const VkSubmitInfo*s=p+i;sub_batch*b=t->sb+i;
  const VkTimelineSemaphoreSubmitInfo *ts=s->pNext;
  bool ok=!ts||(ts->sType==VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO&&
      !ts->pNext&&ts->waitSemaphoreValueCount==s->waitSemaphoreCount&&
      ts->signalSemaphoreValueCount==s->signalSemaphoreCount&&
      (!s->signalSemaphoreCount||ts->pSignalSemaphoreValues));
  if(!ok){opaque_batch(t,b);t->opaque=true;t->bad_signals=true;break;}
  for(unsigned j=0;j<s->commandBufferCount;j++)capture_cb(t,b,s->pCommandBuffers[j]);
  for(unsigned j=0;j<s->signalSemaphoreCount;j++)
   signal_one(t,b,s->pSignalSemaphores[j],ts?ts->pSignalSemaphoreValues[j]:0,!!ts);
 }
 ReleaseSRWLockExclusive(&lk);return t;
}
struct q1390_tx *q1390_submit2_begin(vkb_queue*q,uint32_t n,const VkSubmitInfo2*p){
 AcquireSRWLockExclusive(&lk);
 struct q1390_tx*t=begin(q,n);
 if(t&&!t->opaque)for(unsigned i=0;i<n;i++){
  const VkSubmitInfo2*s=p+i;sub_batch*b=t->sb+i;
  bool bad_wait=false;
  for(unsigned j=0;j<s->waitSemaphoreInfoCount;j++)
   if(s->pWaitSemaphoreInfos[j].pNext||s->pWaitSemaphoreInfos[j].deviceIndex)bad_wait=true;
  if(s->pNext||s->flags||bad_wait){opaque_batch(t,b);t->opaque=true;t->bad_signals=true;break;}
  for(unsigned j=0;j<s->commandBufferInfoCount;j++){
   const VkCommandBufferSubmitInfo*cb=s->pCommandBufferInfos+j;
   if(cb->pNext||cb->deviceMask>1)opaque_batch(t,b);
   else capture_cb(t,b,cb->commandBuffer);
  }
  for(unsigned j=0;j<s->signalSemaphoreInfoCount;j++){
   const VkSemaphoreSubmitInfo*ss=s->pSignalSemaphoreInfos+j;
   signal_one(t,b,ss->semaphore,ss->value,!ss->pNext&&!ss->deviceIndex&&
       !!(ss->stageMask&(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT|VK_PIPELINE_STAGE_2_BOTTOM_OF_PIPE_BIT)));
  }
 }
 ReleaseSRWLockExclusive(&lk);return t;
}
void q1390_submit_return(struct q1390_tx*t,VkResult status){
 calling81=NULL;
 if(!t)return;
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=t->d;s->inflight--;
 if(!s->d){
  t->d=NULL;
  if(!s->inflight)for(unsigned i=0;i<DEVICES;i++)if(devices[i]==s){devices[i]=NULL;free(s);break;}
  ReleaseSRWLockExclusive(&lk);return;
 }
 if(t->queue&&t->n){
  uint64_t lt=t->sb[t->n-1].ticket;
  for(unsigned i=0;i<QUEUES;i++)if(s->queues[i].generation==t->queue){
   if(lt>s->queues[i].last_ticket)s->queues[i].last_ticket=lt;
   break;
  }
 }
 if(status!=VK_SUCCESS||t->opaque){
  // Ambiguous submission (including loss) never erases old provenance.
  s->opaque=true;
  if(status!=VK_SUCCESS||!t->queue||!t->n)s->permanent_opaque=true;
  if(status==VK_SUCCESS&&!t->bad_signals&&t->n){
   for(unsigned i=0;i<t->n;i++){
    sub_batch*b=t->sb+i;
    for(unsigned j=0;j<b->n;j++){
     sem_slot*x=semfind(s,b->signal[j].sem);
     if(x&&x->timeline.generation==b->signal[j].gen)
       q1380_accept_signal(&x->timeline,b->signal[j].gen,t->queue,b->ticket,
           b->signal[j].value,b->signal[j].complete,true);
    }
   }
  }
 }else{
  for(size_t i=0;i<t->provisional.count;i++){
   q1380_pending*w=t->provisional.w+i;
   if(!q1380_record(&s->writes,w->queue_generation,w->ticket,w->mem_generation,
                    w->range.hi,w->range.lo,w->range.hi-w->range.lo,!w->unknown))
    s->opaque=true;
   else if(w->unknown){s->writes.w[s->writes.count-1].range.lo=w->range.lo;if((uint32_t)w->range.lo==50004)x82_ticket(s->d,w->queue_generation,w->ticket,8,0);}else s->writes.w[s->writes.count-1].source|=w->source;
  }
  for(unsigned i=0;i<t->n;i++){
   sub_batch*b=t->sb+i;
#ifdef QA1390_DESCRIPTOR_READY
   if(b->refs.n){
    if(s->nref==MAX_REFS)s->opaque=true;
    else{s->ref[s->nref].q=t->queue;s->ref[s->nref].t=b->ticket;s->ref[s->nref++].refs=b->refs;}
   }
#endif
   for(unsigned j=0;j<b->n;j++){
    sem_slot*x=semfind(s,b->signal[j].sem);
    if(x&&x->timeline.generation==b->signal[j].gen)
      q1380_accept_signal(&x->timeline,b->signal[j].gen,t->queue,b->ticket,
          b->signal[j].value,b->signal[j].complete,true);
   }
  }
 }
 batch130 gather;unsigned observed=!!t->obs.serial;
 if(observed){
  save130(&t->obs,(r130){.kind=2,.v={t->queue,t->n,t->n?t->sb[0].ticket:0, (uint32_t)status,t->opaque,s->opaque,s->inflight,t->provisional.count,s->writes.count,s->writes.revision,s->writes.overflow,t->obs.count,s->nref}});
  memcpy(&gather,&t->obs,offsetof(batch130,rows)+t->obs.count*sizeof(r130));
 }
 t->d=NULL;
 if(s->join76&&!s->inflight)SetEvent(s->join76);
 ReleaseSRWLockExclusive(&lk);
 if(observed)send130(&gather);
}

extern VkResult q1390_full_idle_reconcile_reason(vkb_device*,const char*,bool*);
static bool all_records_covered(const q1380_state*s,const q1380_completion*c){
 if(s->overflow)return false;
 for(size_t i=0;i<s->count;i++)if(!q1380_covered(s->w[i],c))return false;
 return true;
}
static bool have_ticket(const q1380_state *s,uint64_t q,uint64_t ticket){
 for(size_t i=0;i<s->count;i++)if(s->w[i].queue_generation==q&&s->w[i].ticket==ticket)return true;
 return false;
}
/* Keep the earliest obligation for identical completed writes, never
 * discard a descriptor-dependent duplicate or an unproved ticket.
 * No map assumption: the byte obligation survives even for inactive slabs. */
static void q60_duplicates(vkb1390*s,const q1380_completion*c){
 q1380_state*ws=&s->writes;
 if(!c||!c->verified||ws->count<2||ws->overflow||ws->revision==UINT64_MAX)return;
 for(size_t i=0;i<ws->count;i++)
  if(ws->w[i].unknown||!ws->w[i].mem_generation||!q1380_covered(ws->w[i],c))return;
 size_t out=0;
 for(size_t i=0;i<ws->count;i++){
  q1380_pending w=ws->w[i];bool pinned=false;
#ifdef QA1390_DESCRIPTOR_READY
  for(unsigned k=0;k<s->nref;k++)
   if(s->ref[k].q==w.queue_generation&&s->ref[k].t==w.ticket){pinned=true;break;}
#endif
  size_t j=0;
  if(!pinned)for(;j<out;j++){
   q1380_pending*a=ws->w+j;
   if(a->queue_generation==w.queue_generation&&a->ticket<w.ticket&&
      a->mem_generation==w.mem_generation&&a->range.lo==w.range.lo&&a->range.hi==w.range.hi){
    a->source|=w.source;break;
   }
  }
  if(pinned||j==out)ws->w[out++]=w;
 }
 if(out!=ws->count){ws->count=out;q1380_changed(ws);}
}
static void compact_timelines(vkb1390*s,const q1380_completion*c){
 for(unsigned k=0;k<SEMS;k++){
  q1380_timeline*t=&s->sems[k].timeline;
  if(!t->trusted||!t->count)continue;
  uint64_t covered=0;
  for(size_t i=0;i<c->count;i++)if(c->q[i].queue_generation==t->owner_q)covered=c->q[i].through_ticket;
  size_t j=0;
  while(j+1<t->count&&t->signals[j].ticket<=covered){
   t->initial=t->signals[j++].value;
  }
  if(j){memmove(t->signals,t->signals+j,(t->count-j)*sizeof(t->signals[0]));t->count-=j;}
 }
}
static void note_completed_queues(vkb1390*s,const q1380_completion*c){
 if(!c||!c->verified)return;
 for(size_t j=0;j<c->count;j++)
  for(unsigned i=0;i<QUEUES;i++)
   if(s->queues[i].generation==c->q[j].queue_generation){
    if(c->q[j].through_ticket>s->queues[i].done_ticket)
     s->queues[i].done_ticket=c->q[j].through_ticket;
    break;
   }
}
static bool all_queues_quiescent(const vkb1390*s){
 if(!s||s->permanent_opaque||s->inflight)return false;
 for(unsigned i=0;i<QUEUES;i++)
  if(s->queues[i].remote&&s->queues[i].last_ticket&&s->queues[i].done_ticket<s->queues[i].last_ticket)
   return false;
 return true;
}
static void compact(vkb1390*s,const q1380_completion*c){
 q60_duplicates(s,c);
 for(unsigned k=0;k<SEMS;k++){
  q1380_timeline*t=&s->sems[k].timeline;
  if(!t->trusted||!t->count)continue;
  uint64_t covered=0;
  for(size_t i=0;i<c->count;i++)if(c->q[i].queue_generation==t->owner_q)covered=c->q[i].through_ticket;
  size_t j=0;
  // Keep newest witnessed item; old values will take safe legacy fallback.
  /* A signal witness is not the write ledger. Compact proved signals
         only; keep every outstanding write and descriptor ref unchanged.
         Removed thresholds continue to take legacy fallback. */
  while(j+1<t->count&&t->signals[j].ticket<=covered){
   t->initial=t->signals[j++].value;
  }
  if(j){memmove(t->signals,t->signals+j,(t->count-j)*sizeof(t->signals[0]));t->count-=j;}
 }
#ifdef QA1390_DESCRIPTOR_READY
 unsigned out=0;
 for(unsigned i=0;i<s->nref;i++)
  if(have_ticket(&s->writes,s->ref[i].q,s->ref[i].t))s->ref[out++]=s->ref[i];
 s->nref=out;
#endif
}
/* A successful native wait can beat its own submit ACK. Publish only
 * after the real submission transaction commits and all normal gates pass.
 * lk protects registration, signal and detach. The waiter owns its handle. */
static int q76_join(vkb1390 **state,vkb_device*d,uint64_t *ticks,unsigned *tag){
 vkb1390*s=*state;
 if(!s||s->permanent_opaque||!s->inflight||s->join76||!s->unique||
    !q1390_native_sync(d)||vkb_async_results())return 0;
 uint64_t epoch=s->unique;uintptr_t stamp=(uintptr_t)s;
 const uint64_t issue81=q81_pending(s);
 const DWORD limit81=96u;
 LARGE_INTEGER a,b,f;
 if(!QueryPerformanceFrequency(&f)||f.QuadPart<=0||!QueryPerformanceCounter(&a)||a.QuadPart<s->cool76)return 0;
 HANDLE e=CreateEventA(NULL,FALSE,FALSE,NULL);
 if(!e){*tag=4;return 0;}
 s->join76=e;
 /* A submit can start between SetEvent and reacquiring lk. In that case
  * the event described an earlier idle point. Wait for the new ACK within
  * the original budget instead of fetching the entire mapped heap.
  * The auto-reset event stays registered across the handoff. */
 DWORD remaining=limit81,rc;
 bool rejoined=false;
 vkb1390*cur;
 for(;;){
  ReleaseSRWLockExclusive(&lk);
  rc=WaitForSingleObject(e,remaining);
  AcquireSRWLockExclusive(&lk);
  cur=get(d);
  if(!cur||(uintptr_t)cur!=stamp||cur->unique!=epoch||cur->join76!=e){
   CloseHandle(e);
   *state=NULL;
   return -1;
  }
  if(rc!=WAIT_OBJECT_0||!cur->inflight||cur->permanent_opaque)break;
  if(!QueryPerformanceCounter(&b)||b.QuadPart<a.QuadPart){rc=WAIT_FAILED;break;}
  uint64_t ms=(uint64_t)(b.QuadPart-a.QuadPart)*1000u/(uint64_t)f.QuadPart;
  if(ms>=limit81){rc=WAIT_TIMEOUT;break;}
  remaining=limit81-(DWORD)ms;
  rejoined=true;
 }
 cur->join76=NULL;
 CloseHandle(e);
 *state=cur;
 int measured=QueryPerformanceCounter(&b)&&b.QuadPart>=a.QuadPart;
 if(measured)*ticks=(uint64_t)(b.QuadPart-a.QuadPart)*1000000u/(uint64_t)f.QuadPart;
 int ok=rc==WAIT_OBJECT_0&&!cur->inflight&&!cur->permanent_opaque&&(!issue81||cur->issue==issue81);
 if(rc==WAIT_TIMEOUT&&measured&&b.QuadPart<INT64_MAX-f.QuadPart/50)cur->cool76=b.QuadPart+f.QuadPart/50;
 /* Tag 5 distinguishes a recovered handoff in QA76_JOIN. */
 *tag=(issue81?16u:0u)+(ok?(rejoined?5u:1u):rc==WAIT_TIMEOUT?2u:rc==WAIT_OBJECT_0?3u:4u);
 return ok;
}


#include "etw79.h"
int q1390_sem_known_counter(vkb_device*d,VkSemaphore sem,uint64_t*out){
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
int q1390_sem_already_published(vkb_device *d, const VkSemaphoreWaitInfo *p){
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
/* Returns 1 when every awaited timeline value has already been submitted by a completed
 * synchronous vkQueueSubmit/vkQueueSubmit2 (recorded in timeline.signals[] only after
 * server ACK). Safe to bypass client aq_flush and server order_wait (VKB_CALL_POLL)
 * even while another thread is concurrently recording or submitting newer work. */
int q1390_sem_signal_submitted(vkb_device *d, const VkSemaphoreWaitInfo *p){
 if(!d||!p||p->pNext||!p->semaphoreCount||p->semaphoreCount>Q1380_MAX_QUEUES||!p->pSemaphores||!p->pValues)return 0;
 if(!q1390_native_sync(d)||vkb_async_results())return 0;
 int ok=0;
 AcquireSRWLockShared(&lk);
 vkb1390 *s=get(d);
 if(s&&!s->permanent_opaque){
  ok=1;
  for(unsigned i=0;i<p->semaphoreCount;i++){
   sem_slot *x=semfind(s,p->pSemaphores[i]);
   if(!x||!x->timeline.trusted||!x->timeline.generation){ok=0;break;}
   uint64_t need=p->pValues[i];
   if(need<=x->timeline.initial)continue;
   if(!x->timeline.count||need>x->timeline.signals[x->timeline.count-1].value){ok=0;break;}
  }
 }
 ReleaseSRWLockShared(&lk);
 return ok;
}
VkResult q1390_wait_publish(vkb_device*d,const VkSemaphoreWaitInfo*p){
 SP79(14,0);
 VkResult r=VK_SUCCESS; int handled=0;q54_fail=q54_op=q54_extra=q57_bits=q60_src=0;
 enum q1390_reason reason=Q1390_GATE_IDX;
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=get(d);
 uint64_t us76=0;unsigned tag76=0;int proceed76=1;
 if(s&&s->inflight&&p&&!p->pNext&&!p->flags&&p->semaphoreCount&&p->semaphoreCount<=Q1380_MAX_QUEUES){
   proceed76=q76_join(&s,d,&us76,&tag76);
   if(proceed76<0){ReleaseSRWLockExclusive(&lk);return VK_ERROR_DEVICE_LOST;}
 }
 batch130 obs;batch130*prev130=watch130;ptr130*prevmap130=map130;
 obs.serial=0;map130=NULL;watch130=NULL;
 if(span79.start&&s&&s->unique&&!prev130){
  new130(&obs,s->unique);watch130=&obs;
  save130(&obs,(r130){.kind=3,.v={span79.start,s->issue,s->writes.revision,s->writes.count,s->writes.overflow,s->opaque,s->inflight,s->nref,p?p->semaphoreCount:0,tag76}});
 }
 if(proceed76&&s&&!s->inflight&&!s->permanent_opaque&&q1390_native_sync(d)&&!vkb_async_results()&&p&&!p->pNext&&!p->flags&&
      p->semaphoreCount&&p->semaphoreCount<=Q1380_MAX_QUEUES){
  reason=Q1390_CERT_IDX;
  q1380_wait w[Q1380_MAX_QUEUES]={0};
  for(unsigned i=0;i<p->semaphoreCount;i++){
   sem_slot*x=semfind(s,p->pSemaphores[i]);
   if(x)w[i]=(q1380_wait){&x->timeline,x->timeline.generation,p->pValues[i]};
  }
  q1380_completion c=q1380_wait_certificate(w,p->semaphoreCount,true,true,true);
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
  if(!all_already_pub)for(unsigned j=0;j<p->semaphoreCount;j++){
    const q1380_timeline*t=w[j].timeline;
    if(t&&q59_maxsig<t->count)q59_maxsig=(unsigned)t->count;
    if(c.verified)continue;
    if(!t||!t->generation||t->generation!=w[j].generation){q59_cert|=1;continue;}
    if(!t->trusted){q59_cert|=t->count==Q1380_MAX_SIGNALS?2:4;continue;}
    if(!w[j].needed&&!t->initial&&!t->owner_q&&!t->count)continue;
    if(!t->owner_q)q59_cert|=8;
    else if(w[j].needed<=t->initial)q59_cert|=16;
    else if(!t->count||w[j].needed>t->signals[t->count-1].value)q59_cert|=32;
  }
  if(watch130){
   save130(watch130,(r130){.kind=4,.v={c.verified,c.count,s->writes.count,s->writes.revision,s->nref}});
   for(size_t j=0;j<c.count&&j<Q1380_MAX_QUEUES;j++)
    save130(watch130,(r130){.kind=8,.v={j,c.q[j].queue_generation,c.q[j].through_ticket}});
   for(size_t j=0;j<s->writes.count&&j<Q1380_MAX_WRITES;j++){
    const q1380_pending*x=s->writes.w+j;
    save130(watch130,(r130){.kind=6,.v={j,x->queue_generation,x->ticket,x->mem_generation,x->unknown?0:x->range.hi-x->range.lo,x->unknown,x->source,x->unknown?(uint32_t)x->range.lo:0,x->unknown?x->range.lo>>32:0,c.verified&&q1380_covered(*x,&c)}});
   }
  }
  if(c.verified){
   note_completed_queues(s,&c);
   if(!s->opaque&&!s->writes.overflow){
#ifdef QA1390_DESCRIPTOR_READY
    reason=Q1390_DESC_IDX;
    w62_tickets all={0};bool ok=true;
    for(unsigned i=0;i<s->nref&&ok;i++)
     ok=w62_join_tickets(&all,&s->ref[i].refs); /* includes pending writers too */
    q54_fail=ok?1:0;
    if(ok&&w62_validate_lock(&all)){
       q54_fail=14;
       reason=Q1390_RANGE_IDX;
       handled=q1390_publish_exact_all(d,&s->writes,&c,&r);w62_validate_unlock();
    }
#else
    reason=Q1390_RANGE_IDX;
    handled=q1390_publish_exact_all(d,&s->writes,&c,&r);
#endif
    if(handled!=1)for(size_t k=0;k<s->writes.count;k++)if(s->writes.w[k].unknown){uint64_t code=s->writes.w[k].range.lo;if((uint32_t)code==50004)x82_ticket(d,s->writes.w[k].queue_generation,s->writes.w[k].ticket,9,q1380_covered(s->writes.w[k],&c));if(!q54_op)q54_op=(unsigned)code;q57_bits|=(unsigned)(code>>32);}
    if(handled==1&&r==VK_SUCCESS)compact(s,&c);
    else if(handled!=1 && (all_records_covered(&s->writes,&c)||all_queues_quiescent(s))){
      /* Opaque submissions tied to covered tickets do not poison the device
       * forever. Only successful full stock publication with zero COH35 skips
       * establishes a new shadow baseline, while new submits are blocked. */
      bool all=false;
      r=q1390_full_idle_reconcile_reason(d,"WaitSemaphores",&all);
      handled=2;
      reason=Q1390_RECONCILE_IDX;
      if(r==VK_SUCCESS&&all&&q1380_rebase_stock_quiescent(&s->writes,s->writes.revision,true,true,true)){
        s->opaque=false;
#ifdef QA1390_DESCRIPTOR_READY
        s->nref=0;
#endif
        compact(s,&c);
      }
    }
   }else{
    /* Recover from ledger overflow / opaque epoch on the first proven
     * whole-device quiescent wait via full shadow reconcile + rebase. */
    compact_timelines(s,&c);
    if(all_queues_quiescent(s)){
      bool all=false;
      r=q1390_full_idle_reconcile_reason(d,"WaitSemaphores",&all);
      handled=2;
      reason=Q1390_RECONCILE_IDX;
      if(r==VK_SUCCESS&&all&&q1380_rebase_stock_quiescent(&s->writes,s->writes.revision,true,true,true)){
        s->opaque=false;
#ifdef QA1390_DESCRIPTOR_READY
        s->nref=0;
#endif
        compact(s,&c);
      }
    }else{
      reason=Q1390_GATE_IDX;
    }
   }
  }
 }
 if(s){
  q59_left=(unsigned)s->writes.count;
  if(!handled&&reason==Q1390_GATE_IDX){
   q59_gate=(s->inflight?1u:0u)|(s->opaque?2u:0u)|(s->writes.overflow?4u:0u);
#ifdef QA1390_DESCRIPTOR_READY
   if(s->nref==MAX_REFS)q59_gate|=8;
#endif
   if(!q59_gate)q59_gate=16;
  }
  if(handled==1)s->exact++;else {s->stock++;s->reasons[reason]++;}
  if((s->stock+s->exact)==1||((s->stock+s->exact)&63)==0)
   q29("QA1390_RANGE table=%u exact=%" PRIu64 " fallback=%" PRIu64 " opaque=%u inflight=%u"
       " gate=%" PRIu64 " cert=%" PRIu64 " desc=%" PRIu64 " range=%" PRIu64 " reconcile=%" PRIu64,
       d->obj.table,s->exact,s->stock,(unsigned)s->opaque,s->inflight,
       s->reasons[Q1390_GATE_IDX],s->reasons[Q1390_CERT_IDX],s->reasons[Q1390_DESC_IDX],
       s->reasons[Q1390_RANGE_IDX],s->reasons[Q1390_RECONCILE_IDX]);
 }
 const unsigned bin=!s?Q1391_UNKNOWN:(handled==1?Q1391_EXACT:(unsigned)reason);
#ifdef QA79_CAPTURE
 span79.arg=bin;
 span79.aux=(q54_fail&255u)|((q59_gate&255u)<<8)|((q59_cert&255u)<<16)|((tag76&255u)<<24);
 span79.reserved=(q54_extra&65535u)|((q54_op&65535u)<<16);
#endif
 ReleaseSRWLockExclusive(&lk);
 if(tag76){
#ifdef QA79_CAPTURE
  if(span79.start){Q79 j={span79.start,0,16,tag76,bin,0,0,(ULONG)us76};end79(&j);}
#endif
   static volatile LONG n76;
   if(InterlockedIncrement(&n76)<=160)q53_wait_log("QA76_JOIN table=%u tag=%u us=%llu bin=%u",d->obj.table,tag76,(unsigned long long)us76,bin);
 }
 if(!handled)r=vkb_avf_coherent_invalidate_all(d,"WaitSemaphores");
 q1391_note_wait(d,bin);
 if(watch130)save130(watch130,(r130){.kind=7,.v={bin,handled,(uint32_t)r,q54_fail,q54_op,q57_bits,q60_src,q59_left,q59_gate,q59_cert,obs.count,obs.more,begin79()}});
 map130=prevmap130;watch130=prev130;
 if(obs.serial)send130(&obs);
 return r;
}
VkResult q1390_idle_publish(vkb_device*d){
 // Caller has successful vkDeviceWaitIdle with host queue accesses externally synchronized.
 bool all=false;
 AcquireSRWLockExclusive(&lk);
 vkb1390*s=get(d);
 VkResult r=q1390_full_idle_reconcile(d,&all);
 if(r==VK_SUCCESS&&all&&s&&!s->inflight&&
    q1380_rebase_stock_quiescent(&s->writes,s->writes.revision,true,true,true)){
  s->opaque=false;
  s->permanent_opaque=false;
  for(unsigned i=0;i<QUEUES;i++)s->queues[i].done_ticket=s->queues[i].last_ticket;
#ifdef QA1390_DESCRIPTOR_READY
  s->nref=0;
#endif
 }
 ReleaseSRWLockExclusive(&lk);
 return r;
}
#endif
