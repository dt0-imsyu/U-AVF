/* QA Windows intra-guest byte transport. Two independent 256 KiB SPSC
 * byte streams per authenticated lane. No offsets, pointers, lengths or
 * state supplied by a peer are ever trusted as local ownership cursors.
 * Views are not retained after advancing their owning cursor. */
#pragma once
#include <windows.h>
#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#define R61_CAP (256u*1024u)
#define R61_VERSION 0x01000171u
#define R71_MAX (1024u*1024u)
#define R71_MARK 0x71u
#define R61_MAGIC 0x314d4853u
#define R61_SPIN_US 180u
#define R61_BIND_MS 3500u
#define R61_IDLE_MS 60000u
#define R61_LOCAL_LIMIT 112
#ifdef R61_FIXTURE
#define R61_SCOPE "Local\\"
#define R61_PIPE "\\\\.\\pipe\\UAVF-QA-local-fixture-1561"
#else
#define R61_SCOPE "Global\\"
#define R61_PIPE "\\\\.\\pipe\\UAVF-MaliBridge-QA-4058-Shm-1561"
#endif
enum {R61_NEW=0,R61_ACTIVE=1,R61_FIN=2,R61_BROKEN=3};
typedef struct {
 uint64_t sent,consumed; /* only this side writes either */
 uint32_t state,spare;
 uint64_t publishedAt,consumedAt;
 uint64_t blockAt;
 uint32_t blockSize;
 uint8_t padding[12];
} r61line;
typedef struct {
 r61line side[2];
 uint8_t data[2][R61_CAP];
 uint8_t bulk71[R71_MAX];
} r61shared;
typedef struct {
 uint32_t magic,version,size,cap,service,client,token,reserved;
 unsigned char nonce[16];
} r61offer;
_Static_assert(sizeof(r61line)==64&&sizeof(r61shared)==128+2*R61_CAP+R71_MAX,"ring layout");
_Static_assert(sizeof(r61offer)==48,"offer layout");
_Static_assert((R61_CAP&(R61_CAP-1))==0,"power-of-two ring");
_Static_assert(__atomic_always_lock_free(8,0),"real process-shared atomic required");
typedef struct {
 HANDLE pipe,map,wake[2],peer,timer;
 r61shared *view;
 uint64_t tx,rx,peerSent,peerConsumed,hz;
 uint64_t sleeps,publish,notified,spins,elided;
 uint32_t side,remote,active,broken,step;
 uint32_t pending71,prefix71;
 uint64_t last71;
} r61;
static inline uint64_t r61qpc(void){LARGE_INTEGER v;return QueryPerformanceCounter(&v)?(uint64_t)v.QuadPart:0;}
static inline void r61clock(r61*r){
 LARGE_INTEGER f;
 r->hz=QueryPerformanceFrequency(&f)&&f.QuadPart>=1000000?(uint64_t)f.QuadPart:0;
}
static inline void r61yield(void){
#if defined(__aarch64__) || defined(_M_ARM64) || defined(_M_ARM64EC) || defined(_ARM64EC_)
 __asm__ __volatile__("yield");
#else
 __asm__ __volatile__("pause");
#endif
}
static inline int r61container(void){
 DWORD ac=0,bytes=0;
 return GetTokenInformation((HANDLE)(LONG_PTR)-4,TokenIsAppContainer,
                            &ac,sizeof(ac),&bytes)&&ac;
}
static inline int r61name(const r61offer*o,unsigned i,char*name,size_t cap){
 static const char hex[]="0123456789abcdef";
 char id[33];for(unsigned j=0;j<16;j++){id[2*j]=hex[o->nonce[j]>>4];id[2*j+1]=hex[o->nonce[j]&15u];}id[32]=0;
 int n=snprintf(name,cap,"%sUAVF.QA.Bridge.%s.%u",r61container()?"":R61_SCOPE,id,i);
 return n>0&&(size_t)n<cap;
}
static inline uint32_t r61other(const r61*r){
 return __atomic_load_n(&r->view->side[1-r->side].state,__ATOMIC_ACQUIRE);
}
static inline int r61signal(r61*r){
 r->notified++;
 return SetEvent(r->wake[1-r->side])!=0;
}
/* A private peer can advertise a bounded active poll using the former
 * reserved word. Zero is unconditionally event-driven as in .126.
 * No hint is trusted as proof of data or credit. Ownership and bounds still
 * come exclusively from r61readable/r61writable. FIN/BROKEN always signal.
 * The publishing side orders cursor-store -> hint-read; the polling side
 * orders clear-hint -> both cursor rechecks before a kernel wait. Without
 * these two full fences store buffering could lose the only wakeup. */
#define R68_POLL 0x6811ba00u
#define R68_DATA 1u
#define R68_ROOM 2u
static inline void beginPoll68(r61*r,uint32_t mask){
 __atomic_store_n(&r->view->side[r->side].spare,R68_POLL|mask,__ATOMIC_RELEASE);
}
static inline void endPoll68(r61*r){
 __atomic_store_n(&r->view->side[r->side].spare,0,__ATOMIC_RELEASE);
 __atomic_thread_fence(__ATOMIC_SEQ_CST);
}
static inline int notify68(r61*r,uint32_t mask){
 __atomic_thread_fence(__ATOMIC_SEQ_CST);
 uint32_t peer=__atomic_load_n(&r->view->side[1-r->side].spare,__ATOMIC_ACQUIRE);
 if((peer&~3u)==R68_POLL&&(peer&mask)){r->elided++;return 1;}
 return r61signal(r);
}
static inline int r61mark(r61*r,uint32_t state){
 if(!r->view||!r->wake[1-r->side])return 0;
 if(state==R61_BROKEN)r->broken=1;
 if(state!=R61_ACTIVE)endPoll68(r);
 if(state==R61_ACTIVE)r->active=1;
 __atomic_store_n(&r->view->side[r->side].state,state,__ATOMIC_RELEASE);
 return r61signal(r);
}
static inline int r61error(r61*r){
 if(!r->broken){r->broken=1;if(r->active)r61mark(r,R61_BROKEN);}
 SetLastError(ERROR_BROKEN_PIPE);
 return -1;
}
static inline void r61close(r61*r,int orderly){
 DWORD e=GetLastError();
 if(r->view){
  if(r->active)r61mark(r,orderly&&!r->broken?R61_FIN:R61_BROKEN);
  UnmapViewOfFile(r->view);
 }
 HANDLE a[]={r->map,r->wake[0],r->wake[1],r->peer,r->timer,r->pipe};
 for(unsigned j=0;j<sizeof(a)/sizeof(a[0]);j++)if(a[j]&&a[j]!=INVALID_HANDLE_VALUE)CloseHandle(a[j]);
 uint32_t step=r->step;memset(r,0,sizeof(*r));r->step=step;
 SetLastError(e);
}
static inline int r61readable(r61*r,const uint8_t**base){
 uint64_t sent=__atomic_load_n(&r->view->side[1-r->side].sent,__ATOMIC_ACQUIRE);
 if(sent<r->peerSent||sent<r->rx||sent-r->rx>R61_CAP)return r61error(r);
 r->peerSent=sent;
 uint32_t at=(uint32_t)r->rx&(R61_CAP-1),left=R61_CAP-at;
 uint32_t n=(uint32_t)(sent-r->rx);*base=r->view->data[1-r->side]+at;
 return (int)(n<left?n:left);
}
static inline int r61writable(r61*r,uint8_t**base){
 uint64_t ack=__atomic_load_n(&r->view->side[1-r->side].consumed,__ATOMIC_ACQUIRE);
 if(ack<r->peerConsumed||ack>r->tx||r->tx-ack>R61_CAP)return r61error(r);
 r->peerConsumed=ack;
 uint32_t at=(uint32_t)r->tx&(R61_CAP-1),left=R61_CAP-at;
 uint32_t n=R61_CAP-(uint32_t)(r->tx-ack);*base=r->view->data[r->side]+at;
 return (int)(n<left?n:left);
}
static inline int r61consume(r61*r,uint32_t n){
 if(!n||n>r->peerSent-r->rx||n>R61_CAP-((uint32_t)r->rx&(R61_CAP-1)))return r61error(r);
 r->rx+=n;
 if(r->side)__atomic_store_n(&r->view->side[1].consumedAt,r61qpc(),__ATOMIC_RELAXED);
 __atomic_store_n(&r->view->side[r->side].consumed,r->rx,__ATOMIC_RELEASE);
 return notify68(r,R68_ROOM)?0:r61error(r);
}
static inline int r61produce(r61*r,uint32_t n){
 if(!n||n>R61_CAP-(r->tx-r->peerConsumed)||n>R61_CAP-((uint32_t)r->tx&(R61_CAP-1))||UINT64_MAX-r->tx<n)return r61error(r);
 r->tx+=n;r->publish++;
 if(r->side)__atomic_store_n(&r->view->side[1].publishedAt,r61qpc(),__ATOMIC_RELAXED);
 __atomic_store_n(&r->view->side[r->side].sent,r->tx,__ATOMIC_RELEASE);
 return notify68(r,R68_DATA)?0:r61error(r);
}
static inline int r61live(r61*r){
 if(r->peer){
  DWORD rc=WaitForSingleObject(r->peer,0);
  if(rc==WAIT_OBJECT_0)return 0;
  if(rc==WAIT_FAILED){
   DWORD code=0;
   if(!GetExitCodeProcess(r->peer,&code)||code!=STILL_ACTIVE)return 0;
  }
 }
 return !r->pipe||PeekNamedPipe(r->pipe,NULL,0,NULL,NULL,NULL)!=0;
}
static inline int r61pending(r61*r,uint32_t ms){
 DWORD rc=WaitForSingleObject(r->wake[r->side],ms);
 r->sleeps++;
 if(rc==WAIT_OBJECT_0)return 1;
 if(rc==WAIT_TIMEOUT&&r61live(r))return 0;
 return r61error(r);
}
static inline int r61io(HANDLE pipe,void*data,DWORD size,int writing){
 OVERLAPPED ov={0};
 ov.hEvent=CreateEventW(NULL,TRUE,FALSE,NULL);
 if(!ov.hEvent)return 0;
 DWORD got=0;
 BOOL ok=writing?WriteFile(pipe,data,size,&got,&ov):ReadFile(pipe,data,size,&got,&ov);
 if(!ok&&GetLastError()==ERROR_IO_PENDING){
  DWORD result=WaitForSingleObject(ov.hEvent,R61_BIND_MS);
  if(result!=WAIT_OBJECT_0){
   CancelIoEx(pipe,&ov);
   (void)GetOverlappedResult(pipe,&ov,&got,TRUE);
  }else ok=GetOverlappedResult(pipe,&ov,&got,FALSE);
 }
 CloseHandle(ov.hEvent);return ok&&got==size;
}

