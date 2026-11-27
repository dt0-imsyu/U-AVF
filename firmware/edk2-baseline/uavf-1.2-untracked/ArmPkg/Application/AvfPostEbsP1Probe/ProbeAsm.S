// Minimal AArch64 primitives for the P1 post-EBS probe.
// They deliberately avoid DXE protocol and Boot Services paths.

#define ICC_IGRPEN1_EL1  S3_0_C12_C12_7

        .text
        .align  2

        .global ProbeEnableGicGroup1
        .type   ProbeEnableGicGroup1, %function
ProbeEnableGicGroup1:
        mov     x0, #1
        msr     ICC_IGRPEN1_EL1, x0
        isb
        ret

        .global ProbeWfi
        .type   ProbeWfi, %function
ProbeWfi:
        wfi
        ret

// P7 is intentionally a synchronous exception only.  Every EL1 vector slot
// uses the same tiny handler so the test cannot depend on the caller's SP
// selection.  x16/x17 are intra-procedure scratch registers; the C BRK site
// declares them clobbered.  ELR_EL1 is advanced by four before ERET so the
// probe resumes after BRK rather than re-entering the vector.
        .align  11
ProbeVectorTable:
        .rept   16
        b       ProbeVectorCommon
        .space  124
        .endr

ProbeVectorCommon:
        mrs     x16, elr_el1
        add     x16, x16, #4
        msr     elr_el1, x16
        adrp    x16, gProbeVectorFired
        add     x16, x16, :lo12:gProbeVectorFired
        mov     w17, #1
        strb    w17, [x16]
        eret

        .global ProbeInstallAndTriggerVector
        .type   ProbeInstallAndTriggerVector, %function
ProbeInstallAndTriggerVector:
        mrs     x0, vbar_el1
        adrp    x1, ProbeVectorTable
        add     x1, x1, :lo12:ProbeVectorTable
        msr     vbar_el1, x1
        isb
        brk     #0x714
        isb
        msr     vbar_el1, x0
        isb
        ret
