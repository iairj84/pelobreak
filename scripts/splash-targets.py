#!/usr/bin/env python3
"""Read a class's targets from the numbers the instructor puts on the screen.

Kaleigh Cohen shows a white box in the top right corner at each callout: a big
teal number and a word under it, "RESISTANCE". The captions are noisy - a
countdown "5 4 3 2 1" breaks into pieces and a lone "5" became effort 5 - but
the box is her own statement of the target, so this script reads the box and
nothing else.

How it works:

  1. download the video at 720p and cut the top right corner out of it, four
     frames a second,
  2. keep the frames where her teal number is on screen, and drop the full
     screen "10" warning cards, which are ten seconds, not a target,
  3. read each number by its shape. The font never changes, so a number is
     matched against the templates in splash-digits.json,
  4. read the word under the number when the text reader is installed, so a
     cadence box is not written as a resistance,
  5. hold each number until she shows the next one, which is what her screen
     does too.

Usage, from the project root:

    # show the targets, and write the class into a pack
    python scripts/splash-targets.py "https://www.youtube.com/watch?v=..." \
        --id kaleigh-after-party-11 --pack-file packs/kaleigh-short.json

    # only look, change nothing
    python scripts/splash-targets.py <link> --show

    # add digit templates from a video whose numbers you labelled by eye
    python scripts/splash-targets.py <link> --learn labels.txt

A frame whose number matches no template is kept in the work folder as
unknown-NN.png, with its second printed, so it can be added to labels.txt.

Needs: yt-dlp, Pillow, and an ffmpeg. imageio-ffmpeg brings one
(``pip install imageio-ffmpeg``). The word under the number needs
``pip install rapidocr-onnxruntime``; without it the script says so and reads
every box as a resistance.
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

from PIL import Image, ImageChops, ImageFilter, ImageStat

HERE = os.path.dirname(os.path.abspath(__file__))
DIGITS = os.path.join(HERE, "splash-digits.json")

# The corner of the picture her box lives in, as a share of the frame. The box
# slides in from the top, so the cut is taller than the box itself.
CROP = (0.78, 0.0, 1.0, 0.42)
# Her newest classes put the number on a black card in the top left corner.
LEFT_CROP = (0.0, 0.0, 0.26, 0.34)
FRAMES_PER_SECOND = 4

# A number is matched to the closest template. Past this many wrong pixels the
# frame was caught while the box was still moving, or the digit is one the file
# does not know yet, so it is not counted and the frame is reported instead.
MATCH_LIMIT = 60
SHAPE = (24, 32)

# A ride with more unread numbers than this share of its read ones is not put
# in a pack. Half the class could be a hold on the wrong effort, so it is not
# safe to ride.
UNREAD_SHARE = 0.2
UNREAD_LEAST = 3

# --------------------------------------------------------------- pictures ---

def ffmpeg():
    """The ffmpeg to use: the one imageio-ffmpeg brings, else the system one."""
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except ImportError:
        return "ffmpeg"


def download(url, folder, height=480):
    """Fetch the video at a small size. Returns the file path.

    Her number is a big shape, so 480p is sharp enough and downloads in a
    fraction of the time a 720p copy takes.
    """
    os.makedirs(folder, exist_ok=True)
    for name in os.listdir(folder):
        if name.startswith("video."):
            return os.path.join(folder, name)
    command = [
        sys.executable, "-m", "yt_dlp", "--no-warnings", "--quiet",
        "--ffmpeg-location", ffmpeg(),
        "-f", "bv*[height<=%d][vcodec^=avc1]+ba/b[height<=%d]/b" % (height, height),
        "-o", os.path.join(folder, "video.%(ext)s"), url,
    ]
    result = subprocess.run(command, capture_output=True, text=True, errors="replace")
    for name in os.listdir(folder):
        if name.startswith("video."):
            return os.path.join(folder, name)
    sys.exit("Could not download the video:\n  " + (result.stderr or result.stdout)[-400:])


def download_section(url, folder, start, length=60, height=480):
    """Fetch a short part of the video, to look at her overlay.

    One stream, no merge, so the cut is quick and no audio is needed.
    """
    os.makedirs(folder, exist_ok=True)
    target = os.path.join(folder, "part.mp4")
    if os.path.exists(target) and os.path.getsize(target) > 5000:
        return target
    command = [
        sys.executable, "-m", "yt_dlp", "--no-warnings", "--quiet",
        "--ffmpeg-location", ffmpeg(),
        "-f", "b[height<=%d]/bv*[height<=%d]" % (height, height),
        "--download-sections", "*%s-%s" % (clock(start), clock(start + length)),
        "-o", target, url,
    ]
    result = subprocess.run(command, capture_output=True, text=True, errors="replace")
    if not os.path.exists(target) or os.path.getsize(target) < 5000:
        raise RuntimeError((result.stderr or result.stdout or "no file").strip()[-200:])
    return target


def duration_of(url):
    """The video's length in seconds, or 0."""
    result = subprocess.run(
        [sys.executable, "-m", "yt_dlp", "--no-warnings", "--skip-download",
         "-O", "%(duration)s|%(title)s", url],
        capture_output=True, text=True, errors="replace")
    line = (result.stdout or "").strip().splitlines()[-1:] or [""]
    pieces = line[0].split("|", 1)
    try:
        return float(pieces[0]), (pieces[1] if len(pieces) > 1 else "")
    except ValueError:
        return 0.0, (pieces[1] if len(pieces) > 1 else "")


def cut_frames(video, folder, crop=CROP, tag="", fps=FRAMES_PER_SECOND):
    """Cut one corner out of the video, four frames a second."""
    out = os.path.join(folder, "frames%s-%d" % (tag, fps))
    if os.path.isdir(out) and sorted(os.listdir(out)):
        return [os.path.join(out, name) for name in sorted(os.listdir(out))]
    os.makedirs(out, exist_ok=True)
    left, top, right, bottom = crop
    crop = "crop=iw*{w}:ih*{h}:iw*{x}:ih*{y}".format(
        w=right - left, h=bottom - top, x=left, y=top)
    command = [
        ffmpeg(), "-v", "error", "-i", video,
        "-vf", "fps=%d,%s" % (fps, crop),
        os.path.join(out, "f%05d.png"),
    ]
    subprocess.run(command, check=True)
    return [os.path.join(out, name) for name in sorted(os.listdir(out))]


def box_kind(image):
    """(which overlay, box) for the number in the cut, or (None, None).

    The overlays are told apart by what makes the number stand out:
    "teal", a bright teal or cyan number on the dark corner; "panel", a black
    number on a light panel; "card light", a black number on a light card;
    "card dark", a white number on a black card.
    """
    box = teal_number_box(image)
    if box:
        return "teal", box
    box = dark_number_box(image)
    if box:
        return "panel", box
    box = card_mark_box(image, ink_dark=True)
    if box:
        return "card light", box
    box = card_mark_box(image, ink_dark=False)
    if box:
        return "card dark", box
    return None, None


def number_box(image):
    """The box around her number, or None when there is no number.

    Three overlays turn up: a bright teal or cyan number on the dark corner, a
    black number on a white panel, and a number on a card. Each is tried in
    turn.
    """
    return box_kind(image)[1]


def ring_mean(gray, box, width=3):
    """The brightness of the pixels just outside a box."""
    left, top, right, bottom = box
    outer = (max(0, left - width), max(0, top - width),
             min(gray.width, right + width), min(gray.height, bottom + width))
    whole = ImageStat.Stat(gray.crop(outer))
    inner = ImageStat.Stat(gray.crop(box))
    outside = whole.sum[0] - inner.sum[0]
    count = whole.count[0] - inner.count[0]
    return outside / count if count else 0


def card_number_box(image):
    """The box around the number on her card, or None.

    The card comes in two paints: a black number on a light card, and a white
    number on a black card. Both are tried.
    """
    box = card_mark_box(image, ink_dark=True)
    if box:
        return box
    return card_mark_box(image, ink_dark=False)


def card_mark_box(image, ink_dark=True):
    """The tallest block of ink in the top of the cut, or None.

    The card has a thin border, and a bar with the seconds under the number.
    Without the cut at two thirds of the height the number and the bar join
    into one tall block, and the card is missed. The number also has to stand
    on the card's own colour, so a block in the room is not taken for it.
    """
    gray = image.convert("L")
    limit = max(1, int(0.68 * image.height))
    top = gray.crop((0, 0, gray.width, limit))
    if ink_dark:
        mark = top.point(lambda value: 255 if value < 90 else 0)
    else:
        mark = top.point(lambda value: 255 if value > 170 else 0)
    mark = mark.filter(ImageFilter.MinFilter(3))
    rows = mark.resize((1, limit), Image.BOX)
    band = tallest_band([rows.getpixel((0, y)) for y in range(limit)])
    if not band:
        return None
    band_top, band_bottom = band
    height = band_bottom - band_top + 1
    if not 0.22 * image.height <= height <= 0.55 * image.height:
        return None
    strip = mark.crop((0, band_top, gray.width, band_bottom + 1)).resize((gray.width, 1), Image.BOX)
    columns = [x for x in range(gray.width) if strip.getpixel((x, 0))]
    if not columns:
        return None
    box = (min(columns), band_top, max(columns) + 1, band_bottom + 1)
    width = box[2] - box[0]
    if not 0.20 * height <= width <= 0.95 * height:
        return None
    ring = ring_mean(gray, box)
    if ink_dark and ring < 120:
        return None
    if not ink_dark and ring > 110:
        return None
    return box


def teal_number_box(image):
    """The box around a teal or cyan number, or None."""
    red, green, blue = image.split()
    # Teal and cyan: green and blue up, red down, and blue close to green so the
    # greens of a plant and the warm lights stay out of it.
    mask = ImageChops.multiply(
        green.point(lambda value: 255 if value > 80 else 0),
        ImageChops.multiply(
            blue.point(lambda value: 255 if value > 90 else 0),
            red.point(lambda value: 255 if value < 120 else 0)))
    mask = ImageChops.multiply(
        mask,
        ImageChops.subtract(green, blue).point(lambda value: 255 if value <= 15 else 0))
    # One stray pixel at an edge would stretch the box over the whole cut, so the
    # mask is worn down by a pixel first.
    mask = mask.filter(ImageFilter.MinFilter(3))
    box = mask.getbbox()
    if not box:
        return None
    filled = ImageStat.Stat(mask).sum[0] / 255
    if filled < 250 or filled > 0.5 * image.width * image.height:
        return None          # nothing, or a full screen "10" warning card
    left, top, right, bottom = box
    width, height = right - left, bottom - top
    if top <= 1:
        return None          # the box is sliding in, so the number is cut
    # Her number is a solid shape and takes about 40 percent of this cut. The
    # timer is a bigger, thin ring, so it is dropped here instead of being read
    # as a target.
    if not 0.25 * image.height <= height <= 0.55 * image.height:
        return None
    if filled < 0.20 * width * height:
        return None
    return box


def dark_number_box(image):
    """The box around a black number on her light panel, or None.

    The number is the tallest block of dark rows in the corner. The thin border
    of her panel, the small word above the number and the time below it are all
    shorter blocks. A corner that is dark all over has one tall block and no
    space between digits, so it comes back as None here and the teal path has
    already had its turn.
    """
    gray = image.convert("L")
    dark = gray.point(lambda value: 255 if value < 90 else 0)
    dark = dark.filter(ImageFilter.MinFilter(3))
    rows = dark.resize((1, gray.height), Image.BOX)
    band = tallest_band([rows.getpixel((0, y)) for y in range(gray.height)])
    if not band:
        return None
    band_top, band_bottom = band
    if not 0.25 * image.height <= band_bottom - band_top <= 0.55 * image.height:
        return None
    strip = dark.crop((0, band_top, gray.width, band_bottom + 1))
    strip = strip.resize((gray.width, 1), Image.BOX)
    columns = [x for x in range(gray.width) if strip.getpixel((x, 0))]
    if not columns:
        return None
    box = (min(columns), band_top, max(columns) + 1, band_bottom + 1)
    height = box[3] - box[1]
    if not 0.25 * image.height <= height <= 0.55 * image.height:
        return None
    # A number is about as wide as it is tall, or narrower. A wide block of ink
    # is part of the room behind her, not a target.
    width = box[2] - box[0]
    if not 0.25 * height <= width <= 1.1 * height:
        return None
    ink = ImageStat.Stat(dark.crop(box)).sum[0] / 255
    if not 0.15 * width * height <= ink <= 0.70 * width * height:
        return None
    return box


def tallest_band(profile):
    """The first and last row of the tallest run of rows that is not empty."""
    best, start, last = None, None, None
    for index, value in enumerate(profile):
        if value:
            start = index if start is None else start
            last = index
        elif start is not None:
            if best is None or last - start > best[1] - best[0]:
                best = (start, last)
            start = None
    if start is not None and (best is None or last - start > best[1] - best[0]):
        best = (start, last)
    return best


def shape_of(image, box, size=SHAPE):
    """A small black and white picture of one number.

    The number is the mark, whether it is bright on the dark corner or black on
    the white panel, so the picture is turned the right way round first.
    """
    crop = image.crop(box).convert("L").resize(size, Image.LANCZOS)
    bits = "".join("1" if value > 90 else "0" for value in crop.getdata())
    ones = bits.count("1")
    ink = min(ones, len(bits) - ones)
    # A mark that is not on a ground with enough contrast is part of the room,
    # not a number. Without this a plain wall matched a blank template.
    if not 30 <= ink <= 0.6 * len(bits):
        return None
    if ones > len(bits) // 2:
        bits = bits.translate(str.maketrans("01", "10"))
    return bits


def split_points(image, box):
    """The two halves of a wide box ("10"), or None."""
    left, top, right, bottom = box
    if right - left <= 1.4 * (bottom - top):
        return None
    wide = shape_of(image, box, (48, 32))
    if wide is None:
        return None
    counts = [sum(1 for row in range(32) if wide[row * 48 + column] == "1")
              for column in range(48)]
    gaps = [column for column in range(12, 36) if counts[column] == 0]
    if not gaps:
        return None
    cut = min(gaps, key=lambda column: abs(column - 24))
    x = left + round(cut * (right - left) / 48)
    return (left, top, x, bottom), (x, top, right, bottom)


# ------------------------------------------------------------------ digits ---

def load_digits():
    """{number: [shape, ...]}. Her overlays differ between rides, so one number
    may have more than one shape."""
    if not os.path.exists(DIGITS):
        return {}
    with open(DIGITS, encoding="utf-8") as handle:
        raw = json.load(handle)
    return {int(key): (value if isinstance(value, list) else [value])
            for key, value in raw.items()}


def save_digits(templates):
    with open(DIGITS, "w", encoding="utf-8") as handle:
        json.dump({str(key): value for key, value in sorted(templates.items())}, handle)


def nearest(shape, templates):
    """(value, wrong pixels) of the closest shape of any number."""
    best, score = None, 10 ** 9
    if shape is None:
        return best, score
    for value, shapes in templates.items():
        for template in shapes:
            if not 30 <= min(template.count("1"), len(template) - template.count("1")):
                continue
            wrong = sum(1 for one, other in zip(shape, template) if one != other)
            if wrong < score:
                best, score = value, wrong
    return best, score


def read_number(image, box, templates):
    """(value, wrong pixels, shape) for one number or a two digit number."""
    split = split_points(image, box)
    if split:
        shapes = [shape_of(image, half) for half in split]
        values = [nearest(shape, templates) for shape in shapes]
        text = "".join(str(value) for value, _ in values)
        # Only ten is a two digit resistance. A wider number is a cadence or a
        # timer, and cannot be a target on the effort scale.
        if text == "10":
            return 10, max(score for _, score in values), None
    shape = shape_of(image, box)
    value, score = nearest(shape, templates)
    return value, score, shape


def frames_with_numbers(paths, limit=MATCH_LIMIT, learning=False):
    """[(second, image path, value, score, box, shape)] for each frame with a box."""
    templates = load_digits()
    if not templates and not learning:
        sys.exit("No digit templates yet. Run with --learn first.")
    found = []
    for index, path in enumerate(paths, start=1):
        image = Image.open(path).convert("RGB")
        box = number_box(image)
        if not box:
            continue
        if templates:
            value, score, shape = read_number(image, box, templates)
        else:
            value, score, shape = None, 0, None
        found.append((index / FRAMES_PER_SECOND, path, value, score, box, shape))

    # Her card stays in the same place in a video, but the dark room behind it
    # can join the number into one block so the box is missed on most frames.
    # When many frames were missed, the usual box of the frames that did work
    # is used to read the rest.
    if 20 <= len(found) < 0.3 * len(paths):
        box = usual_box([frame[4] for frame in found])
        taken = {frame[0] for frame in found}
        for index, path in enumerate(paths, start=1):
            second = index / FRAMES_PER_SECOND
            if second in taken:
                continue
            image = Image.open(path).convert("RGB")
            if not looks_like_number(image, box):
                continue
            if templates:
                value, score, shape = read_number(image, box, templates)
            else:
                value, score, shape = None, 0, None
            found.append((second, path, value, score, box, shape))
        found.sort(key=lambda frame: frame[0])
    return found


def usual_box(boxes):
    """The middle of the boxes, one coordinate at a time."""
    picked = []
    for place in range(4):
        values = sorted(box[place] for box in boxes)
        picked.append(values[len(values) // 2])
    return tuple(picked)


def looks_like_number(image, box):
    """True when a box of the cut holds a mark on a light ground."""
    gray = image.convert("L")
    left, top, right, bottom = box
    if left < 0 or top < 0 or right > gray.width or bottom > gray.height:
        return False
    if right - left < 8 or bottom - top < 8:
        return False
    dark = gray.crop(box).point(lambda value: 255 if value < 90 else 0)
    ink = ImageStat.Stat(dark).sum[0] / 255
    area = (right - left) * (bottom - top)
    if not 0.15 * area <= ink <= 0.60 * area:
        return False
    return ring_mean(gray, box) >= 120


def runs_of(frames):
    """One entry per stretch where her number stays the same.

    Her panel can stay on screen the whole ride, so the number itself says when
    a target starts, not the box. A change counts only when the next frame
    agrees, which keeps a frame caught mid-move from making a false target.

    Returns (runs, unknown frames), where the runs are in time order.
    """
    confident, unknown = [], []
    for second, path, value, score, box, shape in frames:
        if value is not None and score <= MATCH_LIMIT:
            confident.append((second, value, path, box, shape))
        else:
            unknown.append((second, path, box, shape))

    runs, candidate = [], None
    for second, value, path, box, shape in confident:
        frame = (second, path, box, shape)
        if not runs:
            runs.append({"start": second, "end": second, "value": value,
                         "frames": [frame], "known": 1})
            continue
        if value == runs[-1]["value"]:
            runs[-1]["end"] = second
            runs[-1]["known"] += 1
            runs[-1]["frames"].append(frame)
            candidate = None
            continue
        if candidate and candidate["value"] == value:
            candidate["hits"] += 1
            candidate["frames"].append(frame)
            if candidate["hits"] >= 2:
                runs.append({"start": candidate["start"], "end": second,
                             "value": value, "frames": candidate["frames"],
                             "known": candidate["hits"]})
                candidate = None
            continue
        candidate = {"value": value, "start": second, "hits": 1, "frames": [frame]}

    # A frame the script cannot read is only worth showing when it lasts, so a
    # single frame caught while the number changed is left out.
    groups = []
    for frame in unknown:
        if groups and frame[0] - groups[-1][-1][0] <= 0.5:
            groups[-1].append(frame)
        else:
            groups.append([frame])
    # A group that lasts less than a second is a frame caught while the number
    # changed, not a number the script cannot read.
    return runs, [group for group in groups if group[-1][0] - group[0][0] >= 0.75]


def word_under(path, box):
    """The word printed under the number, or "" when the reader is missing."""
    try:
        from rapidocr_onnxruntime import RapidOCR
    except ImportError:
        return ""
    left, top, right, bottom = box
    image = Image.open(path).convert("RGB")
    crop = image.crop((0, 0, image.width, min(image.height, top + (bottom - top) * 2)))
    crop = crop.resize((crop.width * 2, crop.height * 2), Image.LANCZOS)
    temp = path + ".label.png"
    crop.save(temp)
    result, _ = RapidOCR()(temp)
    os.remove(temp)
    if not result:
        return ""
    return " ".join(item[1] for item in result).upper()


# ------------------------------------------------------------------- build ---

def clock(seconds):
    return "%d:%02d" % (int(seconds) // 60, int(seconds) % 60)


def changes_of(runs):
    """[[start, value, first seen, last seen]] one per target change.

    Two boxes with the same number are the same target, so they are joined.
    """
    changes = []
    for run in runs:
        if run["value"] is None or not 1 <= run["value"] <= 10:
            continue
        if changes and changes[-1][1] == run["value"]:
            changes[-1][3] = run["end"]
        else:
            changes.append([run["start"], run["value"], run["start"], run["end"]])
    return changes


def readable(runs, unknown):
    """True when nearly every frame that showed a number was read."""
    read = sum(len(run["frames"]) for run in runs)
    unread = sum(len(group) for group in unknown)
    return read >= 40 and unread <= max(UNREAD_LEAST, UNREAD_SHARE * read)


def short_title(title):
    """The title without a length in front, because the class name adds one."""
    trimmed = re.sub(r"^\s*\d+\s*(?:minutes|minute|min)\b\s*[-:|]?\s*", "", title, flags=re.I)
    return trimmed.strip() or title.strip()


def without_spikes(changes, shortest=15):
    """Drop a number that appears and goes again within a few seconds.

    Her box can flash a wrong shape for a moment. A real target lasts longer.
    """
    kept, index = [], 0
    while index < len(changes):
        start = changes[index][0]
        stop = changes[index + 1][0] if index + 1 < len(changes) else None
        before = kept[-1][1] if kept else None
        after = changes[index + 2][1] if index + 2 < len(changes) else None
        if (stop is not None and stop - start < shortest
                and before is not None and after == before):
            index += 1
            continue
        if kept and kept[-1][1] == changes[index][1]:
            kept[-1][3] = changes[index][3]
        else:
            kept.append(list(changes[index]))
        index += 1
    return kept


def as_segments(changes, duration):
    """Hold each number until the next box, and return the class parts."""
    segments = []
    if changes and changes[0][0] > 1:
        segments.append({"name": "Warm up", "seconds": int(changes[0][0])})
    for index, (start, value, seen_from, seen_to) in enumerate(changes):
        stop = changes[index + 1][0] if index + 1 < len(changes) else (duration or seen_to + 60)
        seconds = int(round(stop - start))
        if seconds < 5:
            continue
        segments.append({"name": "Ride", "seconds": seconds, "effort": value})
    return segments


def learn(url, folder, labels_path):
    """Add digit templates from a video whose numbers were labelled by eye."""
    video = download(url, folder)
    paths = cut_frames(video, folder)
    frames = frames_with_numbers(paths, learning=True)
    if not frames:
        paths = cut_frames(video, folder, LEFT_CROP, "-left")
        frames = frames_with_numbers(paths, learning=True)
    labels = {}
    with open(labels_path, encoding="utf-8") as handle:
        for line in handle:
            if line.strip() and not line.startswith("#"):
                second, value = line.split()
                labels[round(float(second))] = int(value)
    samples = {}
    for second, path, value, score, box, shape in frames:
        wanted = labels.get(round(second))
        if wanted is None:
            continue
        # Ten is two numbers side by side, so each half teaches its own digit.
        image = Image.open(path).convert("RGB")
        halves = split_points(image, box)
        if halves and wanted >= 10:
            for half, digit in zip(halves, str(wanted)):
                shape = shape_of(image, half)
                if shape:
                    samples.setdefault(int(digit), []).append(shape)
            continue
        if halves:
            continue
        shape = shape_of(image, box)
        if shape:
            samples.setdefault(wanted, []).append(shape)
    templates = load_digits()
    for value, group in sorted(samples.items()):
        merged = "".join(
            "1" if sum(int(one[i]) for one in group) * 2 >= len(group) else "0"
            for i in range(len(group[0])))
        known = templates.setdefault(value, [])
        if not any(sum(1 for a, b in zip(merged, one) if a != b) <= 40 for one in known):
            known.append(merged)
        print("  %2d from %d samples, %d shape(s) now" % (value, len(group), len(known)))
    save_digits(templates)
    print("digits known now: %s" % sorted(templates))


def label_of(runs, folder):
    """The word under the first readable number, for the run as a whole."""
    if not runs:
        return ""
    middle = runs[0]["frames"][len(runs[0]["frames"]) // 2]
    return word_under(middle[1], middle[2])


def as_class(url, title, duration, changes, args):
    """The class file for one video."""
    segments = as_segments(changes, duration)
    total = sum(segment["seconds"] for segment in segments)
    # The whole minutes, as the other packs do it, so the first words of the name
    # agree with the length the app adds up.
    minutes = max(1, total // 60)
    data = {
        "id": args.class_id or re.sub(r"[^a-z0-9]+", "-", title.lower()).strip("-")[:40],
        "name": args.name or "%d min %s" % (minutes, short_title(title)),
        "description": "Targets read from her own on-screen resistance numbers. Check each part before you ride.",
        "category": args.category,
        "segments": segments,
        "video": {"youtube": re.search(r"(?:v=|be/)([A-Za-z0-9_-]{11})", url).group(1)},
    }
    if args.pack_name:
        data["pack"] = args.pack_name
    return data


def read_video(url, folder, args):
    """Download one video and read its numbers: (runs, unknown, title, duration).

    Her box sits in the top right corner in most rides and in the top left in
    the newest ones, so the right corner is read first and the left corner is
    only cut when the right one shows almost nothing.
    """
    duration, title = duration_of(url)
    video = download(url, folder, args.height)
    paths = cut_frames(video, folder)
    runs, unknown = runs_of(frames_with_numbers(paths, args.limit))
    if len(runs) < 3:
        paths = cut_frames(video, folder, LEFT_CROP, "-left")
        other, other_unknown = runs_of(frames_with_numbers(paths, args.limit))
        if len(other) > len(runs):
            runs, unknown = other, other_unknown
    return runs, unknown, title, duration


def probe_one(url, folder, start, length=60):
    """(overlay, boxes, boxes read) for one minute of a ride."""
    video = download_section(url, folder, start, length)
    templates = load_digits()
    tally, read = {}, {}
    for crop, tag, side in ((CROP, "", "top right"), (LEFT_CROP, "-left", "top left")):
        paths = cut_frames(video, folder, crop, tag, fps=2)
        for path in paths:
            try:
                image = Image.open(path).convert("RGB")
            except OSError:
                continue
            kind, box = box_kind(image)
            if not kind:
                continue
            key = "%s, %s" % (side, kind)
            tally[key] = tally.get(key, 0) + 1
            if templates:
                value, score, _ = read_number(image, box, templates)
                if value is not None and score <= MATCH_LIMIT:
                    read[key] = read.get(key, 0) + 1
    if not tally:
        return "no number", 0, 0
    best = max(tally, key=lambda key: tally[key])
    return best, tally[best], read.get(best, 0)


def run_probe(args):
    """Look at one minute of each ride and name the overlay it uses."""
    with open(args.probe, encoding="utf-8") as handle:
        rows = [line.strip() for line in handle if line.strip() and not line.startswith("#")]
    report_path = args.probe_report or os.path.splitext(args.probe)[0] + "-report.json"
    report, started = [], time.time()
    # A run that YouTube blocked part way is picked up where it stopped. Only
    # the rides that were read are skipped, so a blocked ride is tried again.
    if os.path.exists(report_path):
        with open(report_path, encoding="utf-8") as handle:
            report = [item for item in json.load(handle) if item.get("overlay") != "failed"]
    done = {item["video"] for item in report}
    if done:
        print("%d rides already probed, %d to go" % (len(done), len(rows) - len(done)), flush=True)

    for number, row in enumerate(rows, start=1):
        pieces = [piece.strip() for piece in row.split("|")]
        link = pieces[0]
        url = link if link.startswith("http") else "https://www.youtube.com/watch?v=" + link
        video_id = re.search(r"(?:v=|be/)([A-Za-z0-9_-]{11})", url).group(1)
        if video_id in done:
            continue
        seconds = int(pieces[1]) if len(pieces) > 1 and pieces[1].isdigit() else 1200
        title = pieces[2] if len(pieces) > 2 else ""
        start = max(10, int(seconds * 0.5) - 30)
        folder = os.path.join(tempfile.gettempdir(), "pb-probe", video_id)
        began = time.time()
        try:
            overlay, hits, read = probe_one(url, folder, start)
        except Exception as error:  # a block, a missing stream, a private video
            overlay, hits, read = "failed", 0, 0
            print("     %s" % str(error)[:70], flush=True)
        report.append({"video": video_id, "title": title, "seconds": seconds,
                       "overlay": overlay, "boxes": hits, "read": read})
        print("%3d. %-44s %-26s %3d boxes, %3d read  %4.0fs" % (
            number, title[:44], overlay, hits, read, time.time() - began), flush=True)
        done.add(video_id)
        if args.pace and number < len(rows):
            time.sleep(args.pace)
        with open(report_path, "w", encoding="utf-8") as handle:
            json.dump(report, handle, indent=1, ensure_ascii=False)

    print("\n%d rides probed in %.0f min" % (len(rows), (time.time() - started) / 60))
    counts = {}
    for item in report:
        counts[item["overlay"]] = counts.get(item["overlay"], 0) + 1
    for overlay, count in sorted(counts.items(), key=lambda pair: -pair[1]):
        print("  %-26s %3d rides" % (overlay, count))
    print("report: %s" % report_path)


def pack_classes(pack_path):
    if not pack_path or not os.path.exists(pack_path):
        return []
    with open(pack_path, encoding="utf-8") as handle:
        return json.load(handle).get("classes", [])


def write_index(pack_path, pack, count):
    """Point this pack's row in packs/index.json at its version and count."""
    index_path = os.path.join(os.path.dirname(pack_path), "index.json")
    if not os.path.exists(index_path):
        return
    with open(index_path, encoding="utf-8") as handle:
        index = json.load(handle)
    for entry in index.get("packs", []):
        if entry.get("id") == pack.get("id"):
            entry["version"] = pack.get("version")
            entry["classes"] = count
            entry["updated"] = pack.get("updated")
    with open(index_path, "w", encoding="utf-8") as handle:
        json.dump(index, handle, indent=2, ensure_ascii=False)
        handle.write("\n")


def store_pack(pack_path, items, bump=True):
    """Put the classes at the front of the pack and fix the index.

    bump=False keeps the version, so a batch can save each class as it is read
    and bump once at the end.
    """
    with open(pack_path, encoding="utf-8") as handle:
        pack = json.load(handle)
    new = {item["id"] for item in items}
    classes = items + [item for item in pack.get("classes", []) if item.get("id") not in new]
    pack["classes"] = classes
    if bump:
        pack["version"] = int(pack.get("version", 0)) + 1
        pack["updated"] = datetime.date.today().isoformat()
    with open(pack_path, "w", encoding="utf-8") as handle:
        json.dump(pack, handle, indent=2, ensure_ascii=False)
        handle.write("\n")
    write_index(pack_path, pack, len(classes))
    return pack, classes


def write_pack(pack_path, items):
    """Put the classes in the pack, one more version, and fix the index."""
    pack, classes = store_pack(pack_path, items)
    print("Wrote %s: %d classes, version %d" % (pack_path, len(classes), pack["version"]))


def save_now(pack_path, data):
    """Put one class in the pack file at once, so an error does not lose it.

    The version is not bumped here. run_batch bumps it once, at the end.
    """
    if not pack_path or not os.path.exists(pack_path):
        return
    store_pack(pack_path, [data], bump=False)


def run_batch(args):
    """Read a list of rides, one after the other, and add what works to the pack.

    Each line of the list is a link or an id, and may add a class id and a
    category: id|kaleigh-after-party-11|hiit

    A class is saved as soon as it is read, so a block or a crash keeps the
    rides that came before it. A ride that fails is tried once more after
    --retry-wait seconds, because YouTube sometimes refuses one file and then
    answers the next.
    """
    with open(args.batch, encoding="utf-8") as handle:
        rows = [line.strip() for line in handle if line.strip() and not line.startswith("#")]
    have = {item.get("video", {}).get("youtube") for item in pack_classes(args.pack_file)}
    made, no_numbers, failed, too_unread, started = [], [], [], [], time.time()
    in_a_row = 0

    for number, row in enumerate(rows, start=1):
        pieces = [piece.strip() for piece in row.split("|")]
        link = pieces[0]
        url = link if link.startswith("http") else "https://www.youtube.com/watch?v=" + link
        video_id = re.search(r"(?:v=|be/)([A-Za-z0-9_-]{11})", url).group(1)
        if video_id in have:
            print("%2d. %s  already in the pack" % (number, video_id), flush=True)
            continue
        args.class_id = pieces[1] if len(pieces) > 1 else ""
        args.category = pieces[2] if len(pieces) > 2 else "intervals"
        args.name = ""
        if args.pace and number > 1:
            time.sleep(args.pace)
        began = time.time()
        folder = os.path.join(tempfile.gettempdir(), "pb-splash", video_id)
        read_ok = False
        for attempt in (1, 2):
            try:
                runs, unknown, title, duration = read_video(url, folder, args)
                read_ok = True
                break
            # SystemExit too: a refused download stops the script, and one
            # blocked ride must not throw away the rides after it.
            except (Exception, SystemExit) as error:  # a private video, a block, a missing file
                # A block answers every ride the same way, so a second wait
                # buys nothing. Three rides in a row ends the batch.
                if attempt == 2 or in_a_row:
                    failed.append("%s: %s" % (video_id, error))
                    print("%2d. %s  failed: %s" % (number, video_id, str(error)[:120]), flush=True)
                    break
                print("%2d. %s  refused, waiting %ds: %s" % (
                    number, video_id, args.retry_wait, str(error)[:80]), flush=True)
                time.sleep(args.retry_wait)
        if not read_ok:
            in_a_row += 1
            if in_a_row >= 3:
                print("3 rides in a row failed. Stopping here: YouTube may be blocking this "
                      "address. The classes read so far are in the pack.", flush=True)
                break
            continue
        in_a_row = 0
        changes = without_spikes(changes_of(runs))
        took = time.time() - began
        if len(changes) < args.min_parts:
            no_numbers.append(title)
            print("%2d. %-46s no numbers on screen  %4.0fs" % (number, title[:46], took), flush=True)
            continue
        if not readable(runs, unknown):
            too_unread.append((title, len(unknown), len(runs)))
            print("%2d. %-40s %d unread against %d read, left out  %4.0fs" % (
                number, title[:40], len(unknown), len(runs), took), flush=True)
            continue
        data = as_class(url, title, duration, changes, args)
        made.append(data)
        save_now(args.pack_file, data)
        print("%2d. %-44s %2d parts  %2d min  %d unread  %4.0fs" % (
            number, data["name"][:44], len(data["segments"]),
            sum(part["seconds"] for part in data["segments"]) // 60, len(unknown), took), flush=True)

    print("\n%d rides read in %.0f min. %d classes made, %d with no number on screen." % (
        len(rows), (time.time() - started) / 60, len(made), len(no_numbers)), flush=True)
    if made:
        write_pack(args.pack_file, made)
    for title in no_numbers:
        print("  no number: %s" % title)
    for line in failed:
        print("  failed: %s" % line)
    for title, unread, read in too_unread:
        print("  too many unread numbers: %s (%d against %d)" % (title, unread, read))


def main():
    parser = argparse.ArgumentParser(description="Read a class's targets from the numbers on screen.")
    parser.add_argument("url", nargs="?", help="YouTube link or video id")
    parser.add_argument("--batch", default="", help="file of rides to read one after the other")
    parser.add_argument("--probe", default="", help="file of rides to look at, one minute each: id|seconds|title")
    parser.add_argument("--probe-report", default="", help="where the probe writes its table")
    parser.add_argument("--pace", type=float, default=0.0,
                        help="seconds to wait between rides; YouTube blocks a fast run")
    parser.add_argument("--retry-wait", type=int, default=180,
                        help="--batch: seconds to wait before a refused ride is tried again")
    parser.add_argument("--height", type=int, default=480, help="pixels tall to download; 480 is enough")
    parser.add_argument("--min-parts", type=int, default=8, help="--batch: fewest parts a class may have")
    parser.add_argument("--allow-unread", action="store_true",
                        help="write the class even when many numbers could not be read")
    parser.add_argument("--id", dest="class_id", default="", help="class id, e.g. kaleigh-after-party-11")
    parser.add_argument("--name", default="", help='class name; the first words must be "<minutes> min"')
    parser.add_argument("--category", default="hiit", help="class category")
    parser.add_argument("--pack-file", default="", help="pack to put the class in, e.g. packs/kaleigh-short.json")
    parser.add_argument("--pack-name", default="", help="the pack's name, written on the class")
    parser.add_argument("--write", default="", help="write the class here instead of a pack")
    parser.add_argument("--show", action="store_true", help="print the grid, write nothing")
    parser.add_argument("--learn", default="", help="labels file, one line per second: <second> <number>")
    parser.add_argument("--frames", default="", help="work folder, kept for the next run")
    parser.add_argument("--min-seconds", type=int, default=5, help="shortest class part to keep")
    parser.add_argument("--limit", type=int, default=MATCH_LIMIT,
                        help="how many wrong pixels still count as a match; a low number "
                             "asks for a closer match, so a digit the script does not know "
                             "is reported instead of guessed")
    args = parser.parse_args()

    if args.probe:
        run_probe(args)
        return
    if args.batch:
        if not args.pack_file:
            sys.exit("Give --pack-file with --batch.")
        run_batch(args)
        return
    if not args.url:
        sys.exit("Give a YouTube link, or --batch with a list.")

    url = args.url if args.url.startswith("http") else "https://www.youtube.com/watch?v=" + args.url
    folder = args.frames or os.path.join(tempfile.gettempdir(), "pb-splash",
                                         re.sub(r"\W", "", url.split("v=")[-1])[:11] or "video")

    if args.learn:
        learn(url, folder, args.learn)
        return

    runs, unknown, title, duration = read_video(url, folder, args)

    word = label_of(runs, folder)
    if not word:
        word = "RESISTANCE (word not read)"

    changes = without_spikes(changes_of(runs))
    segments = as_segments(changes, duration)

    print("%s" % title)
    print("%d times her box showed a number. The word under it: %s\n" % (len(runs), word))
    print("%-13s %-7s %s" % ("CLASS TIME", "TARGET", "SEEN ON HER SCREEN"))
    for index, (start, value, seen_from, seen_to) in enumerate(changes):
        stop = changes[index + 1][0] if index + 1 < len(changes) else (duration or seen_to + 60)
        print("%-13s %-7s %s-%s" % (
            "%s-%s" % (clock(start), clock(stop)), "E%d" % value, clock(seen_from), clock(seen_to)))

    if unknown:
        print("\n%d box(es) with a number this script does not know:" % len(unknown))
        for number, group in enumerate(unknown):
            frame = group[len(group) // 2]
            Image.open(frame[1]).convert("RGB").crop(frame[2]).save(
                os.path.join(folder, "unknown-%02d.png" % number))
            print("  %s  saved unknown-%02d.png" % (clock(group[0][0]), number))
        print("  Add them to a labels file and run again with --learn.")

    if args.show:
        return

    if not readable(runs, unknown) and not args.allow_unread:
        print("\nNot written: %d unread boxes against %d read ones. %d classes in the pack\n"
              "and this ride is not one of them. Fix the reading, or add --allow-unread\n"
              "to take it anyway." % (len(unknown), len(runs), len(pack_classes(args.pack_file))))
        return

    total = sum(segment["seconds"] for segment in segments)
    # The whole minutes, as the other packs do it, so the first words of the name
    # agree with the length the app adds up.
    minutes = max(1, total // 60)
    name = args.name or "%d min %s" % (minutes, title)
    class_id = args.class_id or re.sub(r"[^a-z0-9]+", "-", ("pb-" + title.lower())).strip("-")[:40]
    data = {
        "id": class_id,
        "name": name,
        "description": "Targets read from her own on-screen resistance numbers. Check each part before you ride.",
        "category": args.category,
        "segments": segments,
        "video": {"youtube": re.search(r"(?:v=|be/)([A-Za-z0-9_-]{11})", url).group(1)},
    }
    if args.pack_name:
        data["pack"] = args.pack_name

    if args.write:
        with open(args.write, "w", encoding="utf-8") as handle:
            json.dump(data, handle, indent=2, ensure_ascii=False)
            handle.write("\n")
        print("Wrote %s" % args.write)
    elif args.pack_file:
        write_pack(args.pack_file, [data])
    else:
        print("\nNo --write or --pack-file, so nothing was saved.")


if __name__ == "__main__":
    main()
