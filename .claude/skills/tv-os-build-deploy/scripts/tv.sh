# Helpers for driving the TV from the Mac. zsh:  source tv.sh
# Uses the only connected device, or set TV_ADDR=<ip:port>. Never commit an address: this repo is public.
TV_APP=com.morgan.minimallauncher
ADB=${ADB:-$(command -v adb || echo ~/Library/Android/sdk/platform-tools/adb)}
SHOTS=${SHOTS:-${TMPDIR:-/tmp}/tvshots}; mkdir -p "$SHOTS"
# One TV often shows up twice (by address and by name): the serial number tells them apart.
if [ -z "$TV_ADDR" ]; then
  _seen=""; _n=0
  for _d in $("$ADB" devices | awk '$2=="device"{print $1}'); do
    _s=$("$ADB" -s "$_d" shell getprop ro.serialno </dev/null | tr -d '\r'); case "$_seen" in *"|$_s|"*) continue;; esac
    _seen="$_seen|$_s|"; _n=$((_n+1)); TV_ADDR=$_d
  done
  [ $_n = 0 ] && echo "No TV connected (adb connect <ip:port>)"
  [ $_n -gt 1 ] && { echo "$_n different devices: set TV_ADDR to the one you want"; TV_ADDR=""; }
fi
adbt() { [ -n "$TV_ADDR" ] || { echo "no TV"; return 1; }; "$ADB" -s "$TV_ADDR" "$@" </dev/null; }

# Awake and the chosen HDMI input: a key press would otherwise wake it, or pull the TV off whatever is on.
tv_on() { [ "$(adbt shell 'dumpsys hdmi_control 2>/dev/null | grep -c "isActiveSource(): true"; dumpsys power | grep -c "mWakefulness=Awake"' | tr -d '\r\n')" = 11 ] || { echo "STOP: no TV, or it is asleep or on another input"; return 1; }; }
# Our own player has no media session, so it is recognised by its screen.
tv_free() { tv_on || return 1; case "$(where)" in *PlayerActivity*|*LiveGuideActivity*|*RingActivity*) echo "STOP: $(where) is open"; return 1;; esac; [ "$(adbt shell dumpsys media_session | grep -c 'state=PLAYING')" = 0 ] || { echo "STOP: something is playing"; return 1; }; }
tv_install() { tv_free || return 1; adbt install -r "$1" | tail -1; adbt shell dumpsys package $TV_APP | grep -m1 versionName; sleep 4; adbt shell input keyevent 3; }

where() { adbt shell dumpsys activity activities | grep -m1 topResumed | sed 's/.*u0 //; s/ .*//'; }
key() { tv_on || return 1; local k; for k in "$@"; do adbt shell input keyevent "$k"; sleep 0.35; done; }
shot() { adbt exec-out screencap -p > "$SHOTS/$1.png" && [ -s "$SHOTS/$1.png" ] && echo "$SHOTS/$1.png ($(where))" || { rm -f "$SHOTS/$1.png"; echo "no screenshot"; return 1; }; }

# The highlighted item: its description, then the words in it.
foc() { adbt shell 'uiautomator dump /sdcard/u.xml >/dev/null 2>&1; cat /sdcard/u.xml; rm -f /sdcard/u.xml' | python3 -Ic '
import sys,xml.etree.ElementTree as E
x=sys.stdin.read(); i=x.find("<?xml")
if i<0: print("(no answer: the screen was still moving)"); sys.exit()
for n in E.fromstring(x[i:]).iter("node"):
    if n.get("focused")=="true":
        w=[m.get("text") for m in n.iter("node") if m.get("text")]
        print((n.get("content-desc") or "-")+" | "+", ".join(w)+" | "+n.get("bounds")); break
else: print("NOTHING HIGHLIGHTED")'; }
ok() { local f; f=$(foc); case "$(where)" in $TV_APP/*) ;; *) echo "STOP: $(where) is in front"; return 1;; esac
  case "$f" in *"$1"*) key 23;; *) echo "STOP: on $f, wanted $1"; return 1;; esac; }

# walk <key> <times>: press and report. A lost highlight is a bug; a stuck one is fine only at an edge.
walk() { local i f last=""; for ((i=1;i<=$2;i++)); do key "$1" || return 1; sleep 0.3; f=$(foc); [ "$f" = "$last" ] && echo "$i SAME  $f" || echo "$i $f"; last=$f; done; }
