#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

action="${1:-build}"
case "$action" in
    build|run|package|install) ;;
    *) echo "Usage: ./build.sh [build|run|package|install]" >&2; exit 2 ;;
esac

if [[ "$(uname -s)" != Darwin ]]; then
    echo "ClipRetrace requires macOS." >&2
    exit 1
fi
jdk="${JAVA_HOME:-$(/usr/libexec/java_home)}"
if [[ ! -x "$jdk/bin/jpackage" || "$("$jdk/bin/javac" -version | cut -d ' ' -f 2 | cut -d . -f 1)" -lt 22 ]]; then
    echo "Set JAVA_HOME to a full macOS JDK 22 or newer (JDK 25 recommended)." >&2
    exit 1
fi

mkdir -p build lib
stage="$(mktemp -d "$PWD/build/stage.XXXXXX")"
trap 'rm -rf "$stage"' EXIT
mkdir "$stage/classes" "$stage/input"
clang -fobjc-arc -dynamiclib -mmacosx-version-min=11.0 -Wl,-install_name,@rpath/libClipPrivacy.dylib \
    -I"$jdk/include" -I"$jdk/include/darwin" native/ClipPrivacy.m \
    -framework AppKit -framework Security -framework LocalAuthentication -framework Vision \
    -o "$stage/input/libClipPrivacy.dylib"
codesign --force --sign - "$stage/input/libClipPrivacy.dylib"
cp "$stage/input/libClipPrivacy.dylib" build/
classpath=()

# Only the build fetches missing dependencies. Validate both cached and downloaded files.
dependency() {
    local path="$1" digest="$2" file="lib/${1##*/}"
    if [[ ! -f "$file" ]]; then
        curl --fail --silent --show-error --location --proto '=https' --retry 2 \
            "https://repo.maven.apache.org/maven2/$path" --output "$stage/download"
        echo "$digest  $stage/download" | shasum -a 256 --check --status
        mv "$stage/download" "$file"
    fi
    if ! echo "$digest  $file" | shasum -a 256 --check --status; then
        echo "Checksum mismatch for $file. Remove it and rebuild." >&2
        exit 1
    fi
    cp "$file" "$stage/input/"
    classpath+=("../$file")
}

dependency com/formdev/flatlaf/3.8.1/flatlaf-3.8.1.jar \
    bc136f3918381dd9ed31771563494c2aeac23fb1c05b5f639c06d7fae8e23c57
dependency org/xerial/sqlite-jdbc/3.55.0.0/sqlite-jdbc-3.55.0.0.jar \
    e3c658125a6faf6399baa84bb4418c739f4eab8266be9648c0c1a0df97ec2c0f

"$jdk/bin/javac" --release 22 -encoding UTF-8 -cp "$stage/input/*" -d "$stage/classes" src/*.java src/*/*.java
mkdir -p "$stage/classes/META-INF"
cp LICENSE NOTICE "$stage/classes/META-INF/"
# The development JAR lives beside ../lib. jpackage supplies its own bundled classpath.
printf 'Class-Path: %s\nEnable-Native-Access: ALL-UNNAMED\n' "${classpath[*]}" > "$stage/manifest"
"$jdk/bin/jar" --create --file build/ClipRetrace.jar --main-class Main \
    --manifest "$stage/manifest" -C "$stage/classes" .
echo "Built build/ClipRetrace.jar"

case "$action" in
    build)
        echo "To install the macOS app in Applications, run ./build.sh install"
        ;;
    run)
        echo "Running the development JAR. For Launch at Login, open the installed app."
        "$jdk/bin/java" -Xdock:name=ClipRetrace --enable-native-access=ALL-UNNAMED \
            -jar build/ClipRetrace.jar
        ;;
    package|install)
        bundle_id=app.clipretrace.ClipRetrace
        "$jdk/bin/jar" --create --file "$stage/input/ClipRetrace.jar" --main-class Main -C "$stage/classes" .
        # jpackage requires a positive CFBundleVersion. Set the user-visible version separately.
        "$jdk/bin/jpackage" --type app-image --name ClipRetrace --app-version 1 \
            --mac-package-name ClipRetrace --mac-package-identifier "$bundle_id" \
            --icon resources/icons/ClipRetrace.icns --dest "$stage" --input "$stage/input" \
            --main-jar ClipRetrace.jar --main-class Main \
            --add-modules java.desktop,java.prefs,java.sql.rowset,jdk.charsets,jdk.localedata \
            --jlink-options "--strip-native-commands --strip-debug --no-man-pages --no-header-files --compress=zip-6" \
            --java-options "--enable-native-access=ALL-UNNAMED" \
            --java-options "-Xdock:name=ClipRetrace"
        app="$stage/ClipRetrace.app"
        info="$app/Contents/Info.plist"
        plutil -replace CFBundleShortVersionString -string 0.1.0-beta "$info"
        plutil -replace LSMinimumSystemVersion -string 11.0 "$info"
        cp LICENSE NOTICE "$app/Contents/Resources/"
        plutil -replace NSHumanReadableCopyright -string 'Copyright © 2026 Isaiah Jordan (@Isaiah-Jordan)' "$info"
        if plutil -extract NSMicrophoneUsageDescription raw "$info" >/dev/null 2>&1; then
            plutil -remove NSMicrophoneUsageDescription "$info"
        fi
        sed -i '' 's/^java-options=-Djpackage\.app-version=1$/java-options=-Djpackage.app-version=0.1.0/' \
            "$app/Contents/app/ClipRetrace.cfg"
        codesign --force --sign - "$app"
        codesign --verify --deep --strict "$app"
        mkdir -p dist
        if [[ -e dist/ClipRetrace.app ]]; then
            if [[ ! -f dist/ClipRetrace.app/Contents/app/ClipRetrace.cfg ]]; then
                echo "Another app exists at dist/ClipRetrace.app. Move it before packaging." >&2
                exit 1
            fi
            mv dist/ClipRetrace.app "$stage/previous.app"
        fi
        mv "$app" dist/
        echo "Packaged dist/ClipRetrace.app"
        ;;
esac

if [[ "$action" == install ]]; then
    applications=/Applications
    if [[ ! -w "$applications" ]]; then
        applications="$HOME/Applications"
        mkdir -p "$applications"
    fi
    installed="$applications/ClipRetrace.app"
    if [[ -e "$installed" || -L "$installed" ]]; then
        if [[ -L "$installed" || "$(plutil -extract CFBundleIdentifier raw "$installed/Contents/Info.plist" 2>/dev/null)" != "$bundle_id" ]]; then
            echo "Cannot replace an unrelated app or link at $installed." >&2
            exit 1
        fi
        if pgrep -x ClipRetrace >/dev/null; then
            echo "Quit ClipRetrace before updating the installed app." >&2
            exit 1
        fi
    fi

    # Stage on the destination volume. Never merge old libraries into a new signed bundle.
    temp="$(mktemp -d "$applications/.clipretrace.XXXXXX")"
    ditto dist/ClipRetrace.app "$temp/ClipRetrace.app"
    codesign --verify --deep --strict "$temp/ClipRetrace.app"
    if [[ -d "$installed" ]]; then
        mv "$installed" "$temp/previous.app"
    fi
    if ! mv "$temp/ClipRetrace.app" "$installed"; then
        if [[ -d "$temp/previous.app" ]]; then
            mv "$temp/previous.app" "$installed"
        fi
        exit 1
    fi
    if [[ -d "$temp/previous.app" ]]; then
        mv "$temp/previous.app" "$stage/previous-install.app"
    fi
    rmdir "$temp"
    echo "Installed $installed"
    # Refresh only this app's Launch Services entry, without opening the app.
    register=/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister
    if [[ -x "$register" ]]; then
        "$register" -f "$installed" || echo "Open $installed from Finder to finish registration." >&2
    fi
fi
