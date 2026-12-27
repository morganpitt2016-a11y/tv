"""Does a model that's been tidied up beforehand load faster? Same words expected. Timed on x64 and the TV's kind of chip."""
import os, re, glob, shutil, subprocess, time, onnx, onnxruntime as ort
P = "sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8"; F = ("encoder", "decoder", "joiner")
V = {"original": P}
for name, lvl in (("basic", ort.GraphOptimizationLevel.ORT_ENABLE_BASIC), ("extended", ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED)):
    d = f"opt-{name}"; os.makedirs(d, exist_ok=True); shutil.copy(f"{P}/tokens.txt", d); V[name] = d
    for f in F:
        o = ort.SessionOptions(); o.graph_optimization_level = lvl; o.optimized_model_filepath = f"{d}/{f}.int8.onnx"
        ort.InferenceSession(f"{P}/{f}.int8.onnx", o, providers=["CPUExecutionProvider"])
        a = onnx.load(f"{P}/{f}.int8.onnx"); b = onnx.load(f"{d}/{f}.int8.onnx")
        if not b.metadata_props and a.metadata_props: b.metadata_props.extend(a.metadata_props); onnx.save(b, f"{d}/{f}.int8.onnx")
        print("SIZE", name, f, len(a.graph.node), "->", len(b.graph.node), "steps", os.path.getsize(f"{d}/{f}.int8.onnx") >> 20, "MB")
subprocess.run("ffmpeg -v error -y -ss 40 -t 0.4 -i tos.ac3 -ac 1 -ar 16000 s.wav; ffmpeg -v error -y -ss 24 -t 5 -i tos.ac3 -ac 1 -ar 16000 l.wav", shell=True, check=True)
for arch in ("x64", "arm"):
    d = glob.glob(f"{arch}/sherpa-onnx-*/")[0]; pre = [] if arch == "x64" else ["qemu-arm", "-L", "/usr/arm-linux-gnueabihf", "-E", f"LD_LIBRARY_PATH={d}lib"]
    for n, m in V.items():
        T = []
        for w in (["s.wav"], ["s.wav"], ["l.wav"]):
            t = time.time(); r = subprocess.run(pre + [f"{d}bin/sherpa-onnx-offline", "--num-threads=1", "--model-type=nemo_transducer", f"--tokens={m}/tokens.txt"] + [f"--{f}={m}/{f}.int8.onnx" for f in F] + w, capture_output=True, text=True, env=dict(os.environ, LD_LIBRARY_PATH=f"{d}lib") if arch == "x64" else None)
            T.append(time.time() - t); o = r.stdout + r.stderr
        txt = re.findall(r'"text": "(.*?)", "', o); print("LOAD", arch, n, f"load {min(T[:2]):.1f}s, with 5 s of speech {T[2]:.1f}s", txt or o[-500:], flush=True)
