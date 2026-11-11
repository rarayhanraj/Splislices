import json

with open("testdata/local/output/benchmark_results.json", "r", encoding="utf-8") as f:
    data = json.load(f)

print("=== BENCHMARK SONGS ===")
for song, sdata in data["benchmark"]["songs"].items():
    print(f"\nSong: {song} (Duration: {sdata['duration_sec']}s)")
    for model, mdata in sdata["models"].items():
        t = mdata['processing_time_sec']
        r = mdata['time_ratio']
        v = mdata['peak_vram_mb']
        snr = mdata['snr_db']
        sisa_snr = mdata['sisa_ke_other']['sisa_snr_db']
        clip = mdata['x_sum_clipping']
        peak = mdata['x_sum_peak']
        print(f"  Model: {model:15s} | Time: {t:6.2f}s ({r:5.3f}x) | VRAM: {v:7.2f}MB | SNR: {snr:5.2f}dB | Sisa SNR: {sisa_snr:5.2f}dB | Peak: {peak} | Clip: {clip}")
        # print stems silence
        for st_name, st_info in mdata['stems'].items():
            print(f"    - Stem {st_name:8s}: peak={st_info['peak_level']:.3f}, silence={st_info['silence_ratio']*100:.1f}%, clip={st_info['clipping_samples']}")

print("\n=== SECONDARY EXPERIMENTS (The Jansen) ===")
print(json.dumps(data["benchmark"]["secondary_experiments"], indent=2))

print("\n=== ANALYSIS RESULTS ===")
for song, adata in data["analysis"].items():
    if song == "opus_comparison":
        continue
    print(f"\nSong: {song} | BPM: {adata.get('bpm')} | Key: {adata.get('key')}")
    ch = adata.get("lv_chordia", {})
    print(f"  lv_chordia Full Mix: time={ch.get('full_mix_time_sec')}s, vocab_size={ch.get('full_mix_vocab_size')}, vocab={ch.get('full_mix_vocab')[:8]}")
    print(f"  lv_chordia Backing:  time={ch.get('backing_time_sec')}s, vocab_size={ch.get('backing_vocab_size')}, vocab={ch.get('backing_vocab')[:8]}")
    if "ref_comparison" in ch and ch["ref_comparison"]:
        print(f"  ref_comparison: {ch['ref_comparison']}")
    ly = adata.get("lyrics", {})
    print(f"  lyrics Vocal Stem: lines={ly.get('vocal_stem_lines_count')}, sample={ly.get('vocal_lyrics_sample')[:3]}")
    print(f"  lyrics Full Mix:   lines={ly.get('full_mix_lines_count')}, sample={ly.get('full_mix_lyrics_sample')[:3]}")
    print(f"  intro hallucinations Vocal Stem: {len(ly.get('instrumental_hallucinations_vocal', []))}")
    print(f"  intro hallucinations Full Mix:   {len(ly.get('instrumental_hallucinations_full', []))}")

print("\n=== OPUS COMPARISON ===")
print(json.dumps(data["analysis"].get("opus_comparison", {}), indent=2))

print(f"\nTotal Kaggle GPU Runtime for Benchmark: {data.get('total_gpu_time_sec')}s ({round(data.get('total_gpu_time_sec', 0)/60, 2)} min)")
