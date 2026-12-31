# TalQ for Android

A native Android client for Nextcloud Talk, written in Kotlin with Jetpack Compose. It is the
Android sibling of [TalQ for desktop](https://github.com/kalinbogatzevski/talq-desktop).
Topics (Talk's threads) are first-class: each topic is a tab inside its conversation, with its
own place, draft, unread count and notification level.

<a href="https://play.google.com/store/apps/details?id=io.github.kalinbogatzevski.talq"><img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" alt="Get it on Google Play" height="80"></a>

Chat, topics, folders, files, stickers, polls, voice messages, notifications, and one-to-one and
group calls. See `CHANGELOG.md` for what each version does.

**What you need:** an account on a Nextcloud server with the Talk app (TalQ is tested with Talk 24
and 25). Calls also need the server's Talk High Performance Backend: without it chat works, but
calls are not offered. TalQ is an unofficial client, not made by or affiliated with Nextcloud GmbH.

**Download:**

- [Google Play](https://play.google.com/store/apps/details?id=io.github.kalinbogatzevski.talq): updates by itself.
- The [releases page](https://github.com/kalinbogatzevski/talq-android/releases):
  `TalQ-android-<version>.apk`, or `TalQ-android-<version>-foss.apk` without the Google push
  route. Each has a `.sha256` file next to it.

An install from Play and one from the releases page update each other. Bugs and ideas go to the
[issues](https://github.com/kalinbogatzevski/talq-android/issues).

**New versions a few days sooner:** [join the beta](https://play.google.com/apps/testing/io.github.kalinbogatzevski.talq)
on Google Play. Anyone can, and can leave the same way. Betas come as normal updates; now and then one has a rough edge.

**TalQ on your car's screen (test).** Calls and chats on the screen of Android Auto: your conversations read out, answers by
voice, voice messages, and your calls. Google allows this kind of app to testers only for now. To take part:

1. Join the group [talq-testers](https://groups.google.com/g/talq-testers).
2. [Become a tester](https://play.google.com/apps/testing/io.github.kalinbogatzevski.talq) with the same Google account.
3. Install or update TalQ from Google Play. Its version ends in "-car".

Leaving the group ends the test; then install TalQ from Google Play again.

<sub>Google Play and the Google Play logo are trademarks of Google LLC.</sub>

## What it does

Some features show only where your server has them.

- **Sign in through your browser** (Nextcloud Login Flow v2): the app never sees your password. The
  app password it gets is encrypted with a key held in the Android Keystore and revoked on the server
  when you sign out (if the server can be reached then). Without a browser you can log in with name and password: the
  app sends them to your server once and keeps only the app password.
- **Several accounts**, up to five, on one server or on different ones: all stay signed in, messages of every account pop
  up and calls ring, and a tap opens the right one. The chats of all in one list, or one account at a time.
- **Conversations**: unread counts with mentions marked, and a grey count for what is muted; a
  presence dot (online, away, do not disturb) on one-to-one chats; sort, filter and search the list
  (the search also finds people on your server you have no chat with yet); a menu for each chat (read or unread, favourite, notifications, archive, important, call, move to a
  folder, leave). Start one-to-one chats, groups and a Note to self.
- **Folders** for conversations, the same as in TalQ for desktop. Keeping them in sync, through one
  small file in your own Nextcloud Files, is off until you turn it on.
- **Opens at once, also offline**: the list as you last saw it and the newest messages of the chats
  you used last are kept encrypted on the phone, to read until the server answers.
- **Topics** as a line of tabs: "+", Main chat, then the topics, those with unread messages first when you
  open the chat; a "Next: topic" button when another one has something new; notification level, rename
  and mark as read per topic. A button opens the list of all of them, with search. On a tablet they stand in a
  column beside the messages, and the conversation list shrinks to icons to make room (your choice in Settings),
  with your folders beside them: a tap opens a folder's conversations, the pin keeps the list open.
  An emoji at the start of a topic's name is its icon.
- **Messages**: formatted text, replies, reactions, image previews, and a read mark on your own
  messages (delivered ○, read by everyone ◉); edit and delete; select several to copy, forward or
  delete; jump to a quoted message, however far back. A line with the day where a new day starts, and
  the day at the top while you scroll back. Touch and hold shows which app sent a message. Type @ to
  mention someone. "typing…" shows who
  is typing, where the server has Talk's high-performance backend; yours is shared only when your Talk
  settings say so.
- **Send silently or later**: touch and hold the send button; scheduled messages can be changed
  until they go.
- **Drafts** wait in their chat and topic. A message that could not be sent is looked for in the chat
  and tried again when the app is back online, or waits for Retry.
- **Members of a group**: who is in it, with presence and roles; moderators add people, groups and
  teams, remove them, and make or unmake moderators.
- **Your own status and picture**, shown and set at the top of the list (the picture also in Settings).
- **Voice messages**: touch and hold the microphone to record, let go to send. Where your server offers
  speech-to-text, a **Transcribe** button under each voice message turns it into text you can select and
  copy (see [Transcribing voice messages](#transcribing-voice-messages)).
- **Files** you pick, photograph, drop or paste wait above the message box until you send them; other
  apps can share into TalQ. Photos (JPEG, HEIC) and videos (MP4, MOV, 3GP, Matroska, WebM) lose their
  location and are made smaller where that helps, unless you send the original (`PRIVACY.md` says what
  goes as it is). Uploads carry on in the background; open, save and share received files; a "Shared
  files" view per conversation.
- **Videos play inside the chat**, right in their message and without downloading first, with a button
  for full screen. The screen stays on while one plays.
- **Stickers**: a few sets come with the app, more are in the
  [public collection](https://github.com/kalinbogatzevski/talq-stickers), and your server can have its own.
  Tap a sticker somebody sent to see it large and to add its whole set. Other Talk apps show its emoji.
- **Polls**: ask a question and vote; the card in the chat shows how the poll stands, and who won when
  it ends.
- **Notifications** through your server's web push: on phones with Google Play services
  straight through them, with nothing else to install, or through a
  [UnifiedPush](https://unifiedpush.org/) app such as ntfy (Settings can switch; the F-Droid
  build uses UnifiedPush only). Direct messages and mentions have an alert of their own; reply or mark
  as read in the notification. A topic or conversation set to "Never" stays silent. On Honor and
  Huawei home screens the app icon shows the unread count; other launchers show their usual
  notification dot. Your latest chats are in Android's share sheet (Android 10 and later).
- **Calls**, audio and video, one-to-one and in groups, with TalQ for desktop and the Nextcloud
  web app: call from a conversation, or answer a call that rings like a phone call (also over the
  lock screen). In a group everyone has a tile with their camera or picture and a frame while they
  speak; a shared screen fills the top of the call (pinch to zoom; turned sideways it gets the whole
  display). Mute, camera on and off, front or back camera, earpiece, speaker, Bluetooth or headset;
  signal bars for how well each person comes through, and whether the call goes over Wi-Fi or mobile
  data. A call carries on when the phone switches between the two, and keeps running with the screen
  off or in another app. Calls need a Nextcloud with Talk's high-performance backend (an external
  signaling server); without one the call buttons do not show. Where the server names several, the
  phone uses the one that answers fastest.
- **Your calls** on a page of their own, under the list: made, answered and missed with your account, on any
  device, by day. The button calls back, the name opens the conversation.
- **On your watch and in your car**: answer or decline with a headset button or a watch, and, if you turn it on,
  let a device that shows "Unknown number" have the caller's name. With Android Auto, new messages are read out
  and answered by voice.
- **Use with an organisation (optional)**: an organisation's invite code sets its server, its name,
  logo, colour and default theme, and the ERP address for shift status. A code cannot be guessed or
  forged: the settings come from a file that only the code opens and only the developer can sign.
- **Shift status (optional)**: if your organisation's ERP offers the pairing and shift-status
  endpoints that desktop TalQ uses, one-to-one avatars also show whether a colleague is on
  shift, on a break or off shift. You pair the phone once in your browser; the key is stored
  encrypted and only ever sent to that ERP, over https. With no ERP address set in Settings
  nothing about shifts is shown or sent.
- **Tablets and foldables**: a window at least 600 dp wide and 480 dp tall shows the
  conversation list beside the open conversation, with a divider you can drag; folding, unfolding or
  resizing keeps the open conversation as it is. With a mouse, a right-click opens the menu that touch
  and hold does; on a keyboard, Enter sends and Shift+Enter starts a new line.
- **App lock (optional)**: TalQ asks for your fingerprint, face or phone PIN when it comes back after
  a while. Calls still ring while it is locked.
- **Diagnostics** in Settings: what the app can and cannot reach, and a report to share.
- **What's new** after each update, and every version's changes in Settings > About.
- Four themes, as on desktop (Ember, Warm, Vivid, Paper), or following the phone's light/dark setting,
  and a faint pattern behind the chat (Festive, Doodles, Nature, Shapes, or none).

Android 8.0 (API 26) or newer, on ARM phones and tablets.

## Transcribing voice messages

The Transcribe button appears only when your Nextcloud server (30 or later) offers a speech-to-text
provider, enabled under Administration settings → Artificial intelligence. One way: install the OpenAI
and LocalAI integration app and add a service that points at any OpenAI-compatible Whisper endpoint, an
in-house one included. Give the base URL ending in `/v1`; the endpoint must answer
`POST /audio/transcriptions` with `response_format=verbose_json` as `application/json`. Then add a
transcription model. Voice messages are MP3 (from TalQ for desktop) or 16 kHz mono WAV (from this app).
Run `occ taskprocessing:worker` (Nextcloud 32.0.7 and later; `background-job:worker` before that) so a
transcript starts within seconds instead of at the next cron run. Each person's transcripts are their own:
TalQ asks the server for the text of a voice message for the account that taps Transcribe.

## Build

Requires JDK 21 and the Android SDK with compileSdk 37.2.

    ./gradlew :app:assembleGenericGoogleDebug     # debug build
    ./gradlew :app:assembleGenericGoogleRelease   # shrunk release build (signed when configured)
    ./gradlew :app:assembleGenericFossRelease     # the same without the Google push route (F-Droid)

The APKs land in `app/build/outputs/apk/genericGoogle/<debug|release>/` and
`app/build/outputs/apk/genericFoss/<debug|release>/`:
`TalQ-android-<version>.apk` and `TalQ-android-<version>-foss.apk`. Release APKs are signed
only when `~/.talq-android/signing.properties` names a key (see the top of
`app/build.gradle.kts`).

The core can be exercised against a real Nextcloud server from a desktop JVM, no phone
needed: `./gradlew :shared:smoke` reads `~/.talq-test.env` with the server address, two test
accounts with app passwords and the token of a room both are in (the variable names are at
the top of `shared/src/jvmMain/kotlin/talq/core/smoke/SmokeMain.kt`). By default it makes no
lasting changes, but one check is a deliberate wrong-password login, which counts toward the
server's brute-force throttle. `--args=--write` also writes into that room.

## Organisation mode

Everyone installs the same app. An organisation invite code can set the server and ERP
addresses, organisation name, logo, accent colour and welcome line at runtime. The user
approves the organisation before signing in. The launcher name and icon stay TalQ.

## Layout

- `shared/` — Kotlin Multiplatform core: Talk API, models, sync, topics, uploads.
  `commonMain` has no Android imports, so an iOS target can be added later. The `jvm` target
  runs the core against a real server from a PC (`:shared:smoke`).
- `app/` — the Android app: Compose UI, storage, push, notifications, uploads.

## Privacy

Transcribe sends the voice message to your Nextcloud server, which passes it to the speech-to-text service your administrator set up. The app sends the audio nowhere else. The transcript is stored on your server for your account only.

TalQ collects nothing and runs no server of its own. `PRIVACY.md` says what stays on the phone, what
goes to your server, and what signing out deletes.

## More from us

TalQ is one of the worlds in the [ISPCQ Universe](https://universe.ispcq.com/), a short flight through everything we build:
the ISPCQ ERP, NasQ, Captain Memo and Captain Fleet.

## Licence

Apache-2.0, see `LICENSE`. Third-party components and their licenses are listed in
`THIRD-PARTY-NOTICES.md`. TalQ is an independent client, not affiliated with Nextcloud GmbH
(see `NOTICE`).
