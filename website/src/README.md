# Website sources (merged Android + Mac + Windows site)

https://tapslate.geekicool.com is the single site for all three platforms (the former
tapslate-mac / tapslate-windows subdomains were removed on 2026-12-06).

- `strings.py`: every UI string. A tuple `("a"|"m"|"w", key)` reuses the translation from the former
  Android / Mac / Windows site (`src_all/*.json`); a plain string is new English, translated into
  `tr/<lang>.json` with the LLM (tr.py).
- `python3 build.py` -> `all.json` (17 locales) + `public/index.html` (head.html + base.css + extra.css + body.html + script.js).
- Copy `public/index.html` to `../public/index.html`, then `npx wrangler deploy` from `website/`.
- Visitor OS (UA) decides which platform card / download button comes first; /android, /mac, /windows and #android/#mac/#windows jump to a card.
