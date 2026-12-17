// Demo mode (open the page with ?demo): sample plants kept in memory, no Google account.
// Used to try the layout; nothing is saved.
import { isoFromDayNum, dayNum, todayStr } from './util.js';

const ago = (n) => isoFromDayNum(dayNum(todayStr()) - n);

const SAMPLE = [
  ['Emerald Queen Fern (Nephrolepis obliterata)', 'Basement office', 8, 'Water every 7-10 days, keep soil moist. 16-20 oz per watering.', 7, 'Monthly', 120],
  ['Bromeliad Guzmania', 'Guest bath', 3, 'Fill center cup with water when completely dry (~weekly). Only water soil when dry.', 10, 'Monthly only in spring & summer when not blooming', 170],
  ['Wax plant vine (Hoya carnosa)', 'Kitchen', 9, 'Water every 2-3 weeks, let dry out between watering. Less water in winter.', 21, 'Monthly during spring & summer only', 80],
  ['Corn plant (Dracaena fragrans)', 'Living room', 9, "Keep soil moist but not soggy. Give ~32 oz per watering.", 28, 'Monthly during spring & summer only', 80],
  ['Aloe', 'Master bath', 14, 'Water every 2-3 weeks, let dry out between watering. 24-32 oz at a time.', 12, 'Every 1-2 months in spring & summer only', 120],
  ['Snake plant (Dracaena trifasciata)', 'Living room', 20, 'Water every 2-4 weeks; let soil dry completely.', 21, 'Every 2 months, half-strength', 40],
  ['Pothos (Epipremnum aureum)', 'Kitchen', 6, 'Water when top inch is dry, about weekly. 12 oz.', 7, 'Monthly', 31],
  ['Peace lily (Spathiphyllum)', 'Basement office', 1, 'Water when leaves begin to droop slightly; ~16 oz.', 6, 'Every 6 weeks', null],
];

let plants = SAMPLE.map(([name, room, w, wi, wint, fi, f], i) => ({
  row: i + 2, name, room, lastWatered: ago(w), waterInstructions: wi, waterInterval: wint,
  fertInstructions: fi, lastFertilized: f == null ? null : ago(f), fertInterval: null,
  photo: i % 3 === 2 ? '' : `https://drive.google.com/file/d/demo-photo-${i}xxxxxx/view`,
}));

const columns = {
  name: 0, room: 1, lastWatered: 2, daysSinceWater: 3, waterInstructions: 4, waterInterval: 5,
  fertInstructions: 6, lastFertilized: 7, fertInterval: null, photo: 8, firstFreeColumn: 9,
};

const pause = (ms) => new Promise((r) => setTimeout(r, ms));

function find(p) {
  const i = plants.findIndex((x) => x.name === p.name);
  if (i < 0) throw new Error(`"${p.name}" is no longer in the sheet.`);
  return i;
}

export class DemoRepo {
  async load() {
    await pause(150);
    return { plants: plants.map((p) => ({ ...p })), columns: { ...columns }, lastUsedRow: plants.length + 1 };
  }
  async setDate(p, cols, col, iso) {
    await pause(200);
    const field = col === columns.lastWatered ? 'lastWatered' : 'lastFertilized';
    plants[find(p)][field] = iso;
    return p.row;
  }
  async updatePlant(p, cols, f) {
    await pause(200);
    const i = find(p);
    plants[i] = { ...plants[i], ...f };
    return p.row;
  }
  async setPhoto(p, link) {
    await pause(200);
    plants[find(p)].photo = link;
    return p.row;
  }
  async addPlant(f) {
    await pause(200);
    const row = plants.length + 2;
    plants.push({ row, photo: '', ...f });
    return row;
  }
  async addFertilizerIntervalColumn() {
    columns.fertInterval = columns.firstFreeColumn++;
  }
}

const HUES = [140, 95, 170, 30, 200, 120, 60, 10];

export class DemoDrive {
  async upload(blob) {
    await pause(400);
    const id = `demo-upload-${Date.now()}`;
    this[id] = blob;
    return id;
  }
  async download(id) {
    if (this[id]) return this[id];
    await pause(300);
    // A simple generated picture so thumbnails have something to show.
    const n = parseInt(id.replace(/\D/g, '') || '0', 10);
    const c = document.createElement('canvas');
    c.width = 480;
    c.height = 360;
    const g = c.getContext('2d');
    const hue = HUES[n % HUES.length];
    const grad = g.createLinearGradient(0, 0, 480, 360);
    grad.addColorStop(0, `hsl(${hue} 45% 75%)`);
    grad.addColorStop(1, `hsl(${hue + 30} 50% 35%)`);
    g.fillStyle = grad;
    g.fillRect(0, 0, 480, 360);
    g.fillStyle = `hsl(${hue} 55% 28%)`;
    g.beginPath();
    g.ellipse(240, 200, 70, 140, 0.5, 0, Math.PI * 2);
    g.fill();
    return new Promise((res) => c.toBlob(res, 'image/jpeg', 0.8));
  }
  async trash() {}
}
