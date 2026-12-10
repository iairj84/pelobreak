"""Tidy the new Kaleigh classes: one true length in the name, ids in step.

A new class is one that was not in the pack at the last commit. For those:
  - the name starts with the whole minutes once: "21 min 20-minute STRONG BODY"
    becomes "21 min STRONG BODY", the extra length words are dropped;
  - the id is rebuilt from the clean name and ends with those minutes;
  - no id may appear twice (the second one gets a -2).

The script only renames. It never drops a class. A class whose name has no
whole minutes is kept as it is and printed. The classes that were in the pack
at the last commit are never touched. Nothing is written when all is in order.

    python scripts/tidy-kaleigh.py
    python scripts/tidy-kaleigh.py --pack packs/kaleigh-short.json --base HEAD
"""
import argparse
import datetime
import json
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PACK = os.path.join(ROOT, "packs", "kaleigh-short.json")
FILLER = {"indoor", "cycling", "workout", "class", "ride", "min", "minute",
          "minutes", "cardio", "stationary", "bike"}
START = re.compile(r"^\s*(\d+)\s*min\b\.?\s*", re.I)
LENGTH = re.compile(r"\b\d+\s*[- ]?\s*(?:minutes?|mins?)\b\.?\s*", re.I)


def old_ids(base, pack_path):
    """The ids the pack had at the git revision, or None when they cannot be read.

    The pack must be in the repository for git to hold a copy of it. A pack
    outside the repository cannot be compared, and the script stops instead of
    renaming every class in it.
    """
    if not base:
        return set()
    where = os.path.relpath(os.path.abspath(pack_path), ROOT).replace(os.sep, "/")
    if where.startswith(".."):
        return None
    result = subprocess.run(["git", "show", "%s:%s" % (base, where)],
                            cwd=ROOT, capture_output=True, text=True, encoding="utf-8")
    if result.returncode != 0:
        return None
    try:
        return {item["id"] for item in json.loads(result.stdout).get("classes", [])}
    except (ValueError, KeyError):
        return None


def clean_name(name, minutes):
    """The name with one length at the front and no other length words."""
    rest = LENGTH.sub(" ", START.sub("", name or "", count=1))
    rest = re.sub(r"\s{2,}", " ", rest).strip(" -:|.,")
    return "%d min %s" % (minutes, rest) if rest else "%d min ride" % minutes


def stem_of(name):
    """The words an id is made from: no length, no filler, the first three."""
    trimmed = START.sub("", name or "", count=1)
    words = [word for word in re.sub(r"[^A-Za-z0-9]+", " ", trimmed).split()
             if word.lower() not in FILLER]
    return "kaleigh-%s" % ("-".join(words[:3]).lower() or "ride")


def tidy(pack_path, keep_ids):
    """Rename the new classes in place. Returns the lines to print."""
    with open(pack_path, encoding="utf-8") as handle:
        pack = json.load(handle)
    classes = pack.get("classes", [])
    used_ids = set(keep_ids)

    renamed, notes = [], []
    for item in classes:
        if item["id"] in keep_ids:
            continue
        old_id, old_name = item["id"], item.get("name", "")
        minutes = START.match(old_name)
        if not minutes:
            notes.append("%s kept: no whole minutes in the name" % old_id)
            used_ids.add(old_id)
            continue
        minutes = int(minutes.group(1))
        item["name"] = clean_name(old_name, minutes)
        wanted = "%s-%d" % (stem_of(item["name"]), minutes)
        while wanted in used_ids:
            wanted = "%s-2" % wanted
        used_ids.add(wanted)
        if wanted != old_id:
            renamed.append("id:   %s -> %s" % (old_id, wanted))
            item["id"] = wanted
        if item["name"] != old_name:
            renamed.append("name: %s -> %s" % (old_name, item["name"]))

    if not renamed:
        return ["nothing to tidy: %d classes, %d new"
                % (len(classes), len(classes) - len(keep_ids))] + \
            ["  " + note for note in notes]

    pack["version"] = int(pack.get("version", 0)) + 1
    pack["updated"] = datetime.date.today().isoformat()
    with open(pack_path, "w", encoding="utf-8") as handle:
        json.dump(pack, handle, indent=2, ensure_ascii=False)
        handle.write("\n")

    index_path = os.path.join(os.path.dirname(pack_path), "index.json")
    if os.path.exists(index_path):
        with open(index_path, encoding="utf-8") as handle:
            index = json.load(handle)
        for entry in index.get("packs", []):
            if entry.get("id") == pack.get("id"):
                entry["version"] = pack["version"]
                entry["classes"] = len(classes)
                entry["updated"] = pack["updated"]
        with open(index_path, "w", encoding="utf-8") as handle:
            json.dump(index, handle, indent=2, ensure_ascii=False)
            handle.write("\n")

    return ["pack version %d, %d classes" % (pack["version"], len(classes))] + \
        ["  " + line for line in renamed] + ["  " + note for note in notes]


def main():
    parser = argparse.ArgumentParser(description="Tidy the names and ids of the new classes in a pack.")
    parser.add_argument("--pack", default=PACK, help="the pack file to tidy")
    parser.add_argument("--base", default="HEAD",
                        help="git revision holding the classes to leave alone; empty to touch all")
    args = parser.parse_args()
    if not os.path.exists(args.pack):
        sys.exit("No pack at %s" % args.pack)
    keep_ids = old_ids(args.base, args.pack)
    if keep_ids is None:
        sys.exit("Cannot read %s at %s, so the old classes cannot be told apart.\n"
                 "Run it from the repository, or pass --base \"\" to tidy every class."
                 % (args.pack, args.base))
    for line in tidy(args.pack, keep_ids):
        print(line)


if __name__ == "__main__":
    main()
