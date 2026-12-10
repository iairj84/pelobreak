#!/usr/bin/env python3
"""Read a YouTube class's captions and turn the instructor's callouts into targets.

A YouTube class has no resistance or cadence data, so the bike shows nothing to
follow. This script reads the auto captions instead, finds the callouts ("find
seven", "eight out", "add one up to an eight", "pace in the 80s", "5 10 RPMs")
and builds the segments they describe:

    0:09-0:31  Ride    R 42  C 80-86  exact      Find seven. Turn it up here.
    0:31-1:25  Ride    R 42  C 85-96  relative   speed. 5 10 RPMs.

It prints the plan as a review grid. Read the grid, note what it got wrong, then
add --write to save a class file. Nothing is saved without that flag.

Usage, from the project root, with Python 3 and yt-dlp installed:

    python scripts/youtube-callouts.py "https://www.youtube.com/watch?v=YcJgZ0vZlgg"

    # keep the plan as a class the bike can load:
    python scripts/youtube-callouts.py <link> --name "30 min Classic Power" \\
        --minutes 30 --write ride/src/main/assets/workouts/pb-youtube-classic-power-30.json

    # reuse captions you already have, with no network:
    python scripts/youtube-callouts.py --transcript captions.json3

Notes for the class file it writes:
  * the name's first two words must be "<minutes> min" for the app's own tests,
  * the file name must equal the class id,
  * resistance is written on the bike's 0-100 knob scale, never above 70.

Scale: single numbers up to ten are read as a one-to-ten effort scale (Kaleigh
Cohen and most YouTube spin classes use it). Those are written as "effort", not
as resistance, so the bike shows the rider's own saved numbers from the effort
class. The knob numbers in the grid come from EFFORT_TO_KNOB, a starting point
for a rider who has not saved any yet. A class that says "resistance 45" is read
as the knob number and left alone; --resistance writes knob numbers for a 1-10
class instead of efforts.
"""

import argparse
import datetime
import json
import os
import re
import subprocess
import sys
import tempfile
import time

# A one-to-ten effort scale, mapped to the bike's knob. The steps come from what
# instructors publish: six is "moderately light", eight is "moderately heavy",
# ten is "very heavy" but still smooth. Her ten is not the top of the knob,
# because nobody holds 100 for a song.
EFFORT_TO_KNOB = {1: 14, 2: 18, 3: 22, 4: 26, 5: 30, 6: 36, 7: 42, 8: 48, 9: 56, 10: 64}
KNOB_LOW, KNOB_HIGH = 12, 70
CADENCE_LOW, CADENCE_HIGH = 50, 120

# A change that arrives sooner than this after the last one is folded into the
# same segment, so a spoken repeat ("eight ... eight out") does not split it.
MIN_SEGMENT_SECONDS = 12

WORDS = {
    "one": 1, "two": 2, "three": 3, "four": 4, "five": 5,
    "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10,
    "eleven": 11, "twelve": 12, "fifteen": 15, "twenty": 20,
}
DECADES = {"sixties": 60, "seventies": 70, "eighties": 80, "nineties": 90}

# Words that name a segment. Only warm up and cool down: they mark a real
# phase, and they are said in a way that is hard to misread. Drill words like
# "sprint" and "climb" are left out on purpose, because they also turn up in
# ordinary talk and a wrong name costs more than a plain one.
NAMES = [
    ("cool down", "Cool down"), ("cooldown", "Cool down"), ("cool it down", "Cool down"),
    ("warm up", "Warm up"), ("warmup", "Warm up"),
]


# ---------------------------------------------------------------- captions ---

def fetch_captions_file(url, out_dir, quiet=False):
    """Download the English captions into out_dir. Returns (path or None, error text).

    A copy already in out_dir is used again, so a second run of a pack costs no
    requests for the videos it read before.
    """
    os.makedirs(out_dir, exist_ok=True)
    for name in sorted(os.listdir(out_dir)):
        if name.startswith("captions."):
            return os.path.join(out_dir, name), ""
    command = [
        sys.executable, "-m", "yt_dlp",
        "--skip-download", "--write-auto-subs", "--write-subs",
        "--sub-langs", "en.*", "--sub-format", "json3/vtt/best",
        "-o", os.path.join(out_dir, "captions.%(ext)s"), url,
    ]
    if not quiet:
        print("Reading the captions from YouTube ...")
    result = subprocess.run(command, capture_output=True, text=True, errors="replace")
    files = sorted(name for name in os.listdir(out_dir) if name.startswith("captions."))
    if files:
        return os.path.join(out_dir, files[0]), ""
    tail = (result.stderr or result.stdout).strip().splitlines()[-6:]
    return None, "\n  ".join(tail)


def fetch_captions(url, keep_dir=None):
    """Download the English captions as JSON3 and return the file path."""
    if not url:
        sys.exit("Give a YouTube link, or --transcript with captions you already have.")
    path, error = fetch_captions_file(url, keep_dir or tempfile.mkdtemp(prefix="pb-captions-"))
    if path:
        return path
    sys.exit("yt-dlp found no English captions for this video:\n  " + error)


def video_duration(url):
    """The video's length in seconds, or 0 when YouTube will not say."""
    result = subprocess.run(
        [sys.executable, "-m", "yt_dlp", "--skip-download", "-O", "%(duration)s", url],
        capture_output=True, text=True, errors="replace",
    )
    try:
        return float(result.stdout.strip().splitlines()[-1])
    except (ValueError, IndexError):
        return 0.0


def read_transcript(path):
    """Return [(seconds, text)] from a JSON3, VTT or SRT file."""
    raw = open(path, encoding="utf-8", errors="replace").read()
    if raw.lstrip().startswith("{"):
        return read_json3(raw)
    if "-->" in raw:
        return read_cues(raw)
    sys.exit("This file is not JSON3, VTT or SRT captions.")


def read_json3(raw):
    data = json.loads(raw)
    lines = []
    for event in data.get("events", []):
        text = "".join(piece.get("utf8", "") for piece in event.get("segs") or [])
        text = text.replace("\n", " ")
        if text.strip():
            lines.append((event.get("tStartMs", 0) / 1000.0, text))
    return lines


def read_cues(raw):
    lines = []
    for block in re.split(r"\n\s*\n", raw.replace("\r\n", "\n")):
        stamp = re.search(r"(\d{2}):(\d{2}):(\d{2})[.,](\d{3})\s*-->", block)
        if not stamp:
            continue
        hours, minutes, seconds, millis = (int(part) for part in stamp.groups())
        body = " ".join(
            line.strip() for line in block.splitlines()
            if line.strip() and "-->" not in line and not line.strip().isdigit()
        )
        if body:
            lines.append((hours * 3600 + minutes * 60 + seconds + millis / 1000.0, body))
    return lines


# ------------------------------------------------------------------ parsing ---

def normalise(text):
    """Lower case, number words as digits, and junk removed."""
    text = text.lower()
    text = re.sub(r"\[[^\]]*\]", " ", text)          # [music], [sighs]
    text = text.replace(">>", " ")
    text = re.sub(r"\b\w+'s\b", " ", text)             # "one's heavy" is not a gear
    text = re.sub(r"\b(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\b\s*(?:one|position|gear)?\b", " ", text)
    text = re.sub(r"\b(\w+?)ies\b", lambda m: " %ds" % DECADES[m.group(1) + "ies"] if (m.group(1) + "ies") in DECADES else m.group(0), text)
    text = re.sub(r"\b(" + "|".join(DECADES) + r")\b", lambda m: str(DECADES[m.group(1)]), text)
    text = re.sub(r"\b(" + "|".join(WORDS) + r")\b", lambda m: str(WORDS[m.group(1)]), text)
    text = text.replace("%", " percent ")
    text = re.sub(r"[^a-z0-9 ]", " ", text)
    return re.sub(r"\s+", " ", text).strip()


def sentences(lines):
    """Join caption chunks into sentences, split on pauses, ">>" and length."""
    out, start, words = [], None, []
    last_end = 0.0
    for seconds, text in lines:
        gap = seconds - last_end
        for piece in re.split(r"(>>)", text):
            if piece == ">>":
                if words:
                    out.append((start, " ".join(words)))
                words, start = [], None
                continue
            if not piece.strip():
                continue
            if start is None:
                start = seconds
            words.extend(piece.split())
        last_end = seconds + 1.5
        if words and (len(words) > 20 or gap > 2.0):
            out.append((start, " ".join(words)))
            words, start = [], None
    if words:
        out.append((start, " ".join(words)))
    return out


def callouts(lines):
    """Return [(seconds, kind, value, spoken words)] in time order."""
    found = []
    for seconds, raw in sentences(lines):
        text = normalise(raw)
        if text:
            for kind, value in read_targets(text):
                found.append((seconds, kind, value, raw.strip()))
    return found


def read_targets(text):
    """Pull every target out of one sentence as (kind, value) pairs."""
    results = []
    # "4 3 2 1" is a countdown, "1 2" is a pedal stroke, "45 seconds" a duration
    # and "95 percent" a heart rate. None of them is a gear.
    text = re.sub(r"\b\d+(?:st|nd|rd|th)\b", " ", text)          # "third one" is not a gear
    # A countdown, with or without "and" between the numbers: "four three two and one".
    text = re.sub(r"\b\d\b(?:\s*,?\s*(?:and\s+)?\d\b)+", " ", text)
    text = re.sub(r"\b\d{1,3}\s*(seconds?|minutes?|secs?|mins?|percent|to go)\b", " ", text)

    name = read_name(text)
    if name:
        results.append(("name", name))

    cadence = read_cadence(text)
    if cadence:
        results.append(("cad", cadence))

    resistance = read_resistance(text)
    if resistance:
        results.append(("res", resistance))
    return results


def read_name(text):
    """A segment name, only from the start of a short sentence."""
    words = text.split()
    if len(words) > 5:
        return None
    head = " ".join(words[:3])
    for key, label in NAMES:
        if key in head:
            return label
    return None


def read_cadence(text):
    """A cadence range, or a change to the current one, in rpm."""
    pair = re.search(r"\b(?:add|increase|pick it up|up)?\s*(\d{1,2})\s+(?:to\s+)?(\d{1,2})\s*rpms?\b", text)
    if pair:
        return ("add", int(pair.group(1)), int(pair.group(2)))
    single = re.search(r"\b(\d{1,2})\s*rpms?\b", text)
    if single:
        value = int(single.group(1))
        if value >= 40:
            return ("range", value, value + 5)
        return ("add", value, value)
    decade = re.search(r"\b(\d0) s\b|\b(\d0)s\b", text)
    if decade:
        value = int(decade.group(1) or decade.group(2))
        return ("range", value, value + 6)
    return None


# A bare number is only a gear when no noun makes it something else.
NOT_A_GEAR = re.compile(
    r"\b(?:thing|things|song|songs|second|seconds|minute|minutes|more|percent|time|times|way|ways"
    r"|set|sets|round|rounds|stomp|stomps|thirds|count|counts|pedal|pedals|breath|breaths)\b")


def is_drill(text, weak=True):
    """True for a movement drill: "up two, back two", "take it back".

    Those count pedal strokes, change position or rewind the song. They are not
    gears. The weak rule (a number next to "up" or "back") is only checked after
    the plain callouts, so "back up, back, up. Find eight" still reads.
    """
    if "take it back" in text or "position" in text or "switch" in text:
        return True
    if not weak:
        return False
    return bool(re.search(r"(?:\b(?:up|back)\b\s*\d)|(?:\d\s*(?:up|back)\b)", text))


def read_resistance(text):
    """A resistance number, or a step from the current one, in the video's scale."""
    if is_drill(text, weak=False):
        return None
    explicit = re.search(r"\b(?:resistance|gear|tension|knob)\s*(?:at|to|of|is)?\s*(\d{1,3})\b", text)
    if explicit:
        return ("set", int(explicit.group(1)))
    exact_pair = re.search(r"\bresistance\s+(\d{1,3})\s*(?:to|-)\s*(\d{1,3})\b", text)
    if exact_pair:
        low, high = sorted((int(exact_pair.group(1)), int(exact_pair.group(2))))
        return ("range", low, high)

    for pattern in (
        r"\b(?:find|hold|set|take it up to|turn it up to|up to|down to|into|reach|next is|next up|here comes|we're at|back to)\s+(?:an?\s+)?(\d{1,3})\b",
        # "at your six", "bring it to your seven": her usual way of naming a gear.
        r"\b(?:at|to|on|into)\s+your\s+(\d{1,2})\b",
        # "find that nine", "hold the eight", "maintain seven".
        r"\b(?:find|hold|maintain|keep|stay at)\s+(?:that|your|the)\s+(\d{1,2})\b",
        # "drop it to a six", "turn it down to a five".
        r"\b(?:drop|bring|ease|take|turn)\s+it\s+(?:down\s+)?(?:to\s+)?(?:an?\s+)?(\d{1,2})\b",
        r"\bup\s+one\s+to\s+(?:your\s+)?(\d{1,2})\b",
        # "find nine" is often written "fine nine" by the captions.
        r"\bfine\s+(\d{1,2})\b",
        r"\b(\d{1,2})\s+out\b",
        r"\badd\s+(?:\d{1,2}\s+)?(?:up\s+)?to\s+(?:an?\s+)?(\d{1,2})\b",
    ):
        hit = re.search(pattern, text)
        if hit and 1 <= int(hit.group(1)) <= 100:
            return ("set", int(hit.group(1)))

    if is_drill(text):
        return None

    if re.search(r"\b(?:take it off|take one off|back it off|ease off|take it down)\b", text):
        return ("add", -1)
    step = re.search(r"\b(?:add|take it up|turn it up|pick it up)\s+(?:another\s+)?(\d{1,2})\b", text)
    if step:
        return ("add", int(step.group(1)))
    if re.search(r"\b(?:add another|one more|add one)\b", text):
        return ("add", 1)

    # No verb: only the number a sentence opens with counts ("seven right now").
    # A number at the end of a longer sentence is usually a time ("go only 10"),
    # and a bare one, two or three is usually the tail of a countdown, so both
    # come back as "bare" and build() decides.
    numbers = re.findall(r"\b(\d{1,3})\b", text)
    words = text.split()
    if len(words) > 1 and numbers and words[0].isdigit() and not NOT_A_GEAR.search(text):
        value = int(numbers[0])
        if 1 <= value <= 12:
            return ("bare", value)
    return None


# ----------------------------------------------------------------- building ---

def knob_for(value, small_scale):
    """The bike's knob number for a resistance callout."""
    if small_scale:
        return EFFORT_TO_KNOB[max(1, min(10, value))]
    return max(KNOB_LOW, min(KNOB_HIGH, value))


def uses_small_scale(callout_list):
    """True when the class speaks in gears up to ten, not in knob numbers."""
    values = sorted(value[1] for _, kind, value, _ in callout_list
                    if kind == "res" and value[0] in ("set", "range", "bare"))
    return bool(values) and values[len(values) // 2] <= 10


def build(callout_list, end_seconds, min_seconds):
    """Walk the callouts and return the segments between them."""
    small = uses_small_scale(callout_list)
    segments = []
    current = {"start": 0.0, "name": "Ride", "knob": None, "cadence": None, "effort": None,
               "spoken": "", "conf": "none"}

    def close_at(stop):
        stop = min(stop, end_seconds)
        segments.append(dict(
            start=current["start"], end=stop, seconds=max(0, round(stop - current["start"])),
            name=current["name"], knob=current["knob"], cadence=current["cadence"],
            effort=current["effort"], spoken=current["spoken"], conf=current["conf"],
        ))

    for seconds, kind, value, spoken in callout_list:
        if kind == "name":
            if seconds - current["start"] >= 30:
                close_at(seconds)
                current = dict(current, start=seconds, name=value)
            else:
                current["name"] = value
            continue

        if kind == "res":
            if value[0] == "bare":
                # A bare number is often the last word of a countdown ("four three
                # two one"). In a one-to-ten class, a bare one, two or three is
                # that countdown, not a gear, so the rider keeps the gear he has.
                if small and value[1] <= 3:
                    continue
                value = ("set", value[1])
            # A one-to-ten class cannot hold a gear of thirty, so a number that big
            # is something else in the sentence (a song, a time) and is dropped.
            # A step bigger than three is read the same way.
            if small and value[0] in ("set", "range") and not all(1 <= number <= 10 for number in value[1:]):
                continue
            if small and value[0] == "add" and abs(value[1]) > 3:
                continue
            effort = None
            if value[0] == "set":
                # A spoken gear is one number, but the knob has room, so give the
                # rider a two point window either side.
                point = knob_for(value[1], small)
                low = max(KNOB_LOW, point - 2)
                high = min(KNOB_HIGH, point + 2)
                effort = value[1] if small else None
                conf = "exact"
            elif value[0] == "range":
                first, second = knob_for(value[1], small), knob_for(value[2], small)
                low, high = min(first, second), max(first, second)
                conf = "exact"
            else:
                # A step: one effort point is about seven knob points on a
                # one-to-ten class, and one point on a 0-100 class.
                base = current["knob"][0] if current["knob"] else 40
                step = value[1] * 7 if small else value[1]
                low = high = max(KNOB_LOW, min(KNOB_HIGH, base + step))
                if small:
                    effort = max(1, min(10, (current["effort"] or 5) + value[1]))
                conf = "relative"
            effort = max(1, min(10, effort)) if effort else effort
            if (current["knob"], current["effort"]) != ((low, high), effort):
                current = advance(current, seconds, min_seconds, close_at,
                                  knob=(low, high), effort=effort, conf=conf, spoken=spoken)
            continue

        if kind == "cad":
            base = current["cadence"] or (80, 85)
            if value[0] == "add":
                low, high = base[0] + value[1], base[1] + value[2]
            else:
                low, high = value[1], value[2]
            low, high = max(CADENCE_LOW, low), min(CADENCE_HIGH, high)
            if current["cadence"] != (low, high):
                current = advance(current, seconds, min_seconds, close_at,
                                  cadence=(low, high), conf="exact" if value[0] == "range" else "relative",
                                  spoken=spoken)

    close_at(end_seconds)
    return carry_forward([segment for segment in segments if segment["seconds"] >= 1])


def advance(current, seconds, min_seconds, close_at, **change):
    """Start a new segment, or fold the change into the one that is running."""
    if seconds - current["start"] < min_seconds:
        return dict(current, **change)
    close_at(seconds)
    return dict(current, start=seconds, **change)


def carry_forward(segments):
    """A rider keeps the last gear until the next callout, so fill the gaps."""
    for index, segment in enumerate(segments):
        if segment["knob"] or segment["cadence"] or index == 0:
            continue
        previous = segments[index - 1]
        segment["knob"] = previous["knob"]
        segment["cadence"] = previous["cadence"]
        segment["effort"] = previous["effort"]
        segment["conf"] = "carried"
    return segments


# ------------------------------------------------------------------- output ---

def clock(seconds):
    return "%d:%02d" % (int(seconds) // 60, int(seconds) % 60)


def grid(segments):
    lines = []
    for segment in segments:
        gear = spread(segment["knob"], "R")
        if segment["effort"]:
            gear = "E%d %s" % (segment["effort"], gear)
        lines.append("%-13s %-9s %-12s %-8s %-9s %s" % (
            "%s-%s" % (clock(segment["start"]), clock(segment["end"])),
            segment["name"],
            gear,
            spread(segment["cadence"], "C"),
            segment["conf"],
            short(segment["spoken"], 40),
        ))
    return lines


def spread(pair, label):
    if not pair:
        return "-"
    return "%s %d" % (label, pair[0]) if pair[0] == pair[1] else "%s %d-%d" % (label, pair[0], pair[1])


def short(text, limit):
    text = " ".join(text.split())
    return text if len(text) <= limit else text[:limit - 3] + "..."


def you_tube_id(link):
    """The 11-character video id from any YouTube link, or "" when there is none."""
    match = re.search(r"(?:v=|youtu\.be/|embed/|shorts/|live/)([A-Za-z0-9_-]{11})", link or "")
    if match:
        return match.group(1)
    return link if re.fullmatch(r"[A-Za-z0-9_-]{11}", link or "") else ""


def as_class(segments, name, class_id, use_effort=True, video_id="", category="custom"):
    """The class file. A gear on a one-to-ten scale is written as an effort, so the
    bike shows the rider's own saved numbers for it instead of a guess."""
    body = []
    for segment in segments:
        entry = {"name": segment["name"], "seconds": max(5, segment["seconds"])}
        if use_effort and segment["effort"]:
            entry["effort"] = segment["effort"]
        elif segment["knob"]:
            entry["resistance"] = [segment["knob"][0], segment["knob"][1]]
        if segment["cadence"]:
            entry["cadence"] = [segment["cadence"][0], segment["cadence"][1]]
        if segment["spoken"]:
            entry["cue"] = short(segment["spoken"], 60)
        body.append(entry)
    data = {
        "id": class_id,
        "name": name,
        "description": "Targets read from the class captions. Check each segment before you ride.",
        "category": category,
        "segments": body,
    }
    if video_id:
        data["video"] = {"youtube": video_id}
    return data


# ------------------------------------------------------------------- packs ---

# A video is not a ride when its title names one of these, unless it also says
# "cycling workout" or "cycling class".
NOT_A_RIDE = (
    "strength", "dumbbell", "full body", "core", "abs", "oblique", "arms", "glute",
    "upper body", "lower body", "stretch", "mobility", "yoga", "pilates", "kettlebell",
    "gift", "recipe", "stew", "guide", "set up", "setup", "how to", "tutorial",
    "review", "tips", "mistakes", "explained",
)
IS_A_RIDE = re.compile(r"cycling|cycle|ride|spin|bike|resistance|seated|climb|sprint|hiit|metcon")

PACK_CATEGORIES = [
    ("hiit", ("hiit", "tabata", "sprint", "metcon", "anaerobic")),
    ("climb", ("climb", "hill")),
    ("intervals", ("interval", "pyramid", "circuit", "superset", "trise", "threshold")),
    ("endurance", ("endurance", "steady", "fat burn", "calorie", "recovery", "beginner")),
]


def slug(text):
    return re.sub(r"-+", "-", re.sub(r"[^a-z0-9]+", "-", text.lower())).strip("-")


def channel_rides(channel_url, limit):
    """[(video_id, views, seconds, title)] from a channel's Videos tab, newest first."""
    url = channel_url if channel_url.rstrip("/").endswith("videos") else channel_url.rstrip("/") + "/videos"
    result = subprocess.run(
        [sys.executable, "-m", "yt_dlp", "--flat-playlist", "--playlist-end", str(limit),
         "--print", "%(id)s|%(view_count)s|%(duration)s|%(title)s", url],
        capture_output=True, text=True, errors="replace",
    )
    found = []
    for line in result.stdout.splitlines():
        parts = line.split("|", 3)
        if len(parts) != 4 or not re.fullmatch(r"[A-Za-z0-9_-]{11}", parts[0]):
            continue
        try:
            found.append((parts[0], int(parts[1] or 0), int(parts[2]), parts[3].strip()))
        except ValueError:
            continue
    if not found:
        sys.exit("Could not list that channel. Check the link.")
    return found


def is_ride(title):
    text = title.lower()
    if any(word in text for word in NOT_A_RIDE) and "cycling workout" not in text and "cycling class" not in text:
        return False
    return bool(IS_A_RIDE.search(text))


def pack_title(title):
    """The class name without the length words, which the class carries itself."""
    short = re.sub(r"^\s*\d{1,3}\s*[- ]?\s*(?:min|mins|minute|minutes)\b[\s:-]*", "", title, flags=re.I)
    pieces = [piece.strip(" ,") for piece in re.split(r"\s*[|]\s*|,\s*", short)]
    pieces = [piece for piece in pieces if piece and not re.match(
        r"^\d{1,3}\s*[- ]?\s*(?:min|mins|minute|minutes)\b", piece, re.I)]
    short = ", ".join(pieces).strip(" ,") or title
    if len(short) > 46:
        short = short[:46].rsplit(" ", 1)[0].rstrip(" ,")
    return short


def category_for(title):
    text = title.lower()
    for key, words in PACK_CATEGORIES:
        if any(word in text for word in words):
            return key
    return "intervals"


def review_flags(segments, duration):
    """What a reader should look at before this class ships."""
    flags = []
    if len(segments) < 8:
        flags.append("%d segments only" % len(segments))
    geared = [segment for segment in segments if segment["knob"]]
    if len(geared) * 10 < len(segments) * 7:
        flags.append("gear on %d of %d segments" % (len(geared), len(segments)))
    paced = sum(1 for segment in segments if segment["cadence"])
    if paced * 2 < len(segments):
        flags.append("cadence on %d of %d segments" % (paced, len(segments)))
    longest = max(segments, key=lambda segment: segment["seconds"])
    if longest["seconds"] > 360:
        flags.append("%s-%s runs %s with one callout" % (
            clock(longest["start"]), clock(longest["end"]), short("%d min" % (longest["seconds"] // 60), 20)))
    if segments and not segments[0]["knob"] and (geared[0]["start"] if geared else duration) > 300:
        flags.append("no gear before %s" % clock(geared[0]["start"] if geared else duration))
    for before, after in zip(segments, segments[1:]):
        if not (before["effort"] and after["effort"]):
            continue
        if abs(before["effort"] - after["effort"]) < 4:
            continue
        # A big step is normal in an interval class. It is only odd here when the
        # script worked it out from a step instead of hearing the number itself.
        if before["conf"] == "exact" and after["conf"] == "exact":
            continue
        flags.append("effort %d to %d at %s" % (
            before["effort"], after["effort"], clock(after["start"])))
    return flags


def build_pack(args):
    """Read the top rides of a channel and write them as one pack."""
    listing = channel_rides(args.channel, args.list_limit)
    rides = [item for item in listing if is_ride(item[3]) and item[2] >= 300]
    limit = args.max_minutes * 60 + args.slack
    floor = args.min_minutes * 60 - args.slack
    rides = [item for item in rides if floor <= item[2] <= limit]
    rides.sort(key=lambda item: -item[1])
    chosen = rides[:args.top] if args.top else rides
    print("%d videos listed, %d rides, %d chosen (views %s down to %s)" % (
        len(listing), len(rides), len(chosen),
        "%dk" % (chosen[0][1] // 1000) if chosen else "-",
        "%dk" % (chosen[-1][1] // 1000) if chosen else "-"))

    prefix = args.pack_id.split("-")[0]
    classes, skipped, flagged = [], [], []
    for number, (video_id, views, seconds, title) in enumerate(chosen, start=1):
        cache = os.path.join(args.cache, video_id)
        path, error = fetch_captions_file("https://www.youtube.com/watch?v=" + video_id, cache, quiet=True)
        attempt = 0
        while not path and attempt < args.retries and "429" in error:
            attempt += 1
            print("  %2d. %-46s YouTube is busy, waiting %ds" % (number, title[:46], args.retry_wait), flush=True)
            time.sleep(args.retry_wait)
            path, error = fetch_captions_file("https://www.youtube.com/watch?v=" + video_id, cache, quiet=True)
        if not path:
            skipped.append((title, "no captions: " + error.splitlines()[-1][:60] if error else "no captions"))
            print("  %2d. %-46s no captions" % (number, title[:46]), flush=True)
            time.sleep(args.sleep)
            continue

        lines = read_transcript(path)
        segments = build(callouts(lines), seconds, args.min_seconds)
        geared = sum(1 for segment in segments if segment["knob"])
        if len(segments) < args.min_segments or geared < len(segments) // 2:
            skipped.append((title, "%d segments, gear on %d" % (len(segments), geared)))
            print("  %2d. %-46s too few targets" % (number, title[:46]), flush=True)
            time.sleep(args.sleep)
            continue

        minutes = sum(segment["seconds"] for segment in segments) // 60
        name = "%d min %s" % (minutes, pack_title(title))
        class_id = "%s-%s-%d" % (prefix, "-".join(slug(pack_title(title)).split("-")[:5]).strip("-"), minutes)
        built = as_class(segments, name, class_id, use_effort=not args.resistance,
                         video_id=video_id, category=category_for(title))
        built["description"] = "Targets read from the class captions. Check each segment before you ride."
        built["pack"] = args.name
        built["views"] = views
        if any(other["id"] == class_id for other in classes):
            skipped.append((title, "same id as an earlier class"))
            print("  %2d. %-46s id clash" % (number, title[:46]), flush=True)
            continue
        flags = review_flags(segments, seconds)
        if flags and args.drop_flagged:
            skipped.append((built["name"], "flagged: " + flags[0]))
            print("  %2d. %-46s dropped, %s" % (number, built["name"][:46], flags[0]), flush=True)
            flagged.append((built, segments, flags))
            time.sleep(args.sleep)
            continue
        classes.append(built)
        if flags:
            flagged.append((built, segments, flags))
        print("  %2d. %-46s %2d seg  %2d min  gear %d%%%s" % (
            number, built["name"][:46], len(segments), minutes, round(100 * geared / len(segments)),
            "  REVIEW" if flags else ""), flush=True)
        time.sleep(args.sleep)

    if not classes:
        sys.exit("No class came out of these videos.")

    review_path = os.path.join(args.cache, "review-%s.txt" % args.pack_id)
    with open(review_path, "w", encoding="utf-8") as handle:
        for built, segments, flags in flagged:
            handle.write("\n=== %s  (%s)\n" % (built["name"], built.get("video", {}).get("youtube", "")))
            for line in flags:
                handle.write("    ! %s\n" % line)
            handle.write("    %-13s %-9s %-12s %-8s %-9s %s\n" % ("TIME", "SEGMENT", "GEAR", "CADENCE", "CONF", "SPOKEN"))
            for line in grid(segments):
                handle.write("    %s\n" % line)

    pack = {
        "id": args.pack_id,
        "name": args.name,
        "version": args.version,
        "updated": datetime.date.today().isoformat(),
        "source": args.channel,
        "classes": classes,
    }
    entry = {
        "id": args.pack_id, "name": args.name, "version": args.version,
        "classes": len(classes), "updated": pack["updated"],
        "file": "%s.json" % args.pack_id, "source": args.channel,
    }
    index_path = os.path.join(args.out, "index.json")
    index = {"packs": []}
    if os.path.exists(index_path):
        with open(index_path, encoding="utf-8") as handle:
            index = json.load(handle)
    previous = next((item for item in index.get("packs", []) if item.get("id") == args.pack_id), None)
    if not args.version:
        pack["version"] = entry["version"] = (previous or {}).get("version", 0) + 1
    index["packs"] = [item for item in index.get("packs", []) if item.get("id") != args.pack_id]
    index["packs"].insert(0, entry)

    print("\n%s: %d classes, %d segments, version %d" % (
        args.name, len(classes), sum(len(item["segments"]) for item in classes), pack["version"]))
    for title, reason in skipped:
        print("  skipped  %-46s %s" % (title[:46], reason))
    print("  %d class(es) need a look: %s" % (len(flagged), review_path))
    if args.dry_run:
        print("\nDry run: nothing written.")
        return
    os.makedirs(args.out, exist_ok=True)
    with open(os.path.join(args.out, "%s.json" % args.pack_id), "w", encoding="utf-8") as handle:
        json.dump(pack, handle, indent=2, ensure_ascii=False)
        handle.write("\n")
    with open(index_path, "w", encoding="utf-8") as handle:
        json.dump(index, handle, indent=2, ensure_ascii=False)
        handle.write("\n")
    print("Wrote packs/%s.json and %s" % (args.pack_id, index_path))


def main():
    parser = argparse.ArgumentParser(description="Read a YouTube class's captions and set its targets.")
    parser.add_argument("url", nargs="?", help="YouTube link or video id")
    parser.add_argument("--channel", help="build a whole pack from a channel link, e.g. https://www.youtube.com/@kaleigh/videos")
    parser.add_argument("--pack-id", default="", help="pack id for --channel, e.g. kaleigh-short")
    parser.add_argument("--top", type=int, default=45, help="--channel: how many of the most watched rides to read")
    parser.add_argument("--min-minutes", type=float, default=0, help="--channel: shortest ride to take, in minutes")
    parser.add_argument("--max-minutes", type=float, default=25, help="--channel: longest ride to take, in minutes")
    parser.add_argument("--drop-flagged", action="store_true",
                        help="--channel: leave out any class the review flags as odd")
    parser.add_argument("--slack", type=int, default=90, help="--channel: seconds a ride may run over --max-minutes")
    parser.add_argument("--list-limit", type=int, default=900, help="--channel: how many videos to list")
    parser.add_argument("--min-segments", type=int, default=8, help="--channel: fewest segments a class may have")
    parser.add_argument("--out", default="packs", help="--channel: folder for the pack and its index")
    parser.add_argument("--cache", default=os.path.join(tempfile.gettempdir(), "pb-captions"),
                        help="--channel: folder for downloaded captions, kept for the next run")
    parser.add_argument("--sleep", type=float, default=4, help="--channel: seconds to wait between videos")
    parser.add_argument("--retries", type=int, default=3, help="--channel: tries per video when YouTube says 429")
    parser.add_argument("--retry-wait", type=int, default=40, help="--channel: seconds to wait before a retry")
    parser.add_argument("--version", type=int, default=0, help="--channel: pack version; one more than the last by default")
    parser.add_argument("--dry-run", action="store_true", help="print what was found, write nothing")
    parser.add_argument("--transcript", help="captions you already have (json3, vtt or srt)")
    parser.add_argument("--name", default="", help='class name; first two words must be "<minutes> min"')
    parser.add_argument("--id", dest="class_id", default="", help="class id (file name without .json)")
    parser.add_argument("--write", help="save the class file here")
    parser.add_argument("--minutes", type=float, default=0, help="class length in minutes, for the last segment")
    parser.add_argument("--min-seconds", type=int, default=MIN_SEGMENT_SECONDS,
                        help="changes closer together than this stay in one segment")
    parser.add_argument("--resistance", action="store_true",
                        help="write knob numbers instead of effort numbers for a 1-10 class")
    parser.add_argument("--category", default="custom",
                        help="class category; a built-in class must not be custom")
    args = parser.parse_args()

    if args.channel:
        if not args.pack_id or not args.name:
            sys.exit("Give --pack-id and --name with --channel.")
        build_pack(args)
        return

    lines = read_transcript(args.transcript) if args.transcript else read_transcript(fetch_captions(args.url))
    if not lines:
        sys.exit("The captions are empty.")

    if args.minutes:
        end = args.minutes * 60
    elif args.transcript:
        end = lines[-1][0] + 45
    else:
        end = video_duration(args.url) or (lines[-1][0] + 45)
    segments = build(callouts(lines), end, args.min_seconds)

    print("\n%d caption lines, %d segments\n" % (len(lines), len(segments)))
    print("%-13s %-9s %-8s %-8s %-9s %s" % ("TIME", "SEGMENT", "GEAR", "CADENCE", "CONF", "SPOKEN"))
    for line in grid(segments):
        print(line)
    print("\n%d of %d segments have a resistance target." % (
        sum(1 for segment in segments if segment["knob"]), len(segments)))

    if args.write:
        name = args.name or "Custom class"
        class_id = args.class_id or os.path.splitext(os.path.basename(args.write))[0]
        data = as_class(segments, name, class_id, use_effort=not args.resistance,
                        video_id="" if args.transcript else you_tube_id(args.url),
                        category=args.category)
        with open(args.write, "w", encoding="utf-8") as handle:
            json.dump(data, handle, indent=2, ensure_ascii=False)
            handle.write("\n")
        print("Wrote %s (%d segments, id %s)" % (args.write, len(data["segments"]), class_id))


if __name__ == "__main__":
    main()
