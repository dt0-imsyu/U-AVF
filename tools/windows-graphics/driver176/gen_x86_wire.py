import re, subprocess as sp
from pathlib import Path

BASE = Path(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149")
S6 = BASE / "stage6"
SRC_ICD = S6 / "src_icd"
ICD_STAGE = Path(r"D:\uavf13-win-qa-maintenance\qa-1336-hello-cleanup\icd-stage")
VK_INC = ICD_STAGE / "third_party/Vulkan-Headers-1.4.341/include"
LLVM = Path(r"C:\Users\denis\MainProjects\win11ontab\tools\toolchains\llvm-mingw-20260826-clean-extract\llvm-mingw-20260826-ucrt-x86_64\bin")

GEN_STRUCTS = ICD_STAGE / "common/gen/vkb_gen_structs.c"
VKB_WIRE = Path(r"D:\uavf13-win-qa-maintenance\qa-1346-astra-submit\vkb_wire.c")

src_text = GEN_STRUCTS.read_text(encoding="utf-8")

# 1. Collect all Vk* struct types referenced in vkb_gen_structs.c (enc/dec/vkb_struct_size)
enc_types = sorted(set(re.findall(r"void vkb_enc_(Vk[A-Za-z0-9_]+)\(", src_text)))
dec_types = sorted(set(re.findall(r"void vkb_dec_(Vk[A-Za-z0-9_]+)\(", src_text)))
stype_cases = re.findall(r"case (VK_STRUCTURE_TYPE_[A-Za-z0-9_]+):\s*return sizeof\((Vk[A-Za-z0-9_]+)\);", src_text)
stype_types = sorted(set(t for _, t in stype_cases))
all_types = sorted(set(enc_types) | set(dec_types) | set(stype_types) | {
    "VkSpecializationMapEntry", "VkDescriptorUpdateTemplateEntry",
    "VkDescriptorImageInfo", "VkDescriptorBufferInfo", "VkSparseMemoryBind",
    "VkSparseImageMemoryBind", "VkSubresourceLayout", "VkAttachmentDescription",
    "VkAttachmentReference", "VkClearValue", "VkDescriptorPoolSize",
    "VkDrmFormatModifierPropertiesEXT", "VkDrmFormatModifierProperties2EXT",
    "VkInputAttachmentAspectReference", "VkPhysicalDeviceFeatures",
    "VkPipelineColorBlendAttachmentState", "VkPipelineCreationFeedback",
    "VkPushConstantRange", "VkRect2D", "VkSubpassDependency",
    "VkVertexInputAttributeDescription", "VkVertexInputBindingDescription",
    "VkVertexInputBindingDivisorDescription", "VkViewport",
})
print(f"Found {len(all_types)} unique Vk structs ({len(stype_cases)} sType cases)", flush=True)

# 2. Run clang -Xclang -fdump-record-layouts on both aarch64 (64-bit) and i686 (32-bit)
probe_lines = ["#include <vulkan/vulkan.h>"]
for i, t in enumerate(all_types):
    probe_lines.append(f"int _vkb_sz_{i} = (int)sizeof({t});")
probe_c = "\n".join(probe_lines) + "\n"

def dump_layouts(cc_exe):
    p = sp.run(
        [str(LLVM / cc_exe), "-x", "c", "-fsyntax-only", "-Xclang", "-fdump-record-layouts", "-I", str(VK_INC), "-"],
        input=probe_c, text=True, capture_output=True
    )
    if p.returncode != 0:
        print("STDERR:", p.stderr[:2000])
        raise RuntimeError(f"clang dump failed for {cc_exe}")
    records = {}
    cur = None
    cur_kind = None
    fields = []
    for line in p.stdout.splitlines():
        m_hdr = re.match(r"^\s*0 \| (struct|union) ([A-Za-z0-9_]+)\s*$", line)
        if m_hdr:
            cur_kind, cur = m_hdr.group(1), m_hdr.group(2)
            fields = []
            continue
        if cur is None:
            continue
        m_end = re.match(r"^\s*\| \[sizeof=(\d+),\s*align=(\d+)\]", line)
        if m_end:
            records[cur] = {"kind": cur_kind, "size": int(m_end.group(1)), "align": int(m_end.group(2)), "fields": fields}
            cur = None
            continue
        # Only direct (depth-1) members have exactly 2 spaces after '| '
        m_f = re.match(r"^\s*(\d+) \|   ([^ ].*)$", line)
        if m_f:
            off = int(m_f.group(1))
            rest = m_f.group(2).strip()
            # Format: "<type> <name>" where name is last identifier
            parts = rest.rsplit(" ", 1)
            if len(parts) == 2:
                ftype, fname = parts[0].strip(), parts[1].strip()
                fields.append((off, ftype, fname))
    return records

rec64 = dump_layouts("aarch64-w64-mingw32-clang.exe")
rec32 = dump_layouts("i686-w64-mingw32-clang.exe")
print(f"Parsed {len(rec64)} records (64-bit), {len(rec32)} records (32-bit)", flush=True)

# 3. Classify every record: identical vs differing, and verify field correspondence
def field_size(ftype, recs):
    # Check array: e.g. "float[4]" or "struct VkExtent3D[2]" or "uint32_t[2][3]"
    arr_dims = []
    base = ftype
    while True:
        m = re.match(r"^(.*)\[(\d+)\]$", base)
        if not m:
            break
        base = m.group(1).strip()
        arr_dims.append(int(m.group(2)))
    mult = 1
    for d in arr_dims:
        mult *= d
    # Check pointer
    if base.endswith("*") or base.startswith("PFN_"):
        return (4 if recs is rec32 else 8) * mult, "ptr", base, mult
    if base in ("struct VkInstance_T *", "struct VkPhysicalDevice_T *", "struct VkDevice_T *",
                "struct VkQueue_T *", "struct VkCommandBuffer_T *"):
        return (4 if recs is rec32 else 8) * mult, "ptr", base, mult
    if base == "size_t":
        return (4 if recs is rec32 else 8) * mult, "size_t", base, mult
    # Dispatchable handles are typedef struct VkFoo_T *VkFoo (detected by clang as VkInstance etc.!)
    if base in ("VkInstance", "VkPhysicalDevice", "VkDevice", "VkQueue", "VkCommandBuffer",
                "VkExternalComputeQueueNV"):
        return (4 if recs is rec32 else 8) * mult, "ptr", base, mult
    # Nested struct/union
    m_su = re.match(r"^(struct|union) ([A-Za-z0-9_]+)$", base)
    if m_su:
        sname = m_su.group(2)
        return recs[sname]["size"] * mult, m_su.group(1), sname, mult
    # Fixed-width & scalar Vulkan types
    if base in ("uint8_t", "int8_t", "char", "unsigned char"):
        return 1 * mult, "scalar", base, mult
    if base in ("uint16_t", "int16_t"):
        return 2 * mult, "scalar", base, mult
    if base in ("uint64_t", "int64_t", "double", "VkDeviceSize", "VkDeviceAddress", "VkFlags64") or base.endswith("Flags2") or base.endswith("Flags2KHR") or base.endswith("Flags2EXT"):
        return 8 * mult, "scalar", base, mult
    # Non-dispatchable Vulkan handles are ALWAYS uint64_t on 32-bit too (VK_DEFINE_NON_DISPATCHABLE_HANDLE)!
    if base in ("VkSemaphore", "VkFence", "VkDeviceMemory", "VkBuffer", "VkImage", "VkEvent", "VkQueryPool",
                "VkBufferView", "VkImageView", "VkShaderModule", "VkPipelineCache", "VkPipelineLayout",
                "VkRenderPass", "VkPipeline", "VkDescriptorSetLayout", "VkSampler", "VkDescriptorPool",
                "VkDescriptorSet", "VkFramebuffer", "VkCommandPool", "VkSamplerYcbcrConversion",
                "VkDescriptorUpdateTemplate", "VkPrivateDataSlot", "VkSurfaceKHR", "VkSwapchainKHR",
                "VkDisplayKHR", "VkDisplayModeKHR", "VkDebugReportCallbackEXT", "VkDebugUtilsMessengerEXT",
                "VkAccelerationStructureKHR", "VkAccelerationStructureNV", "VkDeferredOperationKHR",
                "VkValidationCacheEXT", "VkPerformanceConfigurationINTEL", "VkIndirectCommandsLayoutNV",
                "VkIndirectCommandsLayoutEXT", "VkIndirectExecutionSetEXT", "VkMicromapEXT",
                "VkOpticalFlowSessionNV", "VkShaderEXT", "VkPipelineBinaryKHR", "VkTensorARM",
                "VkTensorViewARM", "VkDataGraphPipelineSessionARM", "VkCuModuleNVX", "VkCuFunctionNVX"):
        return 8 * mult, "scalar", base, mult
    # All remaining Vulkan enums / VkFlags / VkBool32 / uint32_t / int32_t / float are 4 bytes on both 32-bit and 64-bit
    return 4 * mult, "scalar", base, mult

diff_cache = {}
def is_diff(name):
    if name in diff_cache:
        return diff_cache[name]
    r64, r32 = rec64[name], rec32[name]
    if r64["kind"] == "union" and r64["size"] == r32["size"]:
        diff_cache[name] = False
        return False
    if r64["size"] != r32["size"]:
        diff_cache[name] = True
        return True
    if len(r64["fields"]) != len(r32["fields"]):
        diff_cache[name] = True
        return True
    for (o64, t64, n64), (o32, t32, n32) in zip(r64["fields"], r32["fields"]):
        assert n64 == n32, f"Field mismatch in {name}: {n64} vs {n32}"
        if o64 != o32:
            diff_cache[name] = True
            return True
        sz64, k64, b64, _ = field_size(t64, rec64)
        sz32, k32, b32, _ = field_size(t32, rec32)
        if sz64 != sz32:
            diff_cache[name] = True
            return True
        if k64 in ("struct", "union") and is_diff(b64):
            diff_cache[name] = True
            return True
    diff_cache[name] = False
    return False

diff_records = []
for name in rec64:
    if name in rec32 and is_diff(name):
        diff_records.append(name)

# Topological sort of diff_records so nested pack/unpack helpers are emitted before parents
emitted = set()
ordered_diffs = []
def visit(name):
    if name in emitted or not is_diff(name):
        return
    emitted.add(name)
    r64 = rec64[name]
    assert r64["kind"] == "struct", f"Unexpected differing union: {name} ({r64['size']} vs {rec32[name]['size']})"
    for _, t64, _ in r64["fields"]:
        _, k, b, _ = field_size(t64, rec64)
        if k == "struct" and is_diff(b):
            visit(b)
    ordered_diffs.append(name)

for name in sorted(diff_records):
    visit(name)

print(f"Total records={len(rec64)}, differing (32!=64)={len(ordered_diffs)}, identical={len(rec64)-len(ordered_diffs)}", flush=True)
for sample in ("VkInstanceCreateInfo", "VkApplicationInfo", "VkMemoryRequirements2", "VkPhysicalDeviceProperties2", "VkSubmitInfo2", "VkDeviceCreateInfo"):
    if sample in rec64:
        print(f"  {sample}: sz32={rec32[sample]['size']} sz64={rec64[sample]['size']} diff={is_diff(sample)}", flush=True)

# 4. Generate pack/unpack helpers for every differing struct!
# Also double-check EVERY field offset/size in diff structs: verify actual byte coverage via C _Static_assert on 32-bit!
helper_lines = [
    "/* AUTO-GENERATED 32-bit x86 -> 64-bit wire layout translator (compiler-verified by clang -fdump-record-layouts) */",
    "#if !defined(_WIN64)",
    "#include <string.h>",
    "#include <stddef.h>",
    "#include <stdint.h>",
]

for name in ordered_diffs:
    r64, r32 = rec64[name], rec32[name]
    sz64, sz32 = r64["size"], r32["size"]
    helper_lines.append(f"#define VKB64_SIZE_{name} {sz64}u")
    helper_lines.append(f"_Static_assert(sizeof({name}) == {sz32}u, \"{name} 32-bit size\");")
    # Pack 32 -> 64
    helper_lines.append(f"static void vkb_pack64_{name}(uint8_t *dst64, const {name} *src32) {{")
    helper_lines.append(f"    memset(dst64, 0, {sz64}u);")
    for (o64, t64, fn), (o32, t32, _) in zip(r64["fields"], r32["fields"]):
        sz_f64, k64, b64, mult = field_size(t64, rec64)
        sz_f32, k32, b32, _ = field_size(t32, rec32)
        if k64 == "ptr":
            if mult == 1:
                helper_lines.append(f"    {{ uint64_t _v = (uint64_t)(uintptr_t)src32->{fn}; memcpy(dst64 + {o64}, &_v, 8); }}")
            else:
                helper_lines.append(f"    for (size_t _i = 0; _i < {mult}; _i++) {{ uint64_t _v = (uint64_t)(uintptr_t)src32->{fn}[_i]; memcpy(dst64 + {o64} + _i * 8, &_v, 8); }}")
        elif k64 == "size_t":
            if mult == 1:
                helper_lines.append(f"    {{ uint64_t _v = (uint64_t)src32->{fn}; memcpy(dst64 + {o64}, &_v, 8); }}")
            else:
                helper_lines.append(f"    for (size_t _i = 0; _i < {mult}; _i++) {{ uint64_t _v = (uint64_t)src32->{fn}[_i]; memcpy(dst64 + {o64} + _i * 8, &_v, 8); }}")
        elif k64 == "struct" and is_diff(b64):
            sub64 = rec64[b64]["size"]
            if mult == 1:
                helper_lines.append(f"    vkb_pack64_{b64}(dst64 + {o64}, &src32->{fn});")
            else:
                helper_lines.append(f"    for (size_t _i = 0; _i < {mult}; _i++) vkb_pack64_{b64}(dst64 + {o64} + _i * {sub64}, &src32->{fn}[_i]);")
        else:
            assert sz_f64 == sz_f32, f"Unhandled size diff in {name}.{fn}: {t64} ({sz_f64} vs {sz_f32})"
            helper_lines.append(f"    memcpy(dst64 + {o64}, (const uint8_t *)src32 + {o32}, {sz_f32});")
    helper_lines.append("}")

    # Unpack 64 -> 32
    helper_lines.append(f"static void vkb_unpack64_{name}({name} *dst32, const uint8_t *src64) {{")
    helper_lines.append(f"    memset(dst32, 0, sizeof(*dst32));")
    for (o64, t64, fn), (o32, t32, _) in zip(r64["fields"], r32["fields"]):
        sz_f64, k64, b64, mult = field_size(t64, rec64)
        sz_f32, k32, b32, _ = field_size(t32, rec32)
        if k64 == "ptr":
            if mult == 1:
                helper_lines.append(f"    {{ uint64_t _v; memcpy(&_v, src64 + {o64}, 8); uintptr_t _p = (uintptr_t)_v; memcpy((uint8_t *)dst32 + {o32}, &_p, sizeof(_p)); }}")
            else:
                helper_lines.append(f"    for (size_t _i = 0; _i < {mult}; _i++) {{ uint64_t _v; memcpy(&_v, src64 + {o64} + _i * 8, 8); uintptr_t _p = (uintptr_t)_v; memcpy((uint8_t *)dst32 + {o32} + _i * sizeof(_p), &_p, sizeof(_p)); }}")
        elif k64 == "size_t":
            if mult == 1:
                helper_lines.append(f"    {{ uint64_t _v; memcpy(&_v, src64 + {o64}, 8); dst32->{fn} = (size_t)_v; }}")
            else:
                helper_lines.append(f"    for (size_t _i = 0; _i < {mult}; _i++) {{ uint64_t _v; memcpy(&_v, src64 + {o64} + _i * 8, 8); dst32->{fn}[_i] = (size_t)_v; }}")
        elif k64 == "struct" and is_diff(b64):
            sub64 = rec64[b64]["size"]
            if mult == 1:
                helper_lines.append(f"    vkb_unpack64_{b64}(&dst32->{fn}, src64 + {o64});")
            else:
                helper_lines.append(f"    for (size_t _i = 0; _i < {mult}; _i++) vkb_unpack64_{b64}(&dst32->{fn}[_i], src64 + {o64} + _i * {sub64});")
        else:
            helper_lines.append(f"    memcpy((uint8_t *)dst32 + {o32}, src64 + {o64}, {sz_f32});")
    helper_lines.append("}")

# Emit sType-dispatched size64/pack/unpack functions for vkb_wire_x86.c!
helper_lines.append("size_t vkb_x86_size64(VkStructureType t) {")
helper_lines.append("    switch (t) {")
for st, tname in stype_cases:
    if tname in rec64:
        helper_lines.append(f"    case {st}: return {rec64[tname]['size']}u;")
helper_lines.append("    default: return 0;")
helper_lines.append("    }")
helper_lines.append("}")

helper_lines.append("size_t vkb_x86_pack_stype(VkStructureType t, const void *src32, uint8_t *dst64, size_t dst_cap) {")
helper_lines.append("    switch (t) {")
for st, tname in stype_cases:
    if tname not in rec64:
        continue
    sz64 = rec64[tname]["size"]
    if is_diff(tname):
        helper_lines.append(f"    case {st}: if (dst_cap < {sz64}u) return 0; vkb_pack64_{tname}(dst64, (const {tname} *)src32); return {sz64}u;")
    else:
        helper_lines.append(f"    case {st}: if (dst_cap < {sz64}u) return 0; memcpy(dst64, src32, {sz64}u); return {sz64}u;")
helper_lines.append("    default: return 0;")
helper_lines.append("    }")
helper_lines.append("}")

helper_lines.append("int vkb_x86_unpack_stype(VkStructureType t, const uint8_t *src64, void *dst32) {")
helper_lines.append("    switch (t) {")
for st, tname in stype_cases:
    if tname not in rec64:
        continue
    sz64 = rec64[tname]["size"]
    if is_diff(tname):
        helper_lines.append(f"    case {st}: vkb_unpack64_{tname}(({tname} *)dst32, src64); return 1;")
    else:
        helper_lines.append(f"    case {st}: memcpy(dst32, src64, {sz64}u); return 1;")
helper_lines.append("    default: return 0;")
helper_lines.append("    }")
helper_lines.append("}")
helper_lines.append("#endif /* !defined(_WIN64) */")

# 5. Transform vkb_gen_structs.c into vkb_gen_structs_x86.c
# Insert helpers right after the #include headers at top of vkb_gen_structs.c
inc_anchor = '#include "vkb_gen.h"'
assert inc_anchor in src_text
out_lines = []
# Track current function name to know <T>
cur_enc_t = None
cur_dec_t = None
cur_fix_t = None
patch_count = 0
enc_rewrites = 0
dec_rewrites = 0

for line in src_text.splitlines():
    if line.strip() == inc_anchor:
        out_lines.append(line)
        out_lines.extend(helper_lines)
        continue
    m_e = re.match(r"^void vkb_enc_(Vk[A-Za-z0-9_]+)\(vkb_enc \*e, const \1 \*s\)", line)
    if m_e:
        cur_enc_t = m_e.group(1)
        cur_dec_t = cur_fix_t = None
        out_lines.append(line)
        continue
    m_d = re.match(r"^void vkb_dec_(Vk[A-Za-z0-9_]+)\(vkb_dec \*d, \1 \*s\)", line)
    if m_d:
        cur_dec_t = m_d.group(1)
        cur_enc_t = cur_fix_t = None
        out_lines.append(line)
        continue
    m_f = re.match(r"^void vkb_encfix_(Vk[A-Za-z0-9_]+)\(", line)
    if m_f:
        cur_fix_t = m_f.group(1)
        cur_enc_t = cur_dec_t = None
        out_lines.append(line)
        continue
    if line == "}":
        cur_enc_t = cur_dec_t = cur_fix_t = None
        out_lines.append(line)
        continue

    # Rewrite raw encode for differing struct
    if cur_enc_t and cur_enc_t in rec64 and is_diff(cur_enc_t) and "size_t raw = vkb_enc_raw(e, s, sizeof(*s));" in line:
        out_lines.append(f"    uint8_t b64_[VKB64_SIZE_{cur_enc_t}]; vkb_pack64_{cur_enc_t}(b64_, s); size_t raw = vkb_enc_raw(e, b64_, sizeof(b64_));")
        enc_rewrites += 1
        continue
    # Rewrite raw decode for differing struct
    if cur_dec_t and cur_dec_t in rec64 and is_diff(cur_dec_t) and "vkb_dec_raw_into(d, s, sizeof(*s));" in line:
        out_lines.append(f"    uint8_t b64_[VKB64_SIZE_{cur_dec_t}]; vkb_dec_raw_into(d, b64_, sizeof(b64_)); vkb_unpack64_{cur_dec_t}(s, b64_);")
        dec_rewrites += 1
        continue
    # Rewrite differing-struct array raw encodes (VkSpecializationMapEntry, VkDescriptorUpdateTemplateEntry)!
    if "vkb_enc_raw(e, s->pMapEntries, (size_t)n_ * sizeof(*s->pMapEntries));" in line:
        out_lines.append("        { uint8_t *tmp64_ = malloc((size_t)n_ * VKB64_SIZE_VkSpecializationMapEntry); for (uint32_t i_ = 0; i_ < n_; i_++) vkb_pack64_VkSpecializationMapEntry(tmp64_ + (size_t)i_ * VKB64_SIZE_VkSpecializationMapEntry, &s->pMapEntries[i_]); vkb_enc_raw(e, tmp64_, (size_t)n_ * VKB64_SIZE_VkSpecializationMapEntry); free(tmp64_); }")
        continue
    if "vkb_enc_raw(e, s->pDescriptorUpdateEntries, (size_t)n_ * sizeof(*s->pDescriptorUpdateEntries));" in line:
        out_lines.append("        { uint8_t *tmp64_ = malloc((size_t)n_ * VKB64_SIZE_VkDescriptorUpdateTemplateEntry); for (uint32_t i_ = 0; i_ < n_; i_++) vkb_pack64_VkDescriptorUpdateTemplateEntry(tmp64_ + (size_t)i_ * VKB64_SIZE_VkDescriptorUpdateTemplateEntry, &s->pDescriptorUpdateEntries[i_]); vkb_enc_raw(e, tmp64_, (size_t)n_ * VKB64_SIZE_VkDescriptorUpdateTemplateEntry); free(tmp64_); }")
        continue
    # Rewrite offsetof(VkFoo, field) inside vkb_enc_patch_u64 to exact 64-bit offset!
    if "offsetof(" in line and "vkb_enc_patch_u64" in line:
        def repl_off(m):
            global patch_count
            tname, fname = m.group(1), m.group(2)
            for o64, _, fn in rec64[tname]["fields"]:
                if fn == fname:
                    patch_count += 1
                    return str(o64)
            raise RuntimeError(f"Could not find 64-bit offset of {tname}.{fname}")
        line = re.sub(r"offsetof\((Vk[A-Za-z0-9_]+),\s*([A-Za-z0-9_]+)\)", repl_off, line)
    out_lines.append(line)

(SRC_ICD / "vkb_gen_structs_x86.c").write_text("\n".join(out_lines) + "\n", encoding="utf-8")
print(f"Wrote vkb_gen_structs_x86.c: enc_rewrites={enc_rewrites}, dec_rewrites={dec_rewrites}, patch_u64_rewrites={patch_count}", flush=True)

# 6. Generate vkb_wire_x86.c (32<->64 out_template & out_struct translation using vkb_x86_*)
wire_c = VKB_WIRE.read_text(encoding="utf-8")
decl_x86 = '''#include "vkb_wire.h"
#if !defined(_WIN64)
extern size_t vkb_x86_size64(VkStructureType t);
extern size_t vkb_x86_pack_stype(VkStructureType t, const void *src32, uint8_t *dst64, size_t dst_cap);
extern int vkb_x86_unpack_stype(VkStructureType t, const uint8_t *src64, void *dst32);
#endif'''
assert '#include "vkb_wire.h"' in wire_c
wire_c = wire_c.replace('#include "vkb_wire.h"', decl_x86, 1)

old_enc_tpl = '''void vkb_enc_out_template(vkb_enc *e, const void *s, size_t size)
{
    vkb_enc_raw(e, s, size);
    const VkBaseInStructure *b = next_known_out(((const VkBaseInStructure *)s)->pNext);
    while (b) {
        size_t sz = vkb_struct_size(b->sType);
        vkb_enc_u32(e, (uint32_t)b->sType);
        vkb_enc_raw(e, b, sz);
        for (size_t i = 0; i < N_OUT_ARRAYS; i++)
            if (out_arrays[i].t == b->sType) vkb_enc_u8(e, !out_arrays[i].empty && rdp(b, out_arrays[i].ptr_off) != NULL);
        b = next_known_out(b->pNext);
    }
    vkb_enc_u32(e, VKB_CHAIN_END);
}'''
new_enc_tpl = '''void vkb_enc_out_template(vkb_enc *e, const void *s, size_t size)
{
#if !defined(_WIN64)
    uint8_t b64_[8192];
    VkStructureType top_t = ((const VkBaseInStructure *)s)->sType;
    size_t top64 = vkb_x86_pack_stype(top_t, s, b64_, sizeof(b64_));
    if (top64) vkb_enc_raw(e, b64_, top64);
    else vkb_enc_raw(e, s, size);
    const VkBaseInStructure *b = next_known_out(((const VkBaseInStructure *)s)->pNext);
    while (b) {
        size_t sz64 = vkb_x86_pack_stype(b->sType, b, b64_, sizeof(b64_));
        vkb_enc_u32(e, (uint32_t)b->sType);
        if (sz64) vkb_enc_raw(e, b64_, sz64);
        else vkb_enc_raw(e, b, vkb_struct_size(b->sType));
        for (size_t i = 0; i < N_OUT_ARRAYS; i++)
            if (out_arrays[i].t == b->sType) vkb_enc_u8(e, !out_arrays[i].empty && rdp(b, out_arrays[i].ptr_off) != NULL);
        b = next_known_out(b->pNext);
    }
    vkb_enc_u32(e, VKB_CHAIN_END);
#else
    vkb_enc_raw(e, s, size);
    const VkBaseInStructure *b = next_known_out(((const VkBaseInStructure *)s)->pNext);
    while (b) {
        size_t sz = vkb_struct_size(b->sType);
        vkb_enc_u32(e, (uint32_t)b->sType);
        vkb_enc_raw(e, b, sz);
        for (size_t i = 0; i < N_OUT_ARRAYS; i++)
            if (out_arrays[i].t == b->sType) vkb_enc_u8(e, !out_arrays[i].empty && rdp(b, out_arrays[i].ptr_off) != NULL);
        b = next_known_out(b->pNext);
    }
    vkb_enc_u32(e, VKB_CHAIN_END);
#endif
}'''
assert old_enc_tpl in wire_c, "old_enc_tpl not found"
wire_c = wire_c.replace(old_enc_tpl, new_enc_tpl, 1)

old_dec_out = '''void vkb_dec_out_struct(vkb_dec *d, void *dst, size_t size)
{
    VkBaseOutStructure *top = dst;
    VkBaseOutStructure *keep = top->pNext;
    vkb_dec_raw_into(d, dst, size);
    top->pNext = keep;
    VkBaseOutStructure *app = (VkBaseOutStructure *)next_known_out(keep);
    for (;;) {
        uint32_t t = vkb_dec_u32(d);
        if (d->err || t == VKB_CHAIN_END) break;
        size_t sz = vkb_struct_size((VkStructureType)t);
        const uint8_t *src = vkb_dec_raw_view(d, sz);
        if (!src || !sz) {
            d->err = 1;
            break;
        }
        if (!app || (uint32_t)app->sType != t) {
            /* The server answered for a structure we did not send: protocol mismatch. */
            d->err = 1;
            break;
        }
        /* The caller's own pointers and array capacities survive the copy. */
        VkBaseOutStructure *keep_next = app->pNext;
        void *app_arr[4] = {0};
        uint32_t cap[4] = {0};
        int na = 0;
        for (size_t i = 0; i < N_OUT_ARRAYS && na < 4; i++) {
            if (out_arrays[i].t != (VkStructureType)t) continue;
            app_arr[na] = rdp(app, out_arrays[i].ptr_off);
            cap[na] = rd32(app, out_arrays[i].count_off);
            na++;
        }
        memcpy(app, src, sz);'''
new_dec_out = '''void vkb_dec_out_struct(vkb_dec *d, void *dst, size_t size)
{
    VkBaseOutStructure *top = dst;
    VkBaseOutStructure *keep = top->pNext;
#if !defined(_WIN64)
    VkStructureType top_t = top->sType;
    size_t top64 = vkb_x86_size64(top_t);
    if (top64) {
        const uint8_t *tsrc = vkb_dec_raw_view(d, top64);
        if (tsrc) vkb_x86_unpack_stype(top_t, tsrc, dst);
        else d->err = 1;
    } else {
        vkb_dec_raw_into(d, dst, size);
    }
#else
    vkb_dec_raw_into(d, dst, size);
#endif
    top->pNext = keep;
    VkBaseOutStructure *app = (VkBaseOutStructure *)next_known_out(keep);
    for (;;) {
        uint32_t t = vkb_dec_u32(d);
        if (d->err || t == VKB_CHAIN_END) break;
#if !defined(_WIN64)
        size_t sz = vkb_x86_size64((VkStructureType)t);
#else
        size_t sz = vkb_struct_size((VkStructureType)t);
#endif
        const uint8_t *src = vkb_dec_raw_view(d, sz);
        if (!src || !sz) {
            d->err = 1;
            break;
        }
        if (!app || (uint32_t)app->sType != t) {
            /* The server answered for a structure we did not send: protocol mismatch. */
            d->err = 1;
            break;
        }
        /* The caller's own pointers and array capacities survive the copy. */
        VkBaseOutStructure *keep_next = app->pNext;
        void *app_arr[4] = {0};
        uint32_t cap[4] = {0};
        int na = 0;
        for (size_t i = 0; i < N_OUT_ARRAYS && na < 4; i++) {
            if (out_arrays[i].t != (VkStructureType)t) continue;
            app_arr[na] = rdp(app, out_arrays[i].ptr_off);
            cap[na] = rd32(app, out_arrays[i].count_off);
            na++;
        }
#if !defined(_WIN64)
        vkb_x86_unpack_stype((VkStructureType)t, src, app);
#else
        memcpy(app, src, sz);
#endif'''
assert old_dec_out in wire_c, "old_dec_out not found"
wire_c = wire_c.replace(old_dec_out, new_dec_out, 1)
(SRC_ICD / "vkb_wire_x86.c").write_text(wire_c, encoding="utf-8")

# 7. Fix size_t* pDataSize in wire176.c for 32-bit x86!
w176 = (SRC_ICD / "wire176.c").read_text(encoding="utf-8")
old_pds = "        if (pDataSize) vkb_dec_raw_into(d, pDataSize, sizeof(*pDataSize)); else d->err = 1;"
new_pds = "        if (pDataSize) { uint64_t tmp_sz_ = 0; vkb_dec_raw_into(d, &tmp_sz_, sizeof(tmp_sz_)); *pDataSize = (size_t)tmp_sz_; } else d->err = 1;"
if old_pds in w176:
    (SRC_ICD / "wire176.c").write_text(w176.replace(old_pds, new_pds, 1), encoding="utf-8")
    print("Patched pDataSize (size_t*) in wire176.c!", flush=True)

print("GEN_X86_WIRE_OK", flush=True)
