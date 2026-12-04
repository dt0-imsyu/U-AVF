package com.example.winavf;

import com.example.winavf.diagnostics.DiagnosticRun;
import com.example.winavf.diagnostics.DeviceCompatibilityProfile;
import static com.example.winavf.diagnostics.DiagnosticRun.Stage.*;
import static com.example.winavf.diagnostics.DiagnosticRun.Status.*;

public final class DiagnosticEvidenceTest {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        DiagnosticRun run = new DiagnosticRun();
        check(run.result(WINDOWS_BOOT).status() == NOT_TESTED);
        check(run.verdict().equals("Diagnostic incomplete"));
        run.record(ANDROID_AVF, PASS, "API_PRESENT", "not proof of permission");
        run.record(VM_CREATE, PASS, "CREATED", "");
        check(!run.passed(UEFI));
        for (var stage : new DiagnosticRun.Stage[]{LINUX_KERNEL, LINUX_USERSPACE, CPU, MEMORY, STORAGE, VSOCK, SHUTDOWN})
            run.record(stage, PASS, "OBSERVED", "actual observation fixture");
        check(run.verdict().equals("Headless Linux only"));
        var p = DeviceCompatibilityProfile.observed("vendor", "model", "device", 36, "build",
                "1.2.5", DeviceCompatibilityProfile.hash("runtime"), "soc", "unmeasured", 8L<<30, 8, run, 1L<<30);
        check(!p.recommendsDesktop());
        check(p.current("build", "1.2.5", DeviceCompatibilityProfile.hash("runtime")));
        check(!p.current("ota", "1.2.5", DeviceCompatibilityProfile.hash("runtime")));
        check(!p.current("build", "1.2.6", DeviceCompatibilityProfile.hash("runtime")));
        run.record(VIRGL, FAIL, "NO_FRAMES", "GPU API is not a frame");
        check(run.verdict().equals("VM boots but desktop unavailable"));
        run.record(SOFTWARE_DESKTOP, PASS, "FRAME_INPUT_RESIZE_OBSERVED", "fixture only");
        check(run.verdict().equals("Compatible with software graphics"));
        check(run.result(MAVK).status() == NOT_TESTED);
        check(run.result(WINDOWS_BOOT).status() == NOT_TESTED);
        run.record(STORAGE, FAIL, "READBACK_FAILED", "No recommendation after storage failure");
        var unsafe=DeviceCompatibilityProfile.observed("vendor","model","device",36,"build","1.2.5",
                DeviceCompatibilityProfile.hash("runtime"),"soc","gpu",8L<<30,8,run,1L<<30);
        check(unsafe.recommendedBackend().isEmpty());

        // A stage that never ran because an earlier stage failed must say which
        // stage blocked it instead of looking like an unexplained stop.
        DiagnosticRun chain = new DiagnosticRun();
        chain.record(ANDROID_AVF, PASS, "API_PRESENT", "");
        chain.record(VM_CREATE, PASS, "VM_CREATED", "");
        chain.record(UBOOT, PASS, "UBOOT_MARKER", "");
        chain.record(UEFI, FAIL, "UEFI_NOT_OBSERVED", "no DXE handoff");
        chain.record(LINUX_USERSPACE, FAIL, "GUEST_NOT_READY", "readiness not reached");
        chain.attributeBlockedStages();
        check(chain.result(FDT).code().equals("BLOCKED_BY_EARLIER_STAGE"));
        check(chain.result(FDT).detail().contains("blocked_by=UEFI"));
        check(chain.result(PCI).detail().contains("blocked_by=UEFI"));
        check(chain.result(VSOCK).detail().contains("blocked_by=UEFI"));
        // The first failure keeps its own code; only unobserved stages are marked.
        check(chain.result(UEFI).code().equals("UEFI_NOT_OBSERVED"));
        check(chain.result(LINUX_USERSPACE).code().equals("GUEST_NOT_READY"));
        // Stages that already passed are never rewritten as blocked.
        check(chain.result(VM_CREATE).status() == PASS);
        check(chain.result(UBOOT).status() == PASS);
        System.out.println("DIAGNOSTIC_EVIDENCE_TEST=PASS");
    }
}
