"""Step 1: boil the big Geofabrik Ontario file down to only what DaveMaps uses.

    python 1_extract.py ontario-latest.osm.pbf small.osm.pbf

Slow (it reads a 1 GB file a few times) but only needed once per map update.
"""
import sys
import time

import osmium
from osmium.filter import KeyFilter

ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential",
         "living_street", "motorway_link", "trunk_link", "primary_link", "secondary_link",
         "tertiary_link", "road", "service", "motorway_junction"}
PLACES = {"city", "town", "village", "hamlet", "suburb", "neighbourhood", "locality"}
SHOPS = {"fuel", "hospital", "restaurant", "fast_food", "cafe", "pharmacy", "police"}
TOURISM = {"hotel", "motel", "camp_site"}


def wanted(o):
    t = o.tags
    h = t.get("highway")
    if h is not None:
        if h == "service":
            return "name" in t
        return h in ROADS
    if "addr:housenumber" in t:
        return True
    if t.get("place") in PLACES and o.is_node():
        return True
    if t.get("amenity") in SHOPS or t.get("tourism") in TOURISM:
        return "name" in t or "brand" in t
    if o.is_node():
        return False
    if t.get("natural") == "water" or t.get("waterway") in ("river", "riverbank"):
        return True
    if t.get("route") == "ferry" or t.get("railway") == "rail":
        return True
    if "addr:interpolation" in t:
        return True
    if o.is_relation():
        kind = t.get("type", "")
        if kind.startswith("restriction"):
            return True
        return t.get("boundary") == "administrative" and t.get("admin_level") in ("6", "7", "8")
    return False


def main(source, target):
    start = time.time()
    keys = KeyFilter("highway", "addr:housenumber", "addr:interpolation", "place", "amenity", "tourism",
                     "natural", "waterway", "route", "railway", "restriction", "boundary",
                     "restriction:conditional")
    kept = 0
    with osmium.BackReferenceWriter(target, ref_src=source, overwrite=True, remove_tags=False) as out:  # stripping tags is slow
        for o in osmium.FileProcessor(source).with_filter(keys):
            if wanted(o):
                out.add(o)
                kept += 1
        print(f"{kept:,} objects chosen after {time.time() - start:.0f}s; adding their points", flush=True)
    print(f"done in {time.time() - start:.0f}s")


if __name__ == "__main__":
    main(*sys.argv[1:3])
