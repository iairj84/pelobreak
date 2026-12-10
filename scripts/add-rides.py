"""Read every ride left into the pack, retrying through YouTube blocks.

Each pass builds the list again: the rides the probe could read, that are not
in the pack and that no earlier pass tried. A pass that ends on a block message
marks nothing, waits, and runs the same rides again. A pass that runs through
marks all its rides, so a bad ride costs one attempt only.

The probe report, the ride list, the tried list and the log default to the
system temp folder; pass --probe, --list, --tried and --log to put them
somewhere else.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
READER = os.path.join(HERE, "splash-targets.py")
TEMP = tempfile.gettempdir()
FILLER = {"indoor", "cycling", "workout", "class", "ride", "min", "minute",
          "minutes", "cardio", "stationary", "bike"}
BLOCK = ("not a bot", "HTTP Error 403", "HTTP Error 429", "Sign in to confirm")


def say(log_path, text):
    line = "%s  %s" % (time.strftime("%H:%M:%S"), text)
    print(line, flush=True)
    with open(log_path, "a", encoding="utf-8") as handle:
        handle.write(line + "\n")


def tried(tried_path):
    if not os.path.exists(tried_path):
        return set()
    with open(tried_path, encoding="utf-8") as handle:
        return {line.strip() for line in handle if line.strip()}


def slug(title):
    """The three words an id is made from: no length word, no filler word."""
    trimmed = re.sub(r"^\s*\d+\s*-?\s*(?:minutes?|mins?)\b[\s.:|-]*", "", title, flags=re.I)
    words = [word for word in re.sub(r"[^A-Za-z0-9]+", " ", trimmed).split()
             if word.lower() not in FILLER]
    return "-".join(words[:3]).lower() or "ride"


def category(title):
    text = title.lower()
    if re.search(r"liit|recovery|low intensity|steady", text):
        return "endurance"
    if re.search(r"hiit|circuit|superset|sprint|max", text):
        return "hiit"
    return "intervals"


def build_list(args):
    """(lines, untitled) for the rides left to read, best read ratio first.

    A ride with no title is left out: an id built from a blank title says
    nothing about the ride. A ride where more than one number in ten was
    unread is left out too, so no class is built on a guess. A ride the probe
    has no read count for (an old report) cannot pass that gate, so it waits
    for a new probe.
    """
    with open(args.probe, encoding="utf-8") as handle:
        report = json.load(handle)
    with open(args.pack_file, encoding="utf-8") as handle:
        classes = json.load(handle)["classes"]
    have = {item.get("video", {}).get("youtube") for item in classes}
    taken = {item["id"] for item in classes}
    done = tried(args.tried)
    rows, untitled = [], []
    for item in report:
        boxes, read = item.get("boxes") or 0, item.get("read") or 0
        if item["video"] in have or item["video"] in done:
            continue
        if boxes < 5 or read < 0.9 * boxes:
            continue
        if not (item.get("title") or "").strip():
            untitled.append(item["video"])
            continue
        rows.append((read / boxes, item))
    rows.sort(key=lambda pair: -pair[0])

    lines, used = [], set()
    for ratio, item in rows:
        minutes = max(1, int(item.get("seconds", 0)) // 60)
        base = "kaleigh-%s-%d" % (slug(item["title"]), minutes)
        class_id, number = base, 2
        while class_id in taken or class_id in used:
            class_id, number = "%s-%d" % (base, number), number + 1
        used.add(class_id)
        lines.append("%s|%s|%s" % (item["video"], class_id, category(item["title"])))
    return lines, untitled


def main():
    parser = argparse.ArgumentParser(
        description="Read every readable ride into a pack, sleeping out YouTube blocks.")
    parser.add_argument("--pack-file", default=os.path.join(ROOT, "packs", "kaleigh-short.json"),
                        help="pack to add the rides to")
    parser.add_argument("--pack-name", default="Kaleigh Cohen \u00b7 Up to 25 min",
                        help="the pack's name, written on each class")
    parser.add_argument("--probe", default=os.path.join(TEMP, "probe-all.json"),
                        help="probe report: which rides the reader could see")
    parser.add_argument("--list", default=os.path.join(TEMP, "batch-rest.txt"),
                        help="ride list this script writes for each pass")
    parser.add_argument("--tried", default=os.path.join(TEMP, "batch-rest-tried.txt"),
                        help="rides already tried in an earlier pass")
    parser.add_argument("--log", default=os.path.join(TEMP, "batch-rest.log"),
                        help="log file")
    parser.add_argument("--pace", type=float, default=45.0,
                        help="seconds to wait between rides; YouTube blocks a fast run")
    parser.add_argument("--retry-wait", type=int, default=180,
                        help="seconds to wait before a refused ride is tried again")
    parser.add_argument("--block-wait", type=int, default=1800,
                        help="seconds to wait when a pass gains nothing and YouTube blocks")
    parser.add_argument("--max-passes", type=int, default=40, help="most passes to run")
    args = parser.parse_args()

    for number in range(1, args.max_passes + 1):
        lines, untitled = build_list(args)
        if untitled:
            say(args.log, "%d rides have no title in the probe, so no id was built: %s"
                % (len(untitled), " ".join(untitled)))
        if not lines:
            say(args.log, "no rides left to read")
            break
        with open(args.list, "w", encoding="utf-8") as handle:
            handle.write("\n".join(lines) + "\n")
        start = os.path.getsize(args.log) if os.path.exists(args.log) else 0
        with open(args.pack_file, encoding="utf-8") as handle:
            before = len(json.load(handle)["classes"])
        say(args.log, "pass %d: %d rides, %d classes in the pack" % (number, len(lines), before))
        with open(args.log, "a", encoding="utf-8") as out:
            subprocess.run([sys.executable, READER, "--batch", args.list,
                            "--pack-file", args.pack_file, "--pack-name", args.pack_name,
                            "--pace", str(args.pace), "--retry-wait", str(args.retry_wait)],
                           cwd=ROOT, stdout=out, stderr=subprocess.STDOUT)
        with open(args.log, encoding="utf-8", errors="replace") as handle:
            text = handle.read()[start:]
        with open(args.pack_file, encoding="utf-8") as handle:
            after = len(json.load(handle)["classes"])
        # Slow down only when the pass gained nothing and YouTube said why.
        blocked = after == before and any(word in text for word in BLOCK)
        say(args.log, "pass %d done, %d classes in the pack%s"
            % (number, after, ", blocked" if blocked else ""))
        if blocked:
            say(args.log, "waiting %d minutes for the block to lift" % (args.block_wait // 60))
            time.sleep(args.block_wait)
            continue
        with open(args.tried, "a", encoding="utf-8") as handle:
            for line in lines:
                handle.write(line.split("|")[0] + "\n")
    say(args.log, "run finished")


if __name__ == "__main__":
    main()
