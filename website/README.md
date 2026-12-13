# NP Desktop website

The static site that ships the NP Desktop download page at
<https://tauseef666-ctrl.github.io/NP-Desktop/>.

No build step, no framework and no npm. Every file here is published as-is by
`.github/workflows/pages.yml`, so the HTML reaches crawlers and social preview
bots without waiting on client-side rendering.

## Files

| Path | Purpose |
| --- | --- |
| `index.html` | Landing page, structured data, Open Graph and Twitter metadata |
| `styles.css` | Glass theme, layout and responsive rules |
| `main.js` | Header state, mobile menu, reveals, parallax, gallery, platform-aware downloads |
| `404.html` | GitHub Pages not-found page |
| `robots.txt` | Crawl rules and sitemap pointer |
| `sitemap.xml` | Canonical URL list |
| `site.webmanifest` | Installable metadata and icons |
| `assets/` | Logo, favicon, icons, OG image, fonts and screenshots |

## Preview locally

```bash
python3 -m http.server 8080 --directory website
```

Then open <http://localhost:8080/>.

## Updating a release

The release version and asset names live in two places:

1. The download URLs and version labels in `index.html`.
2. The `RELEASE` and `PLATFORMS` objects at the top of `main.js`, which rewrite
   the primary buttons for the visitor's operating system.

Change both, update the sizes shown in the download cards, and refresh the
`lastmod` values in `sitemap.xml`.

## Deployment

Pushes to `main` that touch `website/**` or the Pages workflow trigger
`.github/workflows/pages.yml`. The workflow uploads `website/` as the Pages
artifact, so anything committed inside this directory is public.

Keep `TODO.md`, local profiles and test data out of this directory.

## Credits

Screenshots are from the NP Desktop app. The typefaces are self-hosted
Space Grotesk and Inter (SIL Open Font License). NP Desktop is GPL-3.0-or-later
and is not affiliated with NewPipe, Google or YouTube.
