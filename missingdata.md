# Missing data

Data the app needs but doesn't have yet. Used by `headphones/HeadphoneCatalog.kt` (company claims shown on the home
screen, the stats screen and used by `tracking/HealthCalculator.kt` to weight modes).

## Ambient-mode battery claims (all models)
Sony publishes figures for NC on and NC off only. Sony's own support note for the WF-1000XM3 says Ambient Sound
Mode gives the same time as NC on (https://www.sony.com.au/electronics/support/articles/00229317), so
`HealthCalculator` weights Ambient like ANC. The Ambient comparison on screen still shows "no official figure".

## Other brands (`headphones/OtherBrandModels.kt`)
Researched 2026-12-24. Of 265 researched entries, 139 were found on their source page by an automated check; most of the rest
are on brand sites that block automated reading and were taken from search extracts.

- **Same Bluetooth name for every generation:** AirPods and AirPods Pro. The app can't tell them apart, so the user types the hours in.
- **Left out because sources conflict or versions share a name:** Jabra Elite 45h; boAt Airdopes 131; Noise Buds VS102; Mivi DuoPods A25, SuperPods Dueto / Concerto / Opera; pTron Bassbuds Duo / Zen; realme Buds T110 / T200 Lite / T200x; OPPO Enco Air3 Pro; Soundcore Life Q30.
- **Only a total with the case is published:** 15 models (null hours in the file). Needed: hours for the earbuds alone.
- **ANC-on hours missing:** models with ANC but `null` in the first column, e.g. realme Buds Air 8 Pro, Redmi Buds 8 / 8 Pro / 6 Pro / 5 Pro, Xiaomi Buds 5 Pro. realme Buds Air 6: ANC-off hours conflict (8 or 10 h).
- **Single figure, ANC state not stated:** stored as "ANC off" (e.g. Bose QC Ultra 1st gen, Sennheiser ACCENTUM Plus, boAt Nirvana Ion ANC), so health may look low if ANC is always on.
- **Bluetooth names:** most are assumed to be brand + model. If a listed model shows "We don't have the claimed battery life", add its real name.

## Partial claims
| Model | What is missing |
|---|---|
| WF-1000XM6, WF-1000XM5, WF-C710N, WF-C700N, WF-C510, LinkBuds Fit, LinkBuds Open | total hours with charging case (not on the spec page fetched) |
| WF-C510, LinkBuds Open | these have ambient sound but no NC; the "NC off" figure is stored as Normal |

## Not in the catalog at all (still work via automatic detection, no claims)
ULT WEAR 2, WH-CH520/CH510 variants, WH-XB900N, WF-XB700, WF-SP700N, WH-H910N (h.ear), WH-1000X (2017), MDR-1000X,
WI-1000XM2, WI-C600N, WF-1000X. Add an entry with claims when a user connects one.

## Bose
- **Charging flag:** Bose's battery reply (`[2.2]`) gives the level; newer models return 4 bytes (`50 ff ff 00` = 80%) whose extra bytes are undocumented. The app treats Bose as never charging, so samples are logged while on the charger until this is known (`bose/BoseLink.kt`, battery parsing).
- **Left / right / case battery for Bose earbuds:** not documented in BMAP; the app shows one level.
- **Claims not usable yet:** QC Earbuds (2020) and Ultra Open Earbuds (two versions may share a name); NC off figures for all Bose models except QC35 II.
- **Mode mapping unverified:** QC45 / NC 700 / QC Headphones may answer AudioModes [31.3] or only the CNC slider [1.5]; the first real Bose log will show which.

## realme / OPPO / OnePlus
- **Noise-mode codes:** the realme and simple tables in `opo/OpoModeCodes.kt` come from public projects and need a real device; Nord Buds 2r / 3r and Enco Buds3 Pro are assumed to have no noise control.
- **Protocol facts to confirm on a real device:** that the Air 3S advertises the 079a service (else channel 15), and the noise-control reply layout on models with adaptive ANC.

## Noise-control writes
- Only the XM5's reply layout (`0x17`) was seen live; the set payloads for the other Sony query types mirror their reply layouts from the protocol references and need a device to confirm.
- Query type `0x12` (NC dual/single/off + ambient on/off): write layout unknown, so the app shows no mode buttons for it (`sony/SonyLink.kt`, `setNoiseControl`).
- A Sony ANC *strength* (0–10) does not exist in the protocol for any current model; the app shows that instead of a slider.
