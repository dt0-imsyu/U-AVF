#pragma once
#include "ring1561.h"
#include <winsvc.h>
#include <aclapi.h>
/* A sandbox client (AppContainer OR Restricted Token) cannot query SCM.
 * Accept only the local System-owned pipe in session zero. The offer must
 * still match both kernel PIDs and the 16-byte secret token. */
static int r61systempipe(HANDLE h){
 ULONG session=0;
 PSID owner=NULL;
 PSECURITY_DESCRIPTOR sd=NULL;
 BOOL got=GetNamedPipeServerSessionId(h,&session);
 trace156(22,got?0:GetLastError(),session);
 if(!got||session!=0)return 0;
 DWORD err=GetSecurityInfo(h,SE_KERNEL_OBJECT,OWNER_SECURITY_INFORMATION,
                          &owner,NULL,NULL,NULL,&sd);
 int ok=err==ERROR_SUCCESS&&owner&&
        (IsWellKnownSid(owner,WinLocalSystemSid)||IsWellKnownSid(owner,WinBuiltinAdministratorsSid));
 trace156(23,err,ok);
 if(sd)LocalFree(sd);
 if(!ok)SetLastError(err?err:ERROR_ACCESS_DENIED);
 return ok;
}
/* This fixed QA service is the only eligible broker. No authentication or
 * request bytes before checking the OS-reported pipe server process. */
static int r61broker(HANDLE h,ULONG *pid,uint32_t *why132){
 *why132=21;
 BOOL got=GetNamedPipeServerProcessId(h,pid);
 trace156(20,got?0:GetLastError(),*pid);
 if(!got||!*pid)return 0;
#ifdef R61_FIXTURE
 return *pid==GetCurrentProcessId();
#else
 *why132=22;
 if(r61container())return r61systempipe(h);
 SC_HANDLE scm=OpenSCManagerW(NULL,NULL,SC_MANAGER_CONNECT);
 DWORD scmErr=scm?0:GetLastError();
 trace156(24,scmErr,0);
 if(!scm){
  if(scmErr==ERROR_ACCESS_DENIED)return r61systempipe(h);
  SetLastError(scmErr);
  return 0;
 }
 *why132=23;
 SC_HANDLE svc=OpenServiceW(scm,L"UAVFMaliBridgeRelay",SERVICE_QUERY_STATUS);
 DWORD e132=svc?0:GetLastError();
 trace156(25,e132,0);
 if(!svc&&e132==ERROR_ACCESS_DENIED){
  CloseServiceHandle(scm);
  return r61systempipe(h);
 }
 int valid=0;
 if(svc){
  *why132=24;
  SERVICE_STATUS_PROCESS s={0};DWORD n=0;
  if(!QueryServiceStatusEx(svc,SC_STATUS_PROCESS_INFO,(BYTE*)&s,sizeof(s),&n))e132=GetLastError();
  else if(s.dwProcessId==*pid&&(s.dwCurrentState==SERVICE_RUNNING||s.dwCurrentState==SERVICE_START_PENDING)&&
     (s.dwServiceType&SERVICE_WIN32_OWN_PROCESS))valid=1;
  CloseServiceHandle(svc);
 }
 CloseServiceHandle(scm);
 if(!valid){if(!e132)*why132=25;SetLastError(e132);}
 trace156(26,e132,valid);
 return valid;
#endif
}
static int r61offerok(const r61offer*o,ULONG server,uint32_t token){
 return o->magic==R61_MAGIC&&o->version==R61_VERSION&&o->size==sizeof(r61shared)&&o->cap==R61_CAP&&
  o->service==server&&o->client==GetCurrentProcessId()&&o->token==token&&o->reserved==0;
}
static int r61name_global(const r61offer*o,unsigned i,char*name,size_t cap){
 static const char hex[]="0123456789abcdef";
 char id[33];for(unsigned j=0;j<16;j++){id[2*j]=hex[o->nonce[j]>>4];id[2*j+1]=hex[o->nonce[j]&15u];}id[32]=0;
 int n=snprintf(name,cap,"%sUAVF.QA.Bridge.%s.%u",R61_SCOPE,id,i);
 return n>0&&(size_t)n<cap;
}
/* 0 means TCP fallback strictly before activation. A negative return is
 * terminal; never reconnect/replay an ambiguous lane. */
static int r61try(r61*r,const uint8_t*token,uint32_t n){
 ULONG server=0;char name[96];r61offer o={0};
 r->side=0;r->step=1;
 /* Always request READ_CONTROL (part of GENERIC_READ on the pipe) so both
  * AppContainer and Restricted-Token clients can verify the System owner
  * via r61systempipe() when OpenSCManagerW returns ERROR_ACCESS_DENIED. */
 const DWORD access=FILE_READ_DATA|FILE_READ_ATTRIBUTES|SYNCHRONIZE|READ_CONTROL;
 r->pipe=CreateFileA(R61_PIPE,access,0,NULL,OPEN_EXISTING,
  FILE_FLAG_OVERLAPPED|SECURITY_SQOS_PRESENT|SECURITY_ANONYMOUS,NULL);
 trace156(10,r->pipe==INVALID_HANDLE_VALUE?GetLastError():0,0);
 if(r->pipe==INVALID_HANDLE_VALUE&&GetLastError()==ERROR_PIPE_BUSY){
  if(WaitNamedPipeA(R61_PIPE,75))r->pipe=CreateFileA(R61_PIPE,access,0,NULL,OPEN_EXISTING,
   FILE_FLAG_OVERLAPPED|SECURITY_SQOS_PRESENT|SECURITY_ANONYMOUS,NULL);
 }
 trace156(11,r->pipe==INVALID_HANDLE_VALUE?GetLastError():0,0);
 if(r->pipe==INVALID_HANDLE_VALUE)goto decline;
 r->step=2;if(!r61broker(r->pipe,&server,&r->step))goto decline;
 r->step=3;int received=r61io(r->pipe,&o,sizeof(o),0);
 trace156(30,received?0:GetLastError(),received);
 if(!received)goto decline;
 r->step=4;int valid=r61offerok(&o,server,n)&&(!n||(token&&n==16));
 trace156(31,valid?0:ERROR_INVALID_DATA,o.token==n);
 if(!valid)goto decline;
 int useGlobalFb=0;
 r->step=5;if(!r61name(&o,0,name,sizeof(name)))goto decline;
 r->map=OpenFileMappingA(FILE_MAP_READ|FILE_MAP_WRITE,FALSE,name);
 if(!r->map&&name[0]=='U'&&GetLastError()==ERROR_FILE_NOT_FOUND){
  if(r61name_global(&o,0,name,sizeof(name))){
   r->map=OpenFileMappingA(FILE_MAP_READ|FILE_MAP_WRITE,FALSE,name);
   if(r->map)useGlobalFb=1;
  }
 }
 trace156(40,r->map?0:GetLastError(),name[0]=='U');
 if(!r->map)goto decline;
 r->view=MapViewOfFile(r->map,FILE_MAP_READ|FILE_MAP_WRITE,0,0,sizeof(r61shared));
 trace156(41,r->view?0:GetLastError(),0);
 if(!r->view)goto decline;
 for(unsigned i=0;i<2;i++){
  r->step=6+i;
  int okN=useGlobalFb?r61name_global(&o,i+1,name,sizeof(name)):r61name(&o,i+1,name,sizeof(name));
  if(!okN)goto decline;
  r->wake[i]=OpenEventA(EVENT_MODIFY_STATE|SYNCHRONIZE,FALSE,name);
  trace156(42+i,r->wake[i]?0:GetLastError(),0);
  if(!r->wake[i])goto decline;
 }
 r->step=8;
 if(r61other(r)!=R61_NEW||__atomic_load_n(&r->view->side[0].state,__ATOMIC_ACQUIRE)!=R61_NEW)goto decline;
 r->remote=(uint32_t)server;r61clock(r);
 if(n){
  uint8_t*base=NULL;
  if(r61writable(r,&base)<(int)n)goto decline;
  memcpy(base,token,n);
  if(r61produce(r,(uint32_t)n)<0)goto decline;
 }
 r->step=9;
 if(!r61mark(r,R61_ACTIVE))goto fail;
 ULONGLONG start=GetTickCount64();
 for(;;){
  uint32_t state=r61other(r);
  if(state==R61_ACTIVE){trace156(50,0,1);r->step=0;return 1;}
  if(state!=R61_NEW||GetTickCount64()-start>R61_BIND_MS||r61pending(r,8)<0)goto fail;
 }
decline:
 trace156(51,0,r->step);
 r61close(r,0);return 0;
fail:
 trace156(52,0,r->step);
 r61close(r,0);return -1;
}
static int r61space(r61*r,int write,uint8_t**out,const uint8_t**in){
 ULONGLONG begin=0;int first=1;
 for(;;){
  uint32_t state=r61other(r);
  if(state!=R61_ACTIVE&&!(state==R61_FIN&&!write))return r61error(r);
  int k=write?r61writable(r,out):r61readable(r,in);
  if(k)return k;
  if(state==R61_FIN)return r61error(r);
  if(first){
   first=0;begin=GetTickCount64();
   uint64_t now=r61qpc();
   if(now&&r->hz){
    uint64_t until=now+r->hz*R61_SPIN_US/1000000;
    beginPoll68(r,write?R68_ROOM:R68_DATA);
    for(unsigned it=0;it<32768;it++){
     if(r61other(r)!=R61_ACTIVE)break;
     k=write?r61writable(r,out):r61readable(r,in);
     if(k){endPoll68(r);return k;}
     if((it&15u)==15u&&r61qpc()>=until)break;
     r->spins++;r61yield();
    }
    endPoll68(r);
    continue; /* final fresh check after disarming before any sleep */
   }
  }
  if(GetTickCount64()-begin>=R61_IDLE_MS||r61pending(r,12)<0)return r61error(r);
 }
}
#include "ticket71.h"
static int r61write2(r61*r,const void*one,size_t a,const void*two,size_t b){
 const uint8_t *u=one,*v=two;
 if((a&&!u)||(b&&!v)||SIZE_MAX-a<b)return r61error(r);
 while(a||b){
  uint8_t*p=NULL;int n=r61space(r,1,&p,NULL);
  if(n<=0)return -1;
  size_t first=a<(size_t)n?a:(size_t)n;
  size_t free_n=(size_t)n-first,second=b<free_n?b:free_n;
  if(first){memcpy(p,u,first);a-=first;u+=first;}
  if(second){memcpy(p+first,v,second);b-=second;v+=second;}
  if(r61produce(r,(uint32_t)(first+second))<0)return -1;
 }
 return 0;
}
static int r61read(r61*r,void*dest,size_t bytes){
 uint8_t*p=dest;
 if(bytes&&!dest)return r61error(r);
 while(bytes){
  const uint8_t*b=NULL;int n=r61space(r,0,NULL,&b);
  if(n<=0)return -1;
  size_t take=bytes<(size_t)n?bytes:(size_t)n;
  memcpy(p,b,take);
  if(r61consume(r,(uint32_t)take)<0)return -1;
  p+=take;bytes-=take;
 }
 return 0;
}
