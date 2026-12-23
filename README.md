# Twill

Twill is an SMS/MMS app for Android, built on the new [GrapheneOS Messaging](https://github.com/GrapheneOS/Messaging) app (the Jetpack Compose rewrite, v13+).

A twill is a weave of many threads. The name reflects the idea: one inbox that brings several messaging protocols together. Today Twill does SMS/MMS, private Nostr messages and Delta Chat.

## Features

Everything from GrapheneOS Messaging, plus the features below. Settings are grouped by protocol (**SMS Settings**, **Nostr Settings**, **Delta Chat Settings**), with app-wide items such as open source licenses on the main Settings page.


| Feature | Where to find it | Default |
| --- | --- | --- |
| **Delay sending.** Holds a message for 3 seconds after you tap send. A ring counts down around the send button, which turns into an X; tap it to cancel. Leaving the chat during the wait still sends it. | Settings › SMS Settings › Advanced, first in the Advanced section | Off |
| **Scheduled messages.** Pick a date and time for the message in the composer. When a chat has pending scheduled messages, a clock with a count appears next to the call button; tap it to see and cancel them. Text only. | Long-press the send button (on dual-SIM phones, pick Schedule message from the menu) | — |
| **Keep unread at top.** Unread chats, including ones marked as unread, sort above read ones. Pinned chats stay first. | Settings › SMS Settings | Off |
| **Website link previews.** Shows a title, description and image under links. | Settings › SMS Settings › Privacy, next to YouTube link previews | Off |
| **Custom emoji pictures.** Nostr custom emoji in messages and reactions show their pictures instead of their names. Each picture comes from a server the sender chose, which sees your IP address. | Settings › SMS Settings › Privacy | Off |
| **Send long messages as MMS.** Text that needs more than one SMS is sent as a single MMS instead of several parts. | Settings › SMS Settings › Advanced, last in the MMS section | Off |

## Using Twill without SMS

Twill can be used only for Nostr and Delta Chat, alongside another SMS app. Choose **Use Twill without SMS** on the first screen, or turn off **Use Twill for SMS/MMS** at the top of **Settings › SMS Settings** (if Twill is your default SMS app, it asks you to pick another one first). With SMS off, Twill doesn't ask for SMS permissions, hides the SMS section, isn't offered as an SMS app, and the new-message button starts a Nostr or Delta Chat chat. Turn the switch back on to use Twill for texts again.

## Nostr private messages

Twill can send and receive end-to-end encrypted Nostr direct messages (NIP-17: NIP-44 encryption inside NIP-59 gift wraps), using Twill's own Nostr code (shared with Struthio) and libsecp256k1 for signatures.

- **Off until you sign in.** Nothing contacts a relay until you sign in under **Settings › Nostr Settings**.
- **Sign in with Amber** (recommended): your key stays in the Amber signer app (NIP-55). Approve Twill's requests once in Amber and messages decrypt in the background.
- **Or use a private key:** paste an nsec or create a new one. It is encrypted with the phone's Android Keystore and never leaves the device.
- **Message relays:** where your messages arrive, shared with your other Nostr apps. Twill uses the list they published, and changing it in Nostr Settings changes it for them too.
- **Conversation list:** when signed in, the list has collapsible **SMS** and **Nostr** sections. Long-press **Start chat** and choose Nostr to start a chat or a group, by NIP-05 address (`name@domain`), npub or public key. Long-press a Nostr chat to pin, mark unread or delete it.
- **Group chats (NIP-17):** name a group when you create it, or rename it from the chat header; members see the new name with your next message. Group messages show who sent them.
- **Attachments:** photos and files are encrypted on your phone (AES-GCM, NIP-17 kind 15) and uploaded to a Blossom media server, which only ever sees ciphertext. Photos are re-saved first so location and camera details never leave your phone. The server is set in Nostr Settings › Media (default `blossom.primal.net`); limit 25 MB.
- **Incoming attachments** are tap-to-download unless **Download attachments automatically** is on (off by default, because downloading reveals your IP address to the sender's file server). Downloads are hash-checked before decrypting.
- **NIP-05:** verified addresses show with a check mark in the chat header and member list.
- **Profile pictures:** off by default (loading them reveals your IP address to whatever server hosts each picture). Turn on in Nostr Settings › Media.
- **Message delivery:** only while Twill is open (default), check every 15 minutes, or always connected (permanent notification, instant messages).
- **Notifications:** Twill asks for notification permission when you sign in (it isn't granted automatically unless Twill is your default SMS app). If it's off, Nostr Settings shows a row to turn it on. Notes to yourself sent from another client notify too.
- **Your profile:** Nostr Settings shows your name, picture and NIP-05 as relays have them; tap refresh after changing your profile elsewhere.
- **Replies and reactions:** long-press a message to reply or react; it works with Zino in both directions. Reactions travel inside gift wraps, so only the chat's members see them.
- **Disappearing messages:** set a timer from the chat's ⋮ menu. Messages you send carry a NIP-40 expiration, so relays and apps that support it delete them on time. Nostr has no shared chat setting, so the timer only covers what you send.
- **Delete for everyone:** long-press one of your messages, then Delete. Twill sends a NIP-17 deletion; apps that don't support it keep their copy.
- **Relays:** Twill publishes your DM relay list (kind 10050) and sends to each contact's DM relays. Relays can't read messages but can see your IP address.


## Delta Chat

Twill can send and receive [Delta Chat](https://delta.chat) messages: end-to-end encrypted chat that travels over email servers, using the official Delta Chat core (chatmail core) unchanged.

- **Off until you set it up** under **Settings › Delta Chat Settings**. Choose one:
  - **Create a new profile:** a free, anonymous address on a relay (default `nine.testrun.org`). No phone number or email needed.
  - **Use a setup code:** a `dcaccount:` or `dclogin:` code from a relay's website.
  - **Use an existing email address:** works with most providers. Chats are always end-to-end encrypted, so you can't write to people who don't use Delta Chat, and plain email from them isn't shown.
- **Start chats** by long-pressing **Start chat** and choosing Delta Chat: paste someone's invite link. Share your own invite link from Delta Chat Settings.
- **Contact requests:** a chat from someone new shows **Accept** and **Block** instead of the message box.
- **Groups, photos and files** work like the other sections; sent messages show ✓ when delivered and ✓✓ when read (read receipts can be turned off).
- **Message delivery:** the same three choices as Nostr. If both use "Always connected", they share one permanent notification.
- **Replies, reactions, voice messages, disappearing messages and delete for everyone** work as in the official Delta Chat apps, through the core. The disappearing-messages timer belongs to the chat, so changing it changes it for everyone.
- Delta Chat notifications have their own icon (a speech bubble with a Δ).
- The core is built from source (pinned version) and runs inside Twill; when Delta Chat isn't needed (Twill closed, not "always connected") it's unloaded after a minute to free memory. Twill ships for 64-bit ARM phones only (every phone GrapheneOS supports).

## In every chat

Nostr and Delta Chat chats share SMS's message box and these SMS features: **scheduled messages** (long-press Send), **Delay sending** with undo (Settings), **website and YouTube link previews** (Settings › Privacy, off by default) and **bubbles** (⋮ › Bubble).

## How the protocols fit together

SMS/MMS stays GrapheneOS Messaging's own code. Every other protocol plugs into one shared layer: the collapsible inbox sections, the chat screen, notifications and background delivery are written once, and each protocol only provides its chats and messages. Each protocol keeps its own engine: Nostr uses Twill's own code in `nostr/core` and `nostr/net`, Delta Chat uses the [chatmail core](https://github.com/chatmail/core).

### About website link previews

Previews are off by default because turning them on means Twill contacts the linked website when a message with a link is shown, and that website sees your IP address. Pages are fetched over HTTPS only (plain `http` links are upgraded), page and image sizes are capped, and nothing identifying is sent beyond a generic user agent.

## Installing

Twill uses its own package IDs (releases `app.twill.messages`), so every build installs **alongside** the system Messaging app rather than replacing it.

1. Open the [Actions tab](../../actions), pick the latest successful **Build installable APK** run, and download the `twill-apk` artifact.
2. Unzip it and install the APK on your phone. Later builds install as updates over it.
3. Open Twill and set it as your default SMS app when asked.

Each run produces two APKs:

| Artifact | Package | Name on phone | Use it for |
| --- | --- | --- | --- |
| `twill-apk` | `app.twill.perf` | Twill | Everyday use. Fully optimized, same as a release build. |
| `twill-debug-apk` | `app.twill.debug` | Twill d | Debugging only. Unoptimized, so scrolling stutters. |

Both are signed with a shared test key (`.github/ci/debug.keystore`) so new builds update old ones. That key is public, so it is only for test builds; real releases must be signed with a private key.

## Building

Requires JDK 17 and the Android SDK (Android Studio is the easiest way to get both).

```sh
git clone --recurse-submodules https://github.com/jawsh207/twill
cd twill
scripts/build-deltachat-core.sh   # optional: Delta Chat core (needs Rust + Android NDK, ~20 min)
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. Every push also builds an APK on GitHub Actions, and you can start a build by hand from the Actions tab with **Run workflow**.

Release builds need a signing key. Locally, put a `keystore.properties` next to `settings.gradle.kts` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`; see `app/build.gradle.kts`) and run `./gradlew :app:assembleRelease`.

On GitHub, the **Release** workflow (Actions tab, **Run workflow**) builds `app.twill.messages` signed with the private key stored in the repository secrets `TWILL_KEYSTORE_BASE64`, `TWILL_KEYSTORE_PASSWORD`, `TWILL_KEY_ALIAS` and `TWILL_KEY_PASSWORD`, and publishes it as a GitHub release tagged `v<versionName>`. Before each release, bump `versionCode` and `versionName` in `app/build.gradle.kts` and add a `## <versionName>` section to [CHANGELOG.md](CHANGELOG.md); the workflow puts that section on the release page and won't release without it. Keep a backup of the keystore: without it, released installs can't be updated.

## Staying in sync with GrapheneOS

Twill tracks GrapheneOS Messaging as its upstream, so their fixes and new features can be merged in:

```sh
git remote add upstream https://github.com/GrapheneOS/Messaging.git
git fetch upstream
git merge upstream/main
```

To keep these merges easy, Twill's changes are kept small and mostly live in their own files.

## Roadmap

- Support for messaging protocols beyond SMS/MMS, woven into one inbox.

## Credits and license

Twill is a fork of [GrapheneOS Messaging](https://github.com/GrapheneOS/Messaging), which is itself based on the Android Open Source Project's Messaging app. Files that came from AOSP carry the Apache License 2.0 header and remain under that license. All credit for the base app goes to the GrapheneOS and AOSP contributors.

Twill's own code is licensed under the [Apache License 2.0](LICENSE): free to use, change and share, for any purpose. Bundled third-party parts keep their own licenses, listed in the app's open source licenses (for example the Delta Chat core under MPL 2.0 and Google Sans Flex under the SIL Open Font License 1.1).

The Nostr tab icon is the Nostr community icon by Andrea Nicolini ([nostr-logo](https://github.com/mbarulli/nostr-logo), CC0 1.0).

Twill's text is set in [Google Sans Flex](https://github.com/googlefonts/googlesans-flex) (`res/font/google_sans_flex.ttf`), Copyright 2015 The Google Sans Flex Authors, licensed under the SIL Open Font License 1.1 ([`assets/licenses/google_sans_flex-OFL.txt`](assets/licenses/google_sans_flex-OFL.txt), also shown in the app's open source licenses).
