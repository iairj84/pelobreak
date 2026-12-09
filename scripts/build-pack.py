#!/usr/bin/env python3
"""Build an instructor's class pack from the timestamped plans in video descriptions.

GCN Training writes the whole session into the description, segment by segment:

    00:00 - 2 mins @ 2/10 (90 rpm)
    02:00 - 1 mins @ 5/10 (90 rpm)
    03:00 - 2 mins @ 7/10 (90 rpm)

That is an effort out of ten and a cadence, which is exactly what a class needs, and
it is written by the channel, not guessed from speech. Some channels write a share of
FTP instead ("45sec @ 78% FTP"); both are read.

Each video becomes one class, and the pack is one file the app can download. The
segments run from one time to the next, so a wrong word in the description cannot
move a segment, only rename it.

Usage, from the project root, with Python 3 and yt-dlp installed:

    python scripts/build-pack.py \
        --channel "https://www.youtube.com/@GCNTraining/videos" \
        --id gcn-training --name "GCN Training" --limit 10

    # one video, when you want to check the reading first:
    python scripts/build-pack.py --video g3ZdqBdyoU8 --id test --name "Test" --dry-run

It writes packs/<id>.json and updates packs/index.json. Nothing is written until a
class has at least four timed segments and at least one target.
"""

import argparse
import datetime
import json
import os
import re
import subprocess
import sys
import urllib.request

USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0 Safari/537.36"
)

# "0:10", "1:02:03", then a separator and the words.
STAMP = re.compile(r"^\s*(\d{1,2}):(\d{2})(?::(\d{2}))?\s*[-–—:]?\s*(.*)$")

# "3 mins @ 3/10 (90 rpm)": a plan line that carries its own length instead of a clock time.
LENGTH_LINE = re.compile(r"^\s*(?:[-–•]\s*)?(\d+(?:\.\d+)?)\s*(mins?|minutes?|secs?|seconds?)\b(.*)$", re.I)
LENGTH_MIN_SEC = re.compile(r"^\s*(\d+)\s*(?:min|minute)s?\s*(\d+)\b", re.I)

EFFORT_SPAN = re.compile(r"(\d{1,2})\s*/\s*10\s*[-–]\s*(\d{1,2})\s*/\s*10")
EFFORT = re.compile(r"(\d{1,2})\s*/\s*10\b")
FTP_RANGE = re.compile(r"(\d{1,3})\s*-\s*(\d{1,3})\s*%")
FTP_ONE = re.compile(r"(\d{1,3})\s*%")
CADENCE = re.compile(r"(\d{2,3})\s*rpm")
ZONE = re.compile(r"\bzone\s*(\d)\b")
LEVEL = re.compile(r"\blevel\s*(\d{1,2})\b")

CATEGORIES = [
    ("hiit", ("hiit", "tabata", "sprint", "anaerobic", "vo2")),
    ("climb", ("climb", "hill")),
    ("intervals", ("interval", "threshold", "over-under", "pyramid")),
    ("endurance", ("endurance", "easy", "steady", "fat burning", "calorie", "recovery")),
]


def http_get(url):
    request = urllib.request.Request(
        url, headers={"User-Agent": USER_AGENT, "Accept-Language": "en-US,en;q=0.9"},
    )
    return urllib.request.urlopen(request, timeout=45).read().decode("utf-8", "replace")


def channel_video_ids(channel_url, limit):
    """The newest videos on a channel, in the order the channel lists them.

    yt-dlp pages a whole channel, where the plain page stops at thirty. It reads only the
    list, not a video, so this costs seconds even for a channel with hundreds.
    """
    url = channel_url if channel_url.rstrip("/").endswith("videos") else channel_url.rstrip("/") + "/videos"
    result = subprocess.run(
        [sys.executable, "-m", "yt_dlp", "--flat-playlist", "--playlist-end", str(limit),
         "--print", "%(id)s", url],
        capture_output=True, text=True, errors="replace",
    )
    ids = [line.strip() for line in result.stdout.splitlines() if re.fullmatch(r"[A-Za-z0-9_-]{11}", line.strip())]
    if not ids:
        sys.exit("Could not list that channel. Check the link.")
    return list(dict.fromkeys(ids))


def video_info(video_id):
    """yt-dlp's view of one video: title, length, description.

    A timeout, because one slow video must not hold up a channel of two hundred: a stuck
    download would leave the whole run waiting with nothing on screen.
    """
    try:
        result = subprocess.run(
            [sys.executable, "-m", "yt_dlp", "--skip-download", "-J",
             "--socket-timeout", "15", "--retries", "2", video_id],
            capture_output=True, text=True, errors="replace", timeout=90,
        )
    except subprocess.TimeoutExpired:
        return None
    if result.returncode != 0:
        return None
    try:
        return json.loads(result.stdout)
    except ValueError:
        return None


def timed_lines(description):
    """[(seconds, label)] from the timestamped lines of a description."""
    out = []
    for line in (description or "").splitlines():
        match = STAMP.match(line)
        if not match:
            continue
        if match.group(3):
            hours, minutes, seconds = int(match.group(1)), int(match.group(2)), int(match.group(3))
        else:
            hours, minutes, seconds = 0, int(match.group(1)), int(match.group(2))
        label = match.group(4).strip()
        # A bare "00:00" line with nothing after it is a chapter list for the player,
        # not a segment of the plan.
        if not label and out:
            continue
        out.append((hours * 3600 + minutes * 60 + seconds, label))
    # Drop a repeated time, which some descriptions have for the same segment.
    deduped = []
    for seconds, label in out:
        if deduped and deduped[-1][0] == seconds:
            continue
        deduped.append((seconds, label))
    return deduped


def targets(label):
    """What one line asks for: (effort, ftp share, zone, cadence)."""
    text = label.lower()
    effort = None
    ftp = None
    zone = None
    cadence = None

    span = EFFORT_SPAN.search(text)
    hit = None if span else (EFFORT.search(text) or LEVEL.search(text))
    if span:
        low, high = int(span.group(1)), int(span.group(2))
        effort = max(1, min(10, round((low + high) / 2)))
    elif hit:
        value = int(hit.group(1))
        if 1 <= value <= 10:
            effort = value
    if effort is None:
        span = FTP_RANGE.search(text)
        single = FTP_ONE.search(text)
        if span:
            low, high = int(span.group(1)), int(span.group(2))
            ftp = round((low + high) / 200, 2)
        elif single and 40 <= int(single.group(1)) <= 160:
            ftp = round(int(single.group(1)) / 100, 2)
    if effort is None and ftp is None:
        hit = ZONE.search(text)
        if hit:
            zone = int(hit.group(1))
    hit = CADENCE.search(text)
    if hit:
        value = int(hit.group(1))
        if 40 <= value <= 130:
            cadence = (max(40, value - 3), min(130, value + 3))
    return effort, ftp, zone, cadence


def name_for(label):
    """A short segment name: the words of the line, or the effort."""
    words = re.sub(r"[^A-Za-z& ]+", " ", label).split()
    words = [word for word in words if word.lower() not in ("ftp", "rpm", "mins", "min", "secs", "sec", "of")]
    if len(words) >= 2:
        return " ".join(words[:4]).strip().title()
    return ""


def category_for(title):
    text = title.lower()
    for key, words in CATEGORIES:
        if any(word in text for word in words):
            return key
    return "intervals"


def slug(text):
    return re.sub(r"-+", "-", re.sub(r"[^a-z0-9]+", "-", text.lower())).strip("-")


def segment_for(label, seconds):
    """One segment from its line and its length."""
    effort, ftp, zone, cadence = targets(label)
    name = name_for(label) or ("Effort %d" % effort if effort else "Ride")
    segment = {"name": name, "seconds": seconds}
    if effort:
        segment["effort"] = effort
    elif ftp:
        segment["ftp"] = ftp
    elif zone:
        segment["zone"] = zone
    if cadence:
        segment["cadence"] = [cadence[0], cadence[1]]
    if label:
        segment["cue"] = label[:60]
    return segment


def segments_from_stamps(stamps, duration):
    """Segments from a plan written as clock times: each one runs to the next."""
    segments = []
    for index, (start, label) in enumerate(stamps):
        end = stamps[index + 1][0] if index + 1 < len(stamps) else duration
        seconds = int(end - start)
        if seconds > 0:
            segments.append(segment_for(label, seconds))
    return segments


def segments_from_lengths(description, duration):
    """Segments from a plan written as lengths, with no clock times.

    Older GCN sessions list the whole plan as "3 mins @ 3/10 (90 rpm)" and leave the
    times out. The lengths then add up to the video, which is the check that the plan is
    complete: a plan that does not add up is short of a warm-up or a block, and the
    video is skipped rather than shipped with segments that do not match it.
    """
    segments = []
    for line in (description or "").splitlines():
        match = LENGTH_LINE.match(line)
        if not match:
            continue
        effort, ftp, zone, _ = targets(match.group(3))
        if not (effort or ftp or zone):
            continue
        seconds = length_seconds(match)
        if seconds > 0:
            segments.append(segment_for(match.group(3).strip(), seconds))
    if len(segments) < 4:
        return None
    total = sum(segment["seconds"] for segment in segments)
    if duration <= 0 or abs(total - duration) > max(90, duration * 0.05):
        return None
    return segments


def length_seconds(match):
    """The seconds a line asks for: "3 mins", "0.5 mins", "25 sec", "1 min 35"."""
    amount = float(match.group(1))
    if match.group(2).lower().startswith("s"):
        return int(round(amount))
    min_sec = LENGTH_MIN_SEC.match(match.group(0))
    if min_sec:
        return int(min_sec.group(1)) * 60 + int(min_sec.group(2))
    return int(round(amount * 60))


def class_from_video(info, pack_name):
    """One class from one video, or None when the description holds no plan."""
    description = info.get("description") or ""
    duration = int(info.get("duration") or 0)
    if duration <= 0:
        return None

    stamps = timed_lines(description)
    segments = segments_from_stamps(stamps, duration) if len(stamps) >= 4 else []
    if len(segments) < 4:
        segments = segments_from_lengths(description, duration) or []

    if len(segments) < 4:
        return None
    if not any("effort" in s or "ftp" in s or "zone" in s for s in segments):
        return None

    total = sum(segment["seconds"] for segment in segments)
    minutes = total // 60
    title = (info.get("title") or "").strip()
    # The name starts with the length, so a length already in the title is dropped.
    short = re.sub(r"^\s*\d{1,3}\s*[- ]?\s*(?:min|mins|minute|minutes)\b[\s:-]*", "", title, flags=re.I)
    # A heading split by a bar or a comma often ends with the length again
    # ("Fast Paced Cadence Variations! | 25 Minute ..."). That part is dropped.
    pieces = [piece.strip(" ,") for piece in re.split(r"\s*[|]\s*|,\s*", short)]
    pieces = [piece for piece in pieces if piece and not re.match(
        r"^\d{1,3}\s*[- ]?\s*(?:min|mins|minute|minutes)\b", piece, re.I)]
    short = ", ".join(pieces).strip(" ,") or title
    if len(short) > 46:
        short = short[:46].rsplit(" ", 1)[0].rstrip(" ,")
    words = slug(short).split("-")[:5]
    class_id = "%s-%s-%d" % (slug(pack_name).split("-")[0], "-".join(words).strip("-"), minutes)
    return {
        "id": class_id,
        "name": "%d min %s" % (minutes, short),
        "description": "Plan read from the class description. Check each segment before you ride.",
        "category": category_for(title),
        "pack": pack_name,
        "segments": segments,
        "video": {"youtube": info.get("id")},
    }


def read_index(path):
    if not os.path.exists(path):
        return {"packs": []}
    with open(path, encoding="utf-8") as handle:
        return json.load(handle)


def write_json(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(data, handle, indent=2, ensure_ascii=False)
        handle.write("\n")


def main():
    parser = argparse.ArgumentParser(description="Build an instructor's class pack from video descriptions.")
    parser.add_argument("--channel", help="channel link, e.g. https://www.youtube.com/@GCNTraining/videos")
    parser.add_argument("--video", help="one video id instead of a channel")
    parser.add_argument("--limit", type=int, default=10, help="how many of the newest videos to read")
    parser.add_argument("--id", dest="pack_id", required=True, help="pack id, e.g. gcn-training")
    parser.add_argument("--name", dest="pack_name", required=True, help="pack name, e.g. GCN Training")
    parser.add_argument("--out", default="packs", help="folder for the pack and its index")
    parser.add_argument("--version", type=int, default=0, help="pack version; one more than the last by default")
    parser.add_argument(
        "--split-at", type=float, default=0,
        help="minutes: write two packs, at or under this length and over it, instead of one",
    )
    parser.add_argument("--dry-run", action="store_true", help="print what was found, write nothing")
    args = parser.parse_args()

    if not args.channel and not args.video:
        sys.exit("Give --channel or --video.")

    if args.video:
        ids = [args.video]
    else:
        ids = channel_video_ids(args.channel, args.limit)
    print("%d video(s) to read from %s" % (len(ids), args.channel or args.video))

    classes = []
    for number, video_id in enumerate(ids, start=1):
        info = video_info(video_id)
        if not info:
            print("  %2d. %s  could not be read" % (number, video_id))
            continue
        built = class_from_video(info, args.pack_name)
        if not built:
            print("  %2d. %s  no plan in the description" % (number, video_id))
            continue
        if any(other["id"] == built["id"] for other in classes):
            print("  %2d. %-52s already in the pack" % (number, built["name"][:52]))
            continue
        classes.append(built)
        total = sum(segment["seconds"] for segment in built["segments"])
        print("  %2d. %-52s %2d segments, %2d min" % (
            number, built["name"][:52], len(built["segments"]), total // 60), flush=True)

    if not classes:
        sys.exit("No class came out of these videos.")

    index_path = os.path.join(args.out, "index.json")
    index = read_index(index_path)
    today = datetime.date.today().isoformat()

    def length(built):
        return sum(segment["seconds"] for segment in built["segments"])

    if args.split_at:
        cut = args.split_at * 60
        label = int(args.split_at) - 1
        groups = [
            ("%s-short" % args.pack_id, "%s \u00b7 %d min and under" % (args.pack_name, label),
             [c for c in classes if length(c) <= cut]),
            ("%s-long" % args.pack_id, "%s \u00b7 Over %d min" % (args.pack_name, label),
             [c for c in classes if length(c) > cut]),
        ]
    else:
        groups = [(args.pack_id, args.pack_name, classes)]

    written = []
    for pack_id, pack_name, members in groups:
        if not members:
            print("\n%s: no classes, not written" % pack_name)
            continue
        previous = next((pack for pack in index.get("packs", []) if pack.get("id") == pack_id), None)
        version = args.version or ((previous or {}).get("version", 0) + 1)
        for built in members:
            built["pack"] = pack_name
        pack = {
            "id": pack_id,
            "name": pack_name,
            "version": version,
            "updated": today,
            "source": args.channel or args.video,
            "classes": members,
        }
        entry = {
            "id": pack_id,
            "name": pack_name,
            "version": version,
            "classes": len(members),
            "updated": today,
            "file": "%s.json" % pack_id,
            "source": args.channel or args.video,
        }
        index["packs"] = [item for item in index.get("packs", []) if item.get("id") != pack_id]
        index["packs"].insert(0, entry)
        written.append((pack_id, pack_name, members, version, pack))

        print("\n%s: %d classes, %d segments, version %d" % (
            pack_name, len(members), sum(len(c["segments"]) for c in members), version))
        for built in members:
            print("  %-52s %3d min  %s" % (built["name"][:52], length(built) // 60, built["id"]))

    if args.dry_run:
        print("\nDry run: nothing written.")
        return
    for pack_id, _, _, _, pack in written:
        write_json(os.path.join(args.out, "%s.json" % pack_id), pack)
    write_json(index_path, index)
    print("\nWrote %d pack(s) and %s" % (len(written), index_path))


if __name__ == "__main__":
    main()
