import json

with open('worker/exp_results_v10/experiments_output/chord_deepdive_results.json', encoding='utf-8') as f:
    data = json.load(f)

opt1 = data.get('option_1_btc_stems', {})

print("=" * 70)
print("HASIL EKSTRAKSI AKORD OPSI 1: BTC LARGE VOCABULARY PADA STEM HARMONIK")
print("=" * 70)

for slug in ['ku_bukan_mesin_lotremu', 'perfect', 'one_of_my_lies']:
    s_data = opt1.get(slug, {})
    harm_45s = s_data.get('harmonic_45s', {})
    mix_45s = s_data.get('full_mix_45s', {})
    
    print(f"\n--- LAGU: {slug.upper()} ---")
    print(f"Stem Harmonik 45s: {harm_45s.get('segment_count')} segmen (inferensi {harm_45s.get('infer_time_sec')}s)")
    print(f"Full Mix 45s: {mix_45s.get('segment_count')} segmen (inferensi {mix_45s.get('infer_time_sec')}s)")
    
    segs = harm_45s.get('segments_dual', [])
    print("Daftar Segmen Akord Dinamis (Harmonic Stem):")
    for s in segs:
        print(f"  [+{s['start_rel']:5.2f}s - {s['end_rel']:5.2f}s | Abs: {s['start_abs']:5.2f}s] {s['chord']}")

print("\n" + "=" * 70)
print("HASIL EKSTRAKSI OPSI 2: SPOTIFY BASIC PITCH")
print("=" * 70)
bp = data.get('option_2_basic_pitch', {})
print(json.dumps(bp, indent=2))
