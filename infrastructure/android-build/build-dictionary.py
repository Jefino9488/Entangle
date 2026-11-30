#!/usr/bin/env python3
"""Build the packaged English lookup from Princeton's WordNet 3.1 dictionary archive."""

import collections
from pathlib import Path
import re
import sys
import tarfile
import zipfile

source, output = map(Path, sys.argv[1:3])
output.mkdir(parents=True, exist_ok=True)
shards = collections.defaultdict(list)
with tarfile.open(source) as archive:
    def lines(name):
        return archive.extractfile(f"dict/{name}").read().decode("utf-8").splitlines()

    license_text = "\n".join(re.sub(r"^\s*\d+ ", "", line).rstrip() for line in lines("data.noun")[:29]) + "\n"
    (output / "LICENSE-WordNet.txt").write_text(license_text, encoding="utf-8")
    for part in ("noun", "verb", "adj", "adv"):
        glosses = {}
        for line in lines(f"data.{part}"):
            if line.startswith(" "):
                continue
            data, gloss = line.split("|", 1)
            glosses[data.split()[0]] = re.split(r';\s*"', gloss.strip(), maxsplit=1)[0].replace("\t", " ")
        for line in lines(f"index.{part}"):
            if line.startswith(" "):
                continue
            fields = line.split()
            word, pos, count = fields[:3]
            if not re.fullmatch(r"[a-z][a-z'-]*", word):
                continue
            gloss = "\t".join(dict.fromkeys(glosses[index] for index in fields[-int(count):][:6]))
            shards[word[:2]].append((word, f"{word}\t{pos}\t{gloss}"))
        for line in lines(f"{part}.exc"):
            variant, *heads = line.split()
            heads = [head for head in heads if re.fullmatch(r"[a-z][a-z'-]*", head)]
            if heads and re.fullmatch(r"[a-z][a-z'-]*", variant):
                shards[variant[:2]].append((variant, f"{variant}\t=\t" + "\t".join(heads)))

with zipfile.ZipFile(output / "wordnet31.zip", "w") as dictionary:
    for prefix, entries in sorted(shards.items()):
        dictionary.writestr(zipfile.ZipInfo(prefix), "\n".join(line for _, line in sorted(entries)) + "\n",
                            compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
