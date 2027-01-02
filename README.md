# Rejser

A Danish public transport planner for a phone with real keys.

It is made for the Samsung Galaxy Folder2: a flip phone from 2017 with a number pad, a 480x800 screen and Android 7.1.1.
The official Rejseplanen app needs Android 8. Rejser does the part you need every day, and every step works without touching the screen.

![The start screen with the next departure, a list of trips, and one trip stop by stop](docs/screens.png)

## What it does

- **Shows when to leave.** The trip you usually take at this time of day is large on the start screen, with the minutes until you must go and the next departures after it.
- **Learns on the phone.** It counts which trips you use, when, and on weekdays or weekends. That stays on the phone.
- **Asks for home, then for work.** One question at a time, and it asks again until it has both. Then the start screen opens with the trip there as number 1 and the way back as number 2.
- **Shows what goes wrong.** Delays, cancellations, platforms and the time you have to change.
- **Starts from where you are.** "Min placering" is the first choice under "Fra". If you have allowed it, the app starts looking when you open a new trip, so the answer is ready sooner. The position is only sent to Rejseplanen, or to Transitous when Rejseplanen does not answer, when you pick it, and is not added to your places.
- **Has two widgets.** One shows the next departure. The other is a search bar that opens the app ready to type.
- **Works with a bad connection.** Without internet it shows the last trips it saw, and says when that was.

It does not do tickets, prices, maps or "arrive by".

![The first question, the second question, and the start screen right after](docs/search.png)

![A new trip: places with icons, typing a stop, and the trips from where you are](docs/new.png)

![The two widgets: the next departure, and the search bar](docs/widget.png)

You can type `norreport` for Nørreport. The letters æ, ø and å take many presses on a number pad.

## The keys

The grey line at the bottom of each screen says what the keys do right now.

| Screen | Key | What happens |
| --- | --- | --- |
| Start | `1` to `9` | Opens that trip |
| | `0` | New trip |
| | `#` | Change home and work |
| | `*` | The way back |
| | Hold `OK` | Move or remove a trip |
| Trips | `←` `→` | Earlier, later |
| | `*` | Turns the trip around |
| | `#` | Departures from the stop, when the trip starts at one |
| | `0830` | Leave at 08:30 |
| One trip | `←` `→` | Previous trip, next trip |
| New trip | `OK` | Takes the top suggestion |
| | Hold `OK` on a place in the list | Saves it as home, work or a name of your own |

## Status

Version 0.1. It runs in an Android 6 emulator with the Folder2's screen size. On the real phone it installs and opens; the rest, the widgets and the location included, has not been tried there yet.
The app is in Danish only, and there is no finished download: you build it yourself.

## Build it

You need JDK 17, Gradle 8.5 and the Android SDK (platform 34).

```bash
cd android
gradle :app:testDebugUnitTest :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

`dev.sh` is for building on a Linux machine over ssh and installing from a Mac. Put the machine's ssh name in a file called `.build-host`.
That machine needs `~/tools/jdk17`, `~/tools/gradle-8.5` and `~/Android/Sdk`. `./dev.sh` builds and installs, `./dev.sh test` runs the tests.

It is plain Kotlin and Android views with no libraries, which keeps the app at about 170 KB.

| File | What it holds |
| --- | --- |
| `MainActivity.kt` | The screens and the keys |
| `Lines.kt` | What each line in a list says |
| `Row.kt`, `RowAdapter.kt` | One line, and how it is drawn |
| `Widget.kt` | The two widgets |
| `Here.kt` | Finding where the phone is |
| `Upcoming.kt` | The next departures on the start screen |
| `Dialogs.kt` | The menus on hold OK |
| `Model.kt`, `Clock.kt` | Trips and stops, dates and times |
| `Source.kt` | Asks Rejseplanen, then Transitous if that fails |
| `Rejseplanen.kt` | The first data source |
| `Transitous.kt` | The backup |
| `Habit.kt` | Guessing the trip you want now |
| `Saved.kt` | Trips, places and names on the phone |
| `Icons.kt` | Badges, arrows and the route line |

`compare.py FROM_ID TO_ID` compares the trips on the emulator's screen with Transitous' own answer, so use it on a build without `rejseplanen.aid`.

Use an emulator with Android 7.1 or newer. Older ones lack the root certificate Transitous uses (ISRG Root X1), so without Rejseplanen the app shows "Ingen forbindelse"
(no connection) until you add it to the emulator yourself.

## Data

Places, times, delays and platforms come from the service behind [rejseplanen.dk](https://www.rejseplanen.dk). It is not a public API, so it can change without notice.
It needs the access id that website uses, which is not in this repository. Put it in `android/local.properties` as `rejseplanen.aid=...`. Without it the app only uses Transitous.

When Rejseplanen does not answer, the app asks [Transitous](https://transitous.org), a free service run by volunteers, and leaves Rejseplanen alone for two minutes.
[These are its sources](https://transitous.org/sources). Its [rules](https://transitous.org/api/) ask for non-commercial use, open code and few requests.

So the app saves answers on the phone: places for 30 days and times for 45 seconds. An open screen asks again about once a minute, so delays still come through.

Rejser is a private project. It has no connection to Rejseplanen or Samsung.

## Contact

Questions or problems: [open an issue](https://github.com/jdbjerrekaer/rejser-android/issues).

## Licence

[MIT](LICENSE)
