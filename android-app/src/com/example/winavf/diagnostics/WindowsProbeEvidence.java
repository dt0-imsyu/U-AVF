// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.diagnostics;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure JDK 17 parser for the real Windows-profile AVF boot proof
 * (WindowsAvfOwner Binder VM + CPU_TOPOLOGY_MATCH_HOST SMP + EDK2 ACPI tables + 4 GiB RAM + disk + vsock).
 */
public record WindowsProbeEvidence(
        boolean binderOk,
        boolean uefiOk,
        boolean rsdpValid,
        boolean xsdtValid,
        boolean fadtValid,
        boolean madtValid,
        boolean gtdtValid,
        boolean ppttPresent,
        boolean mcfgPresent,
        int giccCount,
        int onlineCpus,
        int hostCpus,
        long guestRamBytes,
        boolean diskOk,
        boolean vsockOk,
        List<String> acpiTables,
        List<String> missingOptionalAcpi,
        String failureCode,
        String failureDetail) {

    private static final Pattern RSDP_LINE = Pattern.compile("ACPI_AUDIT RSDP=[0-9A-Fa-f]+ rev=(\\d+) sum=(\\d+) extsum=(\\d+) XSDT=[0-9A-Fa-f]+ len=\\d+ sum=(\\d+)");
    private static final Pattern FADT_LINE = Pattern.compile("ACPI_AUDIT FADT=[0-9A-Fa-f]+ flags=[0-9A-Fa-f]+ armboot=[0-9A-Fa-f]+ sum=(\\d+)");
    private static final Pattern MADT_GTDT_LINE = Pattern.compile("ACPI_AUDIT MADT=[0-9A-Fa-f]+ len=\\d+ sum=(\\d+) GTDT=[0-9A-Fa-f]+ len=\\d+ sum=(\\d+)");
    private static final Pattern XSDT_ENTRY = Pattern.compile("ACPI_AUDIT XSDT\\[\\d+]=[0-9A-Fa-f]+ sig=([0-9A-Fa-f]{8}) sum=(\\d+)");
    private static final Pattern GICC_LINE = Pattern.compile("ACPI_AUDIT GICC\\[(\\d+)]");
    private static final Pattern CPU_ONLINE = Pattern.compile("(?m)^UAVF_COMPAT_CPU online=(\\d{1,6})\\r?$");
    private static final Pattern MEMORY_LINE = Pattern.compile("(?m)^UAVF_COMPAT_MEMORY flags=(\\d{1,3}) bytes=(\\d{1,12})\\r?$");
    private static final Pattern DISK_LINE = Pattern.compile("(?m)^UAVF_COMPAT_DISK proof=PASS\\b");

    public boolean coreAcpiValid() {
        return rsdpValid && xsdtValid && fadtValid && madtValid && gtdtValid;
    }

    public boolean smpPassed() {
        return hostCpus <= 1 ? onlineCpus >= 1 : onlineCpus >= 2;
    }

    public boolean ramPassed() {
        // 4 GiB requested minus UEFI/kernel reservations yields ~3.8 GiB usable guest RAM
        return guestRamBytes >= (2500L << 20);
    }

    public boolean passed() {
        return binderOk && uefiOk && coreAcpiValid() && smpPassed() && ramPassed() && diskOk && vsockOk;
    }

    public boolean passedSingleCpuOnly() {
        return binderOk && uefiOk && coreAcpiValid() && onlineCpus == 1 && hostCpus > 1 && ramPassed() && diskOk && vsockOk;
    }

    public String acpiCsv() {
        return acpiTables.isEmpty() ? "none" : String.join(",", acpiTables);
    }

    public String formatDetail() {
        StringBuilder sb = new StringBuilder();
        sb.append("smp=").append(onlineCpus).append('/').append(Math.max(1, hostCpus))
                .append("|gicc=").append(giccCount)
                .append("|acpi=").append(acpiCsv())
                .append("|acpi_opt_missing=").append(missingOptionalAcpi.isEmpty() ? "none" : String.join(",", missingOptionalAcpi))
                .append("|ram_mib=").append(guestRamBytes >> 20)
                .append("|disk=").append(diskOk ? 1 : 0)
                .append("|vsock=").append(vsockOk ? 1 : 0)
                .append("|binder=").append(binderOk ? 1 : 0);
        if (!failureDetail.isEmpty()) {
            sb.append("|detail=").append(failureDetail.replace('|', ' ').replace('\n', ' ').trim());
        }
        return sb.toString();
    }

    public static WindowsProbeEvidence parse(
            String serialOutput, boolean binderOk, boolean vsockOk, int hostCpus, String explicitError) {
        String text = serialOutput == null ? "" : serialOutput;
        boolean uefiOk = text.contains("UEFI firmware (version ");

        boolean rsdpValid = false;
        boolean xsdtValid = false;
        Matcher mRsdp = RSDP_LINE.matcher(text);
        if (mRsdp.find()) {
            rsdpValid = "1".equals(mRsdp.group(2)) && "1".equals(mRsdp.group(3));
            xsdtValid = "1".equals(mRsdp.group(4));
        }

        boolean fadtValid = false;
        Matcher mFadt = FADT_LINE.matcher(text);
        if (mFadt.find()) {
            fadtValid = "1".equals(mFadt.group(1));
        }

        boolean madtValid = false;
        boolean gtdtValid = false;
        Matcher mMadt = MADT_GTDT_LINE.matcher(text);
        if (mMadt.find()) {
            madtValid = "1".equals(mMadt.group(1));
            gtdtValid = "1".equals(mMadt.group(2));
        }

        Set<String> tables = new LinkedHashSet<>();
        if (fadtValid) tables.add("FADT");
        if (madtValid) tables.add("MADT");
        if (gtdtValid) tables.add("GTDT");

        Matcher mXsdt = XSDT_ENTRY.matcher(text);
        while (mXsdt.find()) {
            if (!"1".equals(mXsdt.group(2))) continue;
            String sig = decodeLittleEndianSig(mXsdt.group(1));
            if ("FACP".equals(sig)) tables.add("FADT");
            else if ("APIC".equals(sig)) tables.add("MADT");
            else if (!sig.isEmpty()) tables.add(sig);
        }

        boolean ppttPresent = tables.contains("PPTT");
        boolean mcfgPresent = tables.contains("MCFG");
        List<String> missingOpt = new ArrayList<>();
        if (!ppttPresent) missingOpt.add("PPTT");
        if (!mcfgPresent) missingOpt.add("MCFG");

        Set<Integer> giccIndices = new LinkedHashSet<>();
        Matcher mGicc = GICC_LINE.matcher(text);
        while (mGicc.find()) {
            try {
                giccIndices.add(Integer.parseInt(mGicc.group(1)));
            } catch (NumberFormatException ignored) {}
        }

        int onlineCpus = 0;
        Matcher mCpu = CPU_ONLINE.matcher(text);
        if (mCpu.find()) {
            try {
                onlineCpus = Integer.parseInt(mCpu.group(1));
            } catch (NumberFormatException ignored) {}
        }

        long ramBytes = 0L;
        Matcher mMem = MEMORY_LINE.matcher(text);
        if (mMem.find()) {
            try {
                int flags = Integer.parseInt(mMem.group(1));
                if ((flags & 1) != 0) ramBytes = Long.parseLong(mMem.group(2));
            } catch (NumberFormatException ignored) {}
        }

        boolean diskOk = DISK_LINE.matcher(text).find();

        String failCode = "WINDOWS_SMP_ACPI_VERIFIED";
        String failDetail = explicitError == null ? "" : explicitError;
        if (!binderOk) {
            failCode = "WINDOWS_BINDER_CREATE_FAILED";
        } else if (!uefiOk) {
            failCode = "WINDOWS_UEFI_BOOT_FAILED";
        } else if (!rsdpValid || !xsdtValid || !fadtValid || !madtValid || !gtdtValid) {
            failCode = "WINDOWS_ACPI_TABLES_INVALID";
        } else if (hostCpus > 1 && onlineCpus < 2) {
            failCode = "WINDOWS_SMP_BOOT_FAILED";
        } else if (ramBytes < (2500L << 20)) {
            failCode = "WINDOWS_RAM_INSUFFICIENT";
        } else if (!diskOk) {
            failCode = "WINDOWS_DISK_PROOF_FAILED";
        } else if (!vsockOk) {
            failCode = "WINDOWS_VSOCK_PROOF_FAILED";
        }

        return new WindowsProbeEvidence(
                binderOk, uefiOk, rsdpValid, xsdtValid, fadtValid, madtValid, gtdtValid,
                ppttPresent, mcfgPresent, giccIndices.size(), onlineCpus, hostCpus,
                ramBytes, diskOk, vsockOk, List.copyOf(tables), List.copyOf(missingOpt),
                failCode, failDetail);
    }

    /** Decodes 8-hex-digit little-endian ACPI signature (e.g. "50434146" -> "FACP"). */
    public static String decodeLittleEndianSig(String hex8) {
        if (hex8 == null || hex8.length() != 8) return "";
        try {
            long val = Long.parseLong(hex8, 16);
            char[] out = new char[4];
            for (int i = 0; i < 4; i++) {
                int b = (int) ((val >>> (i * 8)) & 0xFF);
                if (b < 0x20 || b > 0x7E) return "";
                out[i] = (char) b;
            }
            return new String(out).trim().toUpperCase(Locale.ROOT);
        } catch (NumberFormatException e) {
            return "";
        }
    }

    /** Extracts smp online CPU count from a formatted check detail string. */
    public static int parseSmpCpus(String checkRaw) {
        if (checkRaw == null) return 0;
        Matcher m = Pattern.compile("\\bsmp=(\\d+)/").matcher(checkRaw);
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Extracts ACPI tables CSV from a formatted check detail string. */
    public static String parseAcpiTables(String checkRaw) {
        if (checkRaw == null) return "";
        Matcher m = Pattern.compile("\\bacpi=([A-Za-z0-9,_]+)").matcher(checkRaw);
        return m.find() ? m.group(1) : "";
    }
}
