'use strict';
/* Encuentra las imágenes y videos de una página (Pinterest, Reddit, Photobucket, Imgur, blogs…).
   Devuelve [{kind, urls:[mejor, …alternativas]}], con la imagen principal primero. */
const Enlaces = (() => {
  const EXT_V = /\.(mp4|webm|m4v|mov|ogv)(?:$|[?#])/i, EXT_I = /\.(jpe?g|png|gif|webp|avif|bmp)(?:$|[?#])/i;
  const BASURA = /redditstatic\.com|\/(?:favicon|sprite|blank|spacer|pixel)\b|(?:^|[\/_.-])(?:logo|icon|avatar|emoji|badge|sprite|placeholder)s?(?:[\/_.-]|$)|styles\.redditmedia\.com|communityIcon|profileIcon|gravatar\.com|doubleclick|googlesyndication|\.svg(?:$|[?#])/i;
  const limpia = s => String(s || '').replace(/&amp;/g, '&').replace(/\\u002[Ff]|\\\//g, '/').trim();
  /* Muchos sitios muestran una copia reducida: se intenta primero con la grande */
  function mejorar(u) {
    let x; try { x = new URL(u); } catch (e) { return [u]; }
    const h = x.hostname, o = [];
    if (h.endsWith('pinimg.com')) {
      const m = x.pathname.match(/^\/(?:originals|\d+x\d*(?:_[A-Z]+)?)\/(.+)$/);
      if (m) o.push('https://i.pinimg.com/originals/' + m[1], 'https://i.pinimg.com/736x/' + m[1]);
    } else if (h === 'preview.redd.it') {
      const m = x.pathname.match(/([a-z0-9]+)\.(jpe?g|png|gif|webp)$/i); if (m) o.push('https://i.redd.it/' + m[1] + '.' + m[2]);
    } else if (h === 'pbs.twimg.com' && x.pathname.startsWith('/media/')) { const y = new URL(u); y.searchParams.set('name', 'orig'); o.push(y.href); }
    else if (h.endsWith('imgur.com') && EXT_I.test(x.pathname) && x.search) o.push(x.origin + x.pathname);
    o.push(u); return [...new Set(o)];
  }
  const clave = u => { try { const x = new URL(u); if (/pinimg\.com$/.test(x.hostname)) return x.pathname.split('/').pop(); if (/redd\.it$/.test(x.hostname)) return (x.pathname.match(/([a-z0-9]+)\.\w+$/i) || [])[1] || x.pathname; return x.hostname + x.pathname; } catch (e) { return u; } };
  function juntar() {
    const vis = new Map(), l = [];
    return { l, mas(u, base, kind) {
      u = limpia(u); if (!u || /^(data|blob|javascript):/i.test(u)) return;
      try { u = new URL(u, base).href; } catch (e) { return; }
      if (!/^https?:/.test(u) || BASURA.test(u)) return;
      u = u.replace(/^http:/, 'https:');
      const k = kind || (EXT_V.test(u) ? 'video' : 'image'), c = clave(u); if (vis.has(c)) return;
      const it = { kind: k, urls: k === 'image' ? mejorar(u) : [u] }; vis.set(c, it); l.push(it);
    } };
  }
  /* Reddit entrega los datos de cada publicación en formato JSON */
  function reddit(j) {
    const s = juntar(); let d;
    try { d = (Array.isArray(j) ? j[0] : j).data.children[0].data; } catch (e) { return []; }
    d = d.crosspost_parent_list && d.crosspost_parent_list[0] || d;
    const mm = d.media_metadata || {}, orden = d.gallery_data && d.gallery_data.items ? d.gallery_data.items.map(i => i.media_id) : Object.keys(mm);
    for (const id of orden) { const m = mm[id]; if (m && m.s) { if (m.s.mp4 && !m.s.gif) s.mas(m.s.mp4, undefined, 'video'); else s.mas(m.s.gif || m.s.u); } }
    const v = d.secure_media && d.secure_media.reddit_video || d.media && d.media.reddit_video || d.preview && d.preview.reddit_video_preview;
    if (v && v.fallback_url) s.mas(v.fallback_url, undefined, 'video');
    if (!s.l.length && d.url_overridden_by_dest && (EXT_I.test(d.url_overridden_by_dest) || EXT_V.test(d.url_overridden_by_dest))) s.mas(d.url_overridden_by_dest);
    if (!s.l.length && d.preview && d.preview.images) for (const i of d.preview.images) s.mas(i.source && i.source.url);
    return s.l;
  }
  function pagina(html, base) {
    const doc = new DOMParser().parseFromString(html, 'text/html'), s = juntar();
    const b = doc.querySelector('base[href]'); if (b) try { base = new URL(b.getAttribute('href'), base).href; } catch (e) { /* nada */ }
    const meta = n => [...doc.querySelectorAll(`meta[property="${n}"],meta[name="${n}"]`)].map(m => m.getAttribute('content'));
    for (const n of ['og:video:secure_url', 'og:video:url', 'og:video', 'twitter:player:stream']) for (const u of meta(n)) if (EXT_V.test(u || '')) s.mas(u, base, 'video');
    for (const n of ['og:image:secure_url', 'og:image:url', 'og:image', 'twitter:image', 'twitter:image:src']) for (const u of meta(n)) s.mas(u, base, 'image');
    doc.querySelectorAll('link[rel="image_src"]').forEach(l => s.mas(l.getAttribute('href'), base, 'image'));
    const ld = o => { if (!o || typeof o !== 'object') return; if (Array.isArray(o)) { o.forEach(ld); return; } for (const k of ['contentUrl', 'image']) { const v = o[k]; (Array.isArray(v) ? v : [v]).forEach(x => { if (typeof x === 'string') s.mas(x, base); else if (x && x.url) s.mas(x.url, base); }); } if (o['@graph']) ld(o['@graph']); };
    doc.querySelectorAll('script[type="application/ld+json"]').forEach(x => { try { ld(JSON.parse(x.textContent)); } catch (e) { /* nada */ } });
    const principales = s.l.length;
    doc.querySelectorAll('video,video source').forEach(v => { const u = v.getAttribute('src'); if (u && !/\.m3u8/i.test(u)) s.mas(u, base, 'video'); });
    doc.querySelectorAll('a[href]').forEach(a => { const u = a.getAttribute('href'); if (EXT_I.test(u) || EXT_V.test(u)) s.mas(u, base); });
    doc.querySelectorAll('img,source[srcset]').forEach(i => {
      const w = +i.getAttribute('width'), h = +i.getAttribute('height'); if ((w && w < 120) || (h && h < 120)) return;
      const set = i.getAttribute('srcset') || i.getAttribute('data-srcset') || '';
      const g = set.split(/,\s+/).map(p => p.trim().split(/\s+/)).filter(p => p[0]).sort((x, y) => parseFloat(y[1] || 0) - parseFloat(x[1] || 0))[0];
      s.mas(g ? g[0] : i.getAttribute('data-src') || i.getAttribute('data-original') || i.getAttribute('data-lazy-src') || i.getAttribute('src'), base, 'image');
    });
    return { lista: s.l.slice(0, 40), principales, titulo: (meta('og:title')[0] || doc.title || '').trim().slice(0, 60) };
  }
  /* Devuelve { lista, principales, titulo, url } o null si la página no se pudo leer */
  async function buscar(url) {
    const tipoDe = r => /^(image|video)\//.test(r.tipo) ? { lista: [{ kind: r.tipo.split('/')[0], urls: [r.url] }], principales: 1, titulo: '', url: r.url } : null;
    let r = null; try { r = await Nativo.pagina(url); } catch (e) { return null; }
    const d = tipoDe(r); if (d) return d;
    const final = r.url;
    if (/(^|\.)reddit\.com$/.test(new URL(final).hostname) && /\/comments\//.test(final)) {
      const p = new URL(final).pathname.replace(/\/$/, '');
      for (const h of ['www', 'old']) {
        try {
          const q = await Nativo.pagina('https://' + h + '.reddit.com' + p + '.json?raw_json=1'); if (!q.ok) continue;
          const j = typeof q.datos === 'string' ? JSON.parse(q.datos) : q.datos, l = reddit(j);
          if (l.length) { let t = ''; try { t = (Array.isArray(j) ? j[0] : j).data.children[0].data.title || ''; } catch (e) { /* nada */ } return { lista: l, principales: l.length, titulo: t.slice(0, 60), url: final }; }
        } catch (e) { /* se prueba de otra forma */ }
      }
      if (!final.includes('//old.')) try { const q = await Nativo.pagina('https://old.reddit.com' + p); if (q.ok) { const o = pagina(String(q.datos), q.url); if (o.principales) return { ...o, url: final }; } } catch (e) { /* sigue */ }
    }
    if (typeof r.datos !== 'string') return null;
    const o = pagina(r.datos, final); return o.lista.length ? { ...o, url: final } : null;
  }
  return { buscar, pagina, reddit, mejorar };
})();
