#!/bin/bash
# Show what the compiler actually produces for one DEBUG() call site.
set -u
WS=/var/tmp/uavf-compat125-build-D
cd "$WS" || exit 1
DIR=$WS/Build/Compat125Windows/RELEASE_GCC5/AARCH64/ArmVirtPkg/Library/ArmVirtMemoryInitPeiLib/ArmVirtMemoryInitPeiLib
aarch64-linux-gnu-gcc \
  -E \
  -g -Os -fshort-wchar -fno-builtin -fno-strict-aliasing -Wall -Werror \
  -include AutoGen.h -fno-common -fstack-protector -ffunction-sections -fdata-sections \
  -mlittle-endian -fno-short-enums -funsigned-char \
  -ffile-prefix-map=$WS=. \
  -D DISABLE_NEW_DEPRECATED_INTERFACES -DDISABLE_NEW_DEPRECATED_INTERFACES \
  -fno-stack-protector -mstrict-align -mgeneral-regs-only -fno-jump-tables \
  -I$DIR -I$DIR/DEBUG -I$WS/ArmVirtPkg/Library/ArmVirtMemoryInitPeiLib \
  -I$WS/MdePkg -I$WS/MdePkg/Include -I$WS/MdePkg/Include/AArch64 \
  -I$WS/MdeModulePkg -I$WS/MdeModulePkg/Include \
  -I$WS/EmbeddedPkg -I$WS/EmbeddedPkg/Include \
  -I$WS/ArmPkg -I$WS/ArmPkg/Include \
  -I$WS/ArmPlatformPkg -I$WS/ArmPlatformPkg/Include \
  -I$WS/ArmVirtPkg -I$WS/ArmVirtPkg/Include \
  $WS/ArmVirtPkg/Library/ArmVirtMemoryInitPeiLib/ArmVirtMemoryInitPeiLib.c \
  -o /var/tmp/meminit-pei.i 2>/var/tmp/meminit-pei.err
echo "RC=$?"
echo "--- MEM_AUDIT occurrences in preprocessed output:"
grep -c 'MEM_AUDIT' /var/tmp/meminit-pei.i || true
echo "--- DEBUG macro expansion around MEM_AUDIT:"
grep -o 'do { if (FALSE) {[^}]*}' /var/tmp/meminit-pei.i | head -3 || true
echo "--- errors:"
head -5 /var/tmp/meminit-pei.err || true
