# t04_secrets_hygiene — no leaked credential material in the repository

## What it verifies

Every text file in the repo (`.git`, build/IDE artifacts and binaries
skipped) is scanned for leaked-secret shapes:

| pattern name      | detection                                                        |
| ----------------- | ---------------------------------------------------------------- |
| `ghp_token`       | `ghp_` followed by 20+ alphanumerics (classic GitHub PAT)         |
| `github_pat`      | `github_pat_` followed by 20+ token chars (fine-grained PAT)      |
| `aws_access_key`  | `AKIA` followed by 16 uppercase alphanumerics (AWS access key id) |
| `rsa_private_key` | full PEM armor line of an RSA private key                         |
| `private_key`     | full PEM armor line of a PKCS#8 private key                       |
| `password_literal`| `password`/`passwd`/`secret`/`token`/`pwd`/`api_key` assigned a quoted literal of 6+ characters on one line — **non-test sources only** |

The token/key patterns are anchored to their full real-world shape (long
token suffix, complete PEM armor) so documentation quoting a bare prefix or
marker name does not self-trigger; the checker's own source assembles the
armor at runtime for the same reason. The `password_literal` rule ignores
test sources (fixtures may legitimately carry dummy credentials) — the
token/key shapes are still scanned everywhere, tests included.

## Pass criteria

Zero unaccepted leak candidates. Legitimate fixtures (dummy crypto material
in tests) are allowlisted as `<path>:<pattern-name>` lines in
`rattle/allowlist.txt` after manual inspection. Currently empty — keep it
that way.
