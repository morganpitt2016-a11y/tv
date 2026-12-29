"""Which voice is speaking, and what sounds are in a film: measures the add-ons for Morgan's Subtitles.
Writes everything it heard to out/ so the rules can be tuned without running it again."""
import sys, io, json, time, os, glob, random, urllib.request, numpy as np, soundfile as sf, soxr, sherpa_onnx as so
sys.path.insert(0, "tools/subs-test"); import run, film
from concurrent.futures import ThreadPoolExecutor
from multiprocessing import get_context
R = 16000; os.makedirs("out", exist_ok=True); random.seed(5)
EMB = ["3dspeaker_speech_campplus_sv_en_voxceleb_16k", "wespeaker_en_voxceleb_resnet34_LM", "wespeaker_en_voxceleb_CAM++_LM", "nemo_en_titanet_small"]
CED = ["tiny", "mini"]
def rows(ds, cfg, split, off, n):
    u = f"https://datasets-server.huggingface.co/rows?dataset={ds.replace('/', '%2F')}&config={cfg}&split={split}&offset={off}&length={n}"
    for a in range(5):
        try: return [r["row"] for r in json.load(urllib.request.urlopen(u, timeout=60))["rows"]]
        except Exception as e: print("retry", off, repr(e)[:80], file=sys.stderr); time.sleep(4)
    return []
def clip(r):
    x, sr = sf.read(io.BytesIO(urllib.request.urlopen(r["audio"][0]["src"], timeout=60).read()), dtype="float32")
    if x.ndim > 1: x = x.mean(1)
    return soxr.resample(x, sr, R).astype("float32"), str(r["speaker_id"])
def people(kind):
    if kind == "acted": rs = [r for o in range(100, 11500, 700) for r in rows("ylacombe/expresso", "read", "train", o, 6) if r["style"] not in ("singing", "longform")]
    else: rs = [r for o in range(20, 2600, 230) for r in rows("openslr/librispeech_asr", "clean", "test", o, 6)]
    with ThreadPoolExecutor(8) as ex: return list(ex.map(clip, rs))
def talk(cl):
    """A conversation: people taking turns, some with hardly a gap. Returns the sound and who spoke when."""
    cl = list(cl); random.shuffle(cl); parts, who, at = [], [], 0
    for x, s in cl:
        x = x[:random.choice([1.2, 2, 3, 4.5, 7]).__mul__(R).__int__()]; g = int(R * random.choice([.1, .2, .35, .6, 1.2]))
        parts += [x * .1 / (np.sqrt((x ** 2).mean()) + 1e-6), np.zeros(g, "float32")]; who.append((at, at + len(x), s)); at += len(x) + g
    return np.concatenate(parts), who
def segs(x, longest=5.0):
    c = so.VadModelConfig(); c.silero_vad.model = "silero_vad.onnx"; c.silero_vad.threshold = .5; c.silero_vad.min_silence_duration = .25
    c.silero_vad.min_speech_duration = .25; c.silero_vad.max_speech_duration = longest; c.sample_rate = R
    v = so.VoiceActivityDetector(c, buffer_size_in_seconds=60); out = []
    def take():
        while not v.empty(): out.append((v.front.start, v.front.start + len(v.front.samples))); v.pop()
    for i in range(0, len(x) - 512, 512): v.accept_waveform(x[i:i + 512]); take()
    v.flush(); take(); return out
def embed(a):
    m, name, x, sg = a; e = so.SpeakerEmbeddingExtractor(so.SpeakerEmbeddingExtractorConfig(model=m + ".onnx", num_threads=1)); o = []; t = time.time()
    for s, f in sg:
        st = e.create_stream(); st.accept_waveform(R, x[max(0, s):f]); st.input_finished(); o.append(e.compute(st))
    return m, name, np.array(o, "float32"), (time.time() - t) / max(1e-6, sum(f - s for s, f in sg) / R)
def tags(a):
    m, name, x, win = a; d = f"sherpa-onnx-ced-{m}-audio-tagging-2024-04-19"
    t = so.AudioTagging(so.AudioTaggingConfig(model=so.AudioTaggingModelConfig(ced=f"{d}/model.int8.onnx", num_threads=1), labels=f"{d}/class_labels_indices.csv", top_k=8))
    o = []; b = time.time(); n = int(win * R)
    for i in range(0, len(x) - n // 2, n):
        st = t.create_stream(); st.accept_waveform(R, x[i:i + n]); o.append([(e.name, round(e.prob, 3)) for e in t.compute(st)])
    return m, name, win, o, (time.time() - b) / (len(x) / R)
if __name__ == "__main__":
    S, truth = {}, {}
    for kind in ("acted", "many"):
        cl = people(kind); print(kind, len(cl), "clips", len({s for _, s in cl}), "people", flush=True)
        x, who = talk(cl); truth[kind] = who; S[kind] = x; p = np.sqrt((x[np.abs(x) > .005] ** 2).mean())
        for snr in (10, 3):
            b = soxr.resample(run.background(len(x) * 3), 48000, R)[:len(x)].astype("float32"); S[f"{kind} {snr}dB"] = x + b * p / 10 ** (snr / 20)
    full, F = {}, {"steel": ("tos.ac3", "tos.srt"), "sintel": ("sintel.flac", "sintel.srt")}
    for f, (a, _) in F.items():
        S[f] = soxr.resample(film.film(a, "centre"), 48000, R).astype("float32"); full[f] = soxr.resample(film.film(a, "all"), 48000, R).astype("float32")
    S = {k: run.highpass(x) for k, x in S.items()}
    SG = {k: segs(x) for k, x in S.items()}
    J = [(m, k, S[k], SG[k]) for m in EMB for k in S]
    esc = [l.split(",") for l in open("ESC-50-master/meta/esc50.csv").read().split("\n")[1:] if l]
    esc = [e for e in esc if e[1] in "12"]
    E = np.concatenate([np.pad(soxr.resample(sf.read("ESC-50-master/audio/" + e[0], dtype="float32")[0], 44100, R), (0, 100))[:5 * R] for e in esc]).astype("float32")
    T = [(m, f, full[f], w) for m in CED for f in full for w in (2.0, 3.0)] + [(m, "esc", E, 5.0) for m in CED]
    with get_context("spawn").Pool(4) as p:
        a = p.map_async(embed, J, 1); b = p.map_async(tags, T, 1); a = a.get(); b = b.get()
    json.dump({f"{m}|{k}": [[round(float(v), 4) for v in q / np.linalg.norm(q)] for q in e] for m, k, e, _ in a}, open("out/voices.json", "w"))
    rec = film.model("tdt"); lines = {}; spent = heard = 0
    for f in F:
        L = []
        for s, e in SG[f]:
            t = time.time(); st = rec.create_stream(); st.accept_waveform(R, S[f][max(0, s - R // 4):e + R // 4]); rec.decode_stream(st); spent += time.time() - t; heard += (e - s) / R + .5; L.append(st.result.text.strip())
        lines[f] = L
    json.dump({"segs": SG, "truth": truth, "lines": lines, "esc": [e[3] for e in esc], "tags": {f"{m}|{n}|{w}": o for m, n, w, o, _ in b}}, open("out/heard.json", "w"))
    print(f"COST writing words {spent / heard:.3f} per second of speech")
    for m in EMB: print(f"COST voice {m} {np.mean([c for n, _, _, c in a if n == m]):.3f} per second of speech")
    for m in CED: print(f"COST sounds {m}", *[f"{n} {w}s {c:.3f}" for q, n, w, _, c in b if q == m])
