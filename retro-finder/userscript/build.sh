#!/usr/bin/env bash
# Builds the browser userscript version (for Violentmonkey / Tampermonkey) from the same code the app uses.
# Usage: ./build.sh 1.0.1   -> writes build/GameStop Retro Finder.user.js
set -e
cd "$(dirname "$0")"
VERSION="${1:-1.0.0}"
SRC=../app/src/main/assets
mkdir -p build
{ cat <<HDR
// ==UserScript==
// @name         GameStop Retro Finder
// @namespace    https://github.com/Hatdagger
// @version      $VERSION
// @description  Better browsing for GameStop retro games: real sorting, hide out-of-stock, and see which stores within 200 miles have each game.
// @match        https://www.gamestop.com/*
// @run-at       document-idle
// @grant        none
// @noframes
// ==/UserScript==
HDR
printf 'window.__GRF_ZIPGRID = "%s";\n' "$(cat $SRC/zipgrid.txt)"
cat $SRC/app.js; } > "build/GameStop Retro Finder.user.js"
node --check "build/GameStop Retro Finder.user.js" && echo "Built OK"
