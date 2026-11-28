#!/usr/bin/env python3
"""Replay external ESC-50 audio through Total Recall. No recordings are downloaded.

Pass the ESC-50 dataset root containing meta/esc50.csv and audio/*.wav.
--model-dir can point to the sound-model directory from an extracted desktop install.
Each fold contributes the first recording for each category in the official metadata.
A match means at least one window suggested the advertised class. Other audible
events may be present, so an off-label suggestion is not a proven false positive.
"""
import argparse
from collections import Counter
import csv
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mint"))
import surroundings


EXPECTED = {
    'airplane': 'Aircraft-like sound',
    'car_horn': 'Horn',
    'cat': 'Cat sounds',
    'chainsaw': 'Chainsaw',
    'chirping_birds': 'Bird calls',
    'church_bells': 'Bells or chimes',
    'clapping': 'Clapping or applause',
    'clock_alarm': 'Ringing or beeping',
    'clock_tick': 'Clock ticking',
    'coughing': 'Cough or throat clearing',
    'cow': 'Farm animal calls',
    'crackling_fire': 'Crackling',
    'crickets': 'Insects',
    'crow': 'Bird calls',
    'crying_baby': 'Crying',
    'dog': 'Dog sounds',
    'door_wood_creaks': 'Creaking',
    'door_wood_knock': 'Door or knock',
    'engine': 'Engine',
    'footsteps': 'Footsteps',
    'frog': 'Frog calls',
    'glass_breaking': 'Glass breaking',
    'hand_saw': 'Sawing',
    'helicopter': 'Aircraft-like sound',
    'hen': 'Poultry calls',
    'insects': 'Insects',
    'keyboard_typing': 'Typing',
    'laughing': 'Laughter',
    'pig': 'Farm animal calls',
    'pouring_water': 'Pouring liquid',
    'rain': 'Rain',
    'rooster': 'Poultry calls',
    'sea_waves': 'Surf',
    'sheep': 'Farm animal calls',
    'siren': 'Siren-like sound',
    'sneezing': 'Sneeze',
    'snoring': 'Snoring',
    'thunderstorm': 'Thunder',
    'toilet_flush': 'Toilet flush',
    'train': 'Rail transport',
    'vacuum_cleaner': 'Vacuum cleaner',
    'water_drops': 'Water drips',
    'wind': 'Wind',
}


def suggestions(detector, wav):
    pcm = subprocess.check_output(["ffmpeg", "-v", "error", "-nostdin", "-i", str(wav),
                                   "-f", "s16le", "-ac", "1", "-ar", "16000", "pipe:1"])
    decisions = surroundings.Decisions()
    heard = set()
    size = 2 * surroundings.WINDOW
    for pos in range(0, len(pcm) - size + 1, size):
        label = decisions.update(detector.scores(pcm[pos:pos + size]))
        if label:
            heard.update(label.split(" + "))
    return heard


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dataset", type=Path)
    parser.add_argument("--model-dir", type=Path)
    args = parser.parse_args()
    if args.model_dir:
        surroundings.ASSETS = args.model_dir
    detector = surroundings.Detector()
    names = {name for name, _ in detector.groups}
    selected = {}
    with (args.dataset / "meta" / "esc50.csv").open() as metadata:
        for row in csv.DictReader(metadata):
            key = (int(row["fold"]), row["category"])
            selected.setdefault(key, row["filename"])
    if len(selected) != 250 or {fold for fold, _ in selected} != set(range(1, 6)):
        parser.error("Expected the ESC-50 metadata with 50 categories in five folds.")
    for phase, folds in [("Calibration", (1, 2, 3)), ("Evaluation", (4, 5))]:
        counts = Counter()
        for (fold, category), filename in sorted(selected.items()):
            if fold not in folds:
                continue
            heard = suggestions(detector, args.dataset / "audio" / filename)
            expected = EXPECTED.get(category)
            if category == "sea_waves" and "Surf" not in names:
                expected = "Flowing water"  # Compatibility with the broader 0.34 label.
            if expected in heard:
                counts["matched"] += 1
            elif heard:
                counts["other only"] += 1
            else:
                counts["abstained"] += 1
        print(f"{phase}, folds {folds}: {counts['matched']} matched, "
              f"{counts['other only']} other only, {counts['abstained']} abstained.")


if __name__ == "__main__":
    main()
