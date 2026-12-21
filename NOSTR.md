# Nostr messaging: what Twill follows

Every messaging rule Twill relies on, where it lives in the code, and the test that holds it.
Checked against github.com/nostr-protocol/nips at `6de9d24` (16 December 2026). These specs are
drafts and do change: before a release that touches messaging, read what changed since that
commit and update this file.

Where a spec is unclear or two specs disagree, Twill **sends the strictest form and accepts
every valid one**.

The protocol code in `nostr/core/` has no Android, storage or network in it, so each rule can be
tested directly. Tests are in `app/src/test/kotlin/com/android/messaging/nostr/` and run on
every push (`nostr-tests.yml`).

## Rules

| Rule | Where | Test | Status |
|---|---|---|---|
| **NIP-44** version 2 encryption, padding and checks | `Nip44` | `Nip44Test` (official vectors) | Done |
| **NIP-59** a new throwaway key per wrap; random times up to two days back | `GiftWrap.wrap` | `GiftWrapTest` | Done |
| **NIP-59** the seal's signature is checked | `GiftWrap.open` | `GiftWrapTest` | Done |
| **NIP-59** seals have no tags; one with an expiration, as NIP-17 suggests, is still accepted | `GiftWrap` | `GiftWrapTest` | Done |
| **NIP-17** the message's author must be the seal's signer | `GiftWrap.open` | `GiftWrapTest` | Done |
| **NIP-17** text, files, replies, reactions | `PrivateMessages` | `PrivateMessagesTest` | Done |
| **NIP-17** the spec's example messages open | `GiftWrap.open` | `GiftWrapTest` | Done |
| **NIP-17** send only to the relays a person lists (kind 10050), never anywhere else; "no list" and "couldn't find out" are different | `NostrRelayLists`, `NostrOutbox` | `NostrRelayListsTest`, `NostrOutboxTest` | Done |
| **NIP-17** our own list is published widely, and another app's is taken over, never replaced, unless the user edits the relays in Twill | `NostrOwnRelayList` | `NostrOwnRelayListTest` | Done |
| **NIP-17** deletions, only of the author's own messages, in any order | `NostrMessageStore.deleteFromSender` | `NostrMessageStoreTest` | Done |
| **NIP-17** the newest `subject` names the chat: a group's title, or a line under the person's name | `NostrMessageStore.setGroupName`, `NostrProtocol.details` | `PrivateMessagesTest` | Done |
| **NIP-40** disappearing messages carry an expiration on the wrap, and are deleted on time | `GiftWrap.wrap`, `NostrMessageStore.deleteExpired` | `GiftWrapTest` | Done |
| **NIP-25** emoji reactions, likes and dislikes | `PrivateMessages.read` | `PrivateMessagesTest` | Done |
| **NIP-30** custom emoji in messages and reactions: `:name:` with an `emoji` tag giving its picture; a reaction to one sends the same tag on | `CustomEmoji`, `PrivateMessages`, `NostrMessageStore.customEmojiOn` | `PrivateMessagesTest`, `NostrMessageStoreTest` | Done |
| **NIP-01** ids and signatures of everything received | `RelayPool` | `RelayPoolTest` | Done |
| **NIP-01** every stored message is fetched from every relay, however few it sends at once | `NostrInbox` | `NostrInboxTest` | Done |
| **NIP-01** "not now" answers are tried again, refusals aren't | `PublishResult`, `NostrOutbox` | `NostrOutboxTest` | Done |
| **NIP-67** a relay's "that was everything" ends the paging | `RelayPool` | `NostrInboxTest` | Done |
| **NIP-42** sign in when a relay asks, and up front on our own message relays | `RelayPool` | `RelayPoolTest`, `NostrInboxTest` | Done |
| **NIP-55** messages a signer app won't open are kept (60 days) and tried again | `GiftWrap.open`, `NostrMessenger.openWraps` | `GiftWrapTest` | Done |

## Choices where the specs leave room

- **Unsent messages** are kept for three days and the same event is sent each time, so relays and
  apps that did get an earlier try keep only one copy. A copy for our own relays goes out only
  once someone else has the message.
- **How far back each sync looks:** three days before the relay was last read, and ten days once
  a day. A wrap's made-up time is up to two days early, and an unsent one may have waited three.
- **Expiration goes on the wrap only.** NIP-17 suggests one on the seal as well, in case a seal
  leaks; NIP-59 says seals have no tags, and apps that hold to that drop the message. Arriving
  matters more.
- **One-to-one subjects** are shown as a topic, never as the title, or anyone could pose as
  someone else. Twill doesn't set them.
- **Custom emoji pictures** are off by default (Settings › SMS Settings › Privacy) and show
  their names until turned on, as each picture comes from a server the sender picked. Only
  `https` pictures count, at most 50 per message, kept as small as profile pictures (an animated
  one shows its first frame). Twill sends custom emoji only by tapping someone's reaction; it
  has no emoji sets (kinds 10030 and 30030) of its own.
- **Two messages with one second's timestamp** and more of them than a relay sends at once could
  still be cut short, as NIP-01 paging can't split a second.

## Checking against separate code

`screenshots.yml` runs Twill in an emulator against real relays and `nostr_dm.py`, a separate
implementation of the same NIPs. Its `check` step opens what Twill sent and tests the seals, ids
and authors (`nostr-check.txt` beside the screenshots), and looks at whether Twill kept message
relays set by "another app".

## Checking against other apps

Run before each release that touches messaging, with throwaway accounts, in both directions, with
at least two other apps (Amethyst and 0xchat, say). Note the app and version beside each result.
Where another app doesn't support something, write that down here rather than working around it.

- [ ] Text, one to one and in a group of three
- [ ] Reply, reaction, and taking a reaction's message back
- [ ] Custom emoji from the other app, in a message and as a reaction, with pictures on and off
- [ ] Photo and another file
- [ ] Naming a group
- [ ] Delete for everyone
- [ ] Disappearing message, shown and then gone in both apps
- [ ] Sending with no connection, then reconnecting
- [ ] Signing in to Twill with an account whose message relays were set in the other app
- [ ] A relay that requires sign-in, such as auth.nostr1.com
- [ ] All of it again signed in with Amber, including refusing a request and allowing it later
