// Explox shared-account server — Node.js, MongoDB Atlas persistence.
//
// REWRITTEN after a real incident: the first version stored EVERYTHING (every player's
// account, land, shops, stocks) as ONE shared MongoDB document, replaced wholesale on every
// save. Two saves close together — a real player's client autosaving while unrelated test
// traffic was hitting the server — raced, and the loser's write silently vanished, wiping a
// real account. This version gives every player their OWN document (one Mongo write only ever
// touches that one player), and shared world state (land/shops/stocks/territories) uses
// targeted per-key atomic updates instead of whole-document replacement, so two people editing
// two different plots/shops/territories can never stomp on each other either.
const http = require('http');
const url = require('url');
const { MongoClient, ObjectId } = require('mongodb');

const PORT = process.env.PORT || 4501;
const MONGODB_URI = process.env.MONGODB_URI;
const MONGODB_DB = process.env.MONGODB_DB || 'explox';

if (!MONGODB_URI) {
  console.error('Missing MONGODB_URI environment variable — set it in Render (or your host) to your Atlas connection string.');
  process.exit(1);
}

let usersCol, worldCol, animatorCol, exgunUsersCol, contactCol;

// ─── PER-PLAYER ACCOUNT DATA — one Mongo document per username, _id = the username itself.
// Every read/write here only ever touches that one document, never anyone else's. ──────────
async function getUserDoc(name) { return await usersCol.findOne({ _id: name }); }
async function listUsers() {
  const docs = await usersCol.find({}, { projection: { _id: 1, 'data.sip': 1, signupAt: 1, lastPlayedAt: 1 } }).toArray();
  return docs.map(d => ({
    name: d._id,
    sip: (d.data && d.data.sip !== undefined) ? d.data.sip : 0,
    // User's own ask: "how many people are there in the game this week" — real signup/last-played
    // timestamps (added below, both at /api/signup and the upsert-on-save path) so the client can
    // compute a real "new this week"/"active this week" stat instead of just a running total.
    // Older accounts predate this field entirely — null, not a fabricated date, so the client can
    // tell "we don't know" apart from "signed up a long time ago".
    signupAt: d.signupAt || null,
    lastPlayedAt: d.lastPlayedAt || null,
  }));
}

// ─── SHARED WORLD STATE — land/shops/territories are each their own small document, updated
// with a targeted $set on just the one key that changed (one lot, one shop, one territory) —
// never a full-document replace, so concurrent edits to DIFFERENT keys can't collide. ───────
async function getWorldValue(id, fallback) {
  const doc = await worldCol.findOne({ _id: id });
  return doc ? doc.value : fallback;
}

// ─── BOSSES — never actually implemented server-side before (the client's syncBosses()/
// fightBoss() online paths were hitting a 404 the whole time). Each boss gets its own key in
// a shared 'bosses' world document (same atomic-per-key pattern as land/shops), so hits on
// different bosses can never collide. A defeated boss respawns on its own after 10 minutes —
// checked lazily on the next read/write (same "catch up whenever someone asks" style as the
// stocks tick above) rather than a server-side timer, since Render's free tier can sleep.
const BOSS_RESPAWN_SEC = 600;
function reviveIfDue(b, now) {
  if (!b.alive && b.respawnAt && now >= b.respawnAt) {
    b.alive = true;
    b.maxHp = Math.round((b.baseMaxHp || b.maxHp) * (1 + (b.level || 0) * 0.2));
    b.hp = b.maxHp;
  }
  return b;
}
async function getBosses() {
  const doc = await worldCol.findOne({ _id: 'bosses' });
  const bosses = (doc && doc.value) || {};
  const now = nowSec();
  let changed = false;
  Object.keys(bosses).forEach(name => {
    const before = bosses[name].alive;
    reviveIfDue(bosses[name], now);
    if (bosses[name].alive !== before) changed = true;
  });
  if (changed) await worldCol.updateOne({ _id: 'bosses' }, { $set: { value: bosses } }, { upsert: true });
  return bosses;
}
async function hitBoss(name, baseMaxHp, damage) {
  const now = nowSec();
  // Make sure the boss key exists before anyone tries to $inc into it (first hit ever).
  await worldCol.updateOne(
    { _id: 'bosses', [`value.${name}`]: { $exists: false } },
    { $set: { [`value.${name}`]: { hp: baseMaxHp, maxHp: baseMaxHp, baseMaxHp, alive: true, level: 0, defeats: 0, respawnAt: 0 } } },
    { upsert: true }
  );
  // Revive-if-due is a plain overwrite (not a delta), so it's safe to run unguarded even if a
  // few concurrent requests all do it at once — they just write the same values.
  const preDoc = await worldCol.findOne({ _id: 'bosses' });
  const pre = preDoc && preDoc.value && preDoc.value[name];
  if (pre && !pre.alive && pre.respawnAt && now >= pre.respawnAt) {
    const revivedMaxHp = Math.round((pre.baseMaxHp || pre.maxHp) * (1 + (pre.level || 0) * 0.2));
    await worldCol.updateOne({ _id: 'bosses' }, { $set: {
      [`value.${name}.alive`]: true, [`value.${name}.maxHp`]: revivedMaxHp, [`value.${name}.hp`]: revivedMaxHp
    } });
  }
  // Real bug fixed here: this used to be a findOne-then-updateOne read-modify-write, so two hits
  // landing close together (fast swings, plus a buddy/kid companion attacking on their own timer)
  // could both read the same HP before either write committed — the second write would silently
  // clobber the first, losing that hit entirely. Swapped for an atomic $inc so every hit that
  // reaches the server actually lands, no matter how many arrive at once.
  const hitRes = await worldCol.findOneAndUpdate(
    { _id: 'bosses', [`value.${name}.alive`]: true },
    { $inc: { [`value.${name}.hp`]: -damage } },
    { returnDocument: 'after' }
  );
  const hitDoc = hitRes && (hitRes.value || hitRes);
  let b = hitDoc && hitDoc.value && hitDoc.value[name];
  if (!b) {
    // Wasn't alive at the moment this hit landed (someone else's concurrent hit just defeated
    // it) — just report its current state, no damage to apply.
    const cur = await worldCol.findOne({ _id: 'bosses' });
    return { ...cur.value[name], justDefeated: false };
  }
  let justDefeated = false;
  if (b.hp <= 0) {
    // Guarded so that if several concurrent hits all cross zero, only the first one to match
    // (alive still true) actually flips it to defeated — the rest fail the filter and no-op.
    const defeatRes = await worldCol.findOneAndUpdate(
      { _id: 'bosses', [`value.${name}.alive`]: true, [`value.${name}.hp`]: { $lte: 0 } },
      { $set: { [`value.${name}.alive`]: false, [`value.${name}.respawnAt`]: now + BOSS_RESPAWN_SEC },
        $inc: { [`value.${name}.defeats`]: 1, [`value.${name}.level`]: 1 } },
      { returnDocument: 'after' }
    );
    const defeatDoc = defeatRes && (defeatRes.value || defeatRes);
    const defeated = defeatDoc && defeatDoc.value && defeatDoc.value[name];
    if (defeated) { justDefeated = true; b = defeated; }
  }
  return { ...b, justDefeated };
}

// ─── LEADERBOARD — for the Records tab: "who has the most" across every real account, not
// just your own personal peak. Same field names saveCurrentUser() in game.js writes into each
// user's `data` document. Scale here is tiny (a handful of real accounts), so a plain scan on
// every request is fine — no caching, same tradeoff listUsers() above already makes. ──────────
const LEADERBOARD_STATS = [
  { key: 'peakSip',              extract: d => Math.max(d.peakSip || 0, d.sip || 0) },
  { key: 'peakElite',            extract: d => Math.max(d.peakElite || 0, d.eliteCoins || 0) },
  { key: 'eliteLevel',           extract: d => d.eliteLevel || 0 },
  { key: 'totalBossesDefeated',  extract: d => d.totalBossesDefeated || 0 },
  { key: 'totalQuestsCompleted', extract: d => d.totalQuestsCompleted || 0 },
  { key: 'totalContractsCompleted', extract: d => d.totalContractsCompleted || 0 },
  { key: 'playTimeSeconds',      extract: d => d.playTimeSeconds || 0 },
  { key: 'ownedWeapons',         extract: d => (d.ownedWeapons || []).length },
  { key: 'lifetimeRobotKills',   extract: d => d.lifetimeRobotKills || 0 },
  { key: 'lifetimeRogueKills',   extract: d => d.lifetimeRogueKills || 0 },
  { key: 'lifetimeWarHits',      extract: d => d.lifetimeWarHits || 0 },
  { key: 'killerDefeats',        extract: d => d.killerDefeats || 0 },
  { key: 'ffaKills',             extract: d => d.ffaKills || 0 },
  { key: 'ownedCars',            extract: d => (d.ownedCars || []).length },
  { key: 'ownedComputers',       extract: d => (d.ownedComputers || []).length },
  { key: 'ownedFurniture',       extract: d => (d.ownedFurniture || []).length },
  { key: 'ownedSkins',           extract: d => (d.ownedSkins || []).length },
  { key: 'ownedArmor',           extract: d => (d.ownedArmor || []).length },
  { key: 'ownedItems',           extract: d => (d.ownedItems || []).length },
  { key: 'friends',              extract: d => (d.friends || []).length },
  { key: 'children',             extract: d => (d.children || []).length },
  { key: 'ownedStaff',           extract: d => (d.ownedStaff || []).length },
  { key: 'myUploads',            extract: d => (d.myUploads || []).length },
  { key: 'mySubscribers',        extract: d => d.mySubscribers || 0 },
  { key: 'ownedLand',            extract: d => (d.ownedLand || []).length },
  { key: 'buildings',            extract: d => Object.values(d.plotBuildings || {}).reduce((s, arr) => s + (arr ? arr.length : 0), 0) },
  { key: 'storeSalesCount',      extract: d => d.storeSalesCount || 0 },
  { key: 'installedApps',        extract: d => (d.installedApps || []).length },
];
async function getLeaderboard() {
  const docs = await usersCol.find({}, { projection: { _id: 1, data: 1 } }).toArray();
  const result = {};
  LEADERBOARD_STATS.forEach(stat => {
    let best = null;
    for (const doc of docs) {
      const value = stat.extract(doc.data || {});
      if (value > 0 && (!best || value > best.value)) best = { holder: doc._id, value };
    }
    result[stat.key] = best || { holder: null, value: 0 };
  });
  return result;
}

// ─── REAL-MONEY PAYMENTS — Stripe. Every price is looked up SERVER-SIDE from the tables below
// (never trusted from the client), so nobody can tamper with what they're charged. One-time
// purchases (currency bundles, item unlocks, the VIP discount) use Checkout in 'payment' mode;
// vehicle rentals use 'subscription' mode, billed weekly until cancelled — cancel anytime and it
// just stops renewing, no separate "end rental" call needed. Grants land in a SEPARATE
// `entitlements` field on the user document, never inside `data` — `data` gets wholesale-
// replaced by the client's normal save (POST /api/user/:name), so writing a grant directly into
// `data` would risk a save landing moments later and silently overwriting it, the exact race
// this codebase already got burned by once (see the file-header comment). `entitlements` is
// server/webhook-owned only; the client only ever reads it, it never writes it back wholesale.
const Stripe = require('stripe');
const STRIPE_SECRET_KEY = process.env.STRIPE_SECRET_KEY;
const STRIPE_WEBHOOK_SECRET = process.env.STRIPE_WEBHOOK_SECRET;
const stripe = STRIPE_SECRET_KEY ? new Stripe(STRIPE_SECRET_KEY) : null;

// One-time purchases — prices mirror CURRENCY_SHOP_PACKAGES (game-alignment.js) exactly; keep
// the two in sync if a price ever changes there. sip/elite credit directly (per the user's own
// rule documented alongside that catalog: real money in, currency in the wallet immediately —
// never routed through the Earnings-tab collectible-delay system real gameplay rewards use).
const ONE_TIME_PRODUCTS = {
  sip100:       { cents: 500,  name: '100 S.I.P.',         grant: { sip: 100 } },
  sip500:       { cents: 800,  name: '500 S.I.P.',         grant: { sip: 500 } },
  sip1000:      { cents: 1000, name: '1,000 S.I.P.',       grant: { sip: 1000 } },
  sip5000:      { cents: 1500, name: '5,000 S.I.P.',       grant: { sip: 5000 } },
  sip10000:     { cents: 2000, name: '10,000 S.I.P.',      grant: { sip: 10000 } },
  sip25000:     { cents: 2100, name: '25,000 S.I.P.',      grant: { sip: 25000 } },
  sip50000:     { cents: 2200, name: '50,000 S.I.P.',      grant: { sip: 50000 } },
  sip100000:    { cents: 2500, name: '100,000 S.I.P.',     grant: { sip: 100000 } },
  sip1000000:   { cents: 3500, name: '1,000,000 S.I.P.',   grant: { sip: 1000000 } },
  elite100:     { cents: 500,  name: '100 Elite Coins',    grant: { elite: 100 } },
  elite500:     { cents: 800,  name: '500 Elite Coins',    grant: { elite: 500 } },
  elite1000:    { cents: 1000, name: '1,000 Elite Coins',  grant: { elite: 1000 } },
  elite5000:    { cents: 1500, name: '5,000 Elite Coins',  grant: { elite: 5000 } },
  elite25000:   { cents: 2000, name: '25,000 Elite Coins', grant: { elite: 25000 } },
  elite50000:   { cents: 2500, name: '50,000 Elite Coins', grant: { elite: 50000 } },
  elite100000:  { cents: 3500, name: '100,000 Elite Coins',grant: { elite: 100000 } },
  elite1000000: { cents: 4500, name: '1,000,000 Elite Coins', grant: { elite: 1000000 } },
  starter:      { cents: 800,  name: 'Starter Pack',       grant: { sip: 1000, elite: 100 } },
  vip:          { cents: 2500, name: 'VIP Package',        grant: { sip: 100000, elite: 5000 } },
  vip_discount: { cents: 500,  name: 'VIP Discount',       grant: { discountPct: 20 } },
  mega:         { cents: 6000, name: 'Mega Bundle',        grant: { sip: 2000000, elite: 2000000 } },
  super_tank:       { cents: 1000, name: 'Super Tank',       grant: { item: 'super_tank' } },
  super_armor:      { cents: 1000, name: 'Super Armor',      grant: { item: 'super_armor' } },
  super_jet:        { cents: 1500, name: 'Super Jet',        grant: { item: 'super_jet' } },
  super_motorcycle: { cents: 800,  name: 'Super Motorcycle', grant: { item: 'super_motorcycle' } },
  future_jet:       { cents: 199,  name: 'Future Jet',       grant: { item: 'future_jet' } },
  super_package:    { cents: 3500, name: 'Super Package',    grant: { sip: 10000, elite: 1000, items: ['super_tank','super_jet','super_motorcycle'] } },
  // Christmas LIMITED packs (fixed items, nothing random). Only sold Dec 1 - Jan 6, see isXmasSeason() below.
  xmas_weapons:     { cents: 600,  name: 'Christmas Weapon Pack (limited)', grant: { items: ['xmas_gingerclub','xmas_candysword','xmas_snowdagger','xmas_iciclespear','xmas_nuthammer','xmas_reindeeraxe','xmas_sackmace','xmas_frostblaster'] } },
  xmas_armor:       { cents: 500,  name: 'Christmas Armor Set (limited)',  grant: { items: ['xmas_elfarmor','xmas_snowmanarmor','xmas_reindeerarmor','xmas_santaarmor','xmas_frozenarmor'] } },
  xmas_all:         { cents: 900,  name: 'Christmas MEGA Pack (limited)',  grant: { sip: 25000, elite: 100, items: ['xmas_gingerclub','xmas_candysword','xmas_snowdagger','xmas_iciclespear','xmas_nuthammer','xmas_reindeeraxe','xmas_sackmace','xmas_frostblaster', 'xmas_elfarmor','xmas_snowmanarmor','xmas_reindeerarmor','xmas_santaarmor','xmas_frozenarmor'] } },
};

// Mirrors game-admin.js's own ADMIN_ACCOUNTS exactly (case-insensitive compare, same reasoning:
// the real account is stored capitalized). Used ONLY to gate /api/checkout/create-custom-session
// below — every other endpoint in this file already just trusts whatever name the client sends
// (this whole server has no real login-session/token system), but that endpoint mints a Stripe
// session for an ARBITRARY amount, so without this check anyone who found the URL could hit it
// directly and check out for $0.01 while asking to be granted any sip/elite amount they typed in.
// Christmas packs are only for sale from Dec 1 to Jan 6.
function isXmasSeason() { const d = new Date(); return d.getUTCMonth() === 11 || (d.getUTCMonth() === 0 && d.getUTCDate() <= 6); }
const ADMIN_ACCOUNTS = ['cubby explosion', 'gurnaldst'];
function isAdminName(name) { return ADMIN_ACCOUNTS.includes(String(name || '').trim().toLowerCase()); }

// The admin NAMES above are public (they ship in the game's own client code), so a name check on
// its own can't tell a real admin from anyone typing that name into a hand-made request. The
// custom-session endpoint therefore ALSO needs a shared secret that only exists as a server
// environment variable (ADMIN_CHECKOUT_SECRET, set in the host's dashboard — never in the repo or
// the client bundle). Fails CLOSED: with no secret configured, the endpoint refuses everyone.
const ADMIN_CHECKOUT_SECRET = process.env.ADMIN_CHECKOUT_SECRET || '';
function isAdminRequest(b) {
  if (!ADMIN_CHECKOUT_SECRET || !isAdminName(b.adminName) || typeof b.adminSecret !== 'string') return false;
  const crypto = require('crypto');
  const a = Buffer.from(b.adminSecret), s = Buffer.from(ADMIN_CHECKOUT_SECRET);
  return a.length === s.length && crypto.timingSafeEqual(a, s);
}

// Weekly rentals — new alongside the one-time unlocks above: cheaper, temporary access to the
// same vehicles, billed weekly until cancelled. "Active" just means "this subscription is
// currently live", tracked via subscriptionId + updated by the webhook below when it's created
// or cancelled — no hand-rolled expiry timer to keep in sync with Stripe's own billing clock.
const RENTAL_PRODUCTS = {
  rent_super_tank:       { cents: 300, name: 'Super Tank (weekly rental)',       vehicle: 'super_tank' },
  rent_super_jet:        { cents: 400, name: 'Super Jet (weekly rental)',        vehicle: 'super_jet' },
  rent_super_motorcycle: { cents: 250, name: 'Super Motorcycle (weekly rental)', vehicle: 'super_motorcycle' },
  rent_future_jet:       { cents: 350, name: 'Future Jet (weekly rental)',       vehicle: 'future_jet' },
};

async function getEntitlements(name) {
  const doc = await usersCol.findOne({ _id: name }, { projection: { entitlements: 1 } });
  return (doc && doc.entitlements) || { pendingGrants: [], unlockedItems: [], discountPct: 0, rentals: {} };
}
async function applyOneTimeGrant(name, grant) {
  const update = { $push: { 'entitlements.pendingGrants': { sip: grant.sip || 0, elite: grant.elite || 0, ts: Date.now(), claimed: false } } };
  if (grant.discountPct) update.$set = { 'entitlements.discountPct': grant.discountPct };
  const items = grant.items || (grant.item ? [grant.item] : []);
  if (items.length) update.$addToSet = { 'entitlements.unlockedItems': { $each: items } };
  await usersCol.updateOne({ _id: name }, update, { upsert: true });
}
async function setRentalActive(name, vehicle, subscriptionId, active) {
  await usersCol.updateOne(
    { _id: name },
    { $set: { [`entitlements.rentals.${vehicle}`]: { active, subscriptionId } } },
    { upsert: true }
  );
}
function readRawBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', c => chunks.push(c));
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

// ─── STOCKS — same lazy "catch up on request" tick as before, now read-modify-write against
// its own small document instead of the old shared blob. ────────────────────────────────────
const STOCK_SYMBOLS = ['CUBY', 'EXPL', 'ROBO', 'SNAK', 'CARZ', 'GAME'];
const STOCK_START_PRICES = { CUBY: 100, EXPL: 250, ROBO: 50, SNAK: 20, CARZ: 400, GAME: 150 };
const STOCK_TICK_SECONDS = 8;
function nowSec() { return Math.floor(Date.now() / 1000); }
async function getCurrentStockPrices() {
  let stocks = await getWorldValue('stocks', null);
  if (!stocks) {
    stocks = { lastTick: nowSec(), prices: { ...STOCK_START_PRICES } };
    await worldCol.updateOne({ _id: 'stocks' }, { $set: { value: stocks } }, { upsert: true });
    return stocks.prices;
  }
  const ticks = Math.floor((nowSec() - stocks.lastTick) / STOCK_TICK_SECONDS);
  if (ticks > 0) {
    STOCK_SYMBOLS.forEach(sym => {
      let p = stocks.prices[sym];
      for (let i = 0; i < ticks; i++) {
        const pctChange = (Math.floor(Math.random() * 601) - 300) / 10000; // -3% to +3%
        p = p * (1 + pctChange);
      }
      stocks.prices[sym] = Math.max(0.5, Math.round(p * 100) / 100);
    });
    stocks.lastTick += ticks * STOCK_TICK_SECONDS;
    await worldCol.updateOne({ _id: 'stocks' }, { $set: { value: stocks } }, { upsert: true });
  }
  return stocks.prices;
}

// ─── IN-MEMORY, EPHEMERAL STATE — presence/minigame/mailbox/events all work the same way: no
// business being persisted to disk/DB, entries just expire on their own after a short timeout
// so there's never a separate "leave"/"end" call needed. Fine to keep in-memory: nothing here
// is real player progress, so a restart losing it (or two processes disagreeing briefly) costs
// nothing — unlike account data, which is why THAT moved to per-user documents above. ────────
const presence = {};       // name -> {..., lastSeen}
const PRESENCE_TIMEOUT_SEC = 8;
// Exgun's own presence table — deliberately separate from `presence` above (different game,
// different account namespace) and keyed the same way, but filtered by mapId on read since a
// player only ever needs to see the ~dozen other people on their OWN one of the 100 maps, not
// everyone online across all of them.
const exgunPresence = {};  // name -> {..., mapId, lastSeen}
const EXGUN_PRESENCE_TIMEOUT_SEC = 8;
// ─── CUBBY OS FRIEND ROOMS — ephemeral, in memory: friends type the same room code and share a chat, a whiteboard and one small game state.
// Rooms vanish after 30 idle minutes. Chat goes through the same safety filter + rate limit as the other chats.
const osRooms = {};
const OS_ROOM_IDLE_MS = 30 * 60 * 1000;
const minigameState = {};  // name -> {game, data, lastSeen}
const MINIGAME_TIMEOUT_SEC = 8;
const mailbox = {};        // name -> [{type, from, data}]
let currentEvent = null;   // {type, startedBy, startedAt, endsAt, data}

// ─── CHAT — user's own ask: messages shouldn't disappear for everyone just because Render's
// free instance spun down from inactivity and restarted. Originally an in-memory array like the
// ephemeral state above, but that meant a routine restart silently wiped the whole conversation
// out from under every player, which reads as "messages disappearing" with no obvious cause.
// Persisted the same way land/shops/stocks are (worldCol, one shared document), so it survives
// restarts exactly like real account data does — the ONLY thing that resets it now is the
// CHAT_HISTORY_MAX cap below trimming the oldest messages, never a server restart.
const CHAT_HISTORY_MAX = 100; // caps storage growth on a long-running server; old messages just fall off the end
const CHAT_TEXT_MAX = 10000; // user's own ask — raised from 200
// ─── CHAT SAFETY — the same filter the game's client uses (explox/modules/game-safety.js), enforced HERE too so a modified client can't skip it.
// Masks swearing / slurs, e-mail addresses, phone numbers and links. A filter is a safety net, never a guarantee. Needs a server restart to take effect.
const CHAT_BAD_STEMS = ['fuck', 'shit', 'bitch', 'asshole', 'cunt', 'dick', 'pussy', 'whore', 'slut', 'bastard', 'nigg', 'fagg', 'faggot', 'retard', 'rape', 'rapist', 'nazi', 'porn', 'sex', 'nude', 'nudes', 'kys', 'cock', 'penis', 'vagina', 'boob', 'tits'];
const CHAT_LEET = { '@': 'a', '4': 'a', '0': 'o', '1': 'i', '!': 'i', '3': 'e', '$': 's', '5': 's', '7': 't', '+': 't', '8': 'b' };
function chatPlain(s) {
  let o = ''; s = String(s).toLowerCase();
  for (const c of s) o += CHAT_LEET[c] !== undefined ? CHAT_LEET[c] : c;
  return o.replace(/[^a-z]/g, '').replace(/(.)\1{2,}/g, '$1$1');
}
function chatIsBad(token) {
  const p = chatPlain(token); if (p.length < 3) return false;
  const q = p.replace(/(.)\1+/g, '$1');
  return CHAT_BAD_STEMS.some(st => st.length <= 4
    ? (q === st || q === st + 's' || q === st + 'ing' || q === st + 'ed' || q === st + 'er' || q === st + 'y')
    : q.indexOf(st) !== -1);
}
function cleanChatText(text) {
  let t = String(text == null ? '' : text);
  t = t.replace(/[\w.+-]+@[\w-]+\.[\w.-]+/g, '[hidden]');
  t = t.replace(/(https?:\/\/|www\.)\S+/gi, '[link hidden]');
  t = t.replace(/\b[\w-]+\.(com|net|org|io|gg|me|tv|co|xyz|app|ly|to|us|uk)\b\S*/gi, '[link hidden]');
  t = t.replace(/\+?\d[\d\s().-]{6,}\d/g, '[hidden]');
  t = t.split(/(\s+)/).map(tok => (/\S/.test(tok) && chatIsBad(tok)) ? tok.replace(/[^\s]/g, '*') : tok).join('');
  t = t.replace(/\b(?:[a-z][\s.\-_*]+){2,}[a-z]\b/gi, m => chatIsBad(m.replace(/[\s.\-_*]/g, '')) ? m.replace(/[^\s]/g, '*') : m);
  return t;
}
const chatSentAt = {};   // from -> [timestamps] (in memory, like the chat itself)
function chatRateOk(from) {
  const now = Date.now(), list = (chatSentAt[from] || []).filter(t => now - t < 15000);
  if ((list.length && now - list[list.length - 1] < 1000) || list.length >= 8) { chatSentAt[from] = list; return false; }
  list.push(now); chatSentAt[from] = list;
  if (Object.keys(chatSentAt).length > 2000) for (const k of Object.keys(chatSentAt)) { if (!chatSentAt[k].length || now - chatSentAt[k][chatSentAt[k].length - 1] > 60000) delete chatSentAt[k]; }
  return true;
}
async function addChatMessage(from, text) {
  const msg = { from, text: String(text).slice(0, CHAT_TEXT_MAX), ts: Date.now() };
  // $push + $slice is one atomic operation — keeps only the last CHAT_HISTORY_MAX messages with
  // no separate read-modify-write step, so two messages landing at the same instant can't race.
  await worldCol.updateOne(
    { _id: 'chat' },
    { $push: { value: { $each: [msg], $slice: -CHAT_HISTORY_MAX } } },
    { upsert: true }
  );
}
async function getChatMessages(sinceTs) {
  const doc = await worldCol.findOne({ _id: 'chat' });
  return ((doc && doc.value) || []).filter(m => m.ts > sinceTs);
}

function pruneStale(obj, timeoutSec) {
  const now = nowSec();
  Object.keys(obj).forEach(k => { if (now - obj[k].lastSeen > timeoutSec) delete obj[k]; });
}

function sendJson(res, obj, status) {
  const json = JSON.stringify(obj);
  res.writeHead(status || 200, {
    'Content-Type': 'application/json',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET,POST,DELETE,OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type',
  });
  res.end(json);
}

// ── CONTACT INBOX (the owner's website: messages + photos from visitors) ─────────────────────────
// Visitors can only SEND (POST /api/contact). Nobody can read anything except the owner, who unlocks the inbox with the secret
// CONTACT_OWNER_KEY (set it in the host's environment variables — never in the repo). Reading/deleting uses POST so the key
// never appears in a URL or a log line. Photos arrive as small base64 images (the website shrinks them first) and are validated here.
const CONTACT_OWNER_KEY = process.env.CONTACT_OWNER_KEY || '';
const contactHits = {};   // ip -> [timestamps]
const contactPubCache = { t: 0, list: [] };   // the public wall is cached for 15 seconds
function contactBody(req, maxBytes) {
  return new Promise((resolve) => {
    let size = 0, chunks = [], dead = false;
    req.on('data', c => { size += c.length; if (size > maxBytes) { dead = true; resolve(null); req.destroy(); } else chunks.push(c); });
    req.on('end', () => { if (dead) return; try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8'))); } catch (e) { resolve(null); } });
    req.on('error', () => resolve(null));
  });
}
function contactOwnerOk(key) {
  if (!CONTACT_OWNER_KEY || typeof key !== 'string') return false;
  const a = Buffer.from(key), s = Buffer.from(CONTACT_OWNER_KEY);
  return a.length === s.length && require('crypto').timingSafeEqual(a, s);
}
function contactRateOk(req) {
  const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();
  const now = Date.now(), list = (contactHits[ip] || []).filter(t => now - t < 3600000);
  if (list.length >= 6) { contactHits[ip] = list; return false; }
  list.push(now); contactHits[ip] = list;
  if (Object.keys(contactHits).length > 5000) Object.keys(contactHits).forEach(k => { if (!contactHits[k].some(t => now - t < 3600000)) delete contactHits[k]; });
  return true;
}
const CONTACT_PHOTO_RE = /^data:image\/(jpeg|png|webp|gif);base64,[A-Za-z0-9+/=]+$/;

// ── EXWORLD BOSS state (shared HP, resets 90 seconds after he is defeated) ──
const BOSS_MAX = 100000000; const bossHits = {}; let bossCol = null, bossDmgCol = null;
async function bossState() {
  let d = await bossCol.findOne({ _id: 'cubby' });
  if (!d) { try { await bossCol.insertOne({ _id: 'cubby', hp: BOSS_MAX, kills: 0 }); } catch (e) { } d = await bossCol.findOne({ _id: 'cubby' }); }
  if (d.hp <= 0 && Date.now() - (d.downAt || 0) > 90000) { await bossCol.updateOne({ _id: 'cubby' }, { $set: { hp: BOSS_MAX } }); await bossDmgCol.deleteMany({}); d.hp = BOSS_MAX; }
  const top = await bossDmgCol.find({}).sort({ dmg: -1 }).limit(5).toArray();
  return { ok: true, hp: Math.max(0, d.hp), max: BOSS_MAX, kills: d.kills || 0, top: top.map(t => ({ name: t.name, dmg: t.dmg })) };
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let chunks = '';
    req.on('data', c => { chunks += c; });
    req.on('end', () => {
      if (!chunks.trim()) return resolve(null);
      try { resolve(JSON.parse(chunks)); } catch (e) { resolve(null); }
    });
    req.on('error', reject);
  });
}

// ─── SUIN PICTURES (DALL·E) — the OpenAI key lives ONLY in this server's environment (OPENAI_API_KEY),
// never in a web page. Every prompt is checked by OpenAI's moderation first, kid-safe wording is added,
// and there are per-visitor and per-day limits so the bill cannot run away. ───────────────────────────
const suinImgByIp = {};            // ip -> [timestamps]
let suinImgDay = { d: '', n: 0 };  // global daily counter
const SUIN_IMG_PER_HOUR = +process.env.SUIN_IMAGE_PER_HOUR || 6;
const SUIN_IMG_PER_DAY = +process.env.SUIN_IMAGE_DAILY_MAX || 40;
const SUIN_FREE_BAD = /\b(sex\w*|nude\w*|naked|porn\w*|erotic\w*|genital\w*|penis|vagina|breasts?|nipples?|intercourse|rape\w*|gore|gory|bloody|blood|kill\w*|murder\w*|corpses?|slaughter\w*|tortur\w*|suicid\w*|massacre\w*|cocaine|heroin|marijuana|cannabis|drugs?|alcohol\w*|drunk|nazi\w*|fetish|bdsm|strip\w*|lingerie|bikini|topless|explicit|nsfw|abuse\w*|terroris\w*|bomb\w*|shooting|guns?|rifles?|weapons?|hitler|swastika|gambl\w*|casino|hate|racist\w*)\b/i;
async function suinOpenAI(path, body, ms) {
  const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), ms || 60000);
  try {
    const r = await fetch('https://api.openai.com/v1/' + path, { method: 'POST', headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + process.env.OPENAI_API_KEY }, body: JSON.stringify(body), signal: ctl.signal });
    const d = await r.json().catch(() => ({}));
    return { ok: r.ok, status: r.status, data: d };
  } finally { clearTimeout(t); }
}

// ─── SUIN → CHATGPT: Suin forwards a question to OpenAI's chat model and shows the answer. The key stays here
// (OPENAI_API_KEY); the question AND the answer both go through OpenAI's moderation; short, kid-safe replies only. ──────
const suinChatByIp = {}; let suinChatDay = { d: '', n: 0 };
const SUIN_CHAT_PER_HOUR = +process.env.SUIN_CHAT_PER_HOUR || 20;
const SUIN_CHAT_PER_DAY = +process.env.SUIN_CHAT_DAILY_MAX || 300;
const SUIN_SYSTEM = "You are Suin, a friendly, honest chatbot used by kids and families on the Cubby Explosion website. Keep answers short (under 120 words), simple and kind. Be accurate; if you are not sure, say so. Never give instructions for hacking, stealing, weapons, drugs, self-harm or anything dangerous, never produce adult content, and never ask for passwords or personal details. If someone seems upset or in danger, be caring and tell them to talk to a trusted grown-up. Do not claim to be a person.";
async function suinFlagged(text) {
  const m = await suinOpenAI('moderations', { model: 'omni-moderation-latest', input: text }, 15000);
  if (!m.ok) return null;
  return !!(m.data && m.data.results && m.data.results[0] && m.data.results[0].flagged);
}

const exworldStore = { getStore: (id, fb) => getWorldValue(id, fb), setStore: (id, v) => worldCol.updateOne({ _id: id }, { $set: { value: v } }, { upsert: true }) };
// Exworld can use its own Stripe key (EXWORLD_STRIPE_KEY, for example a test key) while the rest of the server keeps STRIPE_SECRET_KEY. Without it, Exworld uses the normal key.
const exworldStripeOwn = process.env.EXWORLD_STRIPE_KEY ? new Stripe(process.env.EXWORLD_STRIPE_KEY) : null;
const exworldPay = require('./exworld-pay')({ sendJson, getStripe: () => exworldStripeOwn || stripe, ...exworldStore });   // Exworld shop (Stripe Checkout, keys come from the environment)
// Exworld ad reward: a one-time code worth 100 S.I.P., redeemed into any Explox account by name (see exworld-sip.js)
const exworldSip = require('./exworld-sip')({ sendJson, ...exworldStore,
  userByName: async (name) => { const n = String(name || '').trim(); if (!n) return null; const d = await usersCol.findOne({ _id: n }, { projection: { _id: 1 }, collation: { locale: 'en', strength: 2 } }); return d ? d._id : null; },
  grant: (name, sip) => applyOneTimeGrant(name, { sip }) });
// Merch orders with a name printed on them, $5 per letter (see exworld-merch.js)
const exworldMerch = require('./exworld-merch')({ sendJson, getStripe: () => exworldStripeOwn || stripe, ...exworldStore });
// Print Lab chat helper (stays off until a parent sets PRINTLAB_AI_ON and PRINTLAB_AI_KEY on the host; see printlab-ai.js)
const printlabAi = require('./printlab-ai')({ sendJson });
const exworldMp = require('./exworld-mp')({ sendJson, refreshPass: (e) => exworldPay.refreshPass(e), ...exworldStore });

const server = http.createServer(async (req, res) => {
  try {
    const parsed = url.parse(req.url, true);
    const p = parsed.pathname;
    const q = parsed.query;
    const method = req.method;

    if (method === 'OPTIONS') return sendJson(res, {}, 204);

    if (await exworldMp(req, res, p, method, q)) return;   // Exworld multiplayer rooms (see exworld-mp.js)
    if (await exworldPay(req, res, p, method, q)) return;   // Exworld shop (see exworld-pay.js)
    if (await exworldSip(req, res, p, method, q)) return;   // Exworld ad reward codes (see exworld-sip.js)
    if (await printlabAi(req, res, p, method)) return;   // Print Lab chat helper (see printlab-ai.js)
    if (await exworldMerch(req, res, p, method, q)) return;   // merch orders (see exworld-merch.js)

    if (p === '/api/health' && method === 'GET') return sendJson(res, { ok: true });

    // ── EXWORLD BOSS: one shared Cubby Explosion for every player (100,000,000 HP). Players only send a random id + damage dealt. ──
    if (p === '/api/exworld/boss' && method === 'GET') {
      if (!bossCol) return sendJson(res, { ok: false, error: 'not ready' }, 503);
      return sendJson(res, await bossState());
    }
    if (p === '/api/exworld/boss/hit' && method === 'POST') {
      if (!bossCol) return sendJson(res, { ok: false, error: 'not ready' }, 503);
      const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim(), now = Date.now();
      if (now - (bossHits[ip] || 0) < 900) return sendJson(res, { ok: false, error: 'slow down' }, 429);
      bossHits[ip] = now; if (Object.keys(bossHits).length > 5000) Object.keys(bossHits).forEach(k => { if (now - bossHits[k] > 60000) delete bossHits[k]; });
      const b = await contactBody(req, 2048); if (!b) return sendJson(res, { ok: false }, 400);
      const id = String(b.id || '').replace(/[^a-z0-9]/gi, '').slice(0, 16); if (id.length < 6) return sendJson(res, { ok: false }, 400);
      const dmg = Math.max(0, Math.min(5000, Math.floor(+b.dmg || 0))), name = cleanChatText(String(b.name || '').trim().slice(0, 16)) || 'Player ' + id.slice(0, 4);
      await bossState();
      if (dmg > 0) {
        const r = await bossCol.findOneAndUpdate({ _id: 'cubby', hp: { $gt: 0 } }, { $inc: { hp: -dmg } }, { returnDocument: 'after' });
        const doc = r && (r.value !== undefined ? r.value : r);
        if (doc) {
          if (doc.hp <= 0) await bossCol.updateOne({ _id: 'cubby' }, { $set: { hp: 0, downAt: now, kills: (doc.kills || 0) + 1 } });
          await bossDmgCol.updateOne({ _id: id }, { $inc: { dmg }, $set: { name, at: now } }, { upsert: true });
        }
      }
      return sendJson(res, await bossState());
    }
    if (p === '/api/contact' && method === 'POST') {                       // a visitor sends the owner a message (+ up to 3 photos)
      if (!contactCol) return sendJson(res, { ok: false, error: 'not ready' }, 503);
      if (!contactRateOk(req)) return sendJson(res, { ok: false, error: 'Too many messages — try again later.' }, 429);
      const b = await contactBody(req, 5 * 1024 * 1024);
      if (!b) return sendJson(res, { ok: false, error: 'Bad or too-large message.' }, 400);
      const message = String(b.message || '').trim().slice(0, 2000);
      if (!message) return sendJson(res, { ok: false, error: 'Write a message first.' }, 400);
      const photos = (Array.isArray(b.photos) ? b.photos : []).slice(0, 3);
      if (photos.some(ph => typeof ph !== 'string' || ph.length > 1500000 || !CONTACT_PHOTO_RE.test(ph))) return sendJson(res, { ok: false, error: 'A photo was not valid or was too big.' }, 400);
      // 'ticket' is an unguessable private code the sender keeps, so they (and only they) can read the owner's replies to THIS message
      const ticket = require('crypto').randomBytes(12).toString('hex');
      // PUBLIC WALL: a message is shown to everyone (name + text + the owner's replies, never photos or the contact field) when it passes
      // the same safety filter the game chat uses (no bad words, emails, phone numbers or links). Anything the filter changes stays private
      // and the owner can still make it public (or hide any message) from the inbox.
      const pubName = String(b.name || '').trim().slice(0, 24);
      const pub = cleanChatText(message) === message && cleanChatText(pubName) === pubName;
      await contactCol.insertOne({ at: Date.now(), name: String(b.name || '').trim().slice(0, 60), reply: String(b.reply || '').trim().slice(0, 120), message, photos, ticket, replies: [], pub });
      contactPubCache.t = 0;
      return sendJson(res, { ok: true, ticket });
    }
    if (p === '/api/contact/public' && method === 'GET') {                   // everyone: the public wall (name, message, owner replies only)
      if (!contactCol) return sendJson(res, { ok: false, error: 'not ready' }, 503);
      if (Date.now() - contactPubCache.t > 15000) {
        const rows = await contactCol.find({ pub: true }).sort({ at: -1 }).limit(60).toArray();
        contactPubCache.t = Date.now();
        contactPubCache.list = rows.map(r => ({ at: r.at, name: cleanChatText(String(r.name || '').slice(0, 24)) || 'Anonymous', message: cleanChatText(String(r.message || '')).slice(0, 2000), replies: (r.replies || []).map(x => ({ at: x.at, text: cleanChatText(String(x.text || '')).slice(0, 2000) })) }));
      }
      return sendJson(res, { ok: true, messages: contactPubCache.list });
    }
    if (p === '/api/contact/visibility' && method === 'POST') {              // owner only: make one message public or private
      const b = await contactBody(req, 4096);
      if (!b || !contactOwnerOk(b.key)) return sendJson(res, { ok: false, error: 'Wrong key.' }, 403);
      let oid; try { oid = new ObjectId(String(b.id)); } catch (e) { return sendJson(res, { ok: false }, 400); }
      const r = await contactCol.updateOne({ _id: oid }, { $set: { pub: !!b.pub } });
      contactPubCache.t = 0;
      return sendJson(res, { ok: r.matchedCount > 0, pub: !!b.pub });
    }
    if (p === '/api/contact/replies' && method === 'POST') {               // a sender checks the replies to their own messages
      const b = await contactBody(req, 4096);
      const tickets = b && Array.isArray(b.tickets) ? b.tickets.filter(t => typeof t === 'string' && /^[a-f0-9]{24}$/.test(t)).slice(0, 10) : [];
      if (!tickets.length) return sendJson(res, { ok: true, threads: [] });
      const rows = await contactCol.find({ ticket: { $in: tickets } }).toArray();
      return sendJson(res, { ok: true, threads: rows.map(r => ({ ticket: r.ticket, at: r.at, message: String(r.message).slice(0, 300), replies: r.replies || [] })) });
    }
    if (p === '/api/contact/reply' && method === 'POST') {                 // owner only: answer a message
      const b = await contactBody(req, 8192);
      if (!b || !contactOwnerOk(b.key)) return sendJson(res, { ok: false, error: 'Wrong key.' }, 403);
      const text = String(b.text || '').trim().slice(0, 2000);
      if (!text) return sendJson(res, { ok: false, error: 'Write a reply first.' }, 400);
      let oid; try { oid = new ObjectId(String(b.id)); } catch (e) { return sendJson(res, { ok: false }, 400); }
      const r = await contactCol.updateOne({ _id: oid }, { $push: { replies: { at: Date.now(), text } } });
      return sendJson(res, { ok: r.matchedCount > 0 });
    }
    if (p === '/api/contact/inbox' && method === 'POST') {                 // owner only
      const b = await contactBody(req, 4096);
      if (!CONTACT_OWNER_KEY) return sendJson(res, { ok: false, error: 'The owner key is not set on the server yet.' }, 503);
      if (!b || !contactOwnerOk(b.key)) return sendJson(res, { ok: false, error: 'Wrong key.' }, 403);
      const rows = await contactCol.find({}).sort({ at: -1 }).limit(200).toArray();
      return sendJson(res, { ok: true, messages: rows.map(r => ({ id: String(r._id), at: r.at, name: r.name, reply: r.reply, message: r.message, photos: r.photos || [], replies: r.replies || [], pub: !!r.pub })) });
    }
    if (p === '/api/contact/delete' && method === 'POST') {                // owner only
      const b = await contactBody(req, 4096);
      if (!b || !contactOwnerOk(b.key)) return sendJson(res, { ok: false, error: 'Wrong key.' }, 403);
      let oid; try { oid = new ObjectId(String(b.id)); } catch (e) { return sendJson(res, { ok: false }, 400); }
      await contactCol.deleteOne({ _id: oid });
      contactPubCache.t = 0;
      return sendJson(res, { ok: true });
    }

    if (p === '/api/minigame' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.name || !b.game) return sendJson(res, { ok: false }, 400);
      minigameState[b.name] = { game: b.game, data: b.data, lastSeen: nowSec() };
      return sendJson(res, { ok: true });
    }
    if (p === '/api/minigame' && method === 'GET') {
      pruneStale(minigameState, MINIGAME_TIMEOUT_SEC);
      const gameFilter = q.game, exclude = q.exclude;
      const list = Object.keys(minigameState)
        .filter(name => name !== exclude && (!gameFilter || minigameState[name].game === gameFilter))
        .map(name => ({ name, game: minigameState[name].game, data: minigameState[name].data }));
      return sendJson(res, list);
    }

    if (p === '/api/mailbox' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.to || !b.from || !b.type) return sendJson(res, { ok: false }, 400);
      if (!mailbox[b.to]) mailbox[b.to] = [];
      mailbox[b.to].push({ type: b.type, from: b.from, data: b.data });
      return sendJson(res, { ok: true });
    }
    if (p === '/api/mailbox' && method === 'GET') {
      const forName = q.for;
      const msgs = (forName && mailbox[forName]) || [];
      if (forName) mailbox[forName] = [];
      return sendJson(res, msgs);
    }

    if (p === '/api/presence' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.name) return sendJson(res, { ok: false }, 400);
      presence[b.name] = Object.assign({}, b, { lastSeen: nowSec() });
      return sendJson(res, { ok: true });
    }
    if (p === '/api/presence' && method === 'GET') {
      pruneStale(presence, PRESENCE_TIMEOUT_SEC);
      const exclude = q.exclude;
      const list = Object.values(presence).filter(v => v.name !== exclude);
      return sendJson(res, list);
    }

    if (p === '/api/event' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.type || !b.startedBy || !b.durationSec) return sendJson(res, { ok: false }, 400);
      const now = nowSec();
      if (currentEvent && currentEvent.endsAt > now) {
        return sendJson(res, { ok: false, error: 'event_active', event: currentEvent }, 409);
      }
      currentEvent = { type: b.type, startedBy: b.startedBy, startedAt: now, endsAt: now + b.durationSec, data: b.data || {} };
      return sendJson(res, { ok: true, event: currentEvent });
    }
    if (p === '/api/event' && method === 'GET') {
      if (currentEvent && currentEvent.endsAt <= nowSec()) currentEvent = null;
      return sendJson(res, currentEvent);
    }

    if (p === '/api/chat' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.from || !b.text) return sendJson(res, { ok: false }, 400);
      const from = String(b.from).slice(0, 24);
      if (!chatRateOk(from)) return sendJson(res, { ok: false, error: 'slow_down' }, 429);      // server-side rate limit and filter (a modified client cannot skip them)
      await addChatMessage(from, cleanChatText(b.text));
      return sendJson(res, { ok: true });
    }
    if (p === '/api/chat' && method === 'GET') {
      // `since` lets a client only ask for what it hasn't seen yet (its own last-seen timestamp)
      // instead of re-downloading the whole history every poll.
      const since = Number(q.since) || 0;
      return sendJson(res, await getChatMessages(since));
    }

    if (p === '/api/stocks' && method === 'GET') return sendJson(res, await getCurrentStockPrices());

    if (p === '/api/bosses' && method === 'GET') return sendJson(res, await getBosses());
    if (p === '/api/bosses/hit' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.name || !b.maxHp || b.damage === undefined) return sendJson(res, { ok: false }, 400);
      const result = await hitBoss(b.name, b.maxHp, b.damage);
      return sendJson(res, result);
    }

    if (p === '/api/territories' && method === 'GET') return sendJson(res, await getWorldValue('territories', {}));
    if (p === '/api/territories/hit' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.name || !b.killerName || !b.threshold) return sendJson(res, { ok: false }, 400);
      // Atomic increment on just this one territory's kill count — safe even if several
      // players hit different (or the same) territory at the same instant.
      const inc = await worldCol.findOneAndUpdate(
        { _id: 'territories' },
        { $inc: { [`value.${b.name}.kills`]: 1 }, $setOnInsert: { [`value.${b.name}.captured`]: false, [`value.${b.name}.capturedBy`]: null } },
        { upsert: true, returnDocument: 'after' }
      );
      const t = (inc.value || inc).value[b.name];
      if (t.captured) return sendJson(res, { ok: true, captured: true, kills: t.kills, alreadyCaptured: true });
      if (t.kills >= b.threshold) {
        await worldCol.updateOne({ _id: 'territories' }, { $set: { [`value.${b.name}.captured`]: true, [`value.${b.name}.capturedBy`]: b.killerName } });
        return sendJson(res, { ok: true, captured: true, kills: t.kills, justCaptured: true });
      }
      return sendJson(res, { ok: true, captured: false, kills: t.kills, justCaptured: false });
    }

    // ─── DEATH DROPS — stretch goal for the client's new death-penalty system (game-social.js's
    // applyDeathLossAndDrop()/spawnDeathDropPile()): lets OTHER real players see and loot a
    // death pile too ("finders keepers" on someone else's death drop), not just the owner who
    // died. Purely additive — new routes only, same atomic per-key `worldCol` pattern as
    // territories/bosses/land/shops above, nothing existing touched. One shared 'deathDrops'
    // document, keyed by a client-generated dropId so two different piles never collide.
    if (p === '/api/deathdrops' && method === 'GET') return sendJson(res, await getWorldValue('deathDrops', {}));
    if (p === '/api/deathdrops' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.dropId || !b.owner || typeof b.x !== 'number' || typeof b.z !== 'number' || !b.loot) return sendJson(res, { ok: false }, 400);
      await worldCol.updateOne(
        { _id: 'deathDrops' },
        { $set: { [`value.${b.dropId}`]: { owner: b.owner, x: b.x, z: b.z, loot: b.loot, createdAt: Date.now() } } },
        { upsert: true }
      );
      return sendJson(res, { ok: true });
    }
    // Claiming is a real race between however many clients might reach for the same pile at
    // once (the owner walking back to their own drop, or another player finding it first) — a
    // plain read-then-delete would let two people both grab it. findOneAndUpdate's atomic
    // $unset, checked against the BEFORE snapshot, means only the request that actually removed
    // the key gets the loot back; every other request (or a stale/reloaded pile) gets a clean
    // "already claimed" instead of granting the same currency/items twice.
    if (p === '/api/deathdrops/claim' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.dropId) return sendJson(res, { ok: false }, 400);
      const before = await worldCol.findOneAndUpdate(
        { _id: 'deathDrops' },
        { $unset: { [`value.${b.dropId}`]: '' } },
        { returnDocument: 'before' }
      );
      // Same defensive (result.value || result) unwrap as /api/territories/hit above, for the
      // same reason: driver versions differ on whether findOneAndUpdate's result is wrapped.
      const beforeDoc = (before && before.value) ? before.value : before;
      const existed = beforeDoc && beforeDoc.value && beforeDoc.value[b.dropId];
      if (!existed) return sendJson(res, { ok: false, error: 'already claimed' }, 404);
      return sendJson(res, { ok: true, loot: existed.loot, owner: existed.owner });
    }

    if (p === '/api/land' && method === 'GET') return sendJson(res, await getWorldValue('land', {}));
    if (p === '/api/land' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.lotId) return sendJson(res, { ok: false }, 400);
      if (b.owner) await worldCol.updateOne({ _id: 'land' }, { $set: { [`value.${b.lotId}`]: b.owner } }, { upsert: true });
      else await worldCol.updateOne({ _id: 'land' }, { $unset: { [`value.${b.lotId}`]: '' } }, { upsert: true });
      return sendJson(res, { ok: true });
    }

    if (p === '/api/shops' && method === 'GET') return sendJson(res, await getWorldValue('shops', {}));
    if (p === '/api/shops' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.owner) return sendJson(res, { ok: false }, 400);
      await worldCol.updateOne({ _id: 'shops' }, { $set: { [`value.${b.owner}`]: b } }, { upsert: true });
      return sendJson(res, { ok: true });
    }

    if (p === '/api/users' && method === 'GET') return sendJson(res, await listUsers());
    if (p === '/api/leaderboard' && method === 'GET') return sendJson(res, await getLeaderboard());

    if (p === '/api/signup' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.name || !b.pw) return sendJson(res, { ok: false, error: 'missing name/pw' }, 400);
      try {
        const now = Date.now();
        await usersCol.insertOne({ _id: b.name, pw: b.pw, data: {}, signupAt: now, lastPlayedAt: now });
      } catch (e) {
        if (e && e.code === 11000) return sendJson(res, { ok: false, error: 'taken' }, 409); // unique _id already exists — race-safe
        throw e;
      }
      return sendJson(res, { ok: true });
    }

    if (p === '/api/login' && method === 'POST') {
      const b = await readBody(req);
      const doc = b && b.name ? await getUserDoc(b.name) : null;
      const ok = !!(doc && doc.pw === b.pw);
      return sendJson(res, { ok });
    }

    if (p.startsWith('/api/user/')) {
      const name = decodeURIComponent(p.slice('/api/user/'.length));
      if (method === 'GET') {
        const doc = await getUserDoc(name);
        return (doc && doc.data) ? sendJson(res, doc.data) : sendJson(res, { error: 'not found' }, 404);
      }
      if (method === 'POST') {
        const b = await readBody(req);
        // upsert: a client saving before its own signup call landed (or a companion-hit style
        // partial write) still ends up with a real document, same as the old array-push did.
        // lastPlayedAt updates on every real save; signupAt only gets set if this save is what
        // actually CREATES the document (an account that reached here without ever calling
        // /api/signup) — an existing account's real original signupAt is never overwritten.
        const now = Date.now();
        await usersCol.updateOne(
          { _id: name },
          { $set: { data: b, lastPlayedAt: now }, $setOnInsert: { pw: null, signupAt: now } },
          { upsert: true }
        );
        return sendJson(res, { ok: true });
      }
      if (method === 'DELETE') {
        // online accounts can never be deleted - they might not belong to whoever asks
        return sendJson(res, { ok: false, error: 'online accounts cannot be deleted' }, 403);
      }
    }

    // ─── ANIMATOR PROJECTS — its own collection, separate from the main-game `users` doc's
    // `data` blob on purpose: the main game POSTs a full-document replace of `data` on every
    // save, so if the Animator shared that same field, a save from one racing against a save
    // from the other could silently wipe whichever landed second (the exact bug the per-
    // document rewrite above was built to avoid). Keeping animator projects in their own
    // document per user means an Animator save can never collide with a real game save. ─────
    if (p.startsWith('/api/animator/')) {
      const name = decodeURIComponent(p.slice('/api/animator/'.length));
      if (method === 'GET') {
        const doc = await animatorCol.findOne({ _id: name });
        return sendJson(res, (doc && doc.projects) ? doc.projects : {});
      }
      if (method === 'POST') {
        const b = await readBody(req);
        if (!b || typeof b !== 'object') return sendJson(res, { ok: false }, 400);
        await animatorCol.updateOne({ _id: name }, { $set: { projects: b, updatedAt: Date.now() } }, { upsert: true });
        return sendJson(res, { ok: true });
      }
    }

    // ─── EXGUN — a separate RPG, its own account namespace (own collection, own signup/login,
    // never touches `users`/`usersCol` above) so it can never collide with a real Explox account
    // or save. Same per-document-per-player model as the main game for the same reason (one
    // write only ever touches one player's own document), and the same free-form
    // POST-whatever-the-client-sends /api/*/presence pattern as Explox's own `presence` above,
    // just in its own table and filtered by mapId (100 maps; only same-map players matter). ────
    if (p === '/api/exgun/signup' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.name || !b.pw) return sendJson(res, { ok: false, error: 'missing name/pw' }, 400);
      try {
        await exgunUsersCol.insertOne({ _id: b.name, pw: b.pw, data: {}, signupAt: Date.now() });
      } catch (e) {
        if (e && e.code === 11000) return sendJson(res, { ok: false, error: 'taken' }, 409);
        throw e;
      }
      return sendJson(res, { ok: true });
    }
    if (p === '/api/exgun/login' && method === 'POST') {
      const b = await readBody(req);
      const doc = b && b.name ? await exgunUsersCol.findOne({ _id: b.name }) : null;
      return sendJson(res, { ok: !!(doc && doc.pw === b.pw) });
    }
    if (p.startsWith('/api/exgun/user/')) {
      const name = decodeURIComponent(p.slice('/api/exgun/user/'.length));
      if (method === 'GET') {
        const doc = await exgunUsersCol.findOne({ _id: name });
        return (doc && doc.data) ? sendJson(res, doc.data) : sendJson(res, { error: 'not found' }, 404);
      }
      if (method === 'POST') {
        const b = await readBody(req);
        await exgunUsersCol.updateOne(
          { _id: name },
          { $set: { data: b, lastPlayedAt: Date.now() }, $setOnInsert: { pw: null, signupAt: Date.now() } },
          { upsert: true }
        );
        return sendJson(res, { ok: true });
      }
      if (method === 'DELETE') {
        // online accounts can never be deleted - they might not belong to whoever asks
        return sendJson(res, { ok: false, error: 'online accounts cannot be deleted' }, 403);
      }
    }
    if (p === '/api/exgun/presence' && method === 'POST') {
      const b = await readBody(req);
      if (!b || !b.name || !b.mapId) return sendJson(res, { ok: false }, 400);
      exgunPresence[b.name] = Object.assign({}, b, { lastSeen: nowSec() });
      return sendJson(res, { ok: true });
    }
    if (p === '/api/exgun/presence' && method === 'GET') {
      pruneStale(exgunPresence, EXGUN_PRESENCE_TIMEOUT_SEC);
      const exclude = q.exclude, mapId = q.mapId;
      const list = Object.values(exgunPresence).filter(v => v.name !== exclude && (!mapId || v.mapId === mapId));
      return sendJson(res, list);
    }

    if (p === '/api/os/room' && method === 'POST') {
      const b = await readBody(req);
      const code = b ? String(b.room || '').toUpperCase() : '';
      const name = b ? String(b.name || '').replace(/[^\w ]/g, '').trim().slice(0, 14) : '';
      if (!b || !/^[A-Z0-9]{3,8}$/.test(code) || !name) return sendJson(res, { ok: false }, 400);
      const now = Date.now();
      for (const k of Object.keys(osRooms)) if (now - osRooms[k].last > OS_ROOM_IDLE_MS) delete osRooms[k];
      if (!osRooms[code] && Object.keys(osRooms).length >= 500) return sendJson(res, { ok: false, error: 'busy' }, 503);
      const r = osRooms[code] || (osRooms[code] = { members: {}, msgs: [], strokes: [], mid: 0, sid: 0, state: null, sver: 0, last: now });
      for (const k of Object.keys(r.members)) if (now - r.members[k] > 6000) delete r.members[k];
      if (!r.members[name] && Object.keys(r.members).length >= 12) return sendJson(res, { ok: false, error: 'full' }, 403);
      r.last = now; r.members[name] = now;
      if (b.say) {
        if (!chatRateOk('os:' + name)) return sendJson(res, { ok: false, error: 'slow_down' }, 429);
        const text = cleanChatText(String(b.say).slice(0, 300));
        if (text.trim()) { r.msgs.push({ id: ++r.mid, from: name, text, ts: now }); if (r.msgs.length > 100) r.msgs.shift(); }
      }
      if (b.clear) { r.strokes = [{ id: ++r.sid, clear: true }]; }
      if (Array.isArray(b.strokes)) {
        const num = v => (typeof v === 'number' && isFinite(v)) ? Math.max(0, Math.min(1000, v)) : 0;
        for (const st of b.strokes.slice(0, 60)) {
          if (!st || typeof st !== 'object') continue;
          r.strokes.push({ id: ++r.sid, x0: num(st.x0), y0: num(st.y0), x1: num(st.x1), y1: num(st.y1), c: /^#[0-9a-fA-F]{6}$/.test(st.c) ? st.c : '#ffffff', w: Math.max(1, Math.min(40, +st.w || 4)) });
        }
        if (r.strokes.length > 1500) r.strokes = r.strokes.slice(-1500);
      }
      if (b.state !== undefined && b.state !== null && JSON.stringify(b.state).length < 2000) { r.state = b.state; r.sver++; }
      const ms = +b.msgSince || 0, ss = +b.strokeSince || 0, sv = +b.stateVer || 0;
      return sendJson(res, { ok: true, members: Object.keys(r.members), msgs: r.msgs.filter(m => m.id > ms), strokes: r.strokes.filter(x => x.id > ss), state: r.sver > sv ? r.state : undefined, sver: r.sver, mid: r.mid, sid: r.sid });
    }

    if (p === '/api/suin/image' && method === 'POST') {
      const b = await readBody(req);
      const prompt = b ? String(b.prompt || '').replace(/\s+/g, ' ').trim().slice(0, 300) : '';
      if (prompt.length < 3) return sendJson(res, { ok: false, error: 'bad_prompt' }, 400);
      const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();
      const now = Date.now(), day = new Date().toISOString().slice(0, 10);
      if (suinImgDay.d !== day) suinImgDay = { d: day, n: 0 };
      if (suinImgDay.n >= SUIN_IMG_PER_DAY) return sendJson(res, { ok: false, error: 'daily_limit' }, 429);
      const hits = (suinImgByIp[ip] || []).filter(t => now - t < 3600000);
      if (hits.length >= SUIN_IMG_PER_HOUR) return sendJson(res, { ok: false, error: 'rate_limited' }, 429);
      if (!process.env.OPENAI_API_KEY) {
        // FREE path (no key, no cost): Pollinations, called from this server. Kid-safe wording is added, bad words are refused first.
        if (SUIN_FREE_BAD.test(prompt)) return sendJson(res, { ok: false, error: 'blocked' }, 200);
        suinImgByIp[ip] = hits.concat(now); suinImgDay.n++;
        try {
          const clean = prompt.replace(/[^A-Za-z0-9 ,'-]/g, ' ').replace(/\s+/g, ' ').trim();
          const styled = clean + ', children storybook illustration, colorful cartoon, friendly, wearing clothes, family-friendly, safe for kids, high quality';
          // best model first (FLUX gives much nicer pictures); if the free quota for it is used up, fall back to the standard model
          const base = 'https://image.pollinations.ai/prompt/' + encodeURIComponent(styled) + '?width=768&height=512&nologo=true&safe=true&seed=' + Math.floor(Math.random() * 1e9);
          let r2 = null, ct = '', usedModel = '';
          for (const mdl of ['flux', '']) {
            const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 70000);
            try { const rr = await fetch(base + (mdl ? '&model=' + mdl : ''), { signal: ctl.signal, headers: { 'User-Agent': 'ExploxSuin/1.0' } }); const c2 = (rr.headers.get('content-type') || '').split(';')[0]; if (rr.ok && /^image\/(jpeg|png)$/.test(c2)) { r2 = rr; ct = c2; usedModel = mdl || 'standard'; break; } } catch (e) { } finally { clearTimeout(t); }
          }
          if (!r2) return sendJson(res, { ok: false, error: 'busy' }, 502);
          const buf = Buffer.from(await r2.arrayBuffer());
          if (buf.length < 2000) return sendJson(res, { ok: false, error: 'busy' }, 502);
          return sendJson(res, { ok: true, via: 'pollinations', model: usedModel, image: 'data:' + ct + ';base64,' + buf.toString('base64') });
        } catch (e) {
          return sendJson(res, { ok: false, error: 'busy' }, 502);
        }
      }
      try {
        // 1) moderation: refuse anything unsafe BEFORE making a picture
        const mod = await suinOpenAI('moderations', { model: 'omni-moderation-latest', input: prompt }, 15000);
        if (!mod.ok) return sendJson(res, { ok: false, error: 'moderation_failed' }, 502);
        const flagged = mod.data && mod.data.results && mod.data.results[0] && mod.data.results[0].flagged;
        if (flagged) return sendJson(res, { ok: false, error: 'blocked' }, 200);
        // 2) the picture (kid-safe wording is always added)
        suinImgByIp[ip] = hits.concat(now); suinImgDay.n++;
        const img = await suinOpenAI('images/generations', { model: process.env.SUIN_IMAGE_MODEL || 'dall-e-3', prompt: prompt + '. Friendly, family-safe, colourful illustration suitable for children.', n: 1, size: '1024x1024', response_format: 'b64_json' }, 90000);
        const b64 = img.ok && img.data && img.data.data && img.data.data[0] && img.data.data[0].b64_json;
        if (!b64) {
          const code = img.data && img.data.error && img.data.error.code;
          return sendJson(res, { ok: false, error: code === 'content_policy_violation' ? 'blocked' : 'image_failed' }, code === 'content_policy_violation' ? 200 : 502);
        }
        return sendJson(res, { ok: true, via: 'openai', image: 'data:image/png;base64,' + b64 });
      } catch (e) {
        return sendJson(res, { ok: false, error: 'image_failed' }, 502);
      }
    }

    if (p === '/api/suin/chat' && method === 'POST') {
      if (!process.env.OPENAI_API_KEY) return sendJson(res, { ok: false, error: 'not_configured' }, 503);
      const b = await readBody(req);
      const text = b ? String(b.text || '').replace(/\s+/g, ' ').trim().slice(0, 500) : '';
      if (text.length < 2) return sendJson(res, { ok: false, error: 'bad_prompt' }, 400);
      const hist = (b && Array.isArray(b.history) ? b.history : []).slice(-6).filter(h => h && (h.role === 'user' || h.role === 'assistant') && typeof h.content === 'string').map(h => ({ role: h.role, content: h.content.slice(0, 500) }));
      const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();
      const now = Date.now(), day = new Date().toISOString().slice(0, 10);
      if (suinChatDay.d !== day) suinChatDay = { d: day, n: 0 };
      if (suinChatDay.n >= SUIN_CHAT_PER_DAY) return sendJson(res, { ok: false, error: 'daily_limit' }, 429);
      const hits = (suinChatByIp[ip] || []).filter(t => now - t < 3600000);
      if (hits.length >= SUIN_CHAT_PER_HOUR) return sendJson(res, { ok: false, error: 'rate_limited' }, 429);
      try {
        const f1 = await suinFlagged(text);
        if (f1 === null) return sendJson(res, { ok: false, error: 'moderation_failed' }, 502);
        if (f1) return sendJson(res, { ok: false, error: 'blocked' }, 200);
        suinChatByIp[ip] = hits.concat(now); suinChatDay.n++;
        const model = process.env.SUIN_CHAT_MODEL || 'gpt-4o-mini';
        const c = await suinOpenAI('chat/completions', { model, max_tokens: 400, temperature: 0.7, messages: [{ role: 'system', content: SUIN_SYSTEM }].concat(hist, [{ role: 'user', content: text }]) }, 60000);
        const reply = c.ok && c.data && c.data.choices && c.data.choices[0] && c.data.choices[0].message && String(c.data.choices[0].message.content || '').trim();
        if (!reply) return sendJson(res, { ok: false, error: 'chat_failed' }, 502);
        const f2 = await suinFlagged(reply.slice(0, 2000));
        if (f2) return sendJson(res, { ok: false, error: 'blocked' }, 200);
        return sendJson(res, { ok: true, reply: reply.slice(0, 2000), model });
      } catch (e) {
        return sendJson(res, { ok: false, error: 'chat_failed' }, 502);
      }
    }

    if (p === '/api/checkout/create-session' && method === 'POST') {
      if (!stripe) return sendJson(res, { ok: false, error: 'payments not configured yet' }, 503);
      const b = await readBody(req);
      if (!b || !b.name || !b.productId || !b.returnUrl) return sendJson(res, { ok: false, error: 'missing fields' }, 400);
      const oneTime = ONE_TIME_PRODUCTS[b.productId];
      const rental = RENTAL_PRODUCTS[b.productId];
      if (!oneTime && !rental) return sendJson(res, { ok: false, error: 'unknown product' }, 404);
      if (/^xmas_/.test(String(b.productId)) && !isXmasSeason()) return sendJson(res, { ok: false, error: 'the Christmas packs are only sold Dec 1 - Jan 6' }, 410);
      try {
        const base = b.returnUrl.split('?')[0];
        const lineItem = oneTime
          ? { price_data: { currency: 'usd', product_data: { name: oneTime.name }, unit_amount: oneTime.cents }, quantity: 1 }
          : { price_data: { currency: 'usd', product_data: { name: rental.name }, recurring: { interval: 'week' }, unit_amount: rental.cents }, quantity: 1 };
        // managed_payments explicitly disabled — the account defaults to it, but it charges an
        // extra 3.5% and requires a tax code on every product; the user's own choice ("self-
        // handle" during onboarding, "i dont wanr to pY" the extra fee) was to opt out of it.
        const common = {
          mode: oneTime ? 'payment' : 'subscription',
          line_items: [lineItem],
          metadata: { name: b.name, productId: b.productId },
          managed_payments: { enabled: false },
        };
        if (!oneTime) common.subscription_data = { metadata: { name: b.name, productId: b.productId } };
        // Embedded mode — user's own ask, using the publishable key to mount Stripe's own
        // Checkout UI directly inside the game instead of redirecting to a separate page. Same
        // session/webhook/entitlements plumbing underneath either way; only ui_mode and which of
        // return_url vs success_url+cancel_url differs (embedded has one combined return_url,
        // hosted needs both since Stripe itself does the redirecting there).
        if (b.embedded) {
          common.ui_mode = 'embedded';
          common.return_url = base + '?stripe=success';
        } else {
          common.success_url = base + '?stripe=success';
          common.cancel_url = base + '?stripe=cancel';
        }
        const session = await stripe.checkout.sessions.create(common);
        return sendJson(res, b.embedded ? { ok: true, clientSecret: session.client_secret } : { ok: true, url: session.url });
      } catch (e) {
        console.error('checkout session error:', e.message);
        return sendJson(res, { ok: false, error: 'stripe error' }, 500);
      }
    }

    // Custom Bundle — user's own ask: a real player picks an item + a currency amount + submits
    // an idea, an ADMIN reviews the idea and either rejects it (player gets a flat 10,000 S.I.P.
    // instead, handled entirely client-side via a normal mailbox grant — no server involvement
    // needed for that path) or quotes it a real complication-based price; ONLY the quoted-and-
    // accepted path reaches here. Unlike /api/checkout/create-session above, there's no fixed
    // catalog entry to look up since the total is different for every request — the amount and
    // what to grant both travel in the request body instead, computed client-side by the admin's
    // own console command (adminCreateBundleCheckout(), game-admin.js) from numbers the admin
    // explicitly typed, and isAdminRequest() below (admin name + server-only secret) is the one
    // thing stopping a non-admin from ever reaching this path directly with a self-picked
    // amount/grant.
    if (p === '/api/checkout/create-custom-session' && method === 'POST') {
      if (!stripe) return sendJson(res, { ok: false, error: 'payments not configured yet' }, 503);
      const b = await readBody(req);
      if (!b || !b.name || !b.returnUrl || !Number.isFinite(b.amountCents) || b.amountCents <= 0) return sendJson(res, { ok: false, error: 'missing fields' }, 400);
      if (!isAdminRequest(b)) return sendJson(res, { ok: false, error: 'not authorized' }, 403);
      try {
        const base = b.returnUrl.split('?')[0];
        const session = await stripe.checkout.sessions.create({
          mode: 'payment',
          line_items: [{ price_data: { currency: 'usd', product_data: { name: b.description || 'Custom Bundle' }, unit_amount: Math.round(b.amountCents) }, quantity: 1 }],
          metadata: { name: b.name, custom: '1', sip: String(b.grantSip || 0), elite: String(b.grantElite || 0), item: b.grantItem || '' },
          managed_payments: { enabled: false },
          success_url: base + '?stripe=success',
          cancel_url: base + '?stripe=cancel',
        });
        return sendJson(res, { ok: true, url: session.url });
      } catch (e) {
        console.error('custom checkout session error:', e.message);
        return sendJson(res, { ok: false, error: 'stripe error' }, 500);
      }
    }

    if (p === '/api/checkout/webhook' && method === 'POST') {
      if (!stripe || !STRIPE_WEBHOOK_SECRET) return sendJson(res, { ok: false }, 503);
      const rawBody = await readRawBody(req);
      let event;
      try {
        event = stripe.webhooks.constructEvent(rawBody, req.headers['stripe-signature'], STRIPE_WEBHOOK_SECRET);
      } catch (e) {
        console.error('Webhook signature verification failed:', e.message);
        return sendJson(res, { error: 'bad signature' }, 400);
      }
      try {
        if (event.type === 'checkout.session.completed') {
          const session = event.data.object;
          const name = session.metadata && session.metadata.name;
          const productId = session.metadata && session.metadata.productId;
          const oneTime = productId && ONE_TIME_PRODUCTS[productId];
          const rental = productId && RENTAL_PRODUCTS[productId];
          if (session.metadata && session.metadata.custom === '1') {
            // Custom Bundle checkout (create-custom-session above) — grant exactly what the
            // admin's own quote baked into the session's metadata at creation time, same
            // applyOneTimeGrant() every other one-time purchase already uses.
            if (name) await applyOneTimeGrant(name, {
              sip: Number(session.metadata.sip) || 0,
              elite: Number(session.metadata.elite) || 0,
              item: session.metadata.item || undefined,
            });
          } else if (name && oneTime) await applyOneTimeGrant(name, oneTime.grant);
          else if (name && rental) await setRentalActive(name, rental.vehicle, session.subscription, true);
        } else if (event.type === 'customer.subscription.deleted') {
          const sub = event.data.object;
          const name = sub.metadata && sub.metadata.name;
          const productId = sub.metadata && sub.metadata.productId;
          const rental = productId && RENTAL_PRODUCTS[productId];
          if (name && rental) await setRentalActive(name, rental.vehicle, sub.id, false);
        }
      } catch (e) {
        console.error('Webhook handling error:', e.message);
      }
      return sendJson(res, { received: true });
    }

    if (p.startsWith('/api/entitlements/')) {
      const parts = p.slice('/api/entitlements/'.length).split('/');
      const name = decodeURIComponent(parts[0]);
      const isClaim = parts[1] === 'claim';
      if (method === 'GET' && !isClaim) return sendJson(res, await getEntitlements(name));
      if (method === 'POST' && isClaim) {
        const doc = await usersCol.findOne({ _id: name }, { projection: { entitlements: 1 } });
        const grants = (doc && doc.entitlements && doc.entitlements.pendingGrants) || [];
        const toClaim = grants.filter(g => !g.claimed);
        if (toClaim.length) {
          await usersCol.updateOne({ _id: name }, { $set: { 'entitlements.pendingGrants': grants.map(g => ({ ...g, claimed: true })) } });
        }
        return sendJson(res, { claimed: toClaim });
      }
    }

    sendJson(res, { error: 'not found' }, 404);
  } catch (e) {
    try { sendJson(res, { error: e.message }, 500); } catch (e2) {}
  }
});

async function start() {
  const client = new MongoClient(MONGODB_URI);
  await client.connect();
  const dbHandle = client.db(MONGODB_DB);
  usersCol = dbHandle.collection('users');
  worldCol = dbHandle.collection('world');
  animatorCol = dbHandle.collection('animator_projects');
  exgunUsersCol = dbHandle.collection('exgun_users');
  contactCol = dbHandle.collection('contact_messages');
  bossCol = dbHandle.collection('exworld_boss'); bossDmgCol = dbHandle.collection('exworld_boss_dmg');
  await usersCol.createIndex({ _id: 1 }); // no-op if it already exists — _id is unique by default anyway

  // One-time migration: the old single-document model stored everything under a "state"
  // collection, _id:'main'. If that's still there, fold it into the new per-user documents
  // and per-concern world documents so nothing already saved gets orphaned.
  const oldCol = dbHandle.collection('state');
  const old = await oldCol.findOne({ _id: 'main' });
  if (old) {
    console.log('Migrating old single-document state into per-user/per-concern documents...');
    const names = new Set([...(old.users || []), ...Object.keys(old.data || {}), ...Object.keys(old.pw || {})]);
    for (const name of names) {
      const existing = await usersCol.findOne({ _id: name });
      if (existing) continue; // already migrated or already created fresh under the new model
      await usersCol.insertOne({ _id: name, pw: (old.pw && old.pw[name]) || null, data: (old.data && old.data[name]) || {} });
    }
    if (old.land) await worldCol.updateOne({ _id: 'land' }, { $setOnInsert: { value: old.land } }, { upsert: true });
    if (old.shops) await worldCol.updateOne({ _id: 'shops' }, { $setOnInsert: { value: old.shops } }, { upsert: true });
    if (old.stocks) await worldCol.updateOne({ _id: 'stocks' }, { $setOnInsert: { value: old.stocks } }, { upsert: true });
    if (old.territories) await worldCol.updateOne({ _id: 'territories' }, { $setOnInsert: { value: old.territories } }, { upsert: true });
    await oldCol.deleteOne({ _id: 'main' });
    console.log('Migration done.');
  }

  server.listen(PORT, () => {
    console.log(`Explox server listening on http://0.0.0.0:${PORT}, connected to MongoDB (per-document model)`);
  });
}

start().catch(err => {
  console.error('Failed to start server:', err);
  process.exit(1);
});
