#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Apply the ExternalMonitor-UVC patch set to an apktool-decoded tree.

Usage:
    python apply.py <decoded_dir>            # apply + verify
    python apply.py <decoded_dir> --dry-run  # do everything except write
    python apply.py <decoded_dir> --verify   # only check an already-patched tree

Replacements are line-addressed (0-based, half-open), so they are immune to
duplicate anchors. Every file carries the sha256 of its expected final state.
"""
import argparse
import hashlib
import io
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def P(path):
    path = os.path.abspath(path)
    if os.name != "nt" or path.startswith("\\\\?\\"):
        return path
    return (chr(92) * 2) + chr(63) + chr(92) + path


def read_text(path):
    with io.open(P(path), "r", encoding="utf-8", newline="") as f:
        return f.read()


def write_text(path, text):
    d = os.path.dirname(path)
    if d and not os.path.isdir(P(d)):
        os.makedirs(P(d), exist_ok=True)
    with io.open(P(path), "w", encoding="utf-8", newline="") as f:
        f.write(text)


def sha_text(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("tree")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--verify", action="store_true")
    args = ap.parse_args()

    manifest = json.load(io.open(os.path.join(HERE, "manifest.json"), encoding="utf-8"))
    root = os.path.abspath(args.tree)
    errors = []

    for entry in manifest["modified"]:
        path = os.path.join(root, entry["path"].replace("/", os.sep))
        if not os.path.exists(P(path)):
            errors.append("missing: " + entry["path"])
            continue

        text = read_text(path)
        if args.verify:
            ok = sha_text(text) == entry["sha256"]
            print(("OK    " if ok else "DIFF  ") + entry["path"])
            if not ok:
                errors.append("hash mismatch: " + entry["path"])
            continue

        lines = text.splitlines(keepends=True)
        # apply from the bottom so earlier indices stay valid
        for r in sorted(entry["replacements"], key=lambda x: x["start"], reverse=True):
            start, end = r["start"], r["end"]
            new_lines = r["lines"].splitlines(keepends=True)
            lines[start:end] = new_lines

        result = "".join(lines)
        if not args.dry_run:
            write_text(path, result)
        ok = sha_text(result) == entry["sha256"]
        print(("PATCH " if not args.dry_run else "DRY   ") + entry["path"] + ("" if ok else "  <HASH MISMATCH>"))
        if not ok:
            errors.append("hash mismatch after patch: " + entry["path"])

    for entry in manifest["created"]:
        dst = os.path.join(root, entry["path"].replace("/", os.sep))
        blob = os.path.join(HERE, entry["blob"])
        data = open(P(blob), "rb").read()

        if args.verify:
            ok = os.path.exists(P(dst)) and hashlib.sha256(open(P(dst), "rb").read()).hexdigest() == entry["sha256"]
            print(("OK    " if ok else "DIFF  ") + entry["path"])
            if not ok:
                errors.append("new file missing/incorrect: " + entry["path"])
            continue

        if not args.dry_run:
            d = os.path.dirname(dst)
            if d and not os.path.isdir(P(d)):
                os.makedirs(P(d), exist_ok=True)
            open(P(dst), "wb").write(data)
        print(("NEW   " if not args.dry_run else "DRY   ") + entry["path"])

    if errors:
        print("\nFAILED (%d)" % len(errors))
        for e in errors:
            print("  - " + e)
        return 1
    print("\nOK: %d files patched, %d files created, all hashes verified."
          % (len(manifest["modified"]), len(manifest["created"])))
    return 0


if __name__ == "__main__":
    sys.exit(main())
