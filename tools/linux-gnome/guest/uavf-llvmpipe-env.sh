# Source this from a software-rendered session with a private runtime directory.
uavf_configure_llvmpipe() {
    local_runtime=$1
    features=$(awk '/^Features[[:space:]]*:/ {print; exit}' /proc/cpuinfo)
    if [ -z "$features" ]; then
        return 1
    fi
    # Keep the guest's ISA flags and omit the physical CPU model.
    LLVM_CPUINFO="$local_runtime/llvm.cpuinfo"
    MESA_SHADER_CACHE_DIR="$local_runtime/llvm-shader-cache"
    printf 'processor : 0\n%s\nCPU architecture : 8\n' "$features" > "$LLVM_CPUINFO" || return 1
    mkdir -p "$MESA_SHADER_CACHE_DIR" || return 1
    export LLVM_CPUINFO MESA_SHADER_CACHE_DIR
    export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe
}

uavf_configure_softpipe() {
    # Publish empty values to replace any LLVMpipe settings in the user bus.
    export LLVM_CPUINFO= MESA_SHADER_CACHE_DIR=
    export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=softpipe
}

uavf_run_software_gnome() {
    while :; do
        dbus-update-activation-environment --systemd DISPLAY XAUTHORITY \
            XDG_SESSION_TYPE XDG_CURRENT_DESKTOP GNOME_SHELL_SESSION_MODE \
            LIBGL_ALWAYS_SOFTWARE GALLIUM_DRIVER LLVM_CPUINFO MESA_SHADER_CACHE_DIR || return 1
        echo "UAVF_SOFTWARE_RENDERER=$GALLIUM_DRIVER" >&2
        if /usr/bin/gnome-session --session=ubuntu; then
            return 0
        fi
        if [ "$GALLIUM_DRIVER" = softpipe ]; then
            return 1
        fi
        echo 'UAVF_SOFTWARE_FALLBACK=GNOME_EXIT_FAILED' >&2
        uavf_configure_softpipe
    done
}
