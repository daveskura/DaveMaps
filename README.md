# DaveMaps

An old-school car GPS for Android: a road map of southern Ontario, turn-by-turn directions and
nothing that needs a network. The whole map is inside the app, and the app has no internet
permission, so Android itself stops it from going online.

## What it covers

The goal is offline maps and emergency locations for all of Ontario. It is not there yet. Today it has:

- **Roads and directions**: southern Ontario, from Windsor to Ottawa and Cornwall, and north to about Sudbury and
  North Bay. Places farther north, such as Sault Ste. Marie, Timmins and Thunder Bay, are not on the map yet.
- **Emergency locations**: Toronto, Peel, Halton, Hamilton, Niagara Region, York Region, Durham Region, Waterloo Region, Guelph, Brantford, Windsor, Chatham-Kent, Sarnia, Stratford, Woodstock, Owen Sound, Orillia, Greater Sudbury, North Bay, Cornwall, LaSalle, Tecumseh, Point Edward, Ingersoll, Tillsonburg, St. Thomas, Collingwood, Brockville, Pembroke, Midland, Cobourg, Leamington, Huntsville, Ottawa,
  London, Barrie, Orangeville, Peterborough, Belleville and Kingston. Elsewhere, **FIND, EMERGENCY** lists the
  nearest places in those areas, which may be far away.
- **Landmarks, parks and campgrounds**: 76 across Canada, at the end of the **FIND, EMERGENCY** list. Most are outside
  the map, so they show a position and a distance but no directions. Their notes say so.

More areas are added with each version.

## Install on Android

You need an Android phone with GPS, running Android 8 or newer, and about 150 MB of space.

1. On the phone, download the APK from the [latest release](https://github.com/daveskura/DaveMaps/releases/latest).
2. Open it, and allow installs from your browser if Android asks. It may warn that the
   developer is unknown, which is normal for apps from outside the Play Store.
3. When the app asks for location, choose **Precise** and **While using the app**.

**Do not rely on this as your only navigation.** The map can be wrong or out of date. Obey signs, and set your
route before driving. In an emergency call 911 if you can.

## iPhone

DaveMaps does not run on iPhone, but the emergency places can be loaded into
[Organic Maps](https://organicmaps.app/), a free app from another developer that also works offline.

1. Install Organic Maps from the App Store, open it, and download the maps for your area.
2. Download [Emergency_Directory.gpx](https://github.com/daveskura/DaveMaps/releases/latest/download/Emergency_Directory.gpx),
   the emergency places as a GPS file.
3. In the Files app, touch and hold that file and choose **Import with Organic Maps**. The places appear under
   Bookmarks and Tracks.

Do this while you have the internet. Then turn on airplane mode, leave Location on, and check that it works.

## Using it

- **FIND**: an address (`240 KING ST W KITCHENER`), a cross street, a town, or gas, food, lodging,
  hospitals and pharmacies nearby. Then press **GO!**
  Or press **SHOW ON MAP** to put a flag on it. An address that is not on the map gets the closest match.
- **FIND, COORDINATES**: `43.4516, -80.4925` or `N 43 27.096 W 80 29.550`. **SHOW ON MAP** puts a flag on
  exactly that spot, whatever is or is not there.
- **FIND, EMERGENCY**: hospitals, pharmacies, shelters, water, food banks and more in Peel, Halton, Hamilton,
  Niagara Region, Toronto, Waterloo Region, Guelph, Brantford, Windsor, Chatham-Kent, Sarnia, Stratford, Woodstock, Owen Sound, Orillia, Greater Sudbury, North Bay, Cornwall, LaSalle, Tecumseh, Point Edward, Ingersoll, Tillsonburg, St. Thomas, Collingwood, Brockville, Pembroke, Midland, Cobourg, Leamington, Huntsville, York Region, Durham Region, Ottawa, London, Barrie, Orangeville, Peterborough, Belleville
  and Kingston, nearest first, with phone, hours and who may use them.
  Press **SHOW** to list only the places within a distance, or in one city.
- Directions are for cars. The map has no footpaths, so on foot use **SHOW ON MAP** and choose your own safe streets.
- **Green banner**: the next turn. Tap it for the full list of directions.
- **Drag** the map to look around, **CAR** to come back. **Press and hold** to drop a flag and go there.
- **DEMO DRIVE** (on the directions page) plays the trip without moving.
- **SETUP**: km or miles, night colours, voice, avoiding tolls, highways or ferries.
- **SETUP, ABOUT DAVEMAPS**: which version you have, a link to the latest one, when each area of the emergency
  directory was last checked, and credits.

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

**FIND, EMERGENCY** comes from the text files in `directory`, one for each area: `peel.tsv`, `halton.tsv`,
`hamilton.tsv`, `barrie.tsv`, `belleville.tsv`, `brantford.tsv`, `brockville.tsv`, `canada-waypoints.tsv` (landmarks, parks and campgrounds), `chatham-kent.tsv`, `cobourg.tsv`, `collingwood.tsv`, `cornwall.tsv`, `durham.tsv`, `guelph.tsv`, `huntsville.tsv`, `ingersoll.tsv`, `kingston.tsv`, `lasalle.tsv`, `leamington.tsv`, `london.tsv`, `midland.tsv`, `niagara.tsv`, `north-bay.tsv`, `orangeville.tsv`, `orillia.tsv`, `ottawa.tsv`, `owen-sound.tsv`, `pembroke.tsv`, `peterborough.tsv`, `point-edward.tsv`, `sarnia.tsv`, `st-thomas.tsv`, `stratford.tsv`, `sudbury.tsv`, `tecumseh.tsv`, `tillsonburg.tsv`, `toronto.tsv`, `waterloo.tsv`, `windsor.tsv`, `woodstock.tsv` and `york.tsv`. These are the master copy, and each can be updated without touching the others. Edit them on GitHub, in a
text editor or in Excel. They have a tab between columns and must be saved as UTF-8 text. After a change, put the new
date in the `# Checked:` line.

To add an area, add another file with the same column headings and these lines at the top:

- `# Area:` its name
- `# Checked:` the year and month the entries were last checked
- `# Bounds:` south, west, north and east limits in degrees, to catch misplaced entries
- `# Credit:` one line for each source whose licence asks for credit. Add it to the credits below too.

Every `ID` must be different across all the files. Leave the latitude and longitude empty if the position is not known:
the place stays in the file, but is left out of the app. A new category must also be added to `Directory.kt`.

The build joins the files into the app and stops if it finds a mistake, giving the file and line. To check them without
building the app, run `gradlew joinDirectory`. People get the changes with the next release of the app.

The build also rewrites `directory/Emergency_Directory.gpx`, which has every area in one file and is the only way iPhone
users get the directory. Do not edit it by hand. Commit it along with the area files, and attach it to every release under
that exact name, because the iPhone link above opens the copy on the latest release.

`directory/notes` is for reference and is not in the app: `left_out.tsv` has places that were removed and why, so they are
not added again by mistake, and `elected_contacts.tsv` has elected and city contacts.

Everything in it goes to everyone who gets the app, so keep private addresses out.

## Private places

Family addresses and meeting places go in `private/private_places.json`, which Git ignores and which is never
built into the app. Copy the layout of `tools/private_places.example.json`: each place needs a `name`, and either
an `address` (with its town, or GPS coordinates) or `lat` and `lon`; `phone` and `note` are optional.

- Phone plugged into this PC: `python tools/send_private.py`
- Any other phone: copy the file to it, then SETUP, Private places, LOAD. Delete the copy afterwards.

They show under FIND, PRIVATE.

## Check that an APK is genuine

Every official release is signed with the same key. You can check that a copy is genuine by comparing its
certificate fingerprint with this one:

- Package name: `io.github.daveskura.davemaps`
- Certificate SHA-256:

```
27:8A:C0:BD:E4:0F:8B:5B:A7:1D:3B:62:53:9F:46:51:C9:C9:7C:B1:03:C1:A4:38:9F:2F:34:E3:B2:25:06:D8
```

To see the fingerprint of an APK, run `apksigner verify --print-certs DaveMaps.apk` (`apksigner` comes with the
Android SDK build tools). It prints the same value in lowercase without the colons. This is not the file
checksum that GitHub shows beside a download.

## Credit

The code is under the [MIT licence](LICENSE). The data is not; it belongs to its sources:

- The map (`map` and `tools/great_lakes.json`) is made from OpenStreetMap: © OpenStreetMap contributors, under the
  [Open Database Licence](https://www.openstreetmap.org/copyright). Anything you make from it must credit them and
  stay under that licence.
- The emergency directory was compiled in December 2026 and January 2027 from OpenStreetMap,
  [Overture Maps](https://docs.overturemaps.org/attribution/), and the open data and websites of the City of Hamilton,
  City of Mississauga, City of Brampton, City of Burlington, City of Toronto, City of Kitchener, City of
  Waterloo, City of Cambridge, Region of Waterloo, City of Guelph, City of Brantford, City of Windsor, Municipality of Chatham-Kent, City of Sarnia, County of Lambton, City of Stratford, City of Woodstock, City of Owen Sound, City of Orillia, City of Greater Sudbury, Greater Sudbury Public Library, City of North Bay, District of Nipissing, City of Cornwall, Town of LaSalle, Town of Tecumseh, Village of Point Edward, Town of Ingersoll, Town of Tillsonburg, City of St. Thomas, Town of Collingwood, City of Brockville, Brockville Public Library, United Counties of Leeds and Grenville, City of Pembroke, County of Renfrew, The Grind Pembroke, Town of Midland, Midland Public Library, Town of Cobourg, Cobourg Police Service, Northumberland County, Municipality of Leamington, County of Essex, Town of Huntsville, Southwestern Public Health, Lambton County Library, County of Simcoe, York Region, Durham Region, Niagara Region, City of Niagara Falls, Town of Lincoln, Town of Fort Erie, City of Pickering, City of Oshawa, Town of Ajax, Town of Whitby, City of Ottawa, City of London, City of Barrie, Town of Orangeville, City of Kingston, Region of Peel, Halton Region, and the towns of Oakville,
  Milton, Halton Hills and Caledon, among others. Each entry names its source. None of them endorses this app.

  Their notices and terms:
  - Overture Maps Foundation, overturemaps.org. Includes data from Foursquare: Copyright 2024 Foursquare Labs, Inc. All
    rights reserved.
  - Contains public sector Data made available under the City of Hamilton's Open Data Licence.
  - Contains public sector Information made available under The Regional Municipality of Peel's
    [Open Data Licence - Version 1.0](https://data.peelregion.ca/pages/license).
  - Contains information licensed under the
    [Open Government Licence - Town of Oakville](https://www.oakville.ca/town-hall/plans-strategies/open-data/open-data-licence).
  - Contains information licensed under the
    [Open Government Licence - Milton](https://discover-milton.hub.arcgis.com/pages/disclaimer-and-terms-of-use).
  - Contains information licensed under the
    [Open Government Licence – Toronto](https://open.toronto.ca/open-data-licence/).
  - Contains information provided by the Regional Municipality of Waterloo under licence.
  - Contains information licensed under the Open Government Licence -
    [The Corporation of the City of Kitchener](https://www.kitchener.ca/en/council-and-city-administration/open-data-licence.aspx).
  - Contains information licensed under the
    [Open Government Licence – City of Cambridge](https://maps.cambridge.ca/images/opendata/Open%20Data%20Licence.pdf).
  - Contains information licensed under the Open Government Licence – City of Ottawa.
  - Contains information licensed under the
    [Open Government Licence – Barrie](https://www.barrie.ca/Online%20Services/PublishingImages/OpenData_Images/COB_DataLicense.pdf).
  - Contains information licensed under the Open Government Licence – Orangeville.
  - Contains information licensed under the
    [Open Data Licence – City of Kingston](https://www.cityofkingston.ca/documents/10180/144997/CityofKingston_OpenDataLicense.pdf).
  - City of London open data, used and passed on under its
    [Terms of Use](https://london.maps.arcgis.com/sharing/rest/content/items/e31458fd0c7e41dd9f93144a9550781d/data).
  - Contains public sector information made available under The Regional Municipality of York's
    [Open Data Licence](https://insights-york.opendata.arcgis.com/documents/york-region-open-data-licence/explore).
  - Contains public sector information made available under The Regional Municipality of Durham's
    [Open Data Licence](https://www.durham.ca/en/regional-government/resources/Documents/OpenDataLicenceAgreement.pdf).
  - Contains public sector Information made available under The Corporation of the Town of Ajax's
    [Open Data Licence](https://townofajax.maps.arcgis.com/sharing/rest/content/items/22e2d8e248724d7cb0310dc2db675abd/data).
  - Contains public sector Information made available under The City of Pickering's
    [Open Data Licence](https://www.pickering.ca/en/city-hall/resources/OpenDataLicencePickeringV1.pdf).
  - Contains information licensed under the Open Government Licence –
    [The Corporation of the Town of Whitby](https://whitby.maps.arcgis.com/sharing/rest/content/items/223810efc31c40b3aff99dd74f809a97/data).
  - Contains information licensed under the Open Government Licence –
    [The Corporation of the City of Oshawa](https://map.oshawa.ca/OpenData/Open%20Government%20Licence%20version%202.0%20-%20Oshawa.pdf).
  - Contains information licensed under the
    [Open Government Licence – Niagara Region](https://niagaraopendata.ca/pages/open-government-license-2-0-niagara-region).
  - Contains information licensed under the
    [Open Government Licence – Niagara Falls](https://open.niagarafalls.ca/pages/open-government-licence).
  - Contains information licensed under the
    [Open Government Licence – Town of Lincoln](https://niagaraopendata.ca/pages/open-government-license-2-0-town-of-lincoln).
  - Contains information licensed under the
    [Open Government Licence – Town of Fort Erie](https://niagaraopendata.ca/pages/open-government-license-2-0-town-of-fort-erie).
  - Contains information provided by the City of Guelph under an
    [open government license](https://www.arcgis.com/home/item.html?id=1ab18a395cdd4c7bbc79806f3948c58b).
  - Contains information licensed under the
    [Open Government Licence – Brantford](https://www.brantford.ca/your-government/open-data/open-data-licence/).
  - Contains information licensed under the
    [Open Government Licence – The Corporation of the City of Windsor](https://opendata.citywindsor.ca/Documents/OpenDataTermsofUse.pdf).
  - Most Toronto food bank details come from [Daily Bread Food Bank](https://www.dailybread.ca/).
  - Contains data from the City of Brampton, adapted, under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0).
  - Contains City of Mississauga and City of Burlington open data. Anyone reusing that data is bound by the same terms:
    [Mississauga](https://mississauga.ca/file/COM/CityOfMississaugaTermsOfUse.pdf),
    [Burlington](https://opendata.burlington.ca/3D/2020/termsofuse.pdf).
  - The washroom and drinking water lists are available under the
    [Open Database Licence](https://opendatacommons.org/licenses/odbl). City terms above still apply to city entries.
