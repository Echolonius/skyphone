# Contributing to skyphone

Thanks for helping make `skyphone` better! Contributions of all sizes are welcome — bug fixes, docs, tests, MCP/agent tooling, and desktop app improvements.

**Phone compatibility feedback and adaptation PRs are especially welcome.** Real-device behavior varies widely across brands and ROMs (Xiaomi / Redmi / POCO HyperOS & MIUI, OPPO / OnePlus / realme ColorOS, vivo / iQOO OriginOS, Samsung One UI, Pixel, foldables, Android emulators, and iOS Simulator / physical iPhone). If a screen fails to stream, taps do nothing, gestures misalign, or rotation/foldable displays behave oddly:

- Open a compatibility or bug report with the [Issue templates](https://github.com/qybaihe/skyphone/issues/new/choose) — include your phone brand & model, OS/ROM version, and connection type.
- Read the guides and FAQ on [skyphone.dev](https://skyphone.dev), or chat and share test results on [GitHub Discussions](https://github.com/qybaihe/skyphone/discussions) or the [LINUX DO community](https://linux.do).
- Send a focused adaptation PR (OEM permission hints, `adb` / `scrcpy` flags, geometry mapping, emulator presets, or WDA handling) with before/after notes from your device.

## Building from source

### Prerequisites

- Rust **1.85+** (`rustup`)
- `adb` ([Android Platform Tools](https://developer.android.com/tools/releases/platform-tools))
- `libopus` and `pkg-config` (plus ALSA / udev headers on Linux)

```bash
# macOS
brew install opus pkg-config android-platform-tools
export SDKROOT="$(xcrun --sdk macosx --show-sdk-path)"

# Ubuntu / Debian
sudo apt-get install pkg-config libopus-dev libasound2-dev libudev-dev adb
```

> **macOS + `--features ios`:** Always set `export SDKROOT="$(xcrun --sdk macosx --show-sdk-path)"` so OpenH264's C++ build finds the macOS SDK headers.
>
> **macOS troubleshooting (`fatal error: 'TargetConditionals.h' file not found`):** If `ring` or another C dependency fails with this error, check `which cc`. If it resolves to an incomplete toolchain such as `~/Library/Developer/CommandLineTools/usr/bin/cc` instead of `/usr/bin/cc`, build with `CC=/usr/bin/cc CXX=/usr/bin/c++ SDKROOT="$(xcrun --show-sdk-path)"` (for example `CC=/usr/bin/cc CXX=/usr/bin/c++ SDKROOT="$(xcrun --show-sdk-path)" cargo build --all-features`).

### CLI (`skyphone`)

```bash
git clone https://github.com/qybaihe/skyphone.git
cd skyphone

# Android & emulator support
cargo build --release

# Add iOS Simulator / WebDriverAgent support
export SDKROOT="$(xcrun --sdk macosx --show-sdk-path)" # macOS
cargo build --release --features ios

# Quick local smoke checks (no sign-in needed)
./target/release/skyphone doctor --json
./target/release/skyphone run --dry-run
```

### Desktop App (`app/`)

The desktop app is a [Tauri v2](https://v2.tauri.app/) shell around the Rust core (`app/ui` + `app/src-tauri`). The UI uses **Vite + React + TypeScript + Tailwind CSS + shadcn/ui**-style components, while session state, preferences, localization catalogs (`src/i18n/`), and view-state derivation live in Rust. Node.js **22+** is required to build the UI.

```bash
export SDKROOT="$(xcrun --sdk macosx --show-sdk-path)" # macOS
cd app
npm ci
npm run build       # type-check + bundle static UI into app/ui/dist
npm run dev         # live Tauri + Vite development build
npm run build:app   # production desktop bundle (.app/.dmg on macOS, .msi/.exe on Windows)
```

- `tauri dev` / `tauri build` automatically run `npm run dev:ui` / `npm run build` via `tauri.conf.json`.
- The single-file CLI at the repository root (`cargo build` / `cargo test`) has **no Node.js dependency**.
- Debug `cargo test` / `cargo clippy` inside `app/src-tauri` work without Node by writing a placeholder `app/ui/dist/index.html` when missing; release builds (or `SKYPHONE_REQUIRE_UI_BUILD=1`) fail fast until `npm run build` has produced `app/ui/dist`.
- When adding or changing UI copy, update all 8 embedded catalogs in `src/i18n/locales/*.json` (key parity is enforced by `cargo test`). Regenerate the browser preview fixture with `SKYPHONE_WRITE_UI_FIXTURE=1 cargo test --lib write_ui_preview` inside `app/src-tauri`.

If you touch the Tauri backend, also run checks inside `app/src-tauri`:

```bash
cd app/src-tauri
cargo clippy --all-targets -- -D warnings
cargo test
```

## Before opening a pull request

Run the same checks as CI (plus `--all-features` to cover the iOS adapter):

```bash
export SDKROOT="$(xcrun --sdk macosx --show-sdk-path)" # macOS
cargo fmt --all -- --check
cargo clippy --all-targets --all-features -- -D warnings
cargo test --all-features -- --test-threads=8
```

- Format code with `cargo fmt --all` before committing.
- Add or update unit/integration tests for behavior changes (`src/` unit tests, `tests/` integration tests, mock Skydive/WDA servers — no real account tokens in tests).
- Keep user-facing docs in sync: update `README.md` and, when commands, flags, or compatibility notes change, the localized pages under `docs/readme/README_*.md` and `website/` as appropriate.
- Never commit credentials, tokens, `auth.json`, or unredacted personal data.

## Branch & commit style

- **Branches:** Create a short-lived topic branch from `main`, e.g. `feat/<topic>`, `fix/<topic>`, `docs/<topic>`, or `<username>/<topic>`.
- **Commits:** Use [Conventional Commits](https://www.conventionalcommits.org/) with a clear scope:
  - `feat(adb): detect OriginOS USB simulated click restriction`
  - `fix(geometry): remap taps after foldable display switch`
  - `docs(readme): clarify wireless pairing on Android 15`
  - Common types: `feat`, `fix`, `docs`, `test`, `refactor`, `perf`, `ci`, `chore`.
- **Pull requests:** Keep each PR focused on one logical change. Fill out the PR checklist, link related issues, and list the exact devices, OS/ROM versions, and connection modes you tested.

## License

By contributing, you agree that your contributions are licensed under both the [MIT License](LICENSE) and the [Apache License, Version 2.0](LICENSE).
