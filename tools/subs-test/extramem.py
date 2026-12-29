"""How much memory the two add-ons take, each in a process of its own."""
import sys, subprocess, numpy as np
def rss(): return int([l for l in open("/proc/self/status") if l.startswith("VmRSS")][0].split()[1]) // 1024
if len(sys.argv) > 1:
    import sherpa_onnx as so
    rng = np.random.default_rng(1); a = rss()
    if sys.argv[1] == "sounds":
        d = "sherpa-onnx-ced-tiny-audio-tagging-2024-04-19"
        t = so.AudioTagging(so.AudioTaggingConfig(model=so.AudioTaggingModelConfig(ced=f"{d}/model.int8.onnx", num_threads=1), labels=f"{d}/class_labels_indices.csv", top_k=12)); b = rss()
        for i in range(60): s = t.create_stream(); s.accept_waveform(16000, rng.normal(0, .1, 32000).astype("float32")); t.compute(s)
    else:
        e = so.SpeakerEmbeddingExtractor(so.SpeakerEmbeddingExtractorConfig(model="wespeaker_en_voxceleb_CAM++_LM.onnx", num_threads=2)); b = rss()
        for i in range(60): s = e.create_stream(); s.accept_waveform(16000, rng.normal(0, .1, int(16000 * (.5 + i % 8 / 2))).astype("float32")[:64000]); s.input_finished(); e.compute(s)
    print("MEMORY", sys.argv[1], "loaded +%d MB, after a minute's work +%d MB" % (b - a, rss() - a))
else:
    for k in ("sounds", "voices"): subprocess.run([sys.executable, __file__, k], check=True)
