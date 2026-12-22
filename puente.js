'use strict';
/* Puente con Android. En el navegador no hace nada: todo esto solo funciona dentro del APK. */
const Nativo = (() => {
  const C = window.Capacitor, es = !!(C && C.isNativePlatform && C.isNativePlatform());
  const plug = n => es && C.Plugins && C.Plugins[n] || null;
  const T = plug('Telefono'), H = plug('CapacitorHttp');
  const PARTE = 900000;   // múltiplo de 3
  const UA = 'Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36';
  const aBytes = b => { const t = atob(b.replace(/\s+/g, '')), o = new Uint8Array(t.length); for (let i = 0; i < t.length; i++) o[i] = t.charCodeAt(i); return o; };
  const aB64 = b => new Promise((ok, mal) => { const r = new FileReader(); r.onload = () => ok(String(r.result).split(',')[1] || ''); r.onerror = () => mal(r.error); r.readAsDataURL(b); });
  let turno = Promise.resolve();   // Android atiende un archivo por vez
  const enFila = fn => { const p = turno.then(fn); turno = p.catch(() => {}); return p; };
  const cab = (h, n) => { for (const k in h || {}) if (k.toLowerCase() === n) return String(h[k]); return ''; };
  return {
    es, tel: !!T, http: !!H, App: plug('App'), T,
    src: uri => C.convertFileSrc ? C.convertFileSrc(uri) : uri,
    async mini(uri) { try { const { base64 } = await T.miniatura({ uri }); return base64 ? URL.createObjectURL(new Blob([aBytes(base64)], { type: 'image/jpeg' })) : null; } catch (e) { return null; } },
    leer: ({ uri, nombre, mime }) => enFila(async () => {
      await T.abrirLectura({ uri }); const partes = [];
      for (;;) { const { base64 } = await T.leer(); if (!base64) break; partes.push(aBytes(base64)); }
      return new File(partes, nombre, { type: mime || '' });
    }),
    guardar: (blob, nombre, mime) => enFila(async () => {
      const { carpeta } = await T.abrirEscritura({ nombre, mime: mime || blob.type || 'application/octet-stream' });
      for (let i = 0; i < blob.size; i += PARTE) await T.escribir({ base64: await aB64(blob.slice(i, i + PARTE)) });
      await T.cerrarEscritura(); return carpeta;
    }),
    /* Lee una página web. Desde el navegador esto está prohibido entre sitios; desde el APK se puede. */
    async pagina(url) {
      const r = await H.request({ url, method: 'GET', headers: { 'User-Agent': UA, 'Accept': 'text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8', 'Accept-Language': 'es,en;q=0.8' }, responseType: 'text', connectTimeout: 12000, readTimeout: 15000 });
      return { ok: r.status >= 200 && r.status < 300, estado: r.status, url: r.url || url, tipo: cab(r.headers, 'content-type').toLowerCase(), datos: r.data };
    },
    async bajar(url, desde) {
      const r = await H.request({ url, method: 'GET', headers: { 'User-Agent': UA, 'Accept': 'image/avif,image/webp,image/*,video/*;q=0.8,*/*;q=0.5', ...(desde ? { Referer: desde } : {}) }, responseType: 'blob', connectTimeout: 12000, readTimeout: 30000 });
      const tipo = cab(r.headers, 'content-type').split(';')[0].trim().toLowerCase();
      if (r.status < 200 || r.status >= 300 || !/^(image|video)\//.test(tipo) || typeof r.data !== 'string') throw new Error('no es una imagen');
      return new Blob([aBytes(r.data)], { type: tipo });
    }
  };
})();
