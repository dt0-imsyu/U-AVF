// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.util.List;

/** In report order. Saved results, export and the compatibility screen use these indices. */
public final class CompatibilityChecks {
    public static final int AVF_PERMISSIONS = 2;
    public static final int AVF_INTERFACES = 26;
    public static final List<String> LABELS = List.of(
            "Android / ARM64", "Платформа Android AVF", "Разрешения Custom VM",
            "Целостность платформы", "Создание VM", "Загрузка тестового ядра", "Память гостя",
            "Запись на тестовый диск", "Обмен через vsock",
            "U-Boot", "UEFI", "FDT", "PCI Host Bridge", "Virtio block", "GPT / ESP",
            "EFI loader", "CPU", "Linux userspace", "Shutdown", "Restart",
            "Lifecycle recovery", "Virtual display", "Software desktop", "VirGL", "Mavk", "Windows",
            "Интерфейсы AVF", "Передача звука", "Передача ввода", "llvmpipe", "H.264", "softpipe", "VM configuration", "Start VM");
    /** The first four legacy checks describe host prerequisites, not guest observations. */
    public static final DiagnosticRun.Stage[] STAGES = {
        null, DiagnosticRun.Stage.ANDROID_AVF, null, null,
        DiagnosticRun.Stage.VM_CREATE, DiagnosticRun.Stage.LINUX_KERNEL,
        DiagnosticRun.Stage.MEMORY, DiagnosticRun.Stage.STORAGE, DiagnosticRun.Stage.VSOCK,
        DiagnosticRun.Stage.UBOOT, DiagnosticRun.Stage.UEFI, DiagnosticRun.Stage.FDT,
        DiagnosticRun.Stage.PCI, DiagnosticRun.Stage.VIRTIO_BLOCK, DiagnosticRun.Stage.GPT_ESP,
        DiagnosticRun.Stage.EFI_LOADER, DiagnosticRun.Stage.CPU, DiagnosticRun.Stage.LINUX_USERSPACE,
        DiagnosticRun.Stage.SHUTDOWN, DiagnosticRun.Stage.RESTART, DiagnosticRun.Stage.LIFECYCLE_RECOVERY,
        DiagnosticRun.Stage.VIRTUAL_DISPLAY, DiagnosticRun.Stage.SOFTWARE_DESKTOP,
        DiagnosticRun.Stage.VIRGL, DiagnosticRun.Stage.MAVK, DiagnosticRun.Stage.WINDOWS_BOOT, null,
        DiagnosticRun.Stage.AUDIO_TRANSPORT, DiagnosticRun.Stage.INPUT_TRANSPORT, DiagnosticRun.Stage.LLVMPIPE,
        DiagnosticRun.Stage.H264_TRANSPORT, DiagnosticRun.Stage.SOFTPIPE,
        DiagnosticRun.Stage.VM_CONFIG, DiagnosticRun.Stage.VM_START
    };

    public enum Section {
        PERMISSIONS("Разрешения", 2, 1),
        AVF("Виртуализация", 0, AVF_INTERFACES, 32, 4, 33),
        UEFI("UEFI", 3, 9, 10, 11, 12, 14, 15),
        GUEST("Гостевая система", 5, 16, 6, 13, 7, 8, 17),
        GRAPHICS("Графика", 29, 31, 30),
        AUDIO_INPUT("Звук и ввод", 27, 28),
        LIFECYCLE("Управление VM", 18, 19);

        public final String title;
        public final int[] checks;
        Section(String title, int... checks) {
            this.title = title;
            this.checks = checks;
        }
    }

    private CompatibilityChecks() {}
}
