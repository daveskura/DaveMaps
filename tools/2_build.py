"""Step 2: turn the small OpenStreetMap file into the one map file the app reads.

    python 2_build.py small.osm.pbf great_lakes.json ../map/ontario.map.gz 2026-12-29

The file is a header, a table of sections, then the sections: plain little-endian arrays that the
app maps straight into memory. MapFile.kt is the other half; change both together.

Positions are Web Mercator, scaled so the world is 2^27 units across (about 0.2 m a unit here).
"""
import gzip
import json
import math
import os
import pickle
import re
import struct
import subprocess
import sys
import time
from array import array
from collections import Counter, defaultdict

import numpy as np
import osmium
import shapely
from scipy.sparse import csr_matrix
from scipy.sparse.csgraph import connected_components
from scipy.spatial import cKDTree
from shapely.geometry import LineString, box
from shapely.ops import polygonize, unary_union

VERSION = 1
WORLD = 1 << 27
WEST, SOUTH, EAST, NORTH = -95.2, 41.6, -74.2, 56.9

# The north has more lakes than the app or a small PC has room for, so small ones are left out there:
# north of each latitude, the smallest lake kept, in square degrees (0.00001 is about 8 hectares).
SMALLEST_LAKE = [(50.5, 0.0001), (46.65, 0.000008)]

# Road classes, most important first. The app uses the same numbers.
CLASSES = {"motorway": 0, "trunk": 1, "primary": 2, "secondary": 3, "tertiary": 4,
           "unclassified": 5, "road": 5, "residential": 6, "living_street": 6, "service": 7}
FERRY, RAIL, RIVER = 8, 9, 10
DEFAULT_SPEED = [100, 80, 80, 80, 60, 60, 40, 20, 15]

# Edge flags
FORWARD, BACKWARD, ROUNDABOUT, LINK, UNPAVED, POSTED, MAIN, TOLL = 1, 2, 4, 8, 16, 32, 64, 128

# Drawing levels: tile size as a power of two, least important road shown, smoothing in units,
# and the smallest lake worth drawing in square units.
LEVELS = [(13, 10, 8, 3_000), (16, 4, 45, 600_000), (19, 2, 350, 40_000_000)]
# Lakes wholly north of SMALLEST_LAKE's last latitude are smoothed more and must be larger, to keep the file
# under GitHub's 100 MB. For each level: smoothing in units, smallest lake in square units.
NORTH_LAKES = [(100, 3_000), (220, 12_000_000), (500, 80_000_000)]

PLACE_RANK = {"city": 0, "town": 1, "village": 2, "suburb": 3, "hamlet": 4, "neighbourhood": 5, "locality": 6}
POI_KIND = {"fuel": 0, "restaurant": 1, "fast_food": 1, "cafe": 1, "hotel": 2, "motel": 2, "camp_site": 2,
            "hospital": 3, "pharmacy": 4, "police": 5}

started = time.time()


def say(text):
    print(f"[{time.time() - started:5.0f}s] {text}", flush=True)


def project(lon, lat):
    lon, lat = np.asarray(lon, float), np.asarray(lat, float)
    x = (lon + 180) / 360 * WORLD
    y = (1 - np.arcsinh(np.tan(np.radians(lat))) / math.pi) / 2 * WORLD
    return x, y


X0, Y0 = (int(v) for v in project(WEST, NORTH))
X1, Y1 = (int(v) for v in project(EAST, SOUTH))


def metres_per_unit(y):
    n = math.pi * (1 - 2 * np.asarray(y, float) / WORLD)
    return 40075016.686 / WORLD / np.cosh(n)


# ---- strings ------------------------------------------------------------------------------------

strings = {"": 0}


def text(s):
    return strings.setdefault((s or "").strip(), len(strings))


# ---- reading ------------------------------------------------------------------------------------

def parse_speed(s):
    m = re.fullmatch(r"\s*(\d+)\s*(mph|km/h)?\s*", s or "")
    if not m:
        return None
    v = int(m[1]) * (1.609 if m[2] == "mph" else 1)
    return int(round(v)) if 5 <= v <= 130 else None


CLOSED = {"no", "private", "agricultural", "forestry", "delivery", "customers", "permit", "military", "emergency"}


def closed_to_cars(t):
    # Winter roads cross frozen lakes and rivers, and only exist for a few weeks a year.
    if t.get("winter_road") == "yes" or t.get("ice_road") == "yes" or t.get("surface") == "ice" or t.get("seasonal") == "winter":
        return True
    for key in ("motorcar", "motor_vehicle", "vehicle", "access"):
        v = t.get(key)
        if v is not None:
            return v in CLOSED and not (v in ("delivery", "customers") and "name" in t)
    return False


def duration_minutes(s):
    m = re.fullmatch(r"(?:(\d+):)?(\d+)(?::\d+)?", s or "")
    return int(m[1] or 0) * 60 + int(m[2]) if m else None


def big_enough(area, lat):
    return area >= next((least for north, least in SMALLEST_LAKE if lat > north), 0)


class Source:
    """Everything of interest in the file, with positions already projected."""

    def __init__(self, path):
        self.ways = []            # (osm id, class, flags, speed, name, ref, minutes)
        self.way_start = array("q", [0])
        self.way_nodes = array("q")
        self.lon, self.lat = array("d"), array("d")
        self.lines = []           # rails and rivers: (class, name, coords)
        self.water, self.water_rel, self.parts = [], [], {}
        self.places, self.pois, self.exits = [], [], {}
        # Millions of addresses, so plain arrays: number, street, longitude, latitude.
        self.a_num, self.a_street, self.a_lon, self.a_lat = array("i"), array("i"), array("d"), array("d")
        self.street_ids = {}
        self.bounds_rel, self.restrictions = [], []
        # Which ways are needed as pieces of lakes and boundaries; they carry no useful tags of their own.
        self.town_parts, self.lake_parts = set(), set()
        for o in osmium.FileProcessor(path, osmium.osm.RELATION).with_filter(osmium.filter.KeyFilter("natural", "waterway", "boundary")):
            (self.town_parts if "boundary" in o.tags else self.lake_parts).update(m.ref for m in o.members if m.type == "w")
        fp = osmium.FileProcessor(path).with_locations("flex_mem") \
            .with_filter(osmium.filter.EmptyTagFilter().enable_for(osmium.osm.NODE))
        for o in fp:
            if o.is_node():
                self.node(o)
            elif o.is_way():
                self.way(o)
            else:
                self.relation(o)

    def point(self, t, lon, lat):
        if not (WEST < lon < EAST and SOUTH < lat < NORTH):
            return
        name = t.get("name")
        if "addr:housenumber" in t and "addr:street" in t:
            m = re.match(r"\d+", t["addr:housenumber"])
            if m and 0 < int(m[0]) < 1_000_000:
                self.a_num.append(int(m[0]))
                self.a_street.append(self.street_ids.setdefault(t["addr:street"], len(self.street_ids)))
                self.a_lon.append(lon)
                self.a_lat.append(lat)
        kind = POI_KIND.get(t.get("amenity") or t.get("tourism"))
        label = name or t.get("brand")
        if kind is not None and label:
            self.pois.append((kind, label, lon, lat))

    def node(self, o):
        t = o.tags
        lon, lat = o.location.lon, o.location.lat
        if t.get("highway") == "motorway_junction" and "ref" in t:
            self.exits[o.id] = t["ref"]
        rank = PLACE_RANK.get(t.get("place"))
        if rank is not None and "name" in t and WEST < lon < EAST and SOUTH < lat < NORTH:
            people = re.sub(r"\D", "", t.get("population", ""))
            self.places.append((rank, t.get("name:en") or t["name"], int(people or 0), lon, lat))
        self.point(t, lon, lat)

    def way(self, o):
        t = o.tags
        nodes = o.nodes
        first = next((n.lat for n in nodes if n.location.valid()), None)
        if first is None:
            return
        if o.id in self.town_parts or o.id in self.lake_parts:
            part = np.array([(n.lon, n.lat) for n in nodes if n.location.valid()])
            if first > SMALLEST_LAKE[-1][0] and len(part) > 2:  # fewer points, but the same ends, so they still join
                part = shapely.get_coordinates(shapely.simplify(LineString(part), 0.0001))
            self.parts[o.id] = part
        kind, highway = None, t.get("highway")
        link = False
        if highway:
            link = highway.endswith("_link")
            kind = CLASSES.get(highway.removesuffix("_link"))
        elif t.get("route") == "ferry":
            kind = FERRY
        if kind is not None:
            if t.get("area") == "yes" or closed_to_cars(t):
                return
            if kind == FERRY and t.get("motor_vehicle", t.get("motorcar", "no")) == "no":
                return
            self.road(o, t, kind, link)
            return
        if t.get("natural") == "water" or t.get("waterway") == "riverbank" or not len(t):
            pass
        elif t.get("railway") == "rail" and t.get("service") is None:
            self.lines.append((RAIL, "", np.array([(n.lon, n.lat) for n in nodes if n.location.valid()])))
            return
        elif t.get("waterway") == "river":
            self.lines.append((RIVER, t.get("name", ""), np.array([(n.lon, n.lat) for n in nodes if n.location.valid()])))
            return
        if t.get("natural") == "water" or t.get("waterway") == "riverbank":
            c = [(n.lon, n.lat) for n in nodes if n.location.valid()]
            if len(c) >= 4 and c[0] == c[-1] and big_enough(shapely.Polygon(c).area, first):
                self.water.append((t.get("name", ""), np.array(c)))
        elif "addr:housenumber" in t or "amenity" in t or "tourism" in t:
            c = [(n.lon, n.lat) for n in nodes if n.location.valid()]
            if c:
                self.point(t, sum(p[0] for p in c) / len(c), sum(p[1] for p in c) / len(c))

    def road(self, o, t, kind, link):
        ids = [(n.ref, n.lon, n.lat) for n in o.nodes if n.location.valid()]
        if len(ids) < 2:
            return
        if not any(WEST < p[1] < EAST and SOUTH < p[2] < NORTH for p in ids):
            return
        flags = LINK if link else 0
        junction = t.get("junction")
        if junction in ("roundabout", "circular"):
            flags |= ROUNDABOUT
        one = t.get("oneway")
        if one == "-1":
            flags |= BACKWARD
        elif one in ("yes", "1", "true") or (one is None and (junction == "roundabout" or (kind == 0))):
            flags |= FORWARD
        elif one in ("reversible", "alternating"):
            return
        else:
            flags |= FORWARD | BACKWARD
        if t.get("surface") in ("unpaved", "gravel", "dirt", "ground", "compacted", "fine_gravel", "sand", "earth"):
            flags |= UNPAVED
        if t.get("toll") == "yes":
            flags |= TOLL
        speed = parse_speed(t.get("maxspeed"))
        if speed:
            flags |= POSTED
        speed = speed or (min(DEFAULT_SPEED[kind], 60) if link else DEFAULT_SPEED[kind])
        name, ref = t.get("name:en") or t.get("name", ""), t.get("ref", "")
        if link:  # what the sign on the ramp says
            name = t.get("destination") or t.get("destination:street") or name
            ref = t.get("destination:ref") or ref
            name = name.replace(";", " / ")
        self.ways.append((o.id, kind, flags, speed, name, ref.replace(";", "/"), duration_minutes(t.get("duration"))))
        for ref_, lon, lat in ids:
            self.way_nodes.append(ref_)
            self.lon.append(lon)
            self.lat.append(lat)
        self.way_start.append(len(self.way_nodes))

    def relation(self, o):
        t = o.tags
        members = [(m.type, m.ref, m.role) for m in o.members]
        if t.get("natural") == "water" or t.get("waterway") == "riverbank":
            self.water_rel.append((o.id, t.get("name", ""), members))
        elif t.get("boundary") == "administrative":
            self.bounds_rel.append((int(t["admin_level"]), t.get("name", ""), members))
        elif t.get("type", "").startswith("restriction"):
            rule = t.get("restriction") or t.get("restriction:motorcar")
            if rule and "motorcar" not in t.get("except", ""):
                self.restrictions.append((rule, members))

    def assemble(self, members):
        """Joins member ways into areas. Pieces missing from the file leave a gap and are dropped."""
        rings = {}
        for role in ("outer", "inner"):
            ways = [self.parts[m[1]] for m in members
                    if m[0] == "w" and len(self.parts.get(m[1], ())) >= 2 and (m[2] == "inner") == (role == "inner")]
            lines = unary_union([LineString(w) for w in ways]) if ways else None
            rings[role] = unary_union(list(polygonize(lines))) if lines is not None else None
        area = rings["outer"]
        if area is None or area.is_empty:
            return None
        return area.difference(rings["inner"]) if rings["inner"] is not None else area


def great_lakes(path):
    out = []
    for e in json.load(open(path, encoding="utf8"))["elements"]:
        rings = {}
        for inner in (False, True):
            ways = [[(p["lon"], p["lat"]) for p in m["geometry"] if p] for m in e["members"]
                    if m["type"] == "way" and (m["role"] == "inner") == inner]
            rings[inner] = unary_union(list(polygonize(unary_union([LineString(w) for w in ways if len(w) > 1]))))
        area = rings[False].difference(rings[True])
        say(f"  {e['tags']['name']}: {area.area:.2f} square degrees, {len(ways)} islands")
        if area.is_empty:
            sys.exit("a Great Lake did not join up")
        out.append((e["tags"]["name"], area))
    return out


def to_units(geometry):
    def f(c):
        x, y = project(c[:, 0], c[:, 1])
        return np.column_stack([x, y])
    return shapely.transform(geometry, f)


# ---- output -------------------------------------------------------------------------------------

def varint(out, v):
    while v > 127:
        out.append(v & 127 | 128)
        v >>= 7
    out.append(v)


def deltas(out, points, x, y):
    for px, py in points:
        dx, dy = px - x, py - y
        varint(out, dx * 2 if dx >= 0 else -dx * 2 - 1)
        varint(out, dy * 2 if dy >= 0 else -dy * 2 - 1)
        x, y = px, py


sections = []


def section(name, data):
    if isinstance(data, np.ndarray):
        data = data.astype(data.dtype.newbyteorder("<")).tobytes()
    sections.append((name, bytes(data)))


def write(path):
    head = 8 + 16 * len(sections)
    offset = (head + 7) & ~7
    table = bytearray()
    for name, data in sections:
        table += struct.pack("<8sII", name.encode().ljust(8, b"\0"), offset, len(data))
        offset = (offset + len(data) + 7) & ~7
    with gzip.GzipFile(path, "wb", mtime=0) if path.endswith(".gz") else open(path, "wb") as f:
        f.write(struct.pack("<4sHH", b"DMAP", VERSION, len(sections)) + table)
        for name, data in sections:
            f.write(b"\0" * (-f.tell() % 8))
            f.write(data)
    for name, data in sections:
        print(f"    {name:9}{len(data) / 1e6:8.2f} MB")
    say(f"wrote {path}: {offset / 1e6:.1f} MB")


# ---- roads --------------------------------------------------------------------------------------

def build_graph(src):
    """Cuts the roads at every junction. Returns what the other steps need to know about them."""
    starts = np.frombuffer(src.way_start, dtype=np.int64)
    ids, node = np.unique(np.frombuffer(src.way_nodes, dtype=np.int64), return_inverse=True)
    x, y = (np.rint(v).astype(np.int64) for v in project(np.frombuffer(src.lon), np.frombuffer(src.lat)))
    ends = np.zeros(len(node), bool)
    ends[starts[:-1]] = ends[starts[1:] - 1] = True
    uses = np.bincount(node)
    junction = np.zeros(len(ids), bool)
    junction[node[ends]] = True
    junction |= uses > 1
    cut = junction[node]
    cuts = np.flatnonzero(cut)
    way_of = np.repeat(np.arange(len(starts) - 1), np.diff(starts))
    same = way_of[cuts[:-1]] == way_of[cuts[1:]]
    a, b = cuts[:-1][same], cuts[1:][same]
    way = way_of[a]

    seg = np.hypot(np.diff(x), np.diff(y)) * metres_per_unit(y[:-1])
    run = np.concatenate([[0], np.cumsum(seg)])
    length = np.maximum(run[b] - run[a], 0.1)

    # Number junctions along a zigzag of small squares, so neighbours sit together in the file.
    used = np.unique(node[np.concatenate([a, b])])
    nx = np.zeros(len(ids), np.int64)
    ny = np.zeros(len(ids), np.int64)
    nx[node], ny[node] = x, y
    cx, cy = nx[used] >> 13, ny[used] >> 13
    order = used[np.lexsort((nx[used], np.where(cy & 1, -cx, cx), cy))]
    number = np.full(len(ids), -1, np.int64)
    number[order] = np.arange(len(order))
    e_from, e_to = number[node[a]], number[node[b]]
    by = np.argsort(e_from, kind="stable")
    a, b, way, length, e_from, e_to = a[by], b[by], way[by], length[by], e_from[by], e_to[by]

    info = src.ways
    cls = np.array([w[1] for w in info], np.uint8)[way]
    flags = np.array([w[2] for w in info], np.uint8)[way]
    speed = np.array([w[3] for w in info], np.uint8)[way]
    name = np.array([text(w[4]) for w in info], np.int32)[way]
    ref = np.array([text(w[5]) for w in info], np.int32)[way]
    way_len = np.bincount(way, length, len(info))
    for i, w in enumerate(info):  # ferries go as fast as their timetable says
        if w[1] == FERRY and w[6]:
            speed[way == i] = min(60, max(3, round(way_len[i] / 1000 / (w[6] / 60))))

    # The part of the network where every road can reach every other.
    n = len(order)
    fwd, back = (flags & FORWARD) > 0, (flags & BACKWARD) > 0
    r = np.concatenate([e_from[fwd], e_to[back]])
    c = np.concatenate([e_to[fwd], e_from[back]])
    _, label = connected_components(csr_matrix((np.ones(len(r), np.int8), (r, c)), (n, n)), True, "strong")
    main = label == np.argmax(np.bincount(label))
    flags = flags | np.where(main[e_from] & main[e_to], MAIN, 0).astype(np.uint8)
    say(f"{len(info):,} roads, {n:,} junctions, {len(a):,} stretches; "
        f"{(flags & MAIN > 0).mean():.1%} joined up, {length.sum() / 1000:,.0f} km")

    # Shapes, lightly smoothed (about 1.5 m).
    points = np.column_stack([x, y])
    counts = b - a + 1
    idx = np.repeat(a - np.concatenate([[0], np.cumsum(counts)[:-1]]), counts) + np.arange(counts.sum())
    lines = shapely.linestrings(points[idx].astype(float), indices=np.repeat(np.arange(len(a)), counts))
    lines = shapely.simplify(lines, 7, preserve_topology=False)
    coords, which = shapely.get_coordinates(lines, return_index=True)
    coords = np.rint(coords).astype(np.int64)
    first = np.searchsorted(which, np.arange(len(a) + 1))
    flat = coords.tolist()
    geom, geom_at = bytearray(), np.zeros(len(a), np.int32)
    for i in range(len(a)):
        geom_at[i] = len(geom)
        s, e = first[i], first[i + 1]
        varint(geom, int(e - s - 2))
        deltas(geom, flat[s + 1:e - 1], *flat[s])

    both = np.concatenate([e_from, e_to])
    edge = np.concatenate([np.arange(len(a)) * 2, np.arange(len(a)) * 2 + 1])
    o = np.argsort(both, kind="stable")
    adj_at = np.searchsorted(both[o], np.arange(n + 1))

    section("NODE_X", nx[order].astype(np.int32))
    section("NODE_Y", ny[order].astype(np.int32))
    section("ADJ_AT", adj_at.astype(np.int32))
    section("ADJ", edge[o].astype(np.int32))
    section("E_FROM", e_from.astype(np.int32))
    section("E_TO", e_to.astype(np.int32))
    section("E_NAME", name)
    section("E_REF", ref)
    section("E_LEN", np.rint(length * 10).astype(np.int32))  # decimetres
    section("E_CLASS", cls)
    section("E_SPEED", speed)
    section("E_FLAGS", flags)
    section("E_GEOM", geom_at)
    section("GEOM", geom)

    lookup = {int(i): int(number[k]) for k, i in enumerate(ids.tolist()) if i in src.exits and number[k] >= 0}
    exits = sorted((j, text(src.exits[i])) for i, j in lookup.items())
    section("EXITS", np.array(exits, np.int32).reshape(-1))

    # Turn restrictions as pairs of (arriving on, leaving on), each stretch with a direction.
    row = {w[0]: i for i, w in enumerate(info)}
    way_edges = defaultdict(list)
    wanted = {row[m[1]] for r in src.restrictions for m in r[1] if m[0] == "w" and m[1] in row}
    for e in np.flatnonzero(np.isin(way, np.fromiter(wanted, np.int64, len(wanted)))).tolist():
        way_edges[int(way[e])].append(e)
    banned = set()
    for rule, members in src.restrictions:
        via = [m[1] for m in members if m[2] == "via"]
        if len(via) != 1 or not any(m[2] == "via" and m[0] == "n" for m in members):
            continue
        k = int(np.searchsorted(ids, via[0]))
        if k >= len(ids) or ids[k] != via[0] or number[k] < 0:
            continue
        j = int(number[k])
        arrive = [e * 2 + (e_from[e] == j) for m in members if m[2] == "from" and m[1] in row
                  for e in way_edges[row[m[1]]] if j in (e_from[e], e_to[e])]
        leave = [e * 2 + (e_to[e] == j) for m in members if m[2] == "to" and m[1] in row
                 for e in way_edges[row[m[1]]] if j in (e_from[e], e_to[e])]
        if not arrive or not leave:
            continue
        if rule.startswith("only_"):
            leaving = edge[o][adj_at[j]:adj_at[j + 1]].tolist()
            leave = [d for d in leaving if d not in leave]
            leave = [d for d in leave if not any(d >> 1 == f >> 1 for f in arrive)]
        banned.update((int(f), int(t)) for f in arrive for t in leave)
    section("BANNED", np.array(sorted(banned), np.int32).reshape(-1))
    say(f"{len(exits):,} numbered exits, {len(banned):,} banned turns")
    mid = (a + b) // 2
    return dict(x=x, y=y, starts=starts, name=name, cls=cls, flags=flags, mx=x[mid], my=y[mid], ax=x[a], ay=y[a], bx=x[b], by=y[b])


# ---- finding things -----------------------------------------------------------------------------

SPLIT = 7000  # a gap of about 1.5 km makes two streets of one name
STEP = 1500  # municipality map: one square is about 300 m


def town_map(src):
    """A coarse picture of which municipality covers each spot."""
    w, h = (X1 - X0) // STEP + 1, (Y1 - Y0) // STEP + 1
    grid = np.zeros((h, w), np.int32)
    gx = X0 + (np.arange(w) + .5) * STEP
    painted = 0
    for level, name, members in sorted(src.bounds_rel, key=lambda r: r[0]):
        area = src.assemble(members)
        if area is None or not name:
            continue
        area = to_units(area)
        name = re.sub(r"^(City|Town|Township|Municipality|Village|County|United Counties) of ", "", name)
        x0, y0, x1, y1 = area.bounds
        c0, c1 = max(0, int((x0 - X0) // STEP)), min(w, int((x1 - X0) // STEP) + 1)
        r0, r1 = max(0, int((y0 - Y0) // STEP)), min(h, int((y1 - Y0) // STEP) + 1)
        if c0 >= c1 or r0 >= r1:
            continue
        shapely.prepare(area)
        xs, ys = np.meshgrid(gx[c0:c1], Y0 + (np.arange(r0, r1) + .5) * STEP)
        grid[r0:r1, c0:c1][shapely.contains_xy(area, xs, ys)] = text(name)
        painted += 1
    say(f"{painted} municipalities cover {(grid > 0).mean():.0%} of the map")

    def at(x, y):
        c = np.clip((np.asarray(x, np.int64) - X0) // STEP, 0, w - 1)
        r = np.clip((np.asarray(y, np.int64) - Y0) // STEP, 0, h - 1)
        return grid[r, c]
    return at


SHORT = {"st": "street", "rd": "road", "ave": "avenue", "av": "avenue", "dr": "drive", "blvd": "boulevard",
         "ct": "court", "cres": "crescent", "ln": "lane", "pkwy": "parkway", "hwy": "highway", "pl": "place",
         "n": "north", "s": "south", "e": "east", "w": "west", "cir": "circle", "terr": "terrace", "sq": "square",
         "tr": "trail", "trl": "trail", "crt": "court"}


def plain(s):
    words = re.sub(r"[^a-z0-9 ]", "", s.lower().replace("-", " ")).split()
    return " ".join(w if i == 0 else SHORT.get(w, w) for i, w in enumerate(words))


def build_search(src, g, town_at):
    words = {i: s for s, i in strings.items()}
    keep = np.flatnonzero((g["name"] > 0) & (g["flags"] & LINK == 0) & (g["cls"] != FERRY))
    towns = town_at(g["mx"][keep], g["my"][keep])
    key = g["name"][keep].astype(np.int64) << 32 | towns
    o = np.argsort(key, kind="stable")
    key, keep = key[o], keep[o]
    keys, first = np.unique(key, return_index=True)
    first = np.append(first, len(key))

    # Merged cities have several streets of the same name (Hamilton has a King Street West downtown
    # and another in Stoney Creek), so stretches far apart are listed as separate streets.
    ends = np.stack([np.column_stack([g["ax"], g["ay"]]), np.column_stack([g["bx"], g["by"]])], 1)[keep].astype(float)
    centres = [p for p in src.places if p[0] <= 4]
    centre_tree = cKDTree(np.column_stack(project([p[3] for p in centres], [p[4] for p in centres])))
    groups = []  # (name id, town id, edges, their end points)
    divided = 0
    for k in range(len(keys)):
        a, b = first[k], first[k + 1]
        name, town = int(keys[k] >> 32), int(keys[k] & 0xffffffff)
        pts = ends[a:b].reshape(-1, 2)
        if np.ptp(pts, axis=0).max() < SPLIT:
            groups.append((name, town, keep[a:b], pts))
            continue
        links = cKDTree(pts).query_pairs(SPLIT, output_type="ndarray")
        own = np.arange(0, len(pts), 2)
        n, label = connected_components(csr_matrix(
            (np.ones(len(links) + len(own), np.int8), (np.append(links[:, 0], own), np.append(links[:, 1], own + 1))),
            (len(pts), len(pts))), False)
        divided += n > 1
        for part in range(n):
            of = label == part
            where = town
            if n > 1:
                near = centres[centre_tree.query(pts[of].mean(0))[1]][1]
                if near != words[town]:
                    where = text(f"{near}, {words[town]}" if town else near)
                    words[where] = near + (", " + words[town] if town else "")
            groups.append((name, where, keep[a:b][of[::2]], pts[of], town))
    say(f"{divided:,} street names divided")
    groups.sort(key=lambda q: (words[q[0]].lower(), words[q[1]]))
    s_name, s_town = [q[0] for q in groups], [q[1] for q in groups]

    street = defaultdict(list)
    for n, q in enumerate(groups):
        street[plain(words[q[0]]), q[4] if len(q) > 4 else q[1]].append(n)
    # Match each address to its street by name and municipality.
    num, st = np.frombuffer(src.a_num, np.int32), np.frombuffer(src.a_street, np.int32)
    ax, ay = (np.rint(v).astype(np.int32) for v in project(np.frombuffer(src.a_lon), np.frombuffer(src.a_lat)))
    pairs, which, uses = np.unique(st.astype(np.int64) << 32 | town_at(ax, ay), return_inverse=True, return_counts=True)
    spoken = [plain(n) for n in src.street_ids]
    options = [street.get((spoken[p >> 32], p & 0xffffffff), []) for p in pairs.tolist()]
    match = np.array([o[0] if o else -1 for o in options], np.int32)
    missed = Counter()
    raw = list(src.street_ids)
    for p, m, n in zip(pairs.tolist(), match.tolist(), uses.tolist()):
        if m < 0:
            missed[raw[p >> 32]] += n
    at = match[which]
    by_pair = np.argsort(which, kind="stable")
    pair_at = np.append(0, np.cumsum(uses))
    for k, o in enumerate(options):
        if len(o) > 1:  # several streets of this name: take the nearest
            these = by_pair[pair_at[k]:pair_at[k + 1]]
            spots = np.column_stack([ax[these], ay[these]]).astype(float)
            at[these] = np.array(o)[np.argmin([cKDTree(groups[n][3]).query(spots)[0] for n in o], 0)]
    good = np.flatnonzero(at >= 0)
    good = good[np.lexsort((num[good], at[good]))]
    first_of = np.ones(len(good), bool)  # flats share a number: keep one
    first_of[1:] = (at[good][1:] != at[good][:-1]) | (num[good][1:] != num[good][:-1])
    good = good[first_of]
    h_at = np.searchsorted(at[good], np.arange(len(groups) + 1))

    s_edges, e_at = [], [0]
    for q in groups:
        s_edges.append(q[2])
        e_at.append(e_at[-1] + len(s_edges[-1]))
    section("S_NAME", np.array(s_name, np.int32))
    section("S_TOWN", np.array(s_town, np.int32))
    section("S_EDGEAT", np.array(e_at, np.int32))
    section("S_EDGES", np.concatenate(s_edges).astype(np.int32))
    section("S_HOUSAT", h_at.astype(np.int32))
    section("HOUSES", np.column_stack([num[good], ax[good], ay[good]]).astype(np.int32).reshape(-1))
    say(f"{len(groups):,} streets; {len(good):,} house numbers kept of {len(num):,} "
        f"({sum(missed.values()):,} on unknown streets, e.g. {[m[0] for m in missed.most_common(4)]})")


def build_points(src):
    px, py = project([p[3] for p in src.places], [p[4] for p in src.places])
    order = sorted(range(len(src.places)), key=lambda i: (src.places[i][0], -src.places[i][2]))
    section("PLACES", np.array([(int(px[i]), int(py[i]), text(src.places[i][1]), src.places[i][0], src.places[i][2])
                                for i in order], np.int32).reshape(-1))
    qx, qy = project([p[2] for p in src.pois], [p[3] for p in src.pois])
    rows = sorted({(p[0], int(x), int(y), text(p[1])) for p, x, y in zip(src.pois, qx, qy)})
    section("POIS", np.array(rows, np.int32).reshape(-1))
    say(f"{len(order):,} places, {len(rows):,} points of interest")


# ---- drawing ------------------------------------------------------------------------------------

def build_tiles(src, lakes):
    s, x, y = src.way_start, *(project(np.frombuffer(src.lon), np.frombuffer(src.lat)))
    xy = np.column_stack([x, y])
    roads = shapely.linestrings(xy, indices=np.repeat(np.arange(len(src.ways)), np.diff(np.frombuffer(s, np.int64))))
    extra = [(c, n, p) for c, n, p in src.lines if len(p) >= 2]
    more = np.array([to_units(LineString(p)) for _, _, p in extra], dtype=object)
    lines = np.concatenate([roads, more]) if len(more) else roads
    cls = np.array([w[1] | (16 if w[2] & LINK else 0) for w in src.ways] + [e[0] for e in extra])
    names = np.array([0 if w[2] & LINK else text(w[4]) for w in src.ways] + [text(e[1]) for e in extra])
    refs = np.array([0 if w[2] & LINK else text(w[5]) for w in src.ways] + [0] * len(extra))
    water = shapely.make_valid(np.array([l[1] for l in lakes], dtype=object))
    area = shapely.area(water)
    north = shapely.bounds(water)[:, 3] < project(0, SMALLEST_LAKE[-1][0])[1]

    for level, (shift, least, smooth, smallest) in enumerate(LEVELS):
        size = 1 << shift
        cols, rows = ((X1 - X0) >> shift) + 1, ((Y1 - Y0) >> shift) + 1
        tiles = [[bytearray(), 0, bytearray(), 0] for _ in range(cols * rows)]

        north_smooth, north_smallest = NORTH_LAKES[level]
        pick = np.flatnonzero(area >= np.where(north, north_smallest, smallest))
        shapes = shapely.make_valid(shapely.simplify(water[pick], np.where(north[pick], north_smooth, smooth)))
        for shape in shapes:
            bx0, by0, bx1, by1 = shape.bounds
            c0, c1 = max(0, int(bx0 - X0) >> shift), min(cols - 1, int(bx1 - X0) >> shift)
            r0, r1 = max(0, int(by0 - Y0) >> shift), min(rows - 1, int(by1 - Y0) >> shift)
            pieces = [(shape, c0, r0, c1, r1)] if c0 <= c1 and r0 <= r1 else []
            while pieces:  # halve the big ones, which is far quicker than cutting every tile from the whole
                g, a0, b0, a1, b1 = pieces.pop()
                pad = size // 64
                g = shapely.clip_by_rect(g, X0 + a0 * size - pad, Y0 + b0 * size - pad,
                                         X0 + (a1 + 1) * size + pad, Y0 + (b1 + 1) * size + pad)
                if g.is_empty:
                    continue
                if a0 < a1 and a1 - a0 >= b1 - b0:
                    m = (a0 + a1) // 2
                    pieces += [(g, a0, b0, m, b1), (g, m + 1, b0, a1, b1)]
                elif b0 < b1:
                    m = (b0 + b1) // 2
                    pieces += [(g, a0, b0, a1, m), (g, a0, m + 1, a1, b1)]
                else:
                    tile = tiles[b0 * cols + a0]
                    ox, oy = X0 + a0 * size, Y0 + b0 * size
                    for poly in shapely.get_parts(shapely.get_parts(g)):
                        if poly.geom_type != "Polygon":
                            continue
                        rings = [poly.exterior, *poly.interiors]
                        varint(tile[0], len(rings))
                        for ring in rings:
                            pts = np.rint(shapely.get_coordinates(ring)[:-1]).astype(int).tolist()
                            varint(tile[0], len(pts))
                            deltas(tile[0], pts, ox, oy)
                        tile[1] += 1

        road = cls & 15
        show = np.flatnonzero((road <= least) | (road == FERRY) | ((road == RIVER) & (level < 2)) |
                              ((road == RAIL) & (level < 2)))
        if level:
            show = show[(cls[show] & 16) == 0]
        show = show[np.argsort(-road[show], kind="stable")]  # big roads last, so they draw on top
        thin = shapely.simplify(lines[show], smooth, preserve_topology=False)
        coords, which = shapely.get_coordinates(thin, return_index=True)
        coords = np.rint(coords).astype(np.int64)
        first = np.searchsorted(which, np.arange(len(show) + 1)).tolist()
        tx, ty = (coords[:, 0] - X0) >> shift, (coords[:, 1] - Y0) >> shift
        flat, tx, ty = coords.tolist(), tx.tolist(), ty.tolist()
        for i, k in enumerate(show.tolist()):
            head = (int(cls[k]), int(names[k]), int(refs[k]))
            runs = {}  # tile -> list of [first point, last point]
            for p in range(first[i], first[i + 1] - 1):
                ca, cb = sorted((tx[p], tx[p + 1]))
                ra, rb = sorted((ty[p], ty[p + 1]))
                for r in range(max(ra, 0), min(rb, rows - 1) + 1):
                    for c in range(max(ca, 0), min(cb, cols - 1) + 1):
                        got = runs.setdefault(r * cols + c, [])
                        if got and got[-1][1] == p:
                            got[-1][1] = p + 1
                        else:
                            got.append([p, p + 1])
            for t, spans in runs.items():
                out = tiles[t]
                ox, oy = X0 + (t % cols) * size, Y0 + (t // cols) * size
                for a, b in spans:
                    for v in head:
                        varint(out[2], v)
                    varint(out[2], b - a + 1)
                    deltas(out[2], flat[a:b + 1], ox, oy)
                    out[3] += 1

        blob, at = bytearray(), [0]
        for wb, wn, lb, ln in tiles:
            if wn or ln:
                varint(blob, wn)
                blob += wb
                varint(blob, ln)
                blob += lb
            at.append(len(blob))
        section(f"T{level}_HEAD", np.array([X0, Y0, shift, cols, rows], np.int32))
        section(f"T{level}_AT", np.array(at, np.int32))
        section(f"T{level}", blob)
        say(f"level {level}: {cols} x {rows} tiles, {len(shapes):,} lakes, {len(show):,} lines")


def main(source, lakes_file, target, date):
    # Read in a separate process, so that all its memory is given back before the building starts.
    cache = source + ".read"
    if not os.path.exists(cache) or os.path.getmtime(cache) < os.path.getmtime(source):
        subprocess.run([sys.executable, __file__, "--read", source, cache], check=True)
    with open(cache, "rb") as f:
        src = pickle.load(f)
    say(f"read {len(src.ways):,} roads, {len(src.a_num):,} addresses, {len(src.water):,}+{len(src.water_rel):,} lakes")
    lakes = [(n, to_units(a)) for n, a in great_lakes(lakes_file)]
    whole = {n for n, _ in lakes}
    broken = []
    for _, name, members in src.water_rel:
        if name in whole:
            continue
        a = src.assemble(members)
        if a is None:
            broken.append(name)
        elif big_enough(a.area, a.bounds[1]):
            lakes.append((name, to_units(a)))
    lakes += [(n, to_units(shapely.Polygon(c))) for n, c in src.water]
    view = box(X0, Y0, X1, Y1)
    lakes = [l for l in lakes if l[1].intersects(view)]
    say(f"{len(lakes):,} lakes; {len(broken)} incomplete: {[b for b in broken if b][:12]}")

    g = build_graph(src)
    build_search(src, g, town_map(src))
    build_points(src)
    build_tiles(src, lakes)
    offsets, blob = [0], bytearray()
    for s in strings:
        blob += s.encode()
        offsets.append(len(blob))
    section("STR_AT", np.array(offsets, np.int32))
    section("STR", blob)
    section("DATE", date.encode())
    write(target)


def read(source, cache):
    src = Source(source)
    with open(cache + ".part", "wb") as f:
        pickle.dump(src, f, pickle.HIGHEST_PROTOCOL)
    os.replace(cache + ".part", cache)


if __name__ == "__main__":
    if sys.argv[1] == "--read":
        read(*sys.argv[2:4])
        sys.exit()
    main(*sys.argv[1:5])
