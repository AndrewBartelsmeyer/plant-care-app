// Small helpers shared by the rest of the app. Dates are plain "YYYY-MM-DD" strings.

export const $ = (sel, root = document) => root.querySelector(sel);

/** Escapes text for use inside HTML (element content and quoted attributes). */
export function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
}

const pad = (n) => String(n).padStart(2, '0');

/** Today's date on this device, as YYYY-MM-DD. */
export function todayStr() {
  const d = new Date();
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

/** Whole days since 1970-01-01 for a YYYY-MM-DD date. */
export function dayNum(iso) {
  const [y, m, d] = iso.split('-').map(Number);
  return Math.round(Date.UTC(y, m - 1, d) / 864e5);
}

export function isoFromDayNum(n) {
  const d = new Date(n * 864e5);
  return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())}`;
}

/** Days from date a to date b (positive when b is later). */
export const daysBetween = (a, b) => dayNum(b) - dayNum(a);

/** Google Sheets stores dates as days since 1899-12-30. */
const SHEETS_EPOCH = dayNum('1899-12-30');
export const fromSerial = (v) => isoFromDayNum(SHEETS_EPOCH + Math.floor(v));

/** Reads dates typed as text: M/d/yy, M/d/yyyy, yyyy-MM-dd, M-d-yyyy. */
export function parseTextDate(s) {
  const t = String(s).trim();
  let m;
  if ((m = t.match(/^(\d{4})-(\d{1,2})-(\d{1,2})$/))) return validDate(+m[1], +m[2], +m[3]);
  if ((m = t.match(/^(\d{1,2})[/-](\d{1,2})[/-](\d{2}|\d{4})$/))) {
    const y = m[3].length === 2 ? 2000 + +m[3] : +m[3];
    return validDate(y, +m[1], +m[2]);
  }
  return null;
}

function validDate(y, m, d) {
  if (m < 1 || m > 12 || d < 1 || d > 31) return null;
  const iso = `${y}-${pad(m)}-${pad(d)}`;
  return isoFromDayNum(dayNum(iso)) === iso ? iso : null;
}

/** "Dec 16, 2026" */
export function formatDate(iso) {
  if (!iso) return '—';
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d)).toLocaleDateString('en-US', {
    month: 'short', day: 'numeric', year: 'numeric', timeZone: 'UTC',
  });
}

export const days = (n) => (n === 1 ? '1 day' : `${n} days`);

/** "Aloe (Aloe vera)" -> "Aloe" */
export const shortName = (name) => name.split(' (')[0].trim() || name;

/** Accepts a bare spreadsheet ID or a full docs.google.com URL. */
export function extractSpreadsheetId(input) {
  const t = String(input || '').trim();
  const m = t.match(/\/spreadsheets\/d\/([a-zA-Z0-9_-]+)/);
  return m ? m[1] : t;
}

export function randomToken() {
  const a = new Uint8Array(16);
  crypto.getRandomValues(a);
  return Array.from(a, (b) => b.toString(16).padStart(2, '0')).join('');
}
