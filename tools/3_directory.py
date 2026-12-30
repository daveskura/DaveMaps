"""Turns the emergency directory spreadsheet into the list the app shows under FIND, EMERGENCY.

    pip install openpyxl
    python 3_directory.py Peel_and_GTA_West_Emergency_Directory_v6.xlsx ../app/src/main/assets/emergency.tsv

One line per entry, tab between columns, in the spreadsheet's order. Entries without a position are left out.
"""
import sys

import openpyxl

COLUMNS = ["Category", "Name", "Address", "Municipality", "Latitude", "Longitude", "Phone", "Usual hours",
           "Access", "What to know", "Source", "Confidence"]


def main(source, target):
    rows = openpyxl.load_workbook(source, data_only=True)["Directory"].iter_rows(values_only=True)
    head = next(rows)
    at = [head.index(c) for c in COLUMNS]
    out, left = [], []
    for r in rows:
        if not r[0]:
            continue
        v = [" ".join(str(r[i] if r[i] is not None else "").split()) for i in at]
        try:
            lat, lon = float(v[4]), float(v[5])
            ok = 41.6 < lat < 46.65 and -83.3 < lon < -74.2
        except ValueError:
            ok = False
        if ok:
            out.append("\t".join(v))
        else:
            left.append(f"{r[0]} {v[1]}")
    with open(target, "w", encoding="utf8", newline="\n") as f:
        f.write("\n".join(out) + "\n")
    print(f"{len(out)} entries written; {len(left)} left out for want of a position:")
    print("\n".join("  " + s for s in left))


if __name__ == "__main__":
    main(*sys.argv[1:3])
