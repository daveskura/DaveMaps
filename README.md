# DaveMaps

An old-school car GPS for Android: a road map of southern Ontario, turn-by-turn directions and
nothing that needs a network. The whole map is inside the app, and the app has no internet
permission, so Android itself stops it from going online.

## Using it

- **FIND**: an address (`240 KING ST W KITCHENER`), a cross street, a town, or gas, food, lodging,
  hospitals and pharmacies nearby. Then press **GO!**
- **FIND, COORDINATES**: `43.4516, -80.4925` or `N 43 27.096 W 80 29.550`.
- **FIND, EMERGENCY**: hospitals, shelters, water, food banks and more, nearest first, with phone, hours
  and who may use them.
- **Green banner**: the next turn. Tap it for the full list of directions.
- **Drag** the map to look around, **CAR** to come back. **Press and hold** to drop a flag and go there.
- **DEMO DRIVE** (on the directions page) plays the trip without moving.
- **SETUP**: km or miles, night colours, voice, avoiding tolls, highways or ferries.

The 407 is avoided unless you allow it in SETUP.

The first satellite fix with no network can take several minutes under open sky. Voice needs an
English voice stored on the phone (Android Settings, Text-to-speech); without one the app beeps.

## Updating the map

Roads change, so refresh the map once or twice a year. This is the only step that needs the internet, and it
happens on the PC. You need Python and about 3 GB of free disk space.

1. `pip install osmium numpy scipy shapely`
2. Download `ontario-latest.osm.pbf` from https://download.geofabrik.de/north-america/canada/ontario.html
3. `python tools/1_extract.py ontario-latest.osm.pbf small.osm.pbf`
4. `python tools/2_build.py small.osm.pbf tools/great_lakes.json map/southern_ontario.map.gz 2026-12-29`
   (put in the date of the download)
5. Build and install the app.

The unit tests (`gradlew testDebugUnitTest`) run real trips on the new map; run them after an update.

`tools/great_lakes.json` holds the full Great Lakes shorelines, which the Ontario file cuts off at the border.

## Updating the emergency directory

**FIND, EMERGENCY** comes from the spreadsheet in `tools`. After changing it, with `openpyxl` installed:

`python tools/3_directory.py tools/Southern_Ontario_Emergency_Directory_v5.xlsx app/src/main/assets/emergency.tsv`

Everything in it goes to everyone who gets the app, so keep private addresses out.

## Private places

Family addresses and meeting places go in `private/private_places.json`, which Git ignores and which is never
built into the app. Copy the layout of `tools/private_places.example.json`: each place needs a `name`, and either
an `address` (with its town, or GPS coordinates) or `lat` and `lon`; `phone` and `note` are optional.

- Phone plugged into this PC: `python tools/send_private.py`
- Any other phone: copy the file to it, then SETUP, Private places, LOAD. Delete the copy afterwards.

They show under FIND, PRIVATE.

## Credit

Map data © OpenStreetMap contributors, under the
[Open Database Licence](https://www.openstreetmap.org/copyright).
