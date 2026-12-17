// Plant Care for the web (made for iPad): the list on the left, the open plant on the right.
import { $, esc, todayStr, formatDate, shortName, extractSpreadsheetId } from './util.js';
import {
  findSimilarPlant, hasCare, matchesSearch,
  keyOf, photoFileId, waterView, fertView, fertSchedule, waterCompare, fertCompare,
} from './plants.js';
import { GoogleAuth, AuthRequired, SheetsRepo, DrivePhotos, prepareJpeg } from './google.js';
import { suggestCare, CLAUDE_MODEL, GEMINI_DEFAULT_MODEL } from './suggest.js';
import { DemoRepo, DemoDrive } from './demo.js';

const DEMO = new URLSearchParams(location.search).has('demo');
const POLL_MS = 60_000;

// ---------------------------------------------------------------- settings (this device only)

const SETTINGS_KEY = DEMO ? 'pc.demoSettings' : 'pc.settings';
function loadSettings() {
  let s = {};
  try { s = JSON.parse(localStorage.getItem(SETTINGS_KEY) || '{}'); } catch { /* ignore */ }
  return {
    clientId: s.clientId || '',
    sheet: s.sheet || '',
    tab: s.tab || 'Plants',
    provider: s.provider === 'gemini' ? 'gemini' : 'claude',
    anthropicKey: s.anthropicKey || '',
    geminiKey: s.geminiKey || '',
    geminiModel: s.geminiModel || GEMINI_DEFAULT_MODEL,
  };
}
let settings = loadSettings();
const configured = () => DEMO || (settings.clientId && settings.sheet);
const aiName = () => (settings.provider === 'gemini' ? 'Gemini' : 'Claude');
const aiKey = () => (settings.provider === 'gemini' ? settings.geminiKey : settings.anthropicKey);

const auth = new GoogleAuth(() => settings.clientId);
let repo = null;
let drive = null;
function connect() {
  if (DEMO) {
    repo = new DemoRepo();
    drive = new DemoDrive();
  } else {
    repo = configured() ? new SheetsRepo(auth, extractSpreadsheetId(settings.sheet), settings.tab || 'Plants') : null;
    drive = new DrivePhotos(auth);
  }
}

// ---------------------------------------------------------------- state

const S = {
  plants: [],
  addTemplate: null, // plant "New plant like this" was opened from
  columns: null,
  loading: false,
  error: null,
  authNeeded: false,
  sort: ['water', 'room', 'fert'].includes(localStorage.getItem('pc.sort')) ? localStorage.getItem('pc.sort') : 'water',
  roomOrder: JSON.parse(localStorage.getItem('pc.roomOrder') || '[]'),
  selected: null, // { row, name }
  pane: 'empty', // empty | detail | edit | add | settings
  photoBusy: new Set(),
  photoError: null,
  formDirty: false,
};

// After a quiet reconnect fails (Google wants you to pick an account or approve), wait before trying again.
const SILENT_RETRY_MS = 10 * 60_000;
const canTrySilent = () => Date.now() - Number(localStorage.getItem('pc.silentFail') || 0) > SILENT_RETRY_MS;

function findPlant(key) {
  if (!key) return null;
  const k = typeof key === 'string' ? key : keyOf(key);
  const name = k.slice(k.indexOf(':') + 1);
  return S.plants.find((p) => keyOf(p) === k) || S.plants.find((p) => p.name === name) || null;
}
const selectedPlant = () => findPlant(S.selected);

function replacePlant(target, patch) {
  S.plants = S.plants.map((p) => (p.row === target.row && p.name === target.name ? { ...p, ...patch } : p));
}

// ---------------------------------------------------------------- photos

const photoUrls = new Map(); // fileId -> object URL
const photoLoads = new Map(); // fileId -> Promise
const photoFailed = new Map(); // fileId -> message
let activeDownloads = 0;
const downloadQueue = [];

function runLimited(task) {
  return new Promise((resolve, reject) => {
    const go = () => {
      activeDownloads++;
      task().then(resolve, reject).finally(() => {
        activeDownloads--;
        downloadQueue.shift()?.();
      });
    };
    if (activeDownloads < 3) go(); else downloadQueue.push(go);
  });
}

function loadPhoto(id) {
  if (photoUrls.has(id)) return Promise.resolve(photoUrls.get(id));
  if (!photoLoads.has(id)) {
    photoLoads.set(id, runLimited(() => drive.download(id))
      .then((blob) => {
        const url = URL.createObjectURL(blob);
        photoUrls.set(id, url);
        photoFailed.delete(id);
        return url;
      })
      .catch((e) => {
        photoFailed.set(id, e.message);
        if (e instanceof AuthRequired) needAuth();
        throw e;
      })
      .finally(() => photoLoads.delete(id)));
  }
  return photoLoads.get(id);
}

function hydrateThumbs(root) {
  root.querySelectorAll('.thumb[data-photo]').forEach((el) => {
    const id = el.dataset.photo;
    if (el.querySelector('img') || photoFailed.has(id)) return;
    loadPhoto(id).then((url) => {
      if (el.isConnected && !el.querySelector('img')) el.innerHTML = `<img src="${esc(url)}" alt="">`;
    }, () => {});
  });
}

// ---------------------------------------------------------------- list

function roomGroups() {
  const rank = new Map(S.roomOrder.map((k, i) => [k, i]));
  const groups = new Map();
  for (const p of S.plants) {
    const k = p.room.trim().toLowerCase();
    if (!groups.has(k)) groups.set(k, []);
    groups.get(k).push(p);
  }
  return [...groups.entries()]
    .sort(([a], [b]) => (a === '') - (b === '') || (rank.get(a) ?? 1e9) - (rank.get(b) ?? 1e9) || a.localeCompare(b))
    .map(([k, list]) => [k ? list[0].room.trim() : 'No room', list]);
}

/** Room names in your order, for the reorder dialog and the room picker. */
const roomNames = () => roomGroups().map(([name, list]) => list[0].room.trim()).filter(Boolean);

function careButtons(p, today) {
  return `
    <button class="btn tonal" type="button" data-action="water">💧 ${p.lastWatered === today ? 'Watered ✓' : 'Watered'}</button>
    <button class="btn outline" type="button" data-action="fert">🌱 ${p.lastFertilized === today ? 'Fertilized ✓' : 'Fertilized'}</button>`;
}

function cardHtml(p, today, showRoom) {
  const id = photoFileId(p);
  const w = waterView(p, today);
  const f = fertView(p, today);
  const selected = S.selected && keyOf(S.selected) === keyOf(p) && S.pane !== 'empty';
  const thumb = id
    ? `<div class="thumb" data-photo="${esc(id)}">${photoUrls.has(id) ? `<img src="${esc(photoUrls.get(id))}" alt="">` : ''}</div>`
    : '';
  return `
    <article class="card${selected ? ' selected' : ''}" data-key="${esc(keyOf(p))}">
      <div class="card-top">
        ${thumb}
        <div class="card-text">
          <h3>${esc(p.name)}</h3>
          ${showRoom && p.room ? `<div class="room">${esc(p.room)}</div>` : ''}
          <div class="status ${w.tone}">💧 ${esc(w.text)}</div>
          <div class="status ${f.tone}">🌱 ${esc(f.text)}</div>
        </div>
      </div>
      <div class="care">${careButtons(p, today)}</div>
    </article>`;
}

function renderList() {
  const today = todayStr();
  const due = S.plants.filter((p) => {
    const w = waterView(p, today);
    return w.tone === 'overdue' || w.text === 'Water due today';
  }).length;
  $('#summary').textContent = S.plants.length ? `${S.plants.length} plants · ${due} need water` : '';
  $('#reorderBtn').hidden = S.sort !== 'room';
  document.querySelectorAll('#sortBar button').forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.sort === S.sort)));

  const list = $('#list');
  if (!S.plants.length) {
    list.innerHTML = S.loading || !configured() || S.authNeeded ? '' : '<div class="empty-list">No plants yet.</div>';
    return;
  }
  let html = '';
  if (S.sort === 'room') {
    for (const [room, plants] of roomGroups()) {
      html += `<div class="room-header">${esc(room)}</div>`;
      html += plants.sort(waterCompare(today)).map((p) => cardHtml(p, today, false)).join('');
    }
  } else {
    const sorted = [...S.plants].sort(S.sort === 'fert' ? fertCompare(today) : waterCompare(today));
    html = sorted.map((p) => cardHtml(p, today, true)).join('');
  }
  list.innerHTML = html;
  hydrateThumbs(list);
}

function renderBanner() {
  const b = $('#banner');
  b.className = 'banner';
  if (!configured()) {
    b.innerHTML = '<span>Connect your Google Sheet to get started.</span><button class="btn primary" type="button" data-banner="settings">Open Settings</button>';
  } else if (S.authNeeded) {
    b.innerHTML = `<span>${auth.everSignedIn ? 'Your Google sign-in expired.' : 'Sign in with Google to load your plants.'}</span>
      <button class="btn primary" type="button" data-banner="signin">${auth.everSignedIn ? 'Reconnect' : 'Sign in with Google'}</button>`;
  } else if (S.error) {
    b.className = 'banner error';
    b.innerHTML = `<span>${esc(S.error)}</span><button class="btn text" type="button" data-banner="retry">Retry</button>`;
  } else if (S.loading && !S.plants.length) {
    b.innerHTML = '<span>Loading your plants…</span>';
  } else {
    b.hidden = true;
    return;
  }
  b.hidden = false;
}

function rerender() {
  renderList();
  renderBanner();
  if (S.pane === 'detail') renderPane();
}

// ---------------------------------------------------------------- sync

function needAuth() {
  S.authNeeded = true;
  renderBanner();
}

function signIn(opts = {}) {
  try {
    auth.signIn({ ...opts, returnState: { pane: S.pane === 'detail' ? 'detail' : 'empty', selected: S.selected } });
  } catch (e) {
    toast(e.message);
  }
}

let refreshing = null;
async function refresh({ silent = false } = {}) {
  if (!repo) { renderBanner(); return; }
  if (!DEMO && !auth.hasValidToken()) { needAuth(); renderList(); return; }
  if (refreshing) return refreshing;
  if (!silent) { S.loading = true; renderBanner(); }
  refreshing = (async () => {
    try {
      const snap = await repo.load();
      S.plants = snap.plants;
      S.columns = snap.columns;
      S.error = null;
      S.authNeeded = false;
    } catch (e) {
      if (e instanceof AuthRequired) S.authNeeded = true;
      else if (!silent || !S.plants.length) S.error = e.message;
    } finally {
      S.loading = false;
      refreshing = null;
      rerender();
    }
  })();
  return refreshing;
}

let pollTimer = null;
function startPolling() {
  stopPolling();
  pollTimer = setInterval(() => {
    if (document.visibilityState === 'visible') refresh({ silent: true });
  }, POLL_MS);
}
function stopPolling() {
  clearInterval(pollTimer);
  pollTimer = null;
}

// ---------------------------------------------------------------- actions

async function markDate(p, kind) {
  const col = kind === 'water' ? S.columns?.lastWatered : S.columns?.lastFertilized;
  const field = kind === 'water' ? 'lastWatered' : 'lastFertilized';
  if (col == null) {
    toast(`No "${kind === 'water' ? 'Last watered' : 'Last fertilized'}" column in the sheet`);
    return;
  }
  const today = todayStr();
  const old = p[field];
  replacePlant(p, { [field]: today });
  rerender();
  try {
    const row = await repo.setDate(p, S.columns, col, today);
    const written = { ...p, [field]: today, row };
    toast(`${shortName(p.name)} ${kind === 'water' ? 'watered' : 'fertilized'} today`, async () => {
      replacePlant(written, { [field]: old });
      rerender();
      try {
        await repo.setDate(written, S.columns, col, old);
      } catch (e) {
        toast(`Undo failed: ${e.message}`);
        refresh({ silent: true });
      }
    });
  } catch (e) {
    replacePlant(p, { [field]: old });
    rerender();
    if (e instanceof AuthRequired) needAuth();
    toast(`Couldn't update the sheet: ${e.message}`);
  }
}

async function setPhoto(p, file) {
  const key = keyOf(p);
  S.photoBusy.add(key);
  S.photoError = null;
  rerender();
  try {
    const jpeg = await prepareJpeg(file);
    const id = await drive.upload(jpeg, p.name);
    photoUrls.set(id, URL.createObjectURL(jpeg));
    const link = DrivePhotos.linkFor(id);
    await repo.setPhoto(p, link);
    const old = photoFileId(p);
    if (old && old !== id) drive.trash(old);
    replacePlant(p, { photo: link });
    toast('Photo saved');
    refresh({ silent: true });
  } catch (e) {
    if (e instanceof AuthRequired) needAuth();
    S.photoError = `Couldn't save the photo: ${e.message}`;
  } finally {
    S.photoBusy.delete(key);
    rerender();
  }
}

async function removePhoto(p) {
  if (!confirm('Remove this photo? It will be cleared from the sheet and moved to your Google Drive trash (recoverable for 30 days).')) return;
  try {
    await repo.setPhoto(p, '');
    const id = photoFileId(p);
    if (id) drive.trash(id);
    replacePlant(p, { photo: '' });
    toast('Photo removed');
  } catch (e) {
    if (e instanceof AuthRequired) needAuth();
    S.photoError = `Couldn't remove the photo: ${e.message}`;
  }
  rerender();
}

// ---------------------------------------------------------------- side pane

function openPane(pane) {
  S.pane = pane;
  if (pane !== 'detail') S.photoError = null;
  renderPane();
  renderList();
}

function closePane() {
  S.pane = 'empty';
  S.photoError = null;
  renderPane();
  renderList();
}

function openPlant(p) {
  S.selected = { row: p.row, name: p.name };
  S.photoError = null;
  openPane('detail');
}

function paneBar(title, { left = 'close', right = '' } = {}) {
  const leftBtn = left === 'back'
    ? '<button class="icon" type="button" data-pane="back" aria-label="Back">‹</button>'
    : '<button class="icon" type="button" data-pane="close" aria-label="Close">✕</button>';
  return `<header class="bar pane-bar">${leftBtn}<h2>${esc(title)}</h2><div class="actions">${right}</div></header>`;
}

function renderPane() {
  const pane = $('#sidePane');
  document.body.classList.toggle('pane-open', S.pane !== 'empty');
  switch (S.pane) {
    case 'detail': return renderDetail(pane);
    case 'edit': return renderForm(pane, 'edit');
    case 'add': return renderForm(pane, 'add');
    case 'settings': return renderSettings(pane);
    default:
      pane.innerHTML = `<div class="empty-pane"><div class="big">🪴</div><div>Select a plant to see its photo and details.</div></div>`;
  }
}

function renderDetail(pane) {
  const p = selectedPlant();
  if (!p) {
    pane.innerHTML = `${paneBar('Plant')}<div class="pane-body"><p class="hint">This plant is no longer in the sheet.</p></div>`;
    return;
  }
  const today = todayStr();
  const id = photoFileId(p);
  const busy = S.photoBusy.has(keyOf(p));
  let photo;
  if (id && photoUrls.has(id)) photo = `<img src="${esc(photoUrls.get(id))}" alt="Photo of ${esc(p.name)}">`;
  else if (id && photoFailed.has(id)) photo = `<div class="placeholder"><div class="big">📷</div><span>Couldn't load the photo: ${esc(photoFailed.get(id))}</span></div>`;
  else if (id) photo = '<div class="spinner"></div>';
  else photo = '<div class="placeholder"><div class="big">📷</div><span>No photo yet</span></div>';

  const w = waterView(p, today);
  const f = fertView(p, today);
  const sched = fertSchedule(p);
  const rows = [
    ['Last watered', formatDate(p.lastWatered)],
    ['Water every', p.waterInterval != null ? `${p.waterInterval} days` : '—'],
    ['Watering', p.waterInstructions || '—'],
    ['Last fertilized', formatDate(p.lastFertilized)],
  ];
  if (sched.interval != null) rows.push(['Fertilize every', `${sched.interval} days${sched.guessed ? ' (estimated from instructions)' : ''}`]);
  if (p.fertInstructions) rows.push(['Fertilizing', p.fertInstructions]);
  rows.push(['Sheet row', String(p.row)]);

  pane.innerHTML = `
    ${paneBar(p.room || 'Plant', { right: '<button class="btn text" type="button" data-pane="edit">Edit</button>' })}
    <div class="pane-body"><div class="pane-inner">
      <div class="photo">${photo}${busy ? '<div class="overlay">Uploading…</div>' : ''}</div>
      <div class="photo-actions">
        <label class="btn outline${busy ? ' disabled' : ''}">📷 ${id ? 'Replace photo' : 'Add photo'}
          <input type="file" accept="image/*" data-photo-input ${busy ? 'disabled' : ''}>
        </label>
        ${id ? `<button class="btn text danger" type="button" data-photo-remove ${busy ? 'disabled' : ''}>Remove</button>` : ''}
      </div>
      ${S.photoError ? `<div class="error-card"><span>${esc(S.photoError)}</span><button class="btn text" type="button" data-photo-dismiss>OK</button></div>` : ''}
      <div class="detail-name">${esc(p.name)}</div>
      <div>
        <div class="status ${w.tone}">💧 ${esc(w.text)}</div>
        <div class="status ${f.tone}">🌱 ${esc(f.text)}</div>
      </div>
      <div class="care">${careButtons(p, today)}</div>
      <dl class="details">${rows.map(([k, v]) => `<dt>${esc(k)}</dt><dd>${esc(v)}</dd>`).join('')}</dl>
      <button class="btn outline wide" type="button" data-pane="add-like">⧉ New plant like this</button>
    </div></div>`;

  if (id && !photoUrls.has(id) && !photoFailed.has(id)) {
    loadPhoto(id).finally(() => {
      const still = selectedPlant();
      if (S.pane === 'detail' && still && photoFileId(still) === id) renderDetail(pane);
    }).catch(() => {});
  }
}

function fieldsFrom(form) {
  const v = (n) => form.elements[n]?.value ?? '';
  const num = (n) => {
    const m = String(v(n)).match(/\d+/);
    return m ? +m[0] : null;
  };
  return {
    name: v('name').trim(),
    room: v('room').trim(),
    lastWatered: v('lastWatered') || null,
    waterInstructions: v('waterInstructions').trim(),
    waterInterval: num('waterInterval'),
    fertInstructions: v('fertInstructions').trim(),
    lastFertilized: v('lastFertilized') || null,
    fertInterval: form.elements.fertInterval ? num('fertInterval') : null,
  };
}

function renderForm(pane, mode) {
  const p = mode === 'edit' ? selectedPlant() : null;
  if (mode === 'edit' && !p) { closePane(); return; }
  const today = todayStr();
  // "New plant like this" starts with that plant's room and care filled in.
  const tpl = mode === 'add' ? S.addTemplate : null;
  S.addTemplate = null;
  const v = p || {
    name: '', room: tpl?.room || '', lastWatered: today,
    waterInstructions: tpl?.waterInstructions || '', waterInterval: tpl?.waterInterval ?? null,
    fertInstructions: tpl?.fertInstructions || '', lastFertilized: null, fertInterval: tpl?.fertInterval ?? null,
  };
  const showFertInterval = S.columns?.fertInterval != null;
  const val = (x) => esc(x ?? '');
  pane.innerHTML = `
    ${paneBar(mode === 'edit' ? 'Edit plant' : 'Add plant', {
      left: mode === 'edit' ? 'back' : 'close',
      right: '<button class="btn primary" type="submit" form="plantForm">Save</button>',
    })}
    <div class="pane-body"><form id="plantForm" class="pane-inner form" novalidate autocomplete="off">
      <label>Plant name<input name="name" value="${val(v.name)}" placeholder="e.g. Monstera" enterkeyhint="${mode === 'add' ? 'search' : 'next'}"></label>
      ${tpl ? `<p class="hint">Room and care copied from ${esc(tpl.name)}. Change anything you like.</p>` : ''}
      <div class="similar" data-similar hidden></div>
      <div class="suggest">${mode === 'add' ? `
        <button class="btn tonal" type="button" data-suggest ${aiKey() ? '' : 'disabled'}>✨ Suggest care with ${aiName()}</button>` : ''}
        <button class="btn outline" type="button" data-copy-care>⧉ Copy care from…</button>${mode === 'add' ? `
        <span class="hint" data-suggest-hint>${aiKey() ? '' : `Add a ${aiName()} API key in Settings to get suggested care values.`}</span>` : ''}
      </div>
      <label>Room<input name="room" list="roomList" value="${val(v.room)}"></label>
      <datalist id="roomList">${roomNames().map((r) => `<option value="${esc(r)}">`).join('')}</datalist>
      <div class="row2">
        <label>Last watered<input type="date" name="lastWatered" max="${today}" value="${val(v.lastWatered)}"></label>
        <label>Water every (days)<input type="number" inputmode="numeric" min="1" name="waterInterval" value="${val(v.waterInterval)}"></label>
      </div>
      <label>Watering instructions<textarea name="waterInstructions" rows="3">${val(v.waterInstructions)}</textarea></label>
      <label>Fertilizer instructions<textarea name="fertInstructions" rows="2">${val(v.fertInstructions)}</textarea></label>
      <div class="row2">
        <label>Last fertilized<input type="date" name="lastFertilized" max="${today}" value="${val(v.lastFertilized)}"></label>
        ${showFertInterval ? `<label>Fertilize every (days)<input type="number" inputmode="numeric" min="1" name="fertInterval" value="${val(v.fertInterval)}"></label>` : '<span></span>'}
      </div>
      <p class="hint error" data-form-error hidden></p>
      <button class="btn primary wide" type="submit">${mode === 'edit' ? 'Save changes' : 'Add to sheet'}</button>
    </form></div>`;

  const form = $('#plantForm', pane);
  const touched = new Set();
  // Copied care counts as typed: AI suggestions won't overwrite it.
  if (tpl) ['waterInstructions', 'waterInterval', 'fertInstructions', 'fertInterval'].forEach((n) => touched.add(n));
  S.formDirty = false;
  form.addEventListener('input', (e) => {
    S.formDirty = true;
    if (e.target.name) touched.add(e.target.name);
  });
  if (mode === 'add') setTimeout(() => form.elements.name.focus(), 50);

  const errorEl = $('[data-form-error]', form);
  const showError = (msg) => { errorEl.textContent = msg; errorEl.hidden = !msg; };

  // Suggestions fill in only the fields you haven't typed in yourself.
  const suggestBtn = $('[data-suggest]', form);
  const hint = $('[data-suggest-hint]', form);
  async function suggest() {
    const name = form.elements.name.value.trim();
    if (!name) { hint.textContent = 'Type the plant’s name first.'; return; }
    suggestBtn.disabled = true;
    suggestBtn.textContent = `Asking ${aiName()}…`;
    hint.textContent = '';
    try {
      const s = await suggestCare(settings, name, form.elements.room.value, S.plants);
      const fill = (field, value) => {
        const el = form.elements[field];
        if (el && value != null && !touched.has(field)) el.value = value;
      };
      fill('waterInstructions', s.waterInstructions);
      fill('waterInterval', s.waterInterval);
      fill('fertInstructions', s.fertInstructions);
      fill('fertInterval', s.fertInterval);
      if (s.name && s.name !== name) {
        hint.innerHTML = `Suggested name: <strong>${esc(s.name)}</strong> <button class="btn text" type="button" data-use-name>Use it</button>`;
        $('[data-use-name]', hint).onclick = () => { form.elements.name.value = s.name; hint.textContent = ''; };
      } else {
        hint.textContent = 'Filled in. Check the values before saving.';
      }
    } catch (e) {
      hint.textContent = e.message;
    } finally {
      suggestBtn.disabled = false;
      suggestBtn.textContent = `✨ Suggest care with ${aiName()}`;
    }
  }
  if (suggestBtn) suggestBtn.onclick = suggest;

  // Copy care from another plant: the picker, and the "Same as your …?" hint while adding.
  const careDiffers = (src, water = true, fert = true) => {
    const differs = (n, value) => {
      const el = form.elements[n];
      return !!el && el.value.trim() !== '' && el.value.trim() !== String(value ?? '').trim();
    };
    return (water && (differs('waterInstructions', src.waterInstructions) || differs('waterInterval', src.waterInterval)))
      || (fert && (differs('fertInstructions', src.fertInstructions) || differs('fertInterval', src.fertInterval)));
  };
  const copyIn = (src, water = true, fert = true) => {
    if (careDiffers(src, water, fert)
      && !confirm(`Replace the care you've already entered with ${shortName(src.name)}'s?`)) return false;
    const set = (n, value) => {
      const el = form.elements[n];
      if (!el) return;
      el.value = value ?? '';
      touched.add(n);
    };
    if (water) { set('waterInstructions', src.waterInstructions); set('waterInterval', src.waterInterval); }
    if (fert) { set('fertInstructions', src.fertInstructions); set('fertInterval', src.fertInterval); }
    S.formDirty = true;
    updateSimilar();
    return true;
  };
  const candidates = () => S.plants.filter((x) => hasCare(x) && (!p || keyOf(x) !== keyOf(p)));
  const copyBtn = $('[data-copy-care]', form);
  copyBtn.disabled = candidates().length === 0;
  copyBtn.onclick = () => openCopyDialog(candidates(), copyIn);

  const similarEl = $('[data-similar]', form);
  const dismissed = new Set();
  function updateSimilar() {
    if (mode !== 'add') return;
    const m = findSimilarPlant(form.elements.name.value, S.plants);
    const water = form.elements.waterInstructions.value.trim();
    const alreadyCopied = m && water !== '' && water === (m.waterInstructions || '').trim() && !careDiffers(m);
    if (!m || dismissed.has(keyOf(m)) || alreadyCopied) { similarEl.hidden = true; return; }
    similarEl.hidden = false;
    similarEl.innerHTML = `<button class="chip" type="button" data-similar-copy>⧉ Same as your ${esc(shortName(m.name))}${m.room ? ` in ${esc(m.room)}` : ''}? Copy its care</button>`
      + '<button class="icon" type="button" data-similar-dismiss aria-label="Dismiss suggestion">✕</button>';
    $('[data-similar-copy]', similarEl).onclick = () => copyIn(m);
    $('[data-similar-dismiss]', similarEl).onclick = () => { dismissed.add(keyOf(m)); updateSimilar(); };
  }
  form.elements.name.addEventListener('input', updateSimilar);
  form.elements.name.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      if (mode === 'add' && aiKey()) suggest(); else form.elements.room.focus();
    }
  });

  let saving = false;
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (saving) return;
    const f = fieldsFrom(form);
    if (!f.name) { showError('Enter the plant’s name.'); return; }
    if (f.lastWatered && f.lastWatered > today) { showError('Last watered can’t be in the future.'); return; }
    if (f.lastFertilized && f.lastFertilized > today) { showError('Last fertilized can’t be in the future.'); return; }
    saving = true;
    showError('');
    pane.querySelectorAll('button[type=submit]').forEach((b) => { b.disabled = true; });
    try {
      if (mode === 'edit') {
        const row = await repo.updatePlant(p, S.columns, f);
        S.selected = { row, name: f.name };
        await refresh({ silent: true });
        toast('Changes saved');
        openPane('detail');
      } else {
        const row = await repo.addPlant(f);
        await refresh({ silent: true });
        toast(`Added ${shortName(f.name)}`);
        S.selected = { row, name: f.name };
        openPane('detail');
      }
    } catch (err) {
      if (err instanceof AuthRequired) needAuth();
      showError(err.message);
      saving = false;
      pane.querySelectorAll('button[type=submit]').forEach((b) => { b.disabled = false; });
    }
  });
}

function renderSettings(pane) {
  const s = settings;
  const signedIn = auth.hasValidToken();
  pane.innerHTML = `
    ${paneBar('Settings', { right: '<button class="btn primary" type="submit" form="settingsForm">Save</button>' })}
    <div class="pane-body"><form id="settingsForm" class="pane-inner form" novalidate autocomplete="off">
      ${DEMO ? '<p class="hint">Demo mode: sample plants, nothing is saved. Open the page without “?demo” to use your sheet.</p>' : ''}
      <div class="section-title">Google Sheet</div>
      <label>Google OAuth client ID (Web application)<input name="clientId" value="${esc(s.clientId)}" placeholder="…apps.googleusercontent.com" autocapitalize="off" spellcheck="false"></label>
      <label>Spreadsheet URL or ID<input name="sheet" value="${esc(s.sheet)}" placeholder="https://docs.google.com/spreadsheets/d/…" autocapitalize="off" spellcheck="false"></label>
      <label>Tab name<input name="tab" value="${esc(s.tab)}"></label>
      <div class="suggest">
        <span class="hint">${signedIn ? 'Signed in to Google.' : auth.everSignedIn ? 'Google sign-in expired.' : 'Not signed in yet.'}</span>
        <button class="btn outline" type="button" data-settings="signin">${signedIn ? 'Sign in again' : 'Sign in with Google'}</button>
        ${auth.everSignedIn ? '<button class="btn text" type="button" data-settings="signout">Sign out</button>' : ''}
      </div>

      <div class="section-title">AI suggestions</div>
      <div class="segmented" role="group" aria-label="AI provider">
        <button type="button" data-provider="claude" aria-pressed="${s.provider === 'claude'}">Claude</button>
        <button type="button" data-provider="gemini" aria-pressed="${s.provider === 'gemini'}">Gemini</button>
      </div>
      <input type="hidden" name="provider" value="${esc(s.provider)}">
      <div data-for="claude" ${s.provider === 'claude' ? '' : 'hidden'}>
        <label>Anthropic API key<input name="anthropicKey" type="password" value="${esc(s.anthropicKey)}" autocapitalize="off" spellcheck="false"></label>
        <p class="hint">Model: ${CLAUDE_MODEL}. Paid per use (about $0.0002 per suggestion).</p>
      </div>
      <div data-for="gemini" ${s.provider === 'gemini' ? '' : 'hidden'}>
        <label>Gemini API key (from Google AI Studio)<input name="geminiKey" type="password" value="${esc(s.geminiKey)}" autocapitalize="off" spellcheck="false"></label>
        <label>Gemini model<input name="geminiModel" value="${esc(s.geminiModel)}" autocapitalize="off" spellcheck="false"></label>
        <p class="hint">Create the key in Google AI Studio. It's free while the key's Google Cloud project has no billing account.</p>
      </div>
      <p class="hint">Used only to suggest care values when adding a plant. Settings and keys are stored in this browser only.</p>

      ${S.columns && S.columns.fertInterval == null ? `
        <div class="section-title">Fertilizer schedule</div>
        <p class="hint">Your sheet has no "Fertilizer interval" column, so schedules are estimated from the instructions text. Add the column to set exact intervals.</p>
        <button class="btn outline" type="button" data-settings="fertcol">Add "Fertilizer interval" column</button>` : ''}
      <button class="btn primary wide" type="submit">Save</button>
    </form></div>`;

  const form = $('#settingsForm', pane);
  form.querySelectorAll('[data-provider]').forEach((b) => {
    b.onclick = () => {
      form.elements.provider.value = b.dataset.provider;
      form.querySelectorAll('[data-provider]').forEach((x) => x.setAttribute('aria-pressed', String(x === b)));
      form.querySelectorAll('[data-for]').forEach((d) => { d.hidden = d.dataset.for !== b.dataset.provider; });
    };
  });

  function save() {
    const v = (n) => form.elements[n].value.trim();
    const sheetChanged = v('sheet') !== settings.sheet || v('tab') !== settings.tab || v('clientId') !== settings.clientId;
    settings = {
      clientId: v('clientId'),
      sheet: v('sheet'),
      tab: v('tab') || 'Plants',
      provider: v('provider'),
      anthropicKey: v('anthropicKey'),
      geminiKey: v('geminiKey'),
      geminiModel: v('geminiModel') || GEMINI_DEFAULT_MODEL,
    };
    localStorage.setItem(SETTINGS_KEY, JSON.stringify(settings));
    if (sheetChanged) {
      localStorage.removeItem('pc.driveFolder');
      S.plants = [];
      S.columns = null;
    }
    connect();
    return sheetChanged;
  }

  form.addEventListener('submit', (e) => {
    e.preventDefault();
    const changed = save();
    toast('Settings saved');
    closePane();
    if (!configured()) { renderBanner(); return; }
    if (!DEMO && !auth.hasValidToken()) { signIn(); return; }
    if (changed || !S.plants.length) refresh();
  });
  form.querySelector('[data-settings="signin"]').onclick = () => {
    save();
    if (DEMO) { toast('Demo mode doesn’t use Google.'); return; }
    signIn({ consent: auth.hasValidToken() });
  };
  const out = form.querySelector('[data-settings="signout"]');
  if (out) out.onclick = () => { auth.signOut(); S.plants = []; S.authNeeded = true; renderSettings(pane); rerender(); };
  const fertCol = form.querySelector('[data-settings="fertcol"]');
  if (fertCol) {
    fertCol.onclick = async () => {
      fertCol.disabled = true;
      try {
        await repo.addFertilizerIntervalColumn(S.columns);
        await refresh({ silent: true });
        toast('Added a "Fertilizer interval" column');
        renderSettings(pane);
      } catch (e) {
        toast(e.message);
        fertCol.disabled = false;
      }
    };
  }
}

// ---------------------------------------------------------------- room order dialog

function openRoomsDialog() {
  const dlg = $('#roomsDialog');
  const order = roomNames();
  const draw = () => {
    dlg.innerHTML = `
      <h2>Reorder rooms</h2>
      ${order.length ? `<div class="room-rows">${order.map((r, i) => `
        <div class="room-row">
          <span>${esc(r)}</span>
          <button class="icon" type="button" data-move="${i}" data-dir="-1" aria-label="Move ${esc(r)} up" ${i === 0 ? 'disabled' : ''}>↑</button>
          <button class="icon" type="button" data-move="${i}" data-dir="1" aria-label="Move ${esc(r)} down" ${i === order.length - 1 ? 'disabled' : ''}>↓</button>
        </div>`).join('')}</div>` : '<p class="hint">No rooms yet. Add a room to a plant first.</p>'}
      <p class="hint">Saved in this browser only.</p>
      <div class="dialog-actions">
        <button class="btn text" type="button" data-rooms="cancel">Cancel</button>
        <button class="btn primary" type="button" data-rooms="save">Save</button>
      </div>`;
  };
  dlg.onclick = (e) => {
    const move = e.target.closest('[data-move]');
    if (move) {
      const i = +move.dataset.move;
      const j = i + +move.dataset.dir;
      [order[i], order[j]] = [order[j], order[i]];
      draw();
      dlg.querySelector(`[data-move="${j}"][data-dir="${move.dataset.dir}"]`)?.focus();
      return;
    }
    const act = e.target.closest('[data-rooms]')?.dataset.rooms;
    if (act === 'save') {
      const keys = order.map((r) => r.trim().toLowerCase());
      S.roomOrder = [...keys, ...S.roomOrder.filter((k) => !keys.includes(k))];
      localStorage.setItem('pc.roomOrder', JSON.stringify(S.roomOrder));
      renderList();
      dlg.close();
    } else if (act === 'cancel') {
      dlg.close();
    }
  };
  draw();
  dlg.showModal();
}

// ---------------------------------------------------------------- copy care dialog

/** Picks a plant to copy care from. onPick(plant, water, fert) returns false to keep the dialog open. */
function openCopyDialog(plants, onPick) {
  const dlg = $('#copyDialog');
  let query = '';
  let water = true;
  let fert = true;
  dlg.innerHTML = `
    <h2>Copy care from</h2>
    <input type="search" class="copy-search" placeholder="Search plants or rooms" aria-label="Search plants or rooms">
    <div class="copy-parts">
      <label><input type="checkbox" data-part="water" checked> Watering</label>
      <label><input type="checkbox" data-part="fert" checked> Fertilizing</label>
    </div>
    <div class="copy-list" data-copy-list></div>
    <div class="dialog-actions"><button class="btn text" type="button" data-copy-cancel>Cancel</button></div>`;
  const list = $('[data-copy-list]', dlg);
  const draw = () => {
    const shown = plants.filter((x) => matchesSearch(x, query))
      .sort((a, b) => (a.room || '').localeCompare(b.room || '', undefined, { sensitivity: 'base' })
        || a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }));
    let lastRoom = null;
    list.innerHTML = shown.map((x) => {
      const head = x.room !== lastRoom ? `<div class="copy-room">${esc(x.room || 'No room')}</div>` : '';
      lastRoom = x.room;
      const id = photoFileId(x);
      const thumb = `<div class="thumb small"${id ? ` data-photo="${esc(id)}"` : ''}>${id && photoUrls.has(id) ? `<img src="${esc(photoUrls.get(id))}" alt="">` : ''}</div>`;
      const fi = fertSchedule(x).interval;
      const parts = [x.waterInterval != null ? `water every ${x.waterInterval} d` : '', fi != null ? `fertilize every ${fi} d` : ''].filter(Boolean).join(' · ');
      return `${head}<button type="button" class="copy-row" data-key="${esc(keyOf(x))}">${thumb}
        <span><span class="copy-name">${esc(x.name)}</span>${parts ? `<span class="hint">${esc(parts[0].toUpperCase() + parts.slice(1))}</span>` : ''}</span></button>`;
    }).join('') || '<p class="hint">No plants match.</p>';
    hydrateThumbs(list);
  };
  $('.copy-search', dlg).addEventListener('input', (e) => { query = e.target.value; draw(); });
  dlg.onchange = (e) => {
    const part = e.target.dataset?.part;
    if (!part) return;
    // At least one half stays ticked.
    if (part === 'water') { if (!e.target.checked && !fert) e.target.checked = true; water = e.target.checked; }
    if (part === 'fert') { if (!e.target.checked && !water) e.target.checked = true; fert = e.target.checked; }
  };
  dlg.onclick = (e) => {
    if (e.target.closest('[data-copy-cancel]')) { dlg.close(); return; }
    const row = e.target.closest('.copy-row');
    if (!row) return;
    const x = plants.find((pl) => keyOf(pl) === row.dataset.key);
    if (x && onPick(x, water, fert) !== false) dlg.close();
  };
  draw();
  dlg.showModal();
}

// ---------------------------------------------------------------- toast

let toastTimer = null;
function toast(text, undo) {
  const el = $('#toast');
  el.innerHTML = `<span>${esc(text)}</span>${undo ? '<button type="button" data-undo>Undo</button>' : ''}`;
  el.hidden = false;
  el.onclick = (e) => {
    if (e.target.closest('[data-undo]')) {
      el.hidden = true;
      undo();
    }
  };
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.hidden = true; }, undo ? 6000 : 3500);
}

// ---------------------------------------------------------------- events

$('#list').addEventListener('click', (e) => {
  const card = e.target.closest('[data-key]');
  if (!card) return;
  const p = findPlant(card.dataset.key);
  if (!p) return;
  const act = e.target.closest('[data-action]')?.dataset.action;
  if (act === 'water') markDate(p, 'water');
  else if (act === 'fert') markDate(p, 'fert');
  else openPlant(p);
});

$('#sidePane').addEventListener('click', (e) => {
  const paneBtn = e.target.closest('[data-pane]')?.dataset.pane;
  if (paneBtn === 'close') {
    if (S.pane === 'edit' || S.pane === 'add') {
      if (S.formDirty && !confirm('Discard your changes?')) return;
    }
    closePane();
    return;
  }
  if (paneBtn === 'back') { openPane('detail'); return; }
  if (paneBtn === 'edit') { openPane('edit'); return; }
  if (paneBtn === 'add-like') {
    const src = selectedPlant();
    if (src) { S.addTemplate = { ...src }; openPane('add'); }
    return;
  }
  const p = selectedPlant();
  if (!p || S.pane !== 'detail') return;
  const act = e.target.closest('[data-action]')?.dataset.action;
  if (act === 'water') markDate(p, 'water');
  else if (act === 'fert') markDate(p, 'fert');
  else if (e.target.closest('[data-photo-remove]')) removePhoto(p);
  else if (e.target.closest('[data-photo-dismiss]')) { S.photoError = null; renderPane(); }
});

$('#sidePane').addEventListener('change', (e) => {
  if (!e.target.matches('[data-photo-input]')) return;
  const file = e.target.files?.[0];
  const p = selectedPlant();
  if (file && p) setPhoto(p, file);
});

$('#backdrop').addEventListener('click', () => {
  // Tapping outside closes the details, but never discards a half-filled form.
  if (S.pane === 'detail' || S.pane === 'settings') closePane();
});

$('#banner').addEventListener('click', (e) => {
  const act = e.target.closest('[data-banner]')?.dataset.banner;
  if (act === 'settings') openPane('settings');
  else if (act === 'signin') signIn();
  else if (act === 'retry') refresh();
});

$('#sortBar').addEventListener('click', (e) => {
  const sort = e.target.closest('[data-sort]')?.dataset.sort;
  if (!sort) return;
  S.sort = sort;
  localStorage.setItem('pc.sort', sort);
  renderList();
  $('#list').scrollTop = 0;
});

$('#refreshBtn').onclick = () => (S.authNeeded && !DEMO ? signIn() : refresh());
$('#settingsBtn').onclick = () => openPane('settings');
$('#addBtn').onclick = () => {
  if (!configured()) { openPane('settings'); return; }
  openPane('add');
};
$('#reorderBtn').onclick = openRoomsDialog;

document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape' && (S.pane === 'detail' || S.pane === 'settings') && !$('#roomsDialog').open) closePane();
});

document.addEventListener('visibilitychange', () => {
  if (document.visibilityState !== 'visible') return;
  // Coming back to the app: reconnect quietly if the hour-long Google token ran out.
  if (!DEMO && configured() && !auth.hasValidToken() && auth.everSignedIn && canTrySilent() && (S.pane === 'empty' || S.pane === 'detail')) {
    signIn({ silent: true });
    return;
  }
  refresh({ silent: true });
});

// ---------------------------------------------------------------- start

function start() {
  connect();
  const back = DEMO ? null : auth.consumeRedirect();
  if (back?.returnState?.selected) {
    S.selected = back.returnState.selected;
    if (back.returnState.pane === 'detail') S.pane = 'detail';
  }
  if (back?.error) {
    S.authNeeded = true;
    localStorage.setItem('pc.silentFail', String(Date.now()));
    // A quiet reconnect that needs you to pick an account or approve access lands here.
    if (!['interaction_required', 'login_required', 'consent_required', 'account_selection_required'].includes(back.error)) {
      toast(back.error === 'access_denied' ? 'Google sign-in was cancelled.' : `Google sign-in failed: ${back.error}`);
    }
  } else if (back) {
    localStorage.removeItem('pc.silentFail');
  }
  if (back && !back.error && !back.scope.includes('drive.file')) {
    toast('Drive access wasn’t allowed, so photos won’t work. Sign in again from Settings to allow it.');
  }

  renderPane();
  renderList();
  renderBanner();

  if (!configured()) {
    openPane('settings');
    return;
  }
  if (DEMO || auth.hasValidToken()) {
    refresh();
  } else if (auth.everSignedIn && !back && canTrySilent()) {
    signIn({ silent: true });
    return;
  } else {
    S.authNeeded = true;
    renderBanner();
  }
  startPolling();
}

start();
