# Typing Bongo Cat: security vetting

Vetted 2026-12-24. Static reading only, nothing was built or run.

## Verdict

**It is safe.** The plugin is handed each typed character and passes it straight to the IDE's own handler. It never reads, stores, logs or sends it. It has no network, process, clipboard or reflection code. The installed 1.1.6 binary matches the public source.

**The art's licence is the weak point.** timan1802 didn't draw the cat. The three hand frames are byte-identical to files in an older plugin, and the character belongs to the artist StrayRogue. The MIT label can't be relied on for the images. Use them privately, and don't publish Toolbelt with them until that is resolved.

**Write our own code.** The original is about 520 lines of Java, and its keyboard hook is the part we least want to copy.

## What was compared

- Source: <https://github.com/timan1802/typing-bongo-cat> at `4bcb81b1769ddd03159615b37da16ad00571c009` (2026-11-13). No tags or releases.
- Binary: `typing-bongo-cat-1.1.6.jar`, SHA-256 `50e26888aca3eb3656c56b180b49367fadbc443ae67c2242fbe132a46f85c412`.
- Marketplace 27913, latest version 1.1.6. The vendor is not verified.

File references below are to `src/main/java/com/github/timan1802/typingbongocat/` at that commit.

## Input it receives

| Hook | Sees | Keeps |
|---|---|---|
| Raw typed handler, `TypingBongoCat.java:39`, `:71-78` | Editor, typed character, data context | Nothing. Only the editor goes to the cat (`:73`). The character goes only to the original handler (`:76`). |
| `EditorFactoryListener`, `BongoCatController.java:25`, `:36` | Editors being closed | Nothing. Removes that editor's cat. |
| `ComponentListener` on the editor, `BongoCatAnimator.java:76`, `:304-313` | Resize and move events | Nothing. Repositions the overlay. |
| `AppLifecycleListener`, `TypingBongoCatStartup.java:14` | IDE command-line arguments | Nothing. Ignores them and installs the typed handler. |

There are no `IdeEventQueue` dispatchers, AWT key or mouse listeners, document listeners or action listeners on IDE actions. The only `ActionListener`s are its three Swing timers.

It doesn't see every keystroke. In Android Studio 2026.2.3, `EditorImpl` drops control characters and Cmd or Ctrl combinations before typed handlers run. Enter, Backspace, arrows and shortcuts therefore never reach it. It does see typing in any IDE editor component, which can include consoles and commit messages.

Per editor, in memory only, it keeps the last key time, a count of consecutive keys, which hand was last, and the caret's pixel position (`BongoCatAnimator.java:53-68`).

## What leaves the process or persists

- **Network, processes, clipboard, notifications, browser, reflection, custom class loading:** none in the source or the binary's constant pools.
- **Files:** it reads four images from its own jar (`BongoCatAnimator.java:120-131`) and writes none directly.
- **Persistent state:** it declares `typing-bongo-cat.xml` (`TypingBongoCat.java:16-19`), but the class has no serialisable property, so there is nothing to save. No such file exists in this Mac's Google or JetBrains settings folders.
- **Logging:** two messages, for a missing or unreadable image. They contain only the image path (`BongoCatAnimator.java:123`, `:128`).

## Binary against source

- The jar holds the five expected classes and no others. It has no nested jars or native code.
- Every method and field reference checked in the bytecode appears at its recorded source line. The only two exceptions are compiler-generated bridge methods. All timing constants and image paths match.
- The four PNGs are byte-identical. `pluginIcon.svg` differs only in line endings.
- `plugin.xml` has the same ID, dependency and listener. The version, `since-build="242"` and change notes come from `build.gradle.kts:9`, `:34`, `:39-47`.
- The searchable options jar contains only a manifest.

Nothing in the binary is missing from the source. This is a close structural match, not a reproducible-build proof.

## Behaviour to rebuild

- **Placement:** one overlay per editor, created on the first typed character. The cat is centred horizontally on the primary caret and kept inside the visible area. Its bottom edge is 10 px above the caret's line, or its top edge is 10 px below the line if there is no room above (`BongoCatAnimator.java:217-230`).
- **Size:** 100 x 63 px, drawn unscaled except during BAM.
- **Typing:** the first key shows the right-hand frame. Each key less than 500 ms after the last swaps hands. A longer gap restarts at right with a count of 1 (`:155-167`).
- **Stopping:** 500 ms after the last key it shows the middle frame. At 1000 ms it disappears, with no fade (`:78-96`).
- **BAM:** if the run reached 20 or more keys, the 500 ms pause shows the BAM frame instead (`:80-81`). It shakes by up to 5 px each way for 300 ms, then grows from 1x to 2x about its centre while fading to nothing over 1200 ms. Total 1500 ms, with a tick every 25 ms (`:99-116`, `:280-292`).
- **Typing during BAM:** the cat stays put. Only the latest caret position is kept, and it starts a new run with a count of 1 when BAM ends (`:138-141`, `:200-208`).
- **Settings and sounds:** none. There is no off switch, and the plugin declares that it needs a restart.

## Art

| Files | Size | Notes |
|---|---|---|
| `src/main/resources/img/cat/100/bongo_{left,middle,right,bam}.png` | 100 x 63, 21,309 bytes in all | Shipped frames |
| `src/main/resources/img/cat/457/`, same four names, at `4b61a57` | 457 x 289, 166,312 bytes in all | Larger versions, deleted in `05827dc` |
| `src/main/resources/META-INF/pluginIcon.svg` | 25,834 bytes | Four paths. No scripts, links or embedded data. |
| `images/demo.gif` | 918 x 276, 9.8 MB | README only |

The PNGs have a transparent background and an opaque white body, so they work on dark themes, though the black outline will fade into a dark background. There are no dark variants. The hand frames carry Photoshop metadata from June 2021 with no author or copyright field.

**Where it came from**

- The repo has no licence file and no art credit. The MIT claim is only a link on the Marketplace page. The README (`README.md:17-20`) says the plugin was "inspired by" Marketplace plugins 22672 and 8251.
- Plugin 22672 is [Hajiie/BongoCat](https://github.com/Hajiie/BongoCat). Its three hand frames have the same Git blob hashes as the 457 px frames here. Its image folder has commits from September 2023, before this repo's first commit in July 2025. It also has no licence file, claims MIT on Marketplace, and its README credits no artist.
- StrayRogue posted the original cat animation on 7 May 2018, and DitzyFlama added the bongos ([Wikipedia](https://www.wikipedia.org/wiki/Bongo_Cat)). I found no general licence from StrayRogue.
- The BAM frame first appears in this repo, in `81d921a`. It is the same cat with added text.

## Problems not to copy

1. **Handler chain.** It replaces the global raw typed handler and puts the old one back on unload (`TypingBongoCat.java:39`, `:49`). If another plugin wrapped the handler later, that wrapper is lost.
2. **Cat runs before the edit.** `BongoCatController.update()` is called ahead of the original handler with no error handling (`TypingBongoCat.java:73-76`). An exception there would swallow the typed character.
3. **Work on each key.** Every character queues an EDT task, restarts two timers and repaints up to two image areas. That is cheap, but there's no merging of queued updates (`BongoCatController.java:44`).
4. **Scrolling while visible.** Each scroll moves a transparent overlay the size of the viewport, which repaints the whole editor (`BongoCatAnimator.java:309-317`). Use a component only as big as the cat.
5. **Overlay stays attached.** After hiding, the empty component stays in the editor until it closes. No leak found: timers and listeners are removed on editor release.
6. **Blurry on Retina.** A 100 px bitmap is stretched to 200 physical pixels.
7. **Wall clock.** `System.currentTimeMillis()` drives the animation, so a clock change can distort it. Use `System.nanoTime()`.

## What we'll reuse

- **Art:** the four 457 px frames from `4b61a57`, scaled to 100 x 63 at 1x and 200 x 126 at 2x. Skip the icon, the GIF and `bongo_combined.png`.
- **Code:** none. Write our own from the behaviour above.
- **Hook:** subscribe to `AnActionListener.TOPIC` and use `afterEditorTyping`. It exists in Android Studio 2026.2.3, runs after the edit, and doesn't replace any handler. It still receives the character, so ignore that parameter and add a test that nothing stores it. Tie the subscription to the feature's toggle.
- **`NOTICE.md`:** credit StrayRogue for the character, DitzyFlama for the bongos, Hajiie/BongoCat for the hand frames and timan1802 for the BAM frame. State that the art's licence is unconfirmed.
- **Before publishing:** get StrayRogue's permission or draw a different cat.

## Not determined

- Who made the 2021 Photoshop files, and whether anyone had permission to redistribute them.
- Behaviour at runtime, including input methods such as Japanese or Korean, since nothing was run.
