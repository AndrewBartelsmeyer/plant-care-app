// Google sign-in, Sheets and Drive, called straight from the browser.
// Mirrors the Android app's GoogleAuth.kt, SheetsRepository.kt and DrivePhotos.kt.
import { fromSerial, parseTextDate, randomToken } from './util.js';

export class AuthRequired extends Error {
  constructor(message = 'Sign in with Google to continue.') {
    super(message);
    this.name = 'AuthRequired';
  }
}

const SCOPES = [
  'https://www.googleapis.com/auth/spreadsheets',
  // Only files this app creates (the plant photos).
  'https://www.googleapis.com/auth/drive.file',
];

const K = { token: 'pc.token', state: 'pc.oauthState', ret: 'pc.oauthReturn', signedIn: 'pc.signedIn' };

/**
 * Google OAuth for a static web page (the "implicit" flow): the page sends you to Google,
 * and Google sends you back with a one-hour access token in the URL. No server needed.
 */
export class GoogleAuth {
  constructor(getClientId) {
    this.getClientId = getClientId;
  }

  get redirectUri() {
    return location.origin + location.pathname;
  }

  /** Picks up the token after Google sends the browser back. Returns null if this isn't a sign-in return. */
  consumeRedirect() {
    const h = location.hash.startsWith('#') ? location.hash.slice(1) : '';
    if (!/(^|&)(access_token|error)=/.test(h)) return null;
    const p = new URLSearchParams(h);
    history.replaceState(null, '', location.pathname + location.search);
    const expected = localStorage.getItem(K.state);
    localStorage.removeItem(K.state);
    let returnState = null;
    try { returnState = JSON.parse(localStorage.getItem(K.ret) || 'null'); } catch { /* ignore */ }
    localStorage.removeItem(K.ret);
    if (!expected || p.get('state') !== expected) {
      return { error: 'The sign-in response didn’t match. Please try again.', returnState };
    }
    if (p.get('error')) return { error: p.get('error'), returnState };
    const expiresIn = Number(p.get('expires_in') || 3600);
    const scope = p.get('scope') || '';
    localStorage.setItem(K.token, JSON.stringify({
      value: p.get('access_token'), expires: Date.now() + expiresIn * 1000, scope,
    }));
    localStorage.setItem(K.signedIn, '1');
    return { error: null, returnState, scope };
  }

  get stored() {
    try { return JSON.parse(localStorage.getItem(K.token) || 'null'); } catch { return null; }
  }

  hasValidToken() {
    const t = this.stored;
    return !!t && t.expires - 60_000 > Date.now();
  }

  get everSignedIn() {
    return localStorage.getItem(K.signedIn) === '1';
  }

  async accessToken() {
    if (this.hasValidToken()) return this.stored.value;
    throw new AuthRequired('Your Google sign-in expired. Tap Reconnect.');
  }

  expire() {
    localStorage.removeItem(K.token);
  }

  signOut() {
    this.expire();
    localStorage.removeItem(K.signedIn);
  }

  /**
   * Leaves the page for Google's sign-in. `silent` asks Google not to show anything if
   * you've already allowed access; `returnState` is handed back after the round trip.
   */
  signIn({ silent = false, consent = false, returnState = null } = {}) {
    const clientId = (this.getClientId() || '').trim();
    if (!clientId) throw new Error('Add your Google OAuth client ID in Settings first.');
    const state = randomToken();
    localStorage.setItem(K.state, state);
    localStorage.setItem(K.ret, JSON.stringify(returnState));
    const q = new URLSearchParams({
      client_id: clientId,
      redirect_uri: this.redirectUri,
      response_type: 'token',
      scope: SCOPES.join(' '),
      include_granted_scopes: 'true',
      state,
    });
    if (silent) q.set('prompt', 'none');
    else if (consent) q.set('prompt', 'consent');
    location.assign(`https://accounts.google.com/o/oauth2/v2/auth?${q}`);
  }
}

async function googleFetch(auth, url, init = {}) {
  const token = await auth.accessToken();
  let r;
  try {
    r = await fetch(url, { ...init, headers: { ...(init.headers || {}), Authorization: `Bearer ${token}` } });
  } catch {
    throw new Error('Couldn’t reach Google. Check your connection.');
  }
  if (r.status === 401) {
    auth.expire();
    throw new AuthRequired('Your Google sign-in expired. Tap Reconnect.');
  }
  return r;
}

async function errorMessage(r) {
  const text = await r.text();
  try { return JSON.parse(text).error.message; } catch { return text.slice(0, 200); }
}

// ---------------------------------------------------------------- Sheets

/** Finds each field's column by header name, so reordering columns in the sheet is fine. */
export function columnMap(header, rows) {
  const h = header.map((s) => s.trim().toLowerCase());
  const find = (...preds) => {
    for (const p of preds) {
      const i = h.findIndex(p);
      if (i >= 0) return i;
    }
    return null;
  };
  const fert = (s) => s.startsWith('fertiliz') || s.startsWith('fertilis') || s.startsWith('fert ');
  const name = find((s) => s === 'plant', (s) => s === 'name', (s) => s.startsWith('plant'));
  if (name == null) throw new Error('Couldn’t find a "Plant" column in the header row');
  const widest = Math.max(header.length, ...rows.map((r) => r.length));
  return {
    name,
    room: find((s) => s === 'room', (s) => s.includes('room') || s.includes('location')),
    lastWatered: find((s) => s.includes('last water')),
    daysSinceWater: find((s) => s.includes('days since') && s.includes('water')),
    waterInstructions: find((s) => s.includes('water') && s.includes('instruction')),
    waterInterval: find((s) => s.includes('water') && (s.includes('interval') || s.includes('frequency'))),
    fertInstructions: find((s) => fert(s) && s.includes('instruction')),
    lastFertilized: find((s) => s.includes('last fertili')),
    fertInterval: find((s) => fert(s) && (s.includes('interval') || s.includes('frequency'))),
    photo: find((s) => s.startsWith('photo') || s.startsWith('picture') || s === 'image'),
    firstFreeColumn: widest,
  };
}

export function colLetter(index) {
  let n = index + 1;
  let s = '';
  while (n > 0) {
    const rem = (n - 1) % 26;
    s = String.fromCharCode(65 + rem) + s;
    n = Math.floor((n - 1) / 26);
  }
  return s;
}

const cell = (r, i) => (i == null ? null : r[i] ?? null);
const str = (r, i) => (cell(r, i) == null ? '' : String(cell(r, i)));
function int(r, i) {
  const v = cell(r, i);
  if (typeof v === 'number') return Math.trunc(v);
  if (typeof v === 'string') {
    const m = v.match(/\d+/);
    return m ? +m[0] : null;
  }
  return null;
}
function date(r, i) {
  const v = cell(r, i);
  if (typeof v === 'number') return fromSerial(v);
  if (typeof v === 'string' && v.trim()) return parseTextDate(v);
  return null;
}

/** Keeps typed text from being read as a formula. */
function safeText(s) {
  const t = String(s ?? '').trim();
  if (!t) return null;
  return '=+-@'.includes(t[0]) ? `'${t}` : t;
}

export class SheetsRepo {
  constructor(auth, spreadsheetId, sheetName) {
    this.auth = auth;
    this.sheet = sheetName;
    this.base = `https://sheets.googleapis.com/v4/spreadsheets/${encodeURIComponent(spreadsheetId)}`;
  }

  a1(cells) {
    return `'${this.sheet.replace(/'/g, "''")}'!${cells}`;
  }

  async call(url, init) {
    const r = await googleFetch(this.auth, url, init);
    if (r.ok) {
      const text = await r.text();
      return text ? JSON.parse(text) : {};
    }
    const msg = await errorMessage(r);
    if (r.status === 403) throw new Error(`No access to the spreadsheet (${msg})`);
    if (r.status === 404) throw new Error(`Spreadsheet or tab "${this.sheet}" not found (${msg})`);
    throw new Error(`Sheets API error ${r.status}: ${msg}`);
  }

  async load() {
    const q = new URLSearchParams({
      valueRenderOption: 'UNFORMATTED_VALUE', dateTimeRenderOption: 'SERIAL_NUMBER', majorDimension: 'ROWS',
    });
    const body = await this.call(`${this.base}/values/${encodeURIComponent(this.a1('A1:ZZ'))}?${q}`);
    const rows = body.values || [];
    if (!rows.length) throw new Error(`The "${this.sheet}" tab is empty`);
    const header = rows[0].map((v) => (v == null ? '' : String(v)));
    const c = columnMap(header, rows);
    let lastUsedRow = 1;
    const plants = [];
    rows.slice(1).forEach((r, idx) => {
      const row = idx + 2;
      if (r.some((v) => v != null && String(v).trim() !== '')) lastUsedRow = row;
      const name = str(r, c.name).trim();
      if (!name) return;
      plants.push({
        row,
        name,
        room: str(r, c.room).trim(),
        lastWatered: date(r, c.lastWatered),
        waterInstructions: str(r, c.waterInstructions).trim(),
        waterInterval: int(r, c.waterInterval),
        fertInstructions: str(r, c.fertInstructions).trim(),
        lastFertilized: date(r, c.lastFertilized),
        fertInterval: int(r, c.fertInterval),
        photo: str(r, c.photo).trim(),
      });
    });
    return { plants, columns: c, lastUsedRow };
  }

  /** Re-checks the plant's row before writing, in case rows were sorted or inserted in Sheets. */
  async resolveRow(plant, columns) {
    const body = await this.call(`${this.base}/values/${encodeURIComponent(this.a1(`${colLetter(columns.name)}${plant.row}`))}`);
    const current = String(body.values?.[0]?.[0] ?? '').trim();
    if (current === plant.name) return plant.row;
    const match = (await this.load()).plants.find((p) => p.name === plant.name);
    if (!match) throw new Error(`"${plant.name}" is no longer in the sheet. Refresh and try again.`);
    return match.row;
  }

  async writeCell(row, col, value) {
    const range = this.a1(`${colLetter(col)}${row}`);
    await this.call(`${this.base}/values/${encodeURIComponent(range)}?valueInputOption=USER_ENTERED`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ range, majorDimension: 'ROWS', values: [[value]] }),
    });
  }

  async batchUpdate(row, cells) {
    const data = Object.entries(cells).map(([col, v]) => ({
      range: this.a1(`${colLetter(+col)}${row}`), majorDimension: 'ROWS', values: [[v]],
    }));
    if (!data.length) return;
    await this.call(`${this.base}/values:batchUpdate`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ valueInputOption: 'USER_ENTERED', data }),
    });
  }

  async updateCells(plant, columns, cells) {
    const row = await this.resolveRow(plant, columns);
    await this.batchUpdate(row, cells);
    return row;
  }

  /** Sets one date cell (null clears it). Returns the row written. */
  setDate(plant, columns, col, iso) {
    return this.updateCells(plant, columns, { [col]: iso || '' });
  }

  /** Writes only the fields that changed. */
  async updatePlant(plant, columns, f) {
    const c = columns;
    const cells = {};
    const text = (col, before, after) => {
      if (col != null && (before || '').trim() !== (after || '').trim()) cells[col] = safeText(after) ?? '';
    };
    const same = (col, before, after) => {
      if (col != null && (before ?? null) !== (after ?? null)) cells[col] = after == null ? '' : String(after);
    };
    text(c.name, plant.name, f.name);
    text(c.room, plant.room, f.room);
    same(c.lastWatered, plant.lastWatered, f.lastWatered);
    text(c.waterInstructions, plant.waterInstructions, f.waterInstructions);
    same(c.waterInterval, plant.waterInterval, f.waterInterval);
    text(c.fertInstructions, plant.fertInstructions, f.fertInstructions);
    same(c.lastFertilized, plant.lastFertilized, f.lastFertilized);
    same(c.fertInterval, plant.fertInterval, f.fertInterval);
    if (!Object.keys(cells).length) return plant.row;
    return this.updateCells(plant, columns, cells);
  }

  /** Sets the Photo cell ("" clears it), adding a "Photo" column the first time. */
  async setPhoto(plant, link) {
    const columns = (await this.load()).columns;
    let col = columns.photo;
    if (col == null) {
      col = columns.firstFreeColumn;
      await this.writeCell(1, col, 'Photo');
    }
    return this.updateCells(plant, columns, { [col]: link });
  }

  /** Adds a plant in the first empty row, following the sheet's layout. */
  async addPlant(f) {
    const { columns: c, lastUsedRow } = await this.load();
    const row = lastUsedRow + 1;
    const cells = {};
    const put = (col, v) => { if (col != null && v != null && v !== '') cells[col] = v; };
    put(c.name, safeText(f.name));
    put(c.room, safeText(f.room));
    put(c.lastWatered, f.lastWatered);
    if (c.daysSinceWater != null && c.lastWatered != null) {
      put(c.daysSinceWater, `=DAYS(NOW(),${colLetter(c.lastWatered)}${row})`);
    }
    put(c.waterInstructions, safeText(f.waterInstructions));
    put(c.waterInterval, f.waterInterval);
    put(c.fertInstructions, safeText(f.fertInstructions));
    put(c.lastFertilized, f.lastFertilized);
    put(c.fertInterval, f.fertInterval);
    await this.batchUpdate(row, cells);
    return row;
  }

  async addFertilizerIntervalColumn(columns) {
    await this.writeCell(1, columns.firstFreeColumn, 'Fertilizer interval');
  }
}

// ---------------------------------------------------------------- Drive photos

const FOLDER_NAME = 'Plant Care Photos';

/** Photos live in a "Plant Care Photos" folder in Drive; downloads are kept on this device. */
export class DrivePhotos {
  constructor(auth) {
    this.auth = auth;
  }

  static linkFor(id) {
    return `https://drive.google.com/file/d/${id}/view`;
  }

  async call(url, init) {
    let r = await googleFetch(this.auth, url, init);
    if (r.ok) return r;
    const msg = await errorMessage(r);
    if (r.status === 404) localStorage.removeItem('pc.driveFolder');
    if (r.status === 403 && /insufficient/i.test(msg)) {
      throw new Error('Plant Care doesn’t have permission to use Google Drive. Open Settings, tap "Sign in again", and allow Drive access.');
    }
    if (r.status === 403 && /Drive API/i.test(msg)) {
      throw new Error(`The Google Drive API isn’t enabled in your Cloud project (${msg})`);
    }
    throw new Error(`Google Drive error ${r.status}: ${msg}`);
  }

  async folderId() {
    const saved = localStorage.getItem('pc.driveFolder');
    if (saved) return saved;
    const q = new URLSearchParams({
      q: `name = '${FOLDER_NAME}' and mimeType = 'application/vnd.google-apps.folder' and trashed = false`,
      fields: 'files(id)',
      spaces: 'drive',
    });
    const found = await (await this.call(`https://www.googleapis.com/drive/v3/files?${q}`)).json();
    let id = found.files?.[0]?.id;
    if (!id) {
      const created = await this.call('https://www.googleapis.com/drive/v3/files?fields=id', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name: FOLDER_NAME, mimeType: 'application/vnd.google-apps.folder' }),
      });
      id = (await created.json()).id;
    }
    localStorage.setItem('pc.driveFolder', id);
    return id;
  }

  /** Uploads a JPEG blob and returns its Drive file ID. */
  async upload(jpeg, plantName) {
    const parent = await this.folderId();
    const meta = { name: `${plantName.split(' (')[0].trim()} ${new Date().toISOString().slice(0, 10)}.jpg`, mimeType: 'image/jpeg', parents: [parent] };
    const boundary = `plantcare${Date.now()}`;
    const body = new Blob([
      `--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${JSON.stringify(meta)}\r\n`,
      `--${boundary}\r\nContent-Type: image/jpeg\r\n\r\n`,
      jpeg,
      `\r\n--${boundary}--`,
    ]);
    const r = await this.call('https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id', {
      method: 'POST',
      headers: { 'Content-Type': `multipart/related; boundary=${boundary}` },
      body,
    });
    const { id } = await r.json();
    await cachePut(id, jpeg);
    return id;
  }

  /** The photo as a Blob, from this device's cache when possible. */
  async download(id) {
    const cached = await cacheGet(id);
    if (cached) return cached;
    const r = await this.call(`https://www.googleapis.com/drive/v3/files/${encodeURIComponent(id)}?alt=media`);
    const blob = await r.blob();
    await cachePut(id, blob);
    return blob;
  }

  /** Moves a replaced photo to the Drive trash (recoverable for 30 days). */
  async trash(id) {
    try {
      await this.call(`https://www.googleapis.com/drive/v3/files/${encodeURIComponent(id)}`, {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ trashed: true }),
      });
    } catch { /* not worth bothering you about */ }
    await cacheDelete(id);
  }
}

// Photo cache on this device (Cache Storage; falls back to memory only).
const CACHE = 'plant-photos-v1';
const cacheKey = (id) => new Request(`photo-cache/${encodeURIComponent(id)}`);
async function cacheGet(id) {
  if (!('caches' in window)) return null;
  const r = await (await caches.open(CACHE)).match(cacheKey(id));
  return r ? r.blob() : null;
}
async function cachePut(id, blob) {
  if (!('caches' in window)) return;
  await (await caches.open(CACHE)).put(cacheKey(id), new Response(blob, { headers: { 'Content-Type': 'image/jpeg' } }));
}
async function cacheDelete(id) {
  if (!('caches' in window)) return;
  await (await caches.open(CACHE)).delete(cacheKey(id));
}

/** Shrinks a photo to at most 1600px and re-encodes it as JPEG (this also drops location data). */
export async function prepareJpeg(file) {
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    img.src = url;
    try {
      await img.decode();
    } catch {
      throw new Error('Couldn’t read that image.');
    }
    const scale = Math.min(1, 1600 / Math.max(img.naturalWidth, img.naturalHeight));
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(img.naturalWidth * scale);
    canvas.height = Math.round(img.naturalHeight * scale);
    canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise((res) => canvas.toBlob(res, 'image/jpeg', 0.85));
    if (!blob) throw new Error('Couldn’t prepare the photo.');
    return blob;
  } finally {
    URL.revokeObjectURL(url);
  }
}
