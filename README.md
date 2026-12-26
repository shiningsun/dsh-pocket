# Android companion (desktop plugin)

A Host-only DSH bundle that serves the mobile API on `127.0.0.1:41887`. Built against DSH `0.2.2-rc.5`.

## Build and test

```sh
pnpm install
pnpm typecheck
pnpm test
pnpm build
```

Tests use a fake Host, so also check behavior in a real DSH after changes.

## Configure

The plugin does not activate until both values are set:

| Field | Value |
|---|---|
| `allowedLogin` | Your Tailscale login, as shown by `tailscale status` |
| `publicHost` | This desktop's tailnet name and Serve port, such as `desktop.tailnet.ts.net:8443` |

Set them in your profile's patch layer (an entry with `id: dsh-android-companion` and a complete `config`), after installing this directory through **Plugins** > **Add plugin**.

Other fields: `port` (41887), `maxRequestBodyBytes` (262144), `maxPromptChars` (32768), `maxSseClients` (16), `maxQueuedBytesPerClient` (1048576), `sseHeartbeatMs` (15000), `stateDir` (`$DSH_HOME/android-companion`).

## Expose it to the tailnet

```sh
tailscale serve status
tailscale serve --bg --https=8443 41887
```

Do not use Funnel. To roll back, run `tailscale serve --https=8443 off` and remove the plugin in DSH.

The compiled `dist/` is committed so the plugin installs without a build step. Rebuild it after changing `src/`.
