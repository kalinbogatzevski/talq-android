# Changelog

## 0.31.4

- **Unread messages keep their notification, and the icon its number, after an update or a restart.** Android takes an app's
  notifications down when the app is updated or the phone restarts. TalQ now asks the server what is still waiting and puts it back
  without a sound. What you swiped away, opened or read does not come back, nor do calls and messages older than three days. Some
  phones do not let an app start by itself: there they are back with the next message, or when you open TalQ.

## 0.31.3

- **On Xiaomi phones and tablets too, a reaction is not counted on the app's icon.** 0.31.2 left the number to Android's own
  setting, which Xiaomi's system does not follow.

## 0.31.2

- **A reaction is not counted on the app's icon any more.** You are still told that somebody reacted to your message, with the
  same sound, but the number on the icon is about messages only, as in the app itself. Android's settings for TalQ have
  "Reactions" on their own now, so you can silence them or turn them off. Two cases
  still count: a chat with its own sound, which keeps it for reactions too, and a phone where you chose what the lock screen shows
  of group messages, until you choose it for "Reactions" too.

## 0.31.1

- **Choose how the phone vibrates.** Settings > Notifications has two new rows under the sounds: for messages "Short", "Long" or
  only when the phone is set to vibrate, and for calls on, or only when the phone is set to vibrate. Picking one lets the phone
  vibrate that way once. What you have now stays until you pick; on a new phone messages start with "Short".

## 0.31.0

- **The chats of all accounts in one list.** With two accounts or more, tabs stand above the list: All, and one for each account
  with its unread number. "All" has everybody's chats in one order, each with a small coloured tag of its account; a tap opens a
  chat in its own account. Folders belong to one account, so they show on its own tab.

## 0.30.1

"Surva", the Bulgarian New Year greeting.

- **Several accounts**, up to five, on one server or on different ones. Tap your picture, then "Add an account"; a tap on another
  one brings it on the screen. All stay signed in: messages of every account pop up with the account's name, can be answered and
  marked as read there, and calls ring. A tap opens the conversation in the right account.
- Settings sync and the ERP pairing belong to the first account.
- **A new picture** when the app opens, the first time each day, with the old year and the new one. A tap ends it.

## 0.29.13

- "Shift status" in Settings is now called **ERP pairing**: it is the page where this phone is paired with your organisation's ERP.
- A log-in with a password names the app's version to your server first, so a log-in that failed can be looked up in its log.

## 0.29.12

- **Log in with a password.** If the browser doesn't bring you back to the app, type your name and password in the app instead.
  They go to your server once; the app keeps only the app password the server gives it. With two-factor sign-in, use the browser
  or type an app password.

## 0.29.11

- **Add a whole sticker set from the chat.** Tap a sticker somebody sent: when its set is not among yours yet, one button adds
  all of it.
- Signing in goes on when the server has an error for a moment.

## 0.29.10

- **Signing in no longer starts over.** Android may close the app, or cut it off the network, while you type your password in the
  browser. The app now remembers the sign-in and opens your account when you come back.

## 0.29.9

- **A new opening**: the TalQ mark draws itself, about a second, when the app starts (Android 12 and later). With the app lock
  on, the phone asks to unlock after it, not over it.

## 0.29.8

- **Calls shows the calls of your account**, made or answered on any device, not only this phone's. They are read from the
  notices in your conversations of the last 60 days. A call nobody took says "No answer", an answered one how long it lasted.
- Test version only: the list of calls in Android Auto is the account's too.

## 0.29.7

- **Your calls on a page of their own**: Chats and Calls stand under the list. Calls shows the calls made, answered, missed and
  declined on this phone, by day; the button calls back, the name opens the conversation. A group asks first, as a call there
  rings everyone. A number on Calls says how many missed calls are new.

## 0.29.6

- Test version only: TalQ in Android Auto now has two pages. **Calls** lists the latest calls made, answered or missed on this
  phone; a tap calls back. **Chats** lets the car read a chat out, and you can write to anybody by voice, also when nothing is new.
- Test version only: open a chat in the car to read its messages, older ones too, while parked. The microphone there records a
  voice message with the car's own microphone, also while driving; it goes when you tap Send.

## 0.29.5

- **Caller names on a watch or in the car** (Settings, Notifications, Calls; off until you turn it on): for devices that
  show "Unknown number" for a TalQ call. While a call lasts, the app keeps one hidden contact with the caller's name and
  a made-up number, which the device looks up. It asks for access to your contacts, and never reads them.
- A watch or a headset no longer shows a meaningless number for a TalQ call.

## 0.29.4

- **Android Auto**: new messages appear on the car's screen. The car reads them out, and you answer by voice.
- **Answer or decline a call without touching the phone**: with a headset button or a watch. The call starts without video;
  the camera can be switched on in the app.
- **A group call survives a longer loss of network**, such as a tunnel: for up to 2 minutes instead of 45 seconds. If everybody
  has left meanwhile, the call ends instead of starting anew.
- A call muted from a headset stays muted when a regular phone call puts it on hold and it comes back.
- Test version only: calls show on the car's screen in Android Auto, to answer, hold, mute or hang up, and TalQ there lists your
  latest chats; a tap calls. A group asks first, as a call there rings everyone.

## 0.28.7

- **A public holiday no longer shows you as "In a meeting".** The next holiday in the calendar began at midnight and replaced
  the status you had set. While the app is open it looks at the calendar: with only all-day entries in it, your own status
  comes back. A meeting with a time is still shown.

## 0.28.6

- Somebody who set "In a meeting" and forgot to clear it was never shown as Online again. The app now shows you as Online while
  it is open; the message stays until you clear it.
- **A status you set stays.** With an all-day event in the calendar, such as a public holiday, the server replaced it with
  "In a meeting" after some minutes. A meeting that starts later is still shown. Choosing Online ends an "In a meeting" from
  the calendar and brings your own message back.
- Done on the keyboard now saves your status message. It only closed the keyboard.

## 0.28.5

- **You are shown as Online while the app is open.** About 15 minutes after you leave it, others see you as Away. A status you
  chose yourself (Away, Busy, Do not disturb, Invisible) stays as it is.

## 0.28.4

- **Nobody is shown as Offline any more**: somebody whose app is closed, or who chose Invisible, is shown as Away, as in TalQ
  for desktop 1.14.1.

## 0.28.3

- **The sticker sets you add follow you** to your other devices, with "Keep my settings in sync" on (TalQ for desktop 1.14.0 or
  newer).
- A set you added stays added when its pictures cannot be fetched at once; the app tries again later.

## 0.28.2

- **All stickers on one page**: the + among the stickers opens it: your sets, those of your server and the public ones, with
  every sticker of a set to see before you add it, and a search over all of them. "Make your own stickers" opens the guide.
- **A sticker large before you send it**: touch and hold it.
- **Tap a sticker in a chat to see it large.** Another tap closes it.
- The sets stand in rows: on a narrow phone some of them, and the +, were off the edge.

## 0.28.1

- **Add stickers**: the + among the stickers shows the public sticker sets, each with a few of its stickers. "Add" puts a
  set among yours, "Remove" takes it out again; stickers already in your chats stay. The first one: LOOP, with 26 stickers
  by loopcablesystem.com.
- **New stickers without a restart**: when an administrator adds or changes a set on your server, the app gets it the next
  time you open the stickers.
- **A quoted sticker shows its picture** and its name instead of only its emoji.
- A sticker whose set could not be fetched (no network, for example) is looked for again after five minutes.

## 0.28.0

- **Stickers**: the new button in the message box opens them: a Christmas set and four TalQ characters (fox, robot,
  planet and little house), 80 in all. A tap sends one, and it stands in the chat large and without a bubble. Reply,
  reactions and forwarding work as for any message.
- A sticker travels as an ordinary message with one emoji. Nothing is uploaded, and someone without stickers (another
  Nextcloud app, or an older TalQ) sees that emoji.
- **Sets you do not have come by themselves**: when a sticker of a new set arrives, the app gets the set from your own
  server or from the public sticker collection, and the sticker appears.
- An administrator can offer sets of their own at `/talq/stickers/` on the server; everybody who signs in there with
  TalQ gets them.

## 0.27.0

- **A phone set to vibrate buzzes for the whole ring again**: on some phones the ringing stopped after a moment, because
  the app showed its ringing notification twice in a row.
- **No ringing over another call**: while the phone is in a phone call, or in a call of another app, a TalQ call does
  not ring. You get the notice "Called you while you were in another call", with "Call back". A call app that does not
  tell Android about its calls is not noticed.
- **The caller hears that you are busy**: in a one-to-one chat TalQ answers for you, "On another call right now — I'll
  get back to you.", as TalQ for desktop does. Not while you are online on a computer, which rings and where you may
  answer, nor while your status is Invisible.
- **When you call someone who is on another call**, you hear the busy tone and the call screen says "On another call",
  if their TalQ tells you.

## 0.26.2

- **The open conversation is never hidden from the list** on a tablet: with "Unread" or any other view on, the one you
  have open stays in the list, read or not, and leaves only when you open another or close it. A search shows only what
  matches, as before.

## 0.26.1

- **Screen sharing stops when video is taken away**: if a moderator no longer lets you send video, the share ends at
  once; without that right it does not start. A share that cannot start leaves nothing running.

## 0.26.0

- **Share your screen in a call**: the new button among the call controls (or ⋮ on a small screen) asks Android for
  the whole screen or one app, and everyone in the call sees it, also when the phone is turned or unfolded. Stop it
  with the same button or with Android's own "Stop sharing". The call screen says "You're sharing your screen" while
  it runs. Android 10 or later; the phone's sound is not shared.

## 0.25.1

- **Say what went wrong with the debug log**: Settings > Diagnostics has a field above "Send debug log". What you write
  is sent with the file, so the people who read it know what to look for.

## 0.25.0

- **New Settings**: a start page with a search field and one row per part (Account, Appearance, Notifications and
  sounds, Folders and sync, App lock, Shift status, About and help), each with a line on what it holds. A problem, such
  as notifications that do not work, shows on the start page in red. On a tablet the start page and the open part stand
  side by side.
- **Choices on the page, no dialogs**: themes and chat backgrounds as small samples, topics and the conversation list as
  options to tap, the interface size as steps.
- **Clearer notification problems**: plain words, with "Try again" and "Run diagnostics" right under them.
- **Better for TalkBack and for large text**: headings, radio buttons where there is a choice, and values that wrap
  instead of hiding their names.

## 0.24.0

- **Topics under their conversation, on phones too**: Settings > Appearance > Topics now shows on every phone, with the
  choice "Under the conversation in the list". An arrow beside a conversation with topics unfolds them, with their
  unread numbers; tap one to open it.
- **On a tablet** every conversation can unfold its topics, not only the open one, and the open one's arrow folds them
  away.

## 0.23.0

- **Topics under their conversation, in the list** on a tablet: a third choice in Settings > Appearance > Topics, or in
  the ⋮ menu above the topics. The open conversation's topics stand under it with their unread numbers; tap one to open
  it, touch and hold for its menu. While the list is icons they stand beside it. The same choice as in TalQ for desktop,
  and with "Keep my settings in sync" on it follows you.

## 0.22.0

- **Your folders beside the icons** on a tablet, each with its own icon and unread number, your picture above them and
  the settings below.
- **Tap a folder to open its conversations.** Pick one, tap beside the list or go Back to close it. The pin keeps it open.
- **Choose a folder's icon**: touch and hold the folder.
- **Every list says what it is**: "Topics" with the name of their chat, or the name of the folder.
- **A pencil starts a new conversation**, the plus a new topic.
- **A message that was not sent** is marked on its folder and its topic too, and a mention has an "@" in its counter.
- **Deleting a folder asks first.**
- **More room** on phones: for the search, and for the conversations when the phone is held sideways.

## 0.21.0

- **Topics beside the messages** on a tablet or an unfolded phone: a column with each topic's last message, time and
  unread number, and a search. The conversation list makes room for it: it shrinks to pictures and counters while a
  conversation with topics is open, and is whole again in one without. The two lists slide past each other.
- **You choose**: the pin above the topics puts them in a bar above the messages for that conversation, and Settings >
  Appearance has the choice for all conversations and for the list (icons beside topics, always whole, always icons).
  Drag the edge of the list to the left for icons; the button on top brings it back.
- **All topics, one tap away** on every phone: a button at the end of the topic bar says how many there are and how many
  have something new, and opens the whole list with its search.
- **Topics can have an icon**: start a topic's name with an emoji.
- **"General" is now "Main chat"**: the messages that belong to no topic.
- **Muted topics come after all others** in the list.
- With "Keep my settings in sync" on, these two choices are the same on all your devices.

## 0.20.1

- **A poll shows how it stands right in the chat**: until you vote its card has a Vote button; after that it shows the
  answer that leads with its share, and at the end the one that won. Your own choice is ticked, and the card follows by
  itself when somebody votes or the poll ends.
- **A new look for voting**: each answer is one wide row to tap, and its result fills the row.
- **Writing a poll is quicker**: a new empty line appears after your last answer.

## 0.20.0

- **Videos play inside the chat**: tap a video and it plays right in its message, without downloading it first, with
  play, a line to drag, the sound and the time. The corner button (or a double tap) makes it full screen, and Back
  brings it back into the message. Scroll it away and it pauses.
- **The screen stays on while a video plays**, instead of going dark in the middle of it. Paused or finished, it goes
  off as usual.
- **Turning the phone no longer interrupts a video**: it plays on without loading again.

## 0.19.2

- **About this release**: tap the ✦ KOLEDA chip at the top of the conversation list (or Settings > About) for the
  release's Christmas picture with snow falling, the story behind its codename, and links to the source, what's new,
  the credits, the licence and the ISPCQ Universe.
- **Your own messages never count as unread and never notify you**, also those you wrote on another device: no
  coloured or grey number, no badge and no notification for them.

## 0.19.1

- **Topics you read on one device count as read on your others**: where the server offers it, TalQ shares how far
  you have read in each topic between your devices, so a topic read on the computer no longer shows unread on the
  phone.
- **Unread counts of a conversation with muted topics add up**: with many unread messages, the older ones in muted
  topics stayed in the coloured number. Every unread message is now sorted, so such a conversation shows only its
  grey number.

## 0.19.0

- **Polls**: ask a question from the paperclip menu, tap a poll to vote, and see the results as bars with the number
  of votes. Answers can be hidden until the poll ends, and people can be allowed more than one.
- **Search in messages**: type in the search box of the conversation list to find a message in any conversation, or
  use "Search messages" in a chat's menu for that chat only. Tapping a result opens the chat at that message.
- **Remind me later**: hold a message and pick a time; TalQ brings it back as a notification. "Upcoming reminders"
  lists them all.
- **Pinned messages**: a bar under the chat's title shows what a moderator pinned. Moderators pin and unpin from a
  message's menu, for a time or until taken down.
- **A call goes on in a small window**: press Home during a video call and the picture stays over your other apps,
  with Mute and Hang up on a tap.
- **Raise your hand in a call**: a button in the call tells everyone that you want to speak. A raised hand is a badge
  on the person's picture until they lower it.
- **Share your location**: from the paperclip menu, once, only when you press Send. TalQ never follows where you are.
- **A call starts without the question about nearby devices**: it was asked before the first call, and on some phones
  its buttons did not answer. TalQ needs it only for the names of Bluetooth devices, and asks in the audio output list.

## 0.18.2

- **Your call background follows you to your other devices**: with "Keep my settings in sync" on, the choice of no
  background, blur or one of the pictures that come with TalQ is the same on your phone and your computers. A photo of
  your own stays on the device where you chose it; your other devices keep their own choice then.

## 0.18.1

- **A steadier, more natural call background**: the edge around you no longer shimmers from moment to moment, it
  follows your outline more closely, and with a picture behind you a little of its light falls on your edges, so you
  look part of the picture instead of cut out and pasted on.
- **The background button is with the other call buttons**: it moved from your own picture to the row at the bottom,
  next to the camera button. On a narrow phone, "Switch camera" and "Audio output" move into a "More" button there
  to make room.

## 0.18.0

- **Background in calls**: with your camera on, the button on your own picture lets you blur what is behind you or
  put a picture there instead (eight come with the app, or choose your own). Others see it at once, and your phone
  remembers it for the next call. Off unless you turn it on.
- **Microphone levels in calls**: a green bar beside each person's name moves with their voice, and a green ring
  round your mute button with yours, so you can see that sound is getting through, as on TalQ for desktop.
- **The chat background follows the season until you pick one**: Festive from 1 December to 6 January, Doodles the
  rest of the year. A background you picked yourself stays.
- **"What's new" shows its whole picture**: the picture at the top was cut to a dark strip from its middle and looked
  empty. It is now shown whole, with the title in its centre, as on TalQ for desktop's start screen.

## 0.17.2

- **"Next:" no longer flashes for a muted topic**: opening a chat whose only unread messages are in a topic set to
  "Never" showed the button for a moment, then took it away. It now waits until the chat's topics are known.
- **A muted topic's count is grey from the start**: its tab showed the count in colour for a moment on opening.
- **"Next:" while starting a topic**: the button now also shows above the box where you write a new topic's first
  message, and leads to the topic with the oldest unread message.

## 0.17.1

- **"Next:" leads to the oldest unread topic**: the button above the message box now opens the topic holding the
  oldest unread message, so you read in the order things happened, and it never names the topic you are in.
- **"Next:" comes back after you close it**: closing it with its x used to hide it for the rest of your visit to
  the chat, as soon as you switched topics. Now it comes back as soon as a new message arrives in another topic,
  and tapping it clears the close.
- **Connection diagnostics opens at the top**: the screen used to open scrolled halfway down, so the first checks
  were out of view.

## 0.17.0

- **What's new has a picture**: the screen after an update opens with the release's picture, the same one TalQ
  for desktop shows on its start screen, with the title and version on it.
- **Interface size**: Settings > Appearance > Interface size makes the whole app larger or smaller, from 80 % to
  200 % in eight steps, as in TalQ for desktop: text, icons and cards together. It applies at once, with no restart,
  also to the app's own dialogs, menus and sheets, and stays on this phone (it is not part of "Keep my settings in sync"). With a
  keyboard attached, Ctrl+= and Ctrl+- change it and Ctrl+0 goes back to 100 %.

## 0.16.1

- **Forward always delivers files**: forwarding a file someone else sent you used to send only a line such as
  "[File: video.mp4]", because the server does not let you share other people's files on. Now TalQ keeps one copy
  of it in your own files (Talk/Forwarded) and shares that copy, with its caption. Forwarding the same file again
  shares the same copy: it is stored once, however often you forward it. Nothing is downloaded to the phone.
- **Each voice message is transcribed in its own language**: Transcribe always lets the server detect the language,
  and a language you pick under **Transcribe again** applies to that one message only. A conversation can be in
  several languages, so nothing is kept per conversation any more. The languages you picked last stay at the top
  of the menu.

## 0.16.0

- **Transcribe voice messages**: where your Nextcloud server offers speech-to-text (in its AI settings), a
  **Transcribe** button under each voice message turns it into text you can select and copy, for voice
  messages you sent and ones you received, also under Shared files → Voice. The audio goes only to your own
  server, which passes it to the speech-to-text service your administrator set up, and the transcript is kept
  there for your account. Where the server offers none, nothing changes. (README: "Transcribing voice
  messages" says what a server needs.)
- **Transcribe again, in the language you choose**: a finished transcript has a **Transcribe again** button that
  offers a choice of language: Automatic (the server's own detection), the languages you picked last, or any language the server
  offers (searchable). The choice is kept for that conversation on this phone, which helps with short clips that
  automatic detection can mistake for another language. The transcript can be hidden, shown again and copied.
- **New voice message card**: the message's own sound shape as a waveform you can tap or drag to move through it,
  its length, a playback speed button (1×, 1.5×, 2×, remembered), and a dot on received voice messages you have
  not played yet. To draw the shape, voice messages and audio files up to 3 MB are downloaded once when they come
  on screen (larger ones when you play them), and only the shape is kept.

## 0.15.8

- **See the frame rate you send**: during a video call, your own camera preview shows how many frames per second
  are going out (for example "20 fps"), as TalQ for desktop does. A low number with a good connection usually means
  the camera itself is slowing down, most often in dim light.

## 0.15.7

- **Send debug log is easier to spot**: in Settings > Diagnostics it now sits beside "Share report", the same size,
  each with its icon.

## 0.15.6

- **Private chats stay private in Android's settings**: a chat's own notification settings ("Chat sound") are listed
  under the chat's name, and as "Private conversation" while the chat is marked sensitive, after you leave it, and
  while you are signed out. Before, they kept the name for good once you had changed them.

## 0.15.5

- **Your organisation's settings arrive sooner**: the first start after an update fetches them at once, so a new
  setting (such as "Send debug log") shows up without entering the organisation code again.

## 0.15.4

- **Send debug log**: when your organisation names someone to receive logs, Settings > Diagnostics has a "Send debug
  log" button. The log goes into your own private conversation with them; TalQ does not show you that conversation.

## 0.15.3

- **Your picture takes less room**: in Settings and in the status sheet, tap your picture to change or remove it. The
  two buttons under your name are gone.

## 0.15.2

- **A colleague's shift status reads plainly**: "On break until 14:08 · clocked in 07:02". Before, it read
  "On break - in 07:02 until 14:08".

## 0.15.1

- **Reactions say so**: a notification that someone reacted to your message now reads "Reacted 👍 to: <your message>".
  Before, it showed your own message under their name, as if they had written it.
- **The Unread button lights up** while any conversation has unread messages.
- **Shorter texts in Settings**: Sync, Sounds and Server say less. The server line shows "via <host>" while TalQ goes
  through another entry point.

## 0.15.0

- **Several ways in**: when your organisation's own server cannot be reached from the network you are on, TalQ goes on
  through another entry point that the organisation publishes in its settings file. It does this quietly, with no
  message and no sound, and your account, chats, drafts and links stay exactly as they were. While it is on one,
  Settings > Account shows a second grey line under the server, "Connected through <host>". TalQ goes back to the
  organisation's own server by itself once that is reachable again, never in the middle of a call or while a file is
  being sent, and Diagnostics lists every entry point with its last check. It never switches while a call rings or
  runs. Signing in still needs the organisation's own server. When the organisation adds a new entry point, TalQ asks
  you once to accept it, as it does for a changed server address.
- **A run of photos is one album**: two to ten pictures or videos in a row from the same person, sent within two
  minutes of each other, show as one gallery in a single bubble, two side by side, three with one big, four as a
  square, more in rows sized by each picture's shape. Every picture keeps its own menu, reactions, selection and
  highlight when you jump to it, and tapping one opens it in the viewer, also when the same picture was shared twice.
  Your own reactions are drawn first on a picture, so a narrow one drops other people's before yours, and a video
  that has no preview yet shows its name and size. A caption in an album sits under the last picture. Sending
  several pictures or videos at once, from the tray, by paste or drop, or from another app, now sends them as one
  album, with the text and the quote on the last one. An album that gains newer pictures while you read no longer
  moves the picture you jumped to.
- **Keep my settings in sync**: Settings > Sync has a new switch, off until you turn it on. With it on, your theme,
  chat background, chat list sort and view, message sound and ringtone follow you between your TalQ apps, on the phone
  and on the desktop, through one hidden file in your own Nextcloud Files. The newest change wins, a setting you never
  picked is not sent, and what this phone cannot use stays in the file for the other apps. A sound you picked from
  the phone's own list stays on this phone, and a sound from another device is not applied if it would undo what you
  set for the phone's own channels (Priority, Silent, override Do not disturb); the sync line says so while that
  lasts. A new ringtone waits until the call has ended. Signing out stops the sync on this phone and leaves the
  file where it is.
- **A sound for direct messages, one for groups, and one per chat**: Settings > Sounds has "Direct messages and
  mentions" (the sound you already had) and "Group and other messages", which is "Same as direct messages" until you
  pick one. On Android 11 and later the menu of a conversation has "Chat sound", which opens the phone's own settings
  for that chat alone, so one chat can have its own sound, vibration or silence. A chat you never change keeps
  following its group.
- **One-tap Unread**: the chat list has an Unread button between the search field and the sort button. One tap shows
  only the conversations with unread messages, and a second tap goes back to the view you had before.
- **Privacy policy**: brought up to date with the app lock, the "sent with" line, people search and the copies of the
  APK, and it now says what the settings file holds.

## 0.14.3

- **Opening a chat takes you to its unread topic**: when the only new messages in a conversation are in its topics,
  tapping it in the list opens the topic with the oldest of them. It stays where it was when General or the tab you
  last used has something new, when that topic is muted, or when you came from a notification.
- **Break times and out of office**: where your organisation's staff system provides them, a colleague's break shows
  when it ends ("On break until 12:30"), and someone out of office shows a light-blue "OOO" with a dimmed picture.
- **Push stays where you put it**: TalQ no longer moves your notifications to Google Play services by itself. If the
  push app you chose stops working, it asks once whether to use Google instead.
- **Calls**: a shared screen stays on screen when you turn the phone, the camera sends a full picture more often so
  a frozen picture recovers sooner, and answering asks for the caller's sound and picture sooner.
- **Diagnostics** keeps the last three calls and a longer log, so a problem reported after the next call is still
  there.
- **Chat background previews** in Settings show several drawings instead of one or two.

## 0.14.2

- **New chat backgrounds**: Festive, Doodles, Nature and Shapes are new drawings, scattered at different sizes and
  angles instead of set out in rows, so the pattern looks less like a factory line. They repeat without a visible
  join. Pick one in Settings > Appearance > Chat background; Festive stays the default for the holidays.

## 0.14.1

- **"Unread" shows muted conversations too**: with Show > Unread, a muted conversation with new messages, or one
  whose news is only in muted topics, is now in the list with its grey number. Before, only conversations with a
  number in colour were shown.
- **Festive, the chat background for the holidays**: Christmas trees, gifts, baubles, snowflakes, candy canes and
  more, drawn for TalQ. It is the chat background until you pick another one in Settings > Appearance > Chat
  background.
- **Closer patterns**: the drawings of every chat background now sit closer together, so the pattern reads as one
  texture behind the messages instead of single drawings between them. Doodles and Nature have more drawings.

## 0.14.0

- **A pattern behind the chat**: the messages of a conversation now sit on a faint pattern of small drawings, so
  the chat no longer looks like the conversation list beside it. Pick it in Settings > Appearance > Chat
  background: Doodles (chats, music, coffee), Nature (leaves, flowers, sun and snow), Shapes (rings, waves and
  dots), or Plain for none. It stays put while the messages scroll over it.

## 0.13.9

- **A clear line where a new day starts**: between the messages of two days there is now a line across the chat
  with the day in the middle ("Today", "Yesterday", "Thursday, 3 December"). Before, the day was a small pill that
  was hard to tell apart from the chat behind it, so it looked as if messages showed only their time.
- **The day while you scroll back**: scrolling through older messages shows the day of the top message at the top
  of the chat, so a time always comes with its date. It goes away a moment after the list stops.

## 0.13.8

- **Replying in a topic no longer marks the other topics as read**: the server takes every message you send as
  "read up to here" for the whole conversation, so a reply in one topic made the unread messages in all the other
  topics count as read, on every device, and the "Next: <topic>" shortcut disappeared by itself. TalQ now puts the
  conversation's read position back after your own message, so what you have not read stays unread: for a reply in
  the chat, a reply from a notification, a file or voice message, a text shared from another app, and a message
  forwarded into another conversation.
- **Unread numbers count only what you have not read**: the number on a conversation, on its folder and on the app
  icon no longer counts your own messages or messages you already read in another topic.
- **"What's new" in Settings**: Settings > About opens the list of every version's changes, also for the versions an
  update skipped.
- **Change picture only where it can work**: on a server that does not allow changing your picture, the buttons are
  replaced by a short line that says so.
- **Signal bars in a group call with one other person** show next to the network, as in a call between two people.

## 0.13.7

- **Calls stay up when a phone switches between Wi-Fi and mobile data**: a phone that changed network during a
  call started sending again on a new connection, and the stream the other side was listening to ended without
  anyone telling them, so they heard nothing ("Can't hear them") until someone hung up. Now the phone that
  changed network reconnects the stream it already had, and the other side keeps hearing it after a short gap.
  The call moves to the new network as soon as the phone switches, instead of waiting a quarter of a minute
  for the old connection to give up.
- **A call that goes silent asks again by itself**: when nothing has come from the other person for 5 seconds
  although their microphone is on, TalQ asks for their sound and picture again, a few times and less and less
  often. This also brings back calls with apps that still start a new connection after a network change.
- **Wi-Fi or mobile data on the call screen**: under the call's time, a coloured dot and a word show which
  network the call goes over: Wi-Fi (green), Mobile data (amber) or No network (red). It changes as the call
  moves from one to the other.
- **Signal bars, as in TalQ for desktop**: three bars show how well each person's sound and picture arrive
  (green, amber, red; grey when nothing arrives), worked out from lost packets and jitter every 2 seconds. In a
  call between two people they sit next to the network; in a group call, on each person's picture.

## 0.13.6

- **"Next: <topic>" stays until you use it**: the shortcut to the next topic with unread messages no longer comes and
  goes as you scroll. It stays above the message box until you tap it or close it with its x; after closing it, it
  comes back when something new arrives in another topic.
- **Installing an APK from a chat checks the copy in Downloads**: tapping the same APK again reuses the copy already in
  Downloads only when it has exactly the same contents, never just the same name and size.

## 0.13.5

- **Tapping an app (APK) sent in a chat**: TalQ puts it in Downloads and opens the Downloads list, so one more tap
  installs it. Before, nothing happened, and the APK had to be saved and found with a file manager.

## 0.13.4

- **Everyone's devices show in a call between two people**: when the other person was in the call from two devices
  (say their computer and their phone), you saw only one of them, and your own computer in the same call did not show
  either. Now every device in the call shows. Your own other devices show their camera but you do not hear them, so
  they cannot echo.
- **Switching between speaker and phone keeps the microphone muted**: in a call you had muted, switching the sound
  between the speaker and the phone's earpiece turned the microphone back on.
- **A shared screen the phone cannot show is asked for less**: the phone asked for it again every 10 seconds for as
  long as it was shared; now it stops after a few tries.

## 0.13.3

- **Your own picture**: change it from TalQ. Tap your name at the top of the conversation list (where your server
  has statuses), or go to Settings > Account, and choose "Change picture" to pick a photo. TalQ sends the middle
  square of it, upright and small, without its location or camera details. "Remove picture" goes back to the
  server's default picture. Your new picture shows in TalQ at once; other people may keep seeing your old one for a
  while (in a browser for up to a day). Where your server doesn't allow changing the picture, TalQ says so once and
  stops offering it.

## 0.13.2

- **A shared screen fills the phone turned sideways**: in a call where someone shares their screen, turning the
  phone sideways now shows the screen over the whole display, without the status bar. Tap it to show the call's
  name, the people and the buttons for a few seconds; tap again to hide them. Pinch to zoom works as before.
- **Starting a group call puts you in it at once**: no ringing tone while you wait for the others to join.
- **Cameras under a shared screen**: the people under a shared screen show their cameras (small) instead of
  their pictures, when the camera is on.
- **Shared screens from TalQ for desktop show on the phone again** (with TalQ for desktop 1.0.6 or later).

## 0.13.1

- **Which app sent a message**: touch and hold a message, and under its text the menu says which app sent it,
  for example "Sent with TalQ Android 0.13.1" or "Sent with TalQ desktop 1.0.3". Messages from other apps, and
  from TalQ before this version, say "Sent with another app or an older TalQ".

## 0.13.0

- **App lock**: Settings > App lock > "Lock TalQ" asks for your fingerprint, face or phone PIN when TalQ comes
  back after a while (immediately, or after 1, 5 or 15 minutes; 1 minute at first). It uses the phone's own
  screen lock, so there is no extra PIN to remember, and it is offered only on a phone that has one. Calls still
  ring and can be answered while TalQ is locked; sharing into TalQ from another app asks first too; nothing in
  an open conversation counts as read under the lock, and on Android 13 and later the recent apps screen shows
  no picture of TalQ while the lock is on.
- **What's new**: after an update, TalQ shows the new version's changes once, before you carry on.

## 0.12.2

- **Search finds people too**: typing two or more letters in the conversation search also lists, after your
  conversations, the people on your server you have no chat with yet, under "Start a new chat". Tap one to
  start the chat; the search is cleared once it opens.

## 0.12.1

- **Calls start faster**: answering a call, or joining one that runs, takes about 4 s instead of 6. While a call
  rings the phone gets ready to join it, while a conversation is open it reads what a call there needs, and the
  steps of joining that do not wait for each other now run side by side.
- **Calls go through the nearest signaling server**: where your server lists several, the phone measures
  which one answers fastest from where you are (once per network and half hour) and uses it; should it
  fail, the call goes through the one your server named. Diagnostics shows each with its time.
- **The version** is at the top of Settings and on the sign-in screen.
- **Push off on the server**: the conversation list says "Push is off on your server", Settings and
  Diagnostics say that its admin can turn it on, and the shared Diagnostics report has the command for that.
- **A topic someone else starts** leaves General as soon as the server has made it: its first message no
  longer stays there, nor counts there as unread.
- **"Next" topic button**: it also goes to a topic set to Never where someone named you (its "@" is red).
- **Your own sound and picture are ready a second sooner**: the phone offers them while it is still
  joining the call, not after the server has confirmed the join.
- **You see when they answer**: the ringing tone stops the moment the other side joins, and the call
  says "Answered · connecting…" until their sound arrives.
- **Diagnostics report**: it now has the steps of the last call with their times, to find out where a
  slow call lost its time.

## 0.12.0

- **Group calls**: group and public conversations have the call buttons too. A call that runs in a
  conversation shows "Call in progress" with Join under its top bar.
- **A group call rings** like a one-to-one call, with the conversation's name and picture. Not answered,
  it waits as a quiet "Group call in progress" notification with Join while the call runs. Conversations
  with call notifications off do not ring.
- **Everyone in the call**: with two or more other people, each has a tile with their camera or picture,
  their name, a mark when their microphone is off and a frame while they speak. The phone asks for each
  camera only in the quality its tile needs.
- **Shared screens**: a screen someone shares fills the top of the call, in group and one-to-one calls.
  Pinch to zoom and drag; double tap shows the whole screen again; turned sideways, the screen gets the
  whole display. Several shares at once: chips switch between them.
- **Leaving is leaving**: someone leaving a group call removes only their tile; the red button says Leave.
  Nobody else in the call for a minute ends it.
- **Only what the conversation allows**: where you may not send video (or anything), the phone sends
  audio only, or listens, and says so in one line.
- **Ringing while you call**: an outgoing call plays a ringing tone until someone answers.
- **Calls ride out a lost network**: a call now comes back after up to about 30 s without any network
  (it ended after 20 s of "Reconnecting…" before).
- **Invite code field**: what you type or paste turns into capitals with the code's dashes in place
  (`XXXX-XXXX-XXXX-XXXX-X`); the caret stays where you are, and deleting a dash deletes the character before it.

## 0.11.0

- **Use with an organisation**: the sign-in screen has one more button. An organisation's invite code sets the
  server (fixed from then on), the ERP address for shift status, and the organisation's name, logo, colour,
  default theme and a welcome line. A code is random, 17 characters, and cannot be guessed or forged: the
  organisation's settings come from a file that only its code opens and only the developer can sign. Signing
  out keeps the organisation; "Use without an organisation" goes back to the public app.
- **The organisation's colour** takes the place of the teal on all four themes, made lighter or darker where
  needed so that text and icons stay readable; where no shade of it would, the theme keeps its own.
- **A link opens it**: `talq://organisation` with a code shows the organisation's card; nothing changes without
  your tap. Signed in to that organisation's own server, the card applies the organisation (its look, its ERP
  address and its fixed server) without a new sign-in.
- **TalQ for desktop shows that you use TalQ Android**, and which version, beside your name: the app tells the
  people in a conversation it has open, and in a call.
- **The sign-in stays on the organisation's server**: a server that sends the sign-in anywhere else is refused.
- **The organisation's file is looked at again every few days**: a new logo or colour arrives by itself; a new
  server address is shown on the sign-in screen and taken only when you tap it.
- **Folder sync starts on** with an organisation.
- **Settings > About > Privacy** opens the privacy text, which now also lists the public STUN server used when
  your Nextcloud names none, what goes to the call servers, when push moves to Google, what the Diagnostics
  report holds, and that uninstalling does not revoke the app password.
- **Diagnostics** says whether an organisation is set (with its random id) and keeps anything shaped like an
  invite code, and the queries of all addresses, out of the shared log.

## 0.10.0

- **Opens on your conversations at once**, also offline: the list as you last saw it, kept encrypted on the
  phone until you sign out. One line under the header says whether it is being updated or you are offline.
- **Chats open on their messages at once**, also offline: the newest hundred or so of the chats you used last
  and of their topics, kept encrypted too. Never those of sensitive conversations or of another server.
- **Jump to a message, however far back**: a quote, a notification or "Show in chat" opens the messages around
  it, and "Jump to newest" brings you back. Nothing counts as read meanwhile.
- **Unsent messages go by themselves** once the app is back online, also when you open it again later. The chat
  is looked through for them first; one that stays unclear waits for Retry. Until then the list says "Not sent:".
- **Topic line**: "+", then General, then the topics. The tab that mixed all topics is gone; unread messages in
  an older topic get a tab of their own, and a chat without topics looks as before.
- **Starting a topic**: "New topic" is also the first row of All topics, and what you typed for one waits as a tab
  of its own until it is sent.
- **Topic marks and menus**: "@" is red-orange when someone mentions you and amber for everyone, the muted bell
  shows on the open topic only, and touch and hold (or a right-click) in All topics opens a topic's menu.
- **Muted messages have a grey count of their own** beside the coloured one: in the list, on folder headers, in
  the topic line and in All topics.
- **Sort and filter the list** with the button beside the search field: by recent activity, unread first or name;
  only unread, favorites, direct messages, groups or archived. A chip says so; tap it to show all again.
- **A menu for each chat**: touch and hold it in the list (or right-click) for read or unread, favourites,
  notifications, archive, important, call, folder and leave. Leaving a group as its only member says first that
  this deletes it. Writing in an archived chat brings it back.
- **Members of a group**: tap its name (or ⋮ > Members) to see who is in it, with presence and roles. Moderators
  add people, groups and teams, remove them, and make or unmake moderators.
- **"Draft:" in the list opens the tab that holds the text.**
- **Files wait above the box until you send**: photos, videos and files show with an x, "+" adds more and the box
  is their caption. They stay with their chat, also after a restart.
- **Drop and paste**: drag files onto a chat, paste a picture or file, or pick a GIF or sticker from the keyboard.
- **A text that is too long is no longer cut**: one line says how much is over, and Send waits.
- **Videos are made smaller before they are sent** (up to 1280 px) where that helps; "Original" sends them as
  they are.
- **Videos lose their location before they are sent** (MP4, MOV, 3GP, Matroska, WebM), and so do M4A sound files
  that name a place. One where that can't be done waits, and you can send the original.
- **Typing**: "typing…" under the name in a one-to-one chat, and who is typing above the box in a group, with
  Talk's high-performance backend. Others see yours while the chat is open, when your Talk settings share it.
- **Bots in the @ list**, after the people, where you may see them. Scheduled messages show names in their edit box.
- **Delete several messages at once**; moderators can delete other people's. Edit and Delete hide where the server
  would not take them, and a quote follows its message when that is edited or deleted.
- **Reply, or mark as read, in a message notification**, also with the app closed. A reply goes into its topic, and
  the notification says how it stands until it is in the chat.
- **An alert of its own for direct messages and mentions**: one-to-one chats, your name, and answers to you. The rest
  is "Other messages"; Settings > Notifications opens Android's page for each.
- **Recent conversations in the share sheet** of other apps (Android 10 and later) and under touch and hold on the
  app's icon; their notifications show among the phone's conversations (Android 11 and later).
- **"Notifications are off"** stays dismissed until something changes.
- **Signing out before the server has answered** still tries to tell it, for five seconds at most; the sign-in
  screen says when it could not.
- **Diagnostics and the start screen** say what is underneath when the server is not reached.
- **The privacy text** (`PRIVACY.md`) is written anew: what stays on the phone, what goes where, what signing out deletes.
- **Fixed**: "Send later" and the paperclip no longer show in conversations on another server, where they cannot
  work; on a tablet, Esc no longer hides the app while a conversation is open.
- **Fixed**: a topic that is gone gives its unsent text back to the conversation, a cleared history empties the open
  chat, reading General does not mark a topic's new message as read, and General finds its older messages in a busy
  chat.
- **Fixed**: older messages that could not be loaded say so, with "Try again", instead of reloading without end.
- **Fixed**: a refused message has "Edit", and one whose quoted message is gone can be sent without it; a photo asks
  for the camera first and is not lost when Android closes the app meanwhile; a file keeps its reply after a restart.
- **Fixed**: only messages that were on screen count as read, also when many come at once; one marked unread
  elsewhere is unread here too; answering a notification leaves those of other topics.
- **Fixed**: a chat that is closed to you and messages that disappear leave the phone, notifications do not name
  sensitive conversations, and a phone removed on the server forgets all it kept.

## 0.9.2

- **Conversation header**: the name gets the room; on a narrow screen Video call, Mute topic and
  All topics are in the ⋮ menu. The status line ends in "…" when it does not fit, and the tab
  name is no longer repeated under the name when the topic strip shows it.

## 0.9.1

- **Forward one message** straight from its touch-and-hold menu (no need to Select first).
- **Fixed**: on the light theme, unread numbers were dark on teal and hard to read; they are now
  light on a deeper teal.

## 0.9.0

- **Drafts stay in their chat**: text you started, and the message you reply to, wait in their
  conversation and topic until you send them, also when you go back or open another chat. The
  list shows "Draft:" with the text. Drafts are kept until you sign out or the app is closed.
- **Reply opens the keyboard**: swipe a message or tap Reply, and the cursor is in the box.
- **With a hardware keyboard**, Enter sends, Shift+Enter starts a new line, Alt+Enter sends
  silently and Esc cancels a reply.
- **Read up to where you stopped**: a chat counts what has been on screen, also halfway through a
  long backlog, and the unread counts drop as you scroll.
- **New messages arrive in view**: at the top of the conversation list, a chat that gets a message
  shows at the top instead of just above the screen.
- **Badges show who needs you**: red-orange with "@" when someone mentions you, amber for a mention
  of everyone; the numbers are easier to read on the light theme. Folder headers show only what is
  unread, open or closed.
- **Back online at once**: when the network returns, chats, the conversation list and files that
  failed for want of a connection carry on by themselves. Meanwhile one line under the header says
  "No connection", or "Connecting…" while the server does not answer.
- **A notification opens on its message**: the chat's newest messages load when the notification
  arrives, so tapping it shows them without waiting.
- **Notifications off?** The conversation list says so in one line, with Fix to turn them back on.
- **Photos open at once**: the full-screen picture starts from the copy the chat already shows and
  sharpens when the large one arrives; if that fails, one line offers Retry.
- **Calmer to read**: inline code is a faint tint at the size of the text around it, topic tabs lose
  their letter discs and a muted topic stays quiet, a topic name on the list leaves room for the
  message, and day and month names are in English like the rest of the app.
- **With a mouse**, a right-click opens the menu of a message, a chat or a folder, and rows light up
  under the pointer.
- **Edit and delete your own messages** from the touch-and-hold menu, while the server still allows
  it. Edit opens the text in the box under an "Editing" bar; X, Esc or Back cancels it and brings back
  what you were typing. On a hardware keyboard, Up in an empty box edits your last message.
- **Type @ to mention someone**: matching people of the conversation, and everyone where the server
  offers it, show above the box with their status. Tap one, or press Enter or Tab on a keyboard; the
  box shows the name, and the message notifies that person.

## 0.8.1

- **Your status is at the top of the conversation list**: your picture, name and status sit in
  the header, as in TalQ for desktop. Tap them to change your status. It is no longer in Settings.
- **Search your conversations**: the field under the header filters the list by name as you type,
  ignoring case and accents. Folders stay, shown open. The X or Back clears it.
- **Start a conversation** with the + in the header: find a person by name and tap them to chat, or
  pick "New group", name it and add people. "Note to self" is there too where the server offers it.
- **Fixed**: on a tablet, "Select a conversation" beside the list was black on the dark themes.

## 0.8.0

- **Set your own status**, the same one TalQ for desktop and Nextcloud on the web show. Settings
  now starts with a Status row: tap it to pick Online, Away, Do not disturb or Invisible (and Busy
  where the server offers it), set a message with an emoji or pick one of the server's, choose
  when it clears, or clear it. The phone only changes your status when you set it.
- **Send silently or later**: touch and hold the send button. "Send silently" notifies no one;
  "Send later" offers in 1 hour, in 3 hours, tomorrow 8:00 or 18:00, next Monday 9:00, or "Pick a
  time…". If the server refuses, your text stays in the box and the app says why.
- **Scheduled messages** in a conversation's menu lists what waits there: edit its text or time, or delete it.
- **Select several messages**: touch and hold a message, then "Select"; taps add more. The top bar
  has Copy, Forward and Cancel. Copy puts them on the clipboard in order, each under its author and
  time. Forward sends them in order to the conversation you pick: a text "Forwarded from" its
  author, a file shared again.
- **Voice messages**: with the box empty, the send button is a microphone. Touch and hold to record,
  let go to send, slide left to discard; or tap to record and tap again to send. A recording goes to
  the conversation and topic where it started, also when you leave first; under a second is dropped.

## 0.7.1

- **Update starts one download.** Tapping Update again while it downloads did start the download
  again (three taps, three downloads). The button now shows "Downloading…" and waits; once the
  download is done, Update opens Downloads, where you tap it to install.
- **Archived conversations are out of the list**, as in TalQ for desktop and Talk on the web (they
  used to sit at the end of the list, also inside folders). An "Archived" row at the end shows them.
- **Shorter texts in Settings**: one line each, for updates, folders, sounds, push, calls and the
  diagnostics report.

## 0.7.0

- **Folders for your conversations**, the same folders as in TalQ for desktop. Touch and hold a
  conversation for "Move to folder": pick a folder (the one it is in is checked), make a new one
  with "New folder…" (the conversation goes into it), or take it out with "Remove from folder". A
  conversation is in one folder at most.
- **The list in folders**: each folder is a header with its name and the number of conversations
  in it, in your order, and "Other" at the end holds the conversations in no folder. Tap a header
  to close or open the folder. A closed folder shows how many unread messages it holds: red-orange
  (with "@") when someone mentioned you, amber for another mention, the usual colour otherwise; a
  conversation set to Never adds nothing. Favourites stay on top inside their folder.
  A conversation opened from a notification, or open beside the list on a wide screen, opens its
  folder.
- **Touch and hold a folder's header** for Rename…, Move up, Move down, Sort folders A to Z and
  Delete folder (no question asked: its conversations go back to Other). New and renamed folders
  keep the list in name order until you move one by hand; after that a new folder goes at the end.
  Up to 50 folders; a name has up to 40 characters (a longer one is shortened, and the app says
  so), and two folders cannot have the same name, whatever the case. A name with characters the
  phone does not know yet (newer than its Unicode tables) is refused, so that TalQ for desktop
  reads it as it was typed.
- **Settings > Folders > Show folders**: draw the list in folders or flat, on this device. Making
  your first folder turns it on; turned off, the folders are kept and the list is flat as before.
- **Settings > Folders > Keep my folders in sync** (for each account, off until you turn it on):
  keeps your folders the same on this phone and on every other device you turn it on for,
  including TalQ for desktop. It is the same file desktop uses: one small hidden file,
  `.talq-folders.json`, in your own Nextcloud Files, with the folders' names, their order, which
  conversations are in them (by room code; no conversation names or messages) and whether they
  are open. Nothing about folders goes to the Talk server. Turning it on first checks that your
  server saves that file safely (with a tiny test file it normally deletes right away); if it does
  not, or cannot be reached, the switch goes back off and says why. Under the switch: when it last
  synced, or why it is paused, and "Sync now". Turning it off stops syncing and leaves the file in
  place. A folder deleted on one device is deleted on the others.
- **When it syncs**: when the app comes to the front (at most every two minutes), about ten
  seconds after you change your folders, when the app leaves the front with a change not yet synced,
  every ten minutes while it is in front, soon after the network comes back (after a failed try,
  or with a change not yet synced), and with "Sync now". Nothing runs in the background, so a
  change made on another device arrives the next time you open the app.
- Folders stay on the phone when you sign out (for each account) and come back when you sign in
  to the same account again.
- Not in this version: notices about sync (a change that came from another device, sync paused)
  appear only in Settings; there is no drag and drop into folders. The folder screens and the sync
  were built from TalQ for desktop's own rules but had not run on a phone, or against a server and
  TalQ for desktop together, when 0.7.0 was made.

## 0.6.5

- **Settings > Diagnostics** also tells where Google push comes from: Google Play services
  signed by Google, a replacement signed by someone else (such as microG, or what an emulator app
  like GBox brings), or none; and whether the app runs inside another app (such an emulator app
  keeps the apps it runs in its own folder; updates must then be installed from inside it, and it
  must be let run in the background). Both are in the shared report.

## 0.6.4

- **Builds with an update channel** (organisation builds, not the store or GitHub ones): "Update"
  now downloads the new version itself, through Android's own download manager, from the
  channel's password-protected share (its server allows no public link without a password, which
  the browser download of 0.6.2 and 0.6.3 needed). When the download is done, tap its notification
  (or open it in Downloads) and confirm to install; the app still installs nothing itself.

## 0.6.3

- **Settings > Diagnostics**: what the app can and cannot reach, each line with a coloured dot.
  The server (answer time, versions, the account), push (how it arrives, the last push, whether
  Android allows notifications and full-screen calls, whether battery saving holds the app back),
  the call signaling server (a real sign-in, closed at once) and every STUN and TURN address the
  server hands out (each asked for an address or a relay, as a call would), the network (Wi-Fi or
  mobile, VPN, metered, IPv6, proxy) and shift status. A red line that a setting fixes opens that
  setting. The checks run only on this screen, never in the background.
- **Share report**: everything on that screen plus the app's recent log as one text file, through
  the usual share sheet (into a chat, by email...). It leaves out passwords, keys, the signaling
  ticket and call credentials.
- **Settings > Sounds**: pick the message sound and the call ringtone: the phone's own, one of the
  app's tones (the same as TalQ for desktop: six message tones, seven ringtones), any sound from
  the phone, or silent. Picking one plays it. A new sound replaces that notification channel, so
  Android's own settings for it (importance, vibration) start again from the app's defaults.
- Builds with an update channel look for a new version every two hours while the app is in
  front, also when it stays open all day (0.6.2: twice a day).

## 0.6.2

- **The conversation that is already open stays as it was** when you tap a notification about
  it, share something into it or use "Show in chat" in its shared files: it comes back to the
  front, switches to the right topic and scrolls to the message, and the unsent text in every
  tab is kept (it used to open afresh and lose it).
- **Previews show messages as the chat does**: the chat list, quotes, the reply bar, the topic
  list and notifications no longer show markdown markers or backslashes (`**`, `\[`).
- **Settings, Calls** (Android 14 and later): says when Android does not let the app show
  incoming calls full screen (a call then rings as a notification only, also on the lock
  screen), with a button to the system page that allows it.
- The app tells the server its real version (it said 0.1.0).
- A conversation list reload that failed is no longer hidden by an older one that worked, and an
  old failure no longer shows over a list that was just reloaded.
- A branded build learns about its updates from its organisation's own update channel: it looks
  at most twice a day and offers a newer version at the top of the conversation list and in
  Settings. Update opens the download in the browser; you open the file and Android asks before
  installing it. The app itself installs nothing and asks for no permission to (an unknown app
  that installs other apps is blocked by Google Play Protect). The public app has none of this
  (its stores update it).
- Third-party notices: the code inside the WebRTC library (used for calls) is now listed as it is
  in the app, each part with its full license text, including the parts the webrtc-sdk build
  adds under the Apache License 2.0.

## 0.6.1

- **Tablets, unfolded phones and wide windows** (at least 600 dp wide and 480 dp tall) show the
  conversation list on the left and the open conversation on the right. The open conversation
  is highlighted in the list; with none open the right side says "Select a conversation".
  Shared files and Settings open on the right too. Smaller windows, and a phone turned
  sideways, keep the phone layout.
- **The divider between the two can be dragged** (the list from 280 to 560 dp wide; TalkBack
  users have "Make the list wider / narrower" on it). The width is kept on the device. On a
  foldable held half open like a book, the divider sits on the hinge.
- Folding, unfolding, turning the device or resizing the window switches between the layouts
  on the spot and keeps the open conversation, its tab and the unsent text.
- Beside the list, a conversation has no back arrow, and back leaves the app (the list is
  already on screen); back from Shared files or Settings returns to the conversation.
- In the wide layout, messages may be up to 480 dp wide (310 dp on a phone).
- A conversation you have just read no longer shows its unread count again for a few seconds
  when a list reload that was already on its way comes back.

## 0.6.0

- **One-to-one calls, audio and video.** A one-to-one conversation has a phone and a camera
  button at the top. Calls go through your Nextcloud's Talk high-performance backend (its
  signaling server and media server), the way TalQ for desktop and the Nextcloud web app call,
  so a call works with both, in either direction. On a server without that backend the buttons
  do not show.
- **Incoming calls ring like a phone call**: full screen, also over the lock screen, with the
  ringtone, Answer and Decline. The ringing stops when the caller gives up, when you answer on
  another device, or after 45 s, and then leaves a missed call with "Call back". Declining also
  takes the call off your other devices (the caller keeps ringing until they give up: Talk has
  no way to send a decline). A call in a group conversation does not ring; group calls are not
  in this version.
- **In a call**: the other person's video full screen (their picture when they have none), your
  own preview in a corner, mute, camera on and off, front or back camera, earpiece, speaker,
  Bluetooth or a headset, the duration, and a note when nothing arrives from the other side
  ("Can't hear them"). In an audio call the screen goes dark at your ear.
- **The call keeps running** with the screen off or in another app: the notification shows it,
  with Hang up, and the conversation list has a bar back to it. A regular phone call puts it on
  hold. A short loss of the network shows "Reconnecting…" and either comes back or ends the call.
- The microphone (and the camera for a video call) is asked for when you place or answer your
  first call; the camera can also be switched on later in a call.
- Placing a call from the lock screen (Call back on a missed call) asks to unlock first.
- The app is larger: calls bring WebRTC's native library. It is included for ARM phones and
  tablets only, so x86 emulators and x86 Chromebooks can no longer install TalQ.

## 0.5.7

- **Italic and bold around inline code show correctly again.** 0.5.6 drew
  ``*run `rm *.tmp` first*`` (a star inside the code) with its stars instead of in italic; the
  rule behind that is undone, so emphasis is drawn as in 0.5.5 again, with escapes still
  respected. (The 0.5.6 change to `*a *b*` goes with it.)
- **Link labels with code or links in them.** A `]` inside inline code no longer ends a link's
  label (`` [`a]`](https://…) `` is one link again), and a link written inside another link's
  label is drawn as a link in plain brackets instead of a link inside a link.

## 0.5.6

- **Escaped characters show without their backslash.** A message whose text was escaped
  (`\[approved\]`, `\*`, `\_` and the like: servers and bots do this so the text cannot turn
  into a link, bold or code) now shows `[approved]`, `*`, `_`, as the Talk web app does, and an
  escaped `*` or `_` no longer starts or ends bold or italic. Links carry no backslash either,
  in their text or their address: `https://example.com/\~user` opens
  `https://example.com/~user`, and `\[https://example.com\]` shows the brackets around the link.
- Two small formatting fixes on the way, again as the Talk web app draws them: in
  `[a] and [b](https://…)` only "b" is a link (the text in between was swallowed into it), and in
  `*a *b*` only "b" is italic.

## 0.5.5

- **A reaction no longer leaves a one-to-one conversation "1 unread".** In a one-to-one
  conversation Talk counts a reaction to your message as an unread entry (and shows it as the
  last message); reading the chat to the bottom now counts it as read too, also when the
  reaction arrives while the chat is open. A conversation stuck at "1" this way clears the next
  time you open it.

## 0.5.4

- **Mute a topic with one tap**: while a topic is open, the bell at the top mutes it (its
  notifications go to Never) or unmutes it again; a message offers Undo. Press and hold a
  topic for the finer choices (all messages, mentions only) as before.
- **You can see which topics are muted**: on the topic strip a muted topic shows a slashed
  bell after its title, and a topic set to mentions only shows "@", as in TalQ for desktop.

## 0.5.3

- **Read status on your own messages**, as in TalQ for desktop: after the time, ○ means
  delivered and ◉ (in the accent colour) means everyone in the conversation has read it. It
  follows live while the chat is open. Shown only when your server offers it and you share
  your own read status (a Talk setting): without that, Talk does not tell anyone how far the
  others have read, and every message shows ○.
- **The branded build says when the phone is not paired with the ERP**: a notice at the top
  of the conversation list ("Shift status is off"), with Pair (opens Settings) and Not now
  (hides it for a week). It also appears when the ERP no longer accepts the phone.

## 0.5.2

- Settings showed "Theme" twice: the old fixed line ("Follows the system") from before the
  theme choice existed is gone.

## 0.5.1

- **Themes.** Settings, Appearance, Theme: Ember, Warm and Vivid (dark) and Paper (light),
  the four of TalQ for desktop, or "Follow phone" (Vivid when the phone is dark, Paper when it
  is light), which stays the default. The choice applies at once, also on the share screen, and
  the status bar icons follow it. It belongs to the phone, not to the account: signing out
  keeps it.

## 0.5.0

- **Notifications without an extra app.** On a phone with Google Play services, notifications
  now come straight through them: there is nothing else to install. Your server still
  encrypts every notification end to end; Google carries it without being able to read it,
  and TalQ uses no Firebase library and no Google account information.
- **Settings shows how notifications are delivered** ("Delivered by") and can switch between
  Google Play services and a UnifiedPush app such as ntfy, when one is installed. A phone that
  already used ntfy keeps it, also after signing out and in again. If the push app you use is
  removed, notifications carry on through Google Play services by themselves.
- On Honor and Huawei phones Settings says how to keep notifications coming once the app is
  swiped away (App launch, Manage manually).
- **Two variants of the public app**: the standard one with the Google route, and one without
  it for F-Droid (`-foss`), which uses a UnifiedPush app only. Both have the same app id; one
  can replace the other only when both are signed with the same key.
- Signing out now also forgets which tab each conversation was last open on.
- A privacy policy (`PRIVACY.md`) and store descriptions.

## 0.4.3

- **A branded build is signed with its own release key** (its file sits next to the public
  app's, outside the repository; see app/build.gradle.kts). An earlier branded build was
  signed with a different key, so Android will not update it to this version: uninstall it
  first (you then sign in again). Nothing changes for the public app.

## 0.4.2

- **The first published build of the public app**, signed with the project's release key
  (certificate SHA-256 `44:E6:9A:2F:37:24:31:C0:DE:0B:08:C8:C2:9B:5F:65:44:B0:93:95:09:62:48:18:F5:E6:02:28:2E:AF:06:9B`).
  Test builds before it were signed with a different key, so Android will not update one of
  them to this version: uninstall it first (you then sign in again).
- **The branded build signs in to its own server only.** Its sign-in screen has no server
  address to type or pick: it always uses the address built into the app, also when the
  server names a different address of its own during the sign-in.
- **The branded build has its own launcher icon**: TalQ's Q in the organisation's colour
  instead of its bare logo, so it is not mistaken for the organisation's other apps. The
  notification icon is the Q as well.

## 0.4.1

- **A much smaller download.** The app is now built the way a finished app is: code and
  pictures it never uses are left out, so the APK is about 3.6 MB instead of 32 MB. It is no
  longer a debugging build either, so it should also run quicker. It updates an earlier TalQ
  signed with the same key in place and keeps your sign-in.

## 0.4.0

See at a glance whether a colleague is reachable, and whether they are working right now.

- **Presence dot.** In one-to-one conversations the avatar carries a small dot at the bottom
  right: green when the person is online, amber when away, red for "do not disturb" and
  "busy". No dot means offline. It is in the conversation list and at the top of the open
  conversation, and follows the server about every half minute while you look at it.
- **Who they are right now, in words.** At the top of a one-to-one conversation, under the
  name: "Online", "Away", "Do not disturb", "Busy" or "Offline", or the person's own status
  message with its icon when they set one. In a conversation with topics the name of the open
  tab moves one line down.
- **Shift light.** If your organisation has an ERP that knows the rosters, the avatar also
  carries a small rounded square at the bottom left: green for on shift, amber for on a
  break, grey for off shift (the avatar is then dimmed as well). The top of the conversation
  says it in words, before the presence. A colleague the ERP knows nothing about shows no
  square at all. The square and the dot answer different questions: the square is "are they
  at work", the dot is "is their app open".
- **Shift status needs a one-time pairing** (Settings, "Shift status", "Pair with ERP"): your
  browser opens the ERP's approval page, you approve this phone there, and the app continues
  by itself. No password is typed into the app. The key the ERP hands out is stored encrypted
  on the phone, is only ever sent to that ERP (never to your Nextcloud server), and is removed
  when you sign out or tap "Unpair". If the ERP stops accepting the phone, Settings says so
  and offers to pair again.
- Shift status is asked for the people in your conversation list, about every two minutes,
  and only while the app is open on the screen.
- **A branded build for an organisation.** Besides the public app there can now be an
  organisation's own build: its own name, icon and logo, its server already filled in on the
  sign-in screen and its ERP address built in. It is a separate app and installs next to the
  public one. In the public app the ERP address is typed in Settings ("ERP address"); as long
  as it is empty nothing about shifts is shown or sent.

## 0.3.1

- **A muted topic stays silent.** A topic you set to "Never" no longer shows any notification:
  no messages, no mentions, no replies and no reactions (the server still sent those for a
  muted topic). The same goes for a conversation set to "Never". A topic you switched back on
  inside a muted conversation still notifies.
- Setting a topic or a conversation to "Never" also removes its notifications that are
  already showing.
- **Unread number on the app icon.** The icon shows how many messages are unread, leaving
  out muted conversations and muted topics. It follows what you read here and on your other
  devices, and goes away when everything is read or you sign out. The number is shown on
  Honor and Huawei home screens; other phones show their usual dot or count from the
  notifications.
- When several messages of a conversation with a muted topic arrive, a notification may
  appear a moment later than before: TalQ first checks which topic the message is in.
  If that cannot be found out (no network at that moment), the notification is not shown at
  all in a conversation that has a muted topic: a muted topic must never fire. The message
  still counts on the icon when its topic is not muted.
- The icon number also catches up on its own about twice an hour (messages that send no
  notification, such as those in a group set to mentions only, and things you read on
  another device). Between those moments it is as of the last notification or the last time
  TalQ was open. A phone that restricts TalQ's background activity may do this later or not
  at all.
- Signing out while a notification was still being prepared no longer shows it afterwards
  or puts a number back on the icon.
- Calls, invitations and reminders are not affected by "Never".

## 0.3.0

Files: send them, open them, find them again.

- **Send files**: the paperclip next to the message field sends photos and videos from your
  gallery, a new photo from the camera, or any file. What you typed goes along as the
  caption. Files go into the topic you are in.
- **Smaller photos by default**: photos are shrunk before sending and their location data is
  removed. "Send original" in the attach sheet turns that off.
- **Uploads you can see**: each file shows its progress in the chat and can be cancelled. An
  upload that fails stays in the chat with Retry. Uploads carry on, with a notification, when
  you leave the app.
- **Share to TalQ**: "Share" in another app now offers TalQ. Pick the conversation and the
  topic, add a message, send.
- **Open files in the app**: tap a file and it downloads right on its card, then opens in a
  suitable app. If nothing on the phone can open it, TalQ says so and offers to save it.
- **Save and Share**: press and hold a message with a file to save it (pictures to Pictures,
  everything else to Downloads) or to pass it to another app. No storage permission is asked.
- **Pictures**: swipe sideways through the pictures of the chat or topic you are in. Pinch or
  double-tap to zoom. Save and Share are at the top.
- **Videos** play inside the app: tap the thumbnail. If a video cannot be played that way it
  is downloaded and opened in another app.
- **Voice messages and audio** play right in the chat, with play/pause and a bar you can drag.
  Only one plays at a time, and it stops when you leave the conversation.
- **Shared files**: the conversation menu has "Shared files": everything shared there as
  Media, Files and Voice. Tap to open, press and hold to save, share, or jump to the message.
- Your sign-in is only ever sent to your own server, also when a download or a video is
  redirected somewhere else.

## 0.2.0

Topics now live inside the chat, one tap away, instead of on a screen of their own.

- **Topic strip**: a row of chips under the top bar: All, General, then your topics, unread
  ones first. Tap a chip to switch; the chat changes in place. Each topic keeps its own
  place, draft and reply while the conversation is open.
- **Opens where you left off**: a conversation opens on the topic you last had open there
  (General the first time). Back leaves the conversation in one press from any topic.
- **Next unread**: when you have read a topic to the end and another one has something new, a
  "Next: topic (3)" button above the message field takes you straight there.
- **All topics**: a button in the top bar opens the full list with a search field, for
  conversations with more topics than fit on the strip.
- **Press and hold a chip** to set that topic's notifications (Default, All messages, Mentions
  only, Never), rename it, or mark it as read. A topic set to Never shows a grey count.
- **New topic**: tap "+", give it a title, and write its first message. Nothing is created
  until you send; switching away drops it.
- **Chat list**: when the newest unread message is in a topic, the topic is shown as a small
  button on that conversation. Tap it to open the conversation right on that topic.
- The separate topic list screen is gone.

## 0.1.0

The first version of TalQ for Android: a Nextcloud Talk client where topics come first.

- **Sign in** to your Nextcloud server through your browser. TalQ only ever stores an app
  password, encrypted on the phone, and removes it from the server when you sign out.
- **Chat list**: all your conversations, newest activity first, with unread counts, a mention
  marker and the latest message.
- **Topics**: a chat that has topics opens on its topic list. Each topic shows its title,
  latest message, time and how many messages you have not read. "General" holds everything
  written outside a topic. You can start a new topic, mute a topic, or switch to the
  whole-chat view where all messages appear together.
- **Chats without topics** open straight into the conversation.
- **Messages**: sender, time, formatted text (bold, italic, code, quotes, lists, links),
  mentions, reply quotes, image previews with a full-screen viewer, file cards and reactions.
- **Writing**: send a message, reply to a message (swipe or long-press), write into the open
  topic, add or remove a reaction. A message that could not be sent stays visible with a
  retry; nothing is lost silently.
- **Reading**: a chat opens at the first message you have not read. Reading one topic does not
  mark the other topics read.
- **Notifications** while the app is closed, through a UnifiedPush app on the phone (for
  example ntfy) and the server's web push. Tapping one opens the conversation, in the right
  topic. Notifications you read elsewhere disappear, and the chat you are looking at stays
  quiet. Settings shows whether notifications are working and what to do if they are not.
- **Light and dark themes** that follow the system.

Not in this version: calls, polls, voice messages, sending files, editing or deleting
messages, search.
