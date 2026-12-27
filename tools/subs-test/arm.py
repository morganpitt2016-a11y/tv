"""Does the TV's kind of chip (32-bit ARM) write the same words as a computer? Same clips, same app version, both ways."""
import sys, os, re, subprocess, glob, numpy as np, soundfile as sf, soxr, concurrent.futures as cf
sys.path.insert(0, "tools/subs-test"); import run
cl = run.clips()[:16]; x, ref = run.scene(cl)
p = np.sqrt((x[np.abs(x) > .005] ** 2).mean()); y = x + run.background(len(x)) * p / 10 ** .5; x = y / max(1, np.abs(y).max())
x = run.highpass(soxr.resample(x, 48000, 16000).astype("float32"))
import sherpa_onnx as so
c = so.VadModelConfig(); c.silero_vad.model = "silero_vad.onnx"; c.silero_vad.min_silence_duration = .25; c.silero_vad.max_speech_duration = 5; c.sample_rate = 16000
v = so.VoiceActivityDetector(c, buffer_size_in_seconds=60); seg = []
for i in range(0, len(x) - 512, 512): v.accept_waveform(x[i:i + 512])
v.flush()
while not v.empty(): seg.append((v.front.start, v.front.start + len(v.front.samples))); v.pop()
os.makedirs("w", exist_ok=True); prev = 0; W = []
for i, (s, e) in enumerate(seg):
    a = max(s - 4000, prev, 0); b = min(e + 4000, len(x)); prev = b; f = f"w/{i:03d}.wav"; sf.write(f, x[a:b], 16000, subtype="PCM_16"); W.append(f)
print(len(W), "clips,", round(len(x) / 16000), "s")
P = "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8"; M = "sherpa-onnx-moonshine-base-en-quantized-2026-02-27"
arg = {"parakeet": [f"--nemo-ctc-model={P}/model.int8.onnx", f"--tokens={P}/tokens.txt"],
       "moonshine": [f"--moonshine-encoder={M}/encoder_model.ort", f"--moonshine-merged-decoder={M}/decoder_model_merged.ort", f"--tokens={M}/tokens.txt"]}
def go(arch, m, files):
    d = glob.glob(f"{arch}/sherpa-onnx-*/")[0]; exe = f"{d}bin/sherpa-onnx-offline"
    cmd = ([] if arch == "x64" else ["qemu-arm-static", "-L", "/usr/arm-linux-gnueabihf", "-E", f"LD_LIBRARY_PATH={d}lib"]) + [exe, "--num-threads=1"] + arg[m] + files
    r = subprocess.run(cmd, capture_output=True, text=True, env=dict(os.environ, LD_LIBRARY_PATH=f"{d}lib") if arch == "x64" else None)
    t = re.findall(r'"text": "(.*?)", "', r.stdout + r.stderr)
    if len(t) != len(files): print(arch, m, "got", len(t), "of", len(files), (r.stdout + r.stderr)[-700:])
    return t
with cf.ThreadPoolExecutor(4) as ex:
    J = {(a, m): [ex.submit(go, a, m, W[k::2]) for k in range(2)] for m in arg for a in ("x64", "arm")}
    T = {}
    for k, fs in J.items():
        o = [""] * len(W)
        for n, f in enumerate(fs):
            for i, t in zip(range(n, len(W), 2), f.result()): o[i] = t.strip()
        T[k] = o
for k, o in T.items():
    e, n = run.wer(ref, " ".join(o)); print("ARM", *k, f"{100 * e / n:.1f}% wrong")
for m in arg:
    d = [(a, b) for a, b in zip(T["x64", m], T["arm", m]) if a != b]; print("DIFF", m, len(d), "of", len(W), "clips differ")
    for a, b in d[:7]: print("   computer:", a, "\n   TV chip: ", b)
