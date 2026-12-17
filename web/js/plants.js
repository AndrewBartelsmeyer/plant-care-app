// Watering and fertilizer rules — the same as the Android app's Plant.kt.
import { daysBetween, days } from './util.js';

/**
 * A plant is a plain object:
 * { row, name, room, lastWatered, waterInstructions, waterInterval,
 *   fertInstructions, lastFertilized, fertInterval, photo }
 * Dates are "YYYY-MM-DD" or null; intervals are whole days or null.
 */

export const keyOf = (p) => `${p.row}:${p.name}`;

/** Drive file ID from the Photo column's link, or null. */
export function photoFileId(p) {
  const m = /(?:\/d\/|[?&]id=)([A-Za-z0-9_-]{10,})/.exec(p.photo || '');
  return m ? m[1] : null;
}

/** Days past due for watering: positive = overdue, 0 = today, negative = not yet. */
export function waterOverdue(p, today) {
  if (!p.lastWatered || p.waterInterval == null) return null;
  return daysBetween(p.lastWatered, today) - p.waterInterval;
}

const MONTHS = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec'];

function guessInterval(text) {
  if (!text.trim()) return null;
  let m;
  if ((m = /every\s+(\d+)(?:\s*-\s*\d+)?\s+week/.exec(text))) return +m[1] * 7;
  if ((m = /every\s+(\d+)(?:\s*-\s*\d+)?\s+month/.exec(text))) return +m[1] * 30;
  if (text.includes('biweekly') || text.includes('every other week')) return 14;
  if (text.includes('weekly')) return 7;
  if (text.includes('monthly') || text.includes('every month')) return 30;
  if (text.includes('once in spring') || text.includes('twice a year')) return 90;
  if (text.includes('quarterly')) return 90;
  if (text.includes('yearly') || text.includes('annually') || text.includes('once a year')) return 365;
  return null;
}

/** Months (1–12) when the plant should be fed, or null for all year. */
function guessSeason(text) {
  const re = /\b([a-z]{3})[a-z]*\s*(?:-|–|to|through)\s*([a-z]{3})[a-z]*\b/g;
  let m;
  while ((m = re.exec(text))) {
    const a = MONTHS.indexOf(m[1]);
    const b = MONTHS.indexOf(m[2]);
    if (a >= 0 && b >= 0) {
      const set = new Set();
      for (let i = a; ; i = (i + 1) % 12) {
        set.add(i + 1);
        if (i === b) break;
      }
      return set;
    }
  }
  const spring = text.includes('spring');
  const summer = text.includes('summer');
  const fall = text.includes('fall') || text.includes('autumn');
  if (!spring && !summer && !fall) return null;
  const set = new Set();
  if (spring) [3, 4, 5].forEach((x) => set.add(x));
  if (summer) [6, 7, 8].forEach((x) => set.add(x));
  if (fall) [9, 10, 11].forEach((x) => set.add(x));
  // "spring & summer" -> growing season runs through early fall
  if (spring && summer && !fall) set.add(9);
  return set;
}

export function fertSchedule(p) {
  const text = (p.fertInstructions || '').toLowerCase();
  const guessed = p.fertInterval == null ? guessInterval(text) : null;
  return {
    interval: p.fertInterval ?? guessed,
    guessed: p.fertInterval == null && guessed != null,
    months: guessSeason(text),
  };
}

/** Fertilizer status; `score` is used for the "Fertilizer" sort (higher = needs it more). */
export function fertStatus(p, today) {
  const s = fertSchedule(p);
  if (s.interval == null && !p.lastFertilized) return { kind: 'none', score: -20000 };
  if (s.months && !s.months.has(+today.slice(5, 7))) return { kind: 'off', score: -10000 };
  if (!p.lastFertilized) return { kind: 'never', score: 10000 };
  const since = daysBetween(p.lastFertilized, today);
  if (s.interval == null) return { kind: 'nointerval', since, score: since - 30 };
  const overdue = since - s.interval;
  return { kind: 'scheduled', overdue, guessed: s.guessed, score: overdue };
}

/** { text, tone } where tone is overdue | soon | fine | muted. */
export function waterView(p, today) {
  const overdue = waterOverdue(p, today);
  if (!p.lastWatered) return { text: 'Never watered', tone: 'overdue' };
  if (overdue == null) return { text: `Watered ${days(daysBetween(p.lastWatered, today))} ago (no interval set)`, tone: 'muted' };
  if (overdue > 0) return { text: `Water: ${days(overdue)} overdue`, tone: 'overdue' };
  if (overdue === 0) return { text: 'Water due today', tone: 'soon' };
  if (overdue === -1) return { text: 'Water due tomorrow', tone: 'soon' };
  return { text: `Water in ${days(-overdue)}`, tone: 'fine' };
}

export function fertView(p, today) {
  const s = fertStatus(p, today);
  switch (s.kind) {
    case 'none': return { text: 'No fertilizer schedule', tone: 'muted' };
    case 'off': return { text: 'Fertilizer: off-season', tone: 'muted' };
    case 'never': return { text: 'Never fertilized', tone: 'soon' };
    case 'nointerval': return { text: `Fertilized ${days(s.since)} ago`, tone: 'muted' };
    default: {
      const est = s.guessed ? ' (est.)' : '';
      if (s.overdue > 0) return { text: `Fertilize: ${days(s.overdue)} overdue${est}`, tone: 'overdue' };
      if (s.overdue === 0) return { text: `Fertilize today${est}`, tone: 'soon' };
      return { text: `Fertilize in ${days(-s.overdue)}${est}`, tone: 'fine' };
    }
  }
}

const byName = (a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase());

/** Most overdue first; plants with no schedule go last. */
export function waterCompare(today) {
  return (a, b) => {
    const av = waterOverdue(a, today);
    const bv = waterOverdue(b, today);
    if (av == null && bv == null) return byName(a, b);
    if (av == null) return 1;
    if (bv == null) return -1;
    return bv - av || byName(a, b);
  };
}

export function fertCompare(today) {
  return (a, b) => fertStatus(b, today).score - fertStatus(a, today).score || byName(a, b);
}

// ---------------------------------------------------------------- copying care

const words = (s) => String(s || '').toLowerCase().split(/[^\p{L}\p{N}]+/u).filter(Boolean);
// Too common to say two plants are alike ("Snake plant", "Corn plant").
const NAME_STOP = new Set(['plant', 'plants']);
const nameWords = (s) => words(s).filter((w) => !NAME_STOP.has(w));

export const hasCare = (p) => !!(p.waterInstructions || p.waterInterval != null || p.fertInstructions || p.fertInterval != null);

/** Words of a plant's name and room, for the copy-care search box. */
export const matchesSearch = (p, query) => {
  const w = words(`${p.name} ${p.room}`);
  return words(query).every((t) => w.some((x) => x.startsWith(t)));
};

/**
 * An existing plant whose name contains every word typed so far ("pothos" matches
 * "Golden Pothos (Epipremnum aureum)"). Prefers the closest match; null if nothing fits.
 */
export function findSimilarPlant(name, plants) {
  const typed = nameWords(name);
  if (typed.join('').length < 3) return null;
  let best = null;
  let bestLen = Infinity;
  for (const p of plants) {
    if (!hasCare(p)) continue;
    const w = nameWords(p.name);
    const base = nameWords(p.name.split('(')[0]);
    // "pothos" matches "Pothos (Epipremnum aureum)", and "golden pothos" matches "Pothos".
    const typedInName = typed.every((t) => w.some((x) => x === t || (t.length >= 4 && x.startsWith(t))));
    const nameInTyped = base.length > 0 && base.join('').length >= 3 && base.every((b) => typed.includes(b));
    if (!typedInName && !nameInTyped) continue;
    // Closest first: the fewest words that differ between what was typed and the plant's common name.
    const len = typed.filter((t) => !base.includes(t)).length + base.filter((b) => !typed.includes(b)).length;
    if (len < bestLen) { best = p; bestLen = len; }
  }
  return best;
}
