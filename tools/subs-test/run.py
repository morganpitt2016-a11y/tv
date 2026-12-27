"""Measures Morgan's Subtitles offline: the same steps as LiveSubtitles.kt, on recorded speech with known words, with and
without background sound. Prints the share of words got wrong (lower is better) for each way of doing it."""
import json, re, sys, time, glob, io, random, urllib.request, numpy as np, soundfile as sf, soxr, sherpa_onnx as so
RATE = 16000
random.seed(7); rng = np.random.default_rng(7)

def clips():
    out = []
    for off in range(150, 11500, 1150):
        u = f"https://datasets-server.huggingface.co/rows?dataset=ylacombe%2Fexpresso&config=read&split=train&offset={off}&length=9"
        for a in range(5):
            try: rows = json.load(urllib.request.urlopen(u, timeout=60))["rows"]; break
            except Exception as e: print("retry", e, file=sys.stderr); time.sleep(5)
        else: continue
        for r in rows:
            r = r["row"]
            if r["style"] in ("singing", "whisper", "longform"): continue
            x, sr = sf.read(io.BytesIO(urllib.request.urlopen(r["audio"][0]["src"], timeout=60).read()), dtype="float32")
            if x.ndim > 1: x = x.mean(1)
            assert sr == 48000, sr
            out.append((x, re.sub(r"[*<>\[\]]", "", r["text"])))
    random.shuffle(out); return out

def scene(cl):
    parts, words = [], []
    for x, t in cl:
        parts += [x, np.zeros(int(48000 * random.choice([.08, .15, .3, .6, 1.2, 2.5])), "float32")]; words.append(t)
    return np.concatenate(parts), " ".join(words)

def background(n):
    fs = [f for f in glob.glob("ESC-50-master/audio/*.wav") if int(f.rsplit("-", 1)[1][:-4]) in (0, 10, 11, 16, 19, 22, 26, 40, 42, 43, 44, 45, 47)]
    fs.sort(); random.shuffle(fs); out, k = [], 0
    while sum(map(len, out)) < n:
        x, sr = sf.read(fs[k % len(fs)], dtype="float32"); k += 1
        x = soxr.resample(x, sr, 48000); out.append(x / (np.sqrt((x ** 2).mean()) + 1e-6))
    return np.concatenate(out)[:n]

def highpass(x, f=80.0):
    from scipy.signal import lfilter
    w = 2 * np.pi * f / RATE; al = np.sin(w) / (2 * .7071); c = np.cos(w); a0 = 1 + al
    return lfilter([(1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0], [1, -2 * c / a0, (1 - al) / a0], x).astype("float32")

def model(name, threads=1):
    if name.startswith("moonshine"):
        d = "sherpa-onnx-moonshine-base-en-quantized-2026-02-27"
        return so.OfflineRecognizer.from_moonshine_v2(encoder=f"{d}/encoder_model.ort", decoder=f"{d}/decoder_model_merged.ort", tokens=f"{d}/tokens.txt", num_threads=threads)
    d = "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8"
    return so.OfflineRecognizer.from_nemo_ctc(model=f"{d}/model.int8.onnx", tokens=f"{d}/tokens.txt", num_threads=threads)

PHANTOM = {"you","so","right","um","uh","hmm","thank you","thanks","oh","ah","okay","the","i"}
def run(x48, rec, aa=False, nolap=False, norm=False, smart=False, maxsp=8.0, thr=.5, limit=5.5):
    x = soxr.resample(x48, 48000, RATE) if aa else x48[::3].copy()      # today: every third sample, nothing filtered out first
    x = highpass(x.astype("float32"))
    c = so.VadModelConfig(); c.silero_vad.model = "silero_vad.onnx"; c.silero_vad.threshold = thr
    c.silero_vad.min_silence_duration = .25; c.silero_vad.min_speech_duration = .25; c.silero_vad.max_speech_duration = maxsp; c.sample_rate = RATE
    vad = so.VoiceActivityDetector(c, buffer_size_in_seconds=60)
    segs = []; pad = RATE // 4; text = []; spent = 0.0; prevE = 0
    for i in range(0, len(x) - 512, 512):
        vad.accept_waveform(x[i:i + 512])
        while not vad.empty(): segs.append((vad.front.start, vad.front.start + len(vad.front.samples))); vad.pop()
    vad.flush()
    while not vad.empty(): segs.append((vad.front.start, vad.front.start + len(vad.front.samples))); vad.pop()
    groups = []
    for s, e in segs:
        if groups and s - groups[-1][1] < RATE * 7 // 10 and (smart or e - groups[-1][0] < RATE * 12): groups[-1][1] = e
        else: groups.append([s, e])
    if smart:                                   # too long: cut at the quietest moment, not wherever the clock runs out
        cut = []
        for s, e in groups:
            while e - s > 12 * RATE:
                lo, hi = s + 5 * RATE, s + 12 * RATE; w = RATE // 5
                p = np.convolve(x[lo:hi] ** 2, np.ones(w) / w, "valid")[::160]; k = lo + int(p.argmin()) * 160 + w // 2
                cut.append([s, k]); s = k
            cut.append([s, e])
        groups = cut
    for j, (s, e) in enumerate(groups):
        a, b = s - pad, e + pad
        if nolap:
            nxt = groups[j + 1][0] if j + 1 < len(groups) else len(x)
            a = max(a, prevE, 0); b = min(b, max(e, (e + nxt) // 2)); prevE = b
        clip = x[max(a, 0):min(b, len(x))]
        if len(clip) < RATE // 5: continue
        if norm: clip = clip * min(.1 / (np.sqrt((clip ** 2).mean()) + 1e-6), .95 / (np.abs(clip).max() + 1e-6))
        t0 = time.time(); st = rec.create_stream(); st.accept_waveform(RATE, clip); rec.decode_stream(st); spent += time.time() - t0
        t = " ".join(st.result.text.split()); w = t.split(); ms = (e - s) * 1000 / RATE
        if not w or (ms < 1600 and t.lower().strip(".,!? ") in PHANTOM): continue
        if len(w) > 3 and len(w) * 1000 / ms > limit: continue
        text.append(t)
    return " ".join(text), spent / (len(x) / RATE)

def words(t): return re.sub(r"[^a-z0-9' ]", " ", t.lower().replace("’", "'").replace("-", " ")).split()
def wer(ref, hyp):
    r, h = words(ref), words(hyp); d = np.arange(len(h) + 1)
    ha = np.array(h)
    for i, w in enumerate(r, 1):
        sub = d[:-1] + (ha != w); n = np.empty_like(d); n[0] = i; m = np.minimum(sub, d[1:] + 1)
        for j in range(1, len(d)): n[j] = min(m[j - 1], n[j - 1] + 1)
        d = n
    return d[-1], len(r)

V = {
 "now":              ("moonshine", {}),
 "+filter":          ("moonshine", dict(aa=True)),
 "+filter,joins":    ("moonshine", dict(aa=True, nolap=True)),
 "+filter,joins,level": ("moonshine", dict(aa=True, nolap=True, norm=True)),
 "+filter,joins,quietcut": ("moonshine", dict(aa=True, nolap=True, smart=True, maxsp=20.0)),
 "+filter,joins,quietcut,level,fast": ("moonshine", dict(aa=True, nolap=True, smart=True, maxsp=20.0, norm=True, limit=8)),
 "+filter,joins,fast": ("moonshine", dict(aa=True, nolap=True, limit=8)),
 "parakeet now":     ("parakeet", {}),
 "parakeet +filter,joins": ("parakeet", dict(aa=True, nolap=True)),
 "parakeet +filter,joins,fast": ("parakeet", dict(aa=True, nolap=True, limit=8)),
 "parakeet +filter,joins,quietcut,fast": ("parakeet", dict(aa=True, nolap=True, smart=True, maxsp=20.0, limit=8)),
 "parakeet +all": ("parakeet", dict(aa=True, nolap=True, smart=True, maxsp=20.0, norm=True, limit=8)),
}
def job(a):
    name, scenes = a; m, o = V[name]; rec = model(m); res = {}
    for cond, sc in scenes.items():
        e = n = 0; rt = []
        for x, ref in sc:
            h, t = run(x, rec, **o); de, dn = wer(ref, h); e += de; n += dn; rt.append(t)
        res[cond] = (100 * e / n, float(np.mean(rt)), h[:220])
    return name, res

if __name__ == "__main__":
    from multiprocessing import get_context
    cl = clips(); print(len(cl), "clips,", round(sum(len(x) for x, _ in cl) / 48000), "s of speech")
    k = len(cl) // 3; base = [scene(cl[i * k:(i + 1) * k]) for i in range(3)]; scenes = {"clean": base}
    for snr in (10, 3):
        o = []
        for x, t in base:
            p = np.sqrt((x[np.abs(x) > .005] ** 2).mean()); y = x + background(len(x)) * p / 10 ** (snr / 20); o.append((y / max(1, np.abs(y).max()), t))
        scenes[f"{snr}dB"] = o
    with get_context("spawn").Pool(4) as p:
        out = dict(p.imap_unordered(job, [(n, scenes) for n in V]))
    lines = ["| way | " + " | ".join(f"{c} wrong" for c in scenes) + " | time per second of sound |", "|---" * (len(scenes) + 2) + "|"]
    for n in V: lines.append(f"| {n} | " + " | ".join(f"{out[n][c][0]:.1f}%" for c in scenes) + f" | {np.mean([out[n][c][1] for c in scenes]):.3f} |")
    print("RESULT\n" + "\n".join(lines))
    for n in ("now", "parakeet +filter,joins,fast"): print("SAMPLE", n, "::", out[n]["10dB"][2])
