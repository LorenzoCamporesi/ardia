# Volta previews for Linux and Windows

The separate Volta desktop preview workflow builds the native Rust/GPUI app on standard x64 Linux and Windows runners and packages it with a matching, hash-pinned Chromium engine from Ardia. It doesn't rebuild Chromium or publish releases.

- Linux x64: extract `Volta-linux-x64.tar.xz` and start `Volta/Volta` from the extracted directory. The launcher uses a separate directory under `$XDG_DATA_HOME/Orlo` (default: `~/.local/share/Orlo`). On Linux distributions that restrict unprivileged user namespaces, the Chromium sandbox may require an administrator-approved AppArmor profile for the executable. Do not disable the sandbox.
- Windows x64: extract `Volta-windows-x64.zip` and start `Volta/Volta.exe`, not the upstream engine executable in the runtime subdirectory. Volta uses `%LOCALAPPDATA%\Orlo`. The portable app is unsigned.

Neither preview adds an installer or automatic updates. Keep the unpacked runtime with the launcher. Some names or icons inside the pinned Chromium engine may still be upstream's.
