"""Downloads a small sample of openly licensed receipt photos for the bill reading eval.

They come from SROIE (ICDAR 2019 Robust Reading Challenge on Scanned Receipts OCR and Information Extraction,
Huang et al.), licence CC BY 4.0, through https://huggingface.co/datasets/jsdnrs/ICDAR2019-SROIE.
Each has a checked shop, date and total. The photos go to data/evals/sroie, which git ignores: they are never
part of this repository. Run:  python evals/get_receipts.py
"""
import json
import os
import re
import sys
import urllib.request

API = "https://datasets-server.huggingface.co/rows?dataset=jsdnrs/ICDAR2019-SROIE&config=default&split=test&offset=%d&length=%d"
HOST = "https://datasets-server.huggingface.co/"
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "evals", "sroie")
ROWS, EVERY, MAX_BYTES = 361, 9, 8_000_000  # every ninth receipt: neighbours are often from the same shop


def get(url, limit):
    if not url.startswith(HOST):
        raise SystemExit("Unexpected address for a receipt photo; nothing more was downloaded.")
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "receipt-eval"}), timeout=60) as r:
        data = r.read(limit + 1)
    if len(data) > limit:
        raise SystemExit("A file is larger than expected; stopped.")
    return data


def main():
    os.makedirs(OUT, exist_ok=True)
    answers, size = [], 0
    for start in range(0, ROWS, 90):
        page = json.loads(get(API % (start, min(90, ROWS - start)), 40_000_000))
        for row in page["rows"]:
            if row["row_idx"] % EVERY:
                continue
            r, key = row["row"], row["row"]["key"]
            if not re.fullmatch(r"[A-Za-z0-9_-]{1,40}", key):
                continue
            day = re.fullmatch(r"(\d{1,2})[/-](\d{1,2})[/-](\d{4}|\d{2})", r["entities"]["date"].strip())
            total = re.fullmatch(r"(?:RM|\$)?\s*(\d[\d,]*)\.(\d\d)", r["entities"]["total"].strip())
            if not day or not total:
                continue  # an answer that is not a plain date and amount cannot be scored
            file = os.path.join(OUT, key + ".jpg")
            if not os.path.exists(file):
                data = get(r["image"]["src"], MAX_BYTES)
                if data[:3] != b"\xff\xd8\xff":
                    raise SystemExit("A file is not a JPEG photo; stopped.")
                with open(file, "wb") as f:
                    f.write(data)
            size += os.path.getsize(file)
            d, m, y = (int(x) for x in day.groups())
            answers.append("\t".join([key + ".jpg", re.sub(r"\s+", " ", r["entities"]["company"]).strip(),
                                      "%04d-%02d-%02d" % (y if y > 99 else 2000 + y, m, d),
                                      str(int(total[1].replace(",", "")) * 100 + int(total[2]))]))
    with open(os.path.join(OUT, "answers.tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(answers) + "\n")
    print("%d receipts, %.1f MB, in %s" % (len(answers), size / 1e6, OUT))


if __name__ == "__main__":
    sys.exit(main())
