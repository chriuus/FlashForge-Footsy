# Credits

Footsy exists because of the work of these projects. They have not reviewed or endorsed it.

## Code in this repository

| Project | License | Used for |
| --- | --- | --- |
| [OrcaSlicer](https://github.com/OrcaSlicer/OrcaSlicer) | AGPL-3.0 | The [section view](app/src/main/cpp/orca_facet.inc) contains a modified routine from OrcaSlicer 2.5.4. |
| [FF-3MF-Converter](https://github.com/GhsVilela/FF-3MF-Converter) by GhsVilela | AGPL-3.0 | The conversion from Bambu projects to the Creator 5 is adapted from its approach. |
| [FilamentMixer](https://github.com/justinh-rahb/filament-mixer) by Justin Hayes | MIT | The [color mixing model](app/src/main/resources/org/footsy/app/mixer.txt), taken from OrcaSlicer. |
| [Clipper2](https://github.com/AngusJohnson/Clipper2) by Angus Johnson | [BSL-1.0](app/src/main/cpp/clipper2/LICENSE_1_0.txt) | Outlines and wall preview. |
| [OrcaSlicer](https://github.com/OrcaSlicer/OrcaSlicer) printer profiles | AGPL-3.0 | The [printer profile](docs/dev/PROFILE.md) is generated from them. It follows the [slicer settings](https://opencreatorcfw.github.io/getting-started/slicer-config/) of the OpenCreator team. |
| [Gradle wrapper](https://gradle.org) | Apache-2.0 | Building the app. |

## Added when the app is built

| Project | License | Used for |
| --- | --- | --- |
| [OrcaSlicer](https://github.com/OrcaSlicer/OrcaSlicer) | AGPL-3.0 | The slicer. It descends from [Bambu Studio](https://github.com/bambulab/BambuStudio), [PrusaSlicer](https://github.com/prusa3d/PrusaSlicer) and [Slic3r](https://github.com/slic3r/Slic3r). |
| [OrcaStudio Android](https://github.com/BaIanced/OrcaStudio-Android) by BaIanced | AGPL-3.0 | Build setup and approach for running Orca on Android. |
| [Gson](https://github.com/google/gson) | Apache-2.0 | Reading JSON. |
| [Kotlin](https://github.com/JetBrains/kotlin) | Apache-2.0 | Programming language and its library. |

The exact source versions of the slicer and its libraries are in [sources.lock](engine/sources.lock). Each library keeps its own license. All license texts are in the app under **About Footsy**, and in [licenses.json](app/src/main/assets/licenses.json).

## Works with, but not included

- [OpenCreator](https://github.com/FlashForge-C5-Modding-Group/OpenCreator), the firmware for the Creator 5, and HappyScreen, its touchscreen. Footsy uses the same printer commands as HappyScreen for speed, flow, heat, fan and light. No HappyScreen code is included.
- [Klipper](https://www.klipper3d.org) and [Moonraker](https://github.com/Arksine/moonraker), which run the printer.
- [Creator 5 AI](https://github.com/FlashForge-C5-Modding-Group/c5-ai) by Cartrigger. It has its own license. Footsy only reads its status.
- [MakerWorld](https://makerworld.com), shown as its own website. Models belong to their authors and keep their own licenses.

## The Footsy name and icon

The license covers the code. It does not give anyone rights to the Footsy name and icon as marks of this project. If you publish a changed version, please give it another name, icon and app ID, and don't present it as the original or as endorsed by this project. You may say that it is based on Footsy.

Flashforge, Creator 5, Bambu Lab, MakerWorld and other names belong to their owners.

If a credit is missing or wrong, please open an issue.
