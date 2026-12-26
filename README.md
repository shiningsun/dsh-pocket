Lets your Android phone use this desktop's DSH over Tailscale. Fill in **Phone access** below, then run `tailscale serve --bg --https=8443 41887` on this computer. Do not use Funnel.

To turn it off: `tailscale serve --https=8443 off`. Developer notes are in `DEVELOPMENT.md`.
