# Security and privacy

The development inspector requests no Android permissions. The system document picker grants access to the chosen item. Footsy reads its content stream, makes a bounded temporary copy in private cache for random ZIP access and attempts deletion in a finally block. An abrupt process kill can leave a cache file until Android clears it. Clear the app cache to remove it manually. The app does not save credentials, project history or model logs.

The archive cap is 128 MiB. The reader accepts up to 4,096 ZIP entries and reads only the unique canonical Metadata/project_settings.config entry, capped at 2 MiB with a CRC check. It validates selected array dimensions, color values, component references, ratio totals and gradient ranges. No path from the archive is used for filesystem extraction. No scripts, model XML or G-code are executed. Curves are retained as source strings for presence reporting. This inspector does not certify a project as safe or printable.

Before geometry import, add aggregate decompression, object and triangle budgets, path normalization, duplicate and link rejection, hardened XML parsing and a resource-limited worker. Never pass source post-processing, custom G-code, connection fields or executable content into an active job. Use trusted target profiles only.

Printer connections and remote access are future work. Require explicit pairing, encrypted secret storage and authenticated private connectivity. Keep cloud credentials and notification topics outside exported projects. Do not expose Moonraker directly to the Internet.

Report security concerns privately to the maintainer. Use synthetic files and remove all addresses, serial numbers, tokens and other identifying details.
