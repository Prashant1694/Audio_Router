# Audio Router

A personal Android calling app that uses **one device as the microphone and another as the speaker**, for example a Bluetooth helmet's mic with wired or USB-C earphones.

Android's own call routing always pairs the mic with the output device, and a third-party app can't re-route other apps' calls (SIM, WhatsApp). So this app carries its own calls, between phones that have it, and routes its own audio streams.

## Status

| Phase | What | State |
|---|---|---|
| 1 | Routing engine + **Routing Lab** (live mic → output test) | Done: split routing confirmed on a real phone (see [Tested phones](#tested-phones)) |
| 2 | App-to-app calls: ringing, HQ voice, split routing, sound controls | Built and unit-tested. Needs the free server set up (below), then a test call between two phones |

## Set up calling (once, free)

Calls need a small free backend, and no payment card:

- **Cloudflare** runs the server (a Worker). It handles sign-up, the people list and call setup, and gives out relay addresses for networks that block direct calls.
- **Firebase** is used only to ring the other phone (Cloud Messaging). There's no Firebase database or sign-in to set up.

1. **Server:** follow [server/README.md](server/README.md). At the end you have:
   - `google-services.json` in the `app\` folder;
   - your Worker's address in `gradle.properties` (`audioRouter.serverUrl=https://…workers.dev`).
2. **Build** the app from this folder:
   ```powershell
   .\gradlew.bat assembleDebug
   ```
   The app is `app\build\outputs\apk\debug\app-debug.apk`.
3. **Install** that APK on your phone and on the phones of the people you want to call. Android asks to allow installing from your file manager or chat app the first time.
   - Build updates on the same PC: Android only installs an update signed with the same key. If an update refuses to install, uninstall the old app first.
4. **First start**, on each phone: enter a name, then allow the microphone, nearby devices (Bluetooth) and notifications. On Android 14 and newer, also allow **full-screen calls** if the app asks, so incoming calls show over the lock screen.

Without step 1 the app still opens, with the Routing Lab and sound settings.

## Making calls

- **Call:** tap the green button next to a name. Everyone who has opened the app and entered a name is listed. Tap **Refresh** to see people who joined since.
- **"Calling…" turns into "Ringing…"** once the other phone has actually received the call.
- **Incoming calls** ring like normal calls, also with the screen off or the app closed: full-screen over the lock screen, or a notification with Answer and Decline.
- **During a call:**
  - pick the mic and the sound device (✓ marks what the phone is really using);
  - mute;
  - adjust the sound under **Sound**.

  Changes apply instantly.
- **Defaults:** **Settings** sets which kind of mic and sound calls use. It starts as helmet mic + earphones. If a device isn't connected, the call uses the next best one: earphones, then Bluetooth, then the phone.
- Calls keep running with the screen off (phone in pocket, helmet on). A notification shows the call with a Hang up button.

## Sound controls

Under **Settings → Call sound**, or **Sound** during a call. Saved for the next call.

| Control | What it does |
|---|---|
| Volume boost | Up to +12 dB on the other person's voice, beyond the phone's maximum. A limiter stops it from distorting. |
| Bass / Clarity / Treble | ±6 dB at 200 Hz / 2.5 kHz / 6 kHz. Clarity is where speech consonants are: raise it to understand words over wind and engine noise. |
| Even out loud and quiet | Lifts a soft voice and tames a loud one. |
| Wind filter | Cuts wind buffeting and engine rumble below 150 Hz from your mic before it is sent. On by default. |
| Mic boost | Up to +12 dB on your own voice, if the other person hears you too quietly. |

All of it runs inside the call's own audio path, in 10 ms blocks, and adds no delay.

## Quality and delay

- **Voice:** Opus at 48 kHz (full band) and 64 kbps, with error correction against lost packets.
- **Path:** the audio goes directly between the two phones when the networks allow it, which is the lowest delay. Otherwise it goes through Cloudflare's relay (TURN).
- **Delay:** the receive buffer is kept short. The app asks Wi-Fi not to power-save during calls; Android 14 and newer honour that only while the screen is on.
- **Network changes:** the call survives switching between Wi-Fi and mobile data. It shows "Reconnecting…" for a moment.
- **Bluetooth limit:** a Bluetooth headset's mic (the helmet) works through the Bluetooth hands-free profile. That profile carries 16 kHz audio at best, often 8 kHz. So the other person hears your helmet mic at good phone-call quality, not full HQ. Everything you *hear* in wired or USB-C earphones is full band.
- The call screen shows the connection: direct or relay, ping, packet loss.

## Cost

Everything stays inside free tiers.

- **Cloudflare Workers Free:** 100,000 requests a day, for the Worker and for its call objects (Durable Objects) separately.
  - Setting up a call takes roughly 10–30 requests, so that's thousands of calls a day.
  - Call length doesn't matter: once connected, the audio doesn't pass through the Worker.
- **TURN relay:** 1,000 GB a month free.
  - A relayed call uses roughly 90–175 MB an hour, which works out to about 5,700–11,000 relayed hours a month.
  - Many calls connect directly and don't use the relay at all.
- **Firebase Spark:** only Cloud Messaging (the ring), which is free.

## If something goes wrong

- **Signing in fails:** the message says why.
  - "Couldn't reach the server": check the internet and the address in `gradle.properties`, then rebuild.
  - "isn't fully set up" or "different Firebase project": see the server README's checks.
- **The other phone doesn't ring:**
  - Check that it allowed notifications.
  - Check that the person has opened the app once since installing.
  - If their home screen says "This phone can't be called yet", Google Play services on that phone needs updating.
  - Some phones stop background apps aggressively. Set the app's battery usage to **Unrestricted** in Android's app settings.
- **Calls stay on "Connecting…" and then fail:** one of the networks blocks direct connections. Set up the TURN key (server README).
- **Wrong mic or output:** pick the device on the call screen. Check that the ✓ is on the device you chose. The **Routing Lab** (Settings → Tools) tests a mic and output pair without a call.
- **Anything else:** Settings → Tools → **Copy call log**, and share it.

## Testing a phone with the Routing Lab

1. Connect the helmet over Bluetooth and plug in the wired earphones.
2. Open the app (Settings → Tools → Routing Lab) and allow Microphone, Nearby devices and Notifications.
3. Pick **Bluetooth headset mic** (the helmet) and **Wired earphones** (or **USB / USB-C earphones**), keep **Call mode**, and tap **Start test**.
4. Talk. You should hear yourself in the earphones, slightly delayed. Tap the helmet mic: the thump should be loud. If it's faint, the phone's own mic is being used.
5. If the sound comes out of the helmet, or the phone mic is used, stop and try the other two methods.
6. Tap **Copy report**, fill in "What I heard", and share it.

The status card shows what you asked for and where the phone says it sent each stream (✓ or ✗). Your ears are the final judge, because some phones report one thing and do another.

## Tested phones

| Phone | Android | Mic → sound | Result |
|---|---|---|---|
| Google Pixel 10 Pro | 17 (API 37) | Bluetooth helmet mic → USB-C earphones | ✓ Splits with all three methods, by ear and by the phone's routing report |

The split only has to work on the phone the helmet is paired with. The person at the other end of a call can use any Android phone (8.0 or newer).

## Known limits

- Both people need this app, on Android. There is no iPhone version.
- The helmet's call button can't answer these calls. Android only sends that button to the phone's own calling system, which this app deliberately doesn't use, because it would take over the audio routing. Answer on the phone, the lock screen or the notification.
- Calls are one-to-one: no group calls.
- One server holds up to 500 people.
- Anyone who has your build of the app can sign up and call the people on it, because the server's address is inside the app. Share the APK only with people you want to reach you.

## Build details

- Android 8.0+ (API 26). Android 12+ uses the modern call-routing API (`setCommunicationDevice`); Android 8–11 uses the legacy Bluetooth SCO API.
- Unit tests: `.\gradlew.bat testDebugUnitTest` (sound filters, limiter, leveler, Opus settings, server messages).
- Android Studio: File → Open → this folder.

## Project layout

```
app/src/main/java/com/audiorouter/
  Graph.kt                   app-wide singletons
  audio/                     routing engine
    AudioEndpoint.kt         device model and labels
    AudioEndpointCatalog.kt  live list of connected mics and outputs
    CallAudioLink.kt         call mode + Bluetooth call link (SCO / LE Audio)
    RoutePreferences.kt      default mic/sound kinds, with fallbacks
    fx/                      call sound: EQ, leveler, limiter, wind filter
  call/                      calls
    CallManager.kt           call state machine: ring, answer, connect, reconnect, hang up
    CallEngine.kt            WebRTC set-up, sound processing hooks, connection stats
    CallAudioRouter.kt       pins the call's mic and sound streams to their devices
    CallService.kt           keeps calls running with the screen off; notification buttons
    CallNotifications.kt     incoming, ongoing and missed-call notifications
    NetworkWatcher.kt        notices Wi-Fi ↔ mobile data switches mid-call
    Tones.kt                 ringtone and ringback tone
    Sdp.kt                   Opus HQ settings
  data/                      talking to the server
    ServerApi.kt             sign-up, people list, call setup, relay addresses (HTTPS)
    CallSignaling.kt         one call's live updates (WebSocket) and messages
    Account.kt               your name and this phone's server id
  push/PushService.kt        receives ring/cancel push messages
  lab/                       Routing Lab
  ui/                        Compose screens
server/
  worker/                    Cloudflare Worker: sign-up, people, calls (Durable Objects), ringing, relay
```
#   A u d i o _ R o u t e r  
 