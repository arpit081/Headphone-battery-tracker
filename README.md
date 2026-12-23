<p align="center">
  <img src="docs/images/banner.png" alt="Headphone Tracker: find out how long your headphones really last, and how that compares with what the box promised" width="100%">
</p>

<p align="center">
  <a href="https://github.com/arpit081/Headphone-battery-tracker/actions/workflows/build.yml"><img src="https://github.com/arpit081/Headphone-battery-tracker/actions/workflows/build.yml/badge.svg" alt="Build status"></a>
  <img src="https://img.shields.io/badge/Android-12%2B-3987E5" alt="Android 12 or newer">
  <img src="https://img.shields.io/badge/Kotlin-2.2-3987E5" alt="Kotlin 2.2">
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-3987E5" alt="Built with Jetpack Compose">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-3987E5" alt="MIT license"></a>
</p>

The box says 30 hours. Is that what you get? Headphone Tracker is an Android app that records how your Bluetooth headphones use their battery, works out how long a full charge really lasts, and compares it with the manufacturer's claim. Over time, it shows whether the battery is wearing out.

<table>
  <tr>
    <td width="25%"><img src="docs/images/home.png" alt="Home screen: 56% battery, about 16 hours left, noise cancelling on"></td>
    <td width="25%"><img src="docs/images/earbuds.png" alt="Earbuds screen: separate left, right and case battery levels"></td>
    <td width="25%"><img src="docs/images/stats.png" alt="Statistics: battery over time, and battery used per listening mode"></td>
    <td width="25%"><img src="docs/images/health.png" alt="Battery health: runtime of each charge next to the claimed 40 hours"></td>
  </tr>
  <tr>
    <td align="center">Live battery and mode</td>
    <td align="center">Left, right and case</td>
    <td align="center">Drain by mode</td>
    <td align="center">Battery health</td>
  </tr>
</table>

<p align="center"><sub>Real app screens, filled with sample data.</sub></p>

## Features

- **Real battery life.** Measures drain separately for noise cancelling, ambient and normal listening, and estimates the time left at your own rate.
- **Claimed vs. actual.** Published battery claims for 260+ models from 29 brands are built in. You can type in the figure for any other model.
- **Battery health.** Learns from your first three charges, then shows how later charges compare. You never need to drain the battery from 100% to 0%.
- **Live link.** Reads exact battery levels and the listening mode directly from supported Sony, Bose, realme, OPPO and OnePlus models, and can switch modes on many of them.
- **Light on battery.** Reacts to Bluetooth events instead of polling constantly, and sleeps when no headphones are connected.
- **Private.** No account, no ads and no internet permission. Your data stays on your phone, unless you use Android's own backup.

## Supported headphones

| Headphones | Battery reading | Listening mode | Status |
|---|---|---|---|
| Sony WH-1000XM5 | Exact, 1% steps | Detected automatically | Tested on a real device |
| Other Sony, Bose, and realme / OPPO / OnePlus earbuds | Read from the headphones | Detected automatically where supported | Built from protocol notes, needs testing |
| Everything else | From Android, usually 10% steps | Chosen by hand | Works if the headphones report their battery |

Own a model that isn't tested yet? [Tell me how it works](https://github.com/arpit081/Headphone-battery-tracker/issues/new?template=headphone-report.yml). The app has a link log you can copy into the report.

## Getting started

You need an Android 12 or newer phone and a recent version of Android Studio. The emulator can't connect to real Bluetooth headphones.

```bash
git clone https://github.com/arpit081/Headphone-battery-tracker.git
cd Headphone-battery-tracker
./gradlew installDebug
```

Or open the folder in Android Studio and press **Run**. Then:

1. Allow Bluetooth access and connect your headphones.
2. Turn on **Record in the background**.
3. Listen as usual. Health appears after a charge with at least 30% used (50% if your headphones report in 10% steps).

## How it works

```mermaid
flowchart LR
    H([Headphones]) -->|Sony, Bose, OPPO protocols| L[Live link]
    H -->|Android battery value| M[Monitor]
    L --> T[Tracking service]
    M --> T
    T --> D[(SQLite)]
    D --> C[Drain and health]
    K[Claims for 260+ models] --> C
    C --> U[Home and stats]
```

Headphones don't report their true battery health, so the app estimates it:

1. **Split the history into charges.** A jump in battery level marks a new charge.
2. **Measure the runtime.** Listening time and battery used give the hours a full charge would last.
3. **Make modes comparable.** Noise cancelling uses more power, so hours are weighted using the manufacturer's own figures.
4. **Compare.** The result is shown against the claim, and against the average of your first three charges.

Claims are measured in lab conditions, so landing a little below 100% is normal even for new headphones.

## Project structure

```
app/src/main/java/com/arpit/headphonebatterytracker/
├── headphones/     Detection, model list and battery claims
├── link/           Opens, retries and closes live connections
├── sony/           Sony protocol, v1 and v2
├── bose/           Bose BMAP protocol
├── opo/            realme / OPPO / OnePlus protocol
├── tracking/       Background service, storage, drain and health
├── ui/             Home and statistics screens
└── diagnostics/    Bluetooth details and link logs
```

Run the unit tests with `./gradlew testDebugUnitTest`.

## Documentation

- [Protocol notes](docs/PROTOCOLS.md): how the app talks to each brand
- [Project plan](docs/PLAN.md): goals, constraints and findings
- [Missing data](missingdata.md): models and figures that still need work
- [Changelog](CHANGELOG.md)

## Credits

The protocol code was written independently, using public documentation and research from [Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge), [SonyHeadphonesClient](https://github.com/Plutoberth/SonyHeadphonesClient), bosectl and earshot.

This is an independent project. It is not affiliated with or endorsed by Sony, Bose, realme, OPPO, OnePlus or any other brand named here. Product names belong to their owners.

## License

[MIT](LICENSE)
