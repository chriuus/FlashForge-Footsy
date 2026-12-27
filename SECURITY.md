# Security and privacy

The development inspector requests no Android permissions. The system document picker grants access to the chosen item. Footsy reads its content stream, makes a bounded temporary copy in private cache for random ZIP access and attempts deletion in a finally block. An abrupt process kill can leave a cache file until Android clears it. Clear the app cache to remove it manually. The app does not save credentials, project history or model logs.

The archive cap is 128 MiB. The reader accepts up to 4,096 ZIP entries and checks the unique canonical Metadata/project_settings.config entry, capped at 2 MiB with a CRC check. It validates selected array dimensions, color values, component references, ratio totals and gradient ranges. No path from the archive is used for filesystem extraction. No scripts, plugins or G-code are executed.

Preview import streams selected XML entries in memory with size and CRC checks, a 192 MiB aggregate XML budget and limits on element depth, resources, instances, mesh size and component recursion. The reader rejects duplicate case-folded paths, parent traversal, external XML resolution, zero bytes and markup declarations (including DTDs and XML comments). Unsupported files may still open in the inspector. Native paint expansion checks indices, bitstream consumption, color IDs, recursion depth and output capacity. The five-million-triangle preview cap can still require 120 MB for vertices alone, plus GPU memory and input structures. Large files may exhaust resources on smaller devices. The worker runs inside the app process. This build is for trusted test projects.

Wall preview retains at most 32 MiB of additional indexed mesh data per project. When this budget is exhausted, the painted view remains available. Each mesh section is limited to 8,192 input segments and each frame to 131,072 output lines. Native offsetting runs inside the app and complex intersections can still consume significant CPU and memory.

Future slicing needs resource isolation, a separate sanitizer and approved local target profiles. Never pass source post-processing, custom G-code, connection fields or executable content into an active job. A successful preview is not a printability check.

The [opt-in ARM64 engine test](engine/README.md) accepts a generated cube and an optional developer-staged trusted settings fixture. It is unreachable from the document picker. It runs in a debug process, disables post-processing, and has no printer or Internet permission. A native crash can leave its cache directory behind. Remove the private test data after comparison. The source build separates network downloads from compilation. Dependency recipes and hashes have been reviewed, but no exhaustive audit of all third-party C++ code has been performed. Do not distribute this development APK or pass arbitrary archives to the test entry point.

Printer connections and remote access are future work. Require explicit pairing, encrypted secret storage and authenticated private connectivity. Keep cloud credentials and notification topics outside exported projects. Do not expose Moonraker directly to the Internet.

Report security concerns privately to the maintainer. Use synthetic files and remove all addresses, serial numbers, tokens and other identifying details.
