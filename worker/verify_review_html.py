import re

files = [
    "testdata/local/review/index.html",
    "testdata/local/review/one_of_my_lies.html",
    "testdata/local/review/perfect.html",
    "testdata/local/review/ku_bukan_mesin_lotremu.html"
]

for p in files:
    with open(p, "r", encoding="utf-8") as f:
        c = f.read()
    print(f"=== {p} ===")
    print("  basic_pitch present:", "basic_pitch" in c or "Basic Pitch" in c)
    print("  whisper_base source:", "whisper_base" in c)
    print("  lv_chordia source:", "lv_chordia" in c)
    
    if "one_of_my_lies" in p:
        print("  Bb:min present in chordsData:", "Bb:min" in c)
        opt_matches = re.findall(r'<option value="([^"]+)">([^<]+)</option>', c)
        print("  Dropdown options:")
        for v, label in opt_matches:
            print(f"    - [{v}]: {label}")
