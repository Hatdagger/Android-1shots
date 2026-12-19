(function () {
  'use strict';
  if (window.__GRF_LOADED) return;
  window.__GRF_LOADED = true;

  // ---------------------------------------------------------------- config
  const CN_KEY = 'key_FIW9YAimY77z5QEf';
  const CN = 'https://ac.cnstrc.com';
  const DW = '/on/demandware.store/Sites-gamestop-us-Site/default/';
  const PAGE_SIZE = 200;        // catalog items per catalog request
  const STOCK_BATCH = 100;      // products per store-lookup batch
  const MAX_CONC = 4;           // parallel requests to gamestop.com
  const GS_RADIUS_CAP = 100;    // gamestop caps store lookups at 100 mi
  const LS_KEY = 'grf_settings_v1';

  // ---------------------------------------------------------------- zip grid
  let ZIPS = null;
  function zips() {
    if (ZIPS) return ZIPS;
    const raw = window.__GRF_ZIPGRID || '';
    ZIPS = raw.split(' ').filter(Boolean).map(t => {
      const [a, b] = t.slice(5).split('|');
      return { zip: t.slice(0, 5), lat: parseInt(a, 36) / 10, lon: -parseInt(b, 36) / 10 };
    });
    return ZIPS;
  }
  const R_MI = 3958.8, rad = d => d * Math.PI / 180, deg = r => r * 180 / Math.PI;
  function dist(a, b) {
    const dLat = rad(b.lat - a.lat), dLon = rad(b.lon - a.lon);
    const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLon / 2) ** 2;
    return 2 * R_MI * Math.asin(Math.sqrt(h));
  }
  function offset(p, miles, bearingDeg) {
    const d = miles / R_MI, br = rad(bearingDeg), la = rad(p.lat), lo = rad(p.lon);
    const la2 = Math.asin(Math.sin(la) * Math.cos(d) + Math.cos(la) * Math.sin(d) * Math.cos(br));
    const lo2 = lo + Math.atan2(Math.sin(br) * Math.sin(d) * Math.cos(la), Math.cos(d) - Math.sin(la) * Math.sin(la2));
    return { lat: deg(la2), lon: deg(lo2) };
  }
  function nearestZip(p, maxMi) {
    let best = null, bd = Infinity;
    for (const z of zips()) {
      if (Math.abs(z.lat - p.lat) > 1.5) continue;
      const d = dist(p, z);
      if (d < bd) { bd = d; best = z; }
    }
    return bd <= maxMi ? best : null;
  }
  // Anchor points whose 100-mile lookups together cover the user's radius.
  function buildAnchors(userZip, center, radius) {
    if (radius <= GS_RADIUS_CAP) return [{ zip: userZip, lat: center.lat, lon: center.lon, radius }];
    const anchors = [{ zip: userZip, lat: center.lat, lon: center.lon, radius: GS_RADIUS_CAP }];
    const have = new Set([userZip]);
    const add = z => { if (z && !have.has(z.zip)) { have.add(z.zip); anchors.push({ zip: z.zip, lat: z.lat, lon: z.lon, radius: GS_RADIUS_CAP }); } };
    const ring = Math.max(radius - 65, radius * 0.6);
    for (let b = 0; b < 360; b += 45) add(nearestZip(offset(center, ring, b), 30));
    // patch any land-covered holes
    for (let r = 90; r <= radius; r += 15) {
      for (let b = 0; b < 360; b += 7.5) {
        const p = offset(center, r, b);
        if (anchors.some(a => dist(a, p) <= 95)) continue;
        const z = nearestZip(p, 20);
        if (z) add(z);
      }
    }
    return anchors;
  }

  // ---------------------------------------------------------------- request queue
  let active = 0; const waiting = [];
  function gsFetch(url, opts) {
    return new Promise((resolve, reject) => {
      const run = async () => {
        active++;
        try {
          let res;
          for (let attempt = 0; attempt < 3; attempt++) {
            res = await fetch(url, Object.assign({ credentials: 'same-origin', headers: { 'X-Requested-With': 'XMLHttpRequest' } }, opts));
            if (res.ok) break;
            await new Promise(r => setTimeout(r, 800 * (attempt + 1)));
          }
          if (!res.ok) throw new Error('HTTP ' + res.status);
          resolve(await res.json());
        } catch (e) { reject(e); }
        finally { active--; if (waiting.length) waiting.shift()(); }
      };
      if (active < MAX_CONC) run(); else waiting.push(run);
    });
  }

  // ---------------------------------------------------------------- state
  const defaults = {
    zip: '', radius: 200, q: '', platforms: [], conditions: [], pmin: '', pmax: '',
    sort: 'relevance', stock: 'any', view: 'grid', hidePlatformSuffix: true,
    catalog: 'retro',   // retro | modern | all | consoles
  };
  // Which GameStop games to look through. Modern = the Video Games section limited to current platforms.
  const MODERN_PLATS = ['PlayStation 5', 'PlayStation 4', 'PlayStation VR2', 'Nintendo Switch 2', 'Nintendo Switch',
    'Xbox Series X', 'Xbox One', 'PC'];
  const noun = (n) => (S.catalog === 'consoles' ? 'item' : 'game') + (n === 1 ? '' : 's');
  const groupId = () => ({ retro: 'retro', consoles: 'consoles' })[S.catalog] || 'video-games';  // consoles = Consoles & Hardware, retro ones included
  const activePlatforms = () => S.platforms.length ? S.platforms : (S.catalog === 'modern' ? MODERN_PLATS : []);
  let S = Object.assign({}, defaults);
  try { Object.assign(S, JSON.parse(localStorage.getItem(LS_KEY) || '{}')); } catch (e) {}
  const save = () => { try { localStorage.setItem(LS_KEY, JSON.stringify(S)); } catch (e) {} };

  const st = {
    items: new Map(),      // pid -> item
    order: [],             // pids in catalog order
    stores: new Map(),     // storeId -> store (within radius)
    page: 0, total: null, done: false,
    loading: false, stopFlag: false,
    center: null, anchors: null, anchorKey: '',
    storeFilter: null,
    facets: null,
    progress: { text: '', calls: 0 },
    gen: 0,
  };

  // ---------------------------------------------------------------- data: catalog
  function cnUrl(page) {
    const path = S.q.trim() ? '/search/' + encodeURIComponent(S.q.trim()) : '/browse/group_id/' + groupId();
    const u = new URL(CN + path);
    const p = u.searchParams;
    p.set('key', CN_KEY); p.set('c', 'ciojs-2.1503.24'); p.set('i', 'grf'); p.set('s', '1');
    p.set('num_results_per_page', PAGE_SIZE); p.set('page', page);
    if (S.q.trim()) { p.set('section', 'Products'); p.append('filters[group_id]', groupId()); }
    activePlatforms().forEach(v => p.append('filters[platform]', v));
    S.conditions.forEach(v => p.append('filters[condition]', v));
    if (S.pmin !== '' || S.pmax !== '') p.append('filters[price]', (S.pmin === '' ? '0' : S.pmin) + '-' + (S.pmax === '' ? '100000' : S.pmax));
    const srv = { popular: ['unitsOrderedLast7Days', 'descending'], price_asc: ['price', 'ascending'], price_desc: ['price', 'descending'], newest: ['streetDateOrAvailableDate', 'descending'] }[S.sort];
    if (srv) { p.set('sort_by', srv[0]); p.set('sort_order', srv[1]); }
    return u.toString();
  }
  async function loadFacets() {
    if (st.facets && st.facets.group === groupId()) return st.facets;
    const u = `${CN}/browse/group_id/${groupId()}?key=${CN_KEY}&c=ciojs-2.1503.24&i=grf&s=1&num_results_per_page=1`;
    const j = await (await fetch(u)).json();
    const f = { group: groupId() };
    for (const x of j.response.facets) f[x.name] = x.options.map(o => ({ v: o.value, n: o.count }));
    st.facets = f;
    return f;
  }
  function stripPlatform(name, plat) {
    const i = name.lastIndexOf(' - ');
    return i > 0 ? name.slice(0, i) : name;
  }
  async function fetchCatalogPage() {
    const page = st.page + 1;
    const j = await (await fetch(cnUrl(page))).json();
    const r = j.response || {};
    st.total = r.total_num_results || 0;
    const results = r.results || [];
    const fresh = [];
    for (const res of results) {
      const vars = (res.variations && res.variations.length) ? res.variations : [res];
      for (const v of vars) {
        const d = v.data || {};
        const pid = String(d.variation_id || d.productId || '');
        if (!pid || st.items.has(pid)) continue;
        if (S.conditions.length && d.condition && !S.conditions.includes(d.condition)) continue;
        const item = {
          pid, name: v.value || res.value, platform: d.platform || (res.data && res.data.platform) || '',
          condition: d.condition || '', price: +d.price || 0, pro: null, sale: null,
          url: d.url, img: (d.image_url || '').replace('$thumb$', 'h=240&w=177&sm=clamp&fmt=auto'),
          rating: null, ratingCount: 0, online: null, storeIds: [], checked: false, partial: false,
          idx: st.order.length,
        };
        st.items.set(pid, item); st.order.push(pid); fresh.push(item);
      }
    }
    st.page = page;
    if (!results.length || st.page * PAGE_SIZE >= st.total) st.done = true;
    return fresh;
  }

  // ---------------------------------------------------------------- data: online stock & prices
  async function enrichOnline(items) {
    for (let i = 0; i < items.length; i += 100) {
      const chunk = items.slice(i, i + 100);
      const j = await gsFetch(DW + 'Tile-GetProductsJSON?useTileImage=false&data=' + chunk.map(x => x.pid).join(','));
      const pj = j.productsJSON || {};
      for (const it of chunk) {
        const p = pj[it.pid];
        if (!p) { it.online = false; continue; }
        it.online = !!(p.availability && p.availability.available);
        if (p.price) {
          if (p.price.base) it.price = +p.price.base;
          it.sale = p.price.sale ? +p.price.sale : null;
          it.pro = p.price.pro ? +p.price.pro : null;
        }
        if (p.ratings) { it.rating = p.ratings.percentage ? +p.ratings.percentage / 20 : null; it.ratingCount = +p.ratings.count || 0; }
        if (p.image && p.image.base) it.img = p.image.base + 'h=240&w=177&sm=clamp&fmt=auto';
      }
      render();
    }
  }

  // ---------------------------------------------------------------- data: store stock (group testing)
  async function lookup(zip, radius, pids) {
    const prod = pids.length ? '&products=' + encodeURIComponent(pids.map(p => p + ':1').join(',')) : '';
    const url = DW + 'Stores-FindStores?hasCondition=true&hasVariantsAvailableForLookup=true&hasVariantsAvailableForPickup=true&source=pdp&showMap=false'
      + '&radius=' + radius + '&postalCode=' + encodeURIComponent(zip) + prod;
    st.progress.calls++;
    const j = await gsFetch(url);
    return j;
  }
  function noteStore(s) {
    const id = String(s.ID);
    if (st.stores.has(id)) return st.stores.get(id);
    const lat = +s.latitude, lon = +s.longitude;
    const d = st.center && lat ? dist(st.center, { lat, lon }) : +s.distance;
    if (d > S.radius + 0.5) return null;
    const store = {
      id, name: (s.name || '').replace(/\s*-\s*GAMESTOP\s*$/i, ''), brand: /retro/i.test(s.name || '') ? 'retro' : '',
      addr: [s.address1, s.address2].filter(Boolean).join(', '), city: s.city, state: s.stateCode, zip: s.postalCode,
      phone: s.phone, lat, lon, dist: d, open: s.isCurrentlyOpen, closes: s.todayClosingTime,
      maps: s.storeDirectionsUrl, items: new Set(),
    };
    st.stores.set(id, store);
    return store;
  }
  function countsOf(resp) {
    const m = new Map();
    for (const s of (resp.stores || [])) {
      const c = +s.productsInCartAvailable || 0;
      if (c <= 0) continue;
      const store = noteStore(s);
      if (store) m.set(store.id, c);
    }
    return m;
  }
  async function resolveSet(anchor, pids, counts, gen) {
    if (gen !== st.gen || st.stopFlag || !counts.size) return;
    if (pids.length === 1) {
      const it = st.items.get(pids[0]);
      for (const sid of counts.keys()) {
        if (!it.storeIds.includes(sid)) it.storeIds.push(sid);
        st.stores.get(sid).items.add(it.pid);
      }
      return;
    }
    const half = Math.ceil(pids.length / 2);
    const A = pids.slice(0, half), B = pids.slice(half);
    const cA = countsOf(await lookup(anchor.zip, anchor.radius, A));
    const cB = new Map();
    for (const [sid, c] of counts) {
      const rest = c - (cA.get(sid) || 0);
      if (rest > 0) cB.set(sid, rest);
    }
    for (const sid of [...cA.keys()]) if (!counts.has(sid)) cA.delete(sid);
    await Promise.all([resolveSet(anchor, A, cA, gen), resolveSet(anchor, B, cB, gen)]);
  }
  async function ensureCenter() {
    const key = S.zip + '|' + S.radius;
    if (st.anchorKey === key && st.anchors) return true;
    if (!/^\d{5}$/.test(S.zip)) return false;
    setProgress('Locating ZIP ' + S.zip + '…');
    const j = await lookup(S.zip, 15, []);
    if (!j.searchKey || !j.searchKey.lat) throw new Error('GameStop could not find ZIP ' + S.zip);
    st.center = { lat: +j.searchKey.lat, lon: +j.searchKey.long };
    st.anchors = buildAnchors(S.zip, st.center, S.radius);
    st.anchorKey = key;
    return true;
  }
  async function checkStores(items, gen, anchorsOverride) {
    if (!items.length) return;
    const anchors = anchorsOverride || st.anchors;
    let doneSets = 0; const totalSets = anchors.length * Math.ceil(items.length / STOCK_BATCH);
    const jobs = [];
    for (let i = 0; i < items.length; i += STOCK_BATCH) {
      const pids = items.slice(i, i + STOCK_BATCH).map(x => x.pid);
      for (const a of anchors) {
        jobs.push((async () => {
          const top = countsOf(await lookup(a.zip, a.radius, pids));
          await resolveSet(a, pids, top, gen);
          doneSets++;
          setProgress(`Checking stores near ${S.zip}: ${Math.round(100 * doneSets / totalSets)}%  (${st.progress.calls} lookups)`);
          render();
        })());
      }
    }
    await Promise.all(jobs);
    if (gen !== st.gen || st.stopFlag) return;
    for (const it of items) { if (anchorsOverride) it.partial = !it.checked; it.checked = true; }
  }

  // ---------------------------------------------------------------- pipeline
  function resetResults() {
    st.gen++;
    st.items = new Map(); st.order = []; st.page = 0; st.total = null; st.done = false;
    for (const s of st.stores.values()) s.items.clear();
    st.progress.calls = 0;
  }
  function resetStores() { st.stores = new Map(); st.anchors = null; st.anchorKey = ''; st.center = null; st.storeFilter = null; }

  function matches(it) {
    if (st.storeFilter && !it.storeIds.includes(st.storeFilter)) return false;
    const near = it.storeIds.length > 0;
    switch (S.stock) {
      case 'online': return it.online === true;
      case 'nearby': return near;
      case 'either': return it.online === true || near;
      case 'none': return it.online === false && it.checked && !near;
      default: return true;
    }
  }
  function visibleCount() { let n = 0; for (const pid of st.order) if (matches(st.items.get(pid))) n++; return n; }

  async function loadMore(opts) {
    if (st.loading || st.done) return;
    st.loading = true; st.stopFlag = false; render();
    const gen = st.gen;
    const wantNear = /^\d{5}$/.test(S.zip);
    try {
      if (wantNear) await ensureCenter();
      const startVisible = visibleCount();
      let pages = 0;
      const maxPages = (opts && opts.maxPages) || (S.stock === 'any' && !st.storeFilter ? 1 : 6);
      while (!st.done && !st.stopFlag && gen === st.gen && pages < maxPages) {
        setProgress(`Loading catalog page ${st.page + 1}…`);
        const fresh = await fetchCatalogPage();
        pages++;
        render();
        setProgress(`Checking online stock for ${fresh.length} items…`);
        await enrichOnline(fresh);
        if (wantNear && gen === st.gen) {
          let anchors = null;
          if (st.storeFilter) {
            const s = st.stores.get(st.storeFilter);
            anchors = [{ zip: s.zip, lat: s.lat, lon: s.lon, radius: 15 }];
          }
          await checkStores(fresh, gen, anchors);
        }
        render();
        if (visibleCount() - startVisible >= 24) break;
      }
      setProgress(st.stopFlag ? 'Stopped.' : '');
    } catch (e) {
      console.error('[Retro Finder]', e);
      setProgress('Error: ' + e.message);
    } finally {
      st.loading = false; render();
    }
  }
  function restart() { resetResults(); render(); loadMore(); }

  // ---------------------------------------------------------------- UI
  const CSS = `
  :host{all:initial}
  *{box-sizing:border-box;font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
  .fab{position:fixed;right:16px;bottom:16px;z-index:2147483000;background:#c8102e;color:#fff;border:0;border-radius:999px;padding:12px 18px;font:600 15px system-ui;box-shadow:0 4px 14px rgba(0,0,0,.3);cursor:pointer}
  .wrap{position:fixed;inset:0;z-index:2147483001;background:#111418;color:#e8eaed;display:flex;flex-direction:column;font-size:14px}
  .top{padding:10px 12px;border-bottom:1px solid #2a2f36;display:flex;flex-direction:column;gap:8px;background:#171b21}
  .row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
  h1{font-size:17px;margin:0;flex:1;font-weight:700}
  h1 span{color:#ff5a6e}
  input,select,button{font-size:14px;border-radius:8px;border:1px solid #3a414b;background:#20252d;color:#e8eaed;padding:7px 9px}
  input:focus,select:focus{outline:2px solid #ff5a6e;outline-offset:-1px}
  button{cursor:pointer}
  button.primary{background:#c8102e;border-color:#c8102e;color:#fff;font-weight:600}
  button.ghost{background:transparent}
  .x{font-size:20px;padding:2px 10px;background:transparent;border:0}
  .q{flex:1;min-width:160px}
  .zip{width:84px}
  .num{width:74px}
  .chips{display:flex;gap:6px;overflow-x:auto;padding-bottom:2px;scrollbar-width:thin}
  .chip{white-space:nowrap;border-radius:999px;padding:5px 10px;font-size:13px;background:#20252d;border:1px solid #3a414b}
  .chip.on{background:#ff5a6e22;border-color:#ff5a6e;color:#ffb3bd}
  .chip small{opacity:.6;margin-left:4px}
  .status{display:flex;gap:10px;align-items:center;font-size:13px;color:#aab1bb;flex-wrap:wrap}
  .status b{color:#e8eaed}
  .tabs{display:flex;gap:4px}
  .tab{border-radius:8px 8px 0 0;border-bottom:0}
  .tab.on{background:#2b313a;color:#fff}
  .body{flex:1;overflow:auto;padding:12px}
  .grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(170px,1fr));gap:10px}
  .card{background:#1a1f26;border:1px solid #2a2f36;border-radius:10px;overflow:hidden;display:flex;flex-direction:column;cursor:pointer}
  .card:hover{border-color:#4a525e}
  .card .im{background:#fff;aspect-ratio:177/240;display:flex;align-items:center;justify-content:center}
  .card .im img{width:100%;height:100%;object-fit:contain}
  .card .tx{padding:8px;display:flex;flex-direction:column;gap:4px;flex:1}
  .nm{font-weight:600;line-height:1.25;font-size:13.5px}
  .meta{font-size:12px;color:#9aa3ad}
  .price{font-weight:700;font-size:15px}
  .price s{color:#8a929c;font-weight:400;font-size:12px;margin-right:4px}
  .pro{color:#c08bff;font-size:12px;font-weight:600}
  .badges{display:flex;gap:4px;flex-wrap:wrap;margin-top:auto}
  .b{font-size:11.5px;border-radius:6px;padding:2px 6px;background:#262c34;color:#aab1bb;white-space:nowrap}
  .b.ok{background:#12391f;color:#7ee2a0}
  .b.no{background:#3a1d22;color:#f2a1ab}
  .b.st{background:#13304a;color:#8cc8ff}
  .b.wait{opacity:.6}
  .list .card{flex-direction:row}
  .list .card .im{width:70px;min-width:70px;aspect-ratio:auto}
  .list{display:flex;flex-direction:column;gap:6px}
  .list .tx{flex-direction:row;flex-wrap:wrap;align-items:center;gap:6px 14px}
  .list .nm{flex:1 1 260px}
  .list .badges{margin-top:0}
  .filters{display:flex;flex-direction:column;gap:8px}
  .ftog{display:none}
  @media(max-width:700px){
    .filters{display:none}.filters.open{display:flex}.ftog{display:inline-block}
    .grid{grid-template-columns:repeat(auto-fill,minmax(140px,1fr));gap:8px}
    .top{padding:8px 10px;gap:6px}
  }
  .detail{position:fixed;inset:0;background:#000a;display:flex;align-items:flex-end;justify-content:center;z-index:2147483002;color:#e8eaed}
  .sheet{background:#171b21;color:#e8eaed;width:min(720px,100%);max-height:88vh;overflow:auto;border-radius:14px 14px 0 0;padding:14px}
  @media(min-width:800px){.detail{align-items:center}.sheet{border-radius:14px}}
  .sheet .hd{display:flex;gap:12px}
  .sheet .hd img{width:110px;background:#fff;border-radius:8px}
  .st-row{display:flex;gap:10px;padding:9px 0;border-bottom:1px solid #2a2f36;align-items:center}
  .st-row .d{font-weight:700;min-width:62px;color:#8cc8ff}
  .st-row .i{flex:1}
  .st-row a,.sheet a{color:#ff8a9a}
  .empty{color:#9aa3ad;text-align:center;padding:40px 10px;line-height:1.5}
  .more{display:flex;justify-content:center;gap:8px;padding:16px}
  .storefilter{background:#13304a;border:1px solid #2d5f8c;color:#cfe6ff;border-radius:8px;padding:6px 10px;display:flex;flex-wrap:wrap;gap:4px 8px;align-items:center}
  .storefilter span{flex:1}
  .stores .st-row{cursor:pointer}
  .stores .st-row:hover{background:#1c2129}
  .cnt{background:#262c34;border-radius:999px;padding:2px 9px;font-size:12px}
  .cnt.has{background:#12391f;color:#7ee2a0}
  .bar{height:3px;background:#2a2f36}
  .bar i{display:block;height:3px;background:#ff5a6e;width:30%;animation:sl 1.2s infinite ease-in-out}
  @keyframes sl{0%{margin-left:-30%}100%{margin-left:100%}}
  details summary{cursor:pointer;color:#aab1bb;font-size:13px}
  `;
  const host = document.createElement('div');
  host.id = 'grf-host';
  const root = host.attachShadow({ mode: 'open' });
  root.innerHTML = `<style>${CSS}</style><button class="fab" title="Retro Finder">🕹️ Retro Finder</button><div class="app"></div>`;
  (document.body || document.documentElement).appendChild(host);
  const appEl = root.querySelector('.app');
  let open = false, tab = 'items', shown = 120, detailPid = null, filtersOpen = !S.zip;
  root.querySelector('.fab').onclick = () => { open = true; buildShell(); if (!st.order.length) restart(); };

  const esc = s => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const money = n => n == null ? '' : '$' + n.toFixed(2);
  function setProgress(t) { st.progress.text = t; const el = root.querySelector('.prog'); if (el) el.textContent = t; }

  function sortItems(arr) {
    const near = it => it.storeIds.length ? Math.min(...it.storeIds.map(id => st.stores.get(id).dist)) : Infinity;
    const eff = it => it.sale != null ? it.sale : it.price;
    const cmp = {
      relevance: (a, b) => a.idx - b.idx,
      popular: (a, b) => a.idx - b.idx,
      newest: (a, b) => a.idx - b.idx,
      price_asc: (a, b) => eff(a) - eff(b) || a.idx - b.idx,
      price_desc: (a, b) => eff(b) - eff(a) || a.idx - b.idx,
      name: (a, b) => a.name.localeCompare(b.name),
      platform: (a, b) => a.platform.localeCompare(b.platform) || a.name.localeCompare(b.name),
      nearest: (a, b) => near(a) - near(b) || eff(a) - eff(b),
      most_stores: (a, b) => b.storeIds.length - a.storeIds.length || near(a) - near(b),
      rating: (a, b) => (b.rating || 0) - (a.rating || 0) || b.ratingCount - a.ratingCount,
    }[S.sort] || ((a, b) => a.idx - b.idx);
    return arr.sort(cmp);
  }

  function buildShell() {
    if (!open) { appEl.innerHTML = ''; root.querySelector('.fab').style.display = ''; return; }
    root.querySelector('.fab').style.display = 'none';
    appEl.innerHTML = `
    <div class="wrap">
      <div class="top">
        <div class="row"><h1>🕹️ GameStop <span>Retro Finder</span></h1><button class="x" data-a="close" title="Close">✕</button></div>
        <div class="row">
          <input class="q" type="search" placeholder="${({ retro: 'Search retro games…', consoles: 'Search consoles…' })[S.catalog] || 'Search games…'}" value="${esc(S.q)}">
          <select class="catalog" title="Which games">
            <option value="retro">🕹️ Retro games</option><option value="modern">🎮 Modern games</option><option value="all">All games</option><option value="consoles">🖥️ Consoles</option>
          </select>
          <select class="sort" title="Sort">
            <option value="relevance">Sort: Relevance</option><option value="popular">Most popular</option>
            <option value="price_asc">Price: low → high</option><option value="price_desc">Price: high → low</option>
            <option value="nearest">Nearest store</option><option value="most_stores">Most stores nearby</option>
            <option value="name">Name A–Z</option><option value="platform">Platform</option>
            <option value="rating">Rating</option><option value="newest">Newest release</option>
          </select>
          <select class="stock" title="Stock">
            <option value="any">Show: everything</option><option value="either">In stock online or nearby</option>
            <option value="online">In stock online</option><option value="nearby">In stock at stores near me</option>
            <option value="none">Out of stock everywhere</option>
          </select>
          <button class="viewbtn ghost" data-a="view" title="Grid / list">${S.view === 'grid' ? '☰ List' : '▦ Grid'}</button>
          <button class="ftog ghost" data-a="filters">⚙ Filters${S.zip ? ' · 📍' + esc(S.zip) : ''}${S.platforms.length ? ' · ' + S.platforms.length + ' platform' + (S.platforms.length > 1 ? 's' : '') : ''}</button>
        </div>
        <div class="filters ${filtersOpen ? 'open' : ''}">
        <div class="row">
          <label>📍 <input class="zip" inputmode="numeric" maxlength="5" placeholder="ZIP" value="${esc(S.zip)}"></label>
          <select class="radius">${[15, 30, 50, 100, 150, 200].map(r => `<option value="${r}" ${+S.radius === r ? 'selected' : ''}>${r} mi</option>`).join('')}</select>
          <span style="opacity:.7">Price</span><input class="num pmin" inputmode="decimal" placeholder="min" value="${esc(S.pmin)}">
          <input class="num pmax" inputmode="decimal" placeholder="max" value="${esc(S.pmax)}">
          <span class="conds"></span>
          <button class="primary" data-a="apply">Apply</button>
        </div>
        <div class="chips plats"></div>
        </div>
        <div class="status"><span class="counts"></span><span class="prog">${esc(st.progress.text)}</span><span class="stopwrap"></span></div>
        <div class="tabs"><button class="tab ${tab === 'items' ? 'on' : ''}" data-a="tab-items">${S.catalog === 'consoles' ? 'Consoles' : 'Games'}</button><button class="tab ${tab === 'stores' ? 'on' : ''}" data-a="tab-stores">Stores nearby</button></div>
      </div>
      <div class="barwrap"></div>
      <div class="body"></div>
    </div>`;
    const $ = s => appEl.querySelector(s);
    $('.sort').value = S.sort; $('.stock').value = S.stock; $('.catalog').value = S.catalog;
    $('.catalog').onchange = e => {
      S.catalog = e.target.value; S.platforms = []; save();
      shown = 120; buildShell(); restart();
    };
    $('.sort').onchange = e => {
      const prev = S.sort; S.sort = e.target.value; save();
      const srvOf = s => ['popular', 'price_asc', 'price_desc', 'newest'].includes(s) ? s : 'relevance';
      if (srvOf(S.sort) !== srvOf(prev)) restart(); else render();
    };
    $('.stock').onchange = e => { S.stock = e.target.value; save(); shown = 120; render(); if (visibleCount() < 24 && !st.done) loadMore(); };
    $('.q').onkeydown = e => { if (e.key === 'Enter') apply(); };
    $('.zip').onkeydown = e => { if (e.key === 'Enter') apply(); };
    appEl.onclick = onClick;
    loadFacets().then(renderFilters).catch(() => {});
    renderFilters();
    render();
  }
  function renderFilters() {
    const f = st.facets; if (!f || !open) return;
    const pl = appEl.querySelector('.plats'); if (!pl) return;
    const sel = o => S.platforms.includes(o.v) ? 1 : 0;
    const fits = o => S.catalog !== 'modern' || MODERN_PLATS.includes(o.v);
    const plats = (f.platform || []).filter(o => (o.n > 3 && fits(o)) || sel(o)).sort((a, b) => sel(b) - sel(a) || b.n - a.n);
    pl.innerHTML = plats.map(o => `<button class="chip ${S.platforms.includes(o.v) ? 'on' : ''}" data-plat="${esc(o.v)}">${esc(o.v)}<small>${o.n}</small></button>`).join('');
    const cs = appEl.querySelector('.conds');
    cs.innerHTML = (f.condition || []).map(o => `<button class="chip ${S.conditions.includes(o.v) ? 'on' : ''}" data-cond="${esc(o.v)}">${esc(o.v)}</button>`).join(' ');
  }
  function apply() {
    const $ = s => appEl.querySelector(s);
    const zip = $('.zip').value.trim();
    const radius = +$('.radius').value;
    const zipChanged = zip !== S.zip || radius !== +S.radius;
    S.q = $('.q').value; S.zip = /^\d{5}$/.test(zip) ? zip : ''; S.radius = radius;
    S.pmin = $('.pmin').value.trim(); S.pmax = $('.pmax').value.trim();
    save();
    if (zipChanged) resetStores();
    shown = 120; restart();
  }
  function onClick(e) {
    const t = e.target.closest('[data-a],[data-plat],[data-cond],[data-pid],[data-store]');
    if (!t) return;
    if (t.dataset.plat) {
      const v = t.dataset.plat; S.platforms = S.platforms.includes(v) ? S.platforms.filter(x => x !== v) : [...S.platforms, v];
      t.classList.toggle('on'); save(); clearTimeout(onClick.tm); onClick.tm = setTimeout(restart, 700); return;
    }
    if (t.dataset.cond) {
      const v = t.dataset.cond; S.conditions = S.conditions.includes(v) ? S.conditions.filter(x => x !== v) : [...S.conditions, v];
      t.classList.toggle('on'); save(); clearTimeout(onClick.tm); onClick.tm = setTimeout(restart, 700); return;
    }
    if (t.dataset.store) { st.storeFilter = t.dataset.store; tab = 'items'; shown = 120; buildShell(); if (visibleCount() < 24 && !st.done) loadMore(); return; }
    if (t.dataset.pid && !e.target.closest('a')) { detailPid = t.dataset.pid; renderDetail(); return; }
    switch (t.dataset.a) {
      case 'close': open = false; st.stopFlag = true; buildShell(); break;
      case 'apply': filtersOpen = false; apply(); buildShell(); break;
      case 'filters': filtersOpen = !filtersOpen; appEl.querySelector('.filters').classList.toggle('open', filtersOpen); break;
      case 'view': S.view = S.view === 'grid' ? 'list' : 'grid'; save(); buildShell(); break;
      case 'tab-items': tab = 'items'; buildShell(); break;
      case 'tab-stores': tab = 'stores'; buildShell(); break;
      case 'more': loadMore(); break;
      case 'showmore': shown += 120; render(); break;
      case 'stop': st.stopFlag = true; render(); break;
      case 'clearstore': st.storeFilter = null; buildShell(); break;
      case 'closedetail': detailPid = null; renderDetail(); break;
    }
  }

  let rq = 0;
  function render() { if (rq) return; rq = requestAnimationFrame(() => { rq = 0; renderNow(); }); }
  function renderNow() {
    if (!open) return;
    const body = appEl.querySelector('.body'); if (!body) return;
    const all = st.order.map(p => st.items.get(p));
    const vis = sortItems(all.filter(matches));
    const nOnline = all.filter(i => i.online).length, nNear = all.filter(i => i.storeIds.length).length;
    appEl.querySelector('.counts').innerHTML = `<b>${vis.length}</b> shown · ${all.length} loaded of ${st.total == null ? '…' : st.total.toLocaleString()} · ${nOnline} online${S.zip ? ` · ${nNear} at ${st.stores.size ? st.stores.size + ' ' : ''}stores ≤${S.radius} mi` : ''}`;
    appEl.querySelector('.stopwrap').innerHTML = st.loading ? `<button class="ghost" data-a="stop">Stop</button>` : '';
    appEl.querySelector('.barwrap').innerHTML = st.loading ? '<div class="bar"><i></i></div>' : '';
    appEl.querySelector('.prog').textContent = st.progress.text;
    if (tab === 'stores') { body.innerHTML = renderStores(); return; }
    let html = '';
    if (st.storeFilter) {
      const s = st.stores.get(st.storeFilter);
      html += `<div class="storefilter" style="margin-bottom:10px"><span>🏬 Only showing stock at <b>${esc(s.name)}</b> (${s.dist.toFixed(1)} mi)</span><button class="ghost" data-a="clearstore">✕ clear</button></div>`;
    }
    if (!S.zip && (S.stock === 'nearby' || S.sort === 'nearest' || S.sort === 'most_stores')) html += `<div class="empty">Enter your ZIP above and tap Apply to check store stock.</div>`;
    if (!vis.length && !st.loading) html += `<div class="empty">${all.length ? 'Nothing loaded so far matches. Tap “Load more” to scan further into the catalog.' : 'No results.'}</div>`;
    html += `<div class="${S.view}">` + vis.slice(0, shown).map(card).join('') + '</div>';
    html += '<div class="more">';
    if (vis.length > shown) html += `<button data-a="showmore">Show ${Math.min(120, vis.length - shown)} more</button>`;
    if (!st.done && !st.loading) html += `<button class="primary" data-a="more">Load more from catalog</button>`;
    if (st.done && all.length) html += `<span class="meta">End of catalog for these filters.</span>`;
    html += '</div>';
    const y = body.scrollTop; body.innerHTML = html; body.scrollTop = y;
  }
  function card(it) {
    const name = S.hidePlatformSuffix && S.catalog !== 'consoles' ? stripPlatform(it.name, it.platform) : it.name;
    const onl = it.online == null ? `<span class="b wait">online…</span>` : it.online ? `<span class="b ok">Online ✓</span>` : `<span class="b no">Online ✗</span>`;
    let near = '';
    if (S.zip) {
      if (it.storeIds.length) {
        const ss = it.storeIds.map(id => st.stores.get(id)).sort((a, b) => a.dist - b.dist);
        near = `<span class="b st">📍 ${ss.length} store${ss.length > 1 ? 's' : ''} · ${ss[0].dist.toFixed(0)} mi</span>`;
      } else near = it.checked ? `<span class="b no">No stores ≤${S.radius} mi</span>` : `<span class="b wait">stores…</span>`;
    }
    const price = it.sale != null ? `<s>${money(it.price)}</s>${money(it.sale)}` : money(it.price);
    return `<div class="card" data-pid="${it.pid}"><div class="im"><img loading="lazy" src="${esc(it.img)}" alt=""></div><div class="tx">
      <div class="nm">${esc(name)}</div>
      <div class="meta">${esc(it.platform)} · ${esc(it.condition)}${it.rating ? ` · ★${it.rating.toFixed(1)} (${it.ratingCount})` : ''}</div>
      <div><span class="price">${price}</span> ${it.pro ? `<span class="pro">Pro ${money(it.pro)}</span>` : ''}</div>
      <div class="badges">${onl}${near}</div></div></div>`;
  }
  function renderStores() {
    if (!S.zip) return `<div class="empty">Enter your ZIP above and tap Apply. Stores within your radius that have any of the loaded games will appear here, closest first.</div>`;
    const list = [...st.stores.values()].sort((a, b) => a.dist - b.dist);
    if (!list.length) return `<div class="empty">${st.loading ? 'Checking stores…' : 'No stores with these games found yet. Load more games to find more.'}</div>`;
    return `<div class="meta" style="margin-bottom:6px">Stores within ${S.radius} mi of ${esc(S.zip)} that have at least one of the ${st.order.length} ${noun(2)} loaded so far. Tap a store to browse its stock.</div><div class="stores">` + list.map(s => {
      const n = [...s.items].filter(pid => { const it = st.items.get(pid); return it; }).length;
      return `<div class="st-row" data-store="${s.id}"><div class="d">${s.dist.toFixed(1)} mi</div><div class="i"><b>${esc(s.name)}</b>${s.brand ? ' <span class="b st">Retro store</span>' : ''}<div class="meta">${esc(s.addr)}, ${esc(s.city)}, ${esc(s.state)} ${esc(s.zip)}${s.phone ? ' · ' + esc(s.phone) : ''}${s.open != null ? ` · ${s.open ? 'Open, closes ' + esc(s.closes || '') : 'Closed now'}` : ''}</div></div><span class="cnt ${n ? 'has' : ''}">${n} ${noun(n)}</span></div>`;
    }).join('') + '</div>';
  }
  function renderDetail() {
    let d = root.querySelector('.detail');
    if (!detailPid) { if (d) d.remove(); return; }
    const it = st.items.get(detailPid); if (!it) return;
    if (!d) { d = document.createElement('div'); d.className = 'detail'; root.appendChild(d); d.onclick = e => { if (e.target === d || e.target.closest('[data-a=closedetail]')) { detailPid = null; renderDetail(); } }; }
    const ss = it.storeIds.map(id => st.stores.get(id)).sort((a, b) => a.dist - b.dist);
    d.innerHTML = `<div class="sheet"><div class="hd"><img src="${esc(it.img)}" alt=""><div style="flex:1">
      <div class="nm" style="font-size:16px">${esc(it.name)}</div>
      <div class="meta">${esc(it.platform)} · ${esc(it.condition)} · ID ${it.pid}</div>
      <div style="margin:6px 0"><span class="price">${money(it.sale != null ? it.sale : it.price)}</span> ${it.pro ? `<span class="pro">Pro ${money(it.pro)}</span>` : ''}</div>
      <div class="badges">${it.online ? '<span class="b ok">Available to ship</span>' : '<span class="b no">Not available online</span>'}</div>
      <div style="margin-top:8px"><a href="${esc(it.url)}" target="_blank" rel="noopener">Open on GameStop ↗</a></div></div>
      <button class="x" data-a="closedetail">✕</button></div>
      <h3 style="margin:14px 0 4px;font-size:15px">Stores within ${S.radius} mi${S.zip ? ' of ' + esc(S.zip) : ''}</h3>
      ${!S.zip ? '<div class="meta">Set your ZIP to see store stock.</div>' : ss.length ? ss.map(s => `<div class="st-row"><div class="d">${s.dist.toFixed(1)} mi</div><div class="i"><b>${esc(s.name)}</b><div class="meta">${esc(s.addr)}, ${esc(s.city)}, ${esc(s.state)} ${esc(s.zip)}${s.phone ? ' · <a href="tel:' + esc(s.phone) + '">' + esc(s.phone) + '</a>' : ''}</div></div>${s.maps ? `<a href="${esc(s.maps)}" target="_blank" rel="noopener">Directions</a>` : ''}</div>`).join('') : `<div class="meta">${it.checked ? (it.partial ? 'Only checked at the selected store so far.' : 'No stores in range have it.') : 'Still checking…'}</div>`}
    </div>`;
  }

  // Expose for debugging
  // back(): used by the Android app's Back button. Closes the store sheet, then the finder; false = nothing to close.
  window.__GRF = { S, st, buildAnchors, open: () => root.querySelector('.fab').click(),
    isOpen: () => open,
    back: () => {
      if (detailPid) { detailPid = null; renderDetail(); return true; }
      if (open) { open = false; st.stopFlag = true; buildShell(); return true; }
      return false;
    } };
})();
