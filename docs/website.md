# Project website (obfaryn.com)

The GitHub Pages site for this repository serves two things from one deployment, built by
[`.github/workflows/docs.yml`](../.github/workflows/docs.yml):

- the landing page at the site root, from [`site/`](../site) (`index.html`, `CNAME`, `.nojekyll`);
- the Dokka API documentation (English and Japanese) under `/api/`.

The workflow builds the API docs into `build/docs-pages`, then assembles `build/site` = the `site/`
root plus `build/docs-pages` copied into `build/site/api/`, and publishes `build/site`. So the
published URLs are:

| URL | Content |
| --- | --- |
| `https://obfaryn.com/` (or `https://peco2282.github.io/Obfaryn/`) | Landing page |
| `.../api/` | English API docs |
| `.../api/ja/` | Japanese API docs |

Editing the landing page is just editing `site/index.html`; the next push to `main` redeploys it.

## Going live on obfaryn.com

These steps are one-time and are performed outside the repository (DNS registrar + GitHub settings);
they are recorded here so the setup is reproducible.

### 1. Point DNS at GitHub Pages

At the DNS host for `obfaryn.com`, add the apex records for GitHub Pages:

```
# apex (obfaryn.com) — A
185.199.108.153
185.199.109.153
185.199.110.153
185.199.111.153
# apex (obfaryn.com) — AAAA
2606:50c0:8000::153
2606:50c0:8001::153
2606:50c0:8002::153
2606:50c0:8003::153
# www.obfaryn.com — CNAME
peco2282.github.io.
```

If the host supports `ALIAS`/`ANAME` at the apex, an `ALIAS obfaryn.com -> peco2282.github.io` works
in place of the four A records. These are GitHub's published Pages addresses; re-check them against
GitHub's "Managing a custom domain" documentation if a connection ever fails.

### 2. Set the custom domain on the repository

In **Settings → Pages** of `peco2282/Obfaryn`, set the custom domain to `obfaryn.com` and enable
**Enforce HTTPS** once the certificate is issued. The repository already deploys Pages from GitHub
Actions (the `docs.yml` workflow), so no source change is needed there. The `site/CNAME` file
(`obfaryn.com`) ships in the artifact, so the custom domain survives each redeploy.

A custom domain can be attached to only one GitHub Pages site across all of GitHub; `obfaryn.com` is
therefore dedicated to this repository's Pages.

### 3. (Recommended) Verify the domain for your account

In **GitHub → Settings → Pages → "Verify a domain"**, add `obfaryn.com` and create the
`_github-pages-challenge-peco2282.obfaryn.com` TXT record it shows. Verifying prevents anyone else
from taking over the domain on another GitHub account and is required for some Pages features.

### Switching README/canonical links to obfaryn.com

Until DNS is live, the READMEs point API-docs links at `https://peco2282.github.io/Obfaryn/api/`,
which always resolves. After the custom domain serves HTTPS, those links (and the `canonical` in
`site/index.html`, already set to `https://obfaryn.com/`) can be switched to `https://obfaryn.com/`.

## What this is **not**

This is the project's public OSS site only. It does not host the paid Obfaryn-Pro tier, its private
Maven repository, or any license/distribution endpoint; those are tracked separately and are not
part of this deployment.
