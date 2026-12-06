#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
set -eu

export DISPLAY=:98 HOME=/tmp VK_DRIVER_FILES=/malibridge.json
export VKBRIDGE_AVF_X11_OUTPUT=1
exec /vulkan-xcb 1920 1200 60
