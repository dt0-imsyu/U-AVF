"""Run the candidate's actual mode insertion and capacity checks on the build host.

Pass the build-vidpn720.py output directory and a native Windows C++ compiler.
Only the input mode table, scanout count and framebuffer size are simulated.
This does not exercise the Windows display stack or a live adapter.
"""

import argparse
from pathlib import Path
import subprocess

import pefile


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path)
parser.add_argument("compiler", type=Path)
args = parser.parse_args()
d = args.output.resolve()
cc = args.compiler.resolve()
text = (d / "viogpu_vidpn.cpp").read_text()
section = text[
    text.index("    int count = AddEdidModes();") : text.index("// The host encodes")
].strip()
checks = text[
    text.index("BOOLEAN VioGpuVidPN::ModeFits") : text.index(
        "void VioGpuVidPN::FixEdid"
    )
]
pre = r"""
#include <cassert>
#include <cstddef>
#include <cstdio>
#include <cstdint>
using USHORT = uint16_t; using UINT = unsigned; using ULONG=unsigned;
using BOOLEAN=bool; using SIZE_T=size_t;
#define FALSE false
#define TRUE true
#define DbgPrint(...)
#define RTL_NUMBER_OF(x) (sizeof(x)/sizeof((x)[0]))
#define VIOGPU_MAX_MODE_W 5120
#define VIOGPU_MAX_MODE_H 2880
#define MIN_WIDTH_SIZE 640
#define MIN_HEIGHT_SIZE 480
struct Mode { USHORT XResolution, YResolution; };
struct Segment { size_t bytes=0; size_t GetSize(){return bytes;} };
struct Adapter { unsigned m_u32NumScanouts=1; Segment frameSegment; };
namespace uavf_qa_native {
constexpr USHORT NativeHeight=1200, NativeWidth=1920;
bool qualifiedTiming(bool timing){return timing;}
}
struct VioGpuVidPN {
  Mode gpu_disp_modes[64]{};
  unsigned guard=0x13579;
  Adapter adapter;
  Adapter *m_pAdapter=&adapter;
  int initial=0;
  int AddEdidModes(){return initial;}
  BOOLEAN ModeFits(ULONG,ULONG);
  BOOLEAN UpdateModes(USHORT,USHORT,int&);
  int run(bool nativeTiming) {
"""
post = r"""
int main(){
 VioGpuVidPN v;
 int n=v.run(false);
#ifdef UAVF_ACPI_BUS
 assert(n==1 && v.gpu_disp_modes[0].XResolution==1280 && v.gpu_disp_modes[0].YResolution==720);
 v.initial=1;assert(v.run(false)==1);
 v.initial=0;
 v.adapter.frameSegment.bytes=1280*720*4-1;assert(v.run(false)==0);
 v.adapter.frameSegment.bytes=1280*720*4;assert(v.run(false)==1);
 v.adapter.frameSegment.bytes=0;v.adapter.m_u32NumScanouts=2;assert(v.run(true)==0);
 v.adapter.m_u32NumScanouts=1;
 v.gpu_disp_modes[0]={1920,1200}; v.initial=1;
 assert(v.run(true)==3 && v.gpu_disp_modes[0].XResolution==1920 &&
 v.gpu_disp_modes[1].XResolution==1200 && v.gpu_disp_modes[1].YResolution==1920 &&
 v.gpu_disp_modes[2].XResolution==1280 && v.gpu_disp_modes[2].YResolution==720);
 v.gpu_disp_modes[1]={};v.gpu_disp_modes[2]={};v.initial=63;
 assert(v.run(true)==64 && v.gpu_disp_modes[63].XResolution==1200 && v.guard==0x13579);
 v.gpu_disp_modes[63]={};v.initial=64;
 assert(v.run(false)==64 && v.guard==0x13579);
 puts("PASS no EDID, existing 720p, segment boundary, multiple outputs, native + portrait, 63/64 and 64/64");
#else
 assert(n==0);puts("PASS non-QA profile unchanged");
#endif
}
"""
src = d / "test.cpp"
src.write_text(pre + section + "\n};\n" + checks + post)
for profile, flags in [
    (
        "qa",
        [
            "-DUAVF_ACPI_BUS",
            "-DUAVF_QA_NATIVE_PREF_1920X1200",
            "-DUAVF_QA_NATIVE_ROTATION",
        ],
    ),
    ("generic", []),
]:
    exe = d / (profile + ".exe")
    subprocess.run(
        [cc, "-std=c++17", "-static", *flags, str(src), "-o", str(exe)], check=True
    )
    subprocess.run([exe], check=True)


def inspect(p):
    pe = pefile.PE(str(p))
    if pe.FILE_HEADER.Machine != 0xAA64 or pe.OPTIONAL_HEADER.Subsystem != 1:
        raise ValueError(f"{p}: expected native ARM64")
    if not pe.DIRECTORY_ENTRY_LOAD_CONFIG.struct.GuardFlags & 0x100:
        raise ValueError(f"{p}: no CFG instrumentation")
    return {
        (lib.dll, fn.name, fn.ordinal)
        for lib in pe.DIRECTORY_ENTRY_IMPORT
        for fn in lib.imports
    }


if inspect(d / "vidpn720.sys") != inspect(d / "control.sys"):
    raise ValueError("KMD imports changed")
print("PASS ARM64, native subsystem, CFG, identical imports")
