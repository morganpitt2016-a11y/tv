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
# Is someone using the TV? A press newer than our own last one, within ten minutes, is theirs. (A test once skipped about in
# a film they had just opened: "a film is open" doesn't say whose.) Checked before every press.
TV_MARK=${TMPDIR:-/tmp}/tv-our-last-press
tv_mine() { local age ours; age=$(adbt shell dumpsys input | grep -o 'KeyEvent.*age=[0-9]*ms' | grep -o '[0-9]*ms' | tr -d 'ms' | sort -n | head -1); [ -n "$age" ] || return 0
  ours=$(cat "$TV_MARK" 2>/dev/null || echo 0)
  python3 -Ic 'import sys,time; pressed=time.time()-int(sys.argv[1])/1000; sys.exit(1 if pressed>float(sys.argv[2])+1.5 and int(sys.argv[1])<600000 else 0)' "$age" "$ours" && return 0
  echo "STOP: someone pressed the remote $((age/1000)) s ago. Ask before touching the TV (then: tv_taken)"; return 1; }
_mark() { python3 -Ic 'import time; print(time.time())' > "$TV_MARK"; }
# They've said the TV is ours: what was pressed before now doesn't count.
tv_taken() { _mark; }
# Our own player has no media session, so it is recognised by its screen.
tv_free() { tv_on || return 1; tv_mine || return 1; case "$(where)" in *PlayerActivity*|*LiveGuideActivity*|*RingActivity*) echo "STOP: $(where) is open"; return 1;; esac; [ "$(adbt shell dumpsys media_session | grep -c 'state=PLAYING')" = 0 ] || { echo "STOP: something is playing"; return 1; }; }
tv_install() { tv_free || return 1; adbt install -r "$1" | tail -1; adbt shell dumpsys package $TV_APP | grep -m1 versionName; sleep 4; adbt shell input keyevent 3; _mark; }

where() { adbt shell dumpsys activity activities | grep -m1 topResumed | sed 's/.*u0 //; s/ .*//'; }
key() { tv_on || return 1; local k; for k in "$@"; do tv_mine || return 1; adbt shell input keyevent "$k"; _mark; sleep 0.35; done; }
# burst <key> <times>: all at once, for skipping far in a film (10 s a press). Never `adbt shell input` directly.
burst() { tv_on && tv_mine || return 1; adbt shell input keyevent $(printf " $1%.0s" $(seq 1 "$2")); _mark; }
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
