// Care suggestions for a new plant, from Claude or Gemini. Same prompt as the Android app.

const SYSTEM = `You help maintain a houseplant care spreadsheet. Given a plant's common or botanical
name, return care values for an indoor specimen as a single JSON object and nothing else:
{
  "name": string,                 // tidy display name; add the botanical name in parentheses if known, e.g. "Snake plant (Dracaena trifasciata)"
  "waterInstructions": string,    // one or two short sentences: when to water, how much (oz or tbsp for the pot size typical of that plant), seasonal notes
  "waterIntervalDays": integer,   // typical days between waterings indoors
  "fertilizerInstructions": string, // short: how often, what kind/strength, which seasons
  "fertilizerIntervalDays": integer // days between feedings during the growing season, or null if it shouldn't be fertilized
}
Match the tone and length of the examples. If the name is ambiguous, assume the most
common houseplant by that name.`;

function userPrompt(name, room, examples) {
  const lines = ['Here are some plants already in my care spreadsheet, as examples of the style I use:'];
  for (const p of examples) {
    lines.push(JSON.stringify({
      name: p.name,
      waterInstructions: p.waterInstructions,
      waterIntervalDays: p.waterInterval,
      fertilizerInstructions: p.fertInstructions,
      fertilizerIntervalDays: p.fertInterval,
    }));
  }
  lines.push('');
  lines.push(`New plant: "${name}"${room.trim() ? ` (it will live in: ${room})` : ''}`);
  lines.push('Reply with the JSON object for this plant.');
  return lines.join('\n');
}

function parse(text, provider) {
  const start = text.indexOf('{');
  const end = text.lastIndexOf('}');
  const bad = `${provider}'s reply wasn't in the expected format.`;
  if (start < 0 || end <= start) throw new Error(bad);
  let o;
  try { o = JSON.parse(text.slice(start, end + 1)); } catch { throw new Error(bad); }
  const s = (k) => (typeof o[k] === 'string' && o[k].trim() && o[k].trim() !== 'null' ? o[k].trim() : null);
  const n = (k) => (typeof o[k] === 'number' && Number.isFinite(o[k]) ? Math.trunc(o[k]) : null);
  return {
    name: s('name'),
    waterInstructions: s('waterInstructions'),
    waterInterval: n('waterIntervalDays'),
    fertInstructions: s('fertilizerInstructions'),
    fertInterval: n('fertilizerIntervalDays'),
  };
}

/** A few complete rows from your sheet, so suggestions match your style. */
export function pickExamples(plants) {
  return plants
    .filter((p) => p.waterInstructions && p.waterInterval != null)
    .sort((a, b) => (b.fertInstructions ? 1 : 0) - (a.fertInstructions ? 1 : 0))
    .slice(0, 4);
}

export const CLAUDE_MODEL = 'claude-haiku-5-5';
export const GEMINI_DEFAULT_MODEL = 'gemini-flash-latest';

export async function suggestCare(settings, name, room, plants) {
  const examples = pickExamples(plants);
  return settings.provider === 'gemini'
    ? gemini(settings.geminiKey, settings.geminiModel || GEMINI_DEFAULT_MODEL, name, room, examples)
    : claude(settings.anthropicKey, name, room, examples);
}

async function claude(key, name, room, examples) {
  let r;
  try {
    r = await fetch('https://api.anthropic.com/v1/messages', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'x-api-key': key.trim(),
        'anthropic-version': '2023-06-01',
        // Allows calling the API from a web page; the key never leaves this device otherwise.
        'anthropic-dangerous-direct-browser-access': 'true',
      },
      body: JSON.stringify({
        model: CLAUDE_MODEL,
        max_tokens: 1024,
        // Low effort keeps the response quick; this is a simple lookup.
        output_config: { effort: 'low' },
        system: SYSTEM,
        messages: [{ role: 'user', content: userPrompt(name, room, examples) }],
      }),
    });
  } catch {
    throw new Error('Couldn’t reach Claude. Check your connection.');
  }
  const text = await r.text();
  let body = null;
  try { body = JSON.parse(text); } catch { /* not JSON */ }
  if (!r.ok) {
    const msg = body?.error?.message || text.slice(0, 200);
    if (r.status === 401) throw new Error('Anthropic API key was rejected. Check it in Settings.');
    if (r.status === 429) throw new Error('Claude is rate-limiting requests; try again in a minute.');
    if (r.status === 529 || r.status >= 500) throw new Error('Claude is busy right now; try again shortly.');
    throw new Error(`Claude API error ${r.status}: ${msg}`);
  }
  if (body.stop_reason === 'refusal') throw new Error('Claude declined to answer for this plant.');
  const reply = (body.content || []).filter((b) => b.type === 'text').map((b) => b.text).join('');
  return parse(reply, 'Claude');
}

export const GEMINI_FALLBACK_MODEL = 'gemini-flash-lite-latest';
const sleep = (ms) => new Promise((res) => setTimeout(res, ms));

async function gemini(key, model, name, room, examples) {
  const payload = JSON.stringify({
    systemInstruction: { parts: [{ text: SYSTEM }] },
    contents: [{ role: 'user', parts: [{ text: userPrompt(name, room, examples) }] }],
    generationConfig: { responseMimeType: 'application/json' },
  });
  // Google's free models are sometimes overloaded (503). Retry a couple of times,
  // then try the lighter Flash-Lite model before giving up.
  const chosen = model.trim();
  const models = [chosen, GEMINI_FALLBACK_MODEL].filter((m, i, all) => all.indexOf(m) === i);
  for (const m of models) {
    for (let attempt = 0; attempt < 3; attempt++) {
      let r;
      try {
        r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(m)}:generateContent`, {
          method: 'POST',
          headers: { 'content-type': 'application/json', 'x-goog-api-key': key.trim() },
          body: payload,
        });
      } catch {
        throw new Error('Couldn’t reach Gemini. Check your connection.');
      }
      if (r.status === 503 || r.status === 500) {
        if (attempt < 2) await sleep(1000 + attempt * 2000);
        continue;
      }
      // The fallback model name may not exist; just report that Gemini is busy.
      if (r.status === 404 && m !== chosen) break;
      return geminiResult(r, m);
    }
  }
  throw new Error('Gemini is busy right now (Google’s servers are overloaded). Try again in a minute, or switch to Claude in Settings.');
}

async function geminiResult(r, model) {
  const text = await r.text();
  let body = null;
  try { body = JSON.parse(text); } catch { /* not JSON */ }
  if (!r.ok) {
    const msg = body?.error?.message || '';
    if (r.status === 429) throw new Error('Gemini’s free-tier limit was reached; try again later.');
    if (r.status === 404) throw new Error(`Gemini model "${model}" wasn't found. Check the model name in Settings.`);
    if (/API key not valid|API_KEY_INVALID/i.test(msg)) throw new Error('Gemini API key was rejected. Check it in Settings.');
    if (r.status === 401) throw new Error('Gemini didn\u2019t accept the key yet. New keys can take a minute to start working.');
    if (r.status === 403) throw new Error(`Gemini refused the request: ${msg} (check the key's restrictions in Google Cloud)`);
    throw new Error(`Gemini API error ${r.status}: ${msg || text.slice(0, 200)}`);
  }
  const candidate = body.candidates?.[0];
  if (!candidate) {
    throw new Error(body.promptFeedback?.blockReason ? 'Gemini declined to answer for this plant.' : 'Gemini returned no answer.');
  }
  const reply = (candidate.content?.parts || []).filter((p) => !p.thought).map((p) => p.text || '').join('');
  if (!reply.trim() && candidate.finishReason === 'SAFETY') throw new Error('Gemini declined to answer for this plant.');
  return parse(reply, 'Gemini');
}
