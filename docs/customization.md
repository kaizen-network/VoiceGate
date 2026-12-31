---
title: Customizing the page
description: Your own name, colors, logo, texts, languages, and CSS on the voice page.
order: 4
---

# Customizing the page

There are two ways, and they work together:

- **Settings** for the name, color, fonts, and light or dark mode.
- **Files** for the logo, tab icon, texts, languages, and CSS.

Both survive updates. After a change in `.env`, run `docker compose up -d`. After a change in the `page` folder, run `docker compose restart relay`. Without Docker Compose, restart the relay.

![The voice page with an orange accent color on a dark background](images/customized.png)

## Settings

In `.env` with Docker Compose:

```
BRAND_NAME=Example Voice
BRAND_ACCENT=#e8590c
BRAND_THEME=dark
BRAND_HOME_URL=https://example.com
```

One color is enough. Backgrounds, lines, and rings take a little of it, and text on it turns black or white, whichever is easier to read. The [configuration page](configuration.md#page) lists every setting.

## Files

Put them in the `page` folder next to `compose.yaml`. Without Docker Compose, that is `page` in the relay's data folder.

```
page/
  logo.svg
  icon.svg
  custom.css
  lang/
    en.json
    es.json
```

| File | What it does |
| --- | --- |
| `logo` | Replaces the round logo at the top. `BRAND_LOGO_URL` wins if you set both. |
| `icon` | Replaces the icon in the browser tab. Without it, the icon takes your accent color. |
| `custom.css` | Your own styles, loaded after the page's. See [CSS](#css). |
| `lang/<code>.json` | Changes texts, or adds a language. |

Images can be `svg`, `png`, `webp`, `ico`, or `jpg`. A file may be up to 1 MB. The relay skips a file it cannot use and says why in its log.

### Texts

A language file only needs the texts you want to change. This `page/lang/en.json` changes two:

```json
{
  "startTitle": "Talk on Example Network",
  "startBody": "Open this page, then join the server."
}
```

The names are in [`web/lang/en.json`](../web/lang/en.json). Keep parts in curly brackets, such as `{command}`: the page fills them in.

### Languages

English and Indonesian are included. To add one, copy [`web/lang/en.json`](../web/lang/en.json) to `page/lang/`, name it after the language in lowercase (`es.json`, or `pt-br.json` for one country), and translate it. `languageName` is what players see in the list.

Players get the page in their browser's language if you have it, and can choose another at the top. Texts you did not translate are shown in English.

The messages in the game are separate. See [messages](configuration.md#messages).

### CSS

The page takes its colors from variables. This makes the background darker, together with `BRAND_THEME=dark`:

```css
:root {
  --base-bg: #101418;
  --base-surface: #181e24;
  --ink: #f2f4f6;
}
```

The variables are at the top of [`web/theme.css`](../web/theme.css), with the dark ones in [`web/dark.css`](../web/dark.css). Set the main color and the fonts with the `BRAND_` settings, because those win over your file. Your file is used in light and dark mode, so either set `BRAND_THEME` or put dark values in `@media (prefers-color-scheme: dark)`.

CSS can load files from your `page` folder's `logo` and `icon`, and images from any `https://` address. Class names can change in a new version, so check your page after an update.
