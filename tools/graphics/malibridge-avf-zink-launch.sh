#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
set -eu

export VK_DRIVER_FILES=/malibridge.json VK_ICD_FILENAMES=/malibridge.json
export LIBGL_DRIVERS_PATH=/lib/dri MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink
export MESA_SHADER_CACHE_DISABLE=true
# The existing Mesa patch uses this flag for explicit transfer-buffer maps.
# The manifest selects MaliBridge as the only Vulkan ICD in this guest.
export MAVK_VSOCK=1
exec /zink-draw
