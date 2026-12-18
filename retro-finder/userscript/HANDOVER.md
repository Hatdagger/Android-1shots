# GameStop Retro Finder — Handover

Created 2026-12-18. Owner: Hatdagger (not a programmer; directs the work, Claude writes the code).

## What it is
A **userscript** (Violentmonkey / Tampermonkey) that adds a red **🕹️ Retro Finder** button to gamestop.com. Tapping it opens a full-screen overlay for browsing GameStop's **retro** catalog with:

- **Stock filter:** everything / in stock online or nearby / online only / nearby stores only / out of stock everywhere
- **Sorting:** relevance, most popular, price ↑/↓, nearest store, most stores nearby, name, platform, rating, newest
- **Filters:** search, platform chips (multi-select, selected first), condition (Pre-Owned/New/Refurbished), price min/max
- **Store stock within a radius (15–200 mi, default 200), sorted by distance.** Each game shows store count + nearest distance; tapping a game opens a sheet listing every store that has it (address, phone, directions link).
- **"Stores nearby" tab:** every store in range, closest first, with a count of loaded games it has. Tapping one filters the game list to that store ("browse a store's inventory").
- Grid / list view, mobile-friendly (filters collapse behind a "⚙ Filters" button under 700px wide).
- Settings (ZIP, radius, filters, sort, view) saved in localStorage key `grf_settings_v1`.

User requirements captured: hide out-of-stock items, better sorting/display, nearby store stock with a **200-mile radius sorted by distance**, and the ability to browse a single store's stock.

## Status
- **Working and tested on the live site (2026-12-18)** in the Claude desktop built-in browser.
- Test: ZIP 94128, 200 mi, Nintendo 64 → 301 variations checked in ~48 s with 259 store lookups; 63 online, 9 in stock at 20 stores.
- Accuracy check: 15 games (9 with stock, 6 without) compared against plain per-item GameStop lookups from every anchor → **15/15 exact match**.
- jsdom smoke test passes (`tests/jsdom-smoke-test.js`).
- **Not yet done:** the user hasn't installed it on their own devices yet; no feedback from real use.

## Install (for the user)
1. Install Violentmonkey or Tampermonkey (Firefox desktop on Arch, Firefox for Android, or Chrome with "Allow User Scripts" turned on in the extension's details).
2. Open `build/GameStop Retro Finder.user.js` → Install.
3. Visit gamestop.com → tap the red button.

## Files
| Path | What |
|---|---|
| `build/GameStop Retro Finder.user.js` | The installable userscript (header + ZIP grid + app). ~117 KB |
| `src/app.js` | All app logic + UI (plain JS, Shadow DOM, no dependencies) |
| `src/zipgrid.txt` | Compact US ZIP grid (one ZIP per 0.3° cell, 7,449 entries) used to pick anchor ZIPs |
| `build.sh` | Rebuilds the userscript: `./build.sh 1.0.1` (arg = version) |
| `tools/mkgrid.js` | Regenerates zipgrid.txt from the npm `zipcodes@8` package: `npm pack zipcodes && tar xzf zipcodes-*.tgz && node tools/mkgrid.js ./package` (writes to /home/claude/zipgrid.txt — edit path) |
| `tests/jsdom-smoke-test.js` | Offline smoke test with fake network (`npm i jsdom@24 && node tests/jsdom-smoke-test.js`) |

## How it works (GameStop internals discovered)
All calls run in the gamestop.com page context (`@grant none`), so same-origin calls carry the user's cookies and need no CSRF token.

### 1. Catalog — Constructor.io (public key, CORS works from gamestop.com)
- Browse: `https://ac.cnstrc.com/browse/group_id/retro?key=key_FIW9YAimY77z5QEf&c=ciojs-2.1503.24&i=grf&s=1&num_results_per_page=200&page=N`
- Search: `https://ac.cnstrc.com/search/<query>?...&section=Products&filters[group_id]=retro`
- Filters: `filters[platform]=Nintendo 64` (repeatable), `filters[condition]=Pre-Owned`, `filters[price]=20-40`
- Sorts: `sort_by=unitsOrderedLast7Days|price|streetDateOrAvailableDate` + `sort_order=ascending|descending`
- Max 200 per page. **Total results capped at 10,000** (retro is ~14k) → filter by platform to reach everything.
- Item fields used: `data.variation_id` (= GameStop product ID / pid), `platform`, `condition`, `price`, `url`, `image_url`. Results may have `variations[]` (one per condition) → each becomes its own row.
- Facets (platform, condition, etc.) come from the same call with `num_results_per_page=1`.

### 2. Online stock + prices — SFCC tile endpoint
- `GET /on/demandware.store/Sites-gamestop-us-Site/default/Tile-GetProductsJSON?useTileImage=false&data=<pid,pid,...>` (100 per call)
- `productsJSON[pid].availability.available` = can ship online. Also `price.base/sale/pro`, `ratings.percentage/count`, `image.base`.

### 3. Store stock — FindStores (the PDP "Pick up in-store" lookup)
- `GET /on/demandware.store/Sites-gamestop-us-Site/default/Stores-FindStores?hasCondition=true&hasVariantsAvailableForLookup=true&hasVariantsAvailableForPickup=true&source=pdp&showMap=false&radius=100&postalCode=<ZIP>&products=<pid>:1,<pid>:1,...` with header `X-Requested-With: XMLHttpRequest`
- Returns only stores that have stock, each with `ID, name, address1/2, city, stateCode, postalCode, latitude, longitude, phone, distance, isCurrentlyOpen, todayClosingTime, storeDirectionsUrl`, and **`productsInCartAvailable`** = how many of the requested products that store has.
- `searchKey.lat/long` = the ZIP's coordinates (used as the user's center; call with no products).
- **Radius is capped server-side at 100 mi** (options 15/30/50/100). Passing 200 silently becomes 100.
- Only `postalCode` works reliably; `lat`/`long` params were ignored or fell back to IP location.
- `conditionsEligibleForPickup[].pid` is **not** reliable for telling which products a store has in a multi-product query — only the count is.

### Dead ends (don't retry)
- `Stores-InventorySearch` → always 0 stores.
- `Stores-PLPStoreInventoryCheck?productlist=...` → always `isAvailable: true`, useless.
- `/search/?store=<id>` ("Shop My Store") → isn't a real per-store inventory.

### Key algorithms in src/app.js
- **200-mile coverage (`buildAnchors`)**: center ZIP (100 mi) + 8 ring anchors at `max(R−65, 0.6R)` miles, using the nearest grid ZIP within 30 mi; then a patch pass samples points from 90 mi to R every 15 mi / 7.5° and adds an anchor wherever land isn't within 95 mi of an existing anchor. Ocean points are skipped. Stores are deduped by ID, distance is recomputed from the user's center with haversine, and anything beyond R is dropped.
- **Group testing (`resolveSet`)**: query up to 100 pids at once per anchor; for every store with count > 0, split the set in half, query half A, derive half B's counts by subtraction, recurse until single items. Store stock is sparse, so this needs far fewer calls than one per item.
- **Request queue**: max 4 parallel gamestop.com requests, 3 attempts with back-off.
- **Pipeline (`loadMore`)**: catalog page → online stock → store stock. With a stock filter active it keeps loading up to 6 pages until 24 new matches show; "Stop" button cancels. When a store filter is active, new pages are checked only from that store's ZIP at 15 mi (items marked `partial`).

## Ideas / possible next steps
- Cache store results in localStorage with a ~30-minute expiry so reopening is instant.
- "Scan whole store" mode: walk every platform for one store using group testing.
- Price-history / watchlist (alert when a game shows up within range).
- CSV export of the current list.
- Lower-risk throttling if GameStop starts rate-limiting (watch for HTTP 429/403).
- If GameStop changes its site, re-inspect the endpoints above (the PDP "Pick up in-store" panel calls FindStores; network tab shows it).
