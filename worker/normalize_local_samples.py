import os
import wave
import struct

def normalize_song_samples(song_dir):
    wav_files = [f for f in os.listdir(song_dir) if f.endswith('.wav')]
    if not wav_files:
        return
    
    # Read all files to find the global peak among all stems and composite mixes
    file_data = {}
    global_max_peak = 0
    
    for f in wav_files:
        fp = os.path.join(song_dir, f)
        with wave.open(fp, 'r') as wf:
            params = wf.getparams()
            raw_bytes = wf.readframes(params.nframes)
            samples = list(struct.unpack('<' + 'h' * (params.nframes * params.nchannels), raw_bytes))
            p = max(abs(s) for s in samples)
            if p > global_max_peak:
                global_max_peak = p
            file_data[f] = (params, samples, p)
            
    print(f"[{os.path.basename(os.path.dirname(song_dir))}] Global max peak before scaling: {global_max_peak} (32767 is 0 dBFS, {global_max_peak/32768.0:.4f})")
    
    # Target maximum safe peak: 32500 (~ -0.07 dBFS) to avoid any clipping
    target_peak = 32500
    if global_max_peak > target_peak:
        scale = target_peak / float(global_max_peak)
        print(f"  Applying joint common gain: {scale:.6f} (-{20 * (1 - scale):.2f} dB approx)")
        
        for f, (params, samples, _) in file_data.items():
            new_samples = [int(round(s * scale)) for s in samples]
            # Soft-clamp safety fail-safe
            new_samples = [max(-32767, min(32767, s)) for s in new_samples]
            
            fp = os.path.join(song_dir, f)
            with wave.open(fp, 'w') as wf:
                wf.setparams(params)
                raw_out = struct.pack('<' + 'h' * len(new_samples), *new_samples)
                wf.writeframes(raw_out)
                
            new_peak = max(abs(s) for s in new_samples)
            clipped = sum(1 for s in new_samples if abs(s) >= 32767)
            print(f"    Normalized {f}: new peak={new_peak}, clipped_samples={clipped}")
    else:
        print("  Already within safe headroom, no scaling needed.")

if __name__ == '__main__':
    sample_root = 'testdata/local/samples'
    for song in os.listdir(sample_root):
        s_dir = os.path.join(sample_root, song, 'bs_roformer_sw')
        if os.path.exists(s_dir):
            normalize_song_samples(s_dir)
