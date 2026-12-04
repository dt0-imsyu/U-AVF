#!/bin/sh
set -eu

export DISPLAY=:1 XAUTHORITY=/run/uavf-xvnc/Xauthority
export XDG_SESSION_TYPE=x11 XDG_CURRENT_DESKTOP=ubuntu:GNOME
export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/uavf-xvnc}"
export GNOME_SHELL_SESSION_MODE=ubuntu
umask 077
. /usr/local/sbin/uavf-llvmpipe-env.sh
if ! uavf_configure_llvmpipe /run/uavf-xvnc; then
    echo 'UAVF_SOFTWARE_FALLBACK=LLVMPIPE_ENVIRONMENT_FAILED' >&2
    uavf_configure_softpipe
fi
xauth -f "$XAUTHORITY" add "$DISPLAY" MIT-MAGIC-COOKIE-1 "$(mcookie)"

/usr/local/sbin/winavf-Xtigervnc "$DISPLAY" -auth "$XAUTHORITY" -geometry 1280x800 \
    -depth 24 -rendernode '' -rfbport 5901 -localhost -SecurityTypes None -nolisten tcp &
server=$!
trap 'kill "$server" 2>/dev/null || true' EXIT
trap 'exit 0' INT TERM
attempt=0
until timeout 2 xdpyinfo >/dev/null 2>&1; do
    kill -0 "$server"
    attempt=$((attempt + 1))
    [ "$attempt" -lt 25 ] || exit 1
    sleep 1
done
echo 'UAVF_SOFTWARE_XVNC=X11_READY' >&2

# GNOME activates services through the systemd user manager opened by PAM.
# Share its session bus and publish the virtual display to activated services.
attempt=0
until [ -S "$XDG_RUNTIME_DIR/bus" ]; do
    attempt=$((attempt + 1))
    if [ "$attempt" -ge 10 ]; then
        echo 'UAVF_SOFTWARE_XVNC=USER_BUS_UNAVAILABLE' >&2
        exit 1
    fi
    sleep 1
done
export DBUS_SESSION_BUS_ADDRESS="unix:path=$XDG_RUNTIME_DIR/bus"

if [ "${1:-}" = "--try-only" ]; then
    # Ubuntu 24.04.5 starts the installer as part of graphical-session.target.
    # Skip that unit in the temporary session while keeping the desktop shortcut.
    installer_unit="$XDG_RUNTIME_DIR/systemd/user/ubuntu-desktop-installer.service.d"
    mkdir -p "$installer_unit"
    printf '[Unit]\nConditionPathExists=!/run/uavf-xvnc-enabled\n' \
        > "$installer_unit/90-uavf-live.conf"
    systemctl --user daemon-reload

    # Older media may use an XDG autostart entry for the same application.
    live_autostart="${XDG_CONFIG_HOME:-$HOME/.config}/autostart"
    for entry in /etc/xdg/autostart/*.desktop; do
        [ -f "$entry" ] || continue
        if grep -Eq '^Exec=.*(ubuntu-desktop-bootstrap|ubuntu-desktop-installer)([[:space:]"]|$)' "$entry"; then
            mkdir -p "$live_autostart"
            printf '[Desktop Entry]\nType=Application\nName=Ubuntu installer\nHidden=true\n' \
                > "$live_autostart/${entry##*/}"
        fi
    done
fi

echo 'UAVF_SOFTWARE_XVNC=GNOME_SESSION_START' >&2
uavf_run_software_gnome
