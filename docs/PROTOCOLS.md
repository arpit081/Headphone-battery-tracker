# Protocol notes: Sony, Bose, realme / OPPO / OnePlus

Status: **implemented (2026-10-31), tested only on the WH-1000XM5 so far.** Other models are expected to work from the
protocol references but need a real device to confirm.

## How it works now
1. **Sony detected by protocol, not name.** Any paired device that advertises Sony's control-channel service UUID
   (v1 `96CC203E-…` or v2 `956C7B26-…`) is treated as Sony, even if it isn't in the catalog
   (`HeadphoneMonitor`, `HeadphoneCatalog.unknownSony`).
2. **Handshake, then capabilities.** After init the link asks for the model name and firmware (`04 01`, `04 02`)
   and the support-function list (`06 00` → `07 00 count …`). The battery and noise-control queries are chosen from
   that list (`SonyCapabilities`), so no per-model protocol table is needed.
3. **v1 and v2.** Init reply length 4 = v1 (XM4 and older), 8 = v2. v1 uses battery commands `10/11/13` and
   noise-control query `66 02` with the v1 reply layout; v2 uses `22/23/25` and the query the capability list maps to.
4. **Fallback probing.** If the chosen noise-control query gets no reply in 5 s, the known queries are tried one by
   one (3 s apart). The first one answered is used from then on. If none answers, the model is marked "mode not
   readable" and the user sets the mode by hand.
5. **Earbuds.** Left, right and case batteries are read, shown on the home screen and stored per sample. Drain and
   health use the lower of left and right.
6. **One link per headphone.** `SonyManager` keeps a map of links by address; links to devices that disconnect are closed.
7. **Catalog** (`HeadphoneCatalog`): 26 Sony models with claimed hours and source URLs where found (see
   [`missingdata.md`](../missingdata.md) for gaps) and a support status (Tested / Expected to work / Untested) shown under the name.

## Protocol notes (for debugging with the Sony log in Diagnostics)
| | v2 | v1 |
|---|---|---|
| Init | `00 00` → `01 00 …` (8 bytes) | `00 00` → `01 …` (4 bytes) |
| Device info | `04 01` model, `04 02` firmware → `05 <type> <len> <text>` | same |
| Support functions | `06 00` → `07 00 <count> (function, priority)×count` | `06 00` → `07 00 <count> function×count` |
| Battery | `22 <type>` → `23/25 <type> …` | `10 <type>` → `11/13 <type> …` |
| Battery types | `00` single, `01` L/R, `02` case (`08/09/0A` = same with threshold) | `00`, `01`, `02` |
| Battery reply | single/case `[level, charging]`; L/R `[L, Lchg, R, Rchg]`; charging 1 or 3 = on charger | same |
| Noise control | `66 <q>` → `67/69 <q> <change> <total on/off> …`; q from function code (`SonyCapabilities`) | `66 02` → `67 02 <effect> <nc type> <nc value> <asm type> <asm id> <asm level>` |

## Still to verify on real devices
- Any v1 model (XM4 and older).
- Any earbuds (L/R/case parsing, "bud not present" = level 0).
- WH-1000XM6 (query `0x19` with noise-adaptive bytes).
- Models with no noise control (LinkBuds, WF-C500): should show "No noise control on this model".

## Before publishing
- Replace the Sony product photo with artwork you have the rights to.
- Use a real release signing key.

## Bose (added 2026-11-01)
`bose/BoseLink.kt` speaks Bose's BMAP protocol (reference: bosectl, MIT). Packets `[block, function, operator, length, payload…]`,
operator GET = 1, replies STATUS = 3 (also pushed unsolicited), ERROR = 4. Init `00 01 01 00` (needed by the QC35), then
`00 05` firmware, `01 02` name, `02 02` battery, and the mode queries `1f 03` (AudioModes), `01 06` (ANR), `01 05` (CNC).
Detected by the BMAP service UUID `00000000-deca-fade-deca-deafdecacaff`. Verified by the reference on QC35/35 II and
QC Ultra 2 only; everything else is expected to work and needs a real device.

## realme / OPPO / OnePlus (added 2026-11-01)
`opo/OpoLink.kt`. Frame `AA <LEB128 length> 00 00 <cmd LE16> <seq> <payload len LE16> <payload>`, replies = cmd | 0x8000,
pushes = 0x0204 with a type byte (1 battery, 3 noise control). Start: subscribe `0205 [09 01 02 03 05 06]`, firmware `0105`,
battery `0106`, noise control `010C [01 01]`. Battery payload `[status, count, (slot, level|charging<<7)…]` (1 L, 2 R, 3 case).
Noise-control value depends on the model (`opo/OpoModeCodes.kt`):
- realme: 0x01 off, 0x02 transparency, 0x04/0x08/0x10/0x20 = ANC mild/deep/moderate/adaptive.
- Most OnePlus / OPPO: 0x01 off, 0x02 ANC at the last strength (write only), 0x04 transparency, 0x10/0x20/0x40/0x80 = ANC deep/moderate/mild/adaptive. Confirmed on a Nord Buds 3 Pro, except the feel of each strength.
- Simple models (Nord Buds 2 / 3, Enco Free2 …): 0x01 ANC, 0x02 off, 0x04 transparency.

A set with no bud worn is refused (status 0x0E) or accepted without effect.
The realme Buds Air 3S is the first test device for this protocol.
