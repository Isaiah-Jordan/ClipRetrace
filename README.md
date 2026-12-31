# ClipRetrace

**Version:** v0.1.0-beta

ClipRetrace is a local clipboard history app for macOS. Copy text, pictures, or screenshots, press **Control + Command + V**, and choose a previous item to copy again. ClipRetrace runs in the menu bar and sends no telemetry.

## Install from source

Use a Mac with a full **JDK 22 or newer** that includes `jpackage` (JDK 25 recommended) and the **Xcode Command Line Tools**. The first build downloads FlatLaf and SQLite JDBC from Maven Central and checks their SHA-256 hashes.

From the repository root, quit any running copy of ClipRetrace and run

```sh
./build.sh install
```

Open **ClipRetrace** in Applications. If the system Applications folder isn't writable, the installer uses `~/Applications`. The locally signed app includes a Java runtime. To start it automatically, open **Settings → General → Launch at login** in the installed app and approve the login item if macOS asks.

To build without installing, run `./build.sh package`. The app will be in `dist/ClipRetrace.app`.

## Choose how to keep your history

On first launch, select a storage mode and click **Continue**. This choice also appears once when upgrading from a version without the welcome window.

- **Encrypted History (Recommended)** keeps entries between launches. Only after confirmation does ClipRetrace request access to its own encryption keys in macOS Keychain. It doesn't read your other passwords or credentials.
- **Session-Only History (No Keychain Required)** keeps new entries in memory until you quit. Choosing this during setup leaves any older database on disk unopened.

If Keychain access or encryption fails, ClipRetrace switches to session-only history. You can retry or change modes under **Settings → Privacy & Security**. Turning encrypted storage off there asks for confirmation before deleting saved history.

## Use your history

1. Copy text or use **Copy Image** in another app. For a screenshot, press **⌃⇧⌘4** and drag over an area.
2. Press **⌃⌘V** while ClipRetrace is running. You can also open it from the menu bar or Dock.
3. Press **⌘F** to search. Type `image` to find pictures. Select an entry to preview it.
4. Double-click the entry or press **⌘C**. Switch back to your destination and paste with **⌘V**.

| Action | Shortcut |
| --- | --- |
| Open Settings | ⌘, |
| Show the Quick Guide | ⌘? |
| Lock history when opening requires authentication | ⌘L |
| Close the window and keep monitoring | ⌘W |
| Quit ClipRetrace | ⌘Q |

Use **Pause** to stop collecting new items. Closing or locking the window keeps monitoring active after the first unlock.

## Privacy and storage

Open **Settings → Privacy & Security** to choose what gets collected and who can see it.

- **Sensitive content.** ClipRetrace skips likely secrets and confidential clipboard items by default. Use **Mark as Sensitive** to hide an entry. Hidden entries have a fixed placeholder and stay out of search. Saving sensitive entries requires both encrypted history and the separate sensitive-saving option. Otherwise, a manually marked item stays encrypted for the current session only.
- **Authentication.** Opening, revealing, and copying have independent controls, all off by default. macOS handles Touch ID or your device password. With Reveal authentication enabled, one successful Reveal covers other reveals for **60 seconds**. Further reveals don't extend that minute. Turn off **Remember Reveal authentication for 1 minute** to prompt each time. Locking, hiding or minimizing the app, sleeping, opening Settings, and quitting end the approval early. The preview hides separately after 15 seconds by default.
- **Exclusions and images.** With exclusions enabled, ClipRetrace skips ambiguous copies and copies during app switches. Attribution is still best-effort. Optional screenshot checks use Apple Vision on copied images only. Reading individual image files requires opting in and keeping Finder in front. macOS may ask for folder access.
- **Retention.** The default limit is 100 entries. New text copies are limited to 1 MiB each with a 16 MiB history budget. Images share a 128 MiB budget. Set an expiration period in days or leave it at zero to use only the size and count limits.

**Encrypted History** stores AES-256-GCM encrypted records in `~/Library/Application Support/ClipRetrace/history.sqlite`. On upgrade, ClipRetrace verifies an encrypted replacement before switching from legacy storage. If migration fails, the original file may still contain plaintext. Avoid **Clear All** if you need to recover it.

**Keychain prompts.** macOS may ask for Keychain access when encrypted history opens. Older protected entries may also prompt once each on first Reveal or Copy. ClipRetrace then upgrades that entry’s encrypted key so future reveals use the open session. The one-minute Reveal setting covers ClipRetrace authentication. Keychain permissions and Copy authentication are separate. Earlier builds cannot read upgraded entries.

Detection and image recognition can miss secrets. Pause monitoring before copying confidential data. A protected copy stays on the current Mac, where other apps can read the clipboard. Hiding an entry or clearing history leaves the system clipboard unchanged.

See [CONTRIBUTING.md](CONTRIBUTING.md) for development setup and privacy guidelines.

## Troubleshooting

### Repeated macOS Keychain prompts

When using Encrypted History, macOS may ask for your Keychain password to allow ClipRetrace to access its encryption keys.

If the prompt repeatedly appears:

1. Verify that the request is from ClipRetrace and refers to its own encryption key.
2. Enter your Keychain password (usually your macOS login password).
3. Click **Always Allow** to authorize future access without repeated prompts.

Selecting **Allow** grants temporary access and may cause additional prompts. Selecting **Deny** may cause ClipRetrace to switch to session-only history.

Only select **Always Allow** if you trust the installed version of ClipRetrace. Application updates, rebuilding, or changes to code signing may cause macOS to request authorization again.

Keychain authorization is separate from ClipRetrace's optional Touch ID and password authentication settings.

## Copyright and license

Copyright © 2026 Isaiah Jordan (@Isaiah-Jordan)

Original author: Isaiah Jordan

GitHub: [https://github.com/Isaiah-Jordan](https://github.com/Isaiah-Jordan)

Licensed under the [Apache License, Version 2.0](LICENSE).