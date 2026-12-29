# shader-background for Android

Draws a theme's `@shader` background behind Discord on Android, for [Sunbird](https://github.com/sunbird-tools/sunbird). **Early test version**: it may not work on your phone yet. Not made by Sunbird or Discord.

## Install

Needs a 64-bit Android phone (Android 9 or later) with Sunbird.

1. Download `shader-background-phone.js` from [Releases](../../releases/latest).
2. In Sunbird's settings, install it from the file, turn it on and tap **Allow Native Code**. Native code can do anything Discord can, so only accept it if you trust this repository.
3. In Themes, pick the copy of your theme marked **(phone)**. The plugin makes one for each theme with a shader and leaves the originals alone.

About 10 seconds later it says on screen whether it is drawing, or what went wrong. Switch to a normal theme before you turn the plugin off: without it, a (phone) theme leaves smears on screen.

## What is here

- `native/`: the library. Theme, picture and shader reading come from [shader-background](https://github.com/sunbird-tools/plugins/tree/main/shader-background) by acasamit and mantikafasi, changed in December 2026 to run on Android. `native/src/symbols.rs` comes from Sunbird. New here: OpenGL ES output (`native/src/shader/glsl.rs`), the Java part that puts the picture behind Discord (`native/java`), and the "(phone)" theme copies (`native/src/phone.rs`).
- `shader-background-phone.template.js`: the plugin. `make-plugin.sh <link>` fills in the library's link and hash, and `check-plugin.mjs` checks the result.
- `dist/`: the built library and plugin.

Build: `bash native/java/build.sh`, then `cargo build --release --target aarch64-linux-android` in `native/` with the Android NDK's clang as the linker.

The shader is a layer of its own under Discord's window, drawn small and stretched, and held to about a fifth of the graphics chip's time. Heavy themes get blurrier first, then show fewer frames. If Discord dies while the shader is on screen, it stays off the next time.

No sound data yet (`sunbird.audio` stays 0). `sunbird.mouse` is the last touch.

## License

EUPL-1.2, like the original. See `LICENSE`.
