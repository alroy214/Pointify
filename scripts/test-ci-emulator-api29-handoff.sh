#!/usr/bin/env bash
# Offline handoff contract: no actual adb, emulator or network is used.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/ci-emulator-api29-handoff.sh"
trace=$(mktemp)
trap 'rm -f -- "$trace"' EXIT

count() { grep -Fxc -- "$1" "$trace" || true; }

# Advance synthetic time without sleeping. All actual transport calls are mocked.
sleep() { (( SECONDS += 1 )); return 0; }
timeout() {
    [[ "$1" == --signal=TERM && "$2" == --kill-after=1s && "$3" =~ ^[1-9][0-9]*s$ && "$4" == adb ]] || return 99
    local limit="${3%s}"
    shift 4
    if [[ "$*" == 'shell pm clear '* ]]; then
        (( limit <= 15 )) || return 99
    else
        (( limit <= 5 )) || return 99
    fi
    adb "$@"
}
adb() {
    printf '%s\n' "$*" >> "$trace"
    local sample attempt
    sample=$(count get-state)
    case "$*" in
        'get-state')
            if [[ "$mode" == permanent ]]; then printf 'offline\n'; else printf 'device\n'; fi ;;
        'shell getprop sys.boot_completed') printf '1\r\n' ;;
        'shell service check package')
            if [[ "$mode" == transient && "$sample" == 1 ]]; then return 1; fi
            printf 'Service package: found\r\n' ;;
        'shell pidof system_server')
            attempt=$(count 'shell pidof system_server')
            if [[ "$mode" == stability && "$sample" == 1 ]]; then
                printf '111\n'
            elif [[ "$mode" == within_sample && "$sample" == 1 && "$attempt" == 1 ]]; then
                printf '111\n'
            else
                printf '222\n'
            fi ;;
        'shell cmd package path com.alroy.pointify')
            if [[ "$mode" == wrong_path ]]; then printf 'package:/data/app/com.other-x/base.apk\n'; return 0; fi
            printf 'package:/data/app/com.alroy.pointify-abc==/base.apk\r\n' ;;
        'shell cmd package path com.alroy.pointify.test')
            if [[ "$mode" == reset && "$sample" == 2 ]]; then return 1; fi
            printf 'package:/data/app/com.alroy.pointify.test-def==/base.apk\r\n' ;;
        'shell pm clear com.alroy.pointify')
            if [[ "$mode" == app_failed ]]; then printf 'fixture-private-error\n' >&2; return 224; fi
            if [[ "$mode" == app_wrong_output ]]; then printf 'Failed\n'; return 0; fi
            printf '  Success\r\n' ;;
        'shell pm clear com.alroy.pointify.test')
            if [[ "$mode" == test_failed ]]; then return 224; fi
            printf 'Success\n' ;;
        *) return 99 ;;
    esac
}

run_case() {
    local mode="$1" expected="$2" samples="$3" app="$4" test="$5" result=0 output
    : > "$trace"
    SECONDS=0
    output=$(api29_tablet_handoff 9 30 2>&1) || result=$?
    if [[ "$expected" == success ]]; then
        [[ "$result" == 0 && "$output" == *both-clears-confirmed ]] || return 1
    else
        [[ "$result" != 0 && "$output" == *"stopped: $expected" && "$output" != *both-clears-confirmed* ]] || return 1
    fi
    [[ "$output" != *fixture-private-error* ]] || return 1
    [[ $(count 'shell pm clear com.alroy.pointify') == "$app" ]] || return 1
    [[ $(count 'shell pm clear com.alroy.pointify.test') == "$test" ]] || return 1
    if [[ "$samples" != any ]]; then
        [[ $(count get-state) == "$samples" ]] || return 1
    else
        (( $(count get-state) > 0 && $(count get-state) <= 8 )) || return 1
    fi
    printf 'PASS %s\n' "$mode"
}

run_case full success 2 1 1
run_case transient success 3 1 1
run_case stability success 3 1 1
run_case within_sample success 3 1 1
run_case reset success 4 1 1
run_case permanent package-readiness any 0 0
run_case wrong_path package-readiness any 0 0
run_case app_failed app-clear 2 1 0
run_case app_wrong_output app-clear 2 1 0
run_case test_failed test-clear 2 1 1
