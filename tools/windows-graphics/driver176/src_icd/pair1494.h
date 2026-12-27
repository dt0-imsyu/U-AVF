#pragma once
#include "za.h"
#include "q1545.h"
#include "window2.h"
#define Q1578_CAP UINT64_C(0x3837353146564155)
#define Q1571_CAP UINT64_C(0x3137353146564155)
#define CAP1494 UINT64_C(0x3131465a46564155)
static inline int q1494accept(uint32_t accepted,uint64_t local,uint64_t remote,uint64_t cap,
                              size_t len,int nfds,uint32_t reply_flags){
 return accepted==1 && local==remote && len==20 && !nfds && !reply_flags && (cap==Q1578_CAP||cap==Q1571_CAP||cap==Q1548_CAP||cap==Q1545_CAP||cap==Q1542_CAP||cap==CAP1494||cap==Q1478_CAP);
}
static inline uint64_t q1494select(uint64_t extension,int valid){
 if(!valid)return 0;

 if((extension==Q1578_CAP||extension==Q1571_CAP||extension==Q1548_CAP||extension==Q1545_CAP||extension==Q1542_CAP||extension==CAP1494||extension==ZA_CAP||extension==Q1478_CAP||extension==Q78_CAP))return extension;
 return 0;
}
