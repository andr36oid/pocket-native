#!/bin/bash
# device.sh <what> ...: read the games and logs on the attached Android handheld.
#   games                    the games added, with their title IDs
#   log <game> [pattern]     the game's log, or its lines matching pattern
#   shaders <game>           what building shaders cost in its last run
set -euo pipefail

package=org.andr36oid.pocketnative
what="${1:-}"
[ -n "$what" ] || { sed -n '2,5p' "$0"; exit 2; }
shift
command -v adb >/dev/null || { echo "adb is not installed (Android platform-tools)"; exit 1; }
adb get-state >/dev/null 2>&1 || { echo "no handheld over adb: plug it in with USB debugging on"; exit 1; }

# every game folder the app has, on each storage volume
folders() {
    adb shell "for d in /storage/*/Android/data/$package/files/games/* /sdcard/Android/data/$package/files/games/*; do [ -f \"\$d/game.3ds\" ] && echo \"\$d\"; done" 2>/dev/null | tr -d '\r' | awk '!seen[$0]++'
}

name_of() {
    adb shell "cat '$1/name.txt' 2>/dev/null" | tr -d '\r' | head -1
}

# the folder of the one game whose name or title id holds $1, any case
find_game() {
    local wanted="${1,,}" matches=() folder name
    while IFS= read -r folder; do
        [ -n "$folder" ] || continue
        name=$(name_of "$folder")
        if [[ "${name,,}" == *"$wanted"* || "${folder,,}" == *"$wanted"* ]]; then
            matches+=("$folder")
        fi
    done < <(folders)
    if [ ${#matches[@]} -eq 0 ]; then
        echo "no game in $package is called \"$1\", these are:" >&2
        list >&2
        exit 2
    fi
    if [ ${#matches[@]} -gt 1 ]; then
        echo "\"$1\" could be any of these, name one more closely:" >&2
        for folder in "${matches[@]}"; do echo "   $(name_of "$folder")" >&2; done
        exit 2
    fi
    echo "${matches[0]}"
}

list() {
    local folder
    while IFS= read -r folder; do
        [ -n "$folder" ] && echo "   $(basename "$folder")  $(name_of "$folder")"
    done < <(folders)
}

case "$what" in
    games) list ;;
    log)
        folder=$(find_game "${1:?which game}")
        if [ -n "${2:-}" ]; then
            adb shell "grep -E '$2' '$folder/data/log.txt'" | tr -d '\r'
        else
            adb shell "cat '$folder/data/log.txt'" | tr -d '\r'
        fi
        ;;
    shaders)
        folder=$(find_game "${1:?which game}")
        adb shell "grep -E 'prepared|slow program|threads compiling|programs compiled|shader compiling' '$folder/data/log.txt'" | tr -d '\r' | tail -25
        ;;
    *) sed -n '2,5p' "$0"; exit 2 ;;
esac
