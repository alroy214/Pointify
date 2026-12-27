#!/usr/bin/env bash
# API 29 only: wait for the package service after resizing the disposable CI emulator.
# No retry of a data-clear operation, and no output from device commands is logged.
set -euo pipefail

api29_bounded_adb() {
    local deadline="$1" maximum="$2" remaining budget output
    shift 2
    remaining=$((deadline - SECONDS))
    # Reserve one second for timeout's kill-after grace period.
    (( remaining > 1 )) || return 1
    budget=$((remaining - 1))
    (( budget <= maximum )) || budget="$maximum"
    output=$(timeout --signal=TERM --kill-after=1s "${budget}s" adb "$@" 2>/dev/null) || return 1
    printf '%s' "$output"
}

api29_package_sample() {
    local deadline="$1" value first last
    value=$(api29_bounded_adb "$deadline" 5 get-state) || return 1
    [[ "${value%$'\r'}" == device ]] || return 1
    value=$(api29_bounded_adb "$deadline" 5 shell getprop sys.boot_completed) || return 1
    [[ "${value%$'\r'}" == 1 ]] || return 1
    value=$(api29_bounded_adb "$deadline" 5 shell service check package) || return 1
    [[ "${value%$'\r'}" == 'Service package: found' ]] || return 1
    first=$(api29_bounded_adb "$deadline" 5 shell pidof system_server) || return 1
    first="${first%$'\r'}"
    [[ "$first" =~ ^[1-9][0-9]*$ ]] || return 1
    value=$(api29_bounded_adb "$deadline" 5 shell cmd package path com.alroy.pointify) || return 1
    value="${value%$'\r'}"
    [[ "$value" =~ ^package:/data/app/com\.alroy\.pointify-[[:alnum:]_.=+-]+/base\.apk$ ]] || return 1
    value=$(api29_bounded_adb "$deadline" 5 shell cmd package path com.alroy.pointify.test) || return 1
    value="${value%$'\r'}"
    [[ "$value" =~ ^package:/data/app/com\.alroy\.pointify\.test-[[:alnum:]_.=+-]+/base\.apk$ ]] || return 1
    last=$(api29_bounded_adb "$deadline" 5 shell pidof system_server) || return 1
    [[ "${last%$'\r'}" == "$first" ]] || return 1
    printf '%s' "$first"
}

api29_clear_once() {
    local deadline="$1" package="$2" output
    output=$(api29_bounded_adb "$deadline" 15 shell pm clear "$package") || return 1
    output="${output#"${output%%[![:space:]]*}"}"
    output="${output%"${output##*[![:space:]]}"}"
    [[ "$output" == Success ]]
}

api29_tablet_handoff() {
    local readiness_deadline="$1" overall_deadline="$2" previous='' sample='' ready=0
    while (( SECONDS < readiness_deadline - 1 )); do
        if sample=$(api29_package_sample "$readiness_deadline"); then
            if [[ "$sample" == "$previous" && -n "$sample" ]]; then
                ready=1
                break
            fi
            previous="$sample"
        else
            previous=''
        fi
        (( SECONDS < readiness_deadline - 1 )) || break
        sleep 1
    done
    if (( ready != 1 )); then
        echo '::error::API29 tablet handoff stopped: package-readiness' >&2
        return 1
    fi
    echo 'API29 tablet handoff: package-ready'
    if ! api29_clear_once "$overall_deadline" com.alroy.pointify; then
        echo '::error::API29 tablet handoff stopped: app-clear' >&2
        return 1
    fi
    if ! api29_clear_once "$overall_deadline" com.alroy.pointify.test; then
        echo '::error::API29 tablet handoff stopped: test-clear' >&2
        return 1
    fi
    echo 'API29 tablet handoff: both-clears-confirmed'
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
    api29_tablet_handoff "$((SECONDS + 60))" "$((SECONDS + 90))"
fi
