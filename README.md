Lets your Android phone use this desktop's DSH over Tailscale. Fill in **Phone access** below, then run `tailscale serve --bg --https=8443 41887` on this computer. With a Tailscale IP (100.x.y.z) as the address, skip that command: the plugin listens on the IP itself. Do not use Funnel.

To turn it off: `tailscale serve --https=8443 off`. Developer notes are in `DEVELOPMENT.md`.
