# Project website (obfaryn.com)

`obfaryn.com` is **self-hosted on the same nginx server as `peco2282.com`**. It serves the static
landing page; the Dokka API documentation stays on GitHub Pages and the landing links out to it.

| URL | Content | Hosted on |
| --- | --- | --- |
| `https://obfaryn.com/` | Landing page | your nginx server (from [`site/`](../site)) |
| `https://peco2282.github.io/Obfaryn/api/` | English API docs | GitHub Pages ([`docs.yml`](../.github/workflows/docs.yml)) |
| `.../Obfaryn/api/ja/` | Japanese API docs | GitHub Pages |

Editing the landing page is just editing [`site/index.html`](../site/index.html), then redeploying
it with the script below. GitHub Pages also publishes a mirror of the landing at
`https://peco2282.github.io/Obfaryn/`, but the canonical home is `obfaryn.com`.

## Going live on obfaryn.com (self-hosted)

These one-time steps run on your server and DNS host, the same way `peco2282.com` was set up.

### 1. DNS — point obfaryn.com at your server

Add an `A` record (and `AAAA` if you serve IPv6) for `obfaryn.com` → **your server's IP** (the same
host that answers for `peco2282.com`), plus `www.obfaryn.com` the same way or as a `CNAME` to
`obfaryn.com`. This is already done if `obfaryn.com` currently resolves to your box — nothing is
pointed at GitHub.

### 2. nginx — a server block and a webroot

The webroot is "where the files go": a directory nginx serves for this host.

```bash
sudo mkdir -p /var/www/obfaryn.com/html
# install the sample server block (adjust paths to your distro's convention)
sudo cp deploy/nginx/obfaryn.com.conf /etc/nginx/sites-available/obfaryn.com.conf
sudo ln -s /etc/nginx/sites-available/obfaryn.com.conf /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
```

The sample block is [`deploy/nginx/obfaryn.com.conf`](../deploy/nginx/obfaryn.com.conf): an HTTP
vhost that passes the ACME challenge and redirects to HTTPS, and an HTTPS vhost rooted at the
webroot.

### 3. HTTPS — certbot, exactly like peco2282.com

```bash
sudo certbot --nginx -d obfaryn.com -d www.obfaryn.com
```

certbot fills the `ssl_certificate*` lines into the server block and installs the auto-renewal
timer, identically to `peco2282.com`. (If you provision certs by hand with `certbot certonly`
instead, uncomment and point the `ssl_*` lines in the sample block at your
`/etc/letsencrypt/live/obfaryn.com/` paths.)

### 4. Deploy the landing page

```bash
scripts/deploy-site.sh user@your-server /var/www/obfaryn.com/html
# preview first with --dry-run; SSH_PORT / RSYNC_OPTS match your existing deploy conventions
```

[`scripts/deploy-site.sh`](../scripts/deploy-site.sh) rsyncs `site/` into the webroot. Re-run it
after editing the landing page. That is the whole publish loop for the site.

## Serving the API docs from obfaryn.com too (optional, later)

The API docs are published to GitHub Pages by `docs.yml` and the landing links to them there, so
nothing is required to keep them working. To host them under `obfaryn.com/api/` as well, build the
docs into `site/api/` before deploying — run the `docs.yml` build steps locally
(`./gradlew dokkaGeneratePublicationHtml` then the `scripts/docs-i18n/docs_i18n.py build` into
`site/api`) — then `deploy-site.sh` will sync them along with the landing. Switch the landing's
`/api/` links back to relative when you do.

## Alternative: GitHub Pages instead of self-hosting

If you ever prefer GitHub to host obfaryn.com (HTTPS is then automatic, no nginx/certbot): re-add a
`site/CNAME` file containing `obfaryn.com`, point the apex DNS at GitHub's Pages IPs
(`185.199.108–111.153`), and set the custom domain under the repository's **Settings → Pages** with
**Enforce HTTPS**. That path trades the server control (and co-hosting Pro later) for zero TLS
maintenance.

## What this is **not**

This is the project's public OSS site only. It does not host the paid Obfaryn-Pro tier, its private
Maven repository, or any license endpoint. Those can later live on this same server (a separate
nginx vhost / location), but are tracked separately and are not part of this setup.
