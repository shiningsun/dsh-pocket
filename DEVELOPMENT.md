# Android companion (desktop plugin)

A DSH bundle that serves the mobile API on `127.0.0.1:41887`, with a settings section on its page under **Plugins**. Built against DSH `0.2.2-rc.5`.

```sh
pnpm install
pnpm typecheck
pnpm test
pnpm build
```

Tests use a fake Host, so also check behavior in a real DSH after changes. The compiled `dist/` is committed to the published repository so the plugin installs without a build step. `client/client.js` is served as written.

## Configuration

`allowedLogin`, `publicHost`, `publicPort` (8443) and `maxUploadBytes` are edited on the settings page and apply without a restart. While either of the first two is blank, every request is refused.

Set in the profile's patch layer only: `port` (41887), `maxRequestBodyBytes` (262144), `maxPromptChars` (32768), `maxSseClients` (16), `maxQueuedBytesPerClient` (1048576), `sseHeartbeatMs` (15000), `stateDir` (`$DSH_HOME/android-companion`).
