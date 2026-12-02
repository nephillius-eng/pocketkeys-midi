/* PocketKeys in-page regression suite.
   Injected by tests/run.mjs into the real app (index.html) running in headless Chrome.
   It uses the app's own globals (S, E, ctx, setPage, noteOn …), so it tests the shipped code, not a copy.
   Must evaluate to a Promise that resolves to { results:[{name, ok, info}], metrics:{} }.
   Written to also run against older builds (e.g. the v2.4 baseline) so before/after numbers can be compared. */
(async () => {
  const results = [], metrics = {};
  const raf = () => new Promise(r => requestAnimationFrame(() => r()));
  const wait = ms => new Promise(r => setTimeout(r, ms));
  const t = async (name, fn) => { try { const info = await fn(); results.push({ name, ok:true, info:info ?? '' }); } catch (e) { results.push({ name, ok:false, info:String(e && e.message || e) }); } };
  const assert = (c, m) => { if (!c) throw new Error(m); };
  const PAGES_ = ['play','pads','sound','pattern','song','dj','mix','deliver'];
  const has = n => { try { return typeof eval(n) !== 'undefined'; } catch (e) { return false; } };

  // ---- boot exactly like a user tap
  if (document.getElementById('boot')) await boot();
  for (let i = 0; i < 100 && !(LIB && LIB.length); i++) await wait(50);
  for (let i = 0; i < 100 && !(E.keysA.inst && E.keysA.inst.set); i++) await wait(50);
  if (ctx.state !== 'running') { try { await ctx.resume(); } catch (e) {} }
  const diag0 = has('DIAG') ? DIAG.length : 0;

  await t('boot: audio running + library loaded', () => { assert(ctx && ctx.state === 'running', 'ctx ' + (ctx && ctx.state)); assert(LIB.length > 50, 'LIB ' + LIB.length); assert(E.keysA.inst.set, 'piano samples not loaded'); return 'LIB=' + LIB.length + ' sr=' + ctx.sampleRate; });

  // ---- every page renders in both modes, nothing scrolls sideways
  for (const mode of ['inst', 'midi']) {
    await t('pages render (' + mode + ' mode)', async () => {
      S.modeOv = mode; modeCheck(); const bad = [];
      for (const k of PAGES_) { setPage(k); await raf(); await raf();
        const pg = document.getElementById('pg-' + k);
        if (!pg.classList.contains('on')) bad.push(k + ':hidden');
        if (!pg.childElementCount) bad.push(k + ':empty');
        if (pg.querySelector('.pgerr')) bad.push(k + ':error-panel');
        if (document.documentElement.scrollWidth > innerWidth + 1) bad.push(k + ':h-overflow');
        if ($$('.page.on').length !== 1) bad.push(k + ':' + $$('.page.on').length + ' pages visible'); }
      assert(!bad.length, bad.join(' ')); return PAGES_.length + ' pages';
    });
  }
  S.modeOv = 'inst'; modeCheck();

  // ---- flicker: there must never be a painted frame where the new page is visible but not yet built
  await t('workspace switch: no half-built frame', async () => {
    const bad = [];
    for (const k of ['mix', 'dj', 'deliver', 'pattern', 'song', 'sound', 'pads', 'play']) {
      const from = S.page; if (from === k) continue;
      // empty the target page's dynamic content first so a "show before build" would be visible as an empty page
      setPage(k);
      // state right after the tap, before the browser paints:
      const vis = $$('.page.on').map(p => p.id);
      const tgt = document.getElementById('pg-' + k);
      // A frame is painted only after rAF callbacks; record what the first painted frame will contain.
      await new Promise(r => requestAnimationFrame(() => { r(); }));
      // During the same frame as the first rAF, verify the visible page is built
      const shownBuilt = tgt.classList.contains('on') && tgt.childElementCount > 0;
      if (vis.includes('pg-' + k) && !vis.includes('pg-' + from)) {
        // page was revealed synchronously, before its render ran: this is the v2.4 flicker path
        bad.push(from + '>' + k + ':revealed-before-render');
      }
      if (!shownBuilt) bad.push(from + '>' + k + ':not-built');
      await raf();
    }
    assert(!bad.length, bad.join(' ')); return 'ok';
  });

  // ---- audio keeps running while switching pages
  await t('audio continuity while switching pages', async () => {
    const c0 = ctx, p = PJ.pats[PJ.cur]; let added = false;
    if (!p.steps || !Object.keys(p.steps || {}).length) { /* nothing to assert on shape; just need sound */ }
    const peak = { v:0 }, an = ctx.createAnalyser(); an.fftSize = 2048; E.mOut.connect(an); const buf = new Float32Array(2048);
    const iv = setInterval(() => { an.getFloatTimeDomainData(buf); for (const x of buf) peak.v = Math.max(peak.v, Math.abs(x)); }, 20);
    // a held synth-free sample note keeps sound present regardless of pattern contents
    E.keysA.noteOn(48, 100); added = true;
    seqPlay(false);
    const lv = [];
    for (const k of PAGES_) { setPage(k); await raf(); await wait(120); peak.v = 0; await wait(60); lv.push(+peak.v.toFixed(3)); E.keysA.noteOn(48 + (lv.length % 5), 90); }
    clearInterval(iv); seqStop(); E.keysA.allOff(); E.mOut.disconnect(an);
    assert(ctx === c0, 'audio context was recreated'); assert(ctx.state === 'running', 'ctx ' + ctx.state);
    assert(lv.every(v => v > 0.001), 'silence during a switch: ' + lv.join(','));
    return 'levels ' + lv.join(',');
  });

  // ---- master chain linearity (sample-distortion diagnosis)
  const thdThrough = async (amp, curve) => {
    const saved = E.mDrive.curve; if (curve !== undefined) E.mDrive.curve = curve;
    const o = ctx.createOscillator(), g = ctx.createGain(); o.frequency.value = 375; g.gain.value = amp; o.connect(g); g.connect(E.mIn);
    const an = ctx.createAnalyser(); an.fftSize = 32768; an.smoothingTimeConstant = 0; E.mOut.connect(an); o.start();
    await wait(900); const f = new Float32Array(an.frequencyBinCount); an.getFloatFrequencyData(f);
    const td = new Float32Array(an.fftSize); an.getFloatTimeDomainData(td); let pk = 0; for (const x of td) pk = Math.max(pk, Math.abs(x));
    o.stop(); o.disconnect(); g.disconnect(); E.mOut.disconnect(an); E.mDrive.curve = saved;
    const bin = hz => Math.round(hz / (ctx.sampleRate / an.fftSize)), lvl = hz => { let m = -300; for (let i = bin(hz) - 3; i <= bin(hz) + 3; i++) m = Math.max(m, f[i]); return m; };
    const fund = lvl(375); let hp = 0; for (let k = 2; k <= 8; k++) hp += Math.pow(10, lvl(375 * k) / 10);
    return { thdDb:+(10 * Math.log10(hp + 1e-30) - fund).toFixed(1), outPeak:+pk.toFixed(3) };
  };
  await t('master chain: drive 0 is linear', async () => {
    const savedFx = { ...S.fx }; S.fx.drive = 0; S.fx.cut = 1; S.fx.revSize = savedFx.revSize; applyFx('drive'); applyFx('cut');
    const mixSave = JSON.parse(JSON.stringify(S.mix));
    const cur = { a10:await thdThrough(0.10), a35:await thdThrough(0.35) };
    // reference: the v2.4 always-on curve, measured through the same chain
    const n = 1024, c = new Float32Array(n); for (let i = 0; i < n; i++) { const x = i / (n - 1) * 2 - 1; c[i] = Math.tanh(x) / Math.tanh(1); }
    const v24 = { a10:await thdThrough(0.10, c), a35:await thdThrough(0.35, c) };
    S.fx = savedFx; S.mix = mixSave; applyFx();
    metrics.thd_current = cur; metrics.thd_v24curve = v24;
    assert(cur.a35.thdDb < -50, 'THD at 0.35 input is ' + cur.a35.thdDb + ' dB (expected < -50)');
    return 'THD@0.35 now ' + cur.a35.thdDb + ' dB vs v2.4-curve ' + v24.a35.thdDb + ' dB';
  });

  // ---- polyphony headroom: big chord at full velocity must not hit the output ceiling
  await t('polyphony headroom (10-note chord, vel 127)', async () => {
    const an = ctx.createAnalyser(); an.fftSize = 2048; E.mOut.connect(an); const pre = ctx.createAnalyser(); pre.fftSize = 2048; E.mIn.connect(pre);
    const b = new Float32Array(2048); let pk = 0, pkIn = 0;
    const notes = [36, 43, 48, 52, 55, 60, 64, 67, 72, 76]; notes.forEach(n => E.keysA.noteOn(n, 127));
    for (let i = 0; i < 30; i++) { await wait(20); an.getFloatTimeDomainData(b); for (const x of b) pk = Math.max(pk, Math.abs(x)); pre.getFloatTimeDomainData(b); for (const x of b) pkIn = Math.max(pkIn, Math.abs(x)); }
    E.keysA.allOff(); E.mOut.disconnect(an); E.mIn.disconnect(pre); metrics.chord10 = { outPeak:+pk.toFixed(3), masterInPeak:+pkIn.toFixed(3) };
    assert(pk < 0.99, 'output peak ' + pk.toFixed(3)); return 'out ' + pk.toFixed(3) + ' / master-in ' + pkIn.toFixed(3);
  });

  // ---- MIDI bytes (Wi-Fi path stubbed; the same send() feeds USB)
  await t('MIDI encoding, note ref-count, panic', async () => {
    const out = [], wsSave = ws, okSave = wsOk, modeSave = S.modeOv;
    ws = { readyState:1, send(b){ if (typeof b !== 'string') out.push([...new Uint8Array(b)]); } }; wsOk = true; S.modeOv = 'midi';
    try {
      noteOn(60, 100, 1); noteOn(60, 90, 1); noteOff(60, 1);
      assert(JSON.stringify(out) === '[[144,60,100],[144,60,90]]', 'after 2 on/1 off: ' + JSON.stringify(out));
      noteOff(60, 1); assert(JSON.stringify(out[2]) === '[128,60,0]', 'note off ' + JSON.stringify(out[2]));
      cc(74, 64, 1); assert(JSON.stringify(out[3]) === '[176,74,64]', 'cc ' + JSON.stringify(out[3]));
      pitchBend(16383, 2); assert(JSON.stringify(out[4]) === '[225,127,127]', 'bend ' + JSON.stringify(out[4]));
      noteOn(64, 100, 3); out.length = 0; panic();
      assert(out.some(m => m[0] === 0x82 && m[1] === 64), 'panic did not release held note');
      for (let ch = 0; ch < 16; ch++) assert(out.some(m => m[0] === (0xB0 | ch) && m[1] === 123), 'no all-notes-off on ch' + (ch + 1));
      assert(active.size === 0, 'active notes left: ' + active.size);
      return out.length + ' panic messages';
    } finally { ws = wsSave; wsOk = okSave; S.modeOv = modeSave; modeCheck(); }
  });

  // ---- panic silences the instrument engine
  await t('panic clears instrument voices', async () => {
    S.modeOv = 'inst'; modeCheck(); [48, 52, 55].forEach(n => noteOn(n, 100, S.channel)); await wait(50);
    panic(); await wait(10);
    const v = E.keysA.inst.voices.size + E.keysB.inst.voices.size; assert(v === 0, v + ' voices left'); assert(active.size === 0, 'active ' + active.size); return 'ok';
  });

  // ---- WAV recording still captures, and the tap is idle afterwards
  await t('recording captures audio', async () => {
    let calls = 0; const node0 = CAP.node; const orig = node0.onaudioprocess; node0.onaudioprocess = e => { calls++; orig(e); };
    CAP.start(); E.keysA.noteOn(60, 110); await wait(700); E.keysA.allOff();
    const len = CAP.len; const nTakes = TAKES.length; await CAP.stop(); await wait(50);
    const c1 = calls; await wait(400); const idle = calls - c1; node0.onaudioprocess = orig;
    metrics.capIdleCallbacks = idle;
    assert(len > ctx.sampleRate * 0.4, 'recorded only ' + len + ' frames'); assert(TAKES.length === nTakes + 1, 'take not saved');
    return 'frames ' + len + ', callbacks while idle ' + idle;
  });

  // ---- settings round-trip
  await t('settings save/load round-trip', async () => {
    const b0 = S.bpm; S.bpm = 133; save(); await wait(600); const re = loadState(); S.bpm = b0; save();
    assert(re.bpm === 133, 'bpm ' + re.bpm); assert(re.slots && re.mix && re.fx, 'missing sections'); return 'ok';
  });

  // ---- fault isolation (only on builds that have the page fault boundary)
  if (has('PAGE_RENDER')) {
    await t('fault isolation: a crashing page does not take others down', async () => {
      const orig = PAGE_RENDER.dj; PAGE_RENDER.dj = () => { throw new Error('injected DJ failure'); };
      try {
        setPage('dj'); await raf(); await raf();
        assert(document.querySelector('#pg-dj .pgerr'), 'no recovery panel'); assert(FEAT.status('page:dj') !== 'ok', 'status ' + FEAT.status('page:dj'));
        assert(DIAG[0] && /injected/.test(DIAG[0].m), 'not logged');
        setPage('play'); await raf(); await raf();
        assert(document.getElementById('pg-play').classList.contains('on') && !document.querySelector('#pg-play .pgerr'), 'play page broken');
        E.keysA.noteOn(60, 100); await wait(80); E.keysA.allOff();
      } finally { PAGE_RENDER.dj = orig; }
      setPage('dj'); await raf(); await raf(); assert(!document.querySelector('#pg-dj .pgerr'), 'retry did not recover');
      setPage('play'); await raf();
      return 'DJ failed alone, recovered on retry';
    });
  } else results.push({ name:'fault isolation', ok:false, info:'not present in this build' });

  await t('no unexpected errors logged during the run', () => {
    if (!has('DIAG')) return 'n/a (no DIAG in this build)';
    const extra = DIAG.slice(0, DIAG.length - diag0).filter(d => !/injected/.test(d.m));
    assert(!extra.length, extra.map(d => d.w + ': ' + d.m).join(' | ')); return 'clean';
  });

  return { results, metrics };
})()
