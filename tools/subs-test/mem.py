"""Memory, loading time and speed of one speech model on its own: python mem.py moonshine|parakeet"""
import sys, time, resource, numpy as np, soundfile as sf, soxr, glob
def rss():
    return int(next(l for l in open("/proc/self/status") if l.startswith("VmRSS")).split()[1]) // 1024
def anon():
    return int(next(l for l in open("/proc/self/status") if l.startswith("RssAnon")).split()[1]) // 1024
sys.path.insert(0, "tools/subs-test"); import run
a, b = rss(), anon(); t = time.time(); rec = (__import__('film').model if sys.argv[1] == 'tdt' else (lambda n: run.model(n, 3)))(sys.argv[1]); load = time.time() - t; l, la = rss(), anon()
f = glob.glob("*/test_wavs/*.wav") + glob.glob("*/test_wavs/en.wav"); x, sr = sf.read(f[0], dtype="float32")
x = soxr.resample(x if x.ndim == 1 else x.mean(1), sr, 16000); x = np.tile(x, 20)
work = heard = 0
top = float(sys.argv[2]) if len(sys.argv) > 2 else 12; fixed = len(sys.argv) > 3 and sys.argv[3] == "fixed"
for i in range(40):
    n = int(16000 * (1.5 + (top - 1.5) * ((i * 7) % 11) / 10)); s = i * 9000 % (len(x) - n); c = x[s:s + n]
    if fixed: c = np.concatenate([c, np.zeros(int(16000 * top) - n, 'float32')])
    t = time.time(); st = rec.create_stream(); st.accept_waveform(16000, c); rec.decode_stream(st); work += time.time() - t; heard += n / 16000
peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss // 1024
print(f"MEM {' '.join(sys.argv[1:])}: loaded in {load:.2f}s, +{l-a} MB after loading (+{la-b} own), +{rss()-a} MB in use (+{anon()-b} own), +{peak-a} MB at most, {100*work/heard:.1f}% of real time")
