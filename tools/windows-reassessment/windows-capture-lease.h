#pragma once
#define UAVF_AHB1 0x31424841u
#define UAVF_LEASE_MS 1250u

/* The page is aligned and read-only in the ARM64 encoder. Read one native
 * word. InterlockedCompareExchange64 would require a writable view. */
static inline int capture_lease_active(const volatile LONG64 *deadline, ULONGLONG now) {
    if(!deadline)return 0;
    ULONGLONG until=(ULONGLONG)*deadline;
    return until>now && until-now<=UAVF_LEASE_MS;
}
