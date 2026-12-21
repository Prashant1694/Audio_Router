# Audio Router server

The free backend for Audio Router calls:

- **Cloudflare Worker, Free plan (`worker\`):** sign-up, the people list, call setup (offer/answer and ICE candidates over a WebSocket), call timeouts, and TURN relay credentials. It keeps its data in two Durable Objects, which `npx wrangler deploy` creates for you. The API is described at the top of `worker\src\index.js`.
- **Firebase, Spark plan (no card):** used **only** to send the ring and cancel push notifications (Firebase Cloud Messaging). You don't need Firestore or Firebase Authentication.

The commands are for Windows PowerShell, starting in the repo folder.

## 1. Firebase (push notifications only)

1. Open the [Firebase console](https://console.firebase.google.com/) and create a new project. Google Analytics is optional. Stay on the no-cost **Spark** plan, which needs no payment details.
2. **Android app:** on the **Project Overview** page, click the **Android** icon (or **Add app**).
   - Enter the package name `com.audiorouter.app` and click **Register app**.
   - Download `google-services.json` and save it in this repo's `app\` folder, next to `app\build.gradle.kts`.
   - Skip the console's remaining SDK steps. The app's Gradle files take care of them.
3. **Service account key (private):** go to **Project settings** (gear icon) > **Service accounts**. Click **Generate new private key**, then **Generate key**.
   - Keep the downloaded JSON file outside this repo, and never share or commit it. It gives full access to your Firebase project.
   - The server reads your project ID from this file, so there is nothing else to copy.

That's all for Firebase. Don't set up Firestore or Authentication.

## 2. Cloudflare

1. **TURN key (recommended):** TURN relays a call when the two phones can't connect directly, which happens on some mobile networks.
   - In the Cloudflare dashboard, go to [**Realtime** > **TURN Server**](https://dash.cloudflare.com/?to=/:account/realtime/turn) and create a TURN key.
   - Copy the **key ID** and the **API token**. The token is shown only once.
   - You can skip this step, for example if Cloudflare asks for a payment method. Calls then use STUN only, which works on most Wi-Fi but can fail on some mobile networks.
2. Install the tools and sign in. A browser window opens; allow access.
   ```powershell
   cd server\worker
   npm install
   npx wrangler login
   ```
3. Deploy:
   ```powershell
   npx wrangler deploy
   ```
   - If it asks to register a workers.dev subdomain, answer yes and pick a name.
   - The output shows your URL, like `https://audio-router.<your-subdomain>.workers.dev`.
   - Wrangler may show a banner about a newer `cf` CLI. You can ignore it.
4. Add the three secrets. Replace the path with the real location of the key file from Firebase step 3.
   ```powershell
   Get-Content "C:\path\to\your-firebase-adminsdk-key.json" -Raw | npx wrangler secret put FIREBASE_SERVICE_ACCOUNT
   npx wrangler secret put TURN_KEY_ID
   npx wrangler secret put TURN_KEY_API_TOKEN
   ```
   The first command sends the whole key file without showing it. Each of the last two asks for a value: paste the TURN key ID, then the TURN API token, and press Enter. If you skipped the TURN key, skip those two commands.
5. **Health check:** open your URL in a browser, for example `https://audio-router.<your-subdomain>.workers.dev/`. You should see:
   ```
   {"ok":true,"service":"audio-router","push":true,"turn":true}
   ```
   - `"push":false` means the `FIREBASE_SERVICE_ACCOUNT` secret is missing or isn't the whole key file. Run the `Get-Content` command again.
   - `"turn":false` means the TURN secrets aren't set. Calls still work, with STUN only.
6. In the repo's root `gradle.properties`, fill in the `audioRouter.serverUrl=` line with your URL and no trailing slash:
   ```
   audioRouter.serverUrl=https://audio-router.<your-subdomain>.workers.dev
   ```

## What the free plans cover

- **Cloudflare Workers Free:** 100,000 requests a day, plus Durable Objects with SQLite storage (100,000 requests a day and 5 GB). A call uses a few dozen requests, so this is far more than one family or group of friends needs. If a daily limit is reached, requests fail until midnight UTC. The Free plan never charges you.
- **Cloudflare TURN:** the first 1,000 GB a month are free. Most calls connect directly and don't use TURN at all; a relayed voice call uses roughly 90 to 175 MB an hour, so 1,000 GB is about 5,700 to 11,000 relayed hours.
- **Firebase Spark:** push notifications (FCM) are free.
- The server holds at most 500 people. Anyone who has your server URL can sign up, so share the app only with people you know.

## Updates and troubleshooting

- **Changed the Worker code?** Run `npx wrangler deploy` again in `server\worker`. The secrets and all data stay.
- **"running scripts is disabled on this system"?** Type `npx.cmd` instead of `npx`.
- **Calls fail with ring `failed`, reason `fcm_auth`?** Check the `FIREBASE_SERVICE_ACCOUNT` secret. In Firebase, under **Project settings** > **Cloud Messaging**, check that **Firebase Cloud Messaging API (V1)** is enabled.
- **Sign-up fails with `push_sender_mismatch`?** The app's `google-services.json` and the service-account key come from different Firebase projects.
- **Sign-up fails with `server_not_configured`?** The `FIREBASE_SERVICE_ACCOUNT` secret is missing. See step 2.4.
- **Logs:** run `npx wrangler tail`, or open the Worker under **Workers & Pages** in the Cloudflare dashboard.
- **Tests on your computer (no Cloudflare or Google account needed):** run `npm test` in `server\worker` for the quick tests, and `npm run test:integration` for a full local run of the server. The full run takes about 1.5 minutes.
