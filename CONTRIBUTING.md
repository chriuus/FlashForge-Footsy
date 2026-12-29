# Contributing

Start with the [developer guide](docs/dev/README.md) and the [safety notes](docs/dev/SAFETY.md). Keep changes scoped, include regression tests and record decisions, limitations and evidence. Distinguish source review, JVM results, emulator runs, phone measurements and hardware tests. Do not present an untested printer as supported.

Use synthetic fixtures with clear redistribution rights. Never commit private MakerWorld projects, G-code, local printer profiles, login cookies, printer addresses, signing keys or logs containing personal data. Routine tests must never upload, move, heat or start a printer.

Before incorporating upstream code, record the source revision and applicable license, preserve notices and review its build steps. Keep build and runtime dependencies explicit. Follow the project license when contributing.

## Before opening a pull request

Run the build and tests in the [developer guide](docs/dev/README.md). Add new third-party code to the [credits](CREDITS.md). Review `git diff --cached` and your Git author settings. Keep private test data outside the checkout or in the ignored `private/` directory. Ignore rules do not protect files already committed. Check screenshots, logs and issue descriptions for identifying details before sharing them.
