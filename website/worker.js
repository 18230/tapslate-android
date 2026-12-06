// Tapslate site worker: serves the single-page site with per-language paths (/ja/, /zh-Hans/ ...),
// rewriting <html lang/dir>, <head> tags and visible text server-side so each language is crawlable.
const SITE = "https://tapslate.geekicool.com";
const RTL = new Set(["ar"]);
let DICT = null, CODES = null;

async function loadIndex(env, req) {
  const r = await env.ASSETS.fetch(new Request(new URL("/index.html", req.url)));
  const html = await r.text();
  if (!DICT) {
    const m = html.match(/<script id="i18n" type="application\/json">([\s\S]*?)<\/script>/);
    DICT = JSON.parse(m[1].replace(/<\\\//g, "</"));
    CODES = Object.keys(DICT);
  }
  return html;
}

const pageUrl = (c) => SITE + (c === "en" ? "/" : `/${c}/`);

function localize(html, lang) {
  const t = (k) => DICT[lang][k] ?? DICT.en[k] ?? "";
  const rw = new HTMLRewriter()
    .on("html", { element(e) { e.setAttribute("lang", lang); e.setAttribute("dir", RTL.has(lang) ? "rtl" : "ltr"); } })
    .on("title", { element(e) { e.setInnerContent(t("meta.title")); } })
    .on("meta[data-i18n-head]", { element(e) { e.setAttribute("content", t(e.getAttribute("data-i18n-head"))); } })
    .on("[data-i18n]", { element(e) { e.setInnerContent(t(e.getAttribute("data-i18n"))); } })
    .on("[data-i18n-aria]", { element(e) { e.setAttribute("aria-label", t(e.getAttribute("data-i18n-aria"))); } })
    .on('link[rel="canonical"]', { element(e) { e.setAttribute("href", pageUrl(lang)); } })
    .on('meta[property="og:url"]', { element(e) { e.setAttribute("content", pageUrl(lang)); } })
    .on('meta[property="og:locale"]', { element(e) { e.setAttribute("content", lang.replace("-", "_")); } });
  return rw.transform(new Response(html, { headers: htmlHeaders(lang) }));
}

function htmlHeaders(lang) {
  return {
    "content-type": "text/html; charset=utf-8",
    "content-language": lang,
    "cache-control": "public, max-age=300, s-maxage=3600",
    "x-content-type-options": "nosniff",
    "referrer-policy": "strict-origin-when-cross-origin",
  };
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    let p = url.pathname;

    if (url.hostname.startsWith("www.")) { url.hostname = url.hostname.slice(4); return Response.redirect(url.toString(), 301); }

    if (p === "/robots.txt") {
      return new Response(`User-agent: *\nAllow: /\n\nSitemap: ${SITE}/sitemap.xml\n`, { headers: { "content-type": "text/plain" } });
    }
    if (p === "/sitemap.xml") {
      await loadIndex(env, req);
      const alts = CODES.map((c) => `<xhtml:link rel="alternate" hreflang="${c}" href="${pageUrl(c)}"/>`).join("") +
        `<xhtml:link rel="alternate" hreflang="x-default" href="${SITE}/"/>`;
      const urls = CODES.map((c) => `<url><loc>${pageUrl(c)}</loc>${alts}<changefreq>weekly</changefreq><priority>${c === "en" ? "1.0" : "0.8"}</priority></url>`).join("");
      return new Response(`<?xml version="1.0" encoding="UTF-8"?><urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:xhtml="http://www.w3.org/1999/xhtml">${urls}</urlset>`,
        { headers: { "content-type": "application/xml; charset=utf-8" } });
    }

    if (p === "/" || p === "/index.html") {
      const html = await loadIndex(env, req);
      return new Response(html, { headers: htmlHeaders("en") });
    }

    const seg = p.split("/")[1] || "";
    // /android, /mac, /windows (optionally /<lang>/mac) -> platform card on the merged page
    const pm = p.match(/^\/(?:([a-zA-Z-]{2,7})\/)?(android|mac|windows)\/?$/i);
    if (pm) {
      await loadIndex(env, req);
      const l = pm[1] && CODES.find((c) => c.toLowerCase() === pm[1].toLowerCase());
      return Response.redirect(pageUrl(l || "en") + "#" + pm[2].toLowerCase(), 301);
    }
    const html0 = /^[a-zA-Z-]{2,7}$/.test(seg) ? await loadIndex(env, req) : null;
    if (html0) {
      const lang = CODES.find((c) => c.toLowerCase() === seg.toLowerCase());
      if (lang) {
        if (lang === "en") return Response.redirect(SITE + "/", 301);
        if (p !== `/${lang}/`) return Response.redirect(`${SITE}/${lang}/`, 301);
        return localize(html0, lang);
      }
    }

    const res = await env.ASSETS.fetch(req);
    if (res.status === 404) return Response.redirect(SITE + "/", 302);
    if (p.startsWith("/assets/")) {
      const h = new Headers(res.headers); h.set("cache-control", "public, max-age=604800");
      return new Response(res.body, { status: res.status, headers: h });
    }
    return res;
  },
};
