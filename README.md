Use [DeepSeek Harness](https://www.npmjs.com/package/@deepseek-ai/dsh) from your Android phone: chat, answer approvals, send photos and files, and dictate messages. This repository holds the desktop plugin and the [Android app](https://github.com/shiningsun/dsh-pocket/tree/main/android).

**Requires [Tailscale](https://tailscale.com)**, which privately connects the phone to this computer. Its Personal plan is free for non-commercial use. No other server or account is involved.

## Install

You need DSH (tested with `0.2.2-rc.5` and `0.4.0-rc.1`) and Android 12 or later.

```sh
dsh plugin --profile web add github:shiningsun/dsh-pocket
```

Restart DSH, then follow the steps below.

To update an installed plugin, run this and then restart DSH (running `add` again keeps the old version):

```sh
dsh plugin --profile web update @local/dsh-pocket
```

## Set up (free)

1. Install Tailscale on this computer from [tailscale.com/download](https://tailscale.com/download). Sign in with an account you already have, such as Google; this creates your Tailscale account.
2. Install Tailscale on your phone from Google Play and sign in with the **same account**.
3. Fill in **Phone access** on this plugin's page. Each **i** button shows where to find the value.
4. On this computer, run `tailscale serve --bg --https=8443 41887`. If asked to enable HTTPS, approve it. This lists your computer's `ts.net` name in public certificate logs.
5. Download the app from [Releases](https://github.com/shiningsun/dsh-pocket/releases/latest), open the APK on your phone and allow the install. Then connect to `https://<your-computer>.<your-tailnet>.ts.net:8443`.

**More than one computer:** repeat these steps on each, then in the app tap the computer name at the top of the sidebar and choose **Add a computer**. You are notified about the selected computer only.

To turn it off, run `tailscale serve --https=8443 off`. Do not use Tailscale Funnel.

## Before you use it

- **A connected phone can do whatever a DSH session can**, including running commands on this computer. Nothing limits what a phone message may trigger. Check your DSH permission preset: with full access, it acts without asking.
- Every device signed in to the allowed Tailscale account is accepted. There is no separate password or pairing, so remove lost devices in Tailscale.
- Other programs on this computer could reach the plugin's local port and pose as your login.

DSH Pocket is an independent project, not affiliated with or endorsed by DeepSeek or Tailscale. MIT licensed; see [third-party notices](https://github.com/shiningsun/dsh-pocket/blob/main/THIRD_PARTY_NOTICES.md).
