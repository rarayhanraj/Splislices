"""
Script to refine review HTML pages with exact stem file mapping and full-song audio sync.
"""

from pathlib import Path

REVIEW_DIR = Path("testdata/local/review")

PAGES = [
    "ku_bukan_mesin_lotremu.html",
    "perfect.html",
    "one_of_my_lies.html",
]

REFINED_LOAD_AUDIO = """  const STEM_FILE_MAP = {
    "vokal_saja": "vocals",
    "tanpa_vokal": "other",
    "gitar_saja": "guitar",
    "tanpa_gitar": "other",
    "bass": "bass",
    "drums": "drums",
    "piano": "piano",
    "other": "other",
    "other_sisa": "other",
    "asli": "vocals"
  };

  function loadAudio() {
    let ext = "wav";
    let stemFile = currentStem;
    if (currentModel === "opus_160k" || currentModel === "tahap2_production") {
      ext = "opus";
      if (currentModel === "tahap2_production") {
        stemFile = STEM_FILE_MAP[currentStem] || currentStem;
      }
    }
    const audioSrc = `../samples/${SLUG}/${currentModel}/${stemFile}.${ext}`;
    audioPlayer.src = audioSrc;
    nowPlayingText.innerText = `${currentModel} • ${currentStem} (${stemFile}.${ext.toUpperCase()}) — [Tahap 2 Produksi]`;
    audioPlayer.play().catch(e => console.log("Waiting for user interaction:", e));
  }"""

REFINED_TIMEUPDATE = """  // Synchronization with Audio Playback (Seamless dual-timestamp tracking)
  audioPlayer.addEventListener("timeupdate", () => {
    const isFullSong = (currentModel === "tahap2_production");
    const curTime = audioPlayer.currentTime;
    const relTime = isFullSong ? curTime : curTime;
    const absTime = isFullSong ? curTime : (curTime + START_OFFSET);
    
    // Highlight chord
    const chordElements = chordContainer.querySelectorAll(".chord-item");
    chordElements.forEach(el => {
      const st = parseFloat(el.getAttribute("data-start"));
      const en = parseFloat(el.getAttribute("data-end"));
      const isMatch = isFullSong ? (curTime >= st && curTime < en) : ((absTime >= st && absTime < en) || (relTime >= st && relTime < en));
      if (isMatch) {
        el.classList.add("active");
        el.scrollIntoView({ behavior: "smooth", block: "nearest" });
      } else {
        el.classList.remove("active");
      }
    });

    // Highlight lyric
    const lyricElements = lyricContainer.querySelectorAll(".lyric-item");
    lyricElements.forEach(el => {
      const stRel = parseFloat(el.getAttribute("data-start-rel"));
      const enRel = parseFloat(el.getAttribute("data-end-rel"));
      const stAbs = parseFloat(el.getAttribute("data-start-abs"));
      const enAbs = parseFloat(el.getAttribute("data-end-abs"));
      
      let isMatch = false;
      if (isFullSong) {
        isMatch = (curTime >= stRel && curTime <= enRel);
      } else {
        const matchRel = !isNaN(stRel) && (relTime >= stRel && relTime <= enRel);
        const matchAbs = !isNaN(stAbs) && (absTime >= stAbs && absTime <= enAbs);
        isMatch = matchRel || matchAbs;
      }
      
      if (isMatch) {
        el.classList.add("active");
        el.scrollIntoView({ behavior: "smooth", block: "nearest" });
      } else {
        el.classList.remove("active");
      }
    });
  });"""

def patch_file(fname: str):
    fpath = REVIEW_DIR / fname
    with open(fpath, "r", encoding="utf-8") as f:
        content = f.read()

    # Replace loadAudio function
    import re
    # Find function loadAudio() { ... }
    pattern_load = r"function loadAudio\(\) \{[\s\S]*?audioPlayer\.play\(\)\.catch[\s\S]*?\}"
    content = re.sub(pattern_load, REFINED_LOAD_AUDIO, content)

    # Find audioPlayer.addEventListener("timeupdate", ...);
    pattern_time = r"audioPlayer\.addEventListener\(\"timeupdate\"[\s\S]*?\}\);"
    content = re.sub(pattern_time, REFINED_TIMEUPDATE, content)

    with open(fpath, "w", encoding="utf-8") as f:
        f.write(content)
    print(f"Patched {fname} for full song sync.")

def main():
    for p in PAGES:
        patch_file(p)

if __name__ == "__main__":
    main()
