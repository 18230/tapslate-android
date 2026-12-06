# Tapslate website

Single-page site (public/index.html, 17 languages inline) served by a Cloudflare Worker (worker.js) at https://tapslate.geekicool.com.
The Worker serves /<lang>/ paths with lang, dir, head tags and text rendered server-side for SEO, plus sitemap.xml and robots.txt.

Deploy: cd website && npx wrangler deploy

Sources for the page live in src/ (see src/README.md). The site covers Android, Mac and Windows.
