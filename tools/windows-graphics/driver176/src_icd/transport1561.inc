/* Byte-exact Windows only. The application HELLO, replies, queue barriers,
 * async watermark and all subsequent ordinals remain unchanged. */
_Static_assert(sizeof(vkb_msg_hdr)==40,"VKB wire");
static int r61sendmsg(vkb_conn*c,const vkb_msg_hdr*h,const void*p,const int*fds,int n){
 if(!c->ring.active)return c->ring.pending71?-1:vkb_send_msg(c->sock,h,p,fds,n);
 if(n||h->nfds||h->magic!=VKB_MAGIC||h->size>268435456u||
    (c->ring.pending71?
       (h->flags||h->cmd!=VKB_CMD_vkbAvfMemoryCopy||r71commit(&c->ring,h,sizeof(*h),p,h->size)<0):
       r61write2(&c->ring,h,sizeof(*h),p,h->size)<0)){
  r61error(&c->ring);WSASetLastError(WSAECONNABORTED);return -1;
 }
 return 0;
}
static int r61recvmsg(vkb_conn*c,vkb_msg_hdr*h,uint8_t**p,size_t*cap,int*fds,int*n,avf_download*span){
 if(!c->ring.active)return vkb_recv_msg(c->sock,h,p,cap,fds,n);
 *n=0;
 if(r61read(&c->ring,h,sizeof(*h))<0||h->magic!=VKB_MAGIC||h->nfds||h->size>268435456u)goto lost;
 /* TCP, short/error replies and all other calls keep the ordinary decoder.
  * Read exactly one result before writing the validated payload to its final
  * mapping. The cursor is released by r61read only after each span is copied. */
 if(span && h->cmd==VKB_ST_OK && span->size && span->size<=VKB_AVF_COPY_LIMIT &&
    h->size==sizeof(uint32_t)+span->size && *cap>=sizeof(uint32_t)){
  uint32_t result;
  if(r61read(&c->ring,&result,sizeof(result))<0 || result!=VK_SUCCESS)goto lost;
  if(r61read(&c->ring,span->dst,span->size)<0)goto lost;
  memcpy(*p,&result,sizeof(result));
  h->size=sizeof(result);
  span->received=1;
  return 0;
 }
 if(h->size>*cap){
  size_t k=*cap?*cap:65536;
  while(k<h->size)k*=2;
  uint8_t*next=realloc(*p,k);
  if(!next)goto lost;
  *p=next;*cap=k;
 }
 if(h->size&&r61read(&c->ring,*p,h->size)<0)goto lost;
 return 0;
lost:
 r61error(&c->ring);WSASetLastError(WSAECONNABORTED);return -1;
}
/* One credential per connection attempt, including pre-activation TCP
 * fallback. No CRT reopen and no HELLO on missing/malformed credentials. */
typedef struct { uint8_t bytes[16]; unsigned length; } qa157_key;
static void qa157_clear(qa157_key *k){ SecureZeroMemory(k,sizeof(*k)); }
static int qa157_parse(const char *text, DWORD n, qa157_key *key){
 if(n!=32 && !(n==33 && text[32]=='\n') &&
    !(n==34 && text[32]=='\r' && text[33]=='\n'))return 0;
 for(unsigned i=0;i<32;i++){
  unsigned x=(unsigned char)text[i];
  if(x>='0'&&x<='9')x-='0';
  else if(x>='a'&&x<='f')x=x-'a'+10;
  else if(x>='A'&&x<='F')x=x-'A'+10;
  else return 0;
  if(i&1)key->bytes[i/2]|=(uint8_t)x;
  else key->bytes[i/2]=(uint8_t)(x<<4);
 }
 key->length=16;
 return 1;
}
static int qa157_load(qa157_key *key){
 DWORD ac=0,len=0;
 BOOL got=GetTokenInformation((HANDLE)(LONG_PTR)-4,TokenIsAppContainer,&ac,sizeof(ac),&len);
 trace156(1,got?0:GetLastError(),ac);
 const char*tfile=getenv("VKBRIDGE_AVF_TOKEN_FILE");
 if(!tfile||!*tfile)tfile="C:\\ProgramData\\U-AVF\\vkb-token";
 if(!strcmp(tfile,"none"))return 1;
 HANDLE tf=CreateFileA(tfile,GENERIC_READ,FILE_SHARE_READ|FILE_SHARE_WRITE,NULL,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,NULL);
 trace156(2,tf==INVALID_HANDLE_VALUE?GetLastError():0,0);
 if(tf==INVALID_HANDLE_VALUE)return 0;
 char hex[35]={0};DWORD k=0;
 BOOL readOk=ReadFile(tf,hex,sizeof(hex),&k,NULL);
 trace156(3,readOk?0:GetLastError(),readOk&&k>=32);
 CloseHandle(tf);
 int valid=readOk&&qa157_parse(hex,k,key);
 SecureZeroMemory(hex,sizeof(hex));
 trace156(4,valid?0:ERROR_INVALID_DATA,valid);
 return valid;
}
