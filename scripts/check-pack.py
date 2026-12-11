"""Check a pack file: names, ids, videos, parts, efforts and the index.

Rules:
  - every name starts with the whole minutes, and the parts add up to them;
  - every id and every video appears once;
  - every part has seconds, and every part but the warm up has an effort 5 to 9,
    written as `effort` (a whole number) or `effortRef` (her own number, which may be
    fractional);
  - the warm up comes first;
  - packs/index.json agrees with the pack.

Two of those rules are Kaleigh's: her warm up carries no effort, and she calls
the gears 5 to 9. A pack built another way, like the GCN packs with their 1 to
10 gears and no warm up part, does not follow them and will report problems.

    python scripts/check-pack.py
    python scripts/check-pack.py --pack packs/kaleigh-short.json
"""
import argparse
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PACK = os.path.join(ROOT, "packs", "kaleigh-short.json")


def is_warm(part):
    return part.get("name", "").lower().startswith("warm")


def is_number(value):
    """True for a number, but not for a bool, which Python counts as one."""
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def check(pack_path):
    """(pack, problems) for one pack file."""
    with open(pack_path, encoding="utf-8") as handle:
        pack = json.load(handle)
    classes = pack.get("classes", [])
    problems, ids, videos = [], set(), set()
    for item in classes:
        name, class_id = item.get("name", ""), item.get("id", "")
        found = re.match(r"^(\d+) min\s", name)
        if not found:
            problems.append("%s: the name does not start with whole minutes: %s" % (class_id, name))
        if class_id in ids:
            problems.append("%s: the id appears twice" % class_id)
        ids.add(class_id)
        video = item.get("video", {}).get("youtube")
        if video in videos:
            problems.append("%s: the video %s appears twice" % (class_id, video))
        videos.add(video)

        segments = item.get("segments") or []
        if not segments:
            problems.append("%s: no parts" % class_id)
            continue
        if not is_warm(segments[0]):
            problems.append("%s: the first part is not a warm up" % class_id)
        graded = 0
        for part in segments:
            if (part.get("seconds") or 0) <= 0:
                problems.append("%s: a part has no seconds" % class_id)
                break
            effort = part.get("effort")
            effort_ref = part.get("effortRef")
            if effort is None and effort_ref is None and is_warm(part):
                continue
            graded += 1
            if effort_ref is not None:
                # The instructor's number, kept as it was read. It may be fractional.
                if not is_number(effort_ref) or not 5 <= effort_ref <= 9:
                    problems.append("%s: the effortRef %r is not 5 to 9" % (class_id, effort_ref))
                    break
            elif not isinstance(effort, int) or isinstance(effort, bool) or not 5 <= effort <= 9:
                problems.append("%s: the effort %r is not 5 to 9" % (class_id, effort))
                break
        if not graded:
            problems.append("%s: no part has an effort" % class_id)

        total = sum(part.get("seconds", 0) for part in segments)
        if found and total // 60 != int(found.group(1)):
            problems.append("%s: the name says %s min, the parts add up to %d min"
                            % (class_id, found.group(1), total // 60))
    return pack, problems


def index_line(pack, pack_path):
    """What packs/index.json says about this pack, for the report."""
    index_path = os.path.join(os.path.dirname(pack_path), "index.json")
    if not os.path.exists(index_path):
        return "index: none next to the pack"
    with open(index_path, encoding="utf-8") as handle:
        index = json.load(handle)
    for entry in index.get("packs", []):
        if entry.get("id") == pack.get("id"):
            agrees = (entry.get("version") == pack.get("version")
                      and entry.get("classes") == len(pack.get("classes", [])))
            return "index: version %s, %s classes (%s)" % (
                entry.get("version"), entry.get("classes"), "agrees" if agrees else "does not agree")
    return "index: the pack is not listed"


def main():
    parser = argparse.ArgumentParser(description="Check a pack file before a release.")
    parser.add_argument("--pack", default=PACK, help="the pack file to check")
    args = parser.parse_args()
    if not os.path.exists(args.pack):
        sys.exit("No pack at %s" % args.pack)

    pack, problems = check(args.pack)
    print("%s: %d classes, version %s" % (pack.get("name", os.path.basename(args.pack)),
                                         len(pack.get("classes", [])), pack.get("version")))
    print(index_line(pack, args.pack))
    print("problems: %d" % len(problems))
    for line in problems:
        print("  " + line)
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
