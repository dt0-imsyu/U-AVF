// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf;

import com.example.winavf.ui.UiLanguage;

import android.content.SharedPreferences;
import com.example.winavf.workspace.DisplaySettings;
import java.io.File;
import java.nio.file.Files;

/** Owns persistent Ubuntu disk preparation. Call only after acquiring the VM start guard. */
final class UbuntuWorkspaceMedia {
    private static final long ISO_BYTES = 3_967_463_424L;
    private static final long INSTALL_ROOT_BYTES = 34_359_738_368L;
    private static final long PREFIX_BYTES = 128L << 20;
    private static final long STORAGE_RESERVE = 2L << 30;
    private static final String ISO_SHA = "2BE09CA883921BFF6D8E6B0BFBAFD13E32436553B7086F33BCE3A4C5BAD8BD14";
    static final String INSTALLED_READY = "ubuntu_installed_runtime_ready";
    static final String HANDOFF_PENDING = "ubuntu_install_handoff_pending";
    static final String HANDOFF_ATTEMPTED = "ubuntu_install_handoff_attempted";
    static final String PLASMA_PENDING = "ubuntu_plasma_install_pending";
    private static final String GROWTH_VERIFIED = "ubuntu_growth_helper_verified";
    private static final String PLATFORM_SHA = "ubuntu_install_platform_prefix_sha256";
    private static final String COMPATIBILITY_GDM_PREFIX_SHA = "C3D22F836FCF8C6913A900B2F358A71E8B2C57A67B5081148298EBF6151CDF1D";
    private static final String COMPATIBILITY_PREVIOUS_PREFIX_SHA = "53069EA184C4E72BB42FAA02A64E2EC3BF67C7212D34082C54BCC76DECBC002A";
    private static final String COMPATIBILITY_INSTALLER_PREFIX_SHA = "5D7D92ABCFB40A6133C696169A1EBDA762733D4F25744D8A1459D993850F821D";
    private static final String COMPATIBILITY_DUAL_TABLES_PREFIX_SHA = "534B0A001A1B197470CAD3E63D2E87B2C50F6D13710E43FA5DAD302520E21AD6";
    private static final String COMPATIBILITY_PREVIOUS_INSTALLER_SHA = "C62F9E82C8E0290ED9BE62C927082ED1A6D699BCD00287A963B26AF5900FB6C7";

    private static final String UBUNTU_INSTALL_PLATFORM_PREFIX_ASSET = "uavf-install-platform-prefix-gdm-share.img";
    private static final String UBUNTU_INSTALL_PLATFORM_PREFIX_SHA256 = "E2555776EDE54AD8C9DC38B8E1225C6673931F07522167464691D4064484AA2D";
    private static final String UBUNTU_INSTALL_MAVK_PREFIX = "uavf-install-platform-mavk-r2.img";
    private static final String UBUNTU_INSTALL_MAVK_PREFIX_SHA256 = "CDEE1C851A45415071F9F0BC62797DAC71E6622663A3B5B9D20A03B7A3893F9C";
    private static final String UBUNTU_INSTALL_MAVK_ESP_SHA256 = "38368C3B41A64B48F4A49207C11DDD0DBF83ABEC4046C337A5150FAA80870B20";
    private static final String UBUNTU_INSTALL_PLASMA_PREFIX = "uavf-install-platform-plasma-r2.img";
    private static final String UBUNTU_INSTALL_PLASMA_PREFIX_SHA256 = "A98B4C127B7BE9666BB400DD65AD7EC202D7B7F9E3026F7310C5DC759D2D959D";
    private static final String UBUNTU_INSTALL_PLASMA_ESP_SHA256 = "8F89D3B492A6157A077BDBCC5A50D18B0572B34F310F5BB489729E83BE1D10A6";
    private static final String UBUNTU_INSTALL_PLATFORM_ESP_SHA256 = "AE9B2C7DE939D204E749274035BECE03B469C974ECD243272AB18B46E5925824";

    enum Installer {
        DEFAULT(0, UBUNTU_INSTALL_PLATFORM_PREFIX_ASSET, UBUNTU_INSTALL_PLATFORM_PREFIX_SHA256,
                UBUNTU_INSTALL_PLATFORM_ESP_SHA256),
        H264(1, UBUNTU_INSTALL_MAVK_PREFIX, UBUNTU_INSTALL_MAVK_PREFIX_SHA256, UBUNTU_INSTALL_MAVK_ESP_SHA256),
        MAVK(2, UBUNTU_INSTALL_MAVK_PREFIX, UBUNTU_INSTALL_MAVK_PREFIX_SHA256, UBUNTU_INSTALL_MAVK_ESP_SHA256),
        PLASMA(3, UBUNTU_INSTALL_PLASMA_PREFIX, UBUNTU_INSTALL_PLASMA_PREFIX_SHA256, UBUNTU_INSTALL_PLASMA_ESP_SHA256),
        COMPATIBILITY(4, "uavf-compat125-ubuntu-installer.img",
                COMPATIBILITY_INSTALLER_PREFIX_SHA,
                "8A14E482330EDF31A54C65AE9B01252069719C8DA75511F35145CF516A6ACD15");

        final int storedValue;
        final String asset;
        final String prefixSha;
        final String espSha;

        Installer(int storedValue, String asset, String prefixSha, String espSha) {
            this.storedValue = storedValue;
            this.asset = asset;
            this.prefixSha = prefixSha;
            this.espSha = espSha;
        }

        static Installer fromStored(int value) {
            return switch (value) {
                case 1 -> H264;
                case 2 -> MAVK;
                case 3 -> PLASMA;
                case 4 -> COMPATIBILITY;
                default -> DEFAULT;
            };
        }
    }

    enum Request { START_EXISTING, CREATE, REINSTALL, FIRST_BOOT }

    static boolean usesCompatibilityPlatform(SharedPreferences prefs) {
        String digest = prefs.getString(PLATFORM_SHA, "");
        return Installer.fromStored(prefs.getInt(DisplaySettings.FIRST_BOOT_MODE, 0)) == Installer.COMPATIBILITY
                || Installer.COMPATIBILITY.prefixSha.equals(digest)
                || COMPATIBILITY_DUAL_TABLES_PREFIX_SHA.equals(digest)
                || COMPATIBILITY_PREVIOUS_INSTALLER_SHA.equals(digest)
                || "61F1DD190321C7247756C83CF67DBEF8ED39D3987C6AE70DAF3C5DE8B27BA97F".equals(digest)
                || COMPATIBILITY_PREVIOUS_PREFIX_SHA.equals(digest)
                || COMPATIBILITY_GDM_PREFIX_SHA.equals(digest)
                || "5F02FC3F5FB5AB0BD5BBC2716720885AC250B42FF1B8E2AC7DEF89BDDCA162E0".equals(digest)
                || "9B5699677A56E8CF486226797E425E674039FF6E597E6199ACF8B2D6C9236354".equals(digest)
                || "BDE34BCB3AB4273A932E423F26898E351DE7357DD88C2D6EA2A854AEC0420733".equals(digest)
                || "44EA2974473359CBA0A877C32FCD8E9B044462971A9F8AFF6387E3D8B6110C78".equals(digest)
                || "EAE3E3B6A1B397BDFDCF06C75869F07729D5726DC7A6675FCB9F994CA38177F2".equals(digest)
                || "CCB6F400A7D956EE6DE323977329563A17F550681892308FA1D009C6647A0BCB".equals(digest);
    }
    record Prepared(File disk, File kernel, String platformUpdate, Installer firstBootInstaller) {}

    interface Assets {
        boolean has(String asset);
        File verified(String asset, File destination, long bytes, String sha) throws Exception;
        File copy(String asset, File destination) throws Exception;
    }

    private final SharedPreferences prefs;
    private final File files;
    private final File external;
    private final File disk;
    private final Assets assets;

    UbuntuWorkspaceMedia(SharedPreferences prefs, File files, File external, File disk, Assets assets) {
        this.prefs = prefs;
        this.files = files;
        this.external = external;
        this.disk = disk;
        this.assets = assets;
    }

    Prepared prepare(Request request, Installer installer, boolean installing, long rootBytes) throws Exception {
        Installer firstBoot = Installer.fromStored(prefs.getInt(DisplaySettings.FIRST_BOOT_MODE, 0));
        Installer active = installing
                ? ((request == Request.CREATE || request == Request.REINSTALL) ? installer : firstBoot)
                : Installer.DEFAULT;
        if ((request == Request.CREATE || request == Request.REINSTALL) && active == Installer.DEFAULT
                && assets.has(Installer.COMPATIBILITY.asset)) {
            active = Installer.COMPATIBILITY;
            firstBoot = active;
        }
        if (request == Request.REINSTALL && active != Installer.DEFAULT) {
            firstBoot = active;
            prefs.edit().putInt(DisplaySettings.FIRST_BOOT_MODE, active.storedValue).apply();
        }
        if (active == Installer.PLASMA && !prefs.getBoolean("linux_internet_enabled", true)) {
            throw new IllegalStateException(UiLanguage.text("Для загрузки Plasma нужен интернет в Ubuntu."));
        }
        File staging = new File(files, "linux-persistent-payload");
        String platformUpdate = request == Request.CREATE ? create(staging, active, rootBytes)
                : prepareExisting(staging, active, request);
        ensureStaging(staging);
        File kernel = assets.copy("u-boot-wrapper-v24.Image", new File(staging, "u-boot-wrapper-v24.Image"));
        return new Prepared(disk, kernel, platformUpdate, firstBoot);
    }

    private String create(File staging, Installer installer, long rootBytes) throws Exception {
        if (disk.exists()) throw new IllegalStateException("An installation disk already exists; use Start installed Ubuntu.");
        File iso = external == null ? null : new File(external, "ubuntu-24.04.5-desktop-arm64.iso");
        if (iso == null || !iso.isFile() || iso.length() != ISO_BYTES) {
            throw new IllegalStateException("Choose the verified Ubuntu 24.04.5 ARM64 ISO first.");
        }
        File pendingDisk = new File(disk.getParentFile(), disk.getName() + ".creating");
        // An interrupted build must not look like an installed workspace.
        Files.deleteIfExists(pendingDisk.toPath());
        long available = files.getUsableSpace();
        long required = requiredSparseCreateBytes(ISO_BYTES);
        if (available < required) {
            throw new IllegalStateException("Not enough Android storage for the initial sparse Ubuntu disk and 2 GiB reserve"
                    + " (available " + IoUtil.formatBytes(available)
                    + ", required " + IoUtil.formatBytes(required) + ").");
        }
        File prefix = stagePrefix(staging, installer);
        try {
            PersistentUbuntuDisk.create(prefix, iso, pendingDisk, installer.prefixSha, ISO_SHA, rootBytes);
            Files.move(pendingDisk.toPath(), disk.toPath());
        } finally {
            Files.deleteIfExists(pendingDisk.toPath());
        }
        prefs.edit().putBoolean(GROWTH_VERIFIED, false).putBoolean(INSTALLED_READY, false)
                .putString(PLATFORM_SHA, installer.prefixSha)
                .putInt(DisplaySettings.FIRST_BOOT_MODE, installer.storedValue)
                .remove(DisplaySettings.USER_DISPLAY_OVERRIDE).remove(PLASMA_PENDING).apply();
        return "NOT_REQUIRED";
    }

    private String prepareExisting(File staging, Installer installer, Request request) throws Exception {
        File growthJournal = new File(disk.getParentFile(), "root-growth.intent");
        if (growthJournal.isFile()) PersistentUbuntuDisk.completeGrow(disk, ISO_BYTES, growthJournal);
        if (!PersistentUbuntuDisk.audit(disk, ISO_BYTES, INSTALL_ROOT_BYTES)) {
            throw new SecurityException("Persistent Ubuntu disk layout failed its GPT check; it was left untouched.");
        }
        // Called only through the stopped-owner workspace preparation guard.
        // Recover an interrupted previous update before interpreting ESP markers.
        new com.example.winavf.storage.VerifiedRegionUpdate().recover(
                disk, new File(staging, "esp-backups"));
        if (request == Request.REINSTALL) {
            prefs.edit().putBoolean(GROWTH_VERIFIED, false)
                    .putInt(DisplaySettings.FIRST_BOOT_MODE, installer.storedValue)
                    .putBoolean(INSTALLED_READY, false)
                    .putBoolean(HANDOFF_PENDING, false).putBoolean(HANDOFF_ATTEMPTED, false).apply();
        } else {
            if (installer.prefixSha.equalsIgnoreCase(prefs.getString(PLATFORM_SHA, ""))) return "NOT_REQUIRED";
            if (request == Request.FIRST_BOOT || prefs.getBoolean(INSTALLED_READY, false)
                    || PersistentUbuntuDisk.hasInstalledBootCandidate(disk)) return "SKIPPED_INSTALLED_SYSTEM";
        }
        if(request != Request.REINSTALL) {
            throw new IllegalStateException("The workspace needs an explicit platform repair. "
                    + "No ESP update was performed during ordinary startup.");
        }
        File prefix = stagePrefix(staging, installer);
        String result = PersistentUbuntuDisk.updatePlatformEsp(disk, prefix, ISO_BYTES, installer.prefixSha,
                installer.espSha, new File(staging, "esp-backups"));
        prefs.edit().putString(PLATFORM_SHA, installer.prefixSha).apply();
        return result;
    }

    /**
     * PersistentUbuntuDisk.create() writes a sparse file: only the 128 MiB ESP prefix,
     * the untouched Ubuntu ISO, and GPT headers consume real storage upfront, plus a 2 GiB reserve.
     */
    static long requiredSparseCreateBytes(long isoBytes) {
        return PREFIX_BYTES + Math.max(0L, isoBytes) + STORAGE_RESERVE;
    }

    private File stagePrefix(File staging, Installer installer) throws Exception {
        ensureStaging(staging);
        return assets.verified(installer.asset, new File(staging, installer.asset), PREFIX_BYTES, installer.prefixSha);
    }

    private static void ensureStaging(File staging) {
        if (!staging.isDirectory() && !staging.mkdirs()) throw new IllegalStateException("Cannot create Ubuntu install staging directory.");
    }
}
