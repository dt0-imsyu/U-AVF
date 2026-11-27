/** @file
  Minimal firmware-only GICv3 / virtual-timer post-EBS probe for AVF.

  SPDX-License-Identifier: BSD-2-Clause-Patent
**/

#include <Uefi.h>

#include <Library/ArmGicLib.h>
#include <Library/ArmLib.h>
#include <Library/BaseLib.h>
#include <Library/IoLib.h>
#include <Library/MemoryAllocationLib.h>
#include <Library/PcdLib.h>
#include <Library/SerialPortLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Library/UefiRuntimeServicesTableLib.h>
#include <Protocol/HardwareInterrupt.h>

STATIC EFI_HARDWARE_INTERRUPT_PROTOCOL  *mInterrupt;
STATIC HARDWARE_INTERRUPT_SOURCE         mTimerSource;
STATIC UINTN                             mDistributor;
STATIC volatile BOOLEAN                  mArmed;
STATIC volatile BOOLEAN                  mFired;

// Exported for the minimal assembly vector.  The handler uses only x16/x17,
// advances ELR_EL1 past the BRK instruction, stores this byte, and ERETs.
// No Boot Services, protocol, allocation, or formatted logging occurs there.
// Keep this symbol present even in a build where the vector diagnostic macro
// is not propagated to C: ProbeAsm.S is linked unconditionally by the INF.
volatile UINT8                            gProbeVectorFired;

STATIC VOID
RawText (
  IN CONST CHAR8  *Text
  );

STATIC VOID
Raw (
  IN CHAR8  Byte
  );

#if defined (AVF_POST_EBS_PRE_EBS_CVAL_DIAGNOSTIC)
// P5 checks whether EL1 physical CVAL state is usable before EBS.  It restores
// both timer registers before normal firmware processing continues, so this
// is a readback-only handoff discriminator rather than a new timer policy.
STATIC VOID
ProbePreEbsPhysicalCval (
  VOID
  )
{
  UINT64  OldCval;
  UINT64  ExpectedCval;
  UINTN   OldCtl;

  OldCtl = ArmReadCntpCtl ();
  OldCval = ArmReadCntpCval ();
  ArmWriteCntpCtl (OldCtl | ARM_ARCH_TIMER_IMASK);
  ExpectedCval = ArmReadCntPct () + 10000000U;
  ArmWriteCntpCval (ExpectedCval);
  ArmDataSynchronizationBarrier ();
  ArmInstructionSynchronizationBarrier ();

  if (ArmReadCntpCval () == ExpectedCval) {
    // BC: physical CVAL write/readback works before ExitBootServices.
    RawText ("BC\n");
  } else {
    // BX: it already fails before ExitBootServices.
    RawText ("BX\n");
  }

  ArmWriteCntpCval (OldCval);
  ArmWriteCntpCtl (OldCtl);
  ArmDataSynchronizationBarrier ();
  ArmInstructionSynchronizationBarrier ();
}
#endif

#if defined (AVF_POST_EBS_EXCEPTION_LEVEL_DIAGNOSTIC)
// P6 is read-only context evidence.  It emits the actual exception level and,
// at EL2, whether VHE host-extension mode is active.  It does not alter HCR,
// timer state, memory mappings, or the EBS handoff.
STATIC VOID
ProbeExceptionLevel (
  IN BOOLEAN  PostEbs
  )
{
  UINTN  CurrentEl;

  CurrentEl = ArmReadCurrentEL ();
  RawText (PostEbs ? "M" : "L");
  if (CurrentEl == AARCH64_EL2) {
    Raw ('2');
  } else if (CurrentEl == AARCH64_EL1) {
    Raw ('1');
  } else {
    Raw ('?');
  }

  Raw ('\n');
  if (CurrentEl == AARCH64_EL2) {
    RawText (PostEbs ? "W" : "V");
    Raw ((ArmReadHcr () & ARM_HCR_E2H) != 0 ? '1' : '0');
    Raw ('\n');
  }
}
#endif

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER)
STATIC HARDWARE_INTERRUPT_SOURCE         mWatchdogSource;
STATIC volatile BOOLEAN                  mWatchdogFired;
#endif

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER) && defined (AVF_POST_EBS_COUNTER_DIAGNOSTIC)
// P3 samples the architectural physical counter around the already-proven
// virtual watchdog interval.  It distinguishes a stopped physical counter
// from a physical comparator/state failure without changing the timer setup.
STATIC UINT64                           mPhysicalCountBefore;
#endif

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER) && defined (AVF_POST_EBS_CVAL_DIAGNOSTIC)
// P4 records the exact absolute physical deadline.  Unlike TVAL, CVAL gives
// an unambiguous readback target and lets the watchdog prove that the stored
// deadline is already in the past before ISTATUS is inspected.
STATIC UINT64                           mPhysicalCompareValue;
#endif

// The default P1 build validates the virtual timer.  The isolated P2 build
// defines AVF_POST_EBS_USE_PHYS_TIMER and exercises the non-secure physical
// timer/PPI instead, without changing the probe's EBS/GIC/WFI mechanics.
#if defined (AVF_POST_EBS_USE_PHYS_TIMER)
#define AvfTimerPpi             PcdGet32 (PcdArmArchTimerIntrNum)
#define AvfWriteTimerCtl        ArmWriteCntpCtl
#define AvfWriteTimerTval       ArmWriteCntpTval
#define AVF_MARKER_0            "P0\n"
#define AVF_MARKER_1            "P1\n"
#define AVF_MARKER_2            "P2\n"
#define AVF_MARKER_3            "P3\n"
#define AVF_MARKER_RESET        "PR\n"
#else
#define AvfTimerPpi             PcdGet32 (PcdArmArchTimerVirtIntrNum)
#define AvfWriteTimerCtl        ArmWriteCntvCtl
#define AvfWriteTimerTval       ArmWriteCntvTval
#define AVF_MARKER_0            "T0\n"
#define AVF_MARKER_1            "T1\n"
#define AVF_MARKER_2            "T2\n"
#define AVF_MARKER_3            "T3\n"
#define AVF_MARKER_RESET        "TR\n"
#endif

VOID
EFIAPI
ProbeEnableGicGroup1 (
  VOID
  );

VOID
EFIAPI
ProbeWfi (
  VOID
  );

#if defined (AVF_POST_EBS_VECTOR_DIAGNOSTIC)
VOID
EFIAPI
ProbeInstallAndTriggerVector (
  VOID
  );
#endif

STATIC VOID
Raw (
  IN CHAR8  Byte
  )
{
  SerialPortWrite ((UINT8 *)&Byte, 1);
}

STATIC VOID
RawText (
  IN CONST CHAR8  *Text
  )
{
  while (*Text != '\0') {
    Raw (*Text++);
  }
}

// QEMU's successful Windows control is a fixed Cortex-A76 profile.  The
// product VM exposes a host-derived profile.  Capture the architectural ID
// registers before this synthetic probe performs ExitBootServices so the two
// profiles can be compared without changing Windows media or ACPI.
STATIC
VOID
RawHex64 (
  IN UINT64  Value
  )
{
  STATIC CONST CHAR8  Hex[] = "0123456789ABCDEF";
  CHAR8               Buffer[16];
  UINTN               Index;

  for (Index = 0; Index < ARRAY_SIZE (Buffer); ++Index) {
    Buffer[ARRAY_SIZE (Buffer) - 1 - Index] = Hex[Value & 0xFU];
    Value >>= 4;
  }

  SerialPortWrite ((UINT8 *)Buffer, sizeof (Buffer));
}

STATIC
VOID
RawRegister (
  IN CONST CHAR8  *Name,
  IN UINT64       Value
  )
{
  RawText (Name);
  RawText ("=");
  RawHex64 (Value);
  RawText ("\n");
}

STATIC
VOID
DumpProductCpuProfile (
  VOID
  )
{
  UINT64  Value;

  // Raw MRS encodings keep this probe self-contained and execute at EL1.
  RawText ("CP0\n");
  __asm__ __volatile__ ("mrs %0, CurrentEL" : "=r" (Value));
  RawRegister ("EL", Value);
  __asm__ __volatile__ ("mrs %0, midr_el1" : "=r" (Value));
  RawRegister ("MIDR", Value);
  __asm__ __volatile__ ("mrs %0, id_aa64pfr0_el1" : "=r" (Value));
  RawRegister ("PFR0", Value);
  __asm__ __volatile__ ("mrs %0, id_aa64mmfr0_el1" : "=r" (Value));
  RawRegister ("MMFR0", Value);
  __asm__ __volatile__ ("mrs %0, id_aa64mmfr1_el1" : "=r" (Value));
  RawRegister ("MMFR1", Value);
  __asm__ __volatile__ ("mrs %0, id_aa64isar0_el1" : "=r" (Value));
  RawRegister ("ISAR0", Value);
  __asm__ __volatile__ ("mrs %0, id_aa64isar1_el1" : "=r" (Value));
  RawRegister ("ISAR1", Value);
  __asm__ __volatile__ ("mrs %0, cntfrq_el0" : "=r" (Value));
  RawRegister ("CNTFRQ", Value);
  RawText ("CP_DONE\n");
}

STATIC VOID
EFIAPI
ProbeTimerInterrupt (
  IN HARDWARE_INTERRUPT_SOURCE  Source,
  IN EFI_SYSTEM_CONTEXT         SystemContext
  )
{
  // This is IRQ-context code after EBS: no Boot Services, allocation or
  // formatted logging.  The driver-installed common vector calls us.
  if (mArmed && (Source == mTimerSource)) {
    mFired = TRUE;
#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER)
    // A timer PPI is level-sensitive. Mask it before EOI so it cannot
    // immediately retrigger while the diagnostic is deciding its outcome.
    ArmWriteCntpCtl (ARM_ARCH_TIMER_IMASK);
#endif
    ArmDataSynchronizationBarrier ();
    mInterrupt->EndOfInterrupt (mInterrupt, Source);
    RawText (AVF_MARKER_2);
    return;
  }

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER)
  // P2.1 uses the independently proven CNTV/PPI27 path only as a watchdog.
  // It prevents an unrelated early WFI wake from being mistaken for PPI30
  // failure and bounds the physical-timer test without Boot Services.
  if (mArmed && (Source == mWatchdogSource)) {
    mWatchdogFired = TRUE;
    ArmWriteCntvCtl (ARM_ARCH_TIMER_IMASK);
    ArmDataSynchronizationBarrier ();
    mInterrupt->EndOfInterrupt (mInterrupt, Source);
    RawText ("PW\n");
    return;
  }
#endif

  mInterrupt->EndOfInterrupt (mInterrupt, Source);
}

STATIC EFI_STATUS
GetFinalMemoryMap (
  OUT UINTN                    *MapKey,
  OUT EFI_MEMORY_DESCRIPTOR    **Map
  )
{
  EFI_STATUS  Status;
  UINTN       MapSize;
  UINTN       DescriptorSize;
  UINT32      DescriptorVersion;

  *Map = NULL;
  MapSize = 0;
  Status = gBS->GetMemoryMap (&MapSize, NULL, MapKey, &DescriptorSize, &DescriptorVersion);
  if (Status != EFI_BUFFER_TOO_SMALL) {
    return Status;
  }

  MapSize += 2 * DescriptorSize;
  *Map = AllocatePool (MapSize);
  if (*Map == NULL) {
    return EFI_OUT_OF_RESOURCES;
  }

  return gBS->GetMemoryMap (&MapSize, *Map, MapKey, &DescriptorSize, &DescriptorVersion);
}

STATIC EFI_STATUS
InstallProbeTimerHandler (
  VOID
  )
{
  EFI_STATUS  Status;

  // PcdDxe is a Boot Services component.  Cache every PCD used by the
  // post-EBS path while that protocol is still valid.
  mDistributor = (UINTN)PcdGet64 (PcdGicDistributorBase);
  if (mDistributor == 0) {
    return EFI_NOT_READY;
  }

  Status = gBS->LocateProtocol (&gHardwareInterruptProtocolGuid, NULL, (VOID **)&mInterrupt);
  if (EFI_ERROR (Status) || (mInterrupt == NULL)) {
    return EFI_NOT_FOUND;
  }

  mTimerSource = AvfTimerPpi;
  if (mTimerSource >= 32) {
    return EFI_UNSUPPORTED;
  }

  // TimerDxe owns the PPI before EBS.  We remove only that handler and replace
  // it while Boot Services are still valid; P1 never returns to that firmware.
  Status = mInterrupt->RegisterInterruptSource (mInterrupt, mTimerSource, NULL);
  if ((Status != EFI_SUCCESS) && (Status != EFI_INVALID_PARAMETER)) {
    return Status;
  }

  Status = mInterrupt->RegisterInterruptSource (mInterrupt, mTimerSource, ProbeTimerInterrupt);
  if (EFI_ERROR (Status)) {
    return Status;
  }

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER)
  mWatchdogSource = PcdGet32 (PcdArmArchTimerVirtIntrNum);
  if ((mWatchdogSource >= 32) || (mWatchdogSource == mTimerSource)) {
    return EFI_UNSUPPORTED;
  }

  Status = mInterrupt->RegisterInterruptSource (mInterrupt, mWatchdogSource, NULL);
  if ((Status != EFI_SUCCESS) && (Status != EFI_INVALID_PARAMETER)) {
    return Status;
  }

  return mInterrupt->RegisterInterruptSource (mInterrupt, mWatchdogSource, ProbeTimerInterrupt);
#else
  return EFI_SUCCESS;
#endif
}

STATIC EFI_STATUS
RearmGicAndTimer (
  VOID
  )
{
  // EBS stopped the GIC.  Restore only Group-1 delivery used by the existing
  // GICv3 system-register path, then re-enable the already registered PPI.
  MmioOr32 (mDistributor + ARM_GIC_ICDDCR, ARM_GIC_ICDDCR_ARE | BIT1);
  ArmDataSynchronizationBarrier ();
  ProbeEnableGicGroup1 ();
  if (EFI_ERROR (mInterrupt->EnableInterruptSource (mInterrupt, mTimerSource))) {
    return EFI_DEVICE_ERROR;
  }

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER)
  if (EFI_ERROR (mInterrupt->EnableInterruptSource (mInterrupt, mWatchdogSource))) {
    return EFI_DEVICE_ERROR;
  }
#endif

  // First mask/disable stale state, then arm a fresh timer deadline.
  AvfWriteTimerCtl (ARM_ARCH_TIMER_IMASK);
#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER) && defined (AVF_POST_EBS_CVAL_DIAGNOSTIC)
  mPhysicalCompareValue = ArmReadCntPct () + 10000000U;
  ArmWriteCntpCval (mPhysicalCompareValue);
#else
  AvfWriteTimerTval (10000000U);
#endif
  ArmDataSynchronizationBarrier ();
  mFired = FALSE;
  mArmed = TRUE;
  AvfWriteTimerCtl (ARM_ARCH_TIMER_ENABLE);

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER) && defined (AVF_POST_EBS_COUNTER_DIAGNOSTIC)
  mPhysicalCountBefore = ArmReadCntPct ();
  if ((ArmReadCntpCtl () & (ARM_ARCH_TIMER_ENABLE | ARM_ARCH_TIMER_IMASK)) == ARM_ARCH_TIMER_ENABLE) {
    // PD: enable/unmask state survived the CNTP write/readback boundary.
    RawText ("PD\n");
  } else {
    // PF: the physical timer control state did not persist; do not infer
    // anything about timer expiry from the later watchdog result.
    RawText ("PF\n");
  }
#endif

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER) && defined (AVF_POST_EBS_CVAL_DIAGNOSTIC)
  if (ArmReadCntpCval () == mPhysicalCompareValue) {
    // CV: the exact physical deadline survived its first readback.
    RawText ("CV\n");
  } else {
    // CX: CNTP_CVAL did not retain the value written by this vCPU.
    RawText ("CX\n");
  }
#endif

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER)
  // 65M ticks is five seconds at the observed 13 MHz. It is intentionally
  // much later than P2's physical 10M-tick deadline.
  mWatchdogFired = FALSE;
  ArmWriteCntvCtl (ARM_ARCH_TIMER_IMASK);
  ArmWriteCntvTval (65000000U);
  ArmWriteCntvCtl (ARM_ARCH_TIMER_ENABLE);
#endif
  ArmInstructionSynchronizationBarrier ();
  ArmEnableIrq ();
  return EFI_SUCCESS;
}

EFI_STATUS
EFIAPI
UefiMain (
  IN EFI_HANDLE        ImageHandle,
  IN EFI_SYSTEM_TABLE  *SystemTable
  )
{
  EFI_STATUS              Status;
  EFI_MEMORY_DESCRIPTOR   *Map;
  UINTN                   MapKey;
  UINTN                   Attempt;

  RawText ("Q0\n");
  DumpProductCpuProfile ();
#if defined (AVF_POST_EBS_PRE_EBS_CVAL_DIAGNOSTIC)
  ProbePreEbsPhysicalCval ();
#endif
#if defined (AVF_POST_EBS_EXCEPTION_LEVEL_DIAGNOSTIC)
  ProbeExceptionLevel (FALSE);
#endif
  Status = InstallProbeTimerHandler ();
  if (EFI_ERROR (Status)) {
    RawText ("QH\n");
    return Status;
  }

  for (Attempt = 0; Attempt < 3; ++Attempt) {
    Map = NULL;
    Status = GetFinalMemoryMap (&MapKey, &Map);
    if (EFI_ERROR (Status)) {
      RawText ("QM\n");
      return Status;
    }

    Status = gBS->ExitBootServices (ImageHandle, MapKey);
    if (!EFI_ERROR (Status)) {
      break;
    }

    FreePool (Map);
    if (Status != EFI_INVALID_PARAMETER) {
      RawText ("QE\n");
      return Status;
    }
  }

  if (EFI_ERROR (Status)) {
    RawText ("QE\n");
    return Status;
  }

  // No Boot Services calls below this line.
#if defined (AVF_POST_EBS_EXCEPTION_LEVEL_DIAGNOSTIC)
  ProbeExceptionLevel (TRUE);
#endif
#if defined (AVF_POST_EBS_VECTOR_DIAGNOSTIC)
  // P7 installs a private EL1 vector table only for the single BRK below,
  // restores the original VBAR before returning, and reports from ordinary
  // post-exception code.  This is an OS-like EL1 vector/ERET boundary without
  // changing GIC, timer, MMU, memory map, or guest media.
  gProbeVectorFired = 0;
  RawText ("X0\n");
  ProbeInstallAndTriggerVector ();
  if (gProbeVectorFired != 0) {
    RawText ("XV\n");
  } else {
    RawText ("XF\n");
  }
#endif
  Status = RearmGicAndTimer ();
  if (EFI_ERROR (Status)) {
    RawText ("TE\n");
    CpuDeadLoop ();
  }

  RawText (AVF_MARKER_0);
  RawText (AVF_MARKER_1);
  ProbeWfi ();

#if defined (AVF_POST_EBS_USE_PHYS_TIMER) && defined (AVF_POST_EBS_ROBUST_PHYS_TIMER)
  // WFI can return for any interrupt. Keep waiting until either the physical
  // timer fires or the virtual watchdog proves the physical deadline had time
  // to expire.
  while (!mFired && !mWatchdogFired) {
    ProbeWfi ();
  }

  ArmDisableIrq ();
  if (!mFired) {
#if defined (AVF_POST_EBS_COUNTER_DIAGNOSTIC)
    if (ArmReadCntPct () != mPhysicalCountBefore) {
      // PC: the physical architectural counter advanced during the watchdog.
      RawText ("PC\n");
    } else {
      // PX: the physical counter was static across the whole watchdog window.
      RawText ("PX\n");
    }
#endif
#if defined (AVF_POST_EBS_CVAL_DIAGNOSTIC)
    if (ArmReadCntpCval () == mPhysicalCompareValue) {
      // CR: absolute deadline remains readable after the watchdog interval.
      RawText ("CR\n");
    } else {
      // RX: deadline register changed unexpectedly after it was armed.
      RawText ("RX\n");
    }

    if (ArmReadCntPct () >= mPhysicalCompareValue) {
      // CE: the physical counter demonstrably passed the retained deadline.
      RawText ("CE\n");
    } else {
      // CL: counter has not yet reached the deadline; do not classify ISTATUS.
      RawText ("CL\n");
    }
#endif
    // ISTATUS distinguishes an expired CNTP timer whose PPI was not handled
    // from a timer that never reached its pending state.
    if ((ArmReadCntpCtl () & BIT2) != 0) {
      RawText ("PS\n");
    } else {
      RawText ("PN\n");
    }
    CpuDeadLoop ();
  }
#else
  ArmDisableIrq ();
  if (!mFired) {
    RawText ("TX\n");
    CpuDeadLoop ();
  }
#endif

  RawText (AVF_MARKER_3);
  RawText (AVF_MARKER_RESET);
  gRT->ResetSystem (EfiResetCold, EFI_SUCCESS, 0, NULL);
  RawText ("TX\n");
  CpuDeadLoop ();
  return EFI_DEVICE_ERROR;
}
