"""Real films with 5.1 sound and official subtitles (Tears of Steel, Sintel - Blender Foundation, CC-BY)."""
import sys, re, subprocess, numpy as np, soundfile as sf
sys.path.insert(0, "tools/subs-test"); import run, sherpa_onnx as so
from multiprocessing import get_context
def srt(p):
    t = open(p, encoding="utf-8-sig", errors="replace").read().replace("\r", "")
    L = [l for l in t.split("\n") if l.strip() and "-->" not in l and not l.strip().isdigit()]
    return re.sub(r"<[^>]+>|\[[^\]]*\]|\([^)]*\)|♪", " ", " ".join(L))
def film(f, mix):
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", f, "-ar", "48000", "-c:a", "pcm_f32le", f + ".wav"], check=True)
    x, _ = sf.read(f + ".wav", dtype="float32")
    return {"centre": x[:, 2] * .85 + (x[:, 0] + x[:, 1]) * .075, "all": x.mean(1), "centreonly": x[:, 2]}[mix]
_m = run.model
def model(n):
    d = "sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8"
    if n == "tdt": return so.OfflineRecognizer.from_transducer(encoder=f"{d}/encoder.int8.onnx", decoder=f"{d}/decoder.int8.onnx", joiner=f"{d}/joiner.int8.onnx", tokens=f"{d}/tokens.txt", num_threads=1, model_type="nemo_transducer")
    return _m(n)
B = dict(aa=True, nolap=True, limit=8); S5 = dict(B, cap=5, maxsp=5.0)
V = {"old copy (1.414)": ("moonshine", {}, "centre"), "moonshine fixes": ("moonshine", B, "centre"),
     "now on TV: ctc 5s": ("parakeet", S5, "centre"), "ctc 5s quiet/20": ("parakeet", dict(S5, gain=.05), "centre"), "ctc 8s": ("parakeet", dict(B, cap=8), "centre"), "ctc 12s": ("parakeet", B, "centre"),
     "tdt 5s": ("tdt", S5, "centre"), "tdt 8s": ("tdt", dict(B, cap=8), "centre"), "tdt 12s": ("tdt", B, "centre"),
     "tdt 5s centre only": ("tdt", S5, "centreonly"), "tdt 5s all speakers": ("tdt", S5, "all")}
F = {"steel": ("tos.ac3", "tos.srt"), "sintel": ("sintel.flac", "sintel.srt")}
def job(a):
    n, X = a; m, o, mix = V[n]; o = dict(o); g = o.pop("gain", 1.0); r = model(m); out = {}
    for f, (x, ref) in X.items():
        h, t = run.run(x * g, r, **o); e, k = run.wer(ref, h); out[f] = (e, k, t, h)
    return n, out
if __name__ == "__main__":
    A = {mix: {f: (film(a, mix), srt(s)) for f, (a, s) in F.items()} for mix in ("centre", "all", "centreonly")}
    with get_context("spawn").Pool(4) as p: R = dict(p.imap_unordered(job, [(n, A[V[n][2]]) for n in V]))
    print("FILM | way | steel wrong | sintel wrong | both | time per second")
    for n in V:
        r = R[n]; print(f"FILM | {n} | " + " | ".join(f"{100*r[f][0]/r[f][1]:.0f}%" for f in F) + f" | {100*sum(r[f][0] for f in F)/sum(r[f][1] for f in F):.1f}% | {np.mean([r[f][2] for f in F]):.3f}")
    print("TEXT real ::", A["centre"]["steel"][1][:900])
    for n in ("old copy (1.414)", "now on TV: ctc 5s", "tdt 5s"): print("TEXT", n, "::", R[n]["steel"][3][:900])
