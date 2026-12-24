# <img src="docs/icon.svg" width="48" alt=""> Taillight

A free Android app for riders and their people: calls, messages, and rides that friends can follow live on a 3D map. It also does a job most phones can't do: **use one device as the microphone and another as the speaker**, for example a Bluetooth helmet's mic with wired or USB-C earphones.

Android's own call routing always pairs the mic with the output device, and a third-party app can't re-route other apps' calls (SIM, WhatsApp). So Taillight carries its own calls and messages, between phones that have it, and routes its own audio streams.

Up to version 0.6 the app was called **Audio Router**. The code, the package name (`com.audiorouter.com`) and the server's address still are, so updates install over the old app and everything keeps working.

Everything is free: the app, and the small server it needs (Cloudflare and Firebase free plans, no payment card).

## What it does

| | |
|---|---|
| **Calls** | Split routing (helmet mic + earphones), full-band HQ voice, sound controls, recording with the other person's OK, a voice message when they don't answer, a data saver |
| **Messages** | Text, voice notes, photos, videos, stickers and your location, encrypted end to end; they wait on the server until the other phone is online |
| **Ride mode** | Says who's calling, answers favourites by itself, reads messages aloud, voice replies, the helmet's button, crash detection with a help alert, "reached home safely" |
| **Live rides** | The people you choose follow your ride on a 3D map: your bike moving with you, your speed, exactly where you are, and the way since the start |
| **Ride reports** | When you end a ride: the way on the map with a replay, distance, times, speeds, climbs and stops, and a picture to share |
| **Stickers** | A pack of its own, your WhatsApp stickers, sticker files, and the ones from your keyboard |
| **Group rides and calls** | Up to 6 people talking at once, like an intercom; on rides, a radar and the 3D map show where everyone is |
| **People** | Only your contacts can reach you: add them with your friend code, a QR code or a link |

## Set up (once, free)

The app needs a small free backend:

- **Cloudflare** runs the server (a Worker): sign-up, contacts, messages, call and group-call setup, and relay addresses for networks that block direct calls.
- **Firebase** is used only to wake the other phone (Cloud Messaging). There's no Firebase database or sign-in to set up.

1. **Server:** follow [server/README.md](server/README.md). At the end you have:
   - `google-services.json` in the `app\` folder;
   - your Worker's address in `gradle.properties` (`audioRouter.serverUrl=https://…workers.dev`).
2. **Build** the app from this folder:
   ```powershell
   .\gradlew.bat assembleDebug
   ```
   The app is `app\build\outputs\apk\debug\app-debug.apk`.
3. **Install** that APK on your phone and on the phones of the people you want to reach. Android asks to allow installing from your file manager or chat app the first time.
   - Updates built on the same PC install over the old app and keep everything. Android only accepts an update signed with the same key: if an update refuses to install, uninstall the old app first (that deletes its chats).
4. **First start**, on each phone: enter a name, then allow the microphone, nearby devices (Bluetooth) and notifications. On Android 14 and newer, also allow **full-screen calls** if the app asks, so incoming calls show over the lock screen.

Without step 1 the app still opens, with the Routing Lab and sound settings.

**Updating from an older version?** Run `npx wrangler deploy` again in `server\worker` (see the server README), then open the Worker's address in a browser: this version of the app goes with `"version":5`. With version 4, everything works except live rides (the app says that the server needs updating for them). With version 3, messages and invitations only arrive once the app is opened; with anything older, the People tab says "The server needs updating". Calls keep working either way.

## People

You can only call, message and ride with your contacts, and only they see when you were last online.

- **Add someone:** People tab → **Add people** (the person icon). Either show your QR code and let them scan it, scan theirs, type their friend code (8 letters and digits, like `K7QM-4XPT`), or share your link. Either way you both become contacts.
- **Remove someone:** open their chat → tap their name → **Remove**. It ends the contact on both phones.
- **New friend code:** on the Add people screen. The old code stops working, so people who have it can't add you any more.
- **Favourites** (the star on someone's page) are answered by themselves while you ride, and come first in the app's shortcuts.
- **Moving to a new phone:** Settings → **Move to a new phone** shows a QR code that the new phone scans. Your contacts and friend code come along; chat history doesn't (signing out of the old phone deletes it there).

## Calls

- **Call:** tap the green button next to a name, or in their chat.
- **"Calling…" turns into "Ringing…"** once the other phone has actually received the call.
- **Incoming calls** ring like normal calls, also with the screen off or the app closed: full-screen over the lock screen, or a notification with Answer and Decline.
- **During a call:**
  - tap **Mic** or **Sound** to pick the device (**In use** marks what the phone is really using);
  - mute; adjust the sound with the **Sound** button (changes apply instantly);
  - **Messages** opens your chat with them, to send your location, a photo or a video while you talk. The bar at the top of the chat brings you back to the call;
  - **Record the call** asks the other person first. The recording stays on your phone (Settings → **Recordings**, where you can play, share or delete it), and both chats get a note that the call was recorded. Either of you can stop it.
- **No answer?** The call screen offers **Leave a voice message**: the chat opens already recording, and the message reaches them as soon as their phone is online.
- **Defaults:** the **Audio** tab sets which kind of mic and sound calls use. It starts as helmet mic + earphones. If a device isn't connected, the call uses the next best one: earphones, then Bluetooth, then the phone.
- Calls keep running with the screen off (phone in pocket, helmet on). A notification shows the call with a Hang up button.
- **Data saver:** Settings → Calls → **Use less data**. Calls then use a third of the mobile data or less, with voice that is a little less full. It applies from the next call, and to group calls and rides too.

## Messages

- Text, **voice notes** (tap the mic button; up to 5 minutes), **photos** (sent at up to 1600 pixels), **videos** (up to 3 minutes) and **your location** (a map link).
- **Videos** are made smaller on your phone before they're sent: about 15 MB a minute, and hardly ever more than 20 MB in all. The place where they were filmed is left out, and HDR videos are turned into normal colours, so they look right on every phone. You can leave the app meanwhile: sending goes on by itself, and picks up where it stopped after a lost connection or a restart. With **Use less data** on, videos are smaller still, and those sent to you wait for Wi-Fi or a tap.
- **Encrypted end to end:** the server only passes them on and can't read them. Each phone makes its own key when it signs up.
- **Offline is fine:** messages and files wait on the server until the other phone is online, for up to 30 days, and are deleted from the server once delivered. What you send without a connection goes out when you're back online.
- **Stickers:** the sticker button in the message box opens them in place of the keyboard. Tap one to send it; hold it to see it big or to make it a favourite. See [Stickers](#stickers).
- Ticks show sent (✓) and delivered (✓✓); they turn blue once read. A clock means it's still waiting to go out.
- Reply straight from the notification. Message notifications show as conversations on Android 11 and newer.

## Stickers

The app comes with a pack of its own, **On the road**. More come in under **Get more stickers** (the **+** in the sticker panel):

- **Your WhatsApp stickers:** tap **Open WhatsApp's folder**. Android opens the folder where WhatsApp keeps the stickers you sent and got; tap **Use this folder**, then **Allow**. The app sorts them into their packs, and you choose which to take. Later, **Look for new ones** finds what has come in since. The app sees only the folder you opened, and changes nothing in it.
- **From files:** sticker packs (`.wastickers` or `.zip`), GIFs, or photos to make stickers of.
- **From the keyboard:** stickers and GIFs you pick in Gboard and other keyboards are sent as stickers.

Moving stickers move. Friends with an older version of the app see the sticker's emoji and a note to update; the sticker itself shows up once they do. A friend's sticker can be kept: tap it, then **Add to favourites**.

## Ride mode

The **Ride** tab. Tap **Start**, or let it start when the helmet connects (**When the helmet connects**: Off, Ask me, or Always). Each part can be switched off.

- **Calls while riding**
  - Says who's calling, in your earphones.
  - **Favourites are answered by themselves** after a short countdown (4 s by default; set it on the Ride tab). Cancel on the call screen.
  - Others ring as usual, or get "I'm riding" as a message and show as a missed call.
- **Messages while riding**
  - Read aloud in your earphones, and voice notes played after saying who they're from. Only into earphones or a headset, never out of the phone's loudspeaker.
  - **Voice replies:** after a message is read, a tone, then what you say goes back as a voice message.
  - **Auto-reply:** answers each person once per ride with a text you choose.
- **The helmet's button** (tested on the Ride tab: **Test the helmet's button**):
  - an incoming call: press once to answer, twice or hold to decline;
  - after a message is read aloud: press once to reply by voice, once more to send the reply, twice or hold to cancel it.
  - For the button to answer calls, start ride mode from the app (Android allows the mic in the background only then).
- **If you crash:** crash detection watches for a hard impact while riding followed by stillness. A loud countdown (30 s by default) gives you time to tap **I'm OK**. Otherwise your **help contacts** get a message with your location and an alarm on their phone; optionally also a text message (SMS) with your location for phone numbers you choose: it opens ready in your messaging app, and you (or someone with you) tap **Send**. **I need help** on the Ride tab sends the same alert by hand, after 5 seconds.
- **When you arrive:** save places (Home, Work…). A ride that ends within 250 m of one tells your **arrival contacts** "Reached Home safely", with the place's name, not where it is.
- **"Riding" next to your name** on your contacts' phones, so they know why you don't pick up.
- The **Ride log** on the Ride tab shows what ride mode did and why; tap **Copy** to share it.

Crash detection is a safety net, not a guarantee. It needs location access to tell riding from walking, and it can miss a crash or, rarely, raise a false alarm (that's what the countdown is for).

## Live rides

While you ride, the people you choose can follow you on a 3D map: your bike with you on it, moving as you do, your speed, the road and place you're at, and a line from where you started.

- **Share a ride:** while riding, tap **3D map** on the Ride tab, then **Share live**, and pick the people. Or switch on **Share every ride live** on the Ride tab: each ride is then shared from its start with the people you picked once.
- **They get** a message with a card, a notification, and a banner in the app; **Follow** opens the map. In your earphones you hear who has begun to follow.
- **Three views:** behind the bike, the map from above, and the whole way. Drag, pinch, twist and tilt with your fingers; the arrow button goes back to the rider. The day's light is the real one: morning, noon, dusk, or night with street lights.
- **Exact position:** pull the panel at the bottom up for coordinates (with how exact the GPS is), distance, times, top speed, height and the phone's battery, or to open the place in a map app.
- **Stop at any time:** tap **Shared with …** to add or remove people or to stop sharing. When the ride ends, nobody can follow it any more; the chat keeps a card with the distance and time.
- They see the whole way since **Start ride**, so also where you set off.
- Without a signal your phone goes on recording, and sends the missing part when it's back. Followers see when they last heard from you.

The map's roads, waters, buildings and names are real (from OpenStreetMap). Trees, street lamps, how the houses look and the bike are decoration. It shows where you are; it doesn't give directions.

## Ride reports

Every ride of 150 metres or more gets a report, which opens when you end the ride and stays under **Your rides**:

- the way on the 3D map, coloured by speed, and a **replay** that you can speed up;
- distance, time on the way and moving, average and top speed, metres climbed;
- charts of speed and height along the way, kilometre by kilometre, and how long you rode at which speed;
- the ride step by step: start, breaks, fastest moment, calls and messages, who followed, arrival;
- hard braking, quick starts and how far you leaned (estimates from one GPS position a second).

Share it as a picture, send it to a contact, or save the way as a GPX file for other ride apps. Reports are only on your phone: they don't move to a new one, and signing out deletes them. Switch recording off under **Record my rides**.

## Group rides and group calls

- **Start:** Ride tab → **Start a group ride**, or People tab → **Group call** at the end of the list. Pick the people (a name for the ride is optional).
- **Invitations:** a group call rings their phones for a minute. A group ride invitation waits for 30 minutes, so people can join on the way. Join from the notification or from the banner in the app. While someone rides, the app tells them in their earphones.
- **Up to 6 people at once**, with up to 10 invited. Anyone in it can invite more.
- **The group screen** shows who's in, who's talking, and on rides a **radar**: where everyone is, how far and which way ("1.2 km ahead"), with their speed. It turns with you while you ride. **See everyone on the 3D map** shows the whole group with their bikes.
- **Where you are** goes only to the people in the ride, while you're in it. Switch it off on the group screen, or for all rides on the Ride tab.
- Mute and Leave are on the group screen and in the notification. A group call ends when everyone has left; a group ride waits up to 30 minutes for the others if you're alone in it.
- While you're in a group, other calls get "busy" and ride mode doesn't read messages over the voices.
- **Data:** each phone sends its voice to each of the others, so a group of 6 uses about 5 times the data of a call. An hour with 5 others uses up to about 120 MB with **Use less data** on, and up to about 400 MB without it.

## Sound

On the **Audio** tab under **Call sound**, or the **Sound** button during a call. There are two sets: **Everyday**, and **Riding**, which calls and group rides use while ride mode or a group ride is on. The riding set starts louder and clearer, with noise reduction on.

| Control | What it does |
|---|---|
| Volume boost | Up to +12 dB on the other person's voice, beyond the phone's maximum. A limiter stops it from distorting. |
| Bass / Clarity / Treble | ±6 dB at 200 Hz / 2.5 kHz / 6 kHz. Clarity is where speech consonants are: raise it to understand words over wind and engine noise. |
| Even out loud and quiet | Lifts a soft voice and tames a loud one. |
| Wind filter | Cuts wind buffeting and engine rumble below 150 Hz from your mic before it is sent. On by default. |
| Noise reduction | Takes steady noise (engine, road, fan) out of your mic. During a call, **Learn** listens to 3 s of the noise while you don't talk and keeps it for that mic. Not used on the phone's loudspeaker. |
| Mic boost | Up to +12 dB on your own voice, if the other person hears you too quietly. |

All of it runs inside the call's own audio path, in 10 ms blocks, and adds no delay.

## Shortcuts

Long-press the app's icon: **Start ride** and the people you talk to most (favourites first) open straight away. Drag one to the home screen to keep it there.

## Look and feel

Frosted glass over a slowly moving coloured background, with springy, physical animations. Choose the look on the **Settings** tab under **Appearance**:

| Setting | Choices |
|---|---|
| Colours | **Wallpaper** (Android 12+: your wallpaper's colours, the default), or Ocean, Violet, Rose, Sunset, Forest, Lagoon. The call screen is always dark, in the colour of the person you're talking to. |
| Light or dark | Automatic (follows the phone), Light, Dark |
| Lighter effects | No blur and no moving background: smoother on older phones and easier on the battery |

The blur needs Android 12 or later; older phones get a more solid tint instead. In battery saver the background stops moving, and with the phone's **Remove animations** (Accessibility) everything appears at once, without the entrance animations.

## Quality and delay

- **Voice:** Opus at 48 kHz (full band) and 64 kbps, with error correction against lost packets (16 kbps with the data saver).
- **Path:** the audio goes directly between the phones when the networks allow it, which is the lowest delay. Otherwise it goes through Cloudflare's relay (TURN).
- **Delay:** the receive buffer is kept short. The app asks Wi-Fi not to power-save during calls; Android 14 and newer honour that only while the screen is on.
- **Network changes:** calls and groups survive switching between Wi-Fi and mobile data. They show "Reconnecting…" for a moment.
- **Bluetooth limit:** a Bluetooth headset's mic (the helmet) works through the Bluetooth hands-free profile. That profile carries 16 kHz audio at best, often 8 kHz. So the other person hears your helmet mic at good phone-call quality, not full HQ. Everything you *hear* in wired or USB-C earphones is full band.
- The call screen shows the connection: direct or relay, ping, packet loss.

## Cost

Everything stays inside free tiers.

- **Cloudflare Workers Free:** 100,000 requests a day, for the Worker and for its Durable Objects separately.
  - A call takes roughly 10–30 requests to set up; a message takes a few. That's thousands of calls and messages a day.
  - Once connected, the audio doesn't pass through the Worker, so call length doesn't matter. Group rides keep a connection to the server, but its keep-alive pings are free.
  - Messages and files waiting for delivery are stored in the Durable Objects (5 GB free).
  - Live rides: an hour with someone following uses about 200 requests. Nobody following: fewer still.
- **The 3D map** comes from [OpenFreeMap](https://openfreemap.org), a free public map service without accounts or limits. The first time in an area it loads about 10 MB for 50 km of riding; your phone keeps up to 60 MB of map for the next time.
- **TURN relay:** 1,000 GB a month free.
  - A relayed call uses roughly 90–175 MB an hour, which works out to about 5,700–11,000 relayed hours a month.
  - Many calls connect directly and don't use the relay at all.
- **Firebase Spark:** only Cloud Messaging (the pushes), which is free.

## Privacy

- Messages, voice notes, photos, videos and stickers are encrypted end to end. The server keeps them only until they're delivered (at most 30 days).
- **Live rides** are encrypted on your phone with a key made for that ride, which only the people you chose get, inside an end-to-end encrypted message. The server passes on what it can't read, keeps it for people who start following later, and deletes it when the ride ends (or when your phone has been silent for 3 hours).
- **Ride reports and stickers** are only on your phone. From WhatsApp, the app reads only the folder you opened for it.
- **The map:** to draw the 3D map, a phone asks OpenFreeMap for the pieces of the map it shows, and for the names of places in a report. So that service can see which areas are looked at from your internet address, like any online map. It gets no name, no account and nothing about your ride.
- Call audio goes directly between phones, or through the relay, encrypted (WebRTC's SRTP).
- Call recordings stay on the phone that recorded them.
- Your location goes only to the people you share a live ride with, to the people in a group ride while you're in it, and to your help contacts in a crash or SOS alert. Arrival alerts send the place's name, not where it is.

## If something goes wrong

- **Signing in fails:** the message says why.
  - "Couldn't reach the server": check the internet and the address in `gradle.properties`, then rebuild.
  - "isn't fully set up" or "different Firebase project": see the server README's checks.
- **The other phone doesn't ring, or messages only arrive when the app is opened:**
  - Open your Worker's address in a browser. If it doesn't say `"version":5`, run `npx wrangler deploy` in `server\worker`.
  - Check that it allowed notifications.
  - Check that the person has opened the app once since installing.
  - If their People tab says "This phone can't be called yet", Google Play services on that phone needs updating.
  - Some phones stop background apps aggressively. Set the app's battery usage to **Unrestricted** in Android's app settings.
- **"The server needs updating":** run `npx wrangler deploy` in `server\worker`.
- **The 3D map stays empty or grey:** it needs internet the first time in an area. Phones without OpenGL ES 3 (very old ones) show a simple drawing of the way instead.
- **The bike stands still or lags on the map:** the rider's phone needs GPS and a signal; the top of the map says when it was last heard from. Set the app's battery usage to **Unrestricted** on the rider's phone.
- **A friend can't see a sticker:** they need the new version of the app.
- **Calls stay on "Connecting…" and then fail:** one of the networks blocks direct connections. Set up the TURN key (server README).
- **Wrong mic or output:** on the call screen, tap **Mic** or **Sound** and pick the device. Check that **In use** is on the device you chose. The **Routing Lab** (Settings → Tools) tests a mic and output pair without a call.
- **Anything else:** Settings → Tools → **Copy call log** (it includes group calls and rides), or the Ride tab's **Ride log** → **Copy**, and share it.

## Trying it out (two phones)

Each step needs both phones on the new version, and the server redeployed.

1. **Contacts:** on phone A, People → **Add people** → show the QR code; on phone B, scan it. Both People tabs list the other.
2. **Messages:** close the app on B (swipe it away), then send a text, a voice note, a photo and a video from A: each shows up on B as a notification. Turn on airplane mode on B, send another from A, turn it off on B: it arrives.
3. **Calls:** call B, tap **Messages** during the call and send your location, then use the bar to go back. Tap **Record the call**; B taps **Allow**. Hang up: the recording is under Settings → Recordings.
4. **Voice message:** call B and let B decline. On A, tap **Leave a voice message**.
5. **Ride mode:** start it on A with the helmet on. Send a message from B: A hears it. Ride tab → **Test the helmet's button**, and press it.
6. **Group ride:** on A, Ride tab → **Start a group ride**, pick B. B joins from the notification. Both hear each other; with location on, each shows on the other's radar.
7. **Live ride:** on A, start ride mode and share the ride with B. B taps **Follow**. Walk or ride a few hundred metres: the bike moves on B's map. End the ride on A: the report opens, and B's map says that the ride is over.
8. **Stickers:** in a chat, tap the sticker button and send one. Then **+** → **Open WhatsApp's folder**, choose a pack, and send one of those.
9. **Shortcuts:** long-press the app's icon.

If something doesn't behave, copy the call log or the ride log and share it.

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

The split only has to work on the phone the helmet is paired with. The people at the other end can use any Android phone (8.0 or newer).

## Known limits

- Everyone needs this app, on Android. There is no iPhone version.
- Help-alert text messages (SMS) don't go out by themselves: the alert opens your messaging app with the text written and you tap **Send** (unlocking the phone first). The app doesn't ask for permission to send texts itself, because Play Protect refused to install a version that did. Contacts who have the app are alerted automatically, but that needs an internet connection: without one, the alert waits until the phone is back online.
- The helmet's button can answer and decline calls in ride mode, but it can't hang up: during a call Android sends the button to the phone's own calling system, which this app deliberately doesn't use, because it would take over the audio routing. Hang up on the phone or the notification.
- Group calls and rides: up to 6 people at once. Every phone sends its voice to every other one, which uses more data and battery than a call.
- Live rides: up to 20 people can follow one. The position is as good as the phone's GPS: usually a few metres, less between tall buildings, none in tunnels.
- Stickers: WhatsApp's newest kind of moving sticker (Lottie, `.was` files) can't be shown and is left out. A sticker can have up to 1.4 MB.
- Videos: up to 3 minutes each. At most 64 MB of photos, voice notes and videos can wait on the server for one person. If their phone has been offline that long, sending more says so, and works again once they've opened the app.
- One server holds up to 500 people.
- Anyone who has your build of the app can sign up, because the server's address is inside the app. They can only reach people who added them with a friend code, but share the APK only with people you know.

## Build details

- Android 8.0+ (API 26). Android 12+ uses the modern call-routing API (`setCommunicationDevice`); Android 8–11 uses the legacy Bluetooth SCO API.
- Unit tests: `.\gradlew.bat testDebugUnitTest` (sound filters, noise reduction, limiter, leveler, Opus and data-saver settings, encryption, friend codes, QR codes, crash detection, map distances, server messages, photo and video sizes, the chat's database, incoming pushes, ride recording and statistics, live-ride encryption, the 3D map's geometry, stickers and their import).
- Design screenshots: `.\gradlew.bat testDebugUnitTest -Pscreenshots=true --tests "*GalleryTest*"` renders the main screens in several palettes, light and dark, to `app\build\outputs\roborazzi\` (Robolectric, no phone needed).
- **The app's name** is set in one place, `appName` in `app\build.gradle.kts` (and `APP_NAME` in `server\worker\src\index.js` for the page behind invitation links). The icon is `res\drawable\ic_launcher_*.xml`.
- **The app's own stickers** are drawn by code, `app\src\test\…\stickers\OwnStickerArt.kt`, which writes them to `app\build\outputs\stickers\`.
- The 3D map is the app's own (OpenGL ES 3), drawn from OpenFreeMap's vector tiles. Map data © OpenStreetMap contributors, tiles in the OpenMapTiles schema; the credit on the map has to stay.
- Font: Plus Jakarta Sans, under the SIL Open Font License 1.1 (free to bundle). The licence ships in the app at `assets/licenses/PlusJakartaSans-OFL.txt`. The map uses earcut4j (ISC licence, `assets/licenses/earcut4j-ISC.txt`).
- Server tests: `npm test` and `npm run test:integration` in `server\worker`.
- Android Studio: File → Open → this folder.

## Project layout

```
app/src/main/java/com/audiorouter/
  Graph.kt                   app-wide singletons
  audio/                     routing engine
    AudioEndpoint.kt         device model and labels
    AudioEndpointCatalog.kt  live list of connected mics and outputs
    AudioPorts.kt            which device is connected now (helmet, earphones)
    CallAudioLink.kt         call mode + Bluetooth call link (SCO / LE Audio)
    RoutePreferences.kt      default mic/sound kinds, with fallbacks
    fx/                      call sound: EQ, leveler, limiter, wind filter, noise reduction, everyday/riding sets
  call/                      calls
    CallManager.kt           call state machine: ring, answer, connect, reconnect, record, hang up
    CallEngine.kt            WebRTC set-up, sound processing hooks, connection stats
    CallAudioRouter.kt       pins the call's mic and sound streams to their devices
    CallControl.kt           side channel between the two phones: mute, riding, recording consent, position
    CallRecorder.kt          records both voices into one file (with consent)
    CallService.kt           keeps calls running with the screen off; notification buttons
    CallNotifications.kt     incoming, ongoing and missed-call notifications
    NetworkWatcher.kt        notices Wi-Fi ↔ mobile data switches mid-call
    Sdp.kt                   Opus HQ and data-saver settings
  chat/                      messages: local database, outbox, video lanes, notifications
  data/                      talking to the server: account, contacts, encryption, friend codes
  media/                     voice notes, photos, videos, reading aloud, the helmet's button
  push/PushService.kt        wakes up for calls, messages, invitations
  qr/                        QR codes (make and read)
  ride/                      ride mode: start/stop, crash detection, help alerts, arrival alerts, voice replies
    track/                   recording a ride, its statistics, the list of rides, GPX
  live/                      live rides: sharing yours, following a friend's, their encryption
  world/                     the 3D map: tiles, roads, buildings, trees, light, the bike, the camera
  stickers/                  sticker packs, reading WebP and pack files, bringing them in from WhatsApp
  rooms/                     group calls and rides: mesh of WebRTC connections, radar maths
  lab/                       Routing Lab
  ui/                        Compose screens, shortcuts
    design/                  glass, the moving background, motion (springs, entrances) and shared components
    theme/                   palettes, light/dark, Appearance settings, type
server/
  worker/                    Cloudflare Worker: sign-up, contacts, messages, calls, group rooms, live rides, pushes, relay
```
