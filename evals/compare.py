"""Compares scores with the saved ones, and fails when something got worse.

  python evals/compare.py evals/baseline.json results.json [more results.json] [--save]

Tools must not drop at all. Reading may drop by 1 point, and the model's answers by 9 (about two questions), because
a model does not answer in exactly the same words each time. For "quietly_wrong" and "faults", lower is better.
"""
import json
import os
import sys


def margin(name):
    return 0 if name.startswith("tools") or ".access." in name else 9 if name.startswith(("agent", "model", "cloud")) else 1


def main():
    save = "--save" in sys.argv
    files = [a for a in sys.argv[1:] if a != "--save"]
    if len(files) < 2:
        raise SystemExit(__doc__)
    scores = {}
    for name in files[1:]:
        with open(name, encoding="utf-8") as f:
            scores.update(json.load(f))
    kept = {}
    if os.path.exists(files[0]):
        with open(files[0], encoding="utf-8") as f:
            kept = json.load(f)
    worse = 0
    for name, now in scores.items():
        if name.endswith("seconds"):
            continue
        before = kept.get(name)
        change = 0 if before is None else (before - now if "wrong" in name or name.endswith("faults") else now - before)
        bad = change < -margin(name)
        worse += bad
        if before is None or change:
            print(f"  {'WORSE ' if bad else 'new   ' if before is None else 'better' if change > 0 else 'about '}  {name}: {now}" + ("" if before is None else f", was {before}"))
    if save:
        with open(files[0], "w", encoding="utf-8", newline="\n") as f:
            json.dump({k: v for k, v in sorted({**kept, **scores}.items()) if not k.endswith("seconds")}, f, indent=1)
            f.write("\n")
        print("Saved as the scores to beat.")
        return 0
    print("Something got worse." if worse else "Nothing got worse.")
    return 1 if worse else 0


if __name__ == "__main__":
    sys.exit(main())
