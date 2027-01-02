// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.windows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Zero-copy parser for Windows ISO (`sources/install.wim` or `sources/install.esd`) metadata.
 *
 * Reads ONLY the 208-byte WIM/ESD header and the UTF-16LE XML manifest block at the end of the
 * image (~4-64 KiB) via random-access seeks, never copying or extracting the 6-8 GB ISO.
 * Also provides a pure-Java ISO9660/UDF locator for host-side tests and direct file inspection.
 */
public final class WindowsIsoMetadata {
    private static final int WIM_HEADER_BYTES = 208;
    private static final int MAX_XML_BYTES = 4 * 1024 * 1024;
    private static final byte[] WIM_MAGIC = {'M', 'S', 'W', 'I', 'M', 0, 0, 0};
    private static final int ISO_SECTOR = 2048;

    @FunctionalInterface
    public interface RandomAccessReader {
        int read(long offset, byte[] buffer, int destOffset, int length) throws IOException;
    }

    public record Edition(
            int index,
            String name,
            String displayName,
            String editionId,
            String architecture,
            String version,
            long totalBytes,
            List<String> languages,
            String defaultLanguage
    ) {
        public String label() {
            return (displayName != null && !displayName.isBlank()) ? displayName : name;
        }
    }

    public record IsoMetadata(
            boolean esd,
            long installBytes,
            List<Edition> editions,
            List<String> allLanguages,
            String defaultLanguage,
            int recommendedIndex
    ) {
        public Edition editionByIndex(int index) {
            for (Edition e : editions) {
                if (e.index() == index) return e;
            }
            return editions.isEmpty() ? null : editions.get(0);
        }
    }

    public record IsoExtent(long offset, long length, boolean esd) {}

    private WindowsIsoMetadata() {}

    /**
     * Parses WIM/ESD header + XML metadata from a seekable reader pointing to `install.wim` / `install.esd`.
     */
    public static IsoMetadata parseWimOrEsd(RandomAccessReader reader, long payloadLength, boolean esd)
            throws IOException {
        byte[] header = readExact(reader, 0L, WIM_HEADER_BYTES);
        for (int i = 0; i < WIM_MAGIC.length; i++) {
            if (header[i] != WIM_MAGIC[i]) {
                throw new IOException("Invalid WIM/ESD header magic");
            }
        }
        ByteBuffer bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        // WIMHEADER_V1_PACKED:
        //   0..7   ImageTag ("MSWIM\0\0\0")
        //   8..11  cbSize (208)
        //  12..15  dwVersion
        //  16..19  dwFlags
        //  ...
        //  72..95  rhXmlData (RESHDR_DISK_SHORT: 7-byte size + 1-byte flags + 8-byte offset + 8-byte origSize)
        long xmlSize = readUInt56LE(header, 72);
        long xmlOffset = bb.getLong(80);
        long xmlOrigSize = bb.getLong(88);
        if (xmlSize <= 0 || xmlSize > MAX_XML_BYTES || xmlOffset < WIM_HEADER_BYTES) {
            throw new IOException("Invalid WIM XML resource header (offset=" + xmlOffset + ", size=" + xmlSize + ")");
        }
        if (payloadLength > 0 && xmlOffset + xmlSize > payloadLength) {
            throw new IOException("WIM XML block exceeds payload size");
        }
        // Uncompressed XML (standard for both install.wim and install.esd).
        byte[] xmlRaw = readExact(reader, xmlOffset, (int) xmlSize);
        if (xmlOrigSize > 0 && xmlOrigSize != xmlSize) {
            // Rare compressed XML flag; still try UTF-16LE decode cleanly if plain, else report.
            String check = decodeUtf16LeXml(xmlRaw);
            if (!check.contains("<WIM")) {
                throw new IOException("Compressed WIM XML metadata is not supported");
            }
        }
        String xmlText = decodeUtf16LeXml(xmlRaw);
        return parseWimXml(xmlText, payloadLength, esd);
    }

    /** Parses WIM/ESD `<WIM>...</WIM>` XML text directly into structured editions and languages. */
    public static IsoMetadata parseWimXml(String rawXml, long installBytes, boolean esd) throws IOException {
        if (rawXml == null || rawXml.isBlank()) {
            throw new IOException("Empty WIM XML metadata");
        }
        String cleaned = rawXml.replace("\u0000", "").trim();
        if (!cleaned.isEmpty() && cleaned.charAt(0) == '\uFEFF') {
            cleaned = cleaned.substring(1);
        }
        int start = cleaned.indexOf("<WIM");
        if (start > 0) cleaned = cleaned.substring(start);

        Document doc;
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(false);
            try { dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) {}
            try { dbf.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) {}
            try { dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignored) {}
            doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(cleaned.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception err) {
            throw new IOException("Failed to parse WIM XML metadata: " + err.getMessage(), err);
        }

        NodeList imageNodes = doc.getElementsByTagName("IMAGE");
        List<Edition> editions = new ArrayList<>();
        LinkedHashSet<String> allLangs = new LinkedHashSet<>();
        String firstDefaultLang = "";

        for (int i = 0; i < imageNodes.getLength(); i++) {
            Node node = imageNodes.item(i);
            if (!(node instanceof Element img)) continue;
            int idx = parseIntSafe(img.getAttribute("INDEX"), i + 1);
            String name = directChildText(img, "NAME");
            String displayName = directChildText(img, "DISPLAYNAME");
            if (displayName.isEmpty()) displayName = name;
            if (name.isEmpty()) name = displayName.isEmpty() ? ("Windows Edition " + idx) : displayName;
            long totalBytes = parseLongSafe(directChildText(img, "TOTALBYTES"), 0L);

            Element winEl = firstChildElement(img, "WINDOWS");
            String arch = "";
            String editionId = "";
            String version = "";
            List<String> langs = new ArrayList<>();
            String defLang = "";

            if (winEl != null) {
                arch = mapArch(directChildText(winEl, "ARCH"));
                editionId = directChildText(winEl, "EDITIONID");
                Element verEl = firstChildElement(winEl, "VERSION");
                if (verEl != null) {
                    String maj = directChildText(verEl, "MAJOR");
                    String min = directChildText(verEl, "MINOR");
                    String bld = directChildText(verEl, "BUILD");
                    String sp = directChildText(verEl, "SPBUILD");
                    if (!maj.isEmpty() && !bld.isEmpty()) {
                        version = maj + "." + (min.isEmpty() ? "0" : min) + "." + bld
                                + (sp.isEmpty() ? "" : "." + sp);
                    }
                }
                Element langEl = firstChildElement(winEl, "LANGUAGES");
                if (langEl != null) {
                    defLang = directChildText(langEl, "DEFAULT");
                    NodeList langList = langEl.getElementsByTagName("LANGUAGE");
                    LinkedHashSet<String> seen = new LinkedHashSet<>();
                    for (int j = 0; j < langList.getLength(); j++) {
                        String code = langList.item(j).getTextContent().trim();
                        if (!code.isEmpty()) seen.add(code);
                    }
                    if (!defLang.isEmpty()) seen.add(defLang);
                    langs.addAll(seen);
                }
            }
            if (defLang.isEmpty() && !langs.isEmpty()) defLang = langs.get(0);
            if (firstDefaultLang.isEmpty() && !defLang.isEmpty()) firstDefaultLang = defLang;
            allLangs.addAll(langs);

            editions.add(new Edition(
                    idx, name, displayName, editionId, arch, version, totalBytes,
                    Collections.unmodifiableList(langs), defLang
            ));
        }

        if (editions.isEmpty()) {
            throw new IOException("No <IMAGE> editions found in WIM/ESD metadata");
        }

        int recommended = chooseRecommendedIndex(editions);
        String defaultLang = !firstDefaultLang.isEmpty()
                ? firstDefaultLang
                : (allLangs.isEmpty() ? "en-US" : allLangs.iterator().next());
        return new IsoMetadata(
                esd,
                installBytes,
                Collections.unmodifiableList(editions),
                Collections.unmodifiableList(new ArrayList<>(allLangs)),
                defaultLang,
                recommended
        );
    }

    /**
     * Pure-Java ISO9660 + Joliet locator for `sources/install.wim` or `sources/install.esd`
     * (used by host unit tests and non-UDF ISOs; Android uses native `libuavf_windows_iso.so` for UDF).
     */
    public static IsoExtent locateInstallImageInIso9660(RandomAccessReader isoReader, long isoLength)
            throws IOException {
        if (isoLength < 18L * ISO_SECTOR) {
            throw new IOException("ISO file is too small");
        }
        // Scan Volume Descriptors starting at sector 16 for PVD (type 1) or Joliet SVD (type 2).
        long rootLba = -1L;
        long rootSize = 0L;
        boolean utf16Names = false;
        for (int sec = 16; sec < 64; sec++) {
            byte[] vd = readExact(isoReader, (long) sec * ISO_SECTOR, ISO_SECTOR);
            int type = vd[0] & 0xFF;
            if (vd[1] != 'C' || vd[2] != 'D' || vd[3] != '0' || vd[4] != '0' || vd[5] != '1') break;
            if (type == 255) break;
            if (type == 1 && rootLba < 0) {
                ByteBuffer bb = ByteBuffer.wrap(vd).order(ByteOrder.LITTLE_ENDIAN);
                rootLba = Integer.toUnsignedLong(bb.getInt(156 + 2));
                rootSize = Integer.toUnsignedLong(bb.getInt(156 + 10));
                utf16Names = false;
            } else if (type == 2 && vd[88] == 0x25 && vd[89] == 0x2F) {
                // Joliet SVD (UCS-2)
                ByteBuffer bb = ByteBuffer.wrap(vd).order(ByteOrder.LITTLE_ENDIAN);
                rootLba = Integer.toUnsignedLong(bb.getInt(156 + 2));
                rootSize = Integer.toUnsignedLong(bb.getInt(156 + 10));
                utf16Names = true;
            }
        }
        if (rootLba < 0 || rootSize <= 0) {
            throw new IOException("No ISO9660 Primary/Joliet Volume Descriptor found");
        }

        long[] sourcesDir = findIso9660Entry(isoReader, rootLba, rootSize, "sources", true, utf16Names);
        if (sourcesDir == null) throw new IOException("sources/ directory not found in ISO9660");

        long[] wim = findIso9660Entry(isoReader, sourcesDir[0], sourcesDir[1], "install.wim", false, utf16Names);
        if (wim != null) return new IsoExtent(wim[0] * ISO_SECTOR, wim[1], false);

        long[] esd = findIso9660Entry(isoReader, sourcesDir[0], sourcesDir[1], "install.esd", false, utf16Names);
        if (esd != null) return new IsoExtent(esd[0] * ISO_SECTOR, esd[1], true);

        throw new IOException("Neither sources/install.wim nor sources/install.esd found in ISO");
    }

    private static long[] findIso9660Entry(
            RandomAccessReader reader, long dirLba, long dirSize, String targetName, boolean wantDir, boolean utf16
    ) throws IOException {
        if (dirSize <= 0 || dirSize > 8 * 1024 * 1024) return null;
        byte[] dir = readExact(reader, dirLba * ISO_SECTOR, (int) dirSize);
        ByteBuffer bb = ByteBuffer.wrap(dir).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0;
        while (pos < dir.length) {
            int recLen = dir[pos] & 0xFF;
            if (recLen == 0) {
                // Skip to next 2048-byte sector boundary
                pos = ((pos / ISO_SECTOR) + 1) * ISO_SECTOR;
                continue;
            }
            if (pos + recLen > dir.length || recLen < 34) break;
            int flags = dir[pos + 25] & 0xFF;
            boolean isDir = (flags & 0x02) != 0;
            int nameLen = dir[pos + 32] & 0xFF;
            if (pos + 33 + nameLen <= dir.length && isDir == wantDir) {
                String rawName = utf16
                        ? new String(dir, pos + 33, nameLen, StandardCharsets.UTF_16BE)
                        : new String(dir, pos + 33, nameLen, StandardCharsets.ISO_8859_1);
                String norm = rawName.split(";")[0].trim();
                if (norm.equalsIgnoreCase(targetName)) {
                    long lba = Integer.toUnsignedLong(bb.getInt(pos + 2));
                    long len = Integer.toUnsignedLong(bb.getInt(pos + 10));
                    return new long[]{lba, len};
                }
            }
            pos += recLen;
        }
        return null;
    }

    private static int chooseRecommendedIndex(List<Edition> editions) {
        for (Edition e : editions) {
            String eid = e.editionId().toLowerCase(Locale.ROOT);
            String label = e.label().toLowerCase(Locale.ROOT);
            if ("professional".equals(eid) || (label.contains("pro") && !label.contains("workstation") && !label.contains("education") && !label.contains(" n"))) {
                return e.index();
            }
        }
        for (Edition e : editions) {
            if ("arm64".equalsIgnoreCase(e.architecture())) return e.index();
        }
        return editions.get(0).index();
    }

    private static String mapArch(String raw) {
        return switch (raw.trim()) {
            case "12" -> "arm64";
            case "9" -> "x64";
            case "0" -> "x86";
            case "5" -> "arm";
            default -> raw.trim();
        };
    }

    private static Element firstChildElement(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && tag.equalsIgnoreCase(el.getTagName())) {
                return el;
            }
        }
        return null;
    }

    private static String directChildText(Element parent, String tag) {
        Element el = firstChildElement(parent, tag);
        return el != null ? el.getTextContent().trim() : "";
    }

    private static String decodeUtf16LeXml(byte[] raw) {
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        // Heuristic: if every second byte in the prefix is 0x00, it's UTF-16LE without BOM.
        if (raw.length >= 8 && raw[1] == 0 && raw[3] == 0 && raw[5] == 0) {
            return new String(raw, StandardCharsets.UTF_16LE);
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    private static long readUInt56LE(byte[] b, int off) {
        long val = 0L;
        for (int i = 0; i < 7; i++) {
            val |= ((long) (b[off + i] & 0xFF)) << (8 * i);
        }
        return val;
    }

    private static byte[] readExact(RandomAccessReader reader, long offset, int length) throws IOException {
        byte[] out = new byte[length];
        int done = 0;
        while (done < length) {
            int n = reader.read(offset + done, out, done, length - done);
            if (n <= 0) throw new IOException("Unexpected EOF reading ISO/WIM at offset " + (offset + done));
            done += n;
        }
        return out;
    }

    private static int parseIntSafe(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception ignored) { return fallback; }
    }

    private static long parseLongSafe(String s, long fallback) {
        try { return Long.parseLong(s.trim()); } catch (Exception ignored) { return fallback; }
    }
}
