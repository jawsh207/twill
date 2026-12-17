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
| **NIP-59** seals have no tags | `GiftWrap.wrap` | | To do: disappearing messages put an expiration there |
| **NIP-17** the message's author must be the seal's signer | `GiftWrap.open` | `GiftWrapTest` | Done |
| **NIP-17** text, files, replies, reactions | `PrivateMessages` | `PrivateMessagesTest` | Done |
| **NIP-17** the spec's example messages open | `GiftWrap.open` | `GiftWrapTest` | Done |
| **NIP-17** send only to the relays a person lists (kind 10050) | `NostrMessenger.dmRelaysOf` | | To do: falls back to the user's own relays |
| **NIP-17** publish our own list widely, without replacing another app's | `NostrMessenger` | | To do |
| **NIP-17** deletions, only of the author's own messages | `NostrMessageStore.deleteFromSender` | | To do: lost when they arrive first |
| **NIP-17** the newest `subject` names the chat | `NostrMessageStore.setGroupName` | | To do: groups only |
| **NIP-40** disappearing messages are deleted on time | `NostrMessageStore.deleteExpired` | | Done |
| **NIP-25** emoji reactions, likes, dislikes | `PrivateMessages.read` | `PrivateMessagesTest` | To do: custom emoji |
| **NIP-01** ids and signatures of everything received | `RelayPool` | `RelayPoolTest` | Done |
| **NIP-01** every stored message is fetched, however few a relay sends at once | `NostrMessenger.dmFilter` | | To do |
| **NIP-42** sign in when a relay asks | `RelayPool` | `RelayPoolTest` | Done |
| **NIP-55** a signer app that refuses is asked again | `GiftWrap.open` | `GiftWrapTest` | To do: not kept past the next sync |

## Checking against other apps

Run before each release that touches messaging, with throwaway accounts, in both directions, with
at least two other apps (Amethyst and 0xchat, say). Note the app and version beside each result.
Where another app doesn't support something, write that down here rather than working around it.

- [ ] Text, one to one and in a group of three
- [ ] Reply, reaction, and taking a reaction's message back
- [ ] Photo and another file
- [ ] Naming a group
- [ ] Delete for everyone
- [ ] Disappearing message, shown and then gone in both apps
- [ ] Sending with no connection, then reconnecting
- [ ] Signing in to Twill with an account whose message relays were set in the other app
- [ ] A relay that requires sign-in, such as auth.nostr1.com
- [ ] All of it again signed in with Amber, including refusing a request and allowing it later
