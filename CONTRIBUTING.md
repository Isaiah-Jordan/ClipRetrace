# Contributing to ClipRetrace

Contributions are welcome from developers of all experience levels. Bug fixes, security improvements, accessibility enhancements, documentation, and feature suggestions are appreciated.

Keep changes focused and describe the user-visible behavior they affect. For a change to capture, storage, or authentication, explain which information the app can access and when it discards it.

## How to contribute

Minor improvements do not require an existing issue. For major features, architectural changes, new permissions, or changes affecting privacy and security, open an issue for discussion first.

1.  Fork the repository and clone your fork.
2.  Create a branch for your change.
3.  Make focused changes following the guidelines below.
4.  Build and manually verify your changes.
5.  Submit a pull request describing the changes, motivation, verification, and known limitations.

All contributions are subject to maintainer review before merging.

## Build on macOS

Install the Xcode Command Line Tools and a full JDK 22 or later with `jpackage`. Set `JAVA_HOME` if you have multiple JDKs installed. Run commands from the repository root.

| Command              | Result                                                              |
|----------------------|---------------------------------------------------------------------|
| `./build.sh build`   | Compiles Java and the Objective-C bridge without launching the app. |
| `./build.sh run`     | Builds and launches the development JAR.                            |
| `./build.sh package` | Creates and verifies a locally signed app in `dist/`.               |
| `./build.sh install` | Installs the app in Applications. Quit the existing copy first.     |

The development JAR and installed app share the same history, preferences, and Keychain items for a macOS user. Use a separate macOS test account with synthetic clipboard data, especially for migration and deletion checks.

## Where to make changes

- `src/service/` handles clipboard polling, history updates, and expiration.
- `src/security/` and `src/database/` handle capture policy, sensitive detection, encryption, and SQLite storage.
- `src/ui/`, `src/config/`, and `src/model/` contain the Swing interface, preferences, and data types.
- `native/ClipPrivacy.m` implements the JNI methods in `src/security/NativePrivacy.java`. Keep both signatures in sync. Other macOS integrations live in `src/util/`.

Keep blocking work off the Swing event thread. Check exclusions before reading clipboard data. Keep clipboard content, keys, and recognized text out of logs, preferences, and temporary files. If a privacy check fails, skip the capture. If encryption fails, stop persistent writes.

## Before submitting

1.  Run `./build.sh build`. For native or packaging changes, also run `./build.sh package`.
2.  Describe what you checked, your macOS and JDK versions, and any unverified behavior. For Reveal changes, check cancellation, the fixed one-minute limit, lock and sleep, and independent Copy prompts.
3.  Review `git status --short --untracked-files=all` and `git diff --cached` before committing. Keep personal paths, clipboard exports, signing files, and credentials out of changes. Ignore rules cannot protect files already tracked by Git.
4.  Explain any new dependency or permission. Pin downloaded dependency versions and SHA-256 hashes in `build.sh`.

## Reporting security concerns

If you discover a security vulnerability in ClipRetrace, navigate to the repository's **Security** tab and select **Report a vulnerability** to submit a private report.

If that option is unavailable, contact the maintainer privately to arrange a secure reporting channel.

Do not disclose unresolved security vulnerabilities through public issues, discussions, or pull requests. Include the affected version, impact, and a minimal example using invented data. Leave real clipboard content, database files, Keychain exports, and personal screenshots out of reports and pull requests.

## Contribution licensing

Unless explicitly stated otherwise, contributions intentionally submitted for inclusion in ClipRetrace are licensed under the [Apache License, Version 2.0](LICENSE). Contributors retain copyright over their own contributions and receive recognition through GitHub's contribution history. Preserve applicable copyright and attribution notices, and submit only material you have the right to contribute.

Thank you for helping improve ClipRetrace.
