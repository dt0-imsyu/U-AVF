#ifndef Q1548_WINDOW_H
#define Q1548_WINDOW_H
#include "q1542.h"
/* A byte-stream alternative for complete ordered upload groups. No knowledge
 * of process, memory, format or ownership. No destination reads. Existing
 * same-lane acknowledged immutable bytes are the only inter-message input.
 * Every match checked byte-for-byte, never established from a fingerprint.
 * Exactly two wire sources: previous acknowledged stream or earlier bytes of
 * this stream. Decoder also checks all reconstructed application records. */
#define Q1548_CAP UINT64_C(0x3135353146564155)
#define Q1548_MIN 64u
#define Q1548_BUCKETS 16384u
#define Q1548_LIT 0u
#define Q1548_PREV 1u
#define Q1548_SELF 2u
typedef struct { uint32_t old[Q1548_BUCKETS],old2[Q1548_BUCKETS],now[Q1548_BUCKETS]; }q1548dict;
typedef struct {uint8_t*p;uint32_t lim,n,tokens,base;}q1548out;
/* .128: exact comparison, normal cached immutable history, no reads from guest
 * mapped ranges. A hint can only choose an offset; every byte still compares.
 * No decoder, ownership, wire-version or content-class changes. */
#if defined(__aarch64__) || defined(_M_ARM64) || defined(_M_ARM64EC) || defined(_ARM64EC_)
#include <arm_neon.h>
static inline int eq68(const uint8_t*x,const uint8_t*y){
 uint8x16_t a=veorq_u8(vld1q_u8(x),vld1q_u8(y));
 uint8x16_t b=veorq_u8(vld1q_u8(x+16),vld1q_u8(y+16));
 uint8x16_t c=veorq_u8(vld1q_u8(x+32),vld1q_u8(y+32));
 uint8x16_t d=veorq_u8(vld1q_u8(x+48),vld1q_u8(y+48));
 return !vmaxvq_u8(vorrq_u8(vorrq_u8(a,b),vorrq_u8(c,d)));
}
static inline int eq256_68(const uint8_t*x,const uint8_t*y){
 uint8x16_t a=vdupq_n_u8(0),b=a,c=a,d=a;
#pragma clang loop unroll(full)
 for(unsigned k=0;k!=256;k+=64){
  a=vorrq_u8(a,veorq_u8(vld1q_u8(x+k),vld1q_u8(y+k)));
  b=vorrq_u8(b,veorq_u8(vld1q_u8(x+k+16),vld1q_u8(y+k+16)));
  c=vorrq_u8(c,veorq_u8(vld1q_u8(x+k+32),vld1q_u8(y+k+32)));
  d=vorrq_u8(d,veorq_u8(vld1q_u8(x+k+48),vld1q_u8(y+k+48)));
 }
 return !vmaxvq_u8(vorrq_u8(vorrq_u8(a,b),vorrq_u8(c,d)));
}
#else
#include <emmintrin.h>
static inline int eq68(const uint8_t*x,const uint8_t*y){
 __m128i both=_mm_set1_epi8(-1);
 for(unsigned k=0;k<64;k+=16){
  __m128i a=_mm_loadu_si128((const __m128i*)(const void*)(x+k));
  __m128i b=_mm_loadu_si128((const __m128i*)(const void*)(y+k));
  both=_mm_and_si128(both,_mm_cmpeq_epi8(a,b));
 }
 return _mm_movemask_epi8(both)==65535;
}
static inline int eq256_68(const uint8_t*x,const uint8_t*y){
 return eq68(x,y)&&eq68(x+64,y+64)&&eq68(x+128,y+128)&&eq68(x+192,y+192);
}
#endif
static inline uint32_t min68(uint32_t a,uint32_t b){return a<b?a:b;}
static __attribute__((noinline)) uint32_t ext68(const uint8_t*x,const uint8_t*y,uint32_t n){
 uint32_t k=64;
 while(n-k>=256&&eq256_68(x+k,y+k))k+=256;
 while(n-k>=64&&eq68(x+k,y+k))k+=64;
 while(n-k>=8){
  uint64_t q=q1478u64(x+k)^q1478u64(y+k);
  if(q)return k+(uint32_t)__builtin_ctzll(q)/8;
  k+=8;
 }
 while(k<n&&x[k]==y[k])k++;
 return k;
}
static inline uint32_t q1548match(const uint8_t*x,const uint8_t*y,uint32_t n){
 if(n<64||q1478u64(x)!=q1478u64(y)||q1478u64(x+56)!=q1478u64(y+56)||!eq68(x,y))return 0;
 return ext68(x,y,n);
}
static __attribute__((noinline)) uint32_t back68(const uint8_t*x,const uint8_t*y,uint32_t n){
 uint32_t k=0;
 while(n-k>=64&&eq68(x-k-64,y-k-64))k+=64;
 while(n-k>=8){
  uint64_t q=q1478u64(x-k-8)^q1478u64(y-k-8);
  if(q)return k+(uint32_t)__builtin_clzll(q)/8;
  k+=8;
 }
 while(k<n&&x[-(int32_t)k-1]==y[-(int32_t)k-1])k++;
 return k;
}
_Static_assert(Q1542_LIMIT<0x00fffffeu,"tagged positive offsets");
_Static_assert(__BYTE_ORDER__==__ORDER_LITTLE_ENDIAN__,"count trailing mismatches");
#define HASH68_MASK 0x00ffffffu
static inline uint32_t key68(const uint8_t*p){
 uint64_t a=q1478u64(p),b=q1478u64(p+40);
 return (uint32_t)(((a^(b>>17)^(b<<9))*UINT64_C(0x9e3779b185ebca87))>>32);
}
static inline uint32_t try68(const uint8_t*x,uint32_t n,const uint8_t*y,uint32_t m,
                           uint32_t i,uint32_t pos){
 if(pos>=m||i>=n)return 0;
 return q1548match(x+i,y+pos,min68(n-i,m-pos));
}
typedef struct {int32_t last,step;uint32_t start,len,advance;int valid;} pred68;
static inline void learn68(pred68*h,uint32_t i,uint32_t j,uint32_t len){
 if(len<256)return;
 int32_t delta=(int32_t)j-(int32_t)i;
 h->step=h->valid?delta-h->last:0;
 h->advance=h->valid?i-h->start:0;
 h->valid=1;h->start=i;h->last=delta;h->len=len;
}
/* Recover arbitrary shifted spans in one probe after two long runs. The
 * stride can change or be absent. Slice bulk equality and both boundaries
 * are verified again, including on an overlapping immutable self reference. */
static inline uint32_t probe68(const uint8_t*x,uint32_t n,uint32_t start,const uint8_t*y,
 uint32_t m,pred68*h,int self,uint32_t*where,uint32_t*source){
 if(!h->valid||h->start+h->len+8192<start)return 0;
 uint32_t next=h->start+h->advance;
 uint32_t adjust=h->len<512?48:128;
 uint32_t steps[6]={next<start?start:next+adjust,start+adjust,start+32,start+512,start+1024,start};
 for(unsigned k=0;k<6;k++){
  uint32_t i=steps[k];if(i>=n||i-start>3072)continue;
  uint32_t j=i+(uint32_t)h->last+((k==1||k==5)?0:(uint32_t)h->step);
  if(self&&(j>=i||i-j<8))continue;
  uint32_t len=try68(x,n,y,m,i,j);
  if(!len)continue;
  uint32_t b=back68(x+i,y+j,min68(i-start,j));
  if(len+b<256&&i-start-b>24)continue;
  *where=i-b;*source=j-b;return len+b;
 }
 return 0;
}
static inline int q1548write(q1548out*o,uint32_t kind,uint32_t n,uint32_t pos,const uint8_t*lit){
 if(!n)return 1;
 uint32_t size=kind?8:n+4;
 if(n>Q1542_LIMIT||size>o->lim-o->n)return 0;
 uint8_t*p=o->p+o->n;
 q1542put32(p,(kind<<30)|n);
 if(kind)q1542put32(p+4,pos);else memcpy(p+4,lit,n);
 o->n+=size;o->tokens++;o->base|=kind==Q1548_PREV;return 1;
}
static inline int q1548body(const qs1542*s,const uint8_t*flat,uint32_t n,q1548out*o,q1548dict*dict){
 uint32_t past=s->ptr&&s->seq&&s->size<=Q1542_LIMIT?s->size:0;
#ifdef Q1555_CAPTURE
 Q79 q101={begin79(),0,101,past,n,0,0,0};
#endif
 uint32_t stride=past<524288?32:past<1572864?64:128;
 for(uint32_t j=0;j+64<=past;j+=stride){
  uint32_t h=key68(s->ptr+j),k=h&(Q1548_BUCKETS-1);
  dict->old2[k]=dict->old[k];dict->old[k]=(h&~HASH68_MASK)|(j+1);
 }
#ifdef Q1555_CAPTURE
 if(q101.start)end79(&q101);
 Q79 q102 __attribute__((cleanup(end79)))={begin79(),0,102,n,past,0,0,0};
#endif
 pred68 prior={0},self={0};
 uint32_t i=0,start=0,miss=0,moderate=0;
 while(i+64<=n){
  uint32_t len=0,src=0,kind=Q1548_PREV;
  if(!miss){
   if(past&&prior.valid&&prior.len>=256&&i+80<=n){
    uint32_t j=i+16u+(uint32_t)prior.last;
    uint32_t x=try68(flat,n,s->ptr,past,i+16,j);
    if(x>=192){len=x;i+=16;src=j;}
   }
   if(!len&&past)len=probe68(flat,n,i,s->ptr,past,&prior,0,&i,&src);
   if(!len&&self.valid&&(!prior.valid||i-prior.start>prior.len+512||self.len>prior.len/2)){
    len=probe68(flat,n,i,flat,n,&self,1,&i,&src);
    if(len)kind=Q1548_SELF;
   }
   if(!len&&past){
    src=i;len=try68(flat,n,s->ptr,past,i,i);
    if(!len&&i+96<=n){
     uint32_t j=i+32;
     len=try68(flat,n,s->ptr,past,j,j);
     if(len){i=j;src=j;}
    }
   }
  }
  if(!len){
   uint32_t h=key68(flat+i),k=h&(Q1548_BUCKETS-1),tag=h&~HASH68_MASK;
   uint32_t recent=dict->old[k],alt=dict->old2[k],now=dict->now[k];
   if(recent&&(recent&~HASH68_MASK)==tag){
    src=(recent&HASH68_MASK)-1;len=try68(flat,n,s->ptr,past,i,src);
   }
   if(!len&&alt&&(alt&~HASH68_MASK)==tag){
    src=(alt&HASH68_MASK)-1;len=try68(flat,n,s->ptr,past,i,src);
   }
   if(now&&i-((now&HASH68_MASK)-1)>=8&&len<512&&(now&~HASH68_MASK)==tag){
    uint32_t where=(now&HASH68_MASK)-1,temp=try68(flat,n,flat,n,i,where);
    if(temp>len){len=temp;src=where;kind=Q1548_SELF;}
   }
   if(!now||i-((now&HASH68_MASK)-1)>=8)dict->now[k]=tag|(i+1);
   if(!len){
    ++miss;
    if(n<1572864&&miss<=96)i++;
    else if(n<1572864&&miss<252)i+=3;
    else if(n<1572864&&miss<448)i+=11;
    else if(miss<=28&&!moderate)i++;
    else if(miss<112)i+=3;
    else if(miss<240)i+=11;
    else i+=31;
    continue;
   }
  }
  const uint8_t*base=kind==Q1548_PREV?s->ptr:flat;
  uint32_t back=back68(flat+i,base+src,min68(i-start,src));
  i-=back;src-=back;len+=back;
  if(i-start>=128){
   uint32_t j=start+8;
   uint32_t run=q1548match(flat+j,flat+start,i-j);
   if(run){
    if(!q1548write(o,0,8,0,flat+start)||!q1548write(o,Q1548_SELF,run,start,NULL))return 0;
    start=j+run;
   }
  }
  if(!q1548write(o,0,i-start,0,flat+start)||
     !q1548write(o,kind,len,src,NULL))return 0;
  learn68(kind==Q1548_PREV?&prior:&self,i,src,len);
  moderate=len<192&&i-start>40;
  i+=len;start=i;miss=0;
 }
 return q1548write(o,0,n-start,0,flat+start);
}
static inline uint32_t q1571pack(const qs1542*s,const uint8_t*flat,uint32_t n,
 const qrec1542*a,uint32_t count,uint64_t dev,uint8_t*z){
 if(!s||s->bad||s->seq==UINT64_MAX||!flat||!count||count>Q1542_MAXCOUNT||!a||
    !z||!dev||!n||n>Q1542_LIMIT)return 0;
 if(n<Q1542_SAVE_MIN)return 0;
 uint32_t prefix=Q1542_HEADER+4*count,limit=n-n/8,sum=0;
 for(uint32_t i=0;i<count;i++){if(a[i].n<29||a[i].n>n-sum)return 0;sum+=a[i].n;}
 if(sum!=n)return 0;
 q1548dict*dict=(q1548dict*)calloc(1,sizeof(*dict));
 q1548out out={z,limit,prefix,0,0};
 int ok=dict&&z&&q1548body(s,flat,n,&out,dict);
 free(dict);
 if(!ok)return 0;
 memset(z,0,prefix);
 q1542put64(z,dev);q1542put64(z+8,Q1542_CAP);q1542put64(z+16,s->seq+1);
 q1542put32(z+24,out.n-29);z[28]=Q1542_OP;z[29]=(uint8_t)count;z[30]=2;
 q1542put64(z+32,out.base?s->seq:0);q1542put32(z+40,n);
 q1542put32(z+44,out.n-prefix);q1542put32(z+48,out.tokens);q1542put32(z+52,~out.tokens);
 for(uint32_t i=0;i<count;i++)q1542put32(z+Q1542_HEADER+4*i,a[i].n);
 return out.n;
}
static inline uint32_t q1548send(const qs1542*s,const uint8_t*flat,uint32_t n,
 const qrec1542*a,uint32_t count,uint64_t dev,q1542emit sink,void*arg){
 if(!s||s->bad||s->seq==UINT64_MAX||!flat||!count||count>Q1542_MAXCOUNT||!a||
    !sink||!dev||!n||n>Q1542_LIMIT)return 0;
 if(n<Q1542_SAVE_MIN)return q1542send(s,flat,n,a,count,dev,sink,arg);
 uint32_t limit=n-n/8,sum=0;
 for(uint32_t i=0;i<count;i++){if(a[i].n<29||a[i].n>n-sum)return 0;sum+=a[i].n;}
 if(sum!=n)return 0;
 uint8_t*z=(uint8_t*)malloc(limit);
 uint32_t wire=q1571pack(s,flat,n,a,count,dev,z);
 if(wire)sink(arg,z,wire);
 free(z);
 return wire?wire:q1542send(s,flat,n,a,count,dev,sink,arg);
}
static inline int q1548decode(const qs1542*s,const uint8_t*p,size_t n,uint64_t dev,
 uint8_t**flat,uint32_t*bytes,qrec1542*a,uint32_t*count){
 if(!p||n<Q1542_HEADER||n>Q1542_PREFIX+Q1542_LIMIT)return 0;
 if(p[30]==1)return q1542decode(s,p,n,dev,flat,bytes,a,count);
 if(!s||s->bad||s->seq==UINT64_MAX||!dev||!flat||*flat||!bytes||!a||!count||
    q1478u64(p)!=dev||q1478u64(p+8)!=Q1542_CAP||q1478u64(p+16)!=s->seq+1||
    q1478u32(p+24)!=n-29||p[28]!=Q1542_OP||p[30]!=2||p[31])return 0;
 uint32_t nr=p[29],size=q1478u32(p+40),at=Q1542_HEADER+nr*4,tokens=q1478u32(p+48);
 uint64_t base=q1478u64(p+32);
 if(!nr||nr>Q1542_MAXCOUNT||at>=n||size<Q1542_SAVE_MIN||size>Q1542_LIMIT||
    n>size-size/8||q1478u32(p+44)!=n-at||!tokens||tokens>2*(size/Q1548_MIN)+1||
    q1478u32(p+52)!=~tokens||
    (base&&(!s->ptr||base!=s->seq||s->size>Q1542_LIMIT||s->size<Q1542_SAVE_MIN)))return 0;
 uint32_t total=0;
 for(uint32_t i=0;i<nr;i++){
  uint32_t k=q1478u32(p+Q1542_HEADER+4*i);
  if(k<29||k>size-total)return 0;
  a[i].n=k;total+=k;
 }
 if(total!=size)return 0;
 uint8_t*z=(uint8_t*)malloc(size);if(!z)return -1;
 uint32_t end=0,used=0,prevlit=0;
 for(uint32_t i=0;i<tokens;i++){
  if(n-at<4)goto bad;
  uint32_t t=q1478u32(p+at),code=t>>30,len=t&0x3fffffff;at+=4;
  if(!len||len>size-end)goto bad;
  if(code==Q1548_LIT){
   if(prevlit||len>n-at)goto bad;
   memcpy(z+end,p+at,len);at+=len;
  }else{
   if(len<Q1548_MIN||n-at<4)goto bad;
   uint32_t pos=q1478u32(p+at);at+=4;
   if(code==Q1548_PREV){
    if(!base||pos>s->size||len>s->size-pos)goto bad;
    memcpy(z+end,s->ptr+pos,len);used=1;
   }else if(code==Q1548_SELF){
    if(pos>end||end-pos<8)goto bad;
    uint32_t left=len,from=end;
    while(left){
     uint32_t step=from-pos<left?from-pos:left;
     memcpy(z+from,z+pos,step);from+=step;left-=step;
    }
   }else goto bad;
  }
  end+=len;prevlit=code==Q1548_LIT;
 }
 if(at!=n||end!=size||used!=!!base)goto bad;
 total=0;
 for(uint32_t i=0;i<nr;i++){a[i].p=z+total;total+=a[i].n;}
 if(!q1542set(a,nr,dev,&total)||total!=size)goto bad;
 *flat=z;*bytes=size;*count=nr;return 1;
bad:
 free(z);return 0;
}
#endif
