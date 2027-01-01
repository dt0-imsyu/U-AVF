// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.components;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java component catalog, manifest schema (`components.json`), and semantic version comparison.
 */
public final class ComponentCatalog {
    public static final String ID_DIAGNOSTICS = "diagnostics-pack";
    public static final String ID_UBUNTU_RUNTIME = "ubuntu-runtime-pack";
    public static final String ID_WINDOWS_RUNTIME = "windows-runtime-pack";
    public static final String ID_WINDOWS_DRIVERS = "windows-driver-pack";

    public static final List<String> ORDERED_IDS = List.of(
            ID_DIAGNOSTICS,
            ID_UBUNTU_RUNTIME,
            ID_WINDOWS_RUNTIME,
            ID_WINDOWS_DRIVERS
    );

    public record VersionRelease(
            String version,
            long archiveBytes,
            long unpackedBytes,
            String url,
            String sha256,
            String minAppVersion
    ) {}

    public record ComponentSpec(
            String id,
            String name,
            String nameRu,
            String description,
            String descriptionRu,
            String version,
            long archiveBytes,
            long unpackedBytes,
            String url,
            String sha256,
            String minAppVersion,
            String bundledVersion,
            String icon,
            List<VersionRelease> releases
    ) {
        public ComponentSpec(
                String id,
                String name,
                String nameRu,
                String description,
                String descriptionRu,
                String version,
                long archiveBytes,
                long unpackedBytes,
                String url,
                String sha256,
                String minAppVersion,
                String bundledVersion,
                String icon
        ) {
            this(
                    id, name, nameRu, description, descriptionRu, version,
                    archiveBytes, unpackedBytes, url, sha256, minAppVersion, bundledVersion, icon,
                    List.of(new VersionRelease(version, archiveBytes, unpackedBytes, url, sha256, minAppVersion))
            );
        }

        public String localizedName(String langCode) {
            return "ru".equalsIgnoreCase(langCode) && !nameRu.isEmpty() ? nameRu : name;
        }

        public String localizedDescription(String langCode) {
            return "ru".equalsIgnoreCase(langCode) && !descriptionRu.isEmpty() ? descriptionRu : description;
        }

        public VersionRelease releaseFor(String requestedVersion) {
            if (requestedVersion != null && !requestedVersion.isBlank()) {
                for (VersionRelease r : releases) {
                    if (r.version().equalsIgnoreCase(requestedVersion.trim())) return r;
                }
            }
            if (!releases.isEmpty()) return releases.get(0);
            return new VersionRelease(version, archiveBytes, unpackedBytes, url, sha256, minAppVersion);
        }
    }

    public record Manifest(
            int schemaVersion,
            String channel,
            String generatedAt,
            Map<String, ComponentSpec> components
    ) {}

    private ComponentCatalog() {}

    /** Default offline catalog matching the 4 OpenAVF 1.3 component packs. */
    public static Map<String, ComponentSpec> defaults(String baseDownloadUrl) {
        String prefix = baseDownloadUrl.endsWith("/") ? baseDownloadUrl : baseDownloadUrl + "/";
        Map<String, ComponentSpec> out = new LinkedHashMap<>();
        out.put(ID_DIAGNOSTICS, new ComponentSpec(
                ID_DIAGNOSTICS,
                "Diagnostics Probe",
                "Диагностический зонд",
                "Compact AVF probe for Ubuntu and Windows SMP/ACPI verification",
                "Компактный AVF-зонд для полного VM-теста Ubuntu и Windows SMP/ACPI",
                "1.2.5",
                110_500_000L,
                135_700_000L,
                prefix + "diagnostics-pack-1.2.5.zip",
                "",
                "1.3.0",
                "1.2.5",
                "shield"
        ));
        out.put(ID_UBUNTU_RUNTIME, new ComponentSpec(
                ID_UBUNTU_RUNTIME,
                "Ubuntu Runtime",
                "Среда Ubuntu",
                "UEFI/EDK2 loader, boot overlays, and guest services for Ubuntu ARM64",
                "Загрузчик UEFI/EDK2, системные образы и службы для запуска Ubuntu ARM64",
                "1.3.0",
                0L,
                0L,
                prefix + "ubuntu-runtime-pack-1.3.0.zip",
                "",
                "1.3.0",
                "",
                "ubuntu"
        ));
        out.put(ID_WINDOWS_RUNTIME, new ComponentSpec(
                ID_WINDOWS_RUNTIME,
                "Windows Runtime",
                "Среда Windows",
                "UEFI/EDK2, EFI shim, and WinPE setup runtime for Windows 11 ARM64",
                "UEFI/EDK2, EFI-шим и рантайм установки и загрузки Windows 11 ARM64",
                "1.3.0",
                0L,
                0L,
                prefix + "windows-runtime-pack-1.3.0.zip",
                "",
                "1.3.0",
                "1.3.0",
                "windows"
        ));
        out.put(ID_WINDOWS_DRIVERS, new ComponentSpec(
                ID_WINDOWS_DRIVERS,
                "Windows Drivers",
                "Драйверы Windows",
                "MaliBridge GPU & VirtIO ARM64 driver archive with rollback support",
                "Архив драйверов графики и VirtIO для Windows ARM64 с поддержкой отката",
                "31.0.179.6",
                0L,
                0L,
                prefix + "windows-driver-pack-31.0.179.6.zip",
                "",
                "1.3.0",
                "",
                "gpu"
        ));
        return Collections.unmodifiableMap(out);
    }

    public static Manifest parseManifest(String rawJson) throws JSONException {
        JSONObject root = new JSONObject(rawJson);
        int schema = root.optInt("schemaVersion", 1);
        if (schema < 1) {
            throw new JSONException("Unsupported components.json schemaVersion: " + schema);
        }
        String channel = root.optString("channel", "components-staging");
        String generatedAt = root.optString("generatedAt", "");
        JSONArray arr = root.getJSONArray("components");
        Map<String, ComponentSpec> map = new LinkedHashMap<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            String id = obj.getString("id").trim();
            if (id.isEmpty()) throw new JSONException("Component id must not be empty");
            String name = obj.optString("name", id);
            String nameRu = obj.optString("nameRu", name);
            String desc = obj.optString("description", "");
            String descRu = obj.optString("descriptionRu", desc);
            String version = obj.getString("version").trim();
            long archiveBytes = obj.optLong("archiveBytes", 0L);
            long unpackedBytes = obj.optLong("unpackedBytes", archiveBytes);
            String url = obj.getString("url").trim();
            String sha256 = obj.getString("sha256").trim().toLowerCase(Locale.ROOT);
            if (!sha256.isEmpty() && !sha256.matches("[a-f0-9]{64}")) {
                throw new JSONException("Invalid sha256 for component " + id);
            }
            String minAppVersion = obj.optString("minAppVersion", "1.3.0");
            String defaultBundled = (ID_DIAGNOSTICS.equals(id) ? "1.2.5"
                    : (ID_WINDOWS_RUNTIME.equals(id) ? "1.3.0" : ""));
            String bundledVersion = obj.optString("bundledVersion", defaultBundled);
            String icon = obj.optString("icon", defaultIconFor(id));

            Map<String, VersionRelease> releaseMap = new LinkedHashMap<>();
            releaseMap.put(version, new VersionRelease(
                    version, Math.max(0L, archiveBytes), Math.max(0L, unpackedBytes),
                    url, sha256, minAppVersion
            ));
            JSONArray versionsArr = obj.optJSONArray("versions");
            if (versionsArr != null) {
                for (int j = 0; j < versionsArr.length(); j++) {
                    JSONObject vObj = versionsArr.optJSONObject(j);
                    if (vObj == null) continue;
                    String vStr = vObj.optString("version", "").trim();
                    String vUrl = vObj.optString("url", "").trim();
                    if (vStr.isEmpty() || vUrl.isEmpty()) continue;
                    String vSha = vObj.optString("sha256", "").trim().toLowerCase(Locale.ROOT);
                    if (!vSha.isEmpty() && !vSha.matches("[a-f0-9]{64}")) {
                        throw new JSONException("Invalid sha256 for component " + id + " version " + vStr);
                    }
                    long vArch = Math.max(0L, vObj.optLong("archiveBytes", 0L));
                    long vUnp = Math.max(0L, vObj.optLong("unpackedBytes", vArch));
                    String vMinApp = vObj.optString("minAppVersion", minAppVersion);
                    releaseMap.put(vStr, new VersionRelease(vStr, vArch, vUnp, vUrl, vSha, vMinApp));
                }
            }
            List<VersionRelease> sortedReleases = new ArrayList<>(releaseMap.values());
            sortedReleases.sort((a, b) -> compareVersions(b.version(), a.version()));

            map.put(id, new ComponentSpec(
                    id, name, nameRu, desc, descRu, version,
                    Math.max(0L, archiveBytes), Math.max(0L, unpackedBytes),
                    url, sha256, minAppVersion, bundledVersion, icon,
                    Collections.unmodifiableList(sortedReleases)
            ));
        }
        return new Manifest(schema, channel, generatedAt, Collections.unmodifiableMap(map));
    }

    public static String defaultIconFor(String id) {
        return switch (id) {
            case ID_DIAGNOSTICS -> "shield";
            case ID_UBUNTU_RUNTIME -> "ubuntu";
            case ID_WINDOWS_RUNTIME -> "windows";
            case ID_WINDOWS_DRIVERS -> "gpu";
            default -> "layers";
        };
    }

    /**
     * Compares dotted numeric versions such as `31.0.179.6` vs `31.0.179.10` or `1.2.5` vs `1.3.0`.
     * Returns negative if `a < b`, 0 if equal, positive if `a > b`.
     */
    public static int compareVersions(String a, String b) {
        String cleanA = cleanVersion(a);
        String cleanB = cleanVersion(b);
        if (cleanA.equals(cleanB)) return 0;
        if (cleanA.isEmpty()) return -1;
        if (cleanB.isEmpty()) return 1;
        String[] pa = cleanA.split("\\.");
        String[] pb = cleanB.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            long va = i < pa.length ? parsePart(pa[i]) : 0L;
            long vb = i < pb.length ? parsePart(pb[i]) : 0L;
            if (va != vb) return Long.compare(va, vb);
        }
        return cleanA.compareTo(cleanB);
    }

    private static String cleanVersion(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int slash = s.indexOf('/');
        if (slash > 0) s = s.substring(0, slash);
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        return s.trim();
    }

    private static long parsePart(String part) {
        try {
            return Long.parseLong(part.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    public static List<ComponentSpec> mergeOrdered(Map<String, ComponentSpec> defaults, Manifest remote) {
        Map<String, ComponentSpec> merged = new LinkedHashMap<>(defaults);
        if (remote != null) {
            for (var entry : remote.components().entrySet()) {
                merged.put(entry.getKey(), entry.getValue());
            }
        }
        List<ComponentSpec> out = new ArrayList<>();
        for (String id : ORDERED_IDS) {
            ComponentSpec spec = merged.remove(id);
            if (spec != null) out.add(spec);
        }
        out.addAll(merged.values());
        return Collections.unmodifiableList(out);
    }
}
