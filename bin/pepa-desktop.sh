#!/bin/bash
# Agent Pepa Mobile live Ubuntu desktop: XFCE in TigerVNC (display :5) + noVNC, inside Pepa's Ubuntu on the phone.
# Both listen on 127.0.0.1 only. A random VNC password lives in /root/pepa/secrets and is handed only to Pepa's page.
# Blacklisting is off: noVNC retries and page reloads would otherwise lock the phone out (only 127.0.0.1 can connect, the password still applies).
# No systemd here: plain background processes. They stop when Pepa's bot goes to sleep (proot ends them).
# Usage: pepa-desktop.sh start|stop|status   (last line of output is JSON for pepa.py)
DISPLAY_NUM=5
VNC_PORT=$((5900 + DISPLAY_NUM))
WEB_PORT=6085
GEOMETRY="${PEPA_DESKTOP_GEOMETRY:-1280x720}"
ROOTP=/root/pepa
SECRETS="$ROOTP/secrets"; PWFILE="$SECRETS/vnc-password"; AUTHFILE="$SECRETS/vncpasswd"
STATE="$ROOTP/state"; LOG="$STATE/desktop.log"
XSTARTUP="$ROOTP/bin/pepa-xstartup"
WEBDIR="$ROOTP/novnc"   # noVNC's files (linked) + pepa-desk.html, Pepa's trackpad viewer
mkdir -p "$SECRETS" "$STATE"

ensure_password() {
  if [ ! -s "$PWFILE" ] || [ ! -s "$AUTHFILE" ]; then
    umask 077
    tr -dc 'A-Za-z0-9' </dev/urandom | head -c 8 >"$PWFILE"
    vncpasswd -f <"$PWFILE" >"$AUTHFILE"
  fi
}
port_open() { python3 -c "import socket,sys; s=socket.socket(); s.settimeout(0.4); sys.exit(s.connect_ex(('127.0.0.1', $1)))" 2>/dev/null; }
web_dir() {
  mkdir -p "$WEBDIR"
  for f in /usr/share/novnc/*; do [ -e "$WEBDIR/$(basename "$f")" ] || ln -s "$f" "$WEBDIR/"; done
}
vnc_running() { port_open "$VNC_PORT"; }
ws_running() { port_open "$WEB_PORT"; }

json_status() {
  local running=false url=""
  if vnc_running && ws_running; then
    running=true
    url="http://localhost:$WEB_PORT/pepa-desk.html?password=$(cat "$PWFILE")"
  fi
  printf '{"running": %s, "vnc": %s, "web": %s, "url": "%s", "display": ":%s", "geometry": "%s"}\n' \
    "$running" "$(vnc_running && echo true || echo false)" "$(ws_running && echo true || echo false)" "$url" "$DISPLAY_NUM" "$GEOMETRY"
}

case "$1" in
  start)
    ensure_password
    web_dir
    if ! vnc_running; then
      rm -f "/tmp/.X$DISPLAY_NUM-lock" "/tmp/.X11-unix/X$DISPLAY_NUM"
      setsid vncserver ":$DISPLAY_NUM" -localhost yes -geometry "$GEOMETRY" -depth 24 \
        -SecurityTypes VncAuth -rfbauth "$AUTHFILE" -BlacklistThreshold 1000000 -BlacklistTimeout 1 -xstartup "$XSTARTUP" >"$LOG" 2>&1 </dev/null
    fi
    if ! ws_running; then
      setsid nohup websockify --web "$WEBDIR" "127.0.0.1:$WEB_PORT" "127.0.0.1:$VNC_PORT" >>"$LOG" 2>&1 </dev/null &
    fi
    for i in $(seq 1 40); do vnc_running && ws_running && break; sleep 0.5; done
    json_status
    ;;
  stop)
    pkill -f "websockify --web .* 127.0.0.1:$WEB_PORT" 2>/dev/null
    vncserver -kill ":$DISPLAY_NUM" >/dev/null 2>&1
    pkill -f "Xtigervnc :$DISPLAY_NUM" 2>/dev/null
    sleep 1
    json_status
    ;;
  status|*)
    json_status
    ;;
esac
