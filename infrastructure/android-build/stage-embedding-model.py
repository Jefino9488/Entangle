#!/usr/bin/env python3
"""Create the pinned offline search model asset for Android releases."""

import hashlib
import json
from pathlib import Path
import re
import sys
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parents[2]
REVISION = "751bff37182d3f1213fa05d7196b954e230abad9"
MODEL = f"https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/{REVISION}/"
MODEL_SHA256 = "afdb6f1a0e45b715d0bb9b11772f032c399babd23bfc31fed1c170afc848bdb1"


def download(url):
    with urlopen(url, timeout=90) as response:
        return response.read(32 * 1024 * 1024)


def main():
    output = Path(sys.argv[1])
    output.parent.mkdir(parents=True, exist_ok=True)
    scratch = output.with_suffix(".part")
    docs = (ROOT / "docs/local-inference.md").read_text(encoding="utf-8")
    manifest = json.loads(re.search(r"```json\s+(\{.*?\})\s+```", docs, re.S)[1])
    weight = download(MODEL + "onnx/model_quantized.onnx")
    if hashlib.sha256(weight).hexdigest() != MODEL_SHA256:
        raise ValueError("Bundled model does not match the pinned graph")
    try:
        with ZipFile(scratch, "w", ZIP_DEFLATED) as archive:
            archive.writestr("model.onnx", weight)
            archive.writestr("manifest.json", json.dumps(manifest))
            for name in ("config.json", "tokenizer.json", "tokenizer_config.json", "special_tokens_map.json"):
                archive.writestr(name, download(MODEL + name))
            archive.writestr(
                "LICENSE", download("https://www.apache.org/licenses/LICENSE-2.0.txt")
            )
        scratch.replace(output)
    finally:
        scratch.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
