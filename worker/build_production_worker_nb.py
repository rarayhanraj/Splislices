"""
Script to build the production Kaggle worker notebook (worker/splislices_worker.ipynb).
Embeds dependencies, model caching, standalone pipeline modules, and the worker loop.
Refs: PRD Section 8, 9, 15 (Tahap 2).
"""

import ast
import json
from pathlib import Path
import nbformat as nbf


def read_file_content(path: Path) -> str:
    with open(path, "r", encoding="utf-8") as f:
        return f.read()


def build_worker_notebook(output_path: Path):
    worker_loop_code = read_file_content(Path("worker/worker_loop.py"))
    worker_version = next(
        ast.literal_eval(node.value)
        for node in ast.parse(worker_loop_code).body
        if isinstance(node, ast.Assign)
        and any(isinstance(target, ast.Name) and target.id == "WORKER_VERSION" for target in node.targets)
    )
    nb = nbf.v4.new_notebook()
    nb.metadata = {
        "kernelspec": {
            "display_name": "Python 3",
            "language": "python",
            "name": "python3",
        },
        "language_info": {
            "name": "python",
            "version": "3.13.16",
        },
    }

    cells = [nbf.v4.new_markdown_cell(f"# Splislices Worker {worker_version}")]

    # Cell 1: Environment check & pip installs
    c1_code = """# Cell 1: Environment Verification and Package Installation
import os
import sys
import subprocess
import time
import torch

print("==================================================")
print("SPLISLICES PRODUCTION WORKER INITIALIZATION")
print("Python Version:", sys.version)
print("PyTorch Version:", torch.__version__)
print("CUDA Available:", torch.cuda.is_available())
if torch.cuda.is_available():
    print("Device Name:", torch.cuda.get_device_name(0))
    print("Device Count:", torch.cuda.device_count())
print("==================================================")

t0 = time.time()
print("Installing production dependencies...")

# Pin av<18 for librosa compatibility in Python 3.13
subprocess.run([
    sys.executable, "-m", "pip", "install", "-q",
    "supabase",
    "audio-separator[gpu]",
    "demucs",
    "bs-roformer-infer",
    "safetensors",
    "picklescan",
    "openai-whisper",
    "librosa",
    "resampy",
    "av<18",
    "soundfile",
    "mir_eval",
], check=True)

print(f"Dependencies installed in {time.time() - t0:.1f}s.")
"""
    cells.append(nbf.v4.new_code_cell(c1_code))

    # Cell 2: Model Weights Setup and Measurement (PRD Tahap 2 butir [U])
    c2_code = """# Cell 2: Model Weights Setup and Measurement (PRD Tahap 2 butir [U])
import shutil
import urllib.request
from pathlib import Path

t_models_start = time.time()
print("Checking and caching model weights...")

MODELS_DIR = Path("/kaggle/working/models")
MODELS_DIR.mkdir(parents=True, exist_ok=True)

# 1. ChordMini / BTC Model
CHORDMINI_DIR = Path("/kaggle/working/ChordMini")
if not CHORDMINI_DIR.exists():
    print("Cloning ChordMini repository for BTC Large Vocabulary model...")
    subprocess.run(["git", "clone", "--depth", "1", "https://github.com/ptnghia-j/ChordMini.git", str(CHORDMINI_DIR)], check=True)
if not (MODELS_DIR / "btc_model_large_voca.pt").exists():
    btc_src = CHORDMINI_DIR / "checkpoints" / "btc_model_large_voca.pt"
    if btc_src.exists():
        shutil.copy(str(btc_src), str(MODELS_DIR / "btc_model_large_voca.pt"))

# 2. BS-RoFormer-SW Weights
BS_SAFETENSORS = MODELS_DIR / "BS-Rofo-SW-Fixed.safetensors"
BS_YAML = MODELS_DIR / "BS-Rofo-SW-Fixed.yaml"

# Check if dataset splislices-models attached
DATASET_MODELS = Path("/kaggle/input/splislices-models")
if DATASET_MODELS.exists() and (DATASET_MODELS / "BS-Rofo-SW-Fixed.safetensors").exists():
    print("Found BS-RoFormer safetensors in attached Kaggle dataset!")
    shutil.copy(str(DATASET_MODELS / "BS-Rofo-SW-Fixed.safetensors"), str(BS_SAFETENSORS))
    shutil.copy(str(DATASET_MODELS / "BS-Rofo-SW-Fixed.yaml"), str(BS_YAML))
else:
    print("Downloading BS-RoFormer weights via urllib from Hugging Face community mirror...")
    ckpt_url = 'https://huggingface.co/FractalSurfer/BS-RoFormer-SW-6stem/resolve/main/BS-Rofo-SW-Fixed.ckpt'
    yaml_url = 'https://huggingface.co/FractalSurfer/BS-RoFormer-SW-6stem/resolve/main/BS-Rofo-SW-Fixed.yaml'
    ckpt_tmp = MODELS_DIR / "BS-Rofo-SW-Fixed.ckpt"
    urllib.request.urlretrieve(ckpt_url, str(ckpt_tmp))
    urllib.request.urlretrieve(yaml_url, str(BS_YAML))

    # Security check with picklescan (VL-013)
    import picklescan.scanner
    scan_res = picklescan.scanner.scan_file_path(str(ckpt_tmp))
    print(f"Picklescan result: {scan_res.issues_count} security issues found.")
    if scan_res.issues_count > 0:
        raise RuntimeError(f"Picklescan detected security issues in {ckpt_tmp}!")

    # Convert .ckpt to .safetensors if not already present (VL-013)
    if not BS_SAFETENSORS.exists():
        print("Converting BS-Rofo-SW-Fixed.ckpt to safe .safetensors format...")
        from safetensors.torch import save_file
        state_dict = torch.load(str(ckpt_tmp), map_location="cpu", weights_only=True)
        # Ensure contiguous tensors
        clean_sd = {k: v.clone().contiguous() if hasattr(v, 'contiguous') else v for k, v in state_dict.items() if isinstance(v, torch.Tensor)}
        save_file(clean_sd, str(BS_SAFETENSORS))
        if ckpt_tmp.exists():
            ckpt_tmp.unlink()
        print("Safetensors conversion complete and raw .ckpt removed.")

# 3. Whisper Large-v3-Turbo Cache Warmup
print("Warming up Whisper Large-v3-Turbo cache...")
import whisper
_whisper_warm = whisper.load_model("large-v3-turbo", device="cuda" if torch.cuda.is_available() else "cpu")
del _whisper_warm
if torch.cuda.is_available():
    torch.cuda.empty_cache()

t_models_elapsed = time.time() - t_models_start
print(f"==================================================")
print(f"ALL MODELS CACHED AND READY IN {t_models_elapsed:.1f} SECONDS!")
print(f"==================================================")
"""
    cells.append(nbf.v4.new_code_cell(c2_code))

    # Cell 3: Embed Standalone Pipeline Modules
    pipeline_dir = Path("pipeline")
    files_to_embed = [
        "constants.py",
        "validator.py",
        "decode.py",
        "separate.py",
        "analyze.py",
        "lyrics.py",
        "encode.py",
        "package.py",
        "__init__.py",
    ]

    pipeline_code_builder = [
        "# Cell 3: Deploy Standalone Pipeline Package",
        "from pathlib import Path",
        "import sys",
        "",
        "PKG_DIR = Path('/kaggle/working/pipeline')",
        "PKG_DIR.mkdir(parents=True, exist_ok=True)",
        "if '/kaggle/working' not in sys.path:",
        "    sys.path.insert(0, '/kaggle/working')",
        "",
    ]

    for f_name in files_to_embed:
        f_path = pipeline_dir / f_name
        content = read_file_content(f_path)
        content_repr = repr(content)
        pipeline_code_builder.append(f"# --- Writing pipeline/{f_name} ---")
        pipeline_code_builder.append(f"with open(PKG_DIR / '{f_name}', 'w', encoding='utf-8') as f:")
        pipeline_code_builder.append(f"    f.write({content_repr})")
        pipeline_code_builder.append("")

    pipeline_code_builder.append("print('Pipeline modules deployed successfully to /kaggle/working/pipeline/.')")
    cells.append(nbf.v4.new_code_cell("\n".join(pipeline_code_builder)))

    # Cell 4: Production Worker Loop Execution
    # In the notebook, we execute the worker
    c4_code = f"""# Cell 4: Production Worker Loop Execution
# Refs: PRD Section 8, 9, 15

{worker_loop_code}
"""
    cells.append(nbf.v4.new_code_cell(c4_code))

    for index, cell in enumerate(cells):
        cell.id = f"production-{index}"
    nb.cells = cells
    with open(output_path, "w", encoding="utf-8", newline="\n") as f:
        nbf.write(nb, f)

    meta = json.loads(Path("worker/kernel-metadata.json").read_text(encoding="utf-8"))
    # Kaggle expects strings rather than Jupyter's optional lists for cell source.
    notebook = json.loads(output_path.read_text(encoding="utf-8"))
    for cell in notebook["cells"]:
        if isinstance(cell["source"], list):
            cell["source"] = "".join(cell["source"])
    asset = Path("supabase/functions/start-worker/notebook.ts")
    asset.parent.mkdir(parents=True, exist_ok=True)
    asset.write_text(
        "// Generated by worker/build_production_worker_nb.py. Do not edit.\n"
        + "export const notebook = " + json.dumps(json.dumps(notebook, separators=(",", ":"))) + ";\n"
        + "export const metadata = " + json.dumps(meta, separators=(",", ":")) + " as const;\n",
        encoding="utf-8",
    )
    print(f"Built production worker notebook at {output_path} ({len(cells)} cells).")


if __name__ == "__main__":
    out = Path("worker/splislices_worker.ipynb")
    build_worker_notebook(out)
