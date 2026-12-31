# Contributing to ClipRetrace

Keep changes focused and describe the user-visible behavior they affect. For a change to capture, storage, or authentication, explain which information the app can access and when it discards it.

## Build on macOS

Install the Xcode Command Line Tools and a full JDK 22 or later with `jpackage`. Set `JAVA_HOME` if you have multiple JDKs installed. Run commands from the repository root.

| Command | Result |
| --- | --- |
| `./build.sh build` | Compiles Java and the Objective-C bridge without launching the app. |
| `./build.sh run` | Builds and launches the development JAR. |
| `./build.sh package` | Creates and verifies a locally signed app in `dist/`. |
| `./build.sh install` | Installs the app in Applications. Quit the existing copy first. |

The development JAR and installed app share the same history, preferences, and Keychain items for a macOS user. Use a separate macOS test account with synthetic clipboard data, especially for migration and deletion checks.

## Where to make changes

- `src/service/` handles clipboard polling, history updates, and expiration.
- `src/security/` and `src/database/` handle capture policy, sensitive detection, encryption, and SQLite storage.
- `src/ui/`, `src/config/`, and `src/model/` contain the Swing interface, preferences, and data types.
- `native/ClipPrivacy.m` implements the JNI methods in `src/security/NativePrivacy.java`. Keep both signatures in sync. Other macOS integrations live in `src/util/`.

Keep blocking work off the Swing event thread. Check exclusions before reading clipboard data. Keep clipboard content, keys, and recognized text out of logs, preferences, and temporary files. If a privacy check fails, skip the capture. If encryption fails, stop persistent writes.

## Before submitting

1. Run `./build.sh build`. For native or packaging changes, also run `./build.sh package`.
2. Describe what you checked, your macOS and JDK versions, and any unverified behavior. For Reveal changes, check cancellation, the fixed one-minute limit, lock and sleep, and independent Copy prompts.
3. Review `git status --short --untracked-files=all` and `git diff --cached` before committing. Keep personal paths, clipboard exports, signing files, and credentials out of changes. Ignore rules cannot protect files already tracked by Git.
4. Explain any new dependency or permission. Pin downloaded dependency versions and SHA-256 hashes in `build.sh`.

## Reporting security concerns

Use a private report to the maintainer for sensitive findings. Include the affected version, impact, and a minimal example using invented data. Leave real clipboard content, database files, Keychain exports, and personal screenshots out of reports and pull requests.
