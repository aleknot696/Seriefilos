/*
 * El buzón del hogar de Mirá+.
 *
 * Cada celular de un hogar deja acá lo suyo (sus series, películas, plataformas y ritmo) y se lleva lo de los demás,
 * aunque no estén en el mismo Wi-Fi. Lo que se guarda llega cifrado con la clave del hogar (la del QR): el buzón no
 * puede leerlo. La dirección de cada hogar sale de esa clave, así que solo quien está en el hogar la conoce.
 *
 *   GET  /v1/<hogar>?desde=<ms>     lo de cada uno que cambió desde ese momento, en texto:
 *                                   "MB1 <ahora>" y una línea "<quien> <t> <lo suyo>" por persona
 *   PUT  /v1/<hogar>/<quien>        deja lo mío (texto base64url) y devuelve la hora en que quedó
 *   POST /v1/<hogar>/<quien>/hola   "sigo acá": actualiza la hora sin mandar todo de nuevo
 *
 * Las respuestas son texto (no JSON) para que el celular las lea sin librerías.
 *
 * Un hogar que nadie usa en 120 días se borra solo.
 */
import { DurableObject } from "cloudflare:workers";

const MAX_LARGO = 1000000;          // lo de cada uno, cifrado: hasta ~1 MB
const MAX_GENTE = 16;               // casilleros por hogar
const VENCE = 120 * 864e5;          // un hogar sin uso se borra a los 120 días
const HOGAR = /^[0-9a-f]{64}$/, QUIEN = /^[A-Za-z0-9_-]{4,40}$/, B64 = /^[A-Za-z0-9_-]+$/;

const texto = (t, status = 200) => new Response(t, {
  status, headers: { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" } });

export class Hogar extends DurableObject {
  async leer(desde) {
    const L = await this.ctx.storage.list({ prefix: "m:" }), m = [];
    for (const [k, v] of L) if (v && v.t >= desde) m.push({ m: k.slice(2), t: v.t, d: v.d });
    return { ahora: Date.now(), m };
  }

  async dejar(quien, d) {
    const k = "m:" + quien;
    if (!(await this.ctx.storage.get(k)) && (await this.ctx.storage.list({ prefix: "m:" })).size >= MAX_GENTE) return { error: "lleno" };
    const t = Date.now();
    await this.ctx.storage.put(k, { t, d });
    await this.vencer(t);
    return { t };
  }

  async hola(quien) {
    const k = "m:" + quien, v = await this.ctx.storage.get(k);
    if (!v) return { error: "no" };
    const t = Date.now();
    await this.ctx.storage.put(k, { t, d: v.d });
    await this.vencer(t);
    return { t };
  }

  async vencer(t) { try { await this.ctx.storage.setAlarm(t + VENCE); } catch (e) { } }

  async alarm() { await this.ctx.storage.deleteAll(); }
}

export default {
  async fetch(req, env) {
    const u = new URL(req.url), p = u.pathname.split("/").filter(Boolean);
    if (p.length === 0 && req.method === "GET") return new Response("Mirá+ buzón\n", { headers: { "content-type": "text/plain; charset=utf-8" } });
    if (p[0] !== "v1" || !HOGAR.test(p[1] || "")) return texto("no\n", 404);
    const caja = env.HOGAR.get(env.HOGAR.idFromName(p[1]));

    if (p.length === 2 && req.method === "GET") {
      const desde = Math.max(0, Number(u.searchParams.get("desde")) || 0);
      const r = await caja.leer(desde);
      return texto("MB1 " + r.ahora + "\n" + r.m.map(x => x.m + " " + x.t + " " + x.d + "\n").join(""));
    }
    if (p.length >= 3 && !QUIEN.test(p[2])) return texto("quien\n", 400);
    if (p.length === 3 && req.method === "PUT") {
      const largo = Number(req.headers.get("content-length") || 0);
      if (largo > MAX_LARGO) return texto("largo\n", 413);
      const d = (await req.text()).trim();
      if (d.length > MAX_LARGO) return texto("largo\n", 413);
      if (!B64.test(d)) return texto("formato\n", 400);
      const r = await caja.dejar(p[2], d);
      return r.error ? texto(r.error + "\n", 409) : texto(r.t + "\n");
    }
    if (p.length === 4 && p[3] === "hola" && req.method === "POST") {
      const r = await caja.hola(p[2]);
      return r.error ? texto(r.error + "\n", 404) : texto(r.t + "\n");
    }
    return texto("no\n", 404);
  },
};
