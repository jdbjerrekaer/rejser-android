# rejser-android

A simple travel planner for one phone: a Samsung Galaxy Folder2 (SM-G1650), Android 7.1.1, 480x800, T9 keypad plus touch.
The official Rejseplanen app needs Android 8.

## What it does

- The start screen learns: the trip she usually takes at this time of day is large, with when she must leave.
- The first time it asks for home and work and saves the trip both ways as 1 and 2.
- Trips from A to B: times, changes, delays, platforms where the data has them. Departures from a stop.
- Keeps her last trips and places. Hold OK on a place to save it as Hjem, Arbejde or an own name.
- Without a connection it shows the last trips it saw, with the time it saw them.
- Not included: tickets, prices, map, GPS, "arrive by".

## Keys

Start: 1 to 9 opens that trip, 0 is a new trip, `*` the way back, OK the large trip, hold OK to move or remove one.
Trips: left and right are earlier and later, `*` turns the trip around, `#` shows departures, four digits set the time (0830).
One trip: left and right are the previous and next trip. New trip: OK takes the top suggestion. The grey line says what the keys do now.

## Saved answers

Kept on the phone, in the app's cache folder: places for 30 days, times for 45 seconds. Open screens ask again every minute, so a
delay is never hidden by a saved answer. For testing, a file called `keep` in that folder makes times last an hour.

## Data

Now: [Transitous](https://transitous.org/api/), which has Rejseplanen's Danish timetables, no key. Its rules: non-commercial, a finished
app must have public code, a User-Agent that names the app and a contact, a visible link to transitous.org/sources, few requests. This is a prototype on it.

Later: Rejseplan API 2.0 with an accessId (applied for as a private person). Only `Transitous.kt` knows the data source: rewrite
`places`, `trips`, `departures` and `parseTrips`, then change the credit line in `strings.xml` to Rejseplan (CC BY 4.0).
Never put the accessId in git. It ends up in the apk, so do not share the apk.

Learned on the way: the biggest stations can carry a foreign id (Odense St. is `de-DELFI_...`), so do not filter on `dk-rejseplanen` alone.

## Work on it

On the Mac: `./dev.sh` builds on a Linux machine over ssh (its name is in the file `.build-host`, not in git) and opens it on the connected phone or emulator, `./dev.sh build` only makes `rejser.apk`,
`./dev.sh test` runs the checks. `compare.py FROM_ID TO_ID` compares the trips on the emulator's screen with the service's own answer.

The emulator is Android 6 and lacks the root certificate the service uses (ISRG Root X1). The app brings it for Android 7 and newer
(`res/xml/network.xml`); the emulator needs it added by hand.

Not tested yet: the real phone, its T9 text input, and mobile data.
