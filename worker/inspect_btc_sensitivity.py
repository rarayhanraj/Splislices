import json
import os

p = "worker/exp_results_v12/experiments_output/btc_sensitivity_results.json"
if not os.path.exists(p):
    print(f"File not found: {p}")
    exit(1)

data = json.load(open(p, "r", encoding="utf-8"))
exp = data.get("experiments", {})

print("=" * 70)
print("HASIL EKSPERIMEN SENSITIVITAS AKORD BTC (VERSION 12)")
print("=" * 70)

for slug, scs in exp.items():
    print(f"\n--- {slug.upper()} ---")
    for sc_name, sc_data in scs.items():
        cnt = sc_data.get("segment_count", len(sc_data.get("segments", [])))
        dur = sc_data.get("infer_time_sec", 0.0)
        chords = [s["chord"] for s in sc_data.get("segments_dual", [])]
        print(f"[{sc_name}]: {cnt} segmen ({dur}s)")
        print(f"  Chords sample: {chords[:12]}")
        
    # Periksa segmen 24-26.5s di Green Day (lokasi Bb:min)
    if slug == "one_of_my_lies":
        print("\n  >> Deteksi Transisi Detik 24.0s - 26.5s di Green Day:")
        for sc_name, sc_data in scs.items():
            segs = [s for s in sc_data.get("segments_dual", []) if 23.5 <= s["start_rel"] <= 26.5]
            fmt = [(s["start_rel"], s["end_rel"], s["chord"]) for s in segs]
            print(f"     {sc_name}: {fmt}")
