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
    T = "sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8"; BIG = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8"
    if n == "parakeet" or n == "moonshine": return _m(n)
    d = BIG if n.startswith("big") else T
    k = dict(decoding_method="modified_beam_search", max_active_paths=int(n.split("beam")[1])) if "beam" in n else {}
    return so.OfflineRecognizer.from_transducer(encoder=f"{d}/encoder.int8.onnx", decoder=f"{d}/decoder.int8.onnx", joiner=f"{d}/joiner.int8.onnx", tokens=f"{d}/tokens.txt", num_threads=1, model_type="nemo_transducer", **k)
B = dict(aa=True, nolap=True, limit=8); S5 = dict(B, cap=5, maxsp=5.0)
S8 = dict(B, cap=8)
V = {"now on TV": ("tdt", S5, "centre"), "centre only 5s": ("tdt", S5, "centreonly"), "centre only 8s": ("tdt", S8, "centreonly"),
     "beam4 5s": ("tdt beam4", S5, "centre"), "beam4 centre only 8s": ("tdt beam4", S8, "centreonly"),
     "quieter x0.3": ("tdt", dict(S5, gain=.3), "centreonly"), "quieter x0.05": ("tdt", dict(S5, gain=.05), "centreonly"), "louder x3": ("tdt", dict(S5, gain=3.0), "centreonly"),
     "BIG 0.6b 5s": ("big", S5, "centreonly"), "BIG 0.6b 12s": ("big", B, "centreonly")}
F = {"steel": ("tos.ac3", "tos.srt"), "sintel": ("sintel.flac", "sintel.srt")}
def job(a):
    n, X = a; m, o, mix = V[n]
    try: return go(n, X, m, o)
    except Exception as e: print("FAILED", n, repr(e)[:300], flush=True); return n, None
def go(n, X, m, o):
    o = dict(o); g = o.pop("gain", 1.0); r = model(m); out = {}
    for f, (x, ref) in X.items():
        h, t = run.run(x * g, r, **o); e, k = run.wer(ref, h); out[f] = (e, k, t, h)
    return n, out
if __name__ == "__main__":
    A = {mix: {f: (film(a, mix), srt(s)) for f, (a, s) in F.items()} for mix in ("centre", "all", "centreonly")}
    with get_context("spawn").Pool(4) as p: R = dict(p.imap_unordered(job, [(n, A[V[n][2]]) for n in V]))
    print("FILM | way | steel wrong | sintel wrong | both | time per second")
    for n in V:
        r = R[n]
        if not r: continue
        print(f"FILM | {n} | " + " | ".join(f"{100*r[f][0]/r[f][1]:.0f}%" for f in F) + f" | {100*sum(r[f][0] for f in F)/sum(r[f][1] for f in F):.1f}% | {np.mean([r[f][2] for f in F]):.3f} | words " + "/".join(str(len(r[f][3].split())) for f in F))
    print("TEXT real ::", A["centre"]["steel"][1][600:1500])
    for n in ("now on TV", "centre only 8s", "beam4 centre only 8s", "BIG 0.6b 12s"):
        if R[n]: print("TEXT", n, "::", R[n]["steel"][3][600:1500])
