# The Taillight server

The free backend for Taillight (called Audio Router up to version 0.6; the Worker keeps its name, `audio-router`, so its address stays the same):

- **Cloudflare Worker, Free plan (`worker\`):**
  - sign-up, and contacts by friend code;
  - messages and files, which the phones encrypt end to end: the server keeps them only until the other phone has them (at most 30 days) and can't read them;
  - call setup (offer/answer and ICE candidates over a WebSocket) and call timeouts;
  - group calls and group rides (who's in, and passing their connection details between the phones);
  - live rides: passing the rider's position on to the people they chose. The phones encrypt it, so the server can't read it, and it's deleted when the ride ends;
  - TURN relay credentials.

  It keeps its data in five kinds of Durable Objects, which `npx wrangler deploy` creates for you. The API is described at the top of `worker\src\index.js`.
- **Firebase, Spark plan (no card):** used **only** to send the push notifications that wake a phone for a call, a message or an invitation (Firebase Cloud Messaging). You don't need Firestore or Firebase Authentication.

The commands are for Windows PowerShell, starting in the repo folder.

## 1. Firebase (push notifications only)

1. Open the [Firebase console](https://console.firebase.google.com/) and create a new project. Google Analytics is optional. Stay on the no-cost **Spark** plan, which needs no payment details.
2. **Android app:** on the **Project Overview** page, click the **Android** icon (or **Add app**).
   - Enter the package name `com.audiorouter.com` exactly and click **Register app**. Firebase can't change it later: if it's wrong, add another Android app with the right name and download its file.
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
   - The last lines show your server's address, like `https://audio-router.<your-subdomain>.workers.dev`. It starts with the Worker's name, `audio-router.`. The shorter `https://<your-subdomain>.workers.dev` shown while registering doesn't open anything.
   - Wrangler may show a banner about a newer `cf` CLI. You can ignore it.
4. Add the three secrets. In the first command, replace the example path with the real location of the key file from Firebase step 3: in File Explorer, right-click the file, choose **Copy as path**, and paste it over the example path, quotes included.
   ```powershell
   Get-Content "C:\path\to\your-firebase-adminsdk-key.json" -Raw | npx wrangler secret put FIREBASE_SERVICE_ACCOUNT
   npx wrangler secret put TURN_KEY_ID
   npx wrangler secret put TURN_KEY_API_TOKEN
   ```
   The first command sends the whole key file without showing it. If it says `Cannot find path`, the path is wrong and the secret was saved empty: fix the path and run it again. Each of the last two then shows `Enter a secret value:`. Paste the value from the Cloudflare dashboard there (the key ID, then the API token) and press Enter. It stays hidden as you paste. If you skipped the TURN key, skip those two commands.
5. **Health check:** open your URL in a browser, for example `https://audio-router.<your-subdomain>.workers.dev/`. You should see:
   ```
   {"ok":true,"service":"audio-router","version":5,"push":true,"turn":true}
   ```
   - `"push":false` means the `FIREBASE_SERVICE_ACCOUNT` secret is missing or isn't the whole key file. Run the `Get-Content` command again.
   - `"turn":false` means the TURN secrets aren't set. Calls still work, with STUN only.
   - `"turn":true` means both TURN secrets are set, but it can't check that they're right. See **Is TURN working?** below.
6. In the repo's root `gradle.properties`, fill in the `audioRouter.serverUrl=` line with your URL and no trailing slash:
   ```
   audioRouter.serverUrl=https://audio-router.<your-subdomain>.workers.dev
   ```

## What the free plans cover

- **Cloudflare Workers Free:** 100,000 requests a day, plus Durable Objects with SQLite storage (100,000 requests a day and 5 GB). A call uses a few dozen requests and a message a few, so this is far more than one family or group of friends needs. Group rides and live rides keep a connection open, but its keep-alive pings don't count, and the positions of a live ride count as one request for every 20. Messages and files waiting to be delivered use the storage (each person's waiting files are capped at 64 MB). If a daily limit is reached, requests fail until midnight UTC. The Free plan never charges you.
- **Cloudflare TURN:** the first 1,000 GB a month are free. Most calls connect directly and don't use TURN at all; a relayed voice call uses roughly 90 to 175 MB an hour, so 1,000 GB is about 5,700 to 11,000 relayed hours.
- **Firebase Spark:** push notifications (FCM) are free.
- The server holds at most 500 people. Anyone who has your server URL can sign up, but they can only reach people who added them with a friend code. Share the app only with people you know.

## Updates and troubleshooting

- **Changed the Worker code, or got a new version of the app?** Run `npx wrangler deploy` again in `server\worker`. The secrets and all data stay. The health check then shows `"version":5`. With version 4, everything works except live rides. With version 3, calls ring but messages, new contacts and group invitations only show once the app is opened. With anything older, the app's People tab says "The server needs updating".
- **Updating from version 1 (everyone listed, calls only):** the deploy adds the message and group objects by itself. Accounts carry over, and on a server with at most 60 people, everyone already signed up becomes contacts with everyone else, so existing groups keep working. New people are added with friend codes.
- **Typed a wrong secret value?** In `server\worker`, run the same `npx wrangler secret put` command again and paste the right value. It replaces the old one and the Worker uses it right away, so there's nothing to delete or redeploy. `npx wrangler secret list` shows which secrets are set (names only, never values). `npx wrangler secret delete NAME` removes a secret you named wrongly.
- **Is TURN working?** Run `npx wrangler tail` in `server\worker`, then make a call. A line with `TURN unavailable` means the TURN key ID or API token is wrong: enter it again as above.
- **"running scripts is disabled on this system"?** Type `npx.cmd` instead of `npx`.
- **Calls fail with ring `failed`, reason `fcm_auth`?** Check the `FIREBASE_SERVICE_ACCOUNT` secret. In Firebase, under **Project settings** > **Cloud Messaging**, check that **Firebase Cloud Messaging API (V1)** is enabled.
- **Sign-up fails with `push_sender_mismatch`?** The app's `google-services.json` and the service-account key come from different Firebase projects.
- **Sign-up fails with `server_not_configured`?** The `FIREBASE_SERVICE_ACCOUNT` secret is missing. See step 2.4.
- **Logs:** run `npx wrangler tail`, or open the Worker under **Workers & Pages** in the Cloudflare dashboard.
- **Tests on your computer (no Cloudflare or Google account needed):** run `npm test` in `server\worker` for the quick tests, and `npm run test:integration` for a full local run of the server. The full run takes about 1.5 minutes.
