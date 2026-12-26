Chat with DSH and answer its approvals from your Android phone.

**Requires [Tailscale](https://tailscale.com)**, which privately connects the phone to this computer. Its Personal plan is free for non-commercial use.

**Set up (free)**

1. Install Tailscale on this computer from [tailscale.com/download](https://tailscale.com/download). Sign in with an account you already have, such as Google; this creates your Tailscale account.
2. Install Tailscale on your phone from Google Play and sign in with the **same account**.
3. Fill in **Phone access** on this plugin's page. Each **i** button shows where to find the value.
4. On this computer, run `tailscale serve --bg --https=8443 41887`. If asked to enable HTTPS, approve it. This lists your computer's `ts.net` name in public certificate logs.
5. In the phone app, connect to `https://<your-computer>.<your-tailnet>.ts.net:8443`.

To turn it off, run `tailscale serve --https=8443 off`. Do not use Tailscale Funnel.
