# NoSlop — Technical Reference

**Scope**: This document is a purely technical reference for the NoSlop
Android application as it exists in the codebase (`com.noslop.app`,
versionName `0.8.10-alpha`, Room schema version 19 — see §10, compileSdk 37.1,
targetSdk 36, minSdk 24). It is intended to complement — not replace — `README.md` and
`docs/PROJECT_STATUS.md`. Where this document and those files overlap, this
document goes deeper into implementation detail (file paths, function names,
data flow, constants).

**Wire protocol detail lives elsewhere**: §4 and §5 below cover mesh
networking and the packet envelope at a *mechanism* level (the gossip
pipeline, dispatch architecture, transport). For the full packet-type
catalog, every payload's JSON field shape, and all signed-string formats,
see [WIRE_PROTOCOL_REFERENCE.md](WIRE_PROTOCOL_REFERENCE.md) — that document
is the single source of truth for "what packet types exist and what's in
them," kept in sync with `Packets.kt` every time a new type ships. This
document's job is everything around that protocol: identity/crypto
derivation, Tor, the clearnet aggregator, media storage, build config.

---


## 1. System Overview

NoSlop is a single APK with three largely independent subsystems sharing one
Room database and one identity:

1. **Clearnet Aggregator** (`feeds/`) — fetches RSS/Atom feeds and public API
   content over a direct (non-Tor) `OkHttpClient`, stores results in
   `feed_items`/`feed_sources`, and renders them in a TikTok-style vertical
   feed.
2. **HAI-Net Mesh / Social Layer** (`mesh/`, `crypto/`, `tor/`) — a Tor-v3
   hidden-service-addressed gossip network for posts, comments, reactions,
   direct messages, and media, modeled on gChat's protocol and partially
   aligned with the `hainet-social` Rust crate's packet definitions.
3. **Clearnet-to-Mesh Bridge** — the glue layer that lets a clearnet feed item
   become a mesh `POST` anchor (via a deterministic SHA3-256-derived post ID),
   so likes/comments/reactions on aggregated content flow through the same
   gossip pipeline as native mesh posts.

All three sit on top of a shared `NoSlopRepository` (the single Room-backed
data access point) and a shared `IdentityRepository` (Ed25519/X25519 keypair,
mnemonic, onion address).

```
┌─────────────────────────────────────────────────────────────────┐
│ UI Layer (Jetpack Compose, tabs/*)                                  │
│  UnifiedFeedTab │ DMsTab │ SettingsTab │ ProfileScreen │ ContentPreferencesScreen  │
└───────────────────────────┬───────────────────────────────────────┘
                             │ NoSlopViewModel (StateFlow)
┌───────────────────────────▼───────────────────────────────────────┐
│ NoSlopRepository                                                    │
│  ├─ IdentityRepository (keys, mnemonic, onion, lock state)          │
│  ├─ MeshPacketHandler  (incoming packet dispatch)                   │
│  ├─ FeedDao / PostDao / PeerDao / MessageDao / CommentDao /         │
│  │   MeshVoteDao / CommentVoteDao (Room, v5)                       │
│  │   ReactionDao / AppSettingDao (Room, v5)                        │
│  └─ ApiKeyRepository (user-supplied API keys, EncryptedSharedPrefs) │
└──────┬─────────────────────────────┬───────────────────────────────┘
       │                              │
┌──────▼─────────────┐      ┌─────────▼──────────────────────────────┐
│ feeds/              │      │ mesh/ + crypto/ + tor/                  │
│  FeedParser          │      │  GossipService (TTL, dedup, firewall,   │
│  PublicApiService     │      │     rate limit, relay)                  │
│  SourceLibrary        │      │  MeshTransport (SOCKS5 TCP :9999)        │
│  api/*Client (10x)     │      │  MediaManager / MediaProxyService        │
│  -> clearnetClient     │      │  CryptoService (Ed25519/X25519/ChaCha20) │
│     (no proxy)          │      │  TorService (embedded tor-android)       │
└─────────────────────┘      │  -> torClient (SOCKS5 127.0.0.1:TOR_SOCKS_PORT) │
                              └─────────────────────────────────────────┘
```

---

## 2. Package Layout

```
com.noslop.app
├── MainActivity.kt              Activity host, navigation graph entry
├── NoSlopApp.kt                 Application subclass — singleton init order
├── crypto/
│   ├── CryptoService.kt         Identity keys, signing, DM encryption, onion derivation
│   └── MnemonicGenerator.kt      BIP39 12-word mnemonic (full 2048-word list per milestone 85)
├── data/
│   ├── ApiKeyRepository.kt       User API keys (EncryptedSharedPreferences)
│   ├── BackupManager.kt           AES-256-CBC encrypted export/import (DB + media) via SAF streams
│   ├── Daos.kt                    Room DAOs (Feed, Peer, Post, Message, Comment, Reaction, Vote, AppSetting)
│   ├── Entities.kt                Room @Entity data classes
│   ├── IdentityRepository.kt      Identity persistence (EncryptedSharedPreferences + Room)
│   ├── MediaSettings.kt           Auto-download policy: trust-based (friends/public), file exclusion (JSON in app_settings)
│   ├── MeshFilterSettings.kt      Mesh broadcast filter toggles (JSON in app_settings)
│   ├── NoSlopDatabase.kt          Room database, version 5
│   ├── NoSlopRepository.kt        Central data/business logic facade (~1,470 LOC — large; LOC will keep drifting, treat as approximate)
│   └── UserProfile.kt             Display name / bio / avatar data class
├── debug/
│   └── Logger.kt                  Ring-buffer + async file-backed structured logger
├── feeds/
│   ├── FeedParser.kt              RSS/Atom parsing, HTML sanitization, RSS auto-discovery
│   ├── FeedSyncWorker.kt           WorkManager periodic sync (15 min)
│   ├── PublicApiService.kt         Category -> API client dispatch/orchestration
│   ├── SourceLibrary.kt            Built-in source catalog (16 categories)
│   └── api/                        10 API client implementations (see §7)
├── mesh/
│   ├── GossipService.kt            TTL, dedup, firewall, rate limit, relay routing
│   ├── MediaCaptureManager.kt       CameraX/MediaRecorder capture
│   ├── MediaManager.kt              Chunked media download/cache/auto-download
│   ├── MediaProxyService.kt         Local HTTP proxy (127.0.0.1:MEDIA_PROXY_PORT, §16.54) for ExoPlayer/Coil
│   ├── MeshPacketHandler.kt         Incoming packet type dispatch + persistence
│   ├── MeshTransport.kt             SOCKS5 TCP transport, send retries
│   └── Packets.kt                   NetworkPacket + all payload data classes
├── net/
│   ├── HttpClientProvider.kt        clearnetClient vs torClient OkHttpClient instances
│   └── SshDeployer.kt               HAI-Net Hub SSH deployment (JSch + JSONObject config injection)
├── tor/
│   └── TorService.kt                Embedded Tor lifecycle, hidden service registration
├── ui/
│   ├── ContentPreferencesScreen.kt  Content filtering/categories/genres/languages/sources/mix ratios
│   ├── HaiNetTab.kt                 Home Hub deployment + control interface (delegates to HubSetupScreen)
│   ├── MeshFiltersScreen.kt         Granular incoming/outgoing mesh filter toggles
│   ├── MediaUtils.kt                Top-level media resolution utility (formerly MainScreen)
│   ├── MediaComponents.kt           Shared media UI helpers
│   ├── NoSlopViewModel.kt            ViewModel exposing repository as StateFlow
│   ├── OnboardingScreen.kt           9-step onboarding flow (includes Content Mix step)
│   ├── ProfileScreen.kt              Standalone profile editor (avatar, name, bio)
│   ├── PreloadManager.kt             ExoPlayer preload pool
│   ├── QRScanScreen.kt / QRShareSheet.kt  CameraX+MLKit QR pairing
│   ├── TorWarningPanel.kt            Tor-not-ready UI card + F-Droid/Orbot deep links
│   ├── UnifiedFeedTab.kt             VerticalPager feed (mesh + clearnet unified)
│   ├── components/                  FeedCard, VideoPlayer, AudioPlayer, ChatThreadScreen,
│   │                                 CommentsBottomSheet, PeerItem
│   ├── tabs/                        ApiKeysScreen, DMsTab, FeedMixSettingsSection, HubSetupScreen, LogsViewerScreen, ReportIssueScreen, SettingsTab
│   └── theme/                       Color.kt, Theme.kt, Type.kt (Material3 + custom palette)
└── util/
    └── Constants.kt                 MESH_PORT = 9999
```

---

## 3. Identity & Cryptography

### 3.1 Key Material

`CryptoService.IdentityKeys` holds seven fields:

| Field | Format | Purpose |
|---|---|---|
| `publicKeyB64` | Base64, X.509 SubjectPublicKeyInfo | Ed25519 signing public key — also the node's primary identifier (`sender_id`, `author_id`, etc.) |
| `privateKeyB64` | Base64, PKCS#8 | Ed25519 signing private key — never logged, stored only in `EncryptedSharedPreferences` |
| `tripcode` | 8-char lowercase Base32 | `Argon2id(raw Ed25519 pubkey bytes)` → Base32 → first 8 chars (§3.3; 6-char SHA3 before D10b) |
| `onionAddress` | 56-char `.onion` + suffix | Tor v3 address derived from the same Ed25519 key (see §3.3) |
| `displayName` | `"<handle>.<tripcode>"` | Human-facing identity string |
| `encPublicKeyB64` | Base64, X.509 | X25519 public key, used for DM key agreement |
| `encPrivateKeyB64` | Base64, PKCS#8 | X25519 private key |

### 3.2 Key Generation (`CryptoService.generateIdentity`)

- **Bouncy Castle Pure Engine**: Keypairs are generated natively using Bouncy Castle's lightweight `Ed25519KeyPairGenerator` (`KeyPairGenerator.getInstance("Ed25519", BC_PROVIDER)`). Raw 32-byte public keys and seeds are manually wrapped in standard ASN.1 PKCS#8 / X.509 headers before Base64 encoding to ensure 100% backwards compatibility with historical mesh peers without external native C/JNA dependencies.
- X25519 keys are always generated via Bouncy Castle
  (`KeyPairGenerator.getInstance("X25519", BC_PROVIDER)`), regardless of API
  level.
- `BC_PROVIDER` is a singleton `org.bouncycastle.jce.provider.BouncyCastleProvider`
  instance held as an `object` property.

### 3.3 Tripcode and Onion Address Derivation

Both derivations strip the 12-byte X.509 SubjectPublicKeyInfo header when the
encoded key is 44 bytes (`encodedPubKeyBytes.copyOfRange(12, 44)`), leaving
the raw 32-byte Ed25519 public key.

**Tripcode** (`deriveTripcode`, Round D10b):
```
raw_pubkey (32 bytes)
  -> Argon2id(password = raw_pubkey, salt = "noslop-tag-v2" (UTF-8),
              t = 2, m = 19456 KiB, p = 1, version 0x13, 16-byte output)
  -> Base32 encode (lowercase alphabet "abcdefghijklmnopqrstuvwxyz234567", no padding)
  -> take first 8 characters            (golden: bytes 0x00..0x1F -> "wdbuab42")
```
Results are cached per key (LRU, 4096 entries) and only one Argon2 run happens
at a time (~19 MiB). The pre-D10b tag (`deriveLegacyTripcode`: SHA3-256 →
Base32 → first 6 characters, golden `aufeq4`) is used only to recognise stored
tags and handle suffixes: `isTripcodeOf` accepts either form on restore,
`stripIdentityTag` removes either from incoming handles, and
`NoSlopRepository.migrateIdentityTagsV2` rewrites stored contacts and posts once.

**Onion address** (`deriveOnionAddress`), following the Tor v3 spec:
```
version    = 0x03
prefix     = ".onion checksum" (UTF-8 bytes)
checksum_input = prefix + raw_pubkey + version
checksum   = SHA3-256(checksum_input)[0:2]
payload    = raw_pubkey + checksum + version
address    = Base32(payload).take(56) + ".onion"
```
If the Base32 encoding of `payload` is shorter than 56 characters it is
right-padded with `'a'` before truncation (defensive — in practice a 35-byte
payload Base32-encodes to exactly 56 characters, so this is a no-op safety
net).

### 3.4 Signing & Verification

- `sign(payload: String, privateKeyB64)` — Uses Bouncy Castle's lightweight `Ed25519Signer` directly (bypassing the JCA `Signature` API). Signs the **UTF-8 bytes of the literal
  string** `payload`, returns Base64 (no-wrap).
- `verify(payload, signatureB64, publicKeyB64)` — Also uses `Ed25519Signer`; returns
  `false` (never throws) on any exception.
- **Signed payload formats are pipe-delimited string concatenations**, not
  the JSON object itself. Examples found in `NoSlopRepository`:
  - Post: `"$id|${authorPublicKeyB64}|$content|$timestamp"`
  - Comment: `"$postId|$id|$content|$timestamp"`
  - Reaction: `"$postId|$reactionType|${authorPublicKeyB64}|$timestamp"`
  - Vote: `"$targetId|$voteType|${authorPublicKeyB64}|$timestamp"`

  This means signature verification must reconstruct the exact same
  pipe-delimited string from the received payload fields — any reordering or
  additional fields in a payload do **not** automatically invalidate or
  validate the signature; the verifier must know the precise format per
  packet type. `MeshPacketHandler` reconstructs these strings explicitly in
  `handlePost`, `handleComment`, `handleReaction`, `handleVote`, and `handleSyncResponse`.

### 3.4.1 Safety Fingerprints, Verification & Key Changes (review C11/D10, Round D10b, 2026-10-11)

- **Derivation.** `CryptoService.deriveSafetyFingerprint(edPub, encPub)` =
  first 20 Base32 characters of SHA3-256(`"noslop-safety-fp-v1"` ‖ raw Ed25519
  public key ‖ raw X25519 public key), upper case, in five groups of four
  (`ABCD-EFGH-IJKL-MNOP-QRST`). Both keys are reduced to their raw 32 bytes
  first, so raw and X.509/SPKI encodings agree. Returns `null` when a key is
  missing or unreadable.
- **Check code.** `CryptoService.deriveCheckCode(edPub, encPub)` = the first
  two groups of the fingerprint (`ABCD-EFGH`). People compare it, with the
  name.tag, before approving a request.
- **Display.** Own fingerprint and check code: `QRShareSheet` ("My ID" and the
  Creator Contact Card, each for the identity it shows). A contact:
  `SafetyFingerprintPanel` in `ContactCardDialog` ("Verified in person" / "Not
  verified in person" / "Changed since you verified it"; "Compare keys" shows
  the fingerprint), computed from the stored `publicKeyB64` and
  `encPublicKeyB64`. A pending request: `ConnectionRequestIdentity` (name.tag,
  check code, camera-scan note, same-name warning) in the request dialog
  (`UnifiedFeedTab`), the notification card and the contact card. A scanned
  code before sending: `ScannedPeerChecks` in `QRScanScreen` (name with the tag
  derived from the key, check code, source note or warning, edited-tag and
  same-name warnings).
- **Verification (D10b).** `peers.verifiedFingerprint` holds the fingerprint
  that was verified in person; a contact counts as verified only while it equals
  the current fingerprint, so any key change makes it stale without a write.
  It is set in two places only. (1) The scanner:
  `MeshSocialRepository.sendConnectionRequest(…, intro = ContactIntro.QR_CAMERA)`
  pins the fingerprint of the scanned code (for an `INCOMING_PENDING` or
  `ACCEPTED` row only if the code's keys equal the stored ones). (2) The
  approver: `NoSlopRepository.acceptConnectionRequest(peer, replyVia,
  confirmedByUser = true)` when the request carried the signed
  `intro = "qr_camera"` (stored by `HandshakePacketHandler` as
  `request_intro_<pub>`, removed on accept) and the fingerprint still equals
  the one shown. Pictures, pasted IDs, network requests, creator auto-accept and
  crossing requests never verify anyone. The pending-request probes re-send the
  same intro (`outgoing_intro_<pub>`).
- **Key changes (D10b).** A changed encryption key from an `ACCEPTED` contact,
  in a `CONNECTION_REQUEST` or a `USER_HANDSHAKE` refresh, is signed by their
  Ed25519 key and is applied at once. `verifiedFingerprint` is cleared,
  `pendingEncKey` is set to null, and `NoSlopRepository.recordKeyChange` stores
  `key_changed_at_<pub>`. `ChatThreadScreen` shows a one-line, dismissible
  `KeyChangeNotice`. Encodings are compared with `sameX25519PublicKey`, so a raw
  copy of the same key is not a change. Keys still held in `pendingEncKey` from
  D10 are applied once by `migrateIdentityTagsV2` (`PeerDao.applyEncKeyChange`).
- **Matching.** Removing a contact (`MeshSocialRepository.deletePeer`,
  `NoSlopViewModel.removePeer`), the orphan clean-up
  (`purgeOrphanedPeerContent`) and the contact card's post list match posts by
  author key only, never by handle.
- **Unverified media (D08).** `NoSlopRepository.isMeshPostMediaVerified(post)`
  re-verifies the stored post signature in the v2 form
  (`encodeForSigning(id, author, content, timestamp, avatar, privacy, mediaId,
  clearnetUrl, sha256)`) for each digest recorded for the media; the feed labels
  other authors' mesh media "Unverified media" when none verifies.

### 3.5 Direct Message Encryption

`encryptDM(plaintext, theirEncPubB64, myEncPrivB64) -> Pair<ciphertextB64, nonceB64>`:

```
shared_secret = X25519(my_priv, their_pub)        // KeyAgreement "X25519", BC provider
chacha_key    = SHA3-256(shared_secret)            // 32 bytes
nonce         = 12 random bytes (SecureRandom)
ciphertext    = ChaCha20-Poly1305(chacha_key, nonce, plaintext_utf8)
```

`decryptDM` mirrors this; returns `null` on any failure (never throws).

This is the legacy v1 form. Current senders use `encryptDMV2` (directional
HKDF key, AAD binding sender, recipient, message id, group id and timestamp;
see WIRE_PROTOCOL_REFERENCE §3 MESSAGE). Since 2026-12-08 a received v1 DM is
refused from everyone (`NOSLOP_V1_DM_REFUSED_V1`, §16.79); v1 history already
stored still opens in the chat screen.
`DM_ACK` uses AAD label `CryptoService.DM_AAD_ACK` (`noslop-dm-ack-v3`),
distinct from `DM_AAD_MESSAGE` (`noslop-dm-v2`), and must open to `"ACK"`.

If a DM carries media, the plaintext is actually a JSON object
`{"content": "<text>", "media": <MediaMetadata>}` before encryption — see
`sendDirectMessage` and `MeshPacketHandler.handleDirectMessage`, which
attempts to parse decrypted plaintext as JSON and falls back to treating it
as raw text if parsing fails.

### 3.5.1 Group Message Fan-Out

There is no group-wide symmetric key. `NoSlopRepository.sendGroupMessage`
encrypts the message body once per member using **that member's** X25519
public key and the sender's own X25519 private key
(`IdentityKeys.encPrivateKeyB64` — note this is a different key from the
Ed25519 `privateKeyB64` used for signing), then sends N separate `MESSAGE`
packets. Each leg carries the same `EncryptedPayload.groupId` and the same
message `id`.

```
for member in group.members - self:
    ciphertext, nonce = encryptDM(bodyJson, member.encPub, my.encPriv)
    send MESSAGE { id, ciphertext, nonce, groupId, timestamp } -> member
```

The trade-off is the same one gChat makes: O(N) encryption work per message,
in exchange for never having to rotate a shared key when membership changes.

Encryption failure is not silent. `encryptDM` returns `Pair("", "")` rather
than throwing on any failure, so `sendGroupMessage` checks for a blank
ciphertext or nonce and skips that recipient with an error log instead of
transmitting an empty payload.

**Known limitation.** DM encryption is static-static X25519: the shared
secret between any two identities is the same for every message they ever
exchange. There is no forward secrecy and no ratchet, so compromise of one
long-term private key retroactively decrypts that pair's entire history.
Group messages inherit this, once per member.

### 3.5.2 Group Message Deletion

`DELETE_MESSAGE` packets carry an optional `group_id` field. When present,
the handler runs group-specific authorization:

```
if groupId present:
    verify signature against deletePay.authorId
    existing = getGroupChatById(groupId) or reject
    if authorId == message.senderPub:  # author deleting own message
        delete message
    elif authorId == existing.adminPublicKeyB64:  # admin deleting any message
        delete message
    else:
        reject
else:
    # DM path: only the original sender can delete
    if authorId != packet.senderId: reject
    deleteMessageByIdAndSender(messageId, authorId)
```

The sender broadcasts the `DELETE_MESSAGE` packet to every group member
individually (same fan-out pattern as `sendGroupMessage`), not via gossip
broadcast — ensuring only group members receive deletion instructions.

`clearGroupChat()` is a local-only operation: it deletes all messages in a
group thread from the device's database without sending any packets. This
is the "Clear Chat" action in the group menu.

### 3.6 Tor Hidden Service Key Expansion

`getRawEd25519Seed(privKeyB64)` converts the app's PKCS#8 Ed25519 private key
into the 64-byte `ED25519-V3` key blob format Tor's control-port `ADD_ONION`
command expects:

```
1. Parse PKCS#8 PrivateKeyInfo (Bouncy Castle ASN1)
2. Extract inner OCTET STRING -> 32-byte seed
3. expanded = SHA-512(seed)                      // 64 bytes
4. Clamp per Ed25519 spec:
     expanded[0]  &= 0b11111000   (and 248)
     expanded[31] &= 0b01111111   (and 127)
     expanded[31] |= 0b01000000   (or 64)
5. Base64-encode the 64 bytes -> "ED25519-V3:<base64>"
```

> **Critical Implementation Note:** Tor explicitly expects the 64-byte *expanded secret scalar + PRF secret*. It does **not** accept the 64-byte `libsodium` format (`seed || pubkey`). Passing the `libsodium` format to `ADD_ONION` will cause Tor to re-expand the key incorrectly, resulting in a completely mismatched public key and `.onion` address that breaks all peer routing.
This produces a **persistent** onion address tied to the same key used for
post signatures — i.e., a node's mesh identity and its network address are
cryptographically the same key.

### 3.7 Storage Boundaries (`IdentityRepository`)

| Data | Storage | Notes |
|---|---|---|
| `ed25519_private_key`, `enc_private_key`, `mnemonic` | `EncryptedSharedPreferences` (`"noslop_identity_secure"`), AES-256-SIV keys / AES-256-GCM values, Keystore-backed `MasterKey` | Falls back to plaintext `SharedPreferences` (`"noslop_identity_fallback"`) if Keystore init throws; sets `isUsingInsecureStorage = true` (surfaced as a red UI banner per milestone 151) |
| `local_handle`, `local_pub_ed25519`, `local_pub_enc`, `local_tripcode`, `local_onion`, `local_display_name` | Room `app_settings` table | Public/displayable identity data |
| `session_locked` | Room `app_settings` | `"true"`/`"false"` string flag for `logout()`/`unlock(mnemonic)` |
| `onboarding_complete` | Room `app_settings` | Gates onboarding flow |

`isEncryptionActive()` checks `prefs.javaClass.name.contains("EncryptedSharedPreferences")`
to determine which backend is actually active at runtime.

**Stored Word Cloud (`mnemonic`), R6.** Written when the account is created (`saveIdentity`, from
`NoSlopViewModel.completeOnboarding` only) and never changed afterwards. Rules in `WordCloudGuard`:
- A restore keeps the archive's phrase as it is; the words typed to open the backup are stored only
  when the archive carries none and they derive the restored Ed25519 key. Otherwise no phrase is stored.
- An export puts the stored phrase (never the typed words) in `identity_backup.json`, or none if it
  can't be read.
- The legacy cross-device rebuild stores the typed words only when the archive's database names the
  key they derive.
- Version 1 accounts (before 2026-09-11) have random keys, so no phrase derives them.
`WordCloudWritePathsTest` fails on any other write site.

### 3.7.1 Creator Identity Separation (`IdentityRouter`, review D04, 2026-10-09)

The creator (burnable) identity has its own keys and onion address and is never sent with the personal ones. By default it shows the personal profile; the Studio page can give it a different one.

- **Profile (D10d, user decision 2026-10-13).** Every identity uses the personal username, picture and bio by default. In creator mode, a field set on the Studio page replaces the personal one for the creator identity only; a blank field falls back to the personal one. On a node that is not a creator, the secondary identity (used to follow discovered creators) always uses the personal profile. The Studio fields are stored in `app_settings` under `creator_profile` (`CREATOR_PROFILE_KEY`, `UserProfile` JSON) and edited on the Studio page (*Creator Profile* card → *Edit*); the card says which fields come from the personal profile. The rule is `resolveSecondaryProfile` (`UserProfile.kt`), used by `IdentityRepository` (`getBurnableIdentity().displayName`, `generateBurnableIdentity`), `IdentityRouter.creator()`, `NoSlopRepository.secondaryIdentityProfile()` and the discoverable announcement. Anyone who sees both identities can match the fields left blank; keys are never shared. This replaces D04's separate creator profile with the default name `Creator` (followers saw "Creator" until a name was set) and D10c's personal-handle-only rule. *Burn ID* clears the Studio fields.
- **Name updates (D10c).** `announceCreatorPresence` sends the secondary identity's current name (`IDENTITY_UPDATE`, signed by that identity) to the contacts that know it, whenever the name differs from the last one sent (`creator_identity_name_sent`) and one of those contacts is online.
- **A post's identity follows its privacy (D10c).** In creator mode, public posts are signed by the creator identity and friends-only posts by the personal identity (`composeAndBroadcastPost`). A signed post's author cannot change, so an edit that crosses that line moves the post (`MeshSocialRepository.identityMoveFor`, `moveMeshPostToOtherIdentity`): it is published again by the other identity, with a new id and the same time, attachment and clearnet link, and the old copy is deleted. Likes and comments stay with the old copy. The edit sheet explains this; a personal post made public offers *Move to creator* (default) or *Keep personal*. New posts default to Public in creator mode.
- **Attachments name the sending identity (D10c).** `MediaMetadata.originNode` and `ownerId` are set to the identity that sends the post, comment, DM or group message. The UI fills in the personal ones, which put the personal onion and key into creator posts. These fields are not signed.
- **Burning or replacing (D10e).** After the old identity's `USER_EXIT`, the contacts bound to it are forgotten (`NoSlopRepository.dropCreatorContacts`), so the new identity never talks to them and links the two. On a replace by import, contacts in the file are kept.
- **`IdentityRouter`** (`data/IdentityRouter.kt`, `NoSlopRepository.identityRouter`) is the one place that decides which identity and profile a packet for a given peer is built from:
  - `knowsUsAsCreator(peer)`: `contact_identity_<peer>` = burnable; otherwise, before the user decides, `requested_identity_<peer>` = burnable. A peer with neither setting counts as a creator contact only when it is a temporary row we never accepted (a discoverable node, a stranger). An accepted contact without a binding knows the personal identity.
  - `forPeer(peer)`: the creator identity for creator contacts, the personal identity otherwise. **Null** when a creator contact remains but the creator identity is gone (creator mode off). Callers then send nothing. They used to fall back to the personal identity.
  - `forKey(pub)`: one of our identities with its own profile. `forPostAuthor(author)`: the creator identity on our own creator posts and on posts by creator contacts.
- **Users** (all sends towards a specific peer): handshakes (request, probe, accept: creator handle, bio, avatar), DMs, DM sync answers (now look up the messages we sent *as that identity*, and resend as it), chat reactions, typing, follow, peer removal, inventory sync requests, sync answers, media requester/responder identity, creator posts and edits (creator handle and avatar), comments (`forPostAuthor`), comment edits, and the group member handle for our own keys (`NoSlopRepository.ownHandleFor`).
- **Sync to a creator contact** (`SyncPacketHandler`, `requestInventorySync`) leaves out everything the personal identity wrote: its posts, comments on them, and its own comments and reactions. The answer's envelope is the routed identity. In creator mode it used to be the creator key for everyone, so friends also dropped the friends-only posts in the answer.
- **Presence.** The personal `ANNOUNCE_PEER` goes only to contacts of the personal identity. The creator identity sends its own `ANNOUNCE_PEER` (creator contacts never had one before) and, when discoverable, the `ANNOUNCE_DISCOVERABLE` with the creator profile. Both go out from `announceCreatorPresence`, a random 5–50 s after the personal announce, so the two never arrive together.
- **Reactions and votes (E4, 2026-10-13).** Reactions and votes on posts and comments are made by the identity that comments on that post (`forPostAuthor`): the creator identity on our own creator posts and on posts by creator contacts, the personal identity otherwise. Taking one back goes out from the identity that made it (`MeshSocialRepository.ownIdentityWith`), so reactions made by the personal identity before E4 are still removed correctly. Before E4 they were always made by the personal identity, and third-party relays could carry them to creator contacts.
- **"Share Permanent Identity" (E4).** In a temporary chat (a contact bound to the secondary identity), the request comes from the personal identity (`sendConnectionRequest(..., shareMainIdentity = true)`); its nonce is kept in `main_share_nonce_<key>`. The contact stays bound to the secondary identity until the `USER_HANDSHAKE` answering that nonce arrives; `completeMainIdentityShare` then removes the binding and clears `isTemporary`. A pending request is probed from the personal identity too.
- **Not changed:** group traffic keeps its own identity rules (`groupMemberIdentity`). With a Hub linked, broadcasts are handed to the Hub, which applies its own relaying (still open from D04).
- Tested (unit: `CreatorIdentityCaptureTest`, `IdentityRoutingTest`, `CreatorPostIdentityD10cTest`, `CreatorIdentityArchiveD10dTest`).

### 3.7.2 Creator Identity File (`CreatorIdentityArchive`, D10d/D10e, 2026-10-13)

The creator identity can be backed up, and restored or moved to another node, on its own.

- **Where.**
  - *Back up:* the Studio page, *Back Up Creator Identity*. The passphrase is typed twice and needs at least 10 characters; spaces at either end are ignored.
  - *Import:* the Studio page, *Import Creator Identity*, on a creator node. A warning comes first (with *Back Up First*), and the file's identity then replaces this node's creator identity.
  - *Restore:* Settings, Creator Node, *Restore Creator Identity*, on a node that is not a creator yet. A different secondary identity already on the node is replaced only after the user confirms.
- **Contents.** The creator keys, the Studio profile and donation link, the contacts bound to the creator identity, the creator's posts and their media files, and each file's recorded SHA-256. Rows are written as explicit JSON fields, so R8 renaming cannot break the file.
- **Format "NSC1"** (integers big-endian):
  - `header` = `"NSC1"` | version (1 byte, 1) | Argon2id iterations (1 byte, 3) | Argon2id memory in KiB (4 bytes, 65536) | salt (16) | nonce prefix (7).
  - `key` = Argon2id(passphrase, salt, iterations, memory, parallelism 1), 32 bytes.
  - `body` = chunks, each: last flag (1 byte) | length (4) | AES-256-GCM of at most 1 MiB of plaintext. The nonce is the nonce prefix, the chunk number (4) and the last flag; the associated data is the header.
  - The last chunk is always written (it may be empty) and nothing may follow it, so a truncated, reordered, modified or extended file is refused. The plaintext is a zip: `manifest.json`, `contacts.json`, `posts.json`, `media/<media id>`.
  - Each chunk is authenticated on its own, so a large video never has to fit in memory. Since round E3 the full backup uses the same chunk records (NSG2, §17.8).
- **Restore rules.**
  - Everything is staged and authenticated before anything on the node changes. The burnable-key checks are the full backup's (`IdentityRepository.burnableIdentityProblem`).
  - The restore installs the keys, Studio profile and donation link, and turns creator mode on. It then adds contacts (bound to the creator identity), posts (if not present) and media (marked as our own), and registers the creator onion with Tor.
  - A contact the node already knows by its personal identity is left alone and counted.
  - Restoring the same file again changes nothing.
  - The result dialog reminds the user to turn creator mode off on the old device: two devices with one creator identity compete for one onion address.

### 3.8 BIP39 Mnemonic

`MnemonicGenerator.kt` generates a 12-word mnemonic using a 2053-word
BIP-39-shaped wordlist providing ~132 bits of entropy (see `NOSLOP_WORDLIST_TRUTH_V1`
and [PROJECT_STATUS.md](PROJECT_STATUS.md)). While shaped like BIP-39, it is not
strictly BIP-39 compatible (25 custom words, 20 canonical words omitted, and no
checksum word). The mnemonic seeds the PBKDF2-HMAC-SHA512 key used by
`BackupManager` for encrypted export/import using Android's Storage Access Framework.

---

## 4. Mesh Networking

### 4.1 Transport (`MeshTransport.kt`)

- **Listener**: `ServerSocket(MESH_LISTEN_PORT, backlog=50,
  InetAddress.getByName("127.0.0.1"))` — bound **strictly to loopback**.
  Inbound connections only reach this socket via the Tor hidden service
  mapping (port 9999 on the `.onion` → `127.0.0.1:MESH_LISTEN_PORT` locally, one
  port per build variant, §16.54), enforcing a
  "hidden-service-only" architecture (milestone 13).
- **Wire format**: newline-delimited JSON. Each line is one `NetworkPacket`
  serialized via Gson (`packet.toJson()` / `NetworkPacket.fromJson(line)`).
  Framing lives in `mesh/MeshFraming.kt` (`FrameReader`: strips `\r`, skips
  blank lines, drops an unterminated trailing frame, throws
  `FrameTooLargeException` past `MAX_PACKET_CHARS` = 4 M chars). At most 16
  inbound connections are served at once; read timeout 45 s.
- **Envelope signature (review C09, round E2, 2026-10-13; hard protocol
  break).** Every packet on the wire carries `env_v`, `env_ts` and `env_sig`
  (`mesh/EnvelopeAuth.kt`; format in WIRE_PROTOCOL_REFERENCE.md §1.1).
  Outbound, `prepareForWire` signs with whichever of our identities is the
  `senderId`; a relay that keeps someone else's sender
  (`GossipService.preservesOriginalSender`) travels with that sender's own
  envelope, which stays valid because `hops` is not covered; anything else is
  not sent. Inbound, the listener and the handshake reply path call
  `acceptEnvelope` before `handleIncomingPacket`: a packet that is unsigned,
  of another version, more than `MAX_SKEW_MS` (1 h) from our clock, badly
  signed, or a replay is dropped. A packet is recorded as processed (replay
  guard, 20,000 entries, kept for twice the clock window) only after a
  handler accepted it, so one dropped earlier (firewall, not yet trusted) is
  judged afresh next time. Packets built inside the app (Hub pulls, Hub web-UI
  DMs) never cross the socket and are not checked (known gap).
- **Reply channel (2026-10-07, Round A2)**: every inbound connection gets a
  write-serialised `ReplyChannel = suspend (NetworkPacket) -> Boolean`, passed
  through `NoSlopRepository.handleIncomingPacket(packet, reply)` →
  `MeshPacketHandler` → handlers. Only `HandshakePacketHandler.handleConnectionRequest`
  uses it (after authentication, once per request timestamp). The requester
  side is `exchangeOverSocket`, which keeps a `CONNECTION_REQUEST` socket open
  for `HANDSHAKE_REPLY_WINDOW_MS` (6 s), and `probeConnectionRequest` (own
  2-slot pool, 30 s connect timeout) used by
  `MeshSocialRepository.startOutgoingRequestPoll` (every 15 s for 10 min while
  a request is pending). Protocol detail: WIRE_PROTOCOL_REFERENCE.md §3.1.
- **Current send policy (2026-10-07, regression restore R1)** — the numbered
  steps below are the original design; the code today does:
  - **Tor gate**: sends only when `TorService` is `READY`; handshakes and
    DM-priority packets wait up to 60 s (`awaitReady`, which returns `false`
    at once when Android refused to start Tor in the background); everything
    else is not sent during bootstrap.
  - **Cooldown gate**: only `ANNOUNCE_PEER`, `ANNOUNCE_DISCOVERABLE` and
    `USER_EXIT` are skipped for a peer in failure cooldown
    (`respectsPeerCooldown`). User content and sync are always attempted.
  - **Pools**: `dmSemaphore(4)` (blocking acquire) for `MESSAGE`,
    `DELETE_MESSAGE`, `DM_SYNC_REQUEST`, `DM_ACK`, `CHAT_REACTION`, `GROUP_*`
    **and** `CONNECTION_REQUEST` / `USER_HANDSHAKE` (`usesPrioritySlot`);
    `mediaSemaphore(3)` (blocking) for `MEDIA_*`; `bulkSemaphore(4)` for the
    rest — background presence and typing/read receipts are dropped if no
    permit is free, other bulk packets wait up to 4 s.
  - **Attempts / connect timeouts**: handshakes 2 × 35 s, DM-priority 2 × 25 s,
    media 2 × 28 s, typing indicators 1 × 10 s, everything else 1 × 15 s.
  - **Failure accounting**: a failed send counts toward the peer's cooldown
    unless it is `TYPING` or `DM_ACK` (`countsAsPeerFailure`).
- **Outbound sends** (`sendPacket(onionAddress, port, packet)`, original design):
  1. `TorService.waitForProxy(timeoutSeconds = 5)` — abort if SOCKS5 not
     reachable.
    2. Up to **3 attempts** (for critical packets; 2 for background). Each attempt opens a fresh
     `Socket(Proxy(SOCKS, 127.0.0.1:TOR_SOCKS_PORT))`, calls
     `socket.connect(InetSocketAddress.createUnresolved(onionAddress, port), 30000)`
     (30s connect timeout — forces a fast-fail so we can fallback to Gossip Relay if the HSDir hasn't propagated yet), writes one
     line via `PrintWriter(autoFlush=true)`, then closes the socket.
  3. Backoff between attempts: `delay(attempt * 4000L)` ms for critical packets, or `2000L` otherwise.
  4. Returns `true` on first successful write, `false` if all attempts fail.

### 4.2 Gossip Protocol (`GossipService.kt`)

`GossipService` is a Kotlin `object` (process-wide singleton), initialized via
`initialize(peerDao, transport, localPublicKeyB64, getMeshFilterSettings, checkEntityExists)` from
`NoSlopRepository.saveLocalIdentity` and `NoSlopApp.onCreate`.

**`processIncoming(packet)` pipeline** (returns `true` if the packet should be
processed locally by `MeshPacketHandler`):

1. **TTL check**: `hops = packet.hops ?: 6`. If `hops <= 0`, drop.
2. **Dedup**: `processedPacketIds: LinkedHashSet<String>` keyed by
   `packet.id`. If already present, drop (debug log only). Capped at 1000
   entries — when full, the **oldest 100** entries are removed
   (`repeat(100) { iterator.next(); iterator.remove() }`), i.e. eviction is
   batched, not strictly LRU-per-insert.
3. **Rate limiting**: `senderRateLimits: ConcurrentHashMap<String,
   MutableList<Long>>` per `senderId`. Sliding 10-second window
   (`now - it > 10000` entries are pruned), max **20** packets per window. If
   exceeded, drop with a `FIREWALL`-tagged warning log.
4. **Firewall**: For any packet that is **not**
   `CONNECTION_REQUEST`/`USER_HANDSHAKE` (connection packets) and **not** a
   `MEDIA_*` packet (plus the other exemptions in the code), the
   sender must exist in `peerDao` **and** have `isTrusted == true`, or the
   packet is dropped with a `FIREWALL BLOCKED` warning. `MEDIA_*` packets from
   an untrusted sender are capped at 2 MB per 60 s, except a `MEDIA_CHUNK` for
   a download this node has in progress (Round B).
5. **Routing decision**:
   - `MEDIA_*` packets (`isPointToPointMediaType`, Round B) are never
     forwarded: addressed to another node → dropped (`false`);
     `MEDIA_RELAY_REQUEST` → `MediaManager.handleRecoveryRequest(...)`, return
     `false`; anything else → return `true` (process locally only).
   - If `packet.targetUserId != null` and `!= localPublicKeyB64` → call
     `forwardPacket(packet)` and return `false` (not for us, just relay).
   - Else (public broadcast addressed to us or untargeted) → `forwardPacket(packet)`
     **and** return `true` (process locally *and* relay).

**`forwardPacket(packet)`**:
- No-op if `hops <= 1` (would hit zero on next hop and be dropped anyway).
- Builds a **new** `NetworkPacket` with:
  - same `id`, `type`, `payload`, `signature`, `targetUserId`
  - `hops = currentHops - 1`
  - the original envelope fields when the sender is kept (see §4.1, Envelope
    signature); otherwise MeshTransport signs the new envelope
  - **`senderId` re-stamped to the local node's public key** — this is the
    "sender re-stamping" privacy mechanism: a peer receiving a forwarded
    packet sees *you* as the sender, not the original (possibly
    untrusted-to-them) author. This is the same mechanism gChat documents as
    "Link Identity" in its architecture doc.
- Sends to every peer in `peerDao.getAllPeersList()` where
  `publicKeyB64 != packet.senderId && publicKeyB64 != localPublicKeyB64 &&
  isTrusted`. Each send is launched independently via
  `scope.launch { tx.sendPacket(...) }` — fire-and-forget, no error
  aggregation.

**`broadcast(packet)`** (used for locally-originated content): sends to every
`isTrusted && publicKeyB64 != localPublicKeyB64` peer (friends only for
friends-only packets), each in its own coroutine. Since 2026-10-09 (D04) each
copy goes through `outboundFor(packet, peerKnowsCreator, mainPub, creatorPub)`:
- written by the personal identity, for a creator contact → **not sent**;
- written by the creator identity, for a contact of the personal identity →
  sent the way a relay of someone else's packet looks (hops one lower; envelope
  = the relaying node, or the original sender for the types a relay keeps it
  for: `MESSAGE`, `ANNOUNCE_DISCOVERABLE`, `CHAT_REACTION`, `DELETE_MESSAGE`,
  `GROUP_*`). `ANNOUNCE_PEER`, `IDENTITY_UPDATE`, `USER_EXIT` and
  `PEER_REMOVED` are never sent across identities;
- anything else → the envelope names the identity the peer knows.
Group and friends-only packets keep their existing envelope rule, except
`GROUP_QUERY` (E4, 2026-10-13): it names its requester in the payload, and the
answering node requires requester = sender (G1, round E2), so it takes the
`outboundFor` route above instead of being re-stamped per peer. Before, every
copy was re-stamped per peer, so creator contacts received our personal posts,
comments, reactions, presence (with the personal onion) and profile from the
creator node, and friends received creator posts stamped with the personal key.

`forwardPacket` likewise stamps relays to creator contacts with the creator key
(it used the personal key for everyone).

### 4.3 Media Recovery (relay state machine removed, Round B)

`GossipService.RelayState`, `relayStates`, `handleRelayRequest`,
`handleRecoveryFound`, `forwardRelayChunk`, `delegateUnknownMediaRequest`,
`removePeerFromRelays` and the stale-route sweeper were removed (review
finding D03). Any node could register as a listener for any media id and be
sent copies of its chunks, and recovery requests carried the media id 6 hops
across the mesh.

Recovery is now one hop:
- **`MediaManager.attemptMeshRecovery`** (when a download has no reachable
  source) sends `MEDIA_RELAY_REQUEST {media_id}` (hops=1, `targetUserId` set)
  to each direct peer that has an onion, is not BLOCKED, and is trusted or a
  member of the group owning the media. Each request goes out as the identity
  that peer knows (`requesterIdentity` for group members, `responderIdentity`
  otherwise).
- **`MediaManager.handleRecoveryRequest(senderId, payload)`** answers
  `MEDIA_RECOVERY_FOUND {media_id, onion_address}` (hops=1, as
  `responderIdentity`) only if the file is held locally, the asker's onion is
  stored, and `isMediaAuthorizedForSender` allows the asker. Otherwise it is
  silent.
- **`MediaManager.handleRecoveryFound`** switches the download to the
  answering peer's **stored** onion; the onion in the payload is not trusted.

See [WIRE_PROTOCOL_REFERENCE.md §6.1](WIRE_PROTOCOL_REFERENCE.md#61-recovery-direct-peers-only--round-b).

### 4.4 Incoming Packet Dispatch (`MeshPacketHandler.kt`)

`handleIncomingPacket(packet)`:
1. Fetches local identity (`repo.getLocalIdentity()`) — bails (`false`) if no
   identity yet.
2. Delegates to `GossipService.processIncoming(packet)` — if it returns
   `false`, stop here (packet was forwarded-only, deduped, rate-limited, or
   firewalled).
3. `when (packet.type)` dispatches to one of seven single-responsibility
   handler classes (`SyncPacketHandler`, `PostPacketHandler`,
   `CommentPacketHandler`, `ReactionPacketHandler`, `DmPacketHandler`,
   `HandshakePacketHandler`, `MediaPacketHandler`) — `MeshPacketHandler`
   itself only owns steps 1–2 plus the dispatch `when`; the per-type logic
   was extracted into those classes in a "Phase 0, Stage 0.3" refactor (ADR-004,
   method bodies moved verbatim). For the full, current 21-case dispatch
   table (type → payload class → handler class.method → signature format →
   persistence), see
   [WIRE_PROTOCOL_REFERENCE.md §2](WIRE_PROTOCOL_REFERENCE.md#2-full-packet-type-catalog-24-distinct-type-strings).

Notably: **`CONNECTION_REQUEST` and `USER_HANDSHAKE` packets are not
signature-checked** in `HandshakePacketHandler` even though both
`PeerHandshakePayload`s carry a `signature` field populated by the sender
(`NoSlopRepository.sendConnectionRequest`/`acceptConnectionRequest` both call
`CryptoService.sign(...)` before sending). This is a latent verification gap —
the signature is computed and transmitted but never checked on receipt. This
is still an open issue.

### 4.5 Sync Protocol

`INVENTORY_SYNC_REQUEST` (hash-based diffing — `{id, hash}` pairs, only the
diff is returned) is the primary reconciliation mechanism; the older
timestamp-based `SYNC_REQUEST`/`SYNC_RESPONSE` flow is still present and is
used as the *reply vehicle* for both strategies. Full detail — diffing
algorithm, the extended `SyncResponsePayload` with `comments`/`reactions`,
and verification rules — is in
[WIRE_PROTOCOL_REFERENCE.md §4](WIRE_PROTOCOL_REFERENCE.md#4-inventory-based-sync-inventory_sync_request).

### 4.6 Mesh Broadcast Filters

User-configurable content-type filters that gate which packets are pushed to
and pulled from the mesh network. Filters operate **exclusively at the network
sync layer** — all local database writes (reactions, comments, votes, posts)
always succeed regardless of filter state.

**Data model** (`MeshFilterSettings.kt`): 12 boolean flags (6 content types ×
2 directions). Persisted as JSON in `app_settings["mesh_filter_settings"]` via
`SettingsRepository`, exposed reactively as a `StateFlow<MeshFilterSettings>`.

| Filter | Default | Outgoing gate | Incoming gate |
|---|---|---|---|
| Reactions | **off** | Unrestricted (broadcasts freely to preserve organic network score) | `GossipService.processIncoming`: step 4.5, checks `allowIncomingReactions` (exempt if anchor tracked locally) |
| Comments | on | Unrestricted (broadcasts freely to preserve conversational continuity) | `GossipService.processIncoming`: step 4.5, checks `allowIncomingComments` (exempt if anchor tracked locally) |
| Text Posts | on | Unrestricted (native mesh broadcasts always sent) | `GossipService.processIncoming`: step 4.5, checks `allowIncomingTextPosts` |
| Clearnet Shares | on | `MeshSocialRepository.composeAndBroadcastPost`: gated by `allowOutgoingClearnetShares` | `GossipService.processIncoming`: step 4.5, checks `allowIncomingClearnetShares` |
| Image Posts | on | Unrestricted (native mesh broadcasts always sent) | `GossipService.processIncoming`: step 4.5, checks `allowIncomingImagePosts` |
| Video Posts | on | Unrestricted (native mesh broadcasts always sent) | `GossipService.processIncoming`: step 4.5, checks `allowIncomingVideoPosts` |

**"Already shared" exemption** (incoming): When a reaction, vote, or comment
packet targets a post or comment that **already exists** in the local database
(verified via `NoSlopRepository.checkEntityExistsLocally(type, id)` → queries
`postDao.hasPost` / `commentDao.hasComment` / `messageDao.hasMessage`), the
packet is exempt from the incoming filter and is always accepted. This ensures
engagement on tracked content is never silently dropped.

**Clearnet bridging guard** (outgoing): `reactToMeshPost` accepts an
`isBridging: Boolean` parameter. When `reactToFeedItemWithType` calls it for a
newly-created clearnet anchor post (`existingCount == 0`), `isBridging = true`
causes the reaction broadcast to respect `allowOutgoingReactions`. For
reactions on posts already in the database, `isBridging = false` and the
broadcast always fires.

**DM chat exemption**: `CHAT_REACTION` packets are completely excluded from
both the incoming firewall filter check in `GossipService.processIncoming` and
the outgoing gate in `MeshSocialRepository.reactToChat`. Direct messages and
their reactions are never affected by mesh filter settings.

**UI**: `MeshFiltersScreen.kt` (Material 3) — accessible from Settings →
Content tab → Filtering & Content Mix → Mesh Filters button. 6 content-type cards, each with
Incoming/Outgoing toggle columns.

---

## 5. Wire Protocol — `NetworkPacket` and Payloads

The envelope shape, the full 24-type packet catalog, every payload's
JSON field table, and all signed-string formats now live in one place:
[WIRE_PROTOCOL_REFERENCE.md](WIRE_PROTOCOL_REFERENCE.md). That document is
kept in sync with `Packets.kt` directly; this section intentionally doesn't
duplicate it.

Two conventions worth calling out here since they apply project-wide, not
just to the wire protocol:
- `toJson()`/`fromJson()` use a fresh `Gson()` instance each call (no shared
  configured instance — default Gson settings apply).
- All JSON wire fields use `snake_case` via `@SerializedName`, while Kotlin
  properties use `camelCase` — consistent across every payload class.

---

## 6. Media Pipeline

### 6.1 Chunking Constants (`MediaManager.kt`)

```kotlin
const val MIN_CHUNK_SIZE = 128 * 1024        // 128 KB (Tor-optimized minimum)
const val MAX_CHUNK_BYTES = 256 * 1024       // C03: largest request a sender serves
const val MAX_CHUNK_SIZE = MAX_CHUNK_BYTES   // downloader window cap (was 1 MB)
const val DOWNLOAD_TIMEOUT_MS = 90000L       // per-chunk inflight timeout
private const val MAX_CONCURRENCY = 2        // Max 2 concurrent chunk requests
private const val MAX_OUTBOUND_BYTES_PER_WINDOW = 16L * 1024 * 1024 // per requester per 60 s
```
The window starts at 256 KB, grows by 32 KB per received chunk
(`grownChunkSize`, capped at `MAX_CHUNK_SIZE`) and halves on a timeout (not
below `MIN_CHUNK_SIZE`). **The cap must never exceed `MAX_CHUNK_BYTES`**: until
2026-10-07 it was 1 MB, so from the third request on every request was
rejected by the sender and re-queued unchanged — recorded videos stopped at
about 9 % (2 of 21 chunks). Pending ranges above 256 KB are split with
`splitToServable`; the sender-side bounds check is `chunkRequestRejection`.
`MediaChunkWindowTest` ties the two sides together. The outbound limit was
raised from 5 MB to 16 MB per 60 s per requester (≈ 270 KB/s), since 5 MB was
below normal Tor throughput and tripped mid-transfer; requests over it are
dropped and retried after the 90 s chunk timeout.

**AIMD Congestion Control.** Each download tracks a per-download AIMD state
machine tuned for Tor's characteristics:

- `currentChunkSize` starts at `128 KB`, `currentConcurrency` starts at `1.0`,
  `ssthresh` starts at `2.0`.
- **Slow start**: while `currentConcurrency < ssthresh`, each received chunk does
  `currentConcurrency += 1`.
- **Congestion avoidance**: once `currentConcurrency >= ssthresh`, each received
  chunk does `currentConcurrency += 1 / currentConcurrency` (sub-linear growth).
- **Multiplicative decrease**: on a chunk timeout, `ssthresh = max(1.0,
  currentConcurrency * 0.5)` and `currentConcurrency` resets to `1.0`.
- `currentConcurrency` is capped at `2.0` (the `MAX_CONCURRENCY` constant).
- `currentChunkSize` dynamically grows on success (up to `MAX_CHUNK_SIZE`) and
  shrinks on timeout (down to `MIN_CHUNK_SIZE`).
- New `MEDIA_REQUEST`s for additional chunks are only issued while
  `inflight.size < currentConcurrency.toInt()`.

This mirrors the algorithm documented for `hainet-social/src/congestion.rs`
and directly resolves the gap flagged in
[GAP_ANALYSIS.md §7](archived/GAP_ANALYSIS.md#7-congestion-control-for-media-chunks--absent-in-noslop).
For full detail see
[WIRE_PROTOCOL_REFERENCE.md §5](WIRE_PROTOCOL_REFERENCE.md#5-media-packet-family-6-types).

### 6.1.1 Media Access Control (`MediaManager.isMediaAuthorizedForSender`)

Evaluated for every `MEDIA_REQUEST` and every recovery request. **Deny by
default (Round B, D02).** Own identities (main and burnable) are always
allowed. Everyone else is decided only by the `media_owner` index
(`isAuthorizedByOwnerIndex`); a BLOCKED peer is refused outright. For each
owner row of the media id:
- `POST`/`COMMENT` with privacy `public` → anyone;
- `private` → the author only;
- anything else (friends) → the author and direct friends (`isFriend`:
  accepted and not temporary, and the contact is not bound to our burnable
  identity);
- `DM` → `ownerId == sender`;
- `GROUP` → members and admin of that group, minus `getBannedMembers()`.

Any match allows. Media with no owner row is refused. The legacy post, DM and
group table scans, the `.mine` sentinel check and the "any trusted peer"
fallback were removed; the index already covers every attachment the DAOs
store. Comment media had no allow path from `5f9a127` until the index.

**`accessKey` decision.** D02 also suggested issuing and requiring a per-media
`accessKey`. This is deliberately not done. Every request is now decided by
who the requester is, and a bearer key would not narrow that: anyone allowed
to see the post or message already receives the key with it, and anyone not
allowed is refused by identity regardless. Adding it would mean a new field in
signed post/comment/DM payloads, back-fill for existing media, and refusing
older clients' requests, for no extra protection. `MediaRequestPayload.access_key`
is accepted and ignored; `MediaOwnerDao.attachSecrets` still stores a key if
one ever arrives.

**Who the reply goes to (`replyOnionFor`, R6b/C03).** A requester stored as a
peer gets the reply at its stored onion. A requester that is not a contact
(e.g. a reader of a public post re-shared by someone else) is served only if
its `MEDIA_REQUEST` is signed (`mediaRequestSigningString`, domain
`noslop-media-req-v1`, see WIRE §6), the `timestamp` is within ±5 min, the
request has not been seen before (LRU of 4096), and the signature verifies
against `senderId`. The reply then goes to `deriveOnionAddress(senderId)`,
which only the key holder can host. Every refusal is logged at WARN (R6c).

**Which identity answers (`responderIdentity`).** Metadata, chunks and
`MEDIA_RECOVERY_FOUND` are sent as the local identity the request was
addressed to (`targetUserId`), else the identity the peer knows
(`IdentityRouter.knowsUsAsCreator`, §3.7.1), else main. The responder rate limit (16 MB per requester
per 60 s) now waits for the window to reset, up to 3 attempts, instead of
dropping the request.

**Requesting side.** `MediaManager.requesterIdentity` picks the identity a `MEDIA_REQUEST`, its `origin_onion` and the final `MEDIA_TRANSFER_ACK` are sent as:
- group media → our member key in that group (`groupMemberIdentity`);
- DM media → the identity bound to the contact (`contact_identity_*`);
- holder is not a peer at all → the burnable key (main if none);
- anything else → the burnable key towards a creator contact (`IdentityRouter.knowsUsAsCreator`, §3.7.1), else the main key.

Requests are addressed (`targetUserId` = the source peer, or the media's
`ownerId`) with hops=1 and are never gossiped. `startDownload` no longer sends
`ANNOUNCE_DISCOVERABLE` for any media; when no source onion is known it goes
straight to recovery. The download address for message media is the
authenticated sender's peer onion, falling back to `originNode`. Group
attachments are stamped with the sender's member identity
(`groupSenderIdentity`).

**Still open.** `handleMediaChunk` accepts any offset of a download in
progress from the source; the C17 whole-file SHA-256 check is what rejects a
corrupted result.

The `media_owner` table is maintained by the DAOs (`PostDao.insertPost`,
`CommentDao.insertComment`, `MessageDao.insertMessage`, edit/orphan/delete
paths), so every attachment is registered without callers having to remember.
Comment media inherits the parent post's privacy; unknown privacy is stored as
`friends`. `MediaOwnerDao.attachSecrets` adds an `accessKey`/`sha256` without
ever overwriting one. `NoSlopRepository.recordMediaDigest` stores a verified
C17 digest on all owner rows; `mediaDigestFor` returns it (or hashes the local
file and caches it) for re-serving v2-signed posts/comments through sync and
for `reissueLocalPostsWithCanonicalSignatures`, which keeps a valid v2
signature and upgrades a legacy one to v2 when the digest is known.

### 6.2 Storage Layout

`getMediaDirectory(type)` resolves to
`context.getExternalFilesDir(<Pictures|Movies|Music|Downloads>)/NoSlop/`
based on a `type` prefix match (`"image"`, `"video"`, `"audio"`, else
Downloads). Falls back to `context.filesDir` if external storage is
unavailable.

**Temporary Processing Cache.** Media compression and stream copy buffers created
prior to post creation use `context.externalCacheDir ?: context.cacheDir`. Writing
large temporary files (> 20 MB) directly to internal `context.cacheDir` causes
Android's `installd` daemon to purge them during active operations when internal storage
quotas are reached. `externalCacheDir` is exempt from `installd` internal quota purging,
ensuring compressed media persists long enough to be moved to permanent `NoSlop` media directories.

### 6.3 Auto-Download Policy (`MediaManager.checkAndAutoDownload`)

Gated by `MediaSettings` (JSON in `app_settings["media_settings"]`):
- `settings.enabled` — global kill switch (UI label: "Automatic Media Download").
- `metadata.type == "file"` — **file attachments are never auto-downloaded**.
  They must be manually tapped by the user to initiate sync. This guard runs
  before any trust or size checks.
- **Trust-based hierarchy** (replaces the earlier context-string approach):
  1. Look up `repo.peerDao.getPeerByPublicKey(authorId)` to determine trust.
  2. If `peer?.isTrusted == true` (a contact): requires
     `settings.autoDownloadFriends` to be enabled.
  3. If the peer is unknown or untrusted (a public broadcast): requires
     `settings.autoDownloadPublic` to be enabled. Toggling this ON in the
     Settings UI triggers a confirmation dialog warning the user that they
     will download 3rd-party media.
- `settings.maxFileSizeMB` — if `metadata.size > maxBytes && size > 0`, skip
  (a `size == 0` placeholder, as used by `MediaProxyService`'s synthetic
  metadata, bypasses this check). The Settings UI slider allows values from
  1MB to 1000MB (1GB), defaulting to 250MB.

### 6.4 Local Streaming Proxy (`MediaProxyService.kt`)

- Binds `ServerSocket(MEDIA_PROXY_PORT, backlog=100, 127.0.0.1)` (one port per build
  variant, §16.54) — a minimal hand-rolled
  HTTP/1.1 server (no framework) used so ExoPlayer/Coil/WebView can request
  `noslop://` content via ordinary `http://127.0.0.1:<MEDIA_PROXY_PORT>/stream?onion=...&id=...`
  URLs.
- Request handling:
  1. Parse request line manually (`readHttpHeaders` reads bytes until
     `\r\n\r\n`), reject non-`GET`/non-`/stream` with 400/404.
  2. Extract `onion` and `id` query params via naive `split("&")`/`split("=")`
     (no URL-decoding — query values must not contain `&` or `=`).
  3. **Disk-cache fast path**: if `MediaManager.getLocalFile(mediaId)` exists,
     stream it directly via `streamFile()` with a `Content-Length` header.
  4. **Mesh streaming path**: if not cached, calls
     `MediaManager.startDownload(...)` (creating placeholder `MediaMetadata`
     with `chunkCount=999` if no metadata is known yet — a sentinel meaning
     "unknown, terminate on completion flag instead of count"), then:
     - Subscribes to chunk arrivals via `MediaManager.subscribeToChunks`.
     - **Waits for chunk 0 specifically** before sending HTTP headers (so
       `Content-Type` sniffing by ExoPlayer/Coil sees real data from byte 0),
       polling with a 10s timeout per attempt.
     - Once chunk 0 arrives, sends `200 OK` headers with
       `Connection: close`, `Accept-Ranges: none`, `Cache-Control:
       public, max-age=3600` (no `Content-Length` — chunked/streamed
       indefinitely until close).
     - Sequentially writes chunks in order using a `TreeMap<Int,
       ByteArray>` reorder buffer + `LinkedBlockingQueue` for out-of-order
       arrivals, with a **120-second** poll timeout per subsequent chunk.
- `buildProxyUrl(onionAddress, mediaId)` is the single function other layers
  call to get a consumable `http://127.0.0.1:<MEDIA_PROXY_PORT>/stream?...` URL.

### 6.5 Thumbnail Pipeline (Milestone 49)

Mesh posts with media generate a small, high-compression Base64 thumbnail
(`MediaMetadata.thumbnailB64`) embedded directly in the `POST` gossip packet —
peers can render a preview immediately without waiting for the full chunked
transfer.

The `BlurredImageBackground` composable (in `MediaComponents.kt`) renders
this thumbnail as both a blurred background fill and a centered foreground
image. The `error` and `fallback` painters are explicitly set to the Base64
thumbnail bitmap, ensuring the preview persists permanently if the high-res
clearnet URL is empty or fails to load (common for mesh-native posts).

### 6.6 Download Resume (`MediaManager.startDownload`)

Downloads survive app restarts. When `startDownload()` is called for a media
item that already has an existing `.part` file on disk:

1. If `0 < partFile.length() < totalBytes` — the download resumes from the
   existing byte offset. `contiguousBytes` and `nextRequestOffset` are set to
   `partFile.length()`, and the progress bar immediately shows the correct
   percentage.
2. If `partFile.length() >= totalBytes` — the part file is already complete
   and is finalized immediately without re-downloading.
3. If the part file is zero bytes — it is deleted and the download starts
   fresh.

This replaced the previous behavior where `startDownload()` unconditionally
called `dl.partFile.delete()`, forcing every download to restart from 0%
after an app kill/restart.

### 6.7 Media Compression Pipeline

Media attachments are automatically compressed before being stored in the
mesh media directory and broadcast to peers. This runs in both the feed post
composer (`UnifiedFeedTab.kt`) and the DM composer (`ChatThreadScreen.kt`):

**Video transcoding** (threshold: > 20MB):
- Uses `VideoCompressor.compressVideo()` (Media3 Transformer) to transcode
  the video into a smaller format.
- A "Compressing... X%" progress indicator is shown during transcoding.
- The compressed file replaces the original attachment before
  `copyFileToMediaDirectory` is called.

**Image compression** (threshold: > 500KB):
- The image is decoded into a bitmap and proportionally scaled down to fit
  within a 1280×1280 pixel bounding box.
- Re-compressed as JPEG at 75% quality.
- The compressed file is only used if it is actually smaller than the
  original (failsafe for already-optimized images).

In the DM composer, `buildMediaMetadata()` is a `suspend` function that runs
on `Dispatchers.IO`, with a coroutine launched from `rememberCoroutineScope()`
on the send button click. This prevents the UI from freezing during
compression of large files.

---

## 7. Clearnet Aggregator

> **Role:** the aggregator is a built-in, user-controlled way to read open-web content inside the same app (routed over Tor by default) and to bring it onto the mesh. It can be switched off (`enable_aggregator`). As creators join the mesh it may become off by default and remain for public open sources.
>
> **Planned:** upgrades to the aggregator (proxy secret, official-API routes, source terms, default policy) are listed under "Clearnet aggregator" in `docs/PROJECT_STATUS.md`, Work Remaining.

### 7.1 HTTP Client Separation (`net/HttpClientProvider.kt`)

Per the `01-clearnet-aggregator.md` architecture proposal (now implemented):
- `rawClearnetClient: OkHttpClient` — no proxy, used for direct network fetches avoiding Tor (such as background update checks). Uses the Android system resolver (`systemDns`); the Cloudflare/Google DNS-over-HTTPS fallback, which nothing switched on, was removed on 2026-12-08 (`NOSLOP_NO_DOH_V1`, §16.79). NXDOMAIN (for example a Pi-hole block) stays final.
- `torClient: OkHttpClient` — SOCKS5 proxy `127.0.0.1:TOR_SOCKS_PORT` (one port per build variant, §16.54), used by `MeshTransport` and mesh data paths.
- `activeClearnetClient: OkHttpClient` — dynamic proxy client. Returns `torClient` if the user has enabled "Use Tor for Clearnet" (default: true), otherwise returns `rawClearnetClient`. Used by `FeedParser` and `feeds/api/*Client` classes.

*Note on the optional API proxy:* YouTube and Jamendo sometimes refuse Tor exits. When a proxy URL and secret are set (Settings, or `NOSLOP_PROXY_URL` and `NOSLOP_PROXY_SECRET` at build time), `YouTubeInternalClient` search and `JamendoApiClient` try it first and fall back to a direct request. Official builds set neither, so they always go direct (`NOSLOP_OPTIONAL_PROXY_V1`). The Worker is in `proxy/`; see §15.1.

### 7.2 Source Library (`SourceLibrary.kt`)

15 categories: Technology, Privacy & Security, Self-Hosting, Science, World
News, Open Source, Video Platforms, Social Clearnet, Lifestyle, Gaming,
Health, Automotive, Art, Photography, Music. ("Reddit" was the sixteenth until
§16.77; `retiredCategories` keeps a saved selection of it out of the pipeline.)

44 hardcoded RSS/Atom sources (`feedType ∈ {"rss","atom"}`) plus 17
API-backed virtual sources (`feedType = "api"`, `url` field is a service
identifier like `"youtube:search"`, `"nasa:apod"` — **not** an actual URL).
Removed sources are listed in `retiredSourceIds` (their saved rows are deleted at the
next sync), and `replacedSourceIds` names the library sources that take a retired
row's place on an existing install (§16.77).

### 7.3 API Client Roster (`feeds/api/`)

`PublicApiService.fetchItemsForCategory` is a big `when(category)` dispatcher
using a `supervisorScope` with `async/awaitAll` — each category launches
concurrent `fetchAsync(sourceId) { ... }` calls, where `fetchAsync` is a
no-op if `sourceId` is not in `activeApiSourceIds` and catches/logs
exceptions so one client failure doesn't block the others. Results are
`distinctBy { it.id }` deduplicated.

**Search recency filtering**: All user-initiated search categories
(`Search Videos`, `Search Audio`, `Search Images`, `Search Articles`, and
the `else` fallback) pass `recentOnly = true` to their respective API
clients, applying native date filters (YouTube: this year via protobuf
`params`; Guardian: last 3 months via date
params). Category-based feeds (Technology, Science, etc.) are unaffected
and continue using natural trending/hot sorting.

| Client | Auth | Notes |
|---|---|---|
| `YouTubeInternalClient` | none | Primary YouTube integration via InnerTube API. Marked `requiresUserKey = false` in `ApiKeyRepository.SERVICES` (InnerTube proxy & direct fallbacks). Bypasses PoToken using TVHTML5 and native Android/iOS client spoofing. Prioritizes HLS streams for native ExoPlayer playback. |
| `InternetArchiveClient` | none | `getPopularVideos()`, `getPopularAudio()`, `searchAudio(query)` — supports keyless MP3/FLAC music and podcast browsing. Each fetch has its own limit of 10 metadata lookups, and logs one INFO line: `fetched N of M results (dropped: reason count, ...)`. |
| `OpenverseApiClient` | none | `searchAudio(query)`, `searchImages(query)` — CC-licensed audio and photography, 5 min rate-limit cooldown |
| `NasaApiClient` | optional | `fetchAPOD()`, `searchImageLibrary(query)`. The image library needs no key. APOD uses the user's key, or `DEMO_KEY` on a direct connection; `DEMO_KEY` is blocked over Tor, so APOD is skipped there without a key. |
| `JamendoApiClient` | user client ID required | `searchTracks(query)` — CC-licensed music. Its terms require crediting the artist and Jamendo and a link to each track's Jamendo page: `author`, the excerpt, the card's source label and `url` do that. |
| `PexelsApiClient` | user key required | photos and videos, skipped silently if no key. Pexels Videos runs in Video Platforms and video search. Each item names the creator and links to its Pexels page, as Pexels asks. |
| `GuardianApiClient` | user key required | `searchArticles(recentOnly)`, `searchSection` |
| `VimeoApiClient` | user token required | `fetchFeatured(query, ...)`. Vimeo's video search requires a query. An Unauthenticated token is enough. |
| `PodcastIndexClient` | user key and secret required | `searchEpisodes`, supports `language`. Search finds shows, which have no audio, so the latest 3 episodes of up to 5 shows are fetched next, one request per show. |

`ApiKeyRepository.SERVICES` lists what each key unlocks, the sign-up page and the
steps to get it. Settings → Content → API Keys shows them in a sheet
(`ConfigureKeySheet`), with a Test key button (`ApiKeyTester`: one small real
request, and an answer that tells a refused key from a limit, a network failure
or a 403 that may just be Tor). Saving a key switches on the sources that use it
(`FeedRepository.enableSourcesFor`). Podcast Index takes a key and a secret in
two fields; the old combined `key:secret` form is still read. Keys left from
retired services (NewsAPI, Instagram, TikTok) are cleared on start.

**Saved sources (`data/SavedSources.kt`).** A `feed_sources` row holds its own
copy of a built-in source's address, title, type and category. On start and
before every sync, `savedSourceChanges` brings built-in rows in step with
`SourceLibrary`, keeping `isActive`, and deletes rows in
`SourceLibrary.retiredSourceIds`. Remove a source by moving its id to that list.
Sources the user added have ids of their own and are left alone.

**On and off.** A source runs only when it is on, in the feed and in searches
(`withoutSwitchedOff`). `isActive = false` on a saved row is off, and a source with
no row is not. Keyless sources used to run whatever their switch said, and the
next sync switched them back on.

**Hacker News search** is skipped when `useTorForClearnet` is set, because
Algolia answers 403 to Tor exits. The Hacker News RSS feed is not affected.

**YouTube** is skipped entirely when `useTorForClearnet` is set (search, creator videos, channel dates and
streams), because YouTube refuses Tor exits; its items stay out of the feed then (§16.86).

**Channel dates.** `ChannelMetadataResolver` gets a YouTube channel's id from
search results (`rememberChannelId`) or a channel search (`findChannelId`), and
the date from the feed-level `<published>` of the channel's Atom feed
(`YouTubeInternalClient.channelCreatedAt`). Only YouTube items are looked up.

### 7.4 Feed Sync Pipeline (`NoSlopRepository.refreshFeeds`)

1. Abort early if `isAggregatorEnabled() == false` (`app_settings["enable_aggregator"]`,
   default `true`).
2. Read the keywords in use: `getActiveKeywords()` = the negative keywords (comma-separated string in
   `app_settings["negative_keywords"]`, `DEFAULT_NEGATIVE_KEYWORDS` when unset) and, while religious
   content is left out, the religious ones; and the switches (`SourceFilters.current`). Nothing is added to
   what Settings shows (§16.95, §16.96).
3. Pick a random language from `getLanguagePreference()` (comma-separated
   codes, default `"en"`) — milestone 79 notes this is randomized per sync
   when multiple languages are selected.
4. **RSS/Atom pass**: for each `feedDao.getActiveSourcesList()` entry where
   `feedType != "api"`, call `FeedParser.fetchAndParse(url, sourceId)`,
   filter items whose `"${title} ${excerpt}"` (lowercased) contains any
   blocklist term, insert survivors via `feedDao.insertItems` (Room
   `OnConflictStrategy.IGNORE` per `Daos.kt` — duplicates by primary key are
   silently dropped), update `source.lastFetchedAt` and `unreadCount`.
5. **API pass**: for each category in
   `(activeSources.mapNotNull{it.category} + userCategories).distinct()`:
   - Load per-category user keywords (`app_settings["keywords_$category"]`),
     prepending selected music/video genres for `"Music"`/`"Video Platforms"`.
   - Determine `categoryApiSourceIds`: explicit API sources the user enabled
     for this category, **or**, if the user selected the category but enabled
     zero API sources for it, **all built-in API sources for that category**
     (milestone 84, "Smart Source Fallback").
   - Call `PublicApiService.fetchItemsForCategory(...)`, apply the same
     negative-keyword filter, insert.

### 7.5 RSS Parsing & Sanitization (`FeedParser.kt`, 484 LOC)

- `resolveRssUrl(url)` (milestone 59): given a bare site URL, checks
  `<link rel="alternate" type="application/rss+xml|atom+xml">` tags in the
  fetched HTML first, then probes a fallback list of well-known paths
  (`/feed`, `/rss`, `/feed.xml`, etc.).
- `stripHtml` (milestone 66, rewritten from regex to `Html.fromHtml()`):
  removes `<code>`/`<pre>` blocks (milestone 35, "no slop") and uses
  Android's native C-backed HTML parser to avoid main-thread ANRs on large
  articles (e.g. ScienceDaily).
- Supports YouTube's `media:group` RSS extension (milestone 33) for
  thumbnail/description extraction without the YouTube Data API.
- Extracts the first content image for article previews (milestone 36).

### 7.6 Feed item retention (`NOSLOP_FEED_RETENTION_V1`, `data/FeedRetention.kt`)

`feed_items` only ever grew. A test device reached 31,521 rows, and every row
was reloaded after each write and walked again for each feed batch.

NoSlop has no server to ask what a user has seen, so the device must remember
it. The windows are ordered to keep that memory intact:

| Constant | Value | Meaning |
|---|---|---|
| `FRESHNESS_MAX_AGE_MS` | 60 days | What the Live Feed will show |
| `RETENTION_MS` | 75 days | How long a dated item stays stored, seen or not |
| `ENGAGEMENT_RETENTION_MS` | 90 days | How long the viewed and swiped records last |
| `FETCH_GRACE_MS` | 7 days | Nothing leaves this soon after being fetched |
| `MAX_UNREAD_ITEMS` | 10,000 | Unread items kept at most, oldest fetched removed first |
| `RUN_INTERVAL_MS` | 1 day | Minimum gap between runs (`feed_retention_last_run` in `app_settings`) |

An item can't leave storage while it is still young enough to be served, and
the viewed and swiped records outlive the item. `FETCH_GRACE_MS` exists because
search can bring in older items.

`FeedRepository.pruneFeedItemsIfDue` runs four `FeedDao` queries in order:

1. `deleteStaleItems`: dated items past `RETENTION_MS` and past the fetch grace,
   skipping `ARCHIVAL_SOURCES`.
2. `deleteStaleUnreadItems`: unread items fetched more than `RETENTION_MS` ago, from
   any source. This is what clears undated and archival rows nobody opened.
3. `getRemovableUnreadCount`, then `deleteOldestUnreadItems` for anything over
   the cap, ordered by `createdAt`, then `publishedAt`.

Every query exempts `isSaved` rows and ids in `viewed_history`, which the
History tab needs. A `viewed_history` row lasts `ENGAGEMENT_RETENTION_MS`, and after
that its item is treated like any other. Undated items and `ARCHIVAL_SOURCES` have no age filter, so
a refetch can bring them back at any time. For those the stored read flag is
the memory, so a read row stays.

It runs 45 s after the view model starts and after each `FeedSyncWorker` sync.
`FeedRetention.isDue` also treats a clock set backwards as due. A run logs one
`FEED` line:

```
Feed retention: 31538 rows, removed 3416 stale, 3030 unread and 4011 over the cap, 21081 left, in 1115ms
```

Tests: `FeedRetentionTest`.

---

## 8. Clearnet-to-Mesh Bridge

### 8.1 Deterministic Anchor IDs

`NoSlopRepository.reactToFeedItemWithType(item, reactionType)`:
```kotlin
val urlBytes = clearnetUrl.toByteArray()
val hash = SHA3-256(urlBytes)                       // org.bouncycastle SHA3Digest(256)
val anchorId = "clearnet_" + hash.hexString().take(16)
```
This 16-hex-char-suffixed ID is **deterministic per URL** — any node that
shares the same clearnet URL converges on the same `anchorId`, so reactions/
comments from different users on the same article land on the same mesh
`POST` (matches the "canonical post-ID derivation scheme" called out as a
"needs to be built" item in the README's Phase 2 section, but **is** already
implemented in the current `reactToFeedItemWithType`).

### 8.2 Anchor Creation Flow

1. `postDao.hasPost(anchorId)` — if `0` (doesn't exist locally yet):
2. `composeAndBroadcastPost(content = "🔥 Shared Clearnet Post: ${item.title}",
   clearnetUrl, clearnetTitle = item.title, clearnetThumbnailUrl =
   item.thumbnailUrl, postIdOverride = anchorId)` — this both inserts a local
   `MeshPost` row **and** broadcasts a `POST` packet (hops=6) carrying the
   `clearnet_*` fields.
3. `reactToMeshPost(anchorId, reactionType)` — signs and broadcasts a
   `REACTION` packet against `anchorId`, toggling add/remove based on whether
   `reactionDao.getReactionById("${anchorId}_${myPubKey}_${reactionType}")`
   already exists.

Note: step 2 only runs if the anchor doesn't exist **locally** — there is no
network round-trip to check whether some *other* peer has already created
the anchor for this URL before broadcasting a new `POST`. In practice this is
fine because `anchorId` is deterministic, so even if two peers both broadcast
a `POST` with the same `id` for the same URL, `postDao.insertPost` (REPLACE
or IGNORE per the entity's conflict strategy) converges them to one row
either way — but it does mean the same anchor `POST` payload may be
gossiped multiple times by different originating peers.

### 8.3 UI-Level Wiring

- `UnifiedFeedTab.kt`'s `FullScreenMeshCardV2` renders Like/Share/Comment overlays
  for both `UnifiedItem.Mesh` and `UnifiedItem.Feed` (clearnet) variants.
- For clearnet items, `onShare = onShareToMesh` opens the "Share to Mesh"
  confirmation dialog (`showShareDialog` state), which calls
  `composeAndBroadcastPost(clearnetUrl=..., clearnetTitle=...)` directly
  (a user-initiated share, separate from the like/comment anchor flow above).
- Mesh posts carrying `clearnetUrl` render a "View on Clearnet" button that
  fires `Intent.ACTION_VIEW` with the original URL.
- Per milestone 90, clearnet feed items themselves have Like/Comment buttons
  **removed** from the unified feed — engagement is funneled through the
  mesh anchor post instead ("Interaction Isolation").
- Mesh broadcasts in the composer default to `friends` privacy. Explicitly selecting `public` triggers a warning dialog to educate the user that public posts will be gossiped over daisy-chained peers beyond direct friends.

---

## 9. Tor Integration

### 9.1 Embedded Daemon Lifecycle (`TorService.kt`)

State machine: `IDLE -> STARTING -> PROXY_READY -> READY` (or `-> FAILED` from
any state). `IDLE` is the deliberate initial state (a documented fix —
initializing to `STARTING` caused the start-guard to bail on the first cold
launch).

`startTor(context, privateKeyB64?)`:
1. Guard: no-op if already `READY`/`STARTING`/`PROXY_READY` (but always
   updates `currentPrivateKeyB64` even when skipping).
2. `writeTorrc(context)` — writes `ControlPort 9051\nCookieAuthentication 1\n`
   to the `tor-android`-managed torrc path. (Note: `docs/ANALYSiS.md` item 6
   says `CookieAuthentication 0` is used; the code as read sets
   `CookieAuthentication 1`. `registerHiddenService`'s `AUTHENTICATE` command
   sends no cookie/password regardless, which would only succeed under
   `CookieAuthentication 0` — **this is a discrepancy worth re-verifying
   against the actual running torrc**, since `1` would require reading the
   auth cookie file to authenticate successfully.)
3. Registers a `BroadcastReceiver` for `org.torproject.jni.TorService.ACTION_STATUS`,
   mapping `STATUS_ON -> READY` (+ `triggerRegistration()`), `STATUS_OFF ->
   FAILED`, `STATUS_STARTING -> STARTING`.
4. Starts `org.torproject.jni.TorService` via `Intent(ACTION_START)`.
5. **Self-healing bootstrap loop** (coroutine): waits for SOCKS5 (`waitForProxy`,
   45s timeout) → `PROXY_READY`; then up to 20 attempts × 5s delay calling
   `checkTorConnection()` (fetches `https://check.torproject.org/` through the
   SOCKS5 proxy, looks for the string "Congratulations. This browser is
   configured to use Tor.") → `READY` + `triggerRegistration()`. This loop
   exists as a fallback for missed `STATUS_ON` broadcasts.
6. **Connectivity blip resilience**: transient network interruptions (e.g.,
   Wi-Fi ↔ mobile data switches) no longer force the Tor state to `FAILED`.
   Previously, the `STATUS_OFF` broadcast handler would set `FAILED` and
   trigger a full daemon restart, which caused `SIGABRT` crashes in
   `libtor.so` (the native Tor library does not tolerate being forcefully
   killed mid-circuit). The handler now allows the daemon to recover
   gracefully on its own, only surfacing `FAILED` if it cannot re-establish
   circuits after the bootstrap loop's timeout.

### 9.2 Hidden Service Registration

`registerHiddenService(privateKeyB64?, onAddressReady)`:
1. `waitForControlPort(10s)` — polls TCP connect to `127.0.0.1:9051`.
2. Opens a raw `Socket` to the control port, sends `AUTHENTICATE\r\n`.
3. Builds key parameter:
   - If `privateKeyB64` provided: `getRawEd25519Seed(privateKeyB64)` →
     `"ED25519-V3:<seed>"` (persistent address tied to identity key).
   - Else: `"NEW:ED25519-V3"` (ephemeral — used during onboarding before an
     identity exists).
4. Sends `ADD_ONION <keyParam> Flags=Detach Port=9999,127.0.0.1:<MESH_LISTEN_PORT>` (§16.54).
5. Reads multi-line response (`250-...` lines until `250 ` or a `5xx` line).
6. Extracts `ServiceID=<...>` → `<ServiceID>.onion`.
7. **Collision handling** (milestone 47): if response contains `"550 Onion
   address collision"` (the hidden service is already registered from a
   previous app session) and `privateKeyB64` is available, **derives** the
   onion address locally via `deriveOnionAddress` and still fires
   `onAddressReady` — so the UI updates even though `ADD_ONION` itself
   didn't return a fresh `ServiceID`.
8. **Re-registration after a daemon restart (2026-10-07)**: services added
   with `ADD_ONION` live only inside one Tor process, so
   `forgetRegisteredHiddenServices(reason)` clears `activeMainServiceId` /
   `activeBurnableServiceId` on `STATUS_OFF`, in `stopTor` and when a daemon
   starts. Previously the "already active" bookkeeping survived the restart,
   `ADD_ONION` was skipped and the node's onion stayed unreachable until the
   app was killed. `registeredServiceIds()` exposes the bookkeeping for
   diagnostics.

**Other lifecycle fixes (2026-10-07).** When Android refuses to start the Tor
service from the background, `startBlockedInBackground` is set (state stays
`IDLE`) and `awaitReady` returns `false` immediately instead of waiting out its
timeout; the flag clears on the next successful start. The connectivity
callback now also handles `PROXY_READY`: a Tor started while offline parks
there, and when a network becomes available (and no bootstrap job is running)
`confirmBootstrapThenPromote()` re-checks and promotes it to `READY`. Tor still
stops in the background when `NoSlopForegroundService` is not running (it runs
only with the background-mesh setting on); this is a known limitation, not a
regression.

### 9.3 Onboarding-to-Identity Transition

During onboarding, Tor is started with `privateKeyB64 = null` (ephemeral
onion). Once the user's permanent identity is generated and saved
(`NoSlopRepository.saveLocalIdentity`), `TorService.updateKeyAndRegister(keys.privateKeyB64)`
is called — if `_torState.value == READY`, this immediately
`triggerRegistration()`s again, this time with the persistent key, replacing
the ephemeral onion with the identity-derived one.

---

## 10. Data Model (Room, version 19)

| Entity / Table | Primary Key | Notable Fields | Indices |
|---|---|---|---|
| `feed_sources` | `id` | `url` (unique), `title`, `feedType`, `category`, `lastFetchedAt`, `unreadCount`, `isActive`, `addedDuringOnboarding`, `channelCreatedAt` | unique on `url` |
| `feed_items` | `id` | `sourceId`, `title`, `url`, `excerpt`, `thumbnailUrl`, `publishedAt`, `isRead`, `isSaved`, `fullContent`, `mediaUrl`, `mediaType`, `apiSource`, `channelCreatedAt` | on `sourceId` |
| `peers` | `publicKeyB64` | `handle`, `tripcode`, `onionAddress`, `encPublicKeyB64`, `isTrusted`, `lastSeenAt`, `customFolder`, `isTemporary`, `isDiscoverable`, `isCreator`, `fundMeLink`, `bio`, `relationship` (`PeerRelationship`: `NONE`/`OUTGOING_PENDING`/`INCOMING_PENDING`/`ACCEPTED`/`BLOCKED`), `pendingNonce`, `pendingEncKey`, `verifiedFingerprint` | — |
| `media_owner` | (`mediaId`, `ownerType`, `ownerId`) | `ownerType` `POST`/`COMMENT`/`DM`/`GROUP`; `ownerId` post id / comment id / counterparty key / group id; `privacy` (`public`/`friends`/`private`/`group`); `authorPub`; `accessKey`?; `sha256`?; `createdAt` | on `mediaId` |
| `mesh_posts` | `id` | `authorPublicKeyB64`, `authorHandle`, `authorTripcode`, `content`, `timestamp`, `signature`, `mediaUrl`, `mediaType`, `gossipCount`, `privacy`, `thumbnailB64`, `clearnetUrl`, `clearnetTitle`, `clearnetThumbnailUrl`, `clearnetMediaType`, `mediaSize`, `deletionBroadcasts` | — |
| `chat_messages` | `id` | `chatWithPeerPub`, `senderPub`, `ciphertext`, `nonce`, `timestamp`, `isRead`, `mediaId`, `mediaType` | on `chatWithPeerPub`, on `timestamp` |
| `mesh_comments` | `id` | `postId`, `authorPublicKeyB64`, `authorHandle`, `content`, `timestamp`, `signature`, `parentCommentId`, `mediaId`, `mediaType` | on `postId` |
| `mesh_reactions` | `id` (format `"${postId}_${authorPubKey}_${reactionType}"`) | `postId`, `authorPublicKeyB64`, `reactionType`, `timestamp`, `signature` | — |
| `mesh_votes` | `id` (format `"${postId}_${authorPubKey}_${voteType}"`) | `postId`, `authorPublicKeyB64`, `voteType`, `timestamp`, `signature` | Separates upvotes/downvotes from emoji reactions |
| `comment_votes` | `id` (format `"${commentId}_${authorPubKey}_${voteType}"`) | `commentId`, `authorPublicKeyB64`, `voteType`, `timestamp`, `signature` | Votes scoped to comments |
| `viewed_history` | `id` (auto-gen) | `itemId`, `itemType`, `viewedAt` | `itemId` |
| `swipe_tracker` | `itemId` | `swipeCount`, `lastSwipedAt` | — |
| `app_settings` | `key` | `value` (string, often JSON) | — |

`app_settings` is the catch-all KV store for: identity public data
(`local_*`), onboarding/session flags, `media_settings` (JSON),
`mesh_filter_settings` (JSON — see §4.6), per-category
keyword lists (`keywords_<Category>`), `selected_categories`,
`selected_music_genres`, `selected_video_genres`, `negative_keywords`,
`pending_dm_outbox` / `pending_dm_outbox_meta` (§19.2),
`group_admin_sync_ts_<groupId>` (last applied admin `GROUP_SYNC`, replay guard),
`language_preference`, `creator_keywords`, `banned_channels` (comma-separated blacklist),
`channel_cutoff_enabled`, `channel_cutoff_year`, `channel_cutoff_month`,
`enable_aggregator`, `user_profile` (JSON), `dm_all_tab_hidden` (`"true"`/`"false"`).

**Peer trust invariant (review D01, 2026-10-07).** `relationship` is the only
source of truth. `PeerDao.insertPeer` is the only write path and stores
`Peer.withNormalizedTrust()`, so `isTrusted == (relationship == ACCEPTED)` on
every row (`insertPeerRow` is the raw REPLACE). `Peer.isFriend` (`ACCEPTED &&
!isTemporary`) is the friends-only rule used by sync and the gossip filters.
Presence changes go through `updatePresence` / `markOffline` /
`setDiscoverableFlag`, never a whole-row re-insert. Related `app_settings`
keys: `requested_identity_<pub>` (identity a pending requester addressed),
`contact_identity_<pub>` (bound only on accept), `declined_request_<pub>`
(nonce of a request the user declined).

Database migrations (`MIGRATION_1_2` through `MIGRATION_18_19`) safely preserve data across schema updates. `MIGRATION_15_16` added `group_chats.revision`; `MIGRATION_16_17` added `peers.relationship`, `pendingNonce`, `pendingEncKey`; `MIGRATION_17_18` added `chat_messages.isLegacy` and `deliveryStatus`; `MIGRATION_18_19` added `peers.verifiedFingerprint` and the `media_owner` table (back-filled from all existing attachments), forced burnable-identity contacts to `isTemporary = 1` and re-derived `isTrusted` from `relationship` (`Migration18To19Test`). `MIGRATION_12_13` introduced `pending_group_messages` and Keystore message encryption, `MIGRATION_13_14` re-encrypted legacy group messages with mandatory AAD binding (`$groupId|$msgId`), and `MIGRATION_14_15` added `bannedMembersJson` to `group_chats` for decentralized group moderation.

---

## 11. Background Work

- **`NoSlopForegroundService`** (`mesh/NoSlopForegroundService.kt`): an Android 8+ compliant Foreground Service bound to `TorService`. It posts an ongoing "Mesh Sync" notification to prevent the OS from aggressively killing the Tor daemon and mesh networking listeners when the app goes into the background. Its content intent uses `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_SINGLE_TOP`, so returning through the notification reaches the running activity rather than recreating the task (§16.33).
- **`FeedSyncWorker`** (`feeds/FeedSyncWorker.kt`): a `CoroutineWorker`
  registered via `WorkManager` as a `PeriodicWorkRequest` with a **15-minute**
  interval, constrained to `NetworkType.CONNECTED`. Calls
  `repository.refreshFeeds()`, then `pruneFeedItemsIfDue()` (§7.6).
- Mesh listener (`MeshTransport.startListening()`) and
  `MediaProxyService.start()` are started once from `NoSlopApp.onCreate()` as
  application-lifetime singletons (milestone 17 — previously these were
  re-initialized per-repository-instance, causing port-rebind exceptions when
  `FeedSyncWorker` spun up a new repository in the background).

---

## 12. Build Configuration

| Setting | Value |
|---|---|
| `applicationId` | `com.noslop.app` (`github` flavor) / `com.noslop.me.app` (`play` flavor) |
| `compileSdk` / `targetSdk` | 37.1 (`release(37) { minorApiLevel = 1 }`, required by `tor-android` 0.4.9.13+) / 36 |
| `minSdk` | 24 (`app/build.gradle.kts`) — matches [BUILD.md](BUILD.md), which previously stated 26; that doc has been corrected to 24. |
| `versionCode` / `versionName` | 90 / `0.8.10-alpha` |
| ABIs | `armeabi-v7a, arm64-v8a, x86, x86_64` (`useLegacyPackaging = true` for jniLibs — required by `tor-android`) |
| Java/Kotlin target | 11 |
| Compose | enabled, via Compose BOM |
| Signing | `release` build type reads `NOSLOP_STORE_FILE`/`NOSLOP_STORE_PASSWORD`/`NOSLOP_KEY_ALIAS`/`NOSLOP_KEY_PASSWORD` Gradle properties; `debug` uses the default debug keystore |
| ProGuard | `release` has `isMinifyEnabled = true`, `isShrinkResources = true` (R8 full mode). Rules in `app/proguard-rules.pro`: `tor-android`; Bouncy Castle **provider packages only** (`org.bouncycastle.jce.provider.**`, `org.bouncycastle.jcajce.provider.**`, `org.bouncycastle.pqc.jcajce.provider.**`, plus `-dontwarn org.bouncycastle.**`; round E5 — the app calls the lightweight API directly, so R8 keeps what it uses, and nothing asks the provider for an algorithm by name); Gson's `TypeToken` rules (E2b; app code uses no `TypeToken`); Room, mesh packets and settings models. Unit tests run the unshrunk debug build, so check a release build with [BUILD.md §8](BUILD.md#8-releasing-an-update) after any rule or dependency change. `ReleaseBuildRulesE5Test` fails if the Bouncy Castle keep-all rule returns. |

### Key Dependencies

- **Tor**: `info.guardianproject:tor-android:0.4.9.14` (jtorctl and netcipher
  were removed, C24; control goes through `TorControlChannel`, §17.1)
- **Crypto**: `org.bouncycastle:bcprov-jdk15to18:1.78.1` (Lazysodium and JNA were removed, C13)
- **Networking**: `okhttp` 4.12.0 from `gradle/libs.versions.toml`,
  `gson:2.10.1` (`okhttp-dnsoverhttps` and `logging-interceptor` were removed
  on 2026-12-08/09, §16.79)
- **Media**: `androidx.media3` **1.11.1** (`exoplayer`, `transformer`,
  `effect`, `exoplayer-hls`, `exoplayer-dash`, `ui`, `datasource-okhttp`; all
  seven on one version, round E5). Since 1.4 the player calls the
  `LoadControl` methods that take a `PlayerId` / `Parameters`, and the old
  ones throw by default, so `AdaptiveTorLoadControl` (`ui/PreloadManager.kt`)
  implements the ten methods `DefaultLoadControl` does (`onPrepared`,
  `onTracksSelected`, `onStopped`, `onReleased`, `getAllocator`,
  `getBackBufferDurationUs`, `retainBackBufferFromKeyframe`,
  `shouldContinueLoading`, `shouldStartPlayback`, `shouldContinuePreloading`):
  lifecycle calls go to both inner controls (preload and on-screen),
  decisions to the active one. A player built on screen keeps 60 s of back
  buffer and a preload keeps none. A claimed warm player stays at none, because
  ExoPlayer reads both back-buffer settings once, when the player is built.
  Media3 1.9+ needs API 23; minSdk is 24. Tested (unit: `AdaptiveTorLoadControlE5Test`, `ReleaseBuildRulesE5Test`).
- **Security**: `androidx.security.crypto` (alpha, per `libs.versions.toml`)
- **Persistence**: Room (`runtime`, `ktx`, `ksp` compiler)
- **QR**: `zxing:core` 3.5.3 (ML Kit removed, C12; its unused version-catalog entries went 2026-12-04, §16.74)
- **Camera**: `androidx.camera.*` (`core`, `camera2`, `lifecycle`, `view`)
- **Background**: `androidx.work.runtime.ktx`
- **Testing**: JUnit, MockK, `kotlinx-coroutines-test`, Robolectric

### Permissions (`AndroidManifest.xml`)

`INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS` (API 33+; asked for
at run time since 2026-11-11, §16.39), `CAMERA` (optional feature, for QR scanning),
`RECEIVE_BOOT_COMPLETED` (WorkManager rescheduling), `FOREGROUND_SERVICE` and
`FOREGROUND_SERVICE_DATA_SYNC` (required for `NoSlopForegroundService`, see
§11). `android:allowBackup="false"` and `android:dataExtractionRules`
(`res/xml/data_extraction_rules.xml`, which excludes every domain from both
`cloud-backup` and `device-transfer`) — neither Android's cloud backup nor its
phone-to-phone transfer copies anything of NoSlop's (`NOSLOP_NO_DEVICE_TRANSFER_V1`,
§16.79). Moving to a new phone uses the app's own encrypted export. Two services are declared, both
non-exported: `org.torproject.jni.TorService` and
`.mesh.NoSlopForegroundService` (`foregroundServiceType="dataSync"`). A
custom `network_security_config.xml` is referenced for strict TLS with
whitelisted cleartext exceptions (milestone 8).

---

## 13. Future Architecture: HUBs / HAI-Net Hub Client

> **Current state.** The Home HUB is [HAI-Net](https://github.com/DeveLooped-INC/hai) (crate `hainet-noslop`, its `docs/NOSLOP_HUB.md`). What is built and how the app talks to it: §16.40 (build switch; the GitHub APK includes it), §16.58–§16.66 and §16.70–§16.73. The text below is the original plan and is partly out of date.

While NoSlop currently operates as a standalone, self-contained node running its own embedded Tor daemon, future iterations of the HAI-Net ecosystem conceptualize a "Local Hub" mesh (e.g., desktops or NAS devices acting as always-on master nodes).

In this architecture, NoSlop serves as a `SLAVE_FRONTEND` client to a user's **HUB**. This Home HUB acts as the primary sovereign backup for the user's mesh Identity, encrypted data, and media library. Instead of maintaining a full local mesh stack and embedded Tor daemon on mobile, the app connects directly to the user's remote HUB via a private, authenticated onion address. This model aligns with gChat's dual hidden service architecture and is the planned avenue for long-term scalability and data persistence. The concrete, phased implementation plan for this transition lives in [HUB_INTEGRATION_PLAN.md](archived/HUB_INTEGRATION_PLAN.md); Phases 1 and 2 (Headless Deployment, Authentication, and Active-Passive Tor Routing) are fully implemented:
- **Active-Passive Identity**: NoSlop dynamically disables its local Tor hidden service when a Hub is linked, falling back to treating its embedded Tor daemon purely as an outbound SOCKS5 proxy to reach the Hub's persistent `.onion` API endpoint (`invokeHubApi`).
- **Intelligent Edge Relay**: The Hub is *not* a dumb buffer. NoSlop periodically pushes its Contacts list to the Hub (`sync_push_peers`). The Hub listens on Port 9999, runs incoming traffic through its native `GossipEngine` and `TrustFirewall` (dropping spam and expired TTLs at the edge), and holds only valid packets in memory for the mobile app to securely poll (`sync_pull_packets`).
- **Phase 3 (Active)**: SQLite persistence is now active on the Hub (`social.db`). NoSlop performs bi-directional sync, pushing live mesh packets and pulling historical DMs, Posts, and Contacts down to the mobile client on connect. The mobile app automatically injects an `Admin AI` peer contact mapped to the Hub's node ID, allowing seamless E2EE interaction with the Hub's persona agent.

---

## 14. Known Discrepancies Between Documentation and Code

(Cross-referenced in more detail in [GAP_ANALYSIS.md](archived/GAP_ANALYSIS.md).)

Several discrepancies previously tracked here have since been **resolved in
the code or in the relevant doc** — kept below, struck through, so the fix
is traceable rather than silently disappearing:

1. ~~README's "End-to-end encrypted DMs" prose says AES-256-GCM; Tech Stack
   table says ChaCha20-Poly1305.~~ **Fixed** — the README prose now also says
   ChaCha20-Poly1305; both sections agree.
2. ~~`CryptoService.kt`'s class KDoc says DM crypto is "ECDH (P-256) ... ->
   SHA-256 -> AES-256-GCM".~~ **Fixed** — the KDoc now correctly reads
   "X25519 key agreement -> SHA3-256 -> ChaCha20-Poly1305", matching §3.5.
3. `docs/archived/PROJECT_STATUS_HISTORY.md` milestone 14 describes MeshTransport retries as
   "up to 3 times with 2s/4s backoff"; the code implements 5 attempts with
   `attempt*3000ms` backoff (see §4.1). **Still open** — the history file's
   milestone log is a historical record of what shipped *at the time* and
   isn't being retroactively edited; §4.1 above is the authoritative current
   description.
4. ~~`docs/archived/ANALYSiS.md` item 6 states `CookieAuthentication 0`;
   `TorService.writeTorrc` writes `CookieAuthentication 1`, while
   `registerHiddenService` authenticates with a bare `AUTHENTICATE\r\n` (no
   cookie).~~ **Resolved 2026-09-02** — the torrc did write
   `CookieAuthentication 0`, and the bare `AUTHENTICATE` matched it, which is
   why control worked and why any app on the device could also use it. All
   control access now goes through `TorControlChannel`; see §17.1. Empty
   authentication is retained deliberately, with socket file permissions as the
   access control.
5. ~~`docs/BUILD.md` states `minSdk = 26`; `app/build.gradle.kts` sets
   `minSdk = 24`.~~ **Fixed** — BUILD.md now states 24.
6. ~~`docs/PACKET_SCHEMA.md`'s `POST` field table omits
   `clearnet_thumbnail_url`.~~ **Fixed** — PACKET_SCHEMA.md now includes it
   (and `author_avatar_b64`, which was also missing).
7. README's "Implemented" callout under Clearnet-to-Mesh Broadcasts now
   correctly states that the `REACTION`/anchor-ID pipeline is live — this
   item, previously flagged as the README being out of date, **is fixed**.
8. ~~The `okhttp` (4.10.0) vs `okhttp-dnsoverhttps` (4.12.0) version
   mismatch noted in §12.~~ **Fixed 2026-09-02** — the catalog is aligned on
   4.12.0 and `okhttp-dnsoverhttps` is declared there rather than hardcoded.
9. The `mvp/` tree is not in `settings.gradle.kts` and does not build. README
   previously called it the canonical codebase; that claim is corrected, but
   the directory is still 2.8MB of dead weight in the repo. **Open.**
9. ~~This document's §2 package-layout table and architecture diagram listed
   `NoSlopDatabase.kt` as Room "version 16" / "version 20" in two places,
   while §10 and the header correctly said v5.~~ **Fixed** — both now read
   v5, matching `@Database(version = 5, ...)`.
10. ~~§4.4's dispatch table and §5.2's payload-type table described an
    earlier ~11-handler, single-file version of `MeshPacketHandler` and were
    marked "Superseded" pointing elsewhere for current info, while
    `docs/PACKET_SCHEMA.md` separately duplicated a partial (8-type) field
    catalog.~~ **Fixed** — `docs/PACKET_SCHEMA.md` has been merged into
    `WIRE_PROTOCOL_REFERENCE.md` (now the single complete catalog, 24 types),
    and §4.4/§5.2 here were rewritten as short pointers to it instead of
    maintaining a second, drifting copy. The merge also corrected several
    factual errors carried by both old docs: the `IDENTITY_UPDATE` signed
    string uses the payload's actual `handle` field, not `displayName`;
    `EDIT_POST`/`DELETE_POST` signed strings include `authorId`, which both
    docs previously omitted; `ANNOUNCE_PEER`'s signed string
    (`authorId|timestamp`) is directly resolvable from `MeshSocialRepository`
    and isn't actually "unconfirmed" as previously written; and the presence
    heartbeat *does* actively flip `Peer.isOnline = false` on a 3-minute
    timeout sweep, contrary to a prior claim that Room was never written back
    to on timeout.
11. ~~GAP_ANALYSIS.md §6 stated relay nodes have no zero-copy chunk
    forwarding.~~ Chunk forwarding was later implemented and then **removed
    in Round B** (D03): media is now point-to-point only. See
    [WIRE_PROTOCOL_REFERENCE.md §6.2](WIRE_PROTOCOL_REFERENCE.md#62-chunk-forwarding--removed-round-b).
12. ~~`GossipService.broadcast` discards the return value of `pushPacketToHub`
    and has no direct-Tor fallback.~~ **Fixed** — `GossipService.broadcast`
    checks `pushed` from `pushPacketToHub` and explicitly logs a warning and
    falls through to the direct Tor peer broadcast loop if the Hub is offline
    or unreachable.

---

## 15. Privacy & Security Architecture & Implemented Hardening Measures

An architectural audit of the legacy Android app codebase (`app/`) evaluated the privacy and security guarantees of key components, resulting in comprehensive security hardening implementations across the framework:

### 15.1 Optional Cloudflare Worker API Proxy (`proxy/`)
- **Purpose**: When a proxy URL and secret are set, API clients (`YouTubeInternalClient` search, `JamendoApiClient`) send search requests to it, so API providers don't see a Tor exit. `ProxyAuth.isConfigured` needs both; official builds set neither and go direct (`NOSLOP_OPTIONAL_PROXY_V1`). The Worker's allow list, rate limits and key rotation are described in `proxy/README.md`. The owner's own Worker (`yt-proxy.megadreamland.workers.dev`) was deleted on 2026-11-11.
- **Dynamic HMAC Request Signing**: Standard requests generate dynamic HTTP headers `X-Proxy-Timestamp` and `X-Proxy-Signature` (`HMAC-SHA256(timestamp:payload, PROXY_SECRET)`), eliminating reliance on raw static secrets.
- **Tor Circuit Cycling & Fallbacks**: If proxy requests return HTTP 403 or 429 rate limit responses over Tor, `YouTubeInternalClient` moves to a new circuit by bumping the video's stream nonce (§18.3). No process-wide `SIGNAL NEWNYM` is sent. When `useTorForClearnet = true`, all direct fallbacks strictly execute through `activeClearnetClient` (routed over Tor SOCKS5).
- **API Metadata vs. Media Stream Bytes**: Cloudflare Worker only proxies API JSON queries. Actual video/audio stream playback bytes (`googlevideo.com`, `jamendo.com`, `v.redd.it`) bypass `yt-proxy` and are fetched directly via `activeMediaClient` (`activeClearnetClient`).

### 15.2 OTA Update Check & Release Integrity Validation
- **Source (`NOSLOP_GITHUB_UPDATES_V1`)**: `UpdateChecker` reads `/repos/DeveLooped-INC/NoSlop/releases/latest` on the GitHub API and nothing else (the public repository since 0.8.3-alpha; 0.8.2-alpha and older read `gaborkukucska/NoSlop`). Only the `github` flavour runs it. The website is not consulted: it runs on a laptop behind a 5G link, and while it listed the APK, the release's file list was never read. Pure rules are in `UpdatePolicy`. Tests: `UpdatePolicyTest`.
- **One APK per build (`NOSLOP_FLAVOUR_UPDATES_V1`, 0.8.9-alpha)**: a release carries eight APKs, `NoSlop-<version>-<release|debug>[-HUB][-Clearnet].apk`, each with its `.sha256` (the owner's `release.sh`, `NOSLOP_FLAVOUR_NAMES_V1`). `UpdatePolicy.installed` is the app's own flavour (`flavourOf(BuildConfig.DEBUG, HubFeature.enabled, ClearnetFeature.enabled)`), and `chooseFiles` takes only the APK whose name ends in `-<flavour>.apk`, with the checksum named after it (or the release's only checksum); a release without that build offers no update, rather than another build's APK (a mesh-only app must not become a HUB + Clearnet one by updating; a debug app is another package with another key). A digest in the release notes is used only when the release has one APK. The update is saved as `NoSlop-<version>-<flavour>.apk`. Apps before 0.8.9-alpha take the first APK a release lists, and they are all the HUB + Clearnet release build, so `release.sh` creates the release with that APK alone and uploads the other seven after it; the certificate check refuses a debug APK in any case.
- **Rate limits**: unauthenticated API calls are limited per IP, which an exit shares with everyone on it. Each call therefore gets up to three tries (`GITHUB_ATTEMPTS`), each on its own isolated circuit, and a check runs at most once an hour (`MIN_CHECK_INTERVAL_MS`) unless a known update still has no checksum.
- **Fresh release and checksum on every download (`NOSLOP_FRESH_CHECKSUM_V1`)**: `UpdateManager.startDownload(context, info, destination)` ignores the `UpdateInfo` it is handed. It forces a new check (`checkForUpdate(force = true)`) and uses only the APK link and checksum that check returns. If the release or its checksum can't be read, the download is cancelled and the empty destination file is removed. A release replaced after the app read it, or a stale cached checksum, can't pair a good APK with the wrong digest. The release call, the checksum call and the APK download all send `CacheControl.FORCE_NETWORK`.
- **Save-as picker (`NOSLOP_SAVE_AS_PICKER_V1`, `ui/components/UpdateStarter.kt`)**: on Android 10+ the Start Update, Download Update and Download Again buttons call `rememberUpdateStarter()`, which opens the system `CreateDocument` picker and starts the download once a place is chosen. NoSlop writes bytes into the file the system created (`saveToDownloads(..., destination)`). Cancelling the picker cancels the update. **Why:** a file NoSlop creates itself through MediaStore is recorded as NoSlop's. NoSlop has no `REQUEST_INSTALL_PACKAGES` on purpose, so the system installer refused to open that APK from the Files app, silently. Moving or renaming it in Files made it open. Android 9 and older keep the app-folder path and start straight away.
- **Stale update notice (`NOSLOP_STALE_UPDATE_INFO_V1`)**: the cached "update available" result is used only while its version is still newer than `BuildConfig.VERSION_NAME`; otherwise it is cleared (`UpdateChecker.loadCachedState`, `checkForUpdate`). The ongoing notification (`NotificationHelper.cancelUpdateNotification`, id `UPDATE_NOTIFICATION_ID`) is cancelled on start when nothing is on offer, and by `UpdateCheckWorker` when a check finds nothing newer. Before this, an installed update left the banner and notification saying "you have 0.7.5" on 0.7.6 until the next check was due.
- **After the download (`NOSLOP_UPDATE_READY_V1`)**: `UpdateChecker.markSaved` records a `SavedUpdate` in `app_settings`, so it survives a restart. `UpdateReadyPrompt` sits beside `MainScreen`, stays until dismissed, and shows a green shield when `checksumVerified` is set. It replaces the old toast, and the Settings banner stops offering the same download as new. **Open Downloads** opens the system Downloads screen (`ACTION_VIEW_DOWNLOADS`), not the APK, because Android won't open its installer for an app without `REQUEST_INSTALL_PACKAGES`. The checksum is compared against the same GitHub release, so the shield shows the file arrived intact, not who published it.
- **Integrity Checks**: `UpdateManager.kt` verifies the full SHA-256 digest and the signing certificate of the downloaded APK in private cache. Only a verified file is copied to the public Download folder (`saveToDownloads`, `NOSLOP_SAVE_TO_DOWNLOADS_V1`), and the user installs it from there. The app no longer holds `REQUEST_INSTALL_PACKAGES`. Only the `github` flavour has the updater (`ENABLE_IN_APP_UPDATER`).
- **Network Path & Tor Routing**: `UpdateChecker.kt` and `UpdateManager.kt` use `HttpClientProvider.activeClearnetClient` (routed over Tor SOCKS5 when "Route Clearnet via Tor" is enabled, after waiting for Tor bootstrap).
- **User Toggle**: An "Automatic Update Checks" switch in Settings allows users to completely disable automatic update checking.

### 15.3 Identity Key Isolation & Fallback Storage Hardening
- **Primary Storage**: Private Ed25519 signing keys, X25519 encryption keys, and BIP39 mnemonics are stored in `EncryptedSharedPreferences` (AES-256-GCM encrypted, MasterKey in Android Keystore).
- **Hardened Fallback Storage**: On devices where Android Keystore fails (e.g. custom ROMs or broken OEM Keystore implementations), `IdentityRepository.kt` encrypts private key strings and mnemonics in memory with `AES-256-GCM` (`secureFallbackWrite` / `secureFallbackRead` using hardware-derived secret key) before writing to `noslop_identity_fallback` `SharedPreferences`.
- **Authenticated Backup Encryption**: since round E3 (2026-10-13) backups are written as `"NSG2"`: chunked AES-256-GCM under a per-archive HKDF-SHA256 key, encrypted as written and decrypted as read, so no plaintext copy reaches disk (§17.8). `"NSG1"` (whole-file GCM) and legacy `AES-256-CBC` archives still restore, CBC only after the user confirms.

### 15.4 Mesh Transport & Peer Failure Cooldown
- **Exponential Cooldown Backoff**: `GossipService.kt` puts a peer's onion in cooldown after 3 send failures, each within `PEER_FAILURE_WINDOW_MS` (5 min) of the previous one: 30 s, then 60 s, then 120 s maximum (`cooldownFor`, `PEER_MAX_COOLDOWN_MS`). Failures further apart never accumulate. A successful send, or any authenticated inbound packet from that peer (`processIncoming` → `recordSendSuccess` on the sender's stored onion), clears the cooldown. Only background presence is skipped during cooldown (§4.1). History: commits `679a5a1`/`fd958b9` had stretched the failure memory to 2 h and `4579860` removed the inbound clear, leaving peers cooled down for hours; restored 2026-10-07 (`PeerCooldownRestoreTest`). Tests inject time through `GossipService.clock`.
- **Non-Blocking Background Traffic**: `MeshTransport.kt` queues `ANNOUNCE_DISCOVERABLE` alongside `ANNOUNCE_PEER` as non-blocking background traffic, dropping queued background announcements when Tor circuit permits are full.

### 15.5 Strict Tor Isolation & Zero Clearnet Fallback Policy
- **Tor Guard Interceptor**: When `useTorForClearnet = true`, `HttpClientProvider.torClient` enforces a `torGuardInterceptor`. If `TorService.torState.value != TorState.READY` (Tor is disconnected/starting/failed), all outbound HTTP/HTTPS requests throw an immediate `IOException`, preventing any packet transmission or unproxied socket initialization when Tor is offline.
- **WebView Embed Prohibition**: When `useTorForClearnet = true`, `VideoPlayer.kt` strictly blocks `VideoSource.Embed` (WebView players for YouTube/Vimeo/Archive.org). Android system `WebView` bypasses OkHttp/SOCKS proxies, so embeds are converted to `VideoSource.Unavailable` to prevent direct IP leaks to content platforms.
- **Coil Image Loader Isolation**: All Coil `ImageLoader` instances (app-wide and custom GIF loaders in `ChatThreadScreen.kt` and `GroupChatThreadScreen.kt`) configure `.okHttpClient { HttpClientProvider.activeClearnetClient }`, ensuring thumbnail and image traffic follows Tor routing and strict Tor guard interceptors.
- **Verified Private LAN Guard**: In `NoSlopRepository.kt`, unproxied `rawClearnetClient` is strictly restricted to verified RFC1918 private IPv4 LAN addresses (`192.168.x.x`, `10.x.x.x`, `172.16-31.x.x`, `127.0.0.1`). Any attempt to connect to non-private WAN IP addresses via `rawClearnetClient` is rejected.

---

## 16. Video Playback Failure Modes

Video playback spans four layers — stream resolution, preloading, ExoPlayer,
and the poster overlay — and a fault in any of them surfaced identically to
the user: the slide sat on its thumbnail and never played. The notes below
record why, so the same symptom is not re-diagnosed from scratch.

### 16.1 Poster overlay occluded the error UI (`NOSLOP_FAILURE_VISIBILITY_V1`)

`VideoPlayer` composes its children into a single `Box`:

| Layer | zIndex | Drawn by |
|---|---|---|
| Player / error card | 0 (3 when failed) | `when (source)` branch |
| Poster thumbnail | 1 | `showThumbnail` block |
| "Finding stream" / "Buffering" spinner | 2 | `VideoLoadingOverlay` |

`showThumbnail` previously included `source is VideoSource.Unavailable`, and
`isVideoReady` is never set when playback fails. So on **every** failure path
the app composed a correct "Video unavailable" card with a working Retry
button at zIndex 0 and then painted the thumbnail over the top of it. The
card was reachable by touch but completely invisible.

Additionally, `ExoVideoPlayer` renders its own "Video unavailable / Retry
Playback" card one level deeper in the tree, where `zIndex` cannot outrank a
sibling of its parent.

Fixed by:
- hoisting hard playback failure into the parent via a new `onFailed` callback
  on `ExoVideoPlayer` (raised from a single `LaunchedEffect(hasError)`),
- lifting the `ExoVideoPlayer` subtree to `zIndex(3f)` once it has failed, and
  putting the `Unavailable` card at `zIndex(3f)` directly,
- keeping the poster as a dimmed backdrop (60% `PrimaryBlack` scrim) rather
  than an opaque cover, and
- suppressing the loading spinner once `hasFailed` is true, so it no longer
  spins for the full 45s `loadingTimedOut` window over a slide that is
  already known to be dead.

**Any future overlay added to this `Box` must declare a zIndex** or it will
land underneath the poster.

### 16.2 Un-decipherable signature ciphers (`NOSLOP_CIPHER_SANITY_V1`)

`YouTubeInternalClient.extractFormatStreamUrl()` parses `signatureCipher`
entries from the InnerTube player response. Those carry either:

- `sig` / `signature` — already plaintext, appendable as-is; or
- `s` — the **encrypted** signature, which must be transformed by the
  algorithm embedded in YouTube's player JavaScript before use.

The parser treated `s` as interchangeable with `sig`. The resulting URL is
syntactically perfect and returns **403 on the first byte-range request**.
Critically, this counted as a *successful* resolve: the slide received a
`VideoSource.Direct`, ExoPlayer failed, both `MAX_AUTO_RESOLVE_RETRIES` were
spent re-resolving the identical dead URL, and the slide gave up — never
reaching the next InnerTube client or the Invidious/Piped failover (removed
2026-12-09, §16.79), both of which returned pre-signed URLs.

Formats that only offer `s` are now skipped with a `YT_INTERNAL_API` warning,
so resolution falls through as designed. NoSlop does not, and should not,
execute YouTube's player JS to decipher these.

### 16.3 YouTube IFrame embed never started (`NOSLOP_EMBED_AUTOPLAY_V1`)

The embed's `onReady` handler was gated on `window.NoSlop_isVisible`, a
variable **nothing in the codebase ever assigns**. It was permanently
`undefined`, so:

1. `playVideo()` never ran (`playerVars.autoplay` is `0`),
2. `onStateChange` never reached `PLAYING`,
3. `NoSlopJS.onPlaying()` never fired,
4. `isVideoReady` stayed `false`, and the poster covered the player forever.

The autoplay decision is now injected as a Kotlin-interpolated JS literal
(`$shouldAutoplayEmbed`, from `currentIsVisible`), and `onPlaying()` fires as
soon as the player is *constructed* rather than only once it is playing — so
if autoplay is refused, the poster still lifts and the user can see and press
the embedded play button.

Note this path is unreachable while **Route Clearnet via Tor** is on: §15.5
converts every `VideoSource.Embed` to `Unavailable` to prevent the WebView
leaking the device IP. With Tor routing enabled, a YouTube video that cannot
be resolved to a direct stream is correctly surfaced as unavailable (and, per
§16.1, now visibly so).

### 16.4 The resolver must not sabotage the player

> **Superseded (2026-09-06).** The app no longer sends `SIGNAL NEWNYM`, and
> `TorService.requestNewCircuit` is gone. Each stream has its own SOCKS
> credentials and circuit (§18), and a resolve moves to another circuit by
> bumping its stream nonce, which disturbs nothing else. The constraint on
> concurrent resolves below still holds. This section stays as the record of why.

`SIGNAL NEWNYM` is process-wide. It discards **every** circuit, including
the one ExoPlayer is currently streaming through. A capture on 2026-08-31
showed eighteen rotations in sixty-three seconds, and every stalled video in
that window sat at a flat buffer for the whole of it.

The cause was unbounded concurrency meeting unbounded rotation:

- `PreloadManager` warms upcoming slides while `VideoPlayer` resolves the
  visible one, so `resolveStreamUrl` ran ~10 times at once,
- each call did up to `maxAttempts` (4) x `configs` (2) = 8 InnerTube player
  requests, and rotated the Tor circuit between attempts,
- ~80 near-simultaneous requests from a single API-proxy egress IP pushed
  YouTube from `OK` into blanket `LOGIN_REQUIRED`, which triggered *more*
  rotations.

Three constraints now hold, and **new callers must respect them**:

| Constraint | Where | Value |
|---|---|---|
| One rotation at a time, process-wide | `TorService.requestNewCircuit` | mutex, non-blocking `tryLock` |
| Minimum gap between rotations | `TorService.NEWNYM_MIN_INTERVAL_MS` | 60s |
| Concurrent InnerTube player resolves | `YouTubeInternalClient.playerResolveGate` | 3, of which preloads may hold 2 (§16.31) |

`requestNewCircuit()` returning `false` is a normal outcome, not an error: it
means "this route is what you have, try something else". Do not loop on it.

### 16.5 Geo-locked and IP-locked stream URLs (`NOSLOP_GEO_LOCK_V1`)

A resolved `googlevideo.com` URL carries the identity of whoever requested
it:

- `ip=<addr>` — the address the URL was signed for,
- `gcr=<cc>` — a country restriction, present when the requesting IP was in
  a region-restricted context.

NoSlop resolves through the API proxy (so YouTube does not see a Tor exit)
but fetches the media bytes directly over Tor. Those are different machines
in different countries, so a signed URL can be refused on fetch. In the
2026-08-31 capture the only hard 403 was also the only URL carrying `gcr`;
no URL without `gcr` was refused.

`resolveStreamUrl` now sets a `gcr`-bearing URL aside, tries the remaining
InnerTube clients (and then, until 2026-12-09, the Invidious/Piped failover) first, and only returns
the geo-locked URL if nothing else resolved. `describeStreamUrl` reports
`signedFor=` and `geoLock=` so a geo-lock 403 is distinguishable from an
expired URL in the log.

This is a structural consequence of the privacy design (§15.5) and cannot be
fixed by routing the media through the proxy — that would hand a third party
the user's full viewing history. Occasional geo-locked failures are the
correct trade.

### 16.6 Resume positions must reflect real playback (`NOSLOP_RESUME_POISON_V1`)

`ExoPlayer.currentPosition` returns the **pending seek target** while
buffering, and `duration` is `C.TIME_UNSET` until the media prepares. The
old `PlaybackPositionStore.save()` accepted both, so a slide that never
loaded repeatedly saved its own resume offset — and because the
near-the-end cleanup is guarded on `durationMs > 0`, an offset near the end
of a video could never be cleared either. `205swuI0JlY` was pinned at
891343ms of a 946-second video across every visit.

Two rules now:

- `save()` rejects anything with `durationMs <= 0` — no duration means the
  player never prepared, so there is no real progress to record.
- `ExoVideoPlayer` clears the stored position on hard failure when the media
  never prepared, so a retry starts from zero instead of seeking back into
  the byte range that was already failing.

### 16.7 Telling "no network" apart from "broken feature"

Before investigating any media failure, check whether *anything* is reaching
the network. The signature of a dead path is uniform failure across
destinations that share nothing but Tor:

- `.onion` mesh peers timing out (these use no exit node),
- `check.torproject.org` failing **both** the primary and fallback probes,
- unrelated clearnet hosts — RSS feeds, GitHub, archive.org — all timing out
  at the same interval.

When that pattern is present, no amount of stream-resolution work will help.
A 2026-08-31 capture showed exactly this while Tor reported `ON` and
"Circuits built": the SOCKS port accepted connections, but nothing those
circuits carried arrived.

Two changes make this state cheap and visible rather than a silent four-minute
hang:

| Change | Where | Effect |
|---|---|---|
| Connect timeout 60s → 20s | `HttpClientProvider.torClient` | failures surface in seconds, not minutes |
| Failed routing probe sets the status message | `TorService` | user is told, instead of watching "Preparing your feed…" |

`readTimeout` deliberately stays at 60s: media streaming over a slow circuit
needs it, and read time was never what was hanging. And note that the old
"60s for better mesh reliability" rationale was simply wrong —
`MeshTransport` opens raw SOCKS sockets and never touches `torClient`.

### 16.8 Resolve concurrency must be bounded at BOTH ends (`NOSLOP_RESOLVE_BUDGET_V1`)

`playerResolveGate` exists to stop the LOGIN_REQUIRED storm described in
§16.4, and it is correct while the network works. Unbounded, it is actively
harmful when the network does not: with a 60s connect timeout, one resolve
held a permit for `maxAttempts` x `configs` x 60s ≈ four minutes, and every
later slide queued behind it showing nothing at all. Slides that would
previously have failed in parallel instead sat waiting.

Any future throttle on a user-visible path needs all three of these:

| Bound | Constant | Value |
|---|---|---|
| How long a caller waits for a slot | `RESOLVE_QUEUE_WAIT_MS` | 20s, then returns null |
| How long the work may hold the slot | `RESOLVE_BUDGET_MS` | 45s |
| How long one HTTP call may take | `playerClient` `callTimeout` | 20s |

`callTimeout` matters specifically: it is the only OkHttp timeout that bounds
a whole call, and unlike `withTimeout` it actually interrupts the blocking
socket rather than merely abandoning the coroutine while the thread stays
stuck.

A bounded refusal is a *better* outcome than a queue. Returning null makes
the slide show its error card and Retry button (§16.1); queueing makes it
show nothing.

### 16.9 Tor readiness must be proven, never assumed (`NOSLOP_BOOTSTRAP_TRUTH_V1`)

`org.torproject.jni.TorService` broadcasts `STATUS_ON` when the daemon
**process** is running. It carries no information about circuits.
`torStatusReceiver` used to treat it as proof, set `TorState.READY`, and log
"Tor is ON — Circuits built" — a claim the code had not earned. On
2026-08-31 that happened eleven seconds after launch, `torGuardInterceptor`
opened, feed sync dispatched ~40 concurrent requests into a Tor that was
still bootstrapping, and every one of them blocked on a SOCKS CONNECT until
the connect timeout. Onion peers failed alongside clearnet, which is correct
— they need working circuits too — and that uniformity is what made it look
like a dead device network.

The correct check already existed and had never run. `waitForBootstrap()`
began with:

    if (_torState.value == TorState.READY) return@withContext true

so once the broadcast flipped READY, the next poll short-circuited and
returned true without asking Tor anything. `"Tor bootstrap reached 100%"`
appears in none of the captures from that period for exactly that reason.

The rule now:

| Signal | Means | Promotes to |
|---|---|---|
| SOCKS port accepts TCP | a process is listening on localhost | `PROXY_READY` |
| `STATUS_ON` broadcast | daemon process is alive | `PROXY_READY` |
| `PROGRESS=100` from the control port | circuits are actually built | `READY` |
| `checkTorConnection()` succeeds | routing works end to end | `READY` |

Only the bottom two are proof. Nothing else may set `READY`, because `READY`
is what `torGuardInterceptor` and `isNetworkReady` gate every outbound
request on.

`waitForBootstrap` now logs each change in `PROGRESS=`, so a stalled
bootstrap is one obvious line rather than an absence of lines, and the last
phase seen is reported on timeout.

### 16.10 Two installed variants means two Tor daemons

The 2026-08-31 capture had both `com.noslop.app` (SOCKS 9050) and
`com.noslop.app.debug` (SOCKS 9052) running Tor daemons on the same handset,
competing for the same guards and network. The debug APK was also stale — it
logged `Promoting state to READY` on SOCKS-port-open alone (a string no
longer in the source) and threw
`java.net.Socket cannot be cast to javax.net.ssl.SSLSocket`, the
`PassthroughSSLSocket` fault removed in 38931d9.

When collecting logs, uninstall the variant not under test. Two daemons make
timing measurements meaningless and a stale one will contradict the source
you are reading.

The same lesson came back on 2026-11-17 with the Play flavor, which shared the
GitHub release ports; since 0.8.1-alpha every variant has its own (§16.54).

### 16.11 InnerTube client roster (`NOSLOP_INNERTUBE_CLIENTS_V1`)

`resolveStreamUrl` walks a list of InnerTube client identities until one
returns a playable response. Which identities are on that list is the single
biggest determinant of whether video works at all: a 2026-08-31 capture
resolved **zero** streams because both entries were being refused —
`LOGIN_REQUIRED` from ANDROID 4/4, `ERROR` from
TVHTML5_SIMPLY_EMBEDDED_PLAYER 4/4.

Ordered by attestation exposure, least-gated first:

| Client | PO token | Notes |
|---|---|---|
| `TVHTML5` | not required | Upstream's standard answer to "PO Token required". No `thirdParty` node — it is not the embedded variant. |
| `ANDROID_VR` | **format 18 only** | Fine because we only ask for itag 18/22. Requires a token for everything else. |
| `IOS` | not required | `osName` must be `iPhone`, not `iOS`. |
| `ANDROID` | **required** | Behind the gate now; succeeded repeatedly hours earlier. Demoted, not removed. |
| `TVHTML5_SIMPLY_EMBEDDED_PLAYER` | not required | Previous fallback, kept last. |

**Superseded on 2026-12-18 (§16.85):** the roster is now `VISIONOS` (with visitor data) and `TVHTML5`.
The table above is the 2026-08-31 roster, kept for its history.

Three things that are easy to get wrong here:

- **`LOGIN_REQUIRED` does not mean the Tor exit is blocked**, despite what the
  log line says. It is the attestation gate. A genuinely blocked exit shows up
  as HTTP errors or timeouts, not as a well-formed playability status.
- **`signatureTimestamp` is not a unix time.** It is a small counter near
  20,000 published inside YouTube's player JavaScript. The old code sent
  `(currentTimeMillis() / 1000) - 86400` — about 1.79 billion — which is very
  likely why TVHTML5 never once succeeded. NoSlop cannot compute the real
  value without executing player JS, so the field is omitted.
- **The `ANDROID_VR` exemption is tied to format 18.** Widening
  `extractUrlFromPlayerResponse`'s format preference silently invalidates it.

**These versions go stale, and that is expected.** yt-dlp's youtube extractor
is the ground truth: it has a community hitting it daily and patched an
August 2026 `android_vr` break within a day of it landing. When video fails
wholesale and §16.7 shows the network is fine, compare this roster against
theirs before investigating anything else. The fix is always to add a client
that is not yet gated, never to try harder against one that is.

A durable escape from the roster treadmill would be generating PO tokens
on-device (BotGuard in `androidx.javascriptengine`, which has no network
access of its own, so every HTTP call stays on OkHttp over Tor — unlike a
WebView, which would bypass it and leak the device IP, cf. §15.5). That
carries its own privacy cost: a PO token is bound to a session identifier, so
reusing one across Tor circuits links them together. Not implemented, and not
to be implemented without deciding that trade deliberately.

### 16.12 Only muxed sources are playable (`NOSLOP_MUXED_ONLY_V1`)

A YouTube player response offers streams in three places, and only two of
them are usable:

| Source | Contains | Usable |
|---|---|---|
| `formats` | video **and** audio in one stream (progressive) | yes |
| `hlsManifestUrl` | muxed, adaptive bitrate | yes — `media3-exoplayer-hls` is on the classpath |
| `adaptiveFormats` | video-only **or** audio-only, by definition | **no** |

`extractUrlFromPlayerResponse` used to end with an `adaptiveFormats` branch
returning `valid.first().first`. That is the highest-bitrate video-only track
with no audio at all. The branch was unreachable while ANDROID still returned
progressive formats; the round-5 roster change made it reachable, and it
immediately produced `itag=299` at **1806MB** with no sound. Every affected
slide sat at `bufPos=0` indefinitely.

Muxing two streams requires a demuxer NoSlop does not have (ExoPlayer's
`MergingMediaSource` could play a video-only and an audio-only address together,
but since December 2026 the clients that still list such addresses refuse them
without a PO token, §16.85). A client that
offers neither progressive formats nor HLS has not given us anything
playable, and the correct response is to report an unresolved stream so the
caller falls through to the next client (and, until 2026-12-09, to the
Invidious/Piped failover, which returned muxed URLs).

**`itag=18` is the format to expect.** Every working capture in this
project's history used it: 360p, muxed, small. If a `PLAYBACK_DIAG resolved
DIRECT` line shows itag 137, 248, 299, 303 or similar, something has
regressed here — those are DASH video tracks.

### 16.13 Stream size ceiling over Tor (`NOSLOP_TOR_SIZE_CEILING_V1`)

Progressive candidates over 250MB are rejected outright while
`useTorForClearnet` is on. Three relays deep, a 1.8GB file is not a slow
download but an impossible one, and accepting it burns the entire resolve
budget (§16.8) discovering that. The ceiling is checked against
`contentLength` from the player response, before the URL is ever handed to
ExoPlayer.

This is a safety net, not the primary defence — §16.12 is. It exists because
the primary defence had a gap for months without anyone noticing, and a size
sanity check would have caught it on its own.

### 16.14 The API proxy can be the thing being refused (`NOSLOP_PROXY_ATTESTATION_V1`)

The proxy exists so YouTube does not see a Tor exit IP. As of 2026-08-31 that
premise has inverted: one Cloudflare egress address serving every NoSlop user
is a **more** flagged IP than a fresh Tor exit, and YouTube answers it with
`LOGIN_REQUIRED`.

The 19:11 capture is unambiguous:

| | |
|---|---|
| Successful resolves before `Proxy returned 403 — bypassing it for 5m` | **0** |
| Successful resolves after it | **4** |

and every one of those four was `signedFor` a published Tor exit
(109.70.100.9, 176.65.148.3, 185.220.101.180, 45.66.35.27) — meaning the
request had gone direct. The app only found the working path by accident,
because an unrelated HTTP 403 happened to trip the bypass.

`notePlayerProxyBlocked` only fired on HTTP 403/429/400. `LOGIN_REQUIRED`
arrives as a successful **HTTP 200** carrying a `playabilityStatus`, so the
proxy could serve refusals forever without ever being marked bad. A proxied
`LOGIN_REQUIRED` now re-asks the same client directly over Tor within the
same iteration and marks the proxy degraded for subsequent videos.

Two consequences worth carrying forward:

- **This also relieves the worker's request ceiling.** Player calls that go
  direct do not consume the Cloudflare free tier at all.
- **The `gcr` geo-lock problem in §16.5 largely dissolves on the direct
  path**, because the IP that requested the URL and the IP fetching the bytes
  are then the same circuit rather than two different countries.

### 16.15 Rank clients by playable output, not by `OK`

Round 6 ranked the roster by how often each client returned
`playabilityStatus: OK`, and put IOS first on that basis. It was the wrong
metric. IOS answers `OK` and then offers *only* `adaptiveFormats`, which
§16.12 correctly refuses — so an IOS "success" produces nothing playable and
costs a round trip. Measured by playable muxed URLs, the same capture read:

| Client | Playable URLs |
|---|---|
| `ANDROID` | 3 |
| `TVHTML5` | 1 |
| `IOS` | 0 (OK, but adaptiveFormats only) |

**When re-ranking from a fresh capture, count `Resolved direct video stream
using X`.** Never count playability statuses — a client can pass that check
and still be useless.

### 16.16 The Tor exit lottery (`NOSLOP_EXIT_LOTTERY_V1`)

Resolve durations are bimodal, and that shape is the diagnosis. From the
2026-08-31 19:28 capture:

| Outcome | Durations |
|---|---|
| `DIRECT` | 520ms, 950ms, 1326ms, 3546ms, 3924ms, 3953ms, 4757ms, 5153ms, 5622ms, 8026ms |
| `UNAVAILABLE` | 30557ms, 34061ms, 40488ms, 41894ms, 49562ms, 55061ms, 56477ms, 60003ms, 64054ms |

Two clusters and nothing in between. There is no case of a later client
rescuing an earlier refusal: either the **first** client answers within
seconds, or all five are refused and the full budget is spent proving it.

That is a per-circuit condition, not a per-client or per-video one. All five
clients ask from the same Tor exit, so when YouTube has gated that exit they
all get `LOGIN_REQUIRED` together. Every successful resolve in that capture
was signed for one of a small set of exits.

**Practical rule:** if a capture shows a wide spread of resolve durations
with nothing in the middle, stop looking at client identities (§16.15) and
look at the exit. The client roster only explains failures that vary *by
client*.

Since 2026-11-03 one refusal from the first client is enough to move on for
the first six attempts, and `EXIT_BLOCKED_THRESHOLD` (4) applies after that
(§16.32). The capture above is why: a later client has never rescued a circuit.

### 16.17 Rotation is gated on live media, not on the clock (`NOSLOP_ADAPTIVE_ROTATION_V1`)

> **Superseded by §18.** This gate went with `SIGNAL NEWNYM`. Changing a
> resolve's circuit can't touch a stream now. `TorService.noteMediaProgress()`
> remains, but all it does is clear the Tor-blocked message once bytes arrive.

§16.4 rate-limited `requestNewCircuit()` to once per 60s after a rotation
storm destroyed the circuit a visible video was streaming on. That was right
about the danger and wrong to apply it unconditionally: a fresh exit is the
*only* remedy for §16.16, and the flat gate was blocking it.

The discriminator is whether bytes are moving, not how much time has passed:

| Condition | Minimum interval |
|---|---|
| Buffer advanced within the last 10s | 60s — protect the stream |
| Nothing streaming | 15s |

`VideoPlayer`'s sampler calls `TorService.noteMediaProgress()` whenever the
buffer advances. That call is deliberately just a timestamp write, since it
runs on every sample of every visible video.

**Anything else that streams over Tor for a sustained period should call
`noteMediaProgress()` too**, or a resolve elsewhere in the app may rotate the
circuit out from under it.

### 16.18 Rotation is shared, so its result is shared (`NOSLOP_COOPERATIVE_ROTATION_V1`)

> **Superseded by §18.** Circuits are per stream now, so there is nothing to
> share. Kept as a warning about any process-wide control signal.

`SIGNAL NEWNYM` is process-wide: a rotation by any caller moves **every**
subsequent connection onto new circuits. The rate limit in §16.4 and §16.17
therefore has a subtlety that cost a whole round to find.

Three concurrent resolves (the §16.8 gate allows 3) share one exit. When that
exit is gated they are all refused together and all request a rotation at the
same instant. One wins; the others are refused by the interval check. Round 8
had callers read that refusal as "the route did not change" and give up —
but their sibling had just moved them onto a brand new exit a fraction of a
second earlier. They were discarding exactly the retry that would have
worked, which is why round-8 successes took 15-26s where round-7 successes
took under a second.

**`requestNewCircuit()` answers "are you on a fresh circuit?", not "did you
perform the rotation?"** Within `CIRCUIT_CONSIDERED_FRESH_MS` (30s) of any
rotation, and with nothing streaming, it returns `true` without issuing a
second NEWNYM. Callers should keep treating `true` as "conditions changed,
retrying is worthwhile".

This does not weaken §16.17: while media is streaming the answer is still a
flat `false`, because the caller genuinely must not get a new circuit then.

### 16.19 Resolve failures auto-retry once (`NOSLOP_AUTO_RETRY_UNAVAILABLE_V1`)

`retryTrigger` historically advanced only on ExoPlayer *playback* errors, so
a slide that failed to **resolve** parked on the Retry button and waited for
a tap. Field reports were that tapping it usually works — which is the app
asking the user to do by hand what it should do itself, and is explained
entirely by §16.16: the first resolve lost the exit lottery, and by the time
a human reacts the circuit has moved on.

`VideoPlayer` now performs one automatic re-resolve ~2.5s after an
`Unavailable`. The delay is deliberate: long enough for a sibling resolve's
rotation to land, short enough that the slide is usually still on screen.
Exactly one attempt — if it fails again the exit is not the problem and the
button is the honest answer.

### 16.20 Retrying only helps if something changed

> **The rule below still holds, the mechanism has moved.** A resolve now
> changes route by bumping its stream nonce (§18.3, §16.32). The Invidious
> failover is gone (2026-12-09, §16.79): the public instances it raced were dead.

`requestNewCircuit()` is rate limited (§16.4) and returns `false` when it
refuses. Retrying a YouTube resolve after a refused rotation re-asks the
**same exit** and gets the identical answer — roughly 20s of guaranteed
failure per video, spent holding a resolve permit that other slides are
queued behind. `resolveStreamUrl` now checks the return value and goes
straight to the Invidious/Piped failover when the route did not change.

The general rule for this codebase: **before spending a retry, establish that
some input to the operation is different from last time.** Same URL, same
exit, same client identity means the same result.

### 16.21 Long-Stream Playback Stabilization & Continuous Mid-Stream Stall Recovery (`NOSLOP_LONG_STREAM_STALL_V1`)

Longer videos (exceeding 3–5 minutes) experienced stream breakdown over Tor, entering an endless cycle where the video would buffer for 40–50s, play for 2s, and buffer again, eventually failing with `code=2004 (Source error)`:

1. **Rebuffer Threshold Undersizing**: `DefaultLoadControl` configured `bufferForPlaybackAfterRebufferMs = 2000` (2s). Once buffer ran dry, ExoPlayer resumed playback as soon as only 2s of media was buffered. Over high-latency Tor circuits, playing 2s consumed the buffer faster than the incoming connection could supply it, re-triggering `STATE_BUFFERING` immediately. Raised to `8000` (8s) in both `VideoPlayer.kt` and `PreloadManager.kt`.
2. **Diagnostic Monitor Early Exit**: The buffer progress sampler in `VideoPlayer.kt` included `if (p.playbackState == STATE_READY && p.isPlaying) return@LaunchedEffect`. As a result, the monitor terminated as soon as playback commenced at minute 0 and never ran during mid-playback stalls, leaving the player hung until OkHttp's 60s read timeout timed out. Removing the early return keeps the monitor active for the full duration of playback.
3. **Recovery Authorization (`canRetry`)**: `canRetry` was limited strictly to `retryTrigger < 2`. For a long video, any third reconnect was refused, showing "Video unavailable". `canRetry` now permits recovery if the video was already playing (`isVideoReady || resumePosition >= 8000L`), and resets `retryTrigger` to 0 after 15s of stable playback.
4. **Socket Keep-Alive**: `HttpClientProvider.getOrCreateIsolatedMediaClient` reduced `ConnectionPool` keepalive from 300s to 60s and `readTimeout` from 60s to 35s, preventing ExoPlayer from hanging on stale Tor sockets.

### 16.23 Audio Sourcing Repair, Internet Archive Resilience, Tor Buffer Stabilization & Wikimedia Search Parity (v0.6.1-alpha)

1. **Jamendo Search Parameter Fix**: Replaced invalid `namesearch` on `/v3.0/tracks/` with `search=` (or curated tag fallback `tags=pop+rock+electronic`), restoring live music tracks to the feed.
2. **Internet Archive Headless Verification**: Replaced flagged User-Agent with a standard browser User-Agent, capped query results to 10, and dropped redundant HTTP `HEAD` checks that exhausted Tor connection pools.
3. **Wikimedia Category Search Routing**: Swapped `fetchFeaturedPictures()` for `searchImages(query)` in `PublicApiService.kt` so user preferences and keywords determine image results instead of the bird-heavy Commons featured pictures category.
4. **Preload Eviction Unblocking & Rebuffer Cushion Tuning**:
   - `preWarm` explicitly clears `cancelledTasks.remove(rawUrl)`, preventing stale evictions from killing preloads for subsequent slides.
   - `TVHTML5` promoted to second config in `YouTubeInternalClient` and `EXIT_BLOCKED_THRESHOLD` raised to 3, resolving streams in 1–2s without excessive circuit hops.
   - Tuned `DefaultLoadControl` to `bufferForPlaybackMs = 2500` (2.5s) and `bufferForPlaybackAfterRebufferMs = 8000` (8s), completely stopping the 4s stutter rebuffer cycle over Tor.

### 16.24 Player Mount Lifecycle Decoupling & Tor Circuit Stall Escalation (`NOSLOP_PLAYER_MOUNT_KEY_V1`)

During long video streaming, a subtle recomposition bug caused playing videos to be torn down mid-stream:
1. **Player Mount Teardown on Stable Reset**: `onStablePlayback` resets `retryTrigger` to 0 after 16 seconds of continuous stable playback. Previously, `ExoVideoPlayer`'s `DisposableEffect(url, retryKey)` was keyed on `retryKey = retryTrigger`. When `retryTrigger` reset from 1 to 0, `DisposableEffect` invoked `onDispose()`, tearing down the actively playing `ExoPlayer` instance (`attempt 1`) and creating a brand new one. The new player sought to the active offset, attempted an unbuffered range request over Tor, and stalled. Solved by introducing `playerMountKey` which only increments on genuine `onRetry()` invocations, ensuring that resetting `retryTrigger` to 0 does not kill the player.
2. **Tor Circuit Escalation on Stalls**: When the 30s buffering stall detector triggers, calling `onRetry()` without modifying the SOCKS username reconnected to the exact same congested or throttled Tor circuit. `YouTubeInternalClient.advanceStreamNonce(videoId)` is now invoked on mid-stream stalls, guaranteeing the re-resolved URL and subsequent ExoPlayer media connection bind to a fresh Tor circuit and exit node.
3. **Continuous Buffer Window Tuning**: Tuned `DefaultLoadControl` to `minBufferMs = 45000` (45s), `maxBufferMs = 90000` (90s), and `bufferForPlaybackAfterRebufferMs = 4000` (4s) in both `VideoPlayer.kt` and `PreloadManager.kt`. This maintains an active download stream without creating large idle gaps that allow Tor SOCKS sockets to time out.

### 16.25 Preloader Bandwidth De-Contention, Snappy Startup Buffering & Dead Peer Tor De-Congestion (v0.6.1-alpha)

Videos previously struggled to preload and took a long time to buffer over Tor due to socket contention and oversized preload windows:
1. **Preloader Bandwidth Monopolization (`PreloadManager.kt`)**: `PreloadManager` previously used `minBufferMs = 45000` (45s) and `maxBufferMs = 90000` (90s). With `MAX_PRELOAD = 3`, up to three background ExoPlayer instances were downloading 45–90 seconds (20–40 MB each) simultaneously over Tor, choking the connection and starving the active on-screen video down to ~25% bandwidth. Sized down to `minBufferMs = 8000` (8s), `maxBufferMs = 15000` (15s), and `bufferForPlaybackMs = 1000` (1.0s). Background players now buffer only an 8–15s head cushion and immediately go idle, yielding 100% of Tor bandwidth to the active playing video.
2. **Startup Playback Cushion Halving (`VideoPlayer.kt`)**: Reduced active player `bufferForPlaybackMs` from 2500ms (2.5s) to 1200ms (1.2s), halving initial buffering delay, while maintaining `minBufferMs = 35000` and `maxBufferMs = 70000` to prevent memory pressure.
3. **Dead Peer Tor Socket Congestion Relief (`GossipService.kt`)**: Outbound connection attempts to dead hidden services (e.g. 238 consecutive failures to an offline peer) previously capped at a 2-minute backoff. Every 120s, multiple 12-second hanging sockets saturated Tor's SOCKS daemon (`Tor proxy not responding on 9050`). Extended exponential backoff cap to 30 minutes (`exponent.coerceAtMost(6)`, `1800_000L`), while preserving instant auto-unblock the second any packet arrives from that peer.
4. **Fast Circuit Escape on Blocked Exits (`YouTubeInternalClient.kt`)**: Lowered `EXIT_BLOCKED_THRESHOLD` from 3 to 2, escaping flagged exits after 2 client refusals (`ANDROID`, `TVHTML5`) rather than waiting through 3.

### 16.27 Clearnet Media Playback over Tor Stabilization, Transfer Listener Watchdog & Size Ceiling (v0.6.5-alpha)

Clearnet media playback over Tor was enhanced to eliminate stalling, false-alarm circuit resets, and socket congestion:
1. **Network Byte Arrival Watchdog (`VideoPlayer.kt`)**: Previously, the stall detector tracked `bufferedPosition`, which represents the decoded timeline position in milliseconds. During MP4 playback over Tor, ExoPlayer downloads container headers (`moov` atom) and initial chunks while `bufferedPosition` remains at `0L`. At 22s (`stalledSamples >= 11`), the watchdog falsely assumed the connection was dead, aborted the healthy stream, bumped the stream nonce, and restarted. Attached an `OkHttpDataSource` `TransferListener` that tracks actual byte delivery (`lastNetworkByteTimeMs`). While network bytes are transferring over Tor, `isAdvancing` remains true and `stalledSamples = 0`, completely stopping false stall aborts. Raised the continuous buffering threshold to 50s.
2. **250MB Tor Size Ceiling (`YouTubeInternalClient.kt`)**: Enforced `NOSLOP_TOR_SIZE_CEILING_V1` in `extractUrlFromPlayerResponse()`. Progressive formats with `contentLength > 250MB` (e.g. 1.4GB 12-hour video streams) are skipped over Tor, preventing impossible buffer downloads.
3. **Background Feed Sync Throttling (`FeedRepository.kt`)**: Paused Phase 2 and 3 background sync using an active while-loop while video playback or preloading is active (`while (PreloadManager.isVideoActive || PreloadManager.currentlyPlayingUrl != null) delay(2000L)`), stopping dozens of parallel API queries from choking Tor video buffers.
4. **Preloader Eviction Headroom & Main Thread Safety (`PreloadManager.kt`)**: Raised `MAX_PRELOAD` from 3 to 4, preventing the immediate next slide from being evicted when subsequent slides queue. Synchronized player release and map modifications on `Dispatchers.Main`.
5. **Tor Port 9050 Dummy Connect Fast-Path (`TorService.kt`)**: Fast-paths `waitForProxy()` when `TorState.READY` or `PROXY_READY`, eliminating thousands of dummy socket connects.
6. **Handshake Timeout & Outbox Cooldown Exemption (`MeshTransport.kt`, `MeshSocialRepository.kt`)**: Sized handshake connect timeout to 45s with 3 attempts for Tor v3 descriptor and rendezvous circuit establishment, and exempted handshakes from peer cooldown traps in the persistent outbox.
7. **Comment/Reaction Sync & Full UUID Notification Routing (`CommentPacketHandler.kt`, `ReactionPacketHandler.kt`, `UnifiedFeedTab.kt`, `MeshTransport.kt`)**: Added dual-mode verification for comments and reactions. Fixed UUID truncation and own-post exclusion in `UnifiedFeedTab.kt`, ensuring notification taps load the exact broadcast post and open its comments. Elevated sync packets to high priority and auto-synced comments upon opening the comments modal.
8. **Emulator ANR Elimination (`VideoPlayer.kt`, `PreloadManager.kt`)**: Removed `forceEnableMediaCodecAsynchronousQueueing()` to prevent software decoder deadlocks on Android emulators.

### 16.26 Startup Video Instant Handoff, CachedSource Staleness Fix & Tor Sync De-Contention (v0.6.2-alpha)

On app cold start, the first video frequently experienced a visible delay where the splash screen dismissed into an unbuffered video card showing "Finding stream" followed by "Buffering", stalling for 12 seconds, failing, and restarting:
1. **CachedSource Stream Nonce Invalidation Bug (`VideoPlayer.kt`)**: `stalenessReason()` previously invoked `extractYouTubeId(source.url)` on the resolved `googlevideo.com` CDN stream URL. Because CDN stream URLs carry parameters containing `v=` (such as `vprv=1` or `mv=m`), it extracted query noise, causing `YouTubeInternalClient.getStreamNonce()` to return 0. When evaluated against `streamNonce = 1`, it returned `"circuit stream nonce advanced (1 -> 0)"`, invalidating every fresh YouTube cache entry. When `VideoPlayer` mounted, it discarded `sourceCache`, displayed "Finding stream", re-resolved the video under a newly bumped nonce, and called `PreloadManager.claim()`. Because the URL had changed during the redundant re-resolve, `PreloadManager` discarded the preloaded player (`"URL changed since warm-up"`), forcing ExoPlayer to reconstruct from scratch and display "Buffering". Storing the authentic `videoId` on `CachedSource` and testing `streamNonce < currentNonce` resolved this cascade.
2. **Splash Screen Bootstrap & Buffer Synchronization (`MainActivity.kt`)**: `awaitNetworkReady` previously timed out after 4 seconds, whereas Tor requires ~5.5s for cold circuit bootstrap. This caused `awaitPlayerReady(3000L)` to start before Tor was ready, timing out prematurely at 7s (`result: false`) and revealing an unbuffered card. Sized `awaitNetworkReady` to 12s and `awaitPlayerReady` to 16s so initial preloading and first-frame buffer complete seamlessly behind the splash screen curtain.
3. **Cold-Start Feed Synchronization De-Contention (`NoSlopViewModel.kt`, `FeedRepository.kt`)**: On cold launch, `NoSlopViewModel.init` previously called `refreshFeeds()` the millisecond Tor reached `READY`, firing Phase 1 Ramp-Up (4 creator queries, trending requests, and RSS feeds). These parallel requests saturated Tor's local SOCKS daemon while Slide 1's ExoPlayer was attempting its HTTP Range request. Gated Phase 1 Ramp-Up to empty databases only (`!hasExistingItems`), and deferred cold-start feed synchronization in `init` by 12 seconds so 100% of Tor bandwidth is dedicated to Slide 1 playback.
4. **Tor Cold-Start Stall Watchdog Tuning (`VideoPlayer.kt`)**: The stall watchdog previously used `if (bufPos <= 0L) 4` (8 seconds) and `stalledSamples >= 6` (12 seconds) on Tor. Because SOCKS5 circuit allocation, TLS handshakes, and Range requests deep into video files (e.g. 627s resume position) take 12–15s on Tor networks, the watchdog aborted valid connections at 8s or 12.1s right as bytes were arriving. Raised the Tor stall threshold to 22s (11 samples) and continuous buffering threshold to 30s (15 samples), and reset `stalledSamples` whenever `delta > 0L`.

### 16.28 Diagnosing from logs

Capture unfiltered — `adb logcat -c && adb logcat -v time > noslop.log` — and
uninstall whichever build variant is not under test (§16.10). Filtering by
tag hides the Tor daemon's own bootstrap output, which §16.9 needs.

Then work down this list. **The order matters**: each step rules out a class
of cause, and skipping ahead is how three rounds of this session were spent
fixing the wrong layer.

| Step | Question | Where to look |
|---|---|---|
| 0 | Is it the UI and not the stream? | A swipe that stops part way is the main thread: `NoSlop/JANK` (§16.29) |
| 1 | Is anything reaching the network at all? | §16.7 — `.onion` peers *and* clearnet both timing out means no path; stop here |
| 2 | Did Tor actually finish bootstrapping? | `Tor bootstrap NN%` (§16.9). "Tor is ON" is not proof |
| 3 | Are resolves succeeding? | count `Resolved direct video stream using X` — **never** playability status (§16.15) |
| 4 | If not, is it the client or the exit? | wide spread of durations with nothing in the middle = exit lottery (§16.16). Failures that vary *by client* = roster (§16.11) |
| 5 | Is the proxy the thing being refused? | `signedFor=` on a resolved URL: a Cloudflare address that gets `LOGIN_REQUIRED` is §16.14 |
| 6 | Did we resolve something unplayable? | itag on `resolved DIRECT`. **18 is what you want.** 137/248/299/303 are DASH video-only (§16.12) |
| 7 | Resolved but not playing? | `PLAYBACK_DIAG sample` — `delta=0` with a flat `bufPos` means no bytes; rising `bufPos` with no `FIRST FRAME` means container or codec |
| 8 | Playing but out of sync? | `NoSlop/AV_SYNC`: compare `warm#N` with `fresh#N` (§16.34) |
| 9 | Playing, then stuttering? | a low `delta` and `state=BUFFERING` again and again is a slow circuit; check for `Recovering in place` (§16.35) |

Signals worth knowing by sight:

| Line | Means |
|---|---|
| `N clients refused on circuit ...` | exit lottery lost; the resolve moved to a new circuit (§16.16, §16.32) |
| `Exit refused ... — trying another circuit` | a country-style refusal that depends on the exit (§16.31) |
| `is unplayable over Tor`, `Treating it as unplayable` | the video is remembered as dead for 30 minutes (§16.31) |
| `Main thread blocked for Nms at: ...` | `JANK`: the stack shows what held the main thread (§16.29) |
| `Feed batch built off the main thread in Nms` | how long an append took; it no longer touches the swipe (§16.29) |
| `Claimed preloaded video: ... state= bufMs=` | a swipe landed on a warm player (§16.30) |
| `App left:`, `App returned:` | `VIDEO_AWAY`: player state on each trip away (§16.33) |
| `Recovering in place (app=...)`, `Swapped in a fresh stream at pos=` | keeping a player through a stall, away (§16.33) or on screen (§16.35) |
| `No swap needed` | the old stream recovered while a new one resolved (§16.35) |
| `No first frame 1500ms after the claim` | a warm player started without its picture (§16.34) |
| `Feed retention: N rows, removed ...` | the daily pruning run (§7.6) |
| `Auto-retrying unavailable resolve` | §16.19 doing what a user would otherwise have to tap |
| `Gave up waiting 20s for a resolve slot` | the §16.8 gate is too tight for current conditions |
| `offered only adaptiveFormats` | §16.12 correctly refusing a video-only stream |
| `Player response ... geoLock=` | §16.5 |

**Timing figures throughout §16 were captured on a ~0.1 Mbps uplink.** The
diagnoses do not depend on that — a gated exit refuses you identically on
fibre — but treat the durations as an upper bound, and be sceptical of any
conclusion that rests on absolute latency rather than on a ratio or a
pattern.

### 16.29 A swipe must not wait on the main thread (`NOSLOP_FEED_BUILD_OFF_MAIN_V1`, `NOSLOP_SMOOTH_TEARDOWN_V1`)

**Symptom:** the slide stopped part way up for seconds while its video kept
playing. Audio and video decode off the main thread, so the video carried on
while the pager, which is on the main thread, couldn't move.

**Cause 1, feed batches.** `beyondViewportPageCount = 2` composes pages near
the end of the list on the first frames of a swipe, and that fired
`loadMoreFeedItems`. The batch walked every stored row on the main thread:
3.2–3.9 s with 31,521 rows.

| Piece | Thread | Notes |
|---|---|---|
| `loadMoreFeedItems` | Main | Dispatches, and holds a request made during a build in `pendingAppendFilter` |
| `computeFeedBatch` | `Dispatchers.Default` for an append | Returns a `FeedBatchPlan`. **It must not change list state** |
| `applyFeedBatch` | Main | Publishes the plan |

An append is dropped if the mode, the search or `feedListGeneration` changed
while it was built, or if the list went empty. A list built from empty stays
synchronous, or the empty state would flash. History, Saved and Author stay
synchronous too (see Work Remaining in `PROJECT_STATUS.md`). A second build
runs only if the list didn't grow, or for a search.

What a background build reads is safe to read there: `@Volatile` on the caches,
`allFeeds`, `allMeshes`, `activeSearchQuery` and `currentFilterMode`, and
concurrent `sessionLoadedIds` and `allSearchResultItemIds`.

**An LRU smaller than a sequential scan has a 0% hit rate.** `ReactionAnchor`
is walked over every row, so `MAX_CACHED` must stay above the row count. It is
65,536, and `FeedRetention.MAX_UNREAD_ITEMS` keeps the table well under that.

**Cause 2, player teardown.** ExoPlayer blocks the main thread for up to 2 s to
detach a surface (`DEFAULT_DETACH_SURFACE_TIMEOUT_MS`) and up to 500 ms in
`release()`, while `stop()` doesn't block. So a slide leaving the screen goes
through three steps:

| Step | When | Constant |
|---|---|---|
| Pause | At once | |
| `player.stop()` | After 200 ms | `PLAYER_STOP_DELAY_MS` |
| Unmount | After 450 ms | `PLAYER_UNMOUNT_DELAY_MS` (`rememberHeldTrue`) |

`PreloadManager.retire` stops a player now and releases it 1.2 s later.

**`MainThreadStallMonitor`** (`debug/`, debug builds only since 2026-12-09,
§16.79) pings the main thread every 200 ms between `onStart` and `onStop`. After 600 ms of silence it logs `JANK` with the
main thread's stack, and logs again when it is free. Treat any `JANK` line as a
bug: it names the code that froze the app.

Tests: `FeedSmoothnessArchitectureTest`, `ReactionAnchorTest`, `PlaybackPolicyTest`.

### 16.30 Preload lookahead over Tor (`NOSLOP_PRELOAD_TARGETS_V1`, `NOSLOP_TOR_PRELOAD_BUDGET_V1`)

**Key the preload on what is wanted, not on a page number.** `selectPreloadTargets`
in `UnifiedFeedTab.kt` gives the current slide, the previous one and up to
`FORWARD_LIMIT` (3) slides ahead, looking `FORWARD_WINDOW` (10) slides on. The
effect is keyed on that value, so a list that changes under a still pager warms
the next slide. Keyed on the page, that slide stayed cold until the next swipe.

**Never wait for a slide to be ready.** Round 1 did, and one dead or slow slide
left everything behind it cold: "only 2 to 3 videos are preloaded". `warmInOrder`
gives each target a head start, then moves on whether it worked or not:

| Constant | Value | Meaning |
|---|---|---|
| `TOR_PRELOAD_HEAD_START_MS` | 6 s | Time a slide has before the next one starts |
| `TOR_PRELOAD_RETRY_DELAY_MS` | 2.5 s | Before a target that hasn't warmed is tried again |
| `MAX_PRELOAD` | 4 | Warm players held at once |

Other rules:

* `retainOnly` evicts what the settled slide no longer wants. It runs only after
  `hasRestoredInitialPosition` and with a non-empty list, because the first
  composition is empty and would evict the player warmed behind the splash screen.
* The current slide is in the keep set. Its preload may be half way through the
  resolve the slide is waiting for.
* Warm-ups wait up to 1.5 s while `isFeedScrolling`.
* `warm().join()` returns before a queued warm-up has run, so `warmInOrder` waits
  on `awaitWarmUpFinished`.

Tests: `PreloadTargetsTest`, `TorLookaheadTest`.

### 16.31 Dead slides (`NOSLOP_DEAD_SLIDES_V1`)

Some videos can't play over Tor at all: live broadcasts, age-gated or private
videos, and videos that no longer exist. Each one used to cost a full resolve,
then again on every pass.

`YouTubePlayability` sorts the answers:

| Function | Means | Action |
|---|---|---|
| `isAgeOrPrivate` | No exit will help | Unplayable |
| `isExitDependent` | "Not available in your country" is about the exit | Try another circuit, up to `MAX_EXIT_ROTATIONS` (2) |
| `isBroadcastingNow` | Live, no progressive stream | Unplayable |

Two more routes lead to unplayable. Clients answering `OK` with nothing playable
on `MAX_PASSES_WITHOUT_STREAM` (2) circuits means it is the video, not the exit.
So does `ERROR` from the first client on `MAX_ERROR_CIRCUITS` (2) circuits, once
the other clients have failed too.

**What happens to an unplayable video:**

* `unplayableUntil` remembers it for 30 minutes, up to 500 ids. It isn't permanent,
  since a premiere starts and a stream ends. Only preloads skip the request, so a
  tap on Retry always asks again.
* `PreloadManager.unplayableUrls` drops it from the Live Feed for the session.
  It never drops the settled slide (the pager must not jump) and never touches
  search, where the user asked for it.
* `invalidateAllOnRouteTransition` forgets all of this. What can't play over Tor
  may play on the new route.

**Preloads can't take every resolve slot.** `speculativeResolveGate` holds them to
two of the three `playerResolveGate` permits, so the slide on screen always has one.

Tests: `YouTubePlayabilityTest`.

### 16.32 Fast exit rotation (`NOSLOP_FAST_EXIT_ROTATION_V1`)

Round 2's capture had 40 circuits: 15 answered `OK` on the first client, 25 were
fully refused, and no later client rescued any of them. The whole app log had
131 circuits, and ANDROID won 54 of 54 resolves. Asking every client on a blocked
exit is wasted time, as §16.16 predicted.

* `winnerFirst` puts the client that last produced a stream first
  (`lastWinningClient`).
* `refusalsBeforeRotating` allows one refusal for the first
  `FAST_ROTATION_ATTEMPTS` (6) attempts, then `EXIT_BLOCKED_THRESHOLD` (4), in
  case the winning client itself broke.
* `maxAttempts` is 8 over Tor, since a circuit that fails on the first client
  costs about 3 s, not a full client walk.

Measured on device: three rotations at about 3.1 s each, resolved in 11.3 s.
Clean resolves took 1.8–2.6 s.

Tests: `YouTubePlayabilityTest`.

### 16.33 Playing while away (`NOSLOP_AWAY_RECOVERY_V1`)

**Compose recomposes after `ON_STOP`.** Since 2023 only `withFrameNanos` pauses,
and layout doesn't run. An early theory that composition froze in the background
was wrong: effects and the stall sampler keep running, which is why they could
do damage there.

Three things turned a healthy background video into "Finding stream" on return:

1. **False stalls.** READY with `playWhenReady` on and `isPlaying` off means
   playback is suppressed, usually by a short audio focus loss. A full buffer
   rightly downloads nothing, so the sampler called it a stall. `canCountAsStall`
   now requires a player that wants to play and has run out of media.
2. **The normal retry clears `source`,** which releases the player. Over Tor a
   re-resolve can take a minute, and a user coming back in that time met
   "Finding stream".
3. **The URL changed under a playing slide.** While an item is on screen it keeps
   the URL it started with (`NOSLOP_HELD_PLAYBACK_URL_V1`). A retry key is handled
   once (`NOSLOP_RETRY_ONCE_V1`).

**Recovery in place.** `recoverInPlace` keeps the player, re-resolves, and calls
`setMediaSource(src, resumeAtMs)` then `prepare()`. It began as the away path,
and since round 5 it runs on screen too (§16.35). `decideRecovery` decides:

| Decision | When |
|---|---|
| `NORMAL_RETRY` | On screen, and the video never played or the attempts are used up |
| `ALREADY_RUNNING` | A recovery is in progress |
| `START` | Away, or on screen after playing, with attempts left |
| `GIVE_UP` | Away, with `MAX_IN_PLACE_RECOVERIES` (3) used; a retry runs on return |

Attempts that find no stream wait `AWAY_RECOVERY_RETRY_DELAY_MS` (4 s).
`mediaClientFor` keeps a running player on the client its URL needs.

Other rules: `isVideoActive` is cleared on dispose only if `currentlyPlayingUrl`
is null, and `ERROR_CODE_TIMEOUT` from `StuckPlayerDetector` counts as recoverable.

**Reading a capture:** `VIDEO_AWAY App left:` and `App returned:` give
`state`, `playing`, `wants`, `suppressed` and `userPaused`, and the position
should move with the clock between them. The log can't show whether a return
used the notification.

Tests: `PlaybackPolicyTest`.

### 16.34 A warm player starts with its picture (`NOSLOP_WARM_START_SYNC_V1`, `NOSLOP_AV_SYNC_DIAG_V1`)

**Symptom:** many warm clearnet videos played with their sound out of sync.
Swiping away and back reloaded the slide, and it was then in sync.

**The cause isn't proven.** The two changes below shipped together, the owner
confirmed the result by watching, and no capture from that build has been read.
Media3 1.11.1 slaves video to the audio clock, and nothing in its renderer, sink
or clock code could leave a warm player's audio permanently off. So a device or
audio-route cause is possible. Don't remove either change without testing.

| | Player built for the slide | Warm player before round 4 |
|---|---|---|
| Surface | Present while it prepares | Attached at the claim |
| Sound starts | After READY, which needs a frame on the surface | As soon as the slide took it |
| Audio content type | `MOVIE` | `MUSIC` |

**The hold.** The first-frame wait from `c7d782c` set `playWhenReady = false` at
the claim, and `LaunchedEffect(isVisible, exoPlayer)` undid that at once.
`warmStartHeld` now covers that effect, and `onRenderedFirstFrame` ends it.
`holdsAudioForFirstFrame` decides at the claim:

| Claimed player | Hold |
|---|---|
| READY with a video track | Yes |
| BUFFERING | Yes, as its tracks may not be known. READY with no video ends it |
| READY with no video track | No |
| Failed, IDLE or ENDED | No |
| App in the background | No, there is no surface to draw on |

`WARM_FIRST_FRAME_WAIT_MS` (1.5 s) ends a hold if no frame comes, so a slide
can't stay silent. It should rarely fire, as a paused player does release its
first frame: for the first period `mayRenderStartOfStream` is true.

**The audio type.** A warm video gets `AUDIO_CONTENT_TYPE_MOVIE`. A URL ending
in an audio extension stays `MUSIC`, as `AudioPlayer` claims warm players too.
This has to be set when the player is built. `DefaultAudioSink` flushes when the
attributes change, so changing them at the claim would lose audio already written
to the `AudioTrack`.

`setAllowedVideoJoiningTimeMs(0)` matters here. A surface that arrives after a
player has started takes it back to BUFFERING, pausing the audio, until a frame
is out.

**If it comes back.** A seek to the current position acts as a soft re-sync:
`DefaultAudioSink.flush()` releases the `AudioTrack`, and the decoder flushes on
the real surface. It is built (`resyncForClaim`, and the clock-drift check in
`AvSyncDiagnostics`). Two gaps closed in 0.8.4-alpha:

* **Claimed while buffering** (`NOSLOP_WARM_RESYNC_AT_READY_V1`). A warm player
  swiped to while still BUFFERING got no seek at the claim. It now resyncs once
  at its first READY, if it is still within `FRESH_AUDIO_RESYNC_MAX_POSITION_MS`.
* **No back buffer** (`NOSLOP_WARM_BACK_BUFFER_V1`). ExoPlayer reads the back
  buffer once, when the player is built, and warm players are built as
  preloads, so they got 0 s. Every resync seek past the start and every
  double-tap rewind downloaded again over Tor. `AdaptiveTorLoadControl` now
  always answers with the foreground 60 s, kept from the keyframe.

**Reading a capture.** `AV_SYNC` lines start with `warm#N` or `fresh#N` and the
time since the slide took the player:

| Line | Means |
|---|---|
| `video decoder`, `audio decoder` | The decoder chosen. `c2.android` is software, a fallback when hardware runs out |
| `audio started, after first frame by Nms` | When sound really began. Negative means it led the picture |
| `sample ... clock=` | Position against real time, about 1.000 when healthy |
| `sample ... earlyMs=` | How early frames are against the audio clock. Steadily negative means the picture is behind |
| `playWhenReady=false reason=1` | The user tapped pause |

Samples run every 2 s, for up to 16 s, each time a slide becomes visible.

Tests: `PlaybackPolicyTest`, `FeedSmoothnessArchitectureTest`.

### 16.35 Recovery in place on screen (`NOSLOP_ONSCREEN_RECOVERY_V1`)

**Symptom:** a long video buffered, showed "Finding stream" for about a minute,
then carried on from the same point.

**Why a reconnect can't fix it.** A googlevideo URL is tied to the exit's IP
address (§18). A new circuit means a new exit, which needs a new URL. ExoPlayer's
own retries use the same SOCKS identity, and `readTimeout` is 45 s.

**What a bad stream looks like.** From the capture of 2026-11-03, a 71 MB video
needing about 42 KB/s, after about 14 minutes of normal play:

| Time | What happened |
|---|---|
| 12:38:59 | Speed fell to about 8 KB/s, a fifth of what it needed |
| 12:39:01–12:39:57 | 6–20 s of buffering, then a few seconds of playing, over and over |
| 12:40:07 | No data at all |

Apart from light mesh traffic the app was idle, so the circuit, the exit or YouTube
slowed down. The log can't say which. The old limit was never reached during the
stutter, as each play burst reset `stalledSamples` and
`continuousBufferingSamples`.

**On screen, once a video has played.** `hasPlayed` is set by the stall sampler
after a sample of real playback. A video that never played has nothing to keep,
so it uses the normal retry.

| Step | What happens |
|---|---|
| Trigger | `shouldRecoverEarly`, over Tor: `EARLY_STALL_SAMPLES` (12 s), or `RebufferWindow.isStarved` |
| Resolve | On a fresh circuit, while the old stream plays on |
| Check | `keepsCurrentStream`: playing with `RECOVERED_STREAM_BUFFER_MS` (10 s) buffered keeps the old stream |
| Swap | `setMediaSource` at the position at that moment, then `prepare()` |
| Out of attempts | `onRetry()`, which shows "Finding stream" |

`RebufferWindow` holds the last `REBUFFER_WINDOW_SAMPLES` (20, or 40 s) and is
starved at `REBUFFER_STARVED_SAMPLES` (14, or 28 s). A pause, a suppressed player
or a running recovery clears it.

Details that matter:

* `setKeepContentOnPlayerReset(true)` keeps the last frame through the swap.
  Without it the `PlayerView` shutter closes when the tracks clear.
* A player stopped by an error reports no buffering, so `recoverInPlace` sets
  `isBuffering` itself, or the frame would freeze with no sign of life.
* `streamCanRecover` is false for an error `isRecoverablePlaybackError` rejects.
  On screen that stays on the normal error path. Away is unchanged.
* The slide may have left by the time the resolve ends, so a swap also needs
  `currentIsVisible`.
* The old limits stay as the backstop for the normal retry.

Tests: `PlaybackPolicyTest`.

### 16.36 Putting a list back where it was (`NOSLOP_FEED_POSITION_RESTORE_V2`, `NOSLOP_FRESH_LIST_TOP_V1`)

A list swapped into the pager reaches the screen one frame before the pager
moves, so for that frame the pager "settles" on whatever item sits at its old
page in the new list. Two effects act on a settle: the settle effect (saves
the Live Feed position, marks the item read, starts the 4 s viewed timer) and
the swipe-past effect (`itemsSwipedPast`: everything between the last and the
current page is read, viewed and swiped). Both used to act on that frame.

`ui/FeedPositionRestore.kt` holds one pending target, at most `MAX_WAIT_MS`
(2 s):

* `begin(itemId)`: the Live Feed is being put back at `itemId`. The ViewModel
  takes the target before it swaps the cached list in.
* `beginTop()`: a fresh list is going to page 0. Called for every first batch
  that is not the plain Live Feed (filters, Mesh, an author's posts, any
  search), and by the History, Saved and Liked loaders.
* `isAwayFrom(itemId, page)` is true while a restore is pending and the pager
  is elsewhere; both effects return early then, and `saveFeedPosition` refuses
  to overwrite the target. `reached(itemId, page)` ends the wait, also when the
  pager settles there by itself.

Returning to the Live Feed also clears a leftover `forceScrollToTop`.

`NOSLOP_FRESH_LIST_TOP_V2`: the ViewModel's wrappers pass the first item of the
list it holds (`topId`), and a fresh list's wait ends only on page 0 showing
that item. With the main thread blocked, the old list can still be on screen
at page 0 when the jump runs. The restore handlers (a restore event, the cold
start) set `lastSettledItemId` to the target before `scrollToPage`, so a jump
is never read as a swipe.

Tests: `FeedPositionRestoreTest`, `FeedSmoothnessArchitectureTest`.

### 16.37 Photo streams, Reddit and article text (`NOSLOP_FEED_TYPES_V1`, `NOSLOP_ARTICLE_DESCRIPTION_V1`)

*The Reddit parts of this section (the Reddit parser, `isRedditFeedUrl`) were removed with Reddit itself on
2026-12-06 (§16.77). The repair queries stay for rows stored before.*

* `feeds/FeedTypeRules.kt`: `isPhotoStreamFeed(sourceId, feedUrl)` (the ids in
  `PHOTO_STREAM_SOURCE_IDS`, or any `flickr.com/services/feeds/` address) and
  `isRedditFeedUrl`.
* `FeedParser.fetchAndParse` hands a reddit.com feed to
  `RedditApiClient.parseRssListing(body, sourceId)`, so a post read through a
  subreddit source and through the Reddit API categories has one id. In a
  photo stream, `parseRssItem` and `parseAtomEntry` keep an image enclosure or
  `media:content` as `mediaUrl` with `mediaType = "image"`; elsewhere it stays
  a thumbnail.
* Reddit excerpts are `""` (both the RSS and JSON paths) instead of
  "r/sub · by u/author".
* `feeds/api/PageDescription.kt`: `extractPageDescription(html)` reads
  `og:description`, then `twitter:description`, then `description`, from the
  `<head>` only, 20–600 characters, entities decoded.
  `isDescribableArticleUrl` skips Reddit, YouTube and X.
  `ArticleMetadataResolver.resolveDescription` reads at most 256 KB over the
  lead-image client and caches the answer per URL (`""` when the page has
  none). `SegmentedArticleReader` asks for it when an article has no text.
* Stored rows keep their type (inserts are IGNORE). `FeedRepository
  .repairFeedTypesOnce()` runs once (setting `feed_types_repair_v1`) at the
  start of `pruneFeedItemsIfDue`: `deleteGenericRedditCopies`,
  `deleteUntypedPhotoStreamItems`, `clearRedditPlaceholderExcerpts`. Saved rows
  and rows in viewing history are kept.

Tests: `FeedTypeRulesTest`, `FeedParserPhotoStreamTest`, `SearchPagingE5sTest`.

### 16.38 Liked (`NOSLOP_LIKED_LIST_V1`)

Liked is built from reactions, not from `isSaved`. `data/LikedItems.kt`:
`POSITIVE_REACTIONS` (like, upvote, laugh, fire, wow, celebrate, insightful,
clap, gem), `likedAtByPost(marks, ownKeys)` (latest like per post by one of
this device's identities) and `nextLikedPage` (30 a page, newest like first,
matching the search, not on screen yet).

* `ReactionDao.getReactionsBy(authors, types)` and `VoteDao.getUpvotesBy(authors)`
  feed `NoSlopRepository.getOwnLikeTimes()`.
* A feed item is liked when its anchor post (`ReactionAnchor.forUrl`) has a
  positive reaction; a mesh post by someone else when it has one, or an upvote
  in `mesh_votes`.
* `UnifiedFeedTab` filters Liked as `Feed || Mesh` (the ViewModel already chose
  the items) and has its own empty state. Saved still filters on `isSaved`.

Tests: `LikedItemsTest`.

### 16.39 Phone notifications (`NOSLOP_PHONE_NOTIFICATIONS_V1`)

Android 13 (API 33) and newer drop notifications unless `POST_NOTIFICATIONS`
was granted at run time.

* `NotificationSettings.phone` (default true, read from the stored JSON with
  the other switches).
* `ui/components/PhoneNotifications.kt`: `PhoneNotificationPermissionPrompt`
  (shown from `MainActivity` after `UpdateReadyPrompt`) asks once per install
  while the setting is on, recorded in the `noslop_phone_notifications`
  preferences; `PhoneNotificationsSetting` is the switch at the top of
  Settings › Notifications, with a "Tap to allow" line that asks again or, when
  Android will not ask any more, opens the app's notification settings.
* `NotificationHelper.showNotification` returns early when the setting is off
  or `NotificationManagerCompat.areNotificationsEnabled()` is false, and logs
  the second case once under `NOTIFY`. In-app alerts are saved either way.

Tests: `NotificationSettingsTest`.

### 16.40 HUB build switch (`NOSLOP_HUB_BUILD_SWITCH_V1`)

`app/build.gradle.kts` sets `BuildConfig.ENABLE_HUB` from the environment
variable `NOSLOP_ENABLE_HUB`, else the Gradle property of that name; anything
but `true` is false. `HubFeature.enabled` is that value as a compile-time
constant (since 2026-12-09, §16.79), so R8 removes the Hub code from a build
without the HUB; nothing can switch it at run time, tests included.

* **One gate for every Hub path.** `NoSlopRepository.getAppSetting` answers
  null for `HubFeature.STATUS_KEY` (`hub_deployment_status`) when the HUB is
  off. Every Hub reader goes through it (mesh push, `GossipService`, the
  ViewModel's Hub sync loop, historical pulls, `invokeHubApi`, the onion heal,
  `HubSyncWorker`, `TorService.skipHiddenServiceRegistration`, the Settings HUB
  section), so they all see no Hub. The stored value is kept for a later build
  with the HUB.
* **UI.** `MainScreenContent` leaves out the HUBs item and `HaiNetTab`; tab 2
  from `selectTab` and the `hubs-deploy` route land on the Feed. The bottom
  menu shows Alerts on the Feed page too (Feed, DMs, compose, Alerts,
  Settings), and the Feed page's top-left bell becomes an empty slot of the
  same size, so the All/Mesh switch stays where it was.
* **Elsewhere.** `NoSlopApp` cancels `hub_backup_sync_daily` instead of
  queueing it; `MainActivity` skips "Connect Home Hub?"; the background-mesh
  warning drops "Deploy HUB" and its HUB advice; `QRScanScreen` answers a
  `hainet_auth` code with "HUB support is not part of this build."; and
  `handleQrLogin` returns at once.

Tests: `HubFeatureGateTest`, `HubBuildSwitchArchitectureTest`.

### 16.41 Type filters skip what was seen and fetch more (`NOSLOP_TYPE_FILTER_REFILL_V1`)

Videos, Audio, Images and Articles were "persistent lists": every visit listed
every stored item of the type, seen or not, and the list ended with the stored
items. They now take the Live Feed's exclusions in `computeFeedBatch` (read,
viewed, swiped, saved, reacted-to and voted-down items, swiped mesh posts).
This replaces the §20.9 exemption; what kept those tabs from emptying then is
now the refill below. A typed search is unchanged: it pages itself (§17.25).

`ui/TypeFilterRefill.kt`:

* `keywordPool(filter, ...)`: music genres (Audio) or video genres (Videos),
  then the keywords of each selected interest, the interest names, and
  `FALLBACK_KEYWORD` (documentary, podcast, photography, news). Each once.
* `Session`: whose keyword is next per filter (turns carry over between
  visits), and the limits of one visit: `MAX_ROUNDS_PER_VISIT` (10) searches,
  stopping after `MAX_EMPTY_ROUNDS` (3) in a row with no result an earlier one
  had not returned. A change of `currentFilterMode` starts a new visit.

`computeFeedBatch` asks for a refill (`FeedBatchPlan.fetchTypeRefill`) when
fewer stored items of the type are left than one batch (30), with
`searchListIsWaiting` when it found none. `applyFeedBatch` calls
`fetchTypeRefill` on the main thread: one search at a time through
`searchCustomFeedPage(keyword, filter, new cursor, firstPage = true)`, which
stores the results like a search. A waiting list shows the spinner and is
refilled when the results land. The log line is `<filter> refill: N results,
M new` (no keyword).

Tests: `TypeFilterRefillTest`, `TypeFilterRefillArchitectureTest`.

### 16.42 Honest User-Agents and source credits (`NOSLOP_HONEST_USER_AGENT_V1`, `NOSLOP_SOURCE_CREDIT_V1`)

* `net/NoSlopUserAgent`: `value` is `NoSlop-Android/<version> (+<repository>; noslop.me@proton.me)`.
  `FeedParser.fetchAndParse` and `InternetArchiveClient.fetchAndParsePage` send it and, on HTTP 403
  or 406 only, retry once with `BROWSER`, adding the host to an in-memory set (`needsBrowser`) so the
  next refresh goes straight to the browser User-Agent. Media downloads keep the browser
  User-Agent (Reddit feed URLs did too, until §16.77): images from general CDNs (`MediaComponents`; Wikimedia and Art
  Institute images send `value`), streams (`VideoPlayer`), and any request that names no User-Agent
  (`HttpClientProvider`'s default). Jamendo, Guardian and Vimeo API calls, which named none, now send
  `value`. `HonestUserAgentArchitectureTest` allows a browser literal only in
  `YouTubeInternalClient` and `NoSlopUserAgent` (the others take `NoSlopUserAgent.BROWSER` or
  `BROWSER_MOBILE`, §16.79).
* `FeedCard` media overlay: the source badge opens `item.url` in `ArticleWebViewDialog` (which blocks
  the WebView under Tor and offers the browser). `SourceCredit.licenceLine` shows the Openverse
  excerpt, or the licence at the start of a Wikimedia excerpt (`LicenseShortName`).
* Settings › About NoSlop: the source credits and a link to `docs/SOURCES.md`.

Tests: `NoSlopUserAgentTest`, `SourceCreditTest`, `HonestUserAgentArchitectureTest`.

### 16.43 Source status (`NOSLOP_SOURCE_STATUS_V1`)

`SourceHealth.interceptor` is added after `userAgentInterceptor` in every `HttpClientProvider`
builder, so it sits inside `torGuardInterceptor` and sees only attempts that were made. It records,
per host, success or failure (`IOException`, or HTTP 401, 403, 429, 5xx); onion and loopback hosts are
ignored and at most 500 hosts are kept (`SourceHealthRules.next`). `SourceHealthRules.failing` reports
a host after 3 failures in a row only if another host answered after the run began. API sources map
to hosts through `SERVICE_HOSTS`; feed sources by their URL's host. `SourceStatusBanner` (feed, under
the top bar) names failing API services; `ManageSourcesDialog` marks failing sources.

Tests: `SourceHealthRulesTest`, `SourceStatusArchitectureTest`.

### 16.44 A list built from empty, off the main thread (`NOSLOP_EMPTY_BUILD_OFF_MAIN_V1`)

`loadMoreFeedItems` builds a list from empty on `Dispatchers.Default`, like an append, and applies it on
the main thread. `emptyBuildKey` ("<mode>|<search>") makes a second request for the same list wait for
the one in flight; each new build bumps `feedListGeneration`, so a result for an earlier list, or one
that finds the list already filled, is dropped. `isBuildingFeedList` is true from start to finish of
the build that set it, and `UnifiedFeedTab` shows "Curating your feed..." ahead of every empty state
while it is. Injections stay synchronous. History, Saved and Liked have their own loaders, still on
the main thread.

### 16.45 Flickr from interests, sharing a link (`NOSLOP_FLICKR_INTERESTS_V1`, `NOSLOP_CLEARNET_SHARE_V1`)

* `FeedRepository.fetchRssSource`: when `FlickrTagFeed.appliesTo(source.url)` (the untagged
  `photos_public.gne`), the URL gets `tags=` (up to 6 of the user's interest keywords, or interest
  names, as Flickr tags, shuffled each refresh) and `tagmode=any`. Items from a photo stream are
  dropped when `FlickrTagFeed.isMature(title + excerpt)`. `FeedParser.parseRssItem` keeps a photo
  stream's `media:category` tags as "Tags: ..." at the end of the excerpt, and leaves a photo stream's
  video enclosures out (Flickr videos need a signed-in session).
* `FeedCard`: Share on a clearnet slide offers "Share to mesh" or "Share link";
  `ClearnetShare.send` opens `ACTION_SEND` with `ClearnetShareText.compose(title, url, message)`.

Tests: `FlickrTagFeedTest`, `ClearnetShareTest`, `FeedParserPhotoStreamTest`.

### 16.46 Keeping swiped-away videos, resyncing preloaded audio (`NOSLOP_KEEP_SWIPED_V1`)

* `PreloadManager.keep(rawUrl, resolvedUrl, player)`: called from `ExoVideoPlayer`'s dispose. Keeps up to
  `MAX_KEPT_SWIPED` (2) healthy players (`canKeepSwiped`: READY, no error, not a 127.0.0.1 mesh stream,
  URL not about to expire), paused, newest kept, each let go after `KEPT_SWIPED_MAX_AGE_MS` (15 min).
  Otherwise the caller releases the player. The visibility effect no longer stops a player that will be
  kept. The slide's own listeners are removed before keeping.
* `claim()` tries `claimKept()` first (same URL, error and expiry checks as a warm player); `warmUp()`
  doesn't warm a slide that is kept; `hasWarmPlayer()`, `invalidate()` and `evictAll()` include kept
  players.
* `AdaptiveTorLoadControl(isForeground, isKept)`: kept players use 10-20 s with a 15 s back buffer from
  the keyframe. Fresh players use the same class (foreground numbers unchanged).
* `retainOnly()` drops unwanted warm players after `LEFT_BEHIND_GRACE_MS` (3 s), against the latest keep set.
* `resyncForClaim()`: an exact seek to the current position when `resyncReasonAtClaim()` says so (warm
  player under 1 s, kept player, or the audio output changed since it was warmed or kept;
  `watchAudioRoute` counts `AudioDeviceCallback` changes and, on API 31+, audio mode changes).
* `AvSyncDiagnostics.sampleWhilePlaying`: one exact seek to the current position when a sample's clock
  is off real time by more than `CLOCK_DRIFT_RESYNC_TOLERANCE` (4 %) at normal speed (`clockDriftNeedsResync`).
* `MediaComponents.ARTICLE_ACTIONS_CLEARANCE` (76 dp) is the article reader's right padding.

Tests: `KeepSwipedPolicyTest`, `KeptLoadControlTest`, `KeepSwipedArchitectureTest`.

### 16.47 YouTube streams in pieces (`NOSLOP_CHUNKED_STREAM_V1`)

* `ui/components/ChunkedRangeDataSource`: for `*.googlevideo.com` GET requests, opens consecutive
  ranges of `GOOGLEVIDEO_CHUNK_BYTES` (8 MiB) and opens the next when one ends. `open()` returns the
  length of the whole request (from the request, or the first piece's `Content-Range` total). A piece
  that ends short is the end of the stream. Other hosts pass through.
* Wired into the fresh player and `buildRecoverySource` in `VideoPlayer.kt` and the warm player in
  `PreloadManager.doWarmUp`, between `DefaultDataSource.Factory` and the OkHttp factory.
* Why: googlevideo throttles one request to almost nothing after about 10 MB (2026-11-12 19:20 log:
  rebuffers at 10.6 MB and 10.0 MB into two streams).

Tests: `ChunkedRangeDataSourceTest`.

### 16.48 History and Saved off the main thread (`NOSLOP_LISTS_OFF_MAIN_V1`)

* `ui/ListPages.kt`: `historyPage(records, feeds, meshes, shownKeys, query)` and `savedPage(saved, savedAt,
  shownKeys, query)`, pure, 30 items per page (`LIST_PAGE_SIZE`).
* `NoSlopViewModel.loadHistoryBatch` / `loadSavedBatch` snapshot the list, `allFeeds` and `allMeshes`, run the
  page on `Dispatchers.Default` (Saved reads the database when nothing saved is in memory on a first load),
  and publish on the main thread only if the mode, the search and the list (`===`) are unchanged; otherwise
  they build again. One build at a time per list; a request during a build runs after it.

Tests: `ListPagesTest`, `ListsOffMainArchitectureTest`.

### 16.49 Empty feed with the aggregator off (`NOSLOP_MESH_ONLY_EMPTY_V1`)

* `UnifiedFeedTab`: when the list is empty, after the building, Mesh, History, Liked, Saved, Author, My
  Content and refreshing states, and before the generic "Your feed is empty.", a branch for
  `!isAggregatorEnabled && searchQuery.isBlank()` explains that only mesh posts can fill the feed, with
  "Find people" (`onTabChange(1)`, DMs & Contacts) and "Turn on Clearnet Aggregator" (`toggleAggregator()`).

Test: `MeshOnlyEmptyStateArchitectureTest`.

### 16.50 Feed tutorial (`NOSLOP_FEED_TUTORIAL_V2`)

* `FeedTutorialSlide` reads `HubFeature.enabled`: slide 2 (bottom bar) and slide 4 (top controls) keep the
  HUB build's text there, and say "Feed, DMs, Alerts and Settings" and "search and filter ... at the top
  right" without it. One `rememberInfiniteTransition` moves the arrows; slide 3 has a legend of the
  buttons; slide 5 draws the '+' button; the current step dot is 20 dp wide.

Test: `FeedTutorialArchitectureTest`.

### 16.51 Database encryption: design (`NOSLOP_DB_ENCRYPTION_V1`)

Built in 0.8.0-alpha (patches 28a–28d, 2026-11-14). Tests: `DbEncryptionPolicyTest`, `DbKeyStoreTest`,
`DbOpenPreparerTest`, `BackupDbStageTest`, `DbEncryptionArchitectureTest`, `BackupArchiveFormatE3Test`,
`BackupNsg2E3Test`, and `DbEncryptionConversionTest`.

**What it protects.** `mesh.db` holds contacts, peers, posts, comments, likes, feed history and DM
metadata (who and when) as plain SQLite. Android's file encryption protects the file while the phone is
locked after a restart. It does not protect it from a rooted device, a forensic image of an unlocked
phone, or a copy of the app's data folder. After this change the file is unreadable without a key held by
the Android Keystore on that device. It does not protect a running, unlocked app, and it does not cover
media files (the next 0.8.0 item) or the log file.

**Owner decisions (2026-11-13).**

1. Order for 0.8.0: database, then media, then the tutorial.
2. The conversion runs on the first start after the update, with "Securing your data..." on the splash
   screen. A failure leaves the app on the old database and it tries again at the next start.
3. A device whose Keystore doesn't work stays unencrypted, and Settings says so.
4. A backup archive carries the encrypted database and its key, both inside the Word Cloud encryption.
   No plaintext database is written to disk. 0.7.x can't restore a 0.8.0 backup and says so. 0.8.0
   restores every older backup.

**Library.** `net.zetetic:sqlcipher-android` 4.20.0 with `androidx.sqlite:sqlite` 2.7.0. minSdk 23 (the
app's is 24), 16 KB pages supported. It ships a native library for each of the four ABIs, so the APK
grows; the size is measured in patch 28a and recorded here. Its ProGuard rules (`net.zetetic.database.**`)
go into `proguard-rules.pro`. Defaults are kept: AES-256-CBC with HMAC-SHA512 per 4096-byte page.

**The key.**

* 32 random bytes from `SecureRandom`, made once per device.
* Wrapped with AES-256-GCM under a Keystore key (alias `noslop_db_key_v1`, no user authentication, the
  same settings as `GroupMessageCrypto`). The wrapped key is a small file in `noBackupFilesDir`, written
  to a temp file, synced and renamed.
* Before the key is used for the first time it is unwrapped again and compared. A key that can't be read
  back is never used to encrypt anything.
* Given to SQLCipher as a raw key (`x'<64 hex>'`). This skips the 256,000-round password stretch, which a
  random key doesn't need, so opening stays fast.
* The key never changes on a device. A restore re-keys the incoming database to it (see Backup).

**Where it plugs in.** Room opens the file lazily, on the thread of the first query, not in
`getDatabase()`. So `NoSlopApp.onCreate` stays as it is. `getDatabase()` gives Room one new
`SupportSQLiteOpenHelper.Factory` (`data/DbEncryption.kt`). Its helper does the work on first open:

1. Read the first 16 bytes of `mesh.db`. `SQLite format 3\0` means plaintext; anything else means
   encrypted. The file itself is the state, so no flag can disagree with it.
2. Decide (pure function `DbEncryptionPolicy.decide`, unit tested):

   | File | Key and library | Result |
   |---|---|---|
   | none | working | create encrypted |
   | none | not working | create plaintext |
   | plaintext | working, enough space, under 3 failed tries for this version | convert, then open encrypted |
   | plaintext | anything else | open plaintext, record why |
   | encrypted | working | open encrypted |
   | encrypted | not working | stop: show the error screen, change nothing |

3. Open through SQLCipher's factory or the framework's, and pass Room's WAL setting on.

Every query waits behind this open, so nothing reads a half-converted file. Because the first open is on
a background thread, the conversion is too. The six `runBlocking` call sites are checked in patch 28b for
any that could reach the database from the main thread during the first start.

"Not working" covers a Keystore error, a wrapped key that fails its read-back, and the native library not
loading. Robolectric can't load the native library, so unit tests take the plaintext path and the
existing 30 or so database tests run unchanged.

**The one-time conversion.** Never changes the original until the copy is proven.

1. Free space must be at least twice the size of `mesh.db` plus its WAL, plus 50 MB. If not, skip and
   say so in the log and in Settings. (The owner's phone had 2.1 GB free of 225 GB on 2026-11-13.)
2. Open `mesh.db` with SQLCipher and an empty key (plaintext mode). `PRAGMA wal_checkpoint(TRUNCATE)`.
3. `ATTACH DATABASE 'mesh.db.enc-tmp' AS encrypted KEY "x'...'"`, `SELECT sqlcipher_export('encrypted')`,
   copy `user_version`, `DETACH`, close.
4. Verify `mesh.db.enc-tmp` with the key: `PRAGMA cipher_integrity_check` returns no rows,
   `PRAGMA quick_check` is `ok`, `user_version` matches, and every table has the same row count as the
   original.
5. Swap: rename `mesh.db` to `mesh.db.plain-bak`, rename the temp file to `mesh.db`, delete `-wal` and
   `-shm`.
6. Room opens the encrypted file and runs one query. Only then is `mesh.db.plain-bak` deleted.

Any failure in steps 2 to 4 deletes the temp file and opens the plaintext database as before. The app
loses nothing and tries again at the next start, up to 3 times per app version.

Recovery at start, before step 1 of "Where it plugs in":

| Found | Action |
|---|---|
| `mesh.db.enc-tmp` | delete it (a conversion was cut off before the swap) |
| `mesh.db.plain-bak`, no `mesh.db` | rename the backup to `mesh.db` (cut off mid-swap) |
| both, `mesh.db` opens with the key | continue; the backup goes after the first query |
| both, `mesh.db` doesn't open | put the backup back, count one failed try |

Deleting the plaintext file does not wipe flash storage. Old blocks can remain until the phone reuses
them. The docs will say this plainly.

**Backup.** NSG2 format version goes from 1 to 2, so 0.7.x answers "made by a newer version".

* Export from an encrypted device: checkpoint, then the file goes in as `database.enc.db` with the raw
  key as `database.key`. Export from an unencrypted device: `database.db`, as today.
* Import stages as today, then, still before the commit point:
  * `database.enc.db`: checked with the archive's key (`cipher_integrity_check`, `quick_check`), then
    `PRAGMA rekey` to this device's key. On a device with no working key it is exported to plaintext in
    the stage folder instead.
  * `database.db` (0.7.x and older archives): checked as today, then converted in the stage folder with
    the steps above.
* The commit, the snapshot and the rollback keep copying whole files. The device key doesn't change
  during an import, so a rolled-back file still opens.
* `planLegacyRederivation` and the staged `quick_check` open files through one key-aware helper instead
  of `android.database.sqlite` directly.
* `factoryReset` uses `clearAllTables()` and is unaffected. The key file stays.

**Settings.** One line under the existing security settings: "Database: encrypted on this device", or
"Database: not encrypted" with the reason (Keystore unavailable, not enough free space, conversion failed
and will be retried). New strings go into all 21 language files (`TranslationParityTest`).

**Cost to measure.** Every `feed_items` write reloads the whole table, and batches took 2.4-4.9 s at
about 31,500 rows. Compare `Feed batch built` and `JANK` lines on the same device before and after, and
record the conversion time and database size from the new `DB_ENCRYPTION` log lines. If batches slow by
more than about a quarter, fix the full-table reload before release rather than weaken the cipher.

**Patches.**

* 28a: dependency, ProGuard rules, key store, policy, factory, conversion, log lines. Unit tests for the
  policy, the header check and the recovery table; an instrumented test for a real conversion.
* 28b: splash line, Settings line, strings, `runBlocking` check.
* 28c: backup export and import, format version 2, tests for old and new archives.
* 28d: README, SECURITY, FAQ, privacy policy, SUPPORT, this section marked as built.

### 16.52 Backup prompt after update (`NOSLOP_BACKUP_PROMPT_AFTER_UPDATE_V1`)

* `ui/components/BackupPromptDialog.kt` (`BackupPromptHost`) sits in `MainScreenContent` so it shows on
  any tab. `BackupPromptPolicy` triggers `BackupPromptReason.APP_UPDATED` once per `BuildConfig.VERSION_CODE`
  (`app_settings["backup_prompt_version_code"]`), and waits until `feed_tutorial_step >= 5` for
  onboarding and after-update prompts.

Tests: `BackupPromptPolicyTest`, `BackupPromptArchitectureTest`.

### 16.53 Media encryption (`NOSLOP_MEDIA_ENCRYPTION_V1`)

* `mesh/MediaVault.kt`: manages the 32-byte media master key (`noBackupFilesDir/media_key.bin`), wrapped
  via `DbKeyStore` (`ENABLED = true`, created only when `DbEncryption` is `ENCRYPTED`). Exposes
  `StateFlow<Status>` for Settings (`MediaEncryptionSetting`).
* `mesh/MediaCrypto.kt`: 24-byte header (`"NSM1" | version(1) | 0x00*3 | 16-byte nonce`) + AES-256-CTR
  with per-file key `HMAC-SHA256(masterKey, "noslop-media-file-v1" | nonce)`. Supports random-access
  reads/writes (`readAt`, `writeAt`), streaming (`openInput`, `encryptingOutput`), `copyInto`,
  `copyContentTo`, and `sha256OfContent`.
* `mesh/MediaManager.kt`, `mesh/MediaProxyService.kt`, `data/BackupManager.kt`,
  `data/CreatorIdentityArchive.kt`: all media hashing, chunk writes/reads, thumbnails, Downloads export,
  and archive export/restore go through `MediaCrypto`.
* `ui/EncryptedMediaImages.kt` & `ui/PlayableMediaUrl.kt`: Coil fetcher decrypts encrypted `File`s in
  memory and disables disk caching for `http://127.0.0.1:` proxy URLs; `VideoPlayer` and `AudioPlayer`
  route encrypted local files through `MediaProxyService`.
* `mesh/MediaMigration.kt`: runs in `MediaManager.initialize` after `MediaVault.load` to convert
  existing plain files in `NoSlop/` directories using `.enc-tmp` + `.plain-bak` crash-safe swaps.

Tests: `MediaCryptoTest`, `PlayableMediaUrlTest`, `MediaEncryptionUiArchitectureTest`, `MediaMigrationTest`.

### 16.54 Own loopback ports for every variant (`NOSLOP_VARIANT_PORTS_V1`)

Built in 0.8.1-alpha (2026-11-17). Every installable variant (flavor × build type) binds its own four
loopback ports, so any two NoSlop apps can run on one phone at the same time.

| Variant | `MESH_LISTEN_PORT` | `MEDIA_PROXY_PORT` | `TOR_SOCKS_PORT` | `TOR_CONTROL_PORT` |
|---|---|---|---|---|
| `githubRelease` (`com.noslop.app`) | 29601 | 29602 | 29603 | 29604 |
| `githubDebug` (`com.noslop.app.debug`) | 29611 | 29612 | 29613 | 29614 |
| `playRelease` (`com.noslop.me.app`) | 29621 | 29622 | 29623 | 29624 |
| `playDebug` (`com.noslop.me.app.debug`) | 29631 | 29632 | 29633 | 29634 |

The onion's virtual port stays `MESH_PORT = 9999` (protocol constant); Tor maps it to the variant's
`MESH_LISTEN_PORT`. The control port is only bound when the control channel falls back to TCP
(§17.1, `NOSLOP_CONTROL_SOCKET_V1`/`_V2`); normally it is a Unix socket.

**Why.** Until 0.8.0 the ports were set per build type, so `githubRelease` and `playRelease` both used
9999/8080/9050/9051. With both installed, the app that started second could bind none of them. Its
readiness check found the other app's Tor on 9050 and used it for outgoing traffic, and its onion was
never reachable. Its requests and DMs went out, and the answer to a connection request came back on
its own outgoing probe socket (`HANDSHAKE_REPLY_WINDOW_MS`, §4.1), so the contact showed as connected
while nothing sent to it ever arrived: "DMs only work one way" (report of 2026-11-17, owner's Samsung
SM-G990E with both builds; `/proc/net/tcp` showed the Play app's uid holding no port).

**Where.** `noslopVariantPorts` in `app/build.gradle.kts`, written into `BuildConfig` by
`androidComponents.onVariants { variant.buildConfigFields.put(...) }` (the AGP 9 replacement for
`buildConfigField` in build types, which AGP 10 removes). `Constants.MESH_LISTEN_PORT`,
`TOR_SOCKS_PORT` and `TOR_CONTROL_PORT` and `MediaProxyService` read them from `BuildConfig`.

**Rules**, enforced at configuration time and by `VariantPortsArchitectureTest`:
* no port shared between variants, four ports per variant;
* none of 8080, 8118, 9050, 9051, 9150, 9151 (the old media proxy, Orbot and Tor Browser defaults, so
  NoSlop never meets those apps' Tor either);
* all in 1024–32767, below Android's ephemeral range (32768–60999);
* a new flavor or build type fails the build until it has a row;
* no build type or flavor sets the four fields with `buildConfigField` again.

Nothing stored depends on these ports: onion services are re-registered at every start and local
media URLs are built at run time. Changing them needs no migration.

Since 0.8.2-alpha NoSlop also checks that the Tor answering on its SOCKS port is its own (§16.55).

Tests: `VariantPortsArchitectureTest`.

### 16.55 Refusing a Tor that isn't NoSlop's own (`NOSLOP_TOR_OWN_PORTS_V1`)

Built in 0.8.2-alpha (2026-11-21). A TCP probe that finds something on `TOR_SOCKS_PORT` can't tell whose
Tor it is. On 2026-11-17 (§16.54) the Play build sent everything through the GitHub build's Tor and its
own onion was unreachable. Separate ports made a clash between NoSlop builds impossible, but any other
app on the port was still accepted.

**How a daemon proves it is NoSlop's.** The control channel is a Unix socket in the app's private files
directory (§17.1), so a daemon that answers on it is ours; a stale socket file from a dead daemon refuses
the connection. tor-android 0.4.9.14 broadcasts `STATUS_ON` only after its own control connection is up
and a first circuit is built, and addresses it to our package (`Intent.setPackage`). Either counts as
proof, but only if it is newer than the current start (`daemonStartedAtMs`): evidence from an earlier
daemon does not count (`TorPortOwnership.ownDaemonConfirmed`).

**The checks** (`tor/TorService.kt`, rules in `tor/TorPortOwnership.kt`):
* At 100 % bootstrap, `GETINFO net/listeners/socks` on our control channel. A loopback listener on our
  port: ours (`Tor SOCKS listener 127.0.0.1:<port> is NoSlop's own daemon`). Our daemon answers with no
  listener on our port: **refused**. No readable reply: logged as not confirmed, and the start goes on as
  before, so a format change can't lock users out.
* `waitForBootstrap` returns `COMPLETE`, `INCOMPLETE` or `FOREIGN_SOCKS`. On `INCOMPLETE` both callers
  (`startTor`, `confirmBootstrapThenPromote`) still fall back to the end-to-end routing check, but a
  passing check now counts only with proof of our daemon. This is the 2026-11-17 case: a daemon that
  can't bind its SOCKS port exits before its control socket appears, and the routing check then passed
  through the other app's Tor. A later `ON` from our own daemon still promotes to READY.
* **Refused** means `TorState.FAILED`, which already stops every Tor-routed HTTP request
  (`torGuardInterceptor`) and every mesh send (`MeshTransport` waits for READY), plus a `SECURITY:` error
  line and the translated message "Tor could not connect: another app is using NoSlop's Tor port
  {port}…". Retry restarts and checks again.
* The status receiver is registered `RECEIVER_NOT_EXPORTED` (our daemon runs in our process and uid), and
  ignores a broadcast naming another package (`EXTRA_SERVICE_PACKAGE_NAME`). Exported, any app could send
  a fake `OFF` and mark Tor FAILED.
* `MeshTransport` logs a `BindException` on the mesh listener as another app holding NoSlop's mesh port.
  It is not shown on screen and not retried (see `docs/PROJECT_STATUS.md`).

**The listener replies were read one step late.** `waitForBootstrap` reads only the first line of the
`status/bootstrap-phase` reply, so its closing `250 OK` stayed unread. Every later `GETINFO` in
`logProxyListeners` got the previous reply: the socks query logged `250 OK`, and the line logged as
`httptunnel` was the socks listener. This had been so since `logProxyListeners` was written, so the
"`GETINFO net/listeners/httptunnel` empty at bootstrap" check (§17, P1) was never really read.
`TorPortOwnership.readGetInfoReply` skips leftovers of an earlier reply (a bare `250 OK` or another key's
line) and is bounded. Emulator, 2026-11-21: `socks="127.0.0.1:29613"`, then `httptunnel=` empty.

**The Tor overlay blocks on FAILED.** `TorStatusOverlay` decided whether to block, and whether to offer
Retry, by comparing the message with English prefixes, but messages arrive translated. On any other
language a failed Tor showed only a spinner banner. It now blocks, with Retry, whenever the state is
FAILED (`torFailed`).

Tests: `TorPortOwnershipTest`.

### 16.56 No silent exits on the DM path (`NOSLOP_DM_PATH_NO_SILENT_EXIT_V1`)

Built in 0.8.2-alpha (2026-11-21).

* **`sendConnectionRequest`** chooses the identity to send from (`IdentityRouter.creator()` or `main()`,
  by the contact's `contact_identity_` binding, as before) before it stores anything. Without one it
  stores and sends nothing, logs `CONNECTION_REQUEST to … not sent: …` and returns false. It used to
  store an OUTGOING_PENDING row, send nothing, log nothing and return true. The other cases are
  unchanged (an ACCEPTED contact keeps its row and its in-person verification; BLOCKED sends nothing;
  INCOMING_PENDING is accepted).
* **`sendConnectionRequestResult`** (in `MeshSocialRepository` and `NoSlopRepository`) returns a
  `ConnectionRequestResult`: `SENT`, `ACCEPTED_THEIRS`, `ACCEPT_REFUSED`, `BLOCKED`,
  `NO_CREATOR_IDENTITY` or `NO_PERSONAL_IDENTITY`. `.ok` is the old Boolean.
  `NoSlopViewModel.showConnectionRequestOutcome` turns it into a Toast. "Connection request sent via
  burnable identity" moved there from the three unknown-node dialogs (DMs, feed card, comments), which
  showed it when Connect was tapped, before the outcome was known.
* **`acceptConnectionRequest`** logs when it accepts but can't answer (no identity to answer from).
* **`DmPacketHandler`** logs a DM or DM_ACK addressed to an identity this node doesn't hold, and a
  DM_SYNC_REQUEST from a contact whose identity is gone, before dropping them. Return values and the
  sender's retries are unchanged.

Tests: `ConnectionRequestNoSilentExitTest`.

### 16.57 One Tor start at a time (`NOSLOP_TOR_SINGLE_START_V1`)

Built in 0.8.2-alpha (2026-11-21). `startTor` checked the state and set STARTING separately, so callers
arriving together all saw IDLE. Emulator log of 2026-11-21: three "Starting embedded Tor daemon
(previous state=IDLE)" lines within 2 ms, three torrc writes, three bootstrap jobs and three ownership
checks. The check and the claim are now one `synchronized(startLock)` step. Logging, the torrc, the
network callback and the service start stay outside the lock. A forced restart still bypasses the check
(it stops the daemon first). Emulator, five cold starts after the change: one start each, later callers
"Skipping redundant start".

Tests: `TorSingleStartArchitectureTest`.

### 16.58 The owner-signed Home HUB API (`NOSLOP_HUB_OWNER_API_V1`)

Built 2026-11-22 (Hub build only, `NOSLOP_ENABLE_HUB=true`), together with HAI-Net's new
`hainet-noslop` crate. Reference for the Hub side: HAI-Net `docs/NOSLOP_HUB.md`.

* **Every request is signed** (`data/HubClient.kt`). Headers `X-NoSlop-Hub-Key` (personal public key),
  `X-NoSlop-Hub-Ts`, `X-NoSlop-Hub-Nonce` (24 random bytes, Base64url) and `X-NoSlop-Hub-Sig` =
  Ed25519 over `encodeForSigning("noslop-hub-api-v1", METHOD, PATH, ts, nonce, sha256hex(body))`. The Hub
  refuses unsigned, stale (±5 min), replayed or foreign-key requests (401). Before, `/api/invoke` let every
  `sync_*`, `get_dms` and `get_mesh_peers` command through without login, on the same onion as the mesh
  port, so any contact could read the DM mirror, replace the contact list or drain the inbox.
* **Routes** as before: the LAN address the Hub was linked at (cleartext only where the network security
  config allows it), else the personal onion on port 8080 over Tor. Bodies are built with Gson, so a
  relayed packet keeps its member order (org.json reorders members; the envelope digest covers Gson's
  rendering).
* **`hub_send`** replaces the destination-less push. `MeshTransport.sendPacket(onion, packet)` hands the
  signed packet and the onion it is for to the Hub; the Hub signs it again at each send attempt when it
  is from one of our identities, and passes anyone else's packet on unchanged. Consequences:
  `GossipService.broadcast` and `forwardPacket` no longer return early with a Hub linked (the per-peer
  rules — friends-only, groups, which identity each peer knows, hop decrement, sender re-stamp — apply as
  without a Hub, and each copy goes through the Hub); `processIncoming` no longer pushes received packets
  back to the Hub; `MeshSocialRepository.dispatchPacket` pushes once (through `sendPacket`). Before, the
  Hub sent every pushed packet, unsigned, to every trusted contact, and NoSlop ≥ 0.7 dropped all of it.
* **Inbox** (`pullHubInbox`): `hub_inbox_pull` / `hub_inbox_ack`. Every item passed the Hub's envelope
  check (signature, ±1 h, replay), which closes the "Hub pulls skip the envelope check" gap (WIRE_PROTOCOL
  §1.1). Items are removed only after they were processed here.
* **Contacts** (`syncPeersWithHub`): `hub_contacts_push`, with which identity each contact knows
  (`IdentityRouter.knowsUsAsCreator`), the relationship, and a declined request nonce.
* **Web UI feed** (`syncPostsWithHub`): `hub_feed_push` stores the 50 most recent posts for the Hub's Web UI
  and sends them to nobody (they used to be re-sent to every trusted contact each minute).
* **Backup** (`HubSyncWorker`): the encrypted archive is the raw body of `POST /api/backup/push`, streamed,
  signed over its SHA-256. The Hub keeps 5 and serves the newest at `GET /api/backup/pull`. The multipart
  route the worker used never existed on the Hub.
* **The Hub's onion is checked** against our key before `updateOnionAddress` (the other gap noted in §1.1's
  status entry).
* Admin AI DMs: the Hub opens the owner's v2 message, returns a `DM_ACK` v3 at once and the reply as v2.
* **Web UI login by QR** (`NOSLOP_HUB_QR_LOGIN_ROUTE_V1`, 2026-11-24): `handleQrLogin` posts the signed session id through `HubClient.postUnsigned`, so it takes the same routes as every other Hub call: the LAN address where the network security config allows cleartext (it does not by default, `NOSLOP_TLS_TRUST_V1`), the address in the QR code when it is an onion or an allowed LAN host, then the Hub's onion over Tor. Before, it only tried plain HTTP to the LAN address, which Android refuses ("Cleartext HTTP traffic to … not permitted"), so QR login never worked against a LAN Hub. The Hub checks the signature against its owner key and keeps the browser's login session in memory, whichever address it was reached on. Second step the same day: the login waits (up to 90 s, showing "Connecting to Tor network...") when this phone's Tor is not READY, gives onion routes 60 s to connect instead of 20 s, and tries once more if the first, cold connection gets no answer. `ensureCreatorHostedOnHub` no longer counts a round in which this phone's own Tor was down as "Hub unreachable": in the 2026-11-24 test Android stopped the phone's Tor in the background and the phone took the creator onion back from a Hub that was fine.

Tests: `HubClientSignatureTest` (the signature is pinned to the Hub's own test vector, HAI-Net
`hainet-noslop/tests/vectors.rs`), `OnionAddressUpdateTest` (hook signature).

### 16.59 The creator identity on the Home HUB (`NOSLOP_HUB_CREATOR_HOSTING_V1`)

Built 2026-11-22 (Hub build only). Owner decisions: the Hub takes over the **same** creator onion; it
auto-accepts followers as the phone does; it serves **only** the creator's own public content.

* **Before:** with a Hub linked, `TorService.skipHiddenServiceRegistration` stopped the phone publishing
  both onions, but the Hub only ever received the personal identity, so the creator onion went off the
  network. Now the creator onion has its own switch, `skipCreatorHiddenServiceRegistration`.
* **Hand-over** (`NoSlopRepository.ensureCreatorHostedOnHub`, each Hub sync round and after the daily
  backup): in creator mode with a creator identity, the Hub gets the creator keys (`creator_identity_set`),
  the resolved creator profile, fund link and the creator / discoverable switches (`creator_profile_set`),
  the creator's public, not-deleted posts with their comments and reactions exactly as `SYNC_RESPONSE`
  carries them (`mesh/SyncPayloads.kt`, shared with `SyncPacketHandler`; batches of 50, the last naming
  every id so the Hub drops deleted posts), and their media (plaintext read through `MediaCrypto`, 512 KB
  chunks, resumable, at most 64 MB per round, checked against the signed SHA-256 on the Hub). Then
  `creator_hosting_set {enabled: true}`.
* **One owner at a time.** The Hub publishes the creator onion with `ADD_ONION` held by its process (no
  `Detach`). The phone withdraws its own (`TorService.setCreatorHostedByHub(true, …)`) only once `hub_status`
  says `onion_published`, and publishes it again when creator mode is off, when the Hub reports it no longer
  has it, after 3 rounds without reaching the Hub, or when the Hub is unlinked. State:
  `app_settings["hub_creator_hosted"]`, read at start-up for the Tor switch.
* **On the Hub, while hosting** (phone on or off): follower `CONNECTION_REQUEST`s are checked and
  auto-accepted like `handleConnectionRequest` (v2, nonce, freshness, blocked, declined nonce, recently
  deleted, 5 per sender per hour), answered with the creator's `USER_HANDSHAKE` on the requester's
  connection; `SYNC_REQUEST` / `INVENTORY_SYNC_REQUEST` from creator contacts get the creator's posts and
  their engagement in batches of 25; `MEDIA_REQUEST` / `MEDIA_RELAY_REQUEST` for the creator's public post
  media are served from the Hub (16 MB per requester per 60 s; strangers only with a valid signed request);
  comments and reactions on creator posts are kept for sync. Everything else waits in the inbox.
* **Here:** a `creator_follower_accepted` inbox item records the follower as `acceptConnectionRequest`
  would (ACCEPTED, temporary, bound to the creator identity), without answering again. While the Hub
  hosts the creator, `announceCreatorPresence` sends neither the creator's `ANNOUNCE_PEER` nor
  `ANNOUNCE_DISCOVERABLE` (the Hub does, every 60 s); the creator's name update still goes from here.
* **Deploy:** the SSH deployer (full deploy, Update Hub Software, Reset identity) gives the Hub's service
  user Tor's group through a systemd drop-in and adds a cookie-authenticated `ControlPort` when missing,
  so `hainet-core` can publish the creator onion.
* **Not covered:** discoverable without creator mode is not handed over; non-creator community mirroring
  and the discovery cache (Enhancement Plan) are not started; no Hub page status line yet (logs: `HUB_SYNC`).

### 16.60 The Tor service is bound, not only started (`NOSLOP_TOR_BOUND_SERVICE_V1`)

Built 2026-11-24, after two crashes in a Hub-mode device test.

* **The crash.** NoSlop started tor-android's `TorService` with `startService` only. With a Hub linked NoSlop
  runs no foreground service (the Hub is the always-on part), so about a minute after the app left the screen
  Android stopped the service for app idleness ("Stopping service due to app idle: …
  org.torproject.jni.TorService", 14:17:27.903) and 13 ms later libtor aborted the whole app ("FORTIFY:
  pthread_mutex_lock called on a destroyed mutex", in `tor_cond_wait`). `TorService.onDestroy` asks Tor to shut
  down; when Tor's thread finishes it frees its configuration (`mainConfigurationFree`) while worker threads may
  still be waiting on its locks. At 13:22 the same stop had left Tor off without crashing: it is a race.
* **First attempt, withdrawn the same day.** Halting Tor cleanly ourselves 30 s after the app went to the
  background (`SIGNAL HALT`, then `stopTor`) crashed the same way at 14:38:49, 3 s after the halt: any shutdown of
  Tor inside the app's process can abort it.
* **Now.** `startTor` also binds to the Tor service with `BIND_AUTO_CREATE` once it is started, as tor-android's
  Javadoc asks. A service with such a binding is not destroyed by Android's idle stop, so Tor is never torn down
  when the app goes to the background: the cached app is frozen (Android 14+: no CPU, so no battery cost) or, when
  memory is needed, killed outright, which shows no crash dialog. When the app is opened it thaws and Tor carries
  on (or, after a kill, starts as on any launch). `stopTor` (explicit Tor restart in Settings, a backup restore)
  unbinds before stopping the service; those deliberate stops still shut Tor down in-process, as before. A start after Tor's thread ended by itself (FAILED) first releases the old binding, because tor-android's `stopSelf()` cannot destroy a bound service and Tor only starts in the service's `onCreate`.
* Owner decision 2026-11-24 for Hub mode: no foreground service and no notification for this; the Hub keeps the
  creator identity and collects packets for the phone meanwhile.

### 16.61 DMs mirrored to the Hub's Web UI decrypt with the creator keys too (`NOSLOP_HUB_DM_MIRROR_KEYS_V1`)

Found 2026-11-24 (device test: DMs between two phones worked both ways, but the Hub's Web UI showed `...` for every
message). `syncDmsWithHub` decrypts the last 30 messages per contact to mirror them to the Hub (`sync_push_dms`), but
tried only the personal keys and sent `"..."` as the text when that failed. DMs with a contact who knows us as a
creator are encrypted to the creator identity, so all of those arrived as `...`. It now decrypts as
`ChatThreadScreen` does (personal keys, then the creator keys; the contact's Ed25519 key when it has no X25519 key)
and never mirrors a message it cannot decrypt (logged as a count). The Hub replaces the stored `...` rows when the
same message ids are pushed again (`INSERT OR REPLACE`).

### 16.62 DMs typed in the Hub's Web UI (`NOSLOP_HUB_WEBUI_SEND_V1`)

Found 2026-11-24 (device test): a DM typed in the Hub's Web UI to a contact who follows us as a creator never
arrived ("Dropping DM from MCowBQYDK2Vw: no X25519 key on record") and showed on this phone with an attachment that
never downloaded ("MEDIA_REQUEST for null").

* The Web UI only stored the text; `syncPullIncrementalDMsFromHub` later sent it from the **personal** identity,
  which a creator follower does not know. The Hub now sends it itself (HAI-Net `hub::dms::send_from_web_ui`), DM v2
  from the identity the contact knows (`hub_contacts_push`'s `identity`), and lists it with `sent_by_hub: true`.
  This phone keeps a copy (sealed with the keys of the identity that wrote it, the creator keys for a creator
  message) and does not send it again; a message from an older Hub (no flag) is sent from here as before, from the
  identity named as its sender.
* The Hub returned `"mediaId": null` for a text message and `optString` turned it into `"null"`: a phantom
  attachment. Both pulls now ignore `"null"` (and the Hub sends `""`).
* Only our own messages are taken from `sync_pull_dms` now. Since the Hub opens DMs for its Web UI
  (`NOSLOP_HUB_DM_VIEW_V1`) that list also holds contacts' DMs, which reach this phone through the Hub inbox,
  signature-checked. The one-time restore (`syncPullHistoricalDataFromHub`) still takes everything.

### 16.63 A Hub deployment keeps the app in the foreground (`NOSLOP_HUB_DEPLOY_KEEPALIVE_V1`)

Found 2026-11-25: "Update Hub Software" failed ("Deployment failed (exit code -1)" while compiling `hainet-core`)
when the user switched to another app during the update, and succeeded with the app kept on screen. The
deployment runs over this app's SSH session and the build on the Hub runs inside it; once the app left the screen
nothing kept the process in the foreground (with a Hub linked the foreground service is off), Android froze it, the
session dropped and the Hub stopped the build. `SshDeployer.deployHaiNetHub` now starts `NoSlopForegroundService`
for the whole deployment (`startKeepAlive`; its notification and partial wake lock) and stops it afterwards
(`stopKeepAlive`). It leaves the service alone when the user already runs it, and a service that only kept a
deployment alive does not broadcast `USER_EXIT` when it stops; a normal `start` (the user's setting) during a
deployment turns it back into the user's service. Not covered: a deployment interrupted by the network itself
(the build still runs inside the SSH session).

### 16.64 Hub deployments run detached and survive a dropped connection (`NOSLOP_HUB_DEPLOY_DETACHED_V1`)

Found 2026-11-25, two "Update Hub Software" attempts in a row: the first failed with "exit code -1" a few seconds
into compiling `hainet-core` (the SSH channel closed without an exit status), although the build carried on on the
Hub; the second waited for the first build ("Blocking waiting for file lock"), built, then failed with "sudo: A
terminal is required to authenticate": when the first run ended, its cleanup deleted the sudo helpers both runs kept
at the same fixed paths (`~/.hainet_askpass`, `~/.hainet_deploy_tmp/sudo`).

* `SshDeployer` uploads the script over the channel's stdin into an owner-only run folder
  (`~/.hainet_deploy_runs/<id>/deploy.sh`, mode 0600 in 0700; no secret on any command line), starts it detached
  (`setsid nohup`, log in the run folder) and follows the log (`tail --pid -f`). The script deletes its own file
  as it starts. If the connection drops, the app reconnects (the pinned host key is checked again; up to 20
  failed attempts in a row, any progress resets the count) and continues from the last byte it received. The
  result is the script's exit code, written by the runner; exit 99 (existing deployment) works as before. If the
  Hub cannot be reached again, the app says the deployment keeps running there.
* One deployment at a time: the runner holds `flock` on `~/.hainet_deploy.lock`. A new deployment that finds an
  earlier one still running follows that one to its end first, then starts.
* Each run keeps its sudo helpers in its own folder (`$NOSLOP_RUN_DIR`), removed by its exit trap; run folders
  older than two days and uploaded scripts that never started within ten minutes are removed.
* §16.63 (the foreground service during a deployment) still applies: it keeps the app's side running.

Tests: `SshDeployerDetachedTest` (the UTF-8 split of a streamed log, and that no command line carries a secret).

### 16.65 DM deletes are applied, and a cleared chat stays cleared (`NOSLOP_DM_DELETE_SIGNATURE_V1`, `NOSLOP_DM_CLEAR_STICKS_V1`)

Found 2026-11-25 (device test): a message Gabby deleted stayed on this phone, and "Clear Chat" on this phone came
back a minute later, everywhere (phone and the Hub's Web UI).

* **No DM delete was ever applied by the receiver.** Senders (`deleteDirectMessage`, `clearChat`) sign
  `encodeForSigning(messageId, authorId, timestamp)`, which `MeshPacketVerifier` checks; `handleDeleteMessage` then
  re-checked the older `messageId|authorId|timestamp` text, which never verified, and returned false. It now accepts
  either form (WIRE_PROTOCOL_REFERENCE lists the pipe form; both are signed by the author's key).
* **A cleared chat refilled itself.** After a clear the conversation is empty, so the next `requestDmSync` asked the
  contact for everything `since=0`, and the contact (who never applied the deletes, above) sent it all back.
  `clearChat` now stores `dm_cleared_before_<peer>`; `requestDmSync` asks from that time at the earliest, and
  `handleDirectMessage` acknowledges but does not store a one-to-one DM written before it (so a sender re-sending an
  unacknowledged DM stops).
* **The Hub's copy.** `clearChat` also calls `hub_dms_clear {peer, before}`: the Hub removes that conversation from
  its Web UI and its notifications, and ignores older copies afterwards (HAI-Net `NOSLOP_HUB_DM_DELETE_V1`, which
  also applies `DELETE_MESSAGE`s to the Web UI's chat).
* Not changed: group chats (`clearGroupChat`) and what the contact keeps of their own messages.

### 16.66 The Hub link after a long background, DM attachments on the Hub, chat refresh and Tor status (`NOSLOP_HUB_LINK_RESILIENCE_V1`, `NOSLOP_HUB_DM_MEDIA_V1`, `NOSLOP_CHAT_REFRESH_V1`, `NOSLOP_CHAT_TOR_STATUS_V1`)

Found 2026-11-25 (device test, logs of both phones and the Hub): after the app had been in the background, nothing
reached the phone from the Hub for half an hour, and attachments showed in the Hub's Web UI chat only as "open this
conversation on your phone".

* **Split creator onion.** The phone's signed Hub calls gave up on the Hub's onion after 20 s, so with slow circuits
  three background rounds failed within minutes and the phone published the creator onion itself, while the Hub,
  which was up, kept publishing it too. When the phone handed it back, its descriptor was still the newest on the
  directories, so contacts kept reaching the (frozen) phone: Gabby's "SOCKS: Host unreachable" to the creator onion
  until the Hub restarted. Now the onion connection gets 45 s; the creator onion comes back to the phone only after
  three failed rounds *and* 10 minutes without any answer from the Hub (counted from the app's start at the
  earliest); and on hand-back the phone asks the Hub to publish again (`creator_onion_republish`, a fresh
  descriptor). An older Hub does not know the command; nothing else changes there.
* **One failure, not one per call.** After a failed connection to the Hub's onion, the other calls of the same
  background round skip it for 15 s instead of each waiting out its own timeout, and Tor is asked for the Hub's
  current descriptor (`HSFETCH`, at most every 2 minutes). A refresh by the user clears the gap.
* **DM attachments on the Hub.** Every mirrored DM with an attachment (not a picker GIF) is noted; at most once a
  minute the phone asks the Hub which it lacks (`hub_dm_media_info`) and uploads the ones it holds (its own, and
  those it downloaded), as resumable 512 KB chunks (`dm_media_put`, owner-signed), 32 MB per round. The Hub fetches
  a contact's attachments itself from the contact (HAI-Net `NOSLOP_HUB_DM_MEDIA_V1`); the Web UI shows images and
  GIFs, plays audio, voice recordings and video, and offers other files for download.
* **Refresh button in the chat** (`NoSlopViewModel.refreshChat`): starts Tor again when it stopped or failed, pulls
  the Hub's inbox and Web UI messages right away, sends this contact's outbox and asks them for missed DMs; a
  spinner shows while it works (two minutes at most).
* **Tor status in the chat:** while Tor is not ready (after 3 s) a line above the messages says "Connecting to Tor
  network..."; when Tor stopped or failed, it says so with Retry. Existing translated strings, plus "Refresh chat"
  in all 21 languages.
* Not changed: packets, Room schema, the Hub's own `MEDIA_REQUEST` handling for the creator's public media.

### 16.67 Build docs: no GitHub keys for issue reports (2026-11-28)

The **File a Report** screen has posted to the relay (`https://noslop.me/api/relay/github-issue`, with GitHub's "New issue" page in the browser as the fallback; from 0.8.4-alpha private reports go to `/api/relay/private-report`, see `docs/BUILD.md` §6.1) since the token was taken out of the APK (`docs/archived/MustFixBeforeRelease.md`), but `docs/BUILD.md` §6.1 and the build table above still asked for `GITHUB_PAT` and `GITHUB_ASSIGNEE` in `local.properties` (with a real user name as the example). Neither is read by the build or the app; both are gone from the docs, and §6.1 now describes the relay and says to remove the old keys from `local.properties`. No code change.

### 16.68 A new secondary identity reaches the screens (`NOSLOP_BURNABLE_FLOW_V1`)

Built 2026-12-04. `NoSlopRepository.generateBurnableIdentity()` now emits on `identityUpdateFlow` after
`IdentityRepository.generateBurnableIdentity()`, as every other identity change already did. Before, a creator followed in
the same session (which creates the secondary identity) was messaged with it, but the chat screen's `burnableKeys`
stayed null until a restart, so it tried the personal keys only and showed the ciphertext. Tests:
`BurnableIdentityFlowArchitectureTest`.

### 16.69 The mesh listener retries a held port, and the main screen says when messages can't reach you (`NOSLOP_MESH_LISTENER_RETRY_V1`, `NOSLOP_MESH_PROBLEM_BANNER_V1`)

Built 2026-12-04. Follows §16.54 and §16.55.

* **Listener retry.** `MeshTransport.startListening` binds in a job (`listenJob`). A `BindException` (another app holds
  the port) or any other bind error sets `listenerBlocked` and retries every `bindRetryMs` (15 s; a constructor
  parameter, so tests can shorten it) until the bind works or `stopListening` runs. `serverSocket` and `isRunning` are
  `@Volatile`; `stopListening` clears the flag and cancels the job. Before, the `BindException` was logged once
  (§16.55 follow-up) and nothing sent to this node arrived until NoSlop restarted with the port free.
* **Main-screen notice.** `MeshProblemBanner` (in `UnifiedFeedTab`, above the feed) shows "Messages can't reach you:
  another app is using NoSlop's message port {port}. Close that app or restart your phone. NoSlop keeps trying." while
  `NoSlopViewModel.meshListenerBlocked` is true, and the Tor failure message with Retry when Tor is FAILED while Route
  Clearnet via Tor is off (`torDownWithRoutingOff`). With routing on, the blocking Tor overlay already says so. One new
  string, in all 21 languages.

Tests: `MeshListenerRetryTest` (Robolectric: a held port, the retry, the flag), `MeshProblemBannerArchitectureTest`.

### 16.70 The Hub inbox: newest repeat only, throttled DM sync (`NOSLOP_HUB_INBOX_FAST_V1`, `NOSLOP_DM_SYNC_THROTTLE_V1`, `NOSLOP_DM_SYNC_ANSWER_COOLDOWN_V1`, `NOSLOP_DM_DISPLAY_QUIET_V1`)

Built 2026-12-04. Found on the owner's phone after a long time away: 1,260 items in the Hub inbox (§16.58), mostly
`ANNOUNCE_PEER` and `DM_SYNC_REQUEST` repeats, handled one at a time in arrival order; a new follower's request waited
behind them, and each repeat triggered more DM sync traffic.

* **`data/HubInboxPlan.kt`.** Each page of the inbox (up to 200 items, `hub_inbox_pull`) is planned before it is
  handled: for `ANNOUNCE_PEER`, `ANNOUNCE_DISCOVERABLE`, `DM_SYNC_REQUEST` and `TYPING` (`LATEST_ONLY`) only the newest
  item per type and sender is handled; everything else (messages, handshakes, the Hub's
  `creator_follower_accepted` notices) is handled first, in the Hub's order. Every item, skipped or not, is
  acknowledged (`hub_inbox_ack`). Logged as `Hub inbox: skipped N older repeat(s) of announcements and DM sync
  requests`.
* **One round at a time.** `pullHubInbox()` starts the round in the repository scope and joins it; a call while a round
  runs joins that round (`hubInboxLock`, `hubInboxRound`), so a slow page isn't pulled twice.
* **DM sync throttle.** `requestDmSync(peer, minIntervalMs)` skips a request to the same contact within 10 s by
  default. An `ANNOUNCE_PEER` asks for a DM sync at most every 10 minutes
  (`MeshSocialRepository.DM_SYNC_ON_ANNOUNCE_MIN_MS`), or within 10 s when the contact had been offline.
* **DM sync answer cooldown.** `DmPacketHandler.handleDmSyncRequest` doesn't send the same set of messages to the same
  contact again within 5 minutes (`DM_SYNC_ANSWER_COOLDOWN_MS`); a set with a new message goes at once.
* **Quiet display tries.** `CryptoService.decryptDMForDisplay` tries each identity quietly (debug level); the chat logs
  one warning, "A message in this chat could not be decrypted with either identity", only when both fail. Before,
  every message from a creator contact logged a failure for the personal key first.

Device, 2026-12-04: the 1,260 items cleared in 97 s; a new follower was accepted 28 s after its request.
Tests: `HubInboxPlanTest`, `DmSyncAnswerCooldownTest`.

### 16.71 A removed contact stays removed with a Hub linked (`NOSLOP_HUB_CONTACT_REMOVE_V1`)

Built 2026-12-05. The Hub learnt of a removal only at the next 60 s contact push and, until then, kept treating the
contact as an accepted follower of the creator identity: it answered their probes and queued
`creator_follower_accepted` notices, from which the phone re-added them (only BLOCKED was refused). The phone's own
"recently deleted" guard (`GossipService.isPeerRecentlyDeleted`) lived in memory, so a restart forgot it.

* **`MeshSocialRepository.deletePeer`** stores the removal time (`app_settings["deleted_peer_<key>"]`) and, with a Hub
  linked, pushes the contact list at once (`syncPeersWithHub`, a full list; the Hub removes the contact and records
  the time, HAI-Net `hub_contacts_push`).
* **`NoSlopRepository.removedAfter(key, timestamp)`** is true when the contact was removed at or after `timestamp`,
  within 7 days. A Hub follower notice (`recordHubAcceptedFollower`, for a contact not stored) and an unsolicited
  `USER_HANDSHAKE` (`HandshakePacketHandler`, with the in-memory guard) made before the removal are ignored, across
  restarts.
* **A request made after the removal is a deliberate re-follow** and goes through, as on the Hub. Block is the way to
  keep someone out.

Device, 2026-12-05: removed at 19:00:03; contact list on the Hub at 19:00:07; the contact's phone removed us at
19:00:08 (`PEER_REMOVED`); nothing came back over 5 minutes and a restart. Tests: `HubContactRemovalTest`.

### 16.72 Chats keep the order they were written when a contact's clock is wrong (`NOSLOP_DM_CLOCK_ORDER_V1`)

Built 2026-12-05. A DM carries its sender's clock time, sealed into the encryption (the v2 AAD binds it), so it can't
be rewritten, and chats were sorted on it alone. With an emulator 3½ minutes behind, its messages and the phone's
interleaved wrongly.

* **`data/PeerClock.kt`** estimates, per contact, their clock minus ours from traffic that already flows. Each sample
  is a bound that holds however late a packet arrived: a stored DM gives `offset >= sentAt - receivedAt`; an
  authenticated `DM_ACK` (its timestamp is in its AAD), made between our writing the message (`sentAt`) and the ACK
  reaching us (`receivedAt`), gives `ackedAt - receivedAt <= offset <= ackedAt - sentAt`. The estimate is the middle of
  the tightest range of the recent samples; with no upper bound yet, the lower bound when it is positive, else 0.
  Under 1 s counts as 0. A sample that contradicts the older ones (a clock was corrected) drops them.
* **Stored** in `app_settings["dm_clock_<key>"]`: at most 20 samples, none older than 7 days.
  `DmPacketHandler` records a sample before it stores a DM (so the chat's first refresh already places it) and after
  an authenticated ACK; `receiveClock` can be replaced in tests.
* **Shown.** `NoSlopViewModel.chatMessages` sorts the open chat with `PeerClock.sortForDisplay` (unchanged when no
  contact has an offset) and publishes `chatClockOffsets`; `ChatThreadScreen` and `GroupChatThreadScreen` label each
  message with `PeerClock.localTime`. Only the sender's own messages move. Decryption still uses the sealed time.
* A contact can only move their own messages, as they already could by choosing the time. Nothing on the wire or in
  `chat_messages` changed. Packets more than 1 hour off are still dropped (`EnvelopeAuth.MAX_SKEW_MS`).

Device, 2026-12-05, clocks agreeing: −1 s, then 0 s on the phone; +10 s, then +5 s on the emulator (network delay).
Tests: `PeerClockTest`, `DmClockOrderTest`.

### 16.73 A removed contact's old DMs stay off the phone (`NOSLOP_HUB_DM_PULL_GUARD_V1`)

Built 2026-12-05. Found in the §16.71 device test: after a restart and the contact's re-follow, the phone showed the
whole old conversation as unreadable text and re-sent it in a DM sync answer, which the contact refused; the Hub's Web
UI still showed it.

* **Cause.** `syncPullHistoricalDataFromHub` runs once per process and stored every Hub DM the phone didn't have, for
  anyone. Removing a contact never cleared the conversation on the Hub, so after the restart (the contact removed, no
  X25519 key known) it was stored again, sealed with the contact's signing key in place of their encryption key.
* **`NoSlopRepository.hubDmPeer(peer, timestamp)`** returns the contact a Hub DM may be stored under: a current contact
  with an X25519 key, and only for a DM written after any removal (`deleted_peer_<key>`) and any Clear Chat
  (`dm_cleared_before_<key>`). Both Hub pulls (the historical one and `syncPullIncrementalDMsFromHub`, which also
  re-sends older Hubs' Web UI messages) skip anything else.
* **`clearHubConversation`** (`hub_dms_clear`, as Clear Chat uses, §16.65) runs from `deletePeer` with a Hub linked:
  the Hub drops the conversation from its Web UI and ignores older copies. If the Hub can't be reached then, its copy
  stays (it no longer reaches the phone).

Tests: `HubDmPullGuardTest`. Not yet verified on a device.

### 16.74 16 KB memory pages, and the ML Kit leftovers (2026-12-04)

* **16 KB pages.** Checked with `check_elf_alignment.sh` on the APK: every `arm64-v8a` and `x86_64` library is aligned
  to 16 KB (`0x4000`). The 32-bit `libtor` copies are 4 KB aligned, which the rule doesn't cover (it applies to 64-bit
  devices). The app ran on a 16 KB-page emulator image (`system-images;android-36;google_apis_ps16k;x86_64`,
  `adb shell getconf PAGE_SIZE` = 16384): onboarding, Tor and DMs worked. Play Console's own check at upload is still
  to be seen.
* **ML Kit.** ML Kit was removed with C12 (QR scanning is ZXing); its unused entries in `gradle/libs.versions.toml` went
  now.

### 16.75 The article view blocks third-party scripts, iframes and trackers (`NOSLOP_ARTICLE_BLOCKING_V1`)

Built 2026-12-06 (owner decision B, 2026-12-04). Applies only with Route Clearnet via Tor off: with it on,
`ArticleWebViewDialog` shows no web view at all (C04).

* **Before.** The article view had JavaScript off by default, no file or content access, no geolocation and no
  third-party cookies, but a bare `WebViewClient()` that filtered no requests: third-party images, frames and (with
  JavaScript on) scripts and trackers all loaded.
* **`ui/ArticleRequestPolicy.kt`** (plain Kotlin, no Android types) decides each subresource. The page's own site is never
  filtered. A host on `TRACKER_HOSTS` (about 55 ad and analytics hosts; an entry matches itself and its subdomains) is
  blocked whatever the request is for, as long as it is a third party. Other third-party requests are sorted by
  `kindOf`: `Sec-Fetch-Dest` when the engine passes it, else the `Accept` header (images, stylesheets and frames each send
  their own), else the file extension. Images, stylesheets, fonts and audio/video load; scripts, frames and anything of
  unknown kind (XHR, fetch, beacons, a script with no `.js` name) are blocked. Stylesheets and fonts are allowed beyond
  the decision's "images" because most sites load them from a CDN on another domain and render unstyled without them.
* **The site** is an approximation of the registrable domain: the last two labels, or three under a two-letter country
  code whose second level is a common one (`co.uk`, `net.au`, `com.br`). IP literals stand for themselves. No public
  suffix list is shipped; on shared hosts (`github.io`, `blogspot.com`) two sites can count as one.
* **`MediaComponents.ArticleWebViewDialog`.** The client's `shouldInterceptRequest` (a WebView background thread) keeps the
  page's site in an `AtomicReference`, set from each main-frame request, so following a link to another site moves it.
  A blocked request gets an empty `403 Blocked by NoSlop`. One `ARTICLE_VIEW` INFO line when the view closes gives the
  counts (trackers, third-party scripts, frames, other, allowed) with no hosts or URLs; each block is a DEBUG line with
  its kind and reason only.
* **Limits.** Redirects of a subresource are not intercepted again. A service worker started by a page with JavaScript on
  is not filtered. Third-party images still load, so a tracking pixel on a host not in the list gets through. The
  publisher sees the device's IP address, as with any direct request with Route Clearnet via Tor off.

Tests: `ArticleRequestPolicyTest`, `ArticleBlockingArchitectureTest`. Not tried on a device: the owner left it for the
public review (2026-12-06).

### 16.76 The signing fingerprint is published; release notes hold no bare digest (`NOSLOP_RELEASE_NOTES_NO_DIGEST_V1`)

* **Fingerprint.** The GitHub APK's signing certificate, SHA-256 `12:19:FE:23:D8:B7:39:3F:48:28:49:31:CD:44:AA:B7:10:3E:2F:F9:88:53:B9:0B:5B:4C:98:5B:FA:BE:2B:C1` (from `./gradlew signingReport`
  on the release keystore), is in `README.md`, `SECURITY.md`, `docs/TESTER_GUIDE.md` and the release notes, so testers can
  check who signed an APK and not only that the download is intact. The app itself stores no fingerprint: the updater
  compares a download with the installed app's certificate (C23).
* **Release notes.** `UpdateChecker` falls back to `UpdatePolicy.digestIn(release.body)`, the first 64-hex-digit string in
  the release notes, when the `.sha256` asset can't be fetched. The fingerprint without colons would be taken as the
  APK's checksum and every update refused, so the notes carry it with colons only. `ReleaseNotesDigestTest` fails if
  `release-notes.md` holds a bare 64-hex-digit string.

### 16.77 Reddit retired (`NOSLOP_REDDIT_RETIRED_V1`)

Built 2026-12-06. Reddit announced on 2026-09-30 that it would end RSS on 2026-11-13; its feeds answered 404 from then
on (seen on the owner's phone over Tor on 2026-12-04, and reported by feed readers for every kind of Reddit feed). Its
`.json` listings answer "blocked by network security" without a sign-in, it took no new requests for public API access
after 2026-10-31, and its remaining public API access ends in March 2027. No route was left, with or without a user's
own key, so every Reddit request NoSlop made could only fail.

* **Removed:** `feeds/api/RedditApiClient.kt`; the six subreddit feeds and `api-reddit-hot` (now in `retiredSourceIds`);
  the "Reddit" category and its creator suggestions; every Reddit call in `PublicApiService` (the category branches and all
  four user searches); `SearchCursor`'s Reddit cursor (`hasMore` now follows YouTube and the numbered-page sources);
  `FeedParser`'s Reddit branch and `isRedditFeedUrl`; Reddit's host in `SourceHealthRules`; the Reddit fallback of the
  channel search in onboarding and Content Preferences (a failed YouTube channel search now shows nothing, with one WARN
  line); the proxy Worker's `/reddit` route.
* **A saved Reddit selection.** `SourceLibrary.retiredCategories` holds "Reddit", and
  `PreferencesRepository.getUserSelectedCategories` drops it from the saved list and from the active-source fallback.
  Without that, the refresh loop would pass "Reddit" to `PublicApiService`, whose `else` branch searches YouTube and others
  for the category's name. `PublicApiService` also lists "Reddit" in a branch that does nothing, in case anything else
  passes it.
* **Self-Hosting kept its feeds.** Its only RSS sources were r/selfhosted and r/homelab. They are replaced by selfh.st
  (`selfhst-rss`, `https://selfh.st/rss/`) and Jeff Geerling's blog (`jeffgeerling-rss`, `https://www.jeffgeerling.com/blog.xml`),
  both checked as valid RSS 2.0 on 2026-12-06. New library sources are otherwise saved only during onboarding, so
  `savedSourceChanges` takes a `replacedBy` map (`SourceLibrary.replacedSourceIds`): a retired row hands its place to its
  replacements that aren't saved yet, switched on if any row they replace was on. `FeedRepository.syncSavedSources` inserts
  them (`changes.added`) at the start of the next sync.
* **Privacy & Security, Social Clearnet, Lifestyle, Gaming, Automotive, World News, Technology:** they lose their Reddit
  API calls; their RSS feeds and other API sources are unchanged.
* **Kept on purpose:** Reddit posts already stored stay until retention removes them (the "Reddit" label in `FeedCard`,
  the `reddit_` canonical ids in `EngagementRepository`, and the one-off repair queries in `FeedDao` serve them).
* **Text:** "Select creator channels grouped by category or search across YouTube & Reddit." became "… or search
  YouTube." in all 21 languages.

Tests: `RedditRetiredTest` (library, replacements, the saved category, the code and the Worker); `SearchPagingE5sTest`,
`SearchPagingE5s2Test`, `FeedTypeRulesTest`, `HonestUserAgentArchitectureTest` and `CodeHygieneArchitectureTest` lost their
Reddit parts; `proxy/test_worker.mjs` runs its authentication checks on the Jamendo route and checks that `/reddit` is 404.
No packet, Room schema or archive format change.

### 16.78 The update download survives a cache clear; an unread certificate refuses the update (`NOSLOP_UPDATE_DOWNLOAD_DIR_V1`, `NOSLOP_UPDATE_CERT_FAIL_CLOSED_V1`)

Seen 2026-12-06 on the owner's phone, updating 0.8.5-alpha to 0.8.6-alpha, twice: `Download complete (26283541 bytes)`,
`APK checksum verified`, `Skipping cert check (installed=1, archive=0)`, then
`… cache/updates/NoSlop_0.8.6-alpha.apk: open failed: ENOENT`.

* **Cause.** `UpdateManager` downloaded into `cacheDir/updates`. Android may delete cache files at any time when it needs
  space, starting with apps over their cache quota, and the download takes a minute or more over Tor. The file was
  unlinked mid-download: the open `FileOutputStream` kept writing to it, so the streamed SHA-256 matched, but
  `getPackageArchiveInfo` (which reads the path) found no package, and the copy to Download failed. Nothing in the app
  deleted it (`MediaManager.deleteAllMediaFiles` clears `cacheDir` but did not run). Two downloads at once would have
  done the same, since each deletes the file first.
* **Download folder.** `noBackupFilesDir/updates`: never cleared by the system and left out of backups. Other files there
  and the old `cacheDir/updates` are deleted when a download starts.
* **Intact before checking.** `UpdatePolicy.downloadStillIntact(exists, length, bytesWritten)` must hold after the
  download, so the certificate check and the copy read the bytes the checksum saw; otherwise "Download incomplete. Try
  again."
* **One at a time.** An `AtomicBoolean` refuses a second download while one runs (logged; the Save-as placeholder is
  removed); it is cleared in the coroutine's `finally`.
* **Fail closed.** `checkApkCertificate` returns `UpdatePolicy.certCheck(installed, archive)`: `MATCH` only if an archive
  certificate equals one the installed app was signed with (its history, for a rotated key), `MISMATCH` otherwise, and
  `UNREADABLE` when either list is empty or reading throws. Only `MATCH` continues. `UNREADABLE` was a pass until now
  ("Skipping cert check"; the system installer would still have refused a different signer, but the check exists to stop
  such a file before it reaches the Download folder). The new message: "Update REJECTED: NoSlop could not check who signed
  the downloaded file. It has been deleted. Download it from GitHub instead." On Android 9+, an archive with no
  `signingInfo` is read again with `GET_SIGNATURES`.
* **Older versions.** 0.8.5 and 0.8.6 keep the old code, so on a phone short of space their update to 0.8.7 can fail the
  same way; the release notes ask for a manual install once.

Tests: `UpdatePolicyTest` (`certCheck`, `downloadStillIntact`), `UpdateDownloadArchitectureTest`.

### 16.79 Pre-audit cleanup (2026-12-08 – 2026-12-10)

Three pre-audit reports were merged, each finding re-checked against the code at `fdf300a`
(v0.8.7-alpha), and the owner decided the open choices on 2026-12-08. The MVP was out of scope; it
was read only to see which packet types it sends. Delivered as batches 1–6, each built and unit
tested by the owner before the next. Owner decisions are marked **(owner)**.

**Security fixes (batch 1)**

* **QR login signs only Hub session ids** (`NOSLOP_HUB_QR_SESSION_ID_V1`). The identity key signed
  the scanned session id as it was, with no label, so a crafted QR could make it sign a string equal
  to a mesh payload (a comment, a reaction). Both Hub servers issue UUID v4 ids, so
  `HubFeature.isHubSessionId` refuses anything else, in `handleQrLogin` and for the server's id.
  Test: `HubQrSessionIdTest`.
* **WebView allow-list matches on a dot boundary.** `VideoPlayer`'s embed host check used
  `endsWith("archive.org")`, which also let `evilarchive.org` through; now `host == d || host.endsWith(".$d")`.
* **No raw proxy secret.** `PROXY_SEND_LEGACY_SECRET` / `NOSLOP_PROXY_LEGACY_SECRET` and the
  `X-Proxy-Secret` header are removed; only the HMAC signature is sent.
* **Release builds ignore the test-only flags.** `SHOW_SENSITIVE_LOGS` and `AUTOFILL_BACKUP_MNEMONIC`
  are forced to `false` in the release build type, whatever the environment says.
* **Test hooks.** `DbKeyStore.testWrapKeyOverride` removed; the remaining hooks
  (`GroupMessageCrypto.testKeyProviderOverride`, `MeshPacketVerifier.enforce`, the `resetForTesting`
  functions) are `internal`.
* **Redaction.** Log lines that printed a URL next to its redacted form now print only the redacted one.
* **Logger timestamps** use one `SimpleDateFormat` per thread (`ThreadLocal`); the shared instance
  was not thread-safe. (`java.time` needs API 26 or desugaring; `minSdk` is 24.)
* The report's S8 (the Tor check's ipify fallback) was a false positive: that request goes through
  NoSlop's own Tor SOCKS port. No change.

**Protocol (batch 2)** — WIRE_PROTOCOL_REFERENCE §7 has every format.

* **One signed form per type** (`NOSLOP_CANONICAL_SIGNATURES_ONLY_V1`) **(owner: drop all legacy
  forms now)**. Receivers accept only what current Legacy and MVP senders sign. The formats shared
  by sender, handler and `MeshPacketVerifier` live in `mesh/SigningPayloads.kt` (comments, comment
  deletes, reactions, `ANNOUNCE_DISCOVERABLE`, `verifyComment`, the null-safe `verifies`).
  Comment edits now sign the comment's own form, so the signature an edit leaves in the comments
  table still verifies when sync re-serves the comment. `ANNOUNCE_DISCOVERABLE` signs every field
  behind the label `noslop-announce-discoverable-v2`. On the first Tor start,
  `reissueLocalCommentsWithCanonicalSignatures` (with the existing post re-signing) re-signs our own
  comments that carry a retired form, unless they changed since they were read
  (`CommentDao.updateSignatureIfUnchanged`). A peer on an older Legacy version must update before its
  comments, edits, deletes and reactions are accepted. Tests: `CommentSignatureReissueTest`,
  `MeshPacketVerifierTest` (restates each format independently) and the handler tests.
* **v1 DMs refused** (`NOSLOP_V1_DM_REFUSED_V1`) **(owner)**. Received v1 DMs are refused from
  everyone; DMs pulled from a Hub are sealed as v2 in both directions; stored v1 history still opens.
  The `isLegacy` column stays (always false) to avoid a migration. Test: `HubDmSealTest`.
* **`READ_RECEIPT` removed.** Nothing sent it, and its unsigned handler marked any named message read.
* **The metadata reply removed** (`NOSLOP_NO_METADATA_RESPONSE_V1`). A chunk-size-0 `MEDIA_REQUEST`
  is sent by nothing, and the `MEDIA_METADATA_RESPONSE` it got was handled by nothing.
* **Our own content is never dropped** (`NOSLOP_OWN_CONTENT_NEVER_DROPPED_V1`). A post, comment,
  reaction or vote (and their edits and deletes) we write, which the transport could not send because
  sync replies held every circuit, is queued in the persistent outbox for that peer
  (`GossipService.OWN_CONTENT_TYPES`, `NoSlopRepository.enqueueForRetry`); it used to be lost.
  Test: `OwnContentRetryTest`.
* **One inventory reply per peer** (`NOSLOP_ONE_SYNC_REPLY_PER_PEER_V1`). A reply can take minutes on a
  new connection. `PerPeerReplyGate` runs at most one per peer and keeps only the newest request
  waiting. Test: `PerPeerReplyGateTest`.
* **Inventory sync on open is throttled** (`NOSLOP_INVENTORY_SYNC_THROTTLE_V1`). Opening comments or
  refreshing the mesh feed asks a peer again only after 3 minutes
  (`INVENTORY_SYNC_ON_OPEN_MIN_MS`); the request after a handshake and the manual sync are not
  throttled. Test: `InventorySyncThrottleTest`.

**Dead code and settings (batch 3)**

* Verified dead functions, properties, DAO methods, repository facades and settings keys removed,
  with the unreachable Settings branch (screen 9) and the matching test fakes.
* **The "Direct messages" alert switch works** (`NOSLOP_DM_NOTIFICATION_SWITCH_V1`). It was saved but
  never read; it now covers direct and group messages. Test: `DmNotificationSwitchTest`.
* **"Mentions" switch removed** **(owner)**: there is no mention feature.
* **Audio Quality takes effect** (`NOSLOP_AUDIO_QUALITY_V1`, `data/AudioQuality.kt`) **(owner)**. It picks
  the Jamendo encoding and the Internet Archive file for clearnet audio fetched from then on. Podcast
  enclosures and mesh audio have nothing to choose. Test: `AudioQualityTest`.
* **DNS-over-HTTPS fallback removed** (`NOSLOP_NO_DOH_V1`) **(owner)**, with `okhttp-dnsoverhttps`.
  Nothing switched it on. The direct clients use the system resolver.
* **The Saved list keeps its order across restarts** (`NOSLOP_SAVED_ORDER_V1`). The `saved_at_<id>`
  settings were written but never read; they are loaded now, and stale or empty rows are removed.
  Test: `SavedTimestampsTest`.

**Build, resources and translations (batch 4)**

* Unused dependencies removed: appcompat, androidx.webkit, navigation-compose, logging-interceptor,
  lifecycle-viewmodel-compose, ui-tooling-preview, the Compose UI test libraries,
  kotlinx-coroutines-test, unit-test room-testing, a duplicate `ext:junit`, and their catalog entries.
  Espresso became `androidx.test:runner` 1.7.0; `ui-tooling` stays for debug builds.
* Template leftovers removed: `colors.xml`, `backup_rules.xml`, the round launcher icon and its two
  drawables (`roundIcon` removed), the FileProvider `apk_updates` path and a duplicate `xmlns:tools`.
  `MyApplicationTheme` is `NoSlopTheme`, dark scheme only.
* **No phone-to-phone copy** (`NOSLOP_NO_DEVICE_TRANSFER_V1`) **(owner)**. `data_extraction_rules.xml`
  excludes every domain from `cloud-backup` and `device-transfer`; Android 11 and older are covered
  by `allowBackup="false"`. A copied database or media file couldn't be opened anyway: their keys
  never leave the old phone's Keystore. See "Moving to a new phone" in `docs/SUPPORT.md`.
  Test: `DataExtractionRulesTest`.
* 54 translation keys that no code used removed from all 21 languages;
  `TranslationParityTest.everyEnglishKey_isStillUsedByTheApp` keeps it that way.
* `RECEIVE_BOOT_COMPLETED` stays: WorkManager declares it anyway.
* **The presence loop's rubbish dump skips its first pass** (`NOSLOP_RUBBISH_DUMP_NOT_AT_START_V1`).
  It purged non-contact content at :00 and :30 even on the first pass after a start, which made
  `ReplayAndOriginP1Test` fail when run at those minutes; `rubbishDumpDue(nowMs, firstPass)`
  decides **(owner: skip the first pass)**. Test: `RubbishDumpScheduleTest`.
* **The mesh listener clears the "port held" notice before it reports listening**
  (`NOSLOP_LISTENER_STATE_ORDER_V1`), so an observer never sees both. Found as a race in
  `MeshListenerRetryTest`.

**Release diagnostics, updates, YouTube fallback, Hub, duplicates (batch 5)**

* **Debug-only diagnostics** (`NOSLOP_DEBUG_ONLY_DIAGNOSTICS_V1`) **(owner)**. `MainThreadStallMonitor`
  starts in debug builds only, and `AvSyncDiagnostics` logs and attaches its analytics listener only
  there. Its clock-drift resync stays in every build. Release logs no longer have `JANK` lines or
  the per-player `AV_SYNC` timing lines (`warm#N +<n>ms …`). The `AV_SYNC` lines that report a
  resync (`Resync at claim`, `Resync at first READY`, `Audio output changed`, `No first frame`) come
  from `PreloadManager` and `VideoPlayer` and stay in every build (corrected 2026-12-10).
  Test: `DebugOnlyDiagnosticsTest`.
* **The Play build schedules no update check** (`NOSLOP_NO_UPDATE_JOB_ON_PLAY_V1`); one queued
  earlier (`update_check_daily`) is cancelled. Test: `PlayUpdateJobTest`.
* **Invidious/Piped fallback removed** (`NOSLOP_NO_INVIDIOUS_FALLBACK_V1`) **(owner)**.
  `InvidiousApiClient` is deleted. The instances it raced were dead, and with Tor off the race added
  long waits before a video failed. The proxy Worker's `/player` route is removed too
  (`NOSLOP_PROXY_NO_PLAYER_V1`): YouTube's stream URLs are locked to the address that asked, so the
  app never used it. Test: `YouTubeFallbackRemovedTest`; `proxy/test_worker.mjs`.
* **The HUB switch is compile-time** (`NOSLOP_HUB_COMPILE_TIME_V1`) **(owner)**.
  `HubFeature.enabled` is `const val = BuildConfig.ENABLE_HUB`, so R8 strips the Hub code from a
  build without the HUB; `hidesSetting(key, hubBuilt)` keeps the gate testable. `HubClient`'s
  request paths, `SshDeployer.deployHaiNetHub` and `HubSyncWorker` also check it, and
  `MeshSocialRepository.deletePeer` reads the Hub link through the gated repository call. The JSch
  keep rule is conditional (`-if class com.jcraft.jsch.JSch`), so the SSH installer goes too: the
  release APK without the HUB is about 224 KB smaller (545 KB less dex). The Hub installer itself is
  unchanged **(owner)**. Tests: `HubFeatureGateTest` (rewritten), `HubBuildSwitchArchitectureTest`
  (`withoutTheHub_nothingKeepsTheSshInstaller`).
* **Drifted copies merged** (`NOSLOP_ONE_REACTION_TABLE_V1`, `NOSLOP_ONE_ANCHOR_DERIVATION_V1`,
  `NOSLOP_ONE_INVENTORY_HASH_V1`, `NOSLOP_ONE_IDENTITY_VALIDATOR_V1`, `NOSLOP_ONE_BROWSER_UA_V1`).
  One reaction table (`data/Reactions.kt`); clearnet reactions use `ReactionAnchor.forUrl`; one
  `inventoryHash(post)` (`mesh/SyncPayloads.kt`); identity restore runs `validateIdentityObject`;
  `NoSlopUserAgent.BROWSER_MOBILE`; settings keys as constants. Test: `DriftedCopiesMergedTest`.
* **One media classification** (`NOSLOP_ONE_MEDIA_KIND_V1`, `feeds/MediaKind.kt`). The feed builder,
  the type filters, `PreloadManager` and `VideoPlayer` all ask `MediaKind` (video, audio, image,
  article; `streamMimeType`). Test: `MediaKindTest`.
* **`FOLLOW` / `UNFOLLOW` removed** (`NOSLOP_NO_FOLLOW_PROTOCOL_V1`) **(owner)**: the payload, its
  handler, verifier rule and gossip exemptions, both `toggleFollowPeer` and `updateFollowState`.
  Nothing sent these. The `isFollowing` column stays (no schema change). Test:
  `FollowProtocolRemovedTest`.

**Repository hygiene (batch 6)** **(owner)**

* The 237 `// FILE:` header comments removed.
* Ticket codes (C08, D05, R2 …) in about 800 comment lines of app and test code rewritten to say
  what the code does. `NOSLOP_*_V1` markers are kept **(owner)**; the docs still use the codes as
  history.
* `.gitignore` ignores `*.py`, `*.sh`, `*.patch` and `*.diff` in the repository root only, so
  `scripts/` is tracked. 21 internal notes deleted from `docs/archived/` (the nine external reports,
  handoff and must-fix notes, audit and remediation working files, `report_v0.5.6`–`8`); the links
  to them in `PROJECT_STATUS.md`, `PROJECT_STATUS_HISTORY.md`, `migration/README.md` and
  `MustFixBeforeRelease.md` are updated. Test: `RepoHygieneTest`.

**Kept on purpose:** the `SYNC_REQUEST` handler (the MVP sends it), the logged `MEDIA_TRANSFER_ACK`
(sent by both apps), the Reddit label and URL normalisation for Reddit rows still stored until
retention removes them, and `RECEIVE_BOOT_COMPLETED`.

**Wire and storage changes:** packets as listed above; no Room schema or backup archive format
change.

### 16.80 Automated device checks (`scripts/device_checks.sh`, 2026-12-10)

The first part of the Manual Test Check List to be automated: the checks that adb can do without a
person. Since 2026-12-13 it also drives the app itself, so it asks nothing while it runs (it used
to ask the tester to use the app during the recording and to open three screens); what it can't
check is left to the check list, after every automated check. The script is plain bash around `adb` (Android platform-tools);
`aapt2` is used when present to read an APK's package.

1. **Install** (`--apk`): `adb install -r`, which keeps the app's data. A signing-key mismatch stops the
   script; it never uninstalls or clears data. Reports an update over the installed app, or a fresh
   install.
2. **Package flags:** no `ALLOW_BACKUP` (§16.79, `NOSLOP_NO_DEVICE_TRANSFER_V1`). `DEBUGGABLE` decides
   whether the log is held to debug or release rules.
3. **A whole start:** force-stop, clear every log buffer, record `logcat -v threadtime`, start
   `com.noslop.app.MainActivity` in the chosen package, wait for `Tor is READY` (`--tor-wait`, 240 s).
4. **Recording** (`--soak`, 120 s): every ten seconds or so the script reads the screen
   (`uiautomator dump`), closes a pop-up (Remind Me Later, Later, Continue Browsing) or swipes on to
   the next feed item (also through the feed tutorial), so videos start and stop as a person's
   scrolling would make them.
5. **Screens**, opened by the script with taps on the labels' positions from `uiautomator dump`
   (English labels; a screen it can't reach is a SKIP, never a FAIL): the bottom bar shows the HUBs
   tab only in a HUB build; Settings > General, swiped down to the notification switches, shows no
   Mentions switch; then the DMs tab, last, since its tutorial spotlight on a fresh install lets only
   its own targets through, whose window must carry `FLAG_SECURE` (`dumpsys window`). Swipes run
   through the middle of the screen, never from the bottom edge, where the gesture bar would send
   the app home. DMs is tapped on the bottom bar from Settings (Back from a main tab leaves the
   app), and General only when Settings opens on another tab. Every tap goes into `taps.txt` with
   the screen dump it was aimed from; if the app is no longer on screen (`dumpsys activity`), the
   script starts it again and reports that as INFO.

   **`cmd | grep -q` under `set -o pipefail`.** On the owner's first runs, checks 98 and 65 were
   skipped: the tap on General "failed" although the label was found. The script finds a label
   with `grep -o '<node …>' | grep -m1`; `grep -m1` stops at the first match, the first `grep`
   then dies of SIGPIPE (exit 141), and with `pipefail` the whole pipeline counts as failed. Under
   a UTF-8 locale the first `grep` is slow enough for that to happen nearly every time (reproduced
   with the owner's screen dump under `LC_ALL=C.UTF-8`). The script then pressed Back on the
   Settings tab, which closes the app's activity: what looked like the app quitting on its own.
   Both scripts now read every check that stops early through `< <(cmd)`, which pipefail doesn't
   see, instead of a pipe (in `ui_checks.sh` too: device and package checks, the keyboard check,
   the screen dump).
6. **Random taps** (`--monkey N`, off by default, asks for YES): crash or freeze from `monkey`.
7. **The log:** only the checked package's own lines count. Another NoSlop build running beside it
   (a debug build next to the release, say) logs under the same `NoSlop/` tags, so the script keeps
   the process ids of the package and its `<package>:<name>` processes (from `ps` during the run
   and the system's `Start proc` lines) and reads only their lines; it names any other NoSlop
   package that was running. Then: no crash (`Process: <package>,` in `logcat -b crash` or the log)
   or `ANR in <package>`; `Tor is READY` from the app itself; no `Invidious`/`Piped`; in a release
   build no `JANK` lines and no `AV_SYNC` timing lines (` +<n>ms `), and any unredacted URL (a path
   or query after the host; `Logger` keeps only `https://host/…`) listed for a person to judge; in
   a debug build each `Main thread blocked` is a failure, except on an emulator a stall whose top
   frame is `HardwareRenderer.nSyncAndDrawFrame` (the main thread waiting for the emulator's
   software graphics to draw a frame, with no NoSlop code in the stack), which is INFO; how many
   old signatures were re-issued; the most frequent error tags.

Each result is PASS, FAIL, SKIP or INFO with the check list numbers it covers. `report.txt`,
`logcat.txt` and `crash.txt` go to `--out` (default
`docs/testing/reports/<version>/device-checks/<time>-<kind>/`; git keeps only `report.txt`). Exit code 1 when anything failed, 2 when it could not run. BUILD.md §8.0 has the usage and the
owner's step-through release that calls it.

`DeviceChecksScriptTest` holds the texts the script depends on (log lines, packages, the activity,
screen labels and the timing prefix) against the source, so a renamed log line fails a unit test
instead of making the script report the wrong thing.

The UI flows (Maestro) and the two-phone flows followed: §16.81.

### 16.81 UI checks with Maestro (`scripts/ui_checks.sh`, `scripts/maestro/`, 2026-12-12; three devices 2026-12-13)

The second and third parts of the Manual Test Check List to be automated. `scripts/ui_checks.sh`
drives the debug build on emulators with [Maestro](https://maestro.dev) flows and prints PASS / FAIL /
SKIP per step with the check list numbers; each step leaves `<step>.log`, a JUnit `<step>.xml` and
Maestro's screenshots and screen data in `<step>/`, under `--out` (default
`docs/testing/reports/<version>[-mesh-only]/ui-checks/<time>-<suite>/`; git keeps only `report.txt`). It needs `adb`, `maestro` and `python3`.

**One device** (`--suite single`): onboarding from a fresh install (8–12); Settings: Tor active and
Test Tor, the Direct Messages switch, no Mentions switch, Send Chat on Enter, About (14, 15, 63, 64,
98, 102); the feed: items, All / Mesh, the four type filters, a search, History, Refresh Feed (19,
21–24, 46); the Saved order across a restart (45); and screenshots of Settings, Feed and DMs in each
language of `--langs` (97, for a person to look over).

**Two devices** (`--suite pair`), each step waiting for the one before: A's contact card to B, B's
request, A's accept, each sees the other (49, 50, 53); a DM each way and a deleted DM gone on the
other side (57, 61); A's mesh post on B, B's comment reaching A as a notification that opens it (73,
76); A's new display name on B (55). The steps wait up to 8 minutes each over Tor; the full run takes
one to two hours.

**Three devices** (`--suite trio`, `-c SERIAL`; also in `all` when a third emulator runs): a chain
A – B – C where A and B, and B and C, are contacts and A and C are not (made by the same contact-card
steps; in `all` the A – B link from the pair suite is reused). A posts friends-only, then public; B
gets both, C gets the public one through B, and the friends-only one never shows on C, looked for
under "See Old Posts" and on every page for about 2 minutes after the public one arrived (73, 74). B
makes a group with A and C: both accept the invite from Notifications, B's message reaches both, A's
reaches C (members who aren't contacts), B's new title reaches both (67, 68); B removes C, B's next
message reaches A and never C (69); A leaves and the group goes from A's list (71). The rules the
steps hold the app to: `GossipService` doesn't forward friends-only packets and a sync shares them
only between the author and a contact; public posts are passed on hop by hop. 42 steps, about an hour
and a half with a fresh start on all three.

**Safety.** Onboarding runs `launchApp: clearState`, which clears the app's data, so the script runs
only on emulators (or with `--real-devices`) and asks for `WIPE` first. The two- and three-device
suites refuse different builds (`versionName` and `versionCode` must match; `--apk` installs one on
every device used). "Hide messages from screenshots" is turned off only while screenshots are taken
(the language screens, the two- and three-device suites) and on again at the end on every device it
was turned off on; a failure to turn it back on is a FAIL.

**What the flows have to get past** (each found on a real run, `common/ready.yaml` and
`common/start.yaml`):
* the start screen ("Welcome Back") and the "Tor required" dialog, which hide the bottom bar while Tor
  starts (up to 5 minutes; Retry pressed if Tor failed);
* the feed tutorial (swiped through) and the DM tutorial, whose spotlight only lets its own target
  through (`common/skip_dm_tutorial.yaml`: My ID, Share, Add Peer, Gallery, the first discoverable
  node, closing what each opens);
* pop-ups (backup reminder, update notice, break reminder), closed while waiting; the backup
  reminder comes a moment after the feed tutorial is finished (`BackupPromptPolicy`), so
  `common/skip_tutorial.yaml` waits for it, and the post waits close pop-ups every round;
* the Mesh feed lists only posts not yet seen (a post counts as seen once its page has shown), then
  "Nothing New Here" with "See Old Posts": the post waits open "See Old Posts", look through every
  page, and reload by switching to All and back to Mesh;
* text erased backwards from the cursor, which a tap leaves mid-field: renaming taps and erases
  until the field is empty, then checks it holds exactly the new text before saving;
* an open chat (a DM recognised by its "Refresh chat" button, a group chat by "Message Audience:";
  a text field's hint isn't reported reliably) and a keyboard left open (its keys belong to the keyboard app, `…inputmethod…:id/…`; it
  also has a "Settings" button of its own), both left with Back;
* in the two-device suite the app is brought to the front, not restarted (`common/resume.yaml`), so
  Tor and the mesh keep running between steps.

**Three jobs Maestro can't do alone, done by the script:**
* A's contact card reaches B through the screen: A copies it (My ID → Copy Raw), the script pastes
  it into A's own paste field (KEYCODE_PASTE, or the text menu's Paste) and reads it from a
  uiautomator dump; B's flow types it into B's paste field.
* The App Language menu runs to the bottom of the screen, under the gesture bar, and an item scrolled
  out of view reports `[0,0][0,0]`. The script picks a language from the menu by the positions
  uiautomator reports, with slow drags through the middle of the menu (a drag from the gesture bar
  sends the app home; a swipe started on an item can pick it), and after each language puts the app
  back in English through every language's word for Settings, General, "Tor required" and
  "Welcome Back", taken from `assets/languages/`.
* Removing one group member: Maestro's `rightOf` takes any Remove button to the right, also the one in
  another member's row (a run removed A instead of C). The script taps the Remove button on that
  member's own line from a uiautomator dump, checks that only that row went, and the flow then saves.

**The release build.** `--package com.noslop.app` runs the flows against the release APK, which is
what the owner's step-through does (step 8): what ships is what is tested, with R8's shrinking
applied. Such a run ends with check 110: PASS when every step passed, FAIL (suspect R8 if the
debug build passes) when one failed. The flows don't change: labels, ids and the launcher activity
are the same in both builds.

**Speed** (2026-12-13, measured on the owner's three-emulator run: 45 flows, 39 minutes inside
Maestro, 47 minutes in all). Two checks for the keyboard by its ids (`…inputmethod…:id/…`) in
`common/ready.yaml` took about 7 seconds each whenever there was no keyboard, while a check by text
took a fifth of a second: about a quarter of every run. They are gone; `ui_checks.sh` closes a
keyboard over adb before every step, and Back over an open chat closes one first. `ready.yaml` now
leaves the chat, then waits out the start screen and pop-ups only when the bottom bar (its Alerts or
HUBs tab) doesn't show (`common/ready_screen.yaml`). Flows that only wait for something to arrive
(`wait_*`, `group_wait*`, `accept`, `group_accept`) wait half as long (4 minutes, Tor 2) and are
tried twice (`FLOW_TRIES`, default 2), each try from a fresh look at the app; flows that send or
change something are never repeated. The friends-only check on C looks once for 30 seconds instead
of three times (the public post sent after it has already arrived), and a removed member's group
is watched for a minute instead of three. Expected: about a third off the three-emulator run, less
off the others; a step that needed its second try says so in the report.

The first run after that failed at once: A's app was on the home screen when `trio-tor-A` began.
The driver's keyboard check had pressed Back with no keyboard showing, on the Feed tab, which leaves
the app. Its pattern also took the keyboard app's own `mIsInputViewShown=true`, which can stay true
after the keyboard went; until the pipefail fix above the check rarely matched at all, so the
removed `ready.yaml` checks had been doing the work. Now `mInputShown` (input_method's own flag)
decides wherever Android prints it, the other two only where it doesn't (Android 16); after a Back
the driver checks the app is still in front and brings it back if not; and `ready.yaml` starts
every step with `launchApp` (`stopApp: false`), so no step begins on another app's screen.

The Saved order is compared page by page before and after a restart by each item's first three
texts, leaving out what changes between looks (a source status banner, "Buffering", times, counts).

`UiChecksFlowsTest` holds every English label the flows tap or wait for against the app's source,
and checks that every flow a flow runs, and every flow `ui_checks.sh` runs (`single/`, `pair/`,
`trio/`, `common/`), exists, so a renamed label fails a unit test instead of a two-hour run.

Seen on the three-device run, not changed: a public post C gets from someone who isn't its contact
is deleted by the half-hourly clean-up (`purgeOrphanedPeerContent`, xx:00 and xx:30) and comes back
with the next sync from B, so on C it can vanish and return.

Still manual (the Automated column of `docs/testing/CHECKLIST.md` shows which checks are covered, and
how far): the rest of group chats
(avatar and description, adding a member, the invite and leave switches, deleting a group or a
message, Resend Invites), attachments, offline delivery, creator mode and Studio, backup export and import and the move to a
new phone, the Home HUB, sources that need API keys, picture and sound quality, release-only
behaviour beyond the device checks, and the destructive Factory Reset and Burn Creator Identity.

**Stopping a run (2026-12-14).** Maestro is Java and ends normally on Ctrl-C, so the script used to
go on with the next step; the step that was cut off left no result ("Maestro ended without a result"
now) and its screen open, and the next steps failed. `ui_checks.sh` traps Ctrl-C: it stops after the
step on screen, reports the rest as SKIP ("stopped with Ctrl-C"), and still puts the app back in
English and turns "Hide messages from screenshots" on again (`FLOW_AFTER_STOP=1`). A second Ctrl-C
quits at once. `ready.yaml` also closes a "Create Group Chat" dialog a failed step left open.
Notifications are opened by `common/open_notifications.yaml`: the Alerts tab, or the bell on the Feed
page only where HUBs takes the Alerts tab's place (a HUB build); a build without the HUB has no bell, so
the comment (76) and group-invite (67) steps failed there.

**Side by side, and keeping identities (2026-12-15).** The waits dominated a run: Tor took 105–136 s on
each emulator and a contact request about two minutes, one emulator after another. Maestro runs on
several emulators at once (one process each; checked with three). `bg` starts a step, `get_ready` (an
emulator's onboarding, Tor and screenshots allowed) or `reuse_check` in the background with its results
captured; `bg_wait` waits for all of them and reports in the order they were started, so the report
reads the same every time. Two at once on one emulator are refused (`die`: a mistake in the script).
The emulators are set up side by side, and A and C (or B and C) wait together for the same post,
invite, message or new title. With the whole run on three emulators (`NOSLOP_UI_OVERLAP_V1`) the
one-device suite (`one_device`) runs on C in the background while A and B do the pair suite:
`bg_detach` keeps the next `bg_wait` from waiting for it, and `bg_attach` hands it back before the
trio suite, whose results it precedes. C then only waits for Tor (it onboards again only if the
one-device onboarding failed); A onboards in the pair suite. With fewer devices, or one suite, the
one-device suite runs on A as before (B and C getting ready meanwhile). A background job ignores Ctrl-C, as does Maestro under it: the first Ctrl-C lets the
steps running finish and stops after them, the second ends them too (`kill_tree`).
`UiChecksSideBySideTest` runs the script's own bg / bg_wait lines in bash with stub steps.
Settings > Content opens on MEDIA & PRIVACY; `content_groups.yaml` and `mesh_prefs.yaml` scroll to
MESH CONTENT (their first run, in a build without the clearnet, found it below the screen).
Kept identities (`--reuse`) start where the last run left them, which onboarding never did: a display
name in Edit Profile (`rename.yaml` and `group_rename.yaml` erase in up to 12 rounds, since a tap on
the label of a filled field erases only ~4 characters a round), Mesh Preferences chosen by a stopped run
(`mesh_prefs.yaml` clears them first) and older notifications above which a new one goes in
(`group_accept.yaml` and `wait_comment.yaml` scroll up while they wait). `ready.yaml` also leaves Mesh
Preferences and Edit Profile when a failed step left them open.

**Notifications follow the newest** (`NOSLOP_NOTIFICATIONS_NEWEST_V1`). A notification that arrived
while Notifications was open went in above the first card shown, and the list kept that card in
place, so the new one stayed out of sight until the user scrolled up. When the list is at (or next to)
the top it now scrolls to the newest; further down it stays where the user is. Found by the UI checks
(a group invite waited for out of sight). Tested (unit: `NotificationsListArchitectureTest`).

**A name change reaches a contact that missed it** (`NOSLOP_IDENTITY_RESEND_V1`). An `IDENTITY_UPDATE`
(name, picture, bio) went out once and was not retried, and announcements carry no name, so a contact
that couldn't be reached right then kept the old name for good. In a UI run Tor on the renaming phone
failed for two minutes and both sends timed out; B still showed the old name 5 minutes later, though
A's announcements reached it again. `MeshSocialRepository.sendIdentityUpdateTo` sends it again, signed
now, to one contact when that contact comes back: when it asks us for an inventory sync (it does when
we reappear after it had marked us offline) and when it announces itself after we had marked it
offline; with the identity that contact knows (personal or creator), at most every 10 minutes per
contact. Tested (unit: `IdentityResendTest`).
A failed rename on B no longer makes the trio suite connect kept identities again (`--reuse`: they are
never set up fresh, and stay contacts). `--reuse` checks on the phones whether A - B and B - C are
contacts (A and C look for B under MY CONTACTS), whatever the saved state says: a state saved by a run
that stopped part-way said "not contacts" while they were, and connecting contacts again fails. Flows that scroll down a Settings tab to an item scroll up to
it first (optional), as an earlier step can leave the tab scrolled past it.
What a run leaves on the emulators (each letter's name, emulator serial and AVD, and whether A - B and
B - C are contacts) is written to `~/.local/state/noslop/ui-checks-<package>.state`. An identity
belongs to the AVD, not the port. `--reuse` checks each saved identity on its emulator (its name on
its contact card, DMs > My ID, as `name.tripcode`: `common/own_name.yaml`; Edit Profile's Display
Name stays empty until a rename; its contact in the DMs tab, `common/has_contact.yaml`), keeps
what is there, and sets up the rest fresh after asking `WIPE` for those emulators only. The pair suite
renames A back and forth (`…_renamed` and back), so a kept identity can be renamed run after run.
An onboarding that began (the job tells the main run) has cleared that emulator's identity even if
it then failed; one that Ctrl-C stopped before it began has not. `--no-animations` sets the three
animation scales to 0 and puts them back as they were on exit (an EXIT trap: also after Ctrl-C).
Each device's NoSlop log for the whole run goes to `<out>/logcat-<device>.txt` (the app's lines,
crashes, ANRs): Maestro's `device-logcat.txt` holds only its own step, and a trio run lost the
seconds in which B should have passed A's public post on to C, between two steps.

### 16.82 Check list runs (`scripts/checklist.py`, `docs/testing/`, 2026-12-13)

The Manual Test Check List moved into the repository as `docs/testing/CHECKLIST.md` (it was a Sheet
outside it): 113 checks, each with a fixed number, its area, what it needs, what automates it and the
cleanup batch it tests again. The numbers are the ones `device_checks.sh` and `ui_checks.sh` report
by, so they are never reused or renumbered; a new check takes the next free number.

**Automated** is `Device`, `UI` or `Device + UI`, and `; part: …` when the scripts cover only the part
named. 16 checks are covered in full (1, 3, 8, 14, 19, 45, 50, 53, 57, 65, 67, 74, 95, 98, 111, 113)
and 27 in part. When the column was written, the flows were read against each check's full wording:
a check whose flow only opens a screen or tries one of several things it names is marked part.

`scripts/checklist.py` (Python 3, no packages) keeps one run per version,
`docs/testing/runs/<version>.md`: the same table with Result (Pass, Fail, Skipped, Not run), By
(which report, or who and when) and Notes, a count at the top and the reports read. Commands:
`new`, `auto VERSION DIR...`, `ask VERSION [--needs TEXT] [--area TEXT] [--from N] [--all]`,
`set VERSION N RESULT [NOTE]` and `summary VERSION` (exit 0 only when nothing failed and nothing is
open). Every write goes through a temporary file, so a run is never left half-written.

**From the reports.** `auto` reads every `report.txt` under the folders given. A report belongs to
the version its header names: `device_checks.sh` writes the package and version on its second line,
and `ui_checks.sh` now writes the version after the package. An older UI report with no version counts
only inside a folder named after the version. Of each kind of report (device checks of a debug build,
of a release build, UI checks) the newest one that mentions a check decides it: a FAIL there fails
the check, otherwise a PASS passes it, so a failed step passes once a later run passes it. A check
marked part is never passed by a report; the report's result and what is left to check by hand go
into its notes. INFO lines go into the notes too (check 7, say, which the device checks can't
confirm). A result a person gave is never changed by a report.

**By hand.** `ask` shows each check still open (its area, needs, the automated part and the notes so
far) and takes `p`, `f` (with what failed), `s`, Enter to leave it, `b` to go back and `q` to stop. By
is `$NOSLOP_TESTER` (or the login name) and the date.

The owner's `release.sh` runs it from the NoSlop menu (8) and as step 9 of the step-through: the
reports in `docs/testing/reports/<version>[-mesh-only]/` (the build being released), then `ask`,
then the summary, then a commit of the run file with the new `report.txt` files.
**Where test output lives (2026-12-16).** Everything the checks write is under `docs/testing/`
(`docs/testing/README.md`): the run files point only inside the repository. Git keeps each run's
`report.txt` and ignores the rest; `release.sh` never publishes `docs/testing/reports/`. A report.txt
line that names a folder names it relative to the repository (`ui_checks.sh`'s `in_repo`), and
`checklist.py auto` warns when a run file would point outside it. A failed or open check fails the step, which
then needs `RELEASE` typed before publishing.

`ChecklistTest` keeps the list and the scripts in step: the table parses, numbers are unique, every
check has its Needs, the Automated column has its form, every check marked Device or UI has a result
from that script, and every check a script passes or fails is marked (65 aside: `ui_checks.sh` fails
it only when it couldn't turn "Hide messages from screenshots" back on).

**Keeping the checks in step with the app.** The device checks, the UI flows and the check list are
part of every change, like the language files, the unit tests and the docs (CONTRIBUTING.md, "Rules
the project holds to"):

* A label that changes (a button, a tab, a dialog title, a log line the scripts read) changes in the
  flows and scripts that use it. `UiChecksFlowsTest` and `DeviceChecksScriptTest` fail at once when
  one is missing from the app, so run the unit tests before the UI checks.
* A screen whose steps change (a new dialog, a moved button, another tutorial step) gets its flows
  changed, and the UI checks are run on emulators before the change is merged.
* New behaviour gets a check in `docs/testing/CHECKLIST.md` (the next free number), and a flow or a
  device check where one can test it, with its Automated cell saying how far ("part: …").
* A check or a flow that no longer fits the app is changed or removed in the same change, never left
  failing or skipped. `ChecklistTest` holds the list and the scripts to each other.
* Each run's lessons (what a flow had to get past, why a run failed) go into §16.80 – §16.82, so the
  next person doesn't rediscover them.

### 16.83 The clearnet aggregator as a build switch (`NOSLOP_CLEARNET_BUILD_SWITCH_V1`, 2026-12-14)

The owner wanted releases without the clearnet aggregator. `NOSLOP_ENABLE_CLEARNET` (environment
variable or Gradle property, default `true`) becomes `BuildConfig.ENABLE_CLEARNET`, read through
`ClearnetFeature.enabled`, a compile-time constant like `HubFeature.enabled` (§16.40). Every way into
the aggregator stops first with `if (!com.noslop.app.ClearnetFeature.enabled)`, so R8 drops what lies
behind it in a build without it:

* `FeedRepository.refreshFeeds`, `searchCustomFeed`, `searchCustomFeedPage` (the network);
  `isAggregatorEnabled` reads false and `setAggregatorEnabled` does nothing. The user's stored switch
  (`enable_aggregator`) stays, for a later build that has the aggregator (`ClearnetFeature.aggregatorOn`).
* `FeedSyncWorker.doWork`; `NoSlopApp` cancels the `feed_background_sync` job an earlier build queued.
* `NoSlopViewModel`: the aggregator flow starts false, `toggleAggregator`, `triggerBackgroundCreatorPreFetch`
  and `preloadFeedsDuringOnboarding` return at once.
* Search & Filter's channel suggestions (the source list and a YouTube search) are empty.
* Settings: the Clearnet Preferences (`ContentPreferencesScreen`, screen 5) and API Keys (screen 3)
  open only where `ClearnetFeature.enabled`; the About box's source credits too.
* Onboarding pages are chosen by key (`onboardingSteps`): welcome, language, identity, mesh, then
  interests, creators, genres, feeds and mix only with the aggregator.
* The empty feed says "No mesh posts yet" and offers no Turn on button.

**What stays in every build:** the mesh, and the clearnet links contacts share on it, with their
preview and playback (owner decision, 2026-12-14), so the players, `YouTubeInternalClient`'s stream
resolution and `ArticleMetadataResolver` stay. So do the settings that serve them (Media Quality, Route
Clearnet via Tor, Fallback Web Embeds) and the Mesh Filters' incoming clearnet shares; the outgoing
switch shows only with the aggregator, as only its feed shares.

**Settings → Content, regrouped.** MESH CONTENT, in every build: Mesh Preferences (screen 9, §16.84)
and Mesh Filters (screen 7: the broadcast types, now with the banned mesh nodes that sat among the
clearnet preferences; its titles are translated now). CLEARNET AGGREGATOR, only with the aggregator:
the switch, Filtering & Content Mix (the clearnet preferences: feed mix, sources, keywords, categories
and genres, creators, languages, banned channels, cut-off) and API Keys. Then Wellbeing & Limits.

`release.sh` (owner's, outside the repo): `NOSLOP_ENABLE_CLEARNET` next to `NOSLOP_ENABLE_HUB`,
passed to Gradle, shown in titles, toggled with `c` (NoSlop menu) or Settings 6; the environment wins
over the config for one run; a build without clearnet went to `<version>-mesh-only` (since 2026-12-20 every build has its own folder named for its flavour, §15.2); `noslop ui`
passes `--clearnet`. Tested (unit: `ClearnetBuildSwitchArchitectureTest`, `FeedRepositoryTest`).

**The feed tutorial's end** (`NOSLOP_FEED_TUTORIAL_END_V1`). The tutorial slides sit at the top of the
Live Feed and end when the user swipes past the last one. Without the clearnet a new account's feed
has nothing below them (its own posts are not in the Live Feed), so the last slide ("Broadcast to
Mesh") could never be left and hid the empty-feed message. When the last slide is the last item it
shows "Start Exploring" instead of "Swipe up": it completes the tutorial and takes the slides out of
the list. With posts below it nothing changes. `skip_tutorial.yaml` (run now by `tab.yaml` for Feed as
well) and `device_checks.sh` tap it. Found by the trio UI checks on a build without the clearnet
(`post-friends-A` waited for the compose dialog's "Broadcast to Mesh" to go, and the slide's stayed).

### 16.85 YouTube through the visionOS client, with visitor data (`NOSLOP_YT_VISIONOS_V1`, `NOSLOP_YT_VISITOR_DATA_V1`, 2026-12-18)

**Symptom.** From about 2026-12-08 no YouTube video started, with Route Clearnet via Tor on or off. The
pre-audit cleanup (2026-12-08 – 12-10) landed the same days and was suspected; its YouTube changes were
checked line by line and were not the cause: the browser User-Agent it moved into `NoSlopUserAgent` is
the same string, the removed Invidious/Piped fallback only ran with Tor off and every server on its list
was already failing, and the proxy's `/player` route was never used by the app.

**Cause: YouTube changed.** yt-dlp shipped new default clients on 2026-12-06 and client fixes on
2026-12-12. Three probes from the owner's PC on 2026-12-18 (two videos each, the app's own requests):

| Client | Direct (Tor off) | Usable by NoSlop |
|---|---|---|
| `VISIONOS` 1.02 | without visitor data: LOGIN_REQUIRED ("Sign in to confirm you're not a bot"); **with it: OK, HLS** — manifest, 8–17 variants (avc1 + mp4a), segments all 200 | **yes** |
| `ANDROID` 21.26.364 | OK, but 0 `formats`, no HLS, `adaptiveFormats` with no address (SABR only) | no |
| `IOS` 20.10.4 | the same as ANDROID | no |
| `ANDROID_VR` 1.62.27 / 1.65.10 | LOGIN_REQUIRED; with visitor data OK, but its itag 18 answers **403** (PO token) | no |
| `TVHTML5` | LOGIN_REQUIRED (needs the player JavaScript for most videos anyway) | kept as a fallback |
| `TVHTML5_SIMPLY_EMBEDDED_PLAYER` | HTTP 403 from the player endpoint | no |

Over Tor, **7 of 7 exits** refused every client with LOGIN_REQUIRED, with visitor data or without. That is
YouTube refusing Tor exits, not something the app can change. On a phone the same day, about 25 fresh
circuits for three videos were all refused. Since §16.86 YouTube is not asked over Tor at all.

**Fix.**

- **VISIONOS first** (`VISIONOS_CLIENT`): no PO token, no player JavaScript; it is the one client yt-dlp
  asks when it can't run JavaScript (`_DEFAULT_JSLESS_CLIENTS`). Its context is copied from yt-dlp's
  `_base.py`. It has no muxed itag 18/22; its HLS manifest plays through `media3-exoplayer-hls` (§16.12),
  and over Tor the manifest and its segments come through the same isolated circuit as the player call
  (`registerStreamId`, `mediaClientFor`), as the `ip=` lock requires.
- **Visitor data** (`YouTubeVisitorData`): sent as `context.client.visitorData` and `X-Goog-Visitor-Id`.
  It is fetched from `https://www.youtube.com/sw.js_data` (about 3 KB) over the circuit's own client;
  if that fails, the `responseContext.visitorData` of an answer without one is used. Like a cookie it ties
  requests together, so: one per Tor circuit (per video with Tor off), memory only, 30 minutes at most,
  never sent on another circuit, never logged.
- **The roster is VISIONOS and TVHTML5.** ANDROID, IOS, ANDROID_VR and TVHTML5_SIMPLY_EMBEDDED_PLAYER are
  removed: they can only answer OK with nothing playable, or a 403. Over Tor such an OK counts toward
  calling a playable video dead (`MAX_PASSES_WITHOUT_STREAM`), so keeping them was harmful, not neutral.

**When it breaks again,** read the `YT_INTERNAL_API` and `PLAYBACK_DIAG` lines first, then compare yt-dlp's
`INNERTUBE_CLIENTS` (`GVS_PO_TOKEN_POLICY`, `REQUIRE_JS_PLAYER`) and `_DEFAULT_JSLESS_CLIENTS` with this
roster. A client earns its place only when its address serves bytes, not when the player says OK: test
both from a PC before changing the roster. Test: `YouTubeVisionOsTest`.

### 16.105 What the test tools do when a run is cut short (2026-12-26)

* **`NOSLOP_DEVICE_CHECKS_HIDING_V1`** (owner's idea). `ui_checks.sh` turns "Hide messages from screenshots" off for its
  pictures and on again at its end; an aborted run leaves it off, and check 65 then failed on an app that was right.
  `device_checks.sh` reads the switch in Settings > General first. On an emulator it turns it on and notes that. On a
  phone it leaves it and skips check 65. With the switch on and the DMs tab not secure, check 65 fails.
* **`NOSLOP_UI_LANGUAGE_RETRY_V1`**. Maestro's helper on the device can die in the middle of a step ("Device server died
  during 'viewHierarchy'"). Opening the language menu changes nothing, so it is tried again, and the report says so. Steps
  that send or change something are still never repeated. When Maestro's output gives no reason for a failure, the report takes it
  from the JUnit file.
* **`NOSLOP_CHECKLIST_FAIL_FIRST_V1`**. A check's notes start with what failed and in which run: an older report counts for
  a build until a newer one of that build replaces it.
* **`NOSLOP_DEVICE_CHECKS_WHY_V1`**. When the bottom bar doesn't show, the report names the screen in the way, never its text.
* **`NOSLOP_STALE_APK_V1`** (`release.sh`). An APK's earlier build is removed before it is built again: a failed build left it
  in the release folder, listed as ready. A failed build is tried once more, with `--stacktrace`.
* Tests: `DeviceChecksScriptTest`, `MixedBuildsTest`, `UiPageDragTest`.

### 16.104 Video react screen, mesh preferences, side buttons, the first file of a release (2026-12-26)

* **`NOSLOP_REACT_FITS_SCREEN_V1`** (owner's phone: the buttons were off the screen). A Compose `Dialog` with
  `usePlatformDefaultWidth = false` measures its content with the height of the whole display
  (`DialogLayout.internalOnMeasure`, Compose UI 1.7.0). With `decorFitsSystemWindows` left on, Android lays the window
  out between the system bars, so with `targetSdk` 35+ on Android 15+ the content is taller than its window by the
  bars' height and loses its bottom, and `systemBarsPadding()` is 0 inside it. `ReactScreen` turns
  `decorFitsSystemWindows` off and uses `safeDrawingPadding()`. On a screen under 480 dp high two of the hints are left
  out, so that the picture keeps some room. **`NOSLOP_FULL_SCREEN_DIALOGS_V1`:** the same bug
  cut off the Save button of Edit Creator Profile, the end of an article and the bottom of a chat's full-screen video;
  same change. The QR scanner and the zoomed picture keep the old setting (nothing is at their bottom edge).
* **`NOSLOP_REACT_TAP_V1`** (owner request). A tap on the original does what its button does (`ReactRules.onTap`). It
  lies under the camera's picture, which keeps its own tap and drag. At the end of the original both start it again:
  Media3's `play()` does nothing there, so the button used to do nothing, and a recording begun after watching the
  original to its end had a still picture throughout. A play sign shows on the original while it stands still; it is not
  in the video.
* **`NOSLOP_SIDE_BUTTONS_FIT_V1`**. "Video react" made the column at a slide's right edge one button longer, six on
  your own mesh video. On a phone under about 800 dp high, with reactions on the post, the last ones (Edit, Delete) no
  longer fitted. `SideButtonSize` picks the largest of three sizes that fits.
* **`NOSLOP_MESH_UNKNOWN_TOPICS_V1`** (owner's question: does the topic filter catch friends, or people who aren't
  creators?). Friends: no, contacts were always exempt. Others: yes. Only a creator node can announce topics, so with any
  preference set every public post by a person who isn't a creator was dropped and not passed on, as were those of
  creators on 0.8.8-alpha or older and of creators a Home HUB hosts (it announces without topics, §16.84).
  `MeshTopics.keepsPost` now filters only authors known to have topics, and `listsNode` follows the same rule. A friend's
  creator identity is a different key, which the app can't tie to the friend: its public posts are filtered as any creator's.
* **`NOSLOP_FIRST_ASSET_V1`**. GitHub lists a release's files by name, not in upload order. The first APK of v0.8.9-alpha
  was therefore `…-debug-Clearnet.apk`: apps on 0.8.8-alpha or older chose it as their update and refused it (another
  signing key), and noslop.me offered it for download. `release.sh` now also uploads
  `NoSlop-<version>-app-update.apk`, a copy of the HUB + Clearnet release APK whose name comes first, and then checks
  what GitHub lists first. Apps from 0.8.9-alpha on don't look at it (`UpdatePolicy.chooseFiles`). The website picks
  builds by name.
* **Unit tests of the Play flavour.** Three tests assumed the GitHub build and failed in `testPlayDebugUnitTest`
  (YouTube in the build, Opt-in Transparency).
* Tests: `ReactRulesTest`, `FullScreenDialogsTest`, `SideButtonSizeTest`, `MeshTopicsTest`, `UpdatePolicyTest`; UI check 133. Checks 134 to 138.

### 16.103 Video reactions, and no YouTube in the Play build (2026-12-25)

* **`NOSLOP_REACT_VIDEO_V1`** (owner request). "Video react" on any slide that plays video or sound, clearnet or mesh
  (`ReactRules.kindOf`): not on mesh media that isn't downloaded yet, nor on YouTube where it can't play. `ReactScreen`
  shows the original with the camera as a smaller picture on it, which can be dragged at any time and changes sides
  with a tap. The original starts with the recording and can be paused and resumed meanwhile. At most 3 minutes.
  * **How it is made.** Only the camera is recorded (CameraX). Each start, pause and stall of the original is noted
    with the recording's time, with a picture of it where it stands; `ReactTimeline.parts` turns the notes into played
    parts and still pictures, always exactly as long as the recording. `ReactionRenderer` then puts the two together
    in a Media3 composition: the camera is the first sequence (on top, and its frames are the video's), the original
    the second, silent where it stood; `VideoCompositorSettings` moves the camera as it was moved. H.264 at 1.3, 2.8
    or 5 Mbit/s by Video Quality, so the post window doesn't compress it again.
  * **The original** is opened as its slide opens it: same resolver, same client (Tor or not), same local server for
    encrypted files. A clearnet stream is kept in a `SimpleCache` until the reaction is made, so most of it isn't
    loaded twice; mesh media is not, as that would put a plain copy of an encrypted file on the phone. Everything
    temporary is deleted when the screen closes, or after a day if the app was killed.
  * **The microphone** is the phone's own, whatever Use Bluetooth Microphone says: a Bluetooth headset can't play in
    full quality while its microphone is used. Without headphones the screen warns that the original is recorded too.
  * **Privacy.** A reaction carries a copy of the original. A reaction to a friends-only post is friends-only, also when
    edited later, so it reaches friends of the author's friends and no further: such a reaction can't be reacted to.
    It is recognised by its media id (`react_friends_`), so nothing changed in the protocol. An app from before this
    version has no reactions to make, and shows them as ordinary videos.
  * Tests: `ReactTimelineTest`, `ReactRulesTest`. Not covered by them: the camera and Media3 themselves (check 128 to 131).
* **`NOSLOP_PLAY_NO_YOUTUBE_V1`** (owner decision). `ENABLE_YOUTUBE` is false in the `play` flavour: `YouTubeRoute`
  answers "not available" whatever the route, YouTube Search is not in the source library and a saved row of it is
  removed, channel search returns nothing, and a YouTube link from a contact says that it can't be played.
* **Opt-in Transparency** is not in the Play build either: community-flagged posts are always covered there.

### 16.102 Popout player, Bluetooth microphone, content lock in the Play build (2026-12-25)

* **`NOSLOP_VIDEO_POPOUT_V1`** (owner request). Android's picture-in-picture for the video playing in the feed:
  Settings > Content > Popout Player, on by default. Android 12+ opens the window itself (auto-enter, kept up to
  date by `VideoPopout.Host`); Android 8 to 11 through `onUserLeaveHint`, not when our own file picker or share
  sheet opens. Only a feed video that is on screen and not paused; audio, web embeds, chats and other tabs stay out.
  In the window the activity shows a texture with the same player; the slide's own view lets go of it and takes it
  back afterwards. Under the window the app keeps the size and orientation it had (`VideoPopout.KeepsItsSize`):
  in the owner's first try the feed was laid out in the small window, less its bars, jumped 11 slides ahead and
  recorded them as swiped away. Play/pause goes through the slide's own pause. Closing the window pauses the video, also with
  Play Outside App on. Tests: `VideoPopoutTest`.
* **`NOSLOP_BLUETOOTH_MIC_V1`** (owner request). Videos are recorded with a connected Bluetooth headset (SCO or LE
  Audio): Settings > Content > Use Bluetooth Microphone, on by default. The headset's call channel opens when the
  countdown starts and closes when the recording ends. CameraX's camcorder source always means the phone's own
  microphone, so the recorder gets the plain microphone source; CameraX 1.5 keeps that setter library-only, so it is
  called by name (kept in `proguard-rules.pro`, checked by `BluetoothMicTest`). Any failure falls back to the phone's
  microphone. New install-time permission: `MODIFY_AUDIO_SETTINGS`. A headset that offers both is recorded over LE
  Audio, not SCO; SCO carries speech only (8 or 16 kHz), which no setting of the recording can improve.
* **`NOSLOP_RECORDING_SOUND_V1`** (owner request). CameraX encoded a recording's sound with the phone profile's
  bitrate (96 kbit/s on many phones). Settings > Content > Recording Sound Quality (`recordingSoundQuality`, apart from the
  Audio Quality of what is played) sets the least: High, the default, 256, Medium 192 kbit/s, Low leaves it to the phone; a phone that uses more keeps it. `VideoCompressor` copies the sound (Media3 transmuxes
  AAC to AAC), so it isn't compressed twice. CameraX 1.5 keeps the setting library-only (public from 1.7):
  `RecordingSound` reaches it through the builder's field, kept in `proguard-rules.pro`. Tests: `RecordingSoundTest`.
* **`NOSLOP_PLAY_CONTENT_LOCK_V1`** (owner decision). In the `play` flavour (`LOCK_CONTENT_FILTERS`) adult and
  religious content always stays out: no switches, a line that says so, "nude, porn, nsfw, sex" shown as fixed
  keywords, and saved or restored choices ignored (`PreferencesRepository`). The GitHub build keeps every filter
  adjustable (§16.96). It covers the clearnet aggregator, not what people post on the mesh.

### 16.101 The build has a name, and a linked Hub isn't forgotten (2026-12-25)

* **`NOSLOP_BUILD_NAME_V1`** (owner request). About NoSlop shows "Build: Mesh", "Mesh + HUB", "Mesh + Clearnet"
  or "Mesh + HUB + Clearnet", with "(debug)" on debug builds (`UpdatePolicy.buildName`). The first log line and
  bug reports carry the same name.
* **`NOSLOP_HUB_BUILD_NOTICE_V1`.** The owner's node, linked to a Home HUB, was updated from a HUB build to the
  debug Clearnet build. DMs to it were sent without error and never answered: the Hub still published the
  node's onion addresses and took the DMs in, and this build has no code to fetch them. A build without the HUB
  now says so at each start while a link is stored (`hubLinkWithoutHubBuild`, `HubBuildNotice`). "Don't show
  again" lasts until a HUB build runs. The Hub itself isn't contacted.
* **To recover:** install a HUB build over it. The Hub hands over what it kept, and senders repeat what was
  never confirmed.
* Tests: `UpdatePolicyTest`, `HubFeatureGateTest`, `HubBuildSwitchArchitectureTest`; the UI checks' settings step.

### 16.100 Removing a contact is repeated until the other phone confirms it (2026-12-24)

* **`NOSLOP_REMOVAL_CONFIRMED_V1`** (owner request). `PEER_REMOVED` was sent once: if that connection failed, the
  other phone kept the contact for good. `RemovalNotices` now keeps it (setting `removal_notices`, so a restart
  doesn't lose it) and sends it again until the other phone answers `PEER_REMOVED_ACK`.
* **When:** after 30 s, 1, 2, 5, 10 and 30 min, 1 h, then every 3 h, and as soon as an authenticated packet
  from that person arrives (`GossipService.onHeardFrom`): they still have us, since their phone writes. At most
  every 15 s.
* **Final limit:** 7 days (as an undelivered DM), or 10 deliveries without an answer (a version from before the
  answer existed). It also ends at once when they are a contact again or a request between us is open, when they
  removed us too, when we ban them, and when the identity they knew is gone.
* **The confirmation** comes back on the same connection, as the answer to a contact request does; the sender
  waits up to 10 s for it. The notice repeats the same signed time, and a phone that already acted on it
  (`removed_by_<key>`) only confirms again. So a late repeat can't remove someone who has connected again since.
* The notice goes straight to its target. Its old gossip fallback never worked: a relayed copy names the relaying
  node as sender and is refused. The wire change is additive (`docs/WIRE_PROTOCOL_REFERENCE.md`).
* Tests: `RemovalNoticesTest`, `PeerRemovedConfirmTest`; on emulators `relay-C-gone-on-B` (54).

### 16.99 UI checks with a different build on each emulator (2026-12-24)

* **`NOSLOP_UI_MIXED_BUILDS_V1`** (`scripts/ui_checks.sh`). `--build-a/-b/-c` with `--apk-a/-b/-c` puts a
  build of its own on each of three emulators. What depends on the clearnet aggregator (onboarding, Settings >
  Content, the feed) follows each device's build. `--one-device A,B,C` runs the one-device checks on all three:
  A and B side by side before the two-device suite, C beside it; the language screenshots on C only.
* **Every build relays, so every build is checked for it.** In the chain A - B - C only B passes posts on. A
  last part, only with a build per device, has C remove B (check 54: gone on both phones), connects C to A, and
  waits for B's public post on C: only A can bring it. If C can't remove B, C starts over with a new identity,
  so that A is still checked.
* `common/wait_tor.yaml` scrolls up to the Tor status first. Settings' tabs share one scroll position, and on A
  and B the one-device checks now end scrolled down in Settings > Content: the first mixed round (2026-12-25)
  reported "Active Tor Proxy" missing on both while Tor was connected.
* `common/hide_keyboard.yaml` closes the keyboard in every flow: one that still shows 0.3 s after Back is no
  failure (`relay-request-C-to-A` on the slow C, 2026-12-25), since the step after it waits for its own button.
* **`NOSLOP_UI_SEND_NO_BACK_V1`**: `pair/send_request.yaml` waits for the scanner to close after Send Request
  instead of pressing Back when it still shows. The app closes it by itself, so a Back pressed while it was
  closing could land on the DMs tab and leave it, and "SENT REQUESTS" was never found.
* **`NOSLOP_UI_RELAY_ALONE_V1`**: `--suite relay` runs only the part with A in the middle, from fresh identities
  (`release.sh`: `noslop mixed 1 relay`, or menu `u`), so that a failure there doesn't cost its whole round.
* Each result ends with its device, build and suite (`[B: HUB, pair]`). `scripts/checklist.py` counts it for
  that build. Of a mixed round and a run of that build alone, the newer one that mentions a check decides it;
  the two rounds of a mixed run never replace each other. Check 110 is answered for each build.
* **`NOSLOP_MIXED_ROUNDS_V1`** (the owner's `release.sh`): the two rounds, as menu `m` (the step-through with
  them) and `u` (only the rounds). `s` and `7`, the same build on every emulator, are unchanged. Owner request.
* Tests: `MixedBuildsTest`, and the existing tests of the scripts.

### 16.98 A new name reaches a contact that missed it while online (2026-12-24)

* **`NOSLOP_IDENTITY_MISSED_V1`.** In the seventh run's HUB + Clearnet build B never showed A's new name (55).
  An `IDENTITY_UPDATE` got one connection per contact. `NOSLOP_IDENTITY_RESEND_V1` (§16.81) sends it again
  only to a contact that had been marked offline, and at most every 10 minutes, which a new contact uses
  up when it connects; one failed connection to a contact that stayed online left the old name.
* A contact the update could not be sent to is now remembered (`app_settings["identity_update_missed"]`, so
  a restart doesn't lose it) and gets our current identity, signed anew, the next time it is reached or
  heard from (`GossipService.recordSendSuccess`), not more than once in 15 s until it is sent. Not the
  outbox: receivers ignore an update older than 5 minutes. Which identity a contact gets is decided as
  before (`IdentityRouter.forPeer`). The wire format is unchanged. Tests: `IdentityMissedTest`.

### 16.97 Sixth run: one step failed in four builds (2026-12-24)

Unit tests, all eight APKs and the release device checks passed; the UI checks passed in mesh only, HUB and
HUB + Clearnet, and in Clearnet all but `mesh-preferences`. No app code changed after this run.

* **`NOSLOP_UI_LONG_WAITS_V1`.** `mesh-preferences` ran out of 45 s with "Tags you follow" on screen: on C a
  tap took 40 to 50 s. Every wait of the one-device flows is 120 s now; it ends when the text shows.
* **`NOSLOP_START_STALLS_V1`.** Check 19 failed on three debug builds for four stalls of 0.6 to 1.5 s, all
  within 7 s of the start, all in Android's own layout and drawing. On an emulator such a stall (first 10 s,
  under 2 s) is reported as INFO; on a phone, later, or longer it still fails.
* **`NOSLOP_CHECKLIST_STALE_FAIL_V1`.** Check 65 was listed as failed from the day before: the UI checks
  only wrote its failures, and the check list takes the newest report that mentions a check. A good result
  is written as INFO now, for 65 and 113.
* The relay retry (§16.94) was not needed in this run: every relayed post arrived on the first attempt.
* Tests: `TestScriptsOnSlowEmulatorTest`, `MeshPrefsCleanupTest`, `SavedFlowSwipeTest`.

### 16.96 Every content filter is the user's; religious content is off by default (2026-12-24)

**Owner decision (2026-12-24).** NoSlop leaves religious content out by default, of every religion alike, and
every filter must be adjustable in Settings, so that whoever wants religious content can have it. No faith is
singled out: the Archive's default audio used to ask for no Quran recitations only, which was never intended.

* **`NOSLOP_ALL_FILTERS_ADJUSTABLE_V1`.** `feeds/SourceFilters` holds the four switches under Settings >
  Content > Filtering & Content Mix, all on by default, read before every sync and search:
  * `religion`: the religious keywords (`DEFAULT_RELIGIOUS_KEYWORDS`, their own list, shown and removable on
    the same screen) and, in the Internet Archive's default lists, its collections `spiritualityandreligion`,
    `opensource_religionvideo`, `audio_religion` and `audio_sermons`;
  * `adult`: Flickr's adult-word rule (`FlickrTagFeed.isMature`) and Openverse's `mature` parameter;
  * `archivePlayedDown` (§16.95);
  * `archiveYouTubeCopies`: machine-made YouTube copies on the Internet Archive.
* **What counts as religious content:** scripture, sermons, worship and recitation. News, history and names
  stay: words such as church, islam, christian, prayer or ramadan are not on the list, on purpose. A filter by
  words can miss content that uses none of them. The keywords also apply to searches and stored items (§16.95).
* **Rule for new code:** a content filter needs a switch or a visible keyword;
  `VisibleFiltersArchitectureTest` checks that each `SourceFilters` field has one. Not content filters, and
  fixed: YouTube and other hosts that refuse Tor are not asked through it, and duplicates are merged.
* Mesh posts are not affected; they follow Mesh Preferences and Mesh Filters.
* Keywords now match in Chinese and Japanese (no spaces between words) and before Korean particles.
* Tests: `ReligiousKeywordsTest` (also: no built-in source or suggested creator is hidden by a default),
  `KeywordFilterTest`, `PreferencesRepositoryTest`, `InternetArchiveClientTest`. Check 123.

### 16.95 Every keyword filter is visible and removable (2026-12-24)

* **`NOSLOP_VISIBLE_FILTERS_V1`** (owner: show the filters and let people remove them). Eight words
  (`nude, porn, murder, rape, gore, nsfw, sex, kill`) were applied to every clearnet item without being
  shown, so "To Kill a Mockingbird" could never appear. They are now ordinary entries of the
  negative keywords: Settings > Content > Filtering & Content Mix shows each as a chip that a tap removes,
  with a field to add more and Restore default filters. A list saved before gets the eight words and the
  new phrases added once (`negative_keywords_all_visible`), so an upgrade filters what it filtered.
* **Stored items.** The keywords used to act only on what was fetched later. The feed, its type filters and
  searches now also leave out stored items (`KeywordFilter`, one verdict per item);
  they return when the keyword is removed. History, Liked, Saved and My Content show everything.
* **New defaults** are exact titles and one slur, not topics: `traces of death`, `banned from television`
  (footage of real deaths), `europa the last battle` (neo-Nazi propaganda), `holohoax`. The words of a
  phrase may be separated by any punctuation.
* **`NOSLOP_ARCHIVE_PLAYED_DOWN_V1`.** The default Internet Archive videos are its most downloaded
  documentaries and lectures; "Europa: The Last Battle" was 11th and came up on all three test emulators.
  Curated collections alone would have lost The Internet's Own Boy, a community upload. The query instead
  leaves out the Archive's own `deemphasize` and `loggedin` collections, for the default videos and audio
  only, never for searches. A switch on the same screen, on by default.
* The filters that were still built in became switches the same day (§16.96).
* `ChecklistTest` allows `ui_checks.sh` to fail 113 (§16.93). Tests: `KeywordFilterTest`,
  `VisibleFiltersArchitectureTest`, `PreferencesRepositoryTest`, `InternetArchiveClientTest`. Check 123.

### 16.94 Relayed content waits for a contact that can't be reached (2026-12-24)

* **`NOSLOP_RELAY_RETRY_V1`.** In the fifth run (HUB + Clearnet) A's public post never reached C through B.
  B's log: relayed at 22:14:33, "Connect timed out" at 22:14:48, and at 22:15:01 a presence packet to C went
  through. A relay got one attempt; only what we write ourselves was queued
  (`NOSLOP_OWN_CONTENT_NEVER_DROPPED_V1`). C would have had it at its next inventory sync, which a contact
  that stays online doesn't ask for by itself.
* Relayed posts, comments, reactions and votes, with their edits and deletes
  (`GossipService.OWN_CONTENT_TYPES`), that could not be sent now wait in `mesh/RelayRetryQueue` and go out,
  oldest first, the next time that contact is reached or heard from (`recordSendSuccess`; presence goes out
  every 60 s). A contact in cooldown gets them the same way instead of being skipped.
* **Not the DM outbox.** Relayed content is written by others, so it is held in memory only, never written
  to disk, and limited: 50 packets per contact, 512 K characters each, 4 M in total, one hour. It never
  delays our own messages. A failed attempt is not repeated within 15 s.
* Friends-only content is still never relayed. A delete that arrives before its post is remembered by the
  receiver as before. The wire format is unchanged. Tests: `RelayRetryQueueTest`, `RelayRetryTest`.

### 16.93 Fifth run: short swipes on a slow emulator (2026-12-23)

Mesh only and HUB passed all 61 UI steps again. Both Clearnet builds failed on C (drawing in software):

* **`NOSLOP_UI_PAGE_DRAG_V1`.** Maestro's `direction: UP` drags from 50% to 10% of the screen. The feed's
  `VerticalPager` turns past half a page, or on a fast flick; with C starved the flick was too slow, and
  C stayed on the feed tutorial (slide 3 of 5, 48 swipes in a row), so "Save" never showed: `feed` and
  `saved-save` failed after 11 minutes each. `skip_tutorial.yaml`, `feed.yaml`, `saved_a.yaml` and
  `wait_post.yaml` now drag from 75% to 10%, which turns the page at any speed. The earlier
  `saved-save` failures (§16.88) fit the same short swipe. Tests: `UiPageDragTest`, `SavedFlowSwipeTest`.
* **`NOSLOP_UI_ANR_V1`.** `card-C` failed behind Android's "NoSlop isn't responding" (7 s in one tap).
  Android measured 45% of the time stalled on disk and 22% on memory, with the software display process
  at 85% of a core. `ready_screen.yaml` answers Wait, and `ui_checks.sh` fails 113 for every device whose
  log has an ANR, so a freeze is never hidden. Copying the contact card changes nothing in the app, so
  that step is tried once more, and `ready.yaml` leaves an open scanner or paste box.
* **`mesh-preferences`** ran out of 15 s with commands taking 12–24 s: its waits are 45 s now.
* `public-post-relayed-to-C` (73) in HUB + Clearnet: a relay that was lost, see §16.94.

### 16.92 Fourth run: mesh only and HUB clean (2026-12-22)

Emulators drawing in software (`-gpu swiftshader_indirect`, after the GPU fell off the bus in §16.91):
mesh only and HUB passed all 61 UI steps. In the Clearnet build `mesh-preferences` (117) ran out of
its 15 s to find the saved tag (one command took up to 20 s) after saving its choices, so C kept a
topic filter, and at 16:22 C's firewall dropped A's relayed post ("its topics don't match"): 73 failed
as a consequence. **`NOSLOP_MESH_PREFS_CLEANUP_V1`:** the step waits 45 s, and when it fails
`ui_checks.sh` runs `single/mesh_prefs_clear.yaml` (Clear Choices, Save) on that device, or reports
that preferences may still be set. Test: `MeshPrefsCleanupTest`. The HUB + Clearnet build's failures
(a DM reply, the relay, both group invites) came while the laptop's internet was away.

### 16.91 Third run on three emulators (2026-12-22)

With the DM label fixed, all two-device steps ran on three emulators for the first time; mesh only and
HUB passed everything but the items below, then the laptop's emulators went down during the Clearnet
build (all three disconnected; 4.8 GB of swap in use and a kernel error at 13:53).

* **`NOSLOP_UI_COMMENTS_SHEET_V1`.** `rename-on-B` (55) failed in both builds: `comment-B` leaves B in
  the "Mesh Comments" sheet, and `common/ready.yaml` didn't close it, so the wait for the bottom bar ran
  out. ready.yaml now closes that sheet with Back too. Test: `ReadyClosesCommentsSheetTest`.
* **`group-A-msg-on-C` (67), once:** not the app. C's Tor reached nothing from 12:19 to 12:26 (even
  check.torproject.org timed out), while A's sends to C timed out and went to the outbox. The laptop
  was overloaded, an hour before its emulators went down.
* **Debug stalls (#19), 2 of 4 debug builds:** both in Android's own code (building a cancellation
  message at start, measuring text while drawing) on a starved emulator; no NoSlop frame.

### 16.90 Second run on three emulators: DM label, Maestro driver, language load (2026-12-21)

* **`NOSLOP_DM_STATUS_A11Y_V2`.** With V1 the merged row (time + tick) was in the tree but ended where
  React's enlarged touch area starts; the tick, drawn past that edge, and its "Delivered" were still
  missing. The row now sets its own label with `clearAndSetSemantics`: "21:33, Delivered" (or Sending…,
  Sent, "Not delivered. Tap to retry"); a failed message's retry is the row's click action, so TalkBack
  can still retry. `pair/send_dm.yaml` waits for `".*, Delivered"`. Test: `DmStatusA11yTest`.
* **`NOSLOP_UI_DRIVER_RETRY_V1`.** `tor-B` failed in 184 ms: Maestro's on-device driver didn't start,
  and on the retry its device server died during `deviceInfo`, before the flow's first command.
  `ui_checks.sh` runs any flow again (after 15 s, at most twice) when its log shows one of those two
  messages; nothing in the app was touched, so sending flows are safe to repeat then.
* **`NOSLOP_LANG_LOAD_OFF_MAIN_V1`.** One of the debug device checks' stalls (#19) was
  `LanguageManager.loadLanguage` reading and parsing the language file on the main thread (~600 ms at
  start). The ViewModel's two calls run it on `Dispatchers.IO`; `translations` is `@Volatile`. The
  other stalls in that run were in Android's own drawing code on a busy emulator. Test:
  `LanguageLoadOffMainTest`.
* **`NOSLOP_RELAYED_PUBLIC_KEPT_V1`** (#73, failed in HUB + Clearnet): C stored A's post at 01:30:46
  and the half-hourly rubbish dump (`purgeOrphanedPeerContent`, 65 s window at xx:00 / xx:30) deleted
  it at 01:30:49, as A is not C's contact; every public post a contact passed on was lost that way
  within 30 minutes. The owner chose to keep them: the dump now keeps a non-contact's post when it is
  public, stamped within the last 30 days (and at most a day ahead), and its author uses neither a
  contact's name nor ours (`keepsStrangersPost`). Friends-only and private posts from non-contacts,
  older ones and look-alike names are still deleted. Mesh posts have no other age limit, so the 30
  days also bound the table. Test: `ContactVerificationD10bTest.orphanPurge_keepsARecentRelayedPublicPost_only`.

### 16.89 "Delivered" readable by accessibility (`NOSLOP_DM_STATUS_A11Y_V1`, 2026-12-20)

With A's network back, `dm-B-sends` (57) still failed in every build: B's log shows the DM_ACK 4 s after
sending ("Marked DELIVERED") and the screenshot shows the double tick, but the screen's accessibility
tree held no "Delivered" at all — only the time and the React / Reply buttons. The 12 dp status icon
(`contentDescription = "Delivered"`) sits right beside React's enlarged 48 dp touch area and was left
out, so TalkBack users never heard the delivery state either. In `ChatThreadScreen` the time and the
status icon now sit in one row with `semantics(mergeDescendants = true)`: one item read as the time
plus "Sending…", "Sent", "Delivered" or "Not delivered. Tap to retry" (the retry icon stays its own
button). React and Reply are unchanged. Test: `DmStatusA11yTest`.

### 16.88 Saved order check: the swipe is repeated (`NOSLOP_SAVED_SWIPE_RETRY_V1`, 2026-12-20)

In both Clearnet builds of the first unattended step-through, `saved-save` (45) failed on C: it saved
an item, swiped up, and the next "Save" never came. The screenshots show the item just saved still on
screen (a video in one run, an image in the other) — the swipe hadn't turned the page, as happens now
and then on an emulator under load (three emulators and Maestro at once); in the second run the same
swipe had worked twice before. `single/saved_a.yaml` now repeats the swipe while "Saved" is still
on screen (up to five times), so the check saves three different items. Test: `SavedFlowSwipeTest`.

### 16.87 Honest Tor status (`NOSLOP_TOR_STATUS_HONEST_V1`, 2026-12-20)

Settings › Network said "Active Tor Proxy" (green) as soon as Tor's SOCKS port was open
(`TorState.PROXY_READY`), before Tor had reached the network; `refreshTorStatus` corrected it only when
check.torproject.org failed about 28 s later, and every restart flipped it back. On an emulator that had
lost its network (Tor at 0%, "Network is unreachable") the screen kept saying Active for those seconds,
and the UI check that waits for it (`wait_tor.yaml`) passed. Now `_torReadyState` is true only at
`READY` (bootstrap 100%); `PROXY_READY` sets "Connecting to the Tor network…", and the status line shows
"Connecting to Tor" in amber while the daemon is `STARTING` or `PROXY_READY`. `ui_checks.sh` and
`device_checks.sh` stop the other NoSlop build on a device before they start and, when the wait for Tor
fails, say when Tor reported no network at all (cold-boot the emulator). Test: `TorStatusHonestTest`.

### 16.86 YouTube only with Route Clearnet via Tor off (`NOSLOP_YT_TOR_OFF_ONLY_V1`, 2026-12-18)

YouTube refuses Tor exits (§16.85): every exit tried, for every client, with visitor data or without.
Asking anyway cost each YouTube slide up to a minute and a couple of dozen circuits before it said
"Video unavailable". So YouTube is a source only with Route Clearnet via Tor off (owner decision,
2026-12-18). The gate is `YouTubeRoute.available()` (`!HttpClientProvider.useTorForClearnet`):

| Where | With Tor on |
|---|---|
| `PublicApiService` (category fetches, user searches) | `fetchAsync("api-yt-search")` does not run; a search cursor ends YouTube at once (`SearchCursor.endYouTube`), so "more results" does not wait for it |
| `FeedRepository.fetchCreatorVideos` | not run |
| `ChannelMetadataResolver.resolveCreationDate` | not asked and nothing cached, so it is asked with Tor off |
| `NoSlopViewModel.computeFeedBatch` | YouTube items (`YouTubeRoute.isYouTube`) are left out of the feed, the type filters and searches; History, Liked, Saved and My Content still list them |
| `VideoPlayer.resolveYouTubeSource` | returns Unavailable without asking; the card says "YouTube refuses Tor connections. Turn off Route Clearnet via Tor in Settings to play YouTube videos." |
| Settings › Route Clearnet via Tor | a second line: "YouTube works only with this off: it refuses Tor connections." (builds with the aggregator) |

A YouTube link a contact shares is still shown, as every clearnet share is; playing it over Tor shows the
card above. YouTube channel search (Content preferences, onboarding, the search box's suggestions) still
runs over Tor: it picks names to follow, and their videos arrive once Tor is off. Turning the setting off
brings YouTube back at the next feed build and sync; nothing is deleted while it is on. A proxy Worker
you set up still carries YouTube search with Tor off (it hides your IP address from YouTube's search), but
never playback (§16.11, `proxy/README.md`). Test: `YouTubeTorOffOnlyTest`.

### 16.84 Mesh topics and mesh preferences (`NOSLOP_MESH_TOPICS_V1`, 2026-12-14)

**Creator topics.** A creator node says what it makes: one category (`MeshTopics.CATEGORIES`, 19), up
to 5 genres (`MeshTopics.GENRES`, 23: the clearnet onboarding's music and video genres), a flair (its
own short label, at most 24 characters, emoji kept whole) and up to 8 tags (lower case, no `#`,
letters, digits, `-` and `_`, 2–24 characters). The lists travel in English and show translated.
They are edited in Studio → Edit Creator Profile ("What You Make") and stored in the creator profile
(`UserProfile.topics`, `creator_profile`); the creator identity file carries them (`profile.topics`).

**On the wire:** ANNOUNCE_DISCOVERABLE form v3 (`WIRE_PROTOCOL_REFERENCE.md`): both senders
(`broadcastDiscoverable`, `announceCreatorPresence`) build it with `SigningPayloads.signedAnnounceV3`,
which sends topics only from a creator node and only what the lists allow. Receivers verify the form
the payload names and keep the topics of a v3 announce in `peers.creatorTopics` (JSON, schema 20,
`MIGRATION_19_20`). Older versions refuse v3 (owner decision: one signature over everything rather
than a second signature that old versions could ignore).

**Mesh preferences** (`MeshPreferences`: categories, genres, tags; empty = everything) are set on the
onboarding page "mesh" (after the identity, in every build) and in Settings → Content → Mesh
Preferences, and stored inside `MeshFilterSettings.preferences`. They are used for:

* **What the mesh brings** (owner decision: drop at the firewall). `MeshTopics.keepsPost`: a post is
  kept when there are no preferences, when its author is us or a contact (`relationship` ACCEPTED,
  followed creators included), when it is friends-only, when its author isn't known to have topics
  (`NOSLOP_MESH_UNKNOWN_TOPICS_V1`, §16.104), or when those topics or the post's own `#tags` meet a
  preference. Otherwise it is dropped where it comes in (`GossipService`,
  `PostPacketHandler`, `SyncPacketHandler.handleSyncResponse`) and so not passed on, like the type
  filters. The feed applies the same rule to posts stored before the preferences were set, or before
  their creator's announce arrived.
* **The DMs tab's Discoverable Nodes:** with preferences set, all but the nodes whose topics don't meet
  them (`MeshTopics.listsNode`); the official NoSlop node always (the DM tutorial points at it); "Show
  all (n)" lists the rest. The cards show the flair (or the category), the contact card the whole line.
* **Search:** a mesh post is found by its creator's topics as well as its text
  (`MeshTopics.searchText`, English and translated). Search & Filter had Mesh Topics chips at first,
  which only put a fixed word into the search box; they were taken out again (2026-12-15).

**Not done here:** the Home HUB (HAI-Net) signs v2 for a creator it hosts, so such a creator's topics
reach no one while the Hub hosts it, and `creator_profile_set` doesn't send them. A Hub that verifies
announces must learn v3. Both are HAI-Net work (PROJECT_STATUS Work Remaining).

Tested (unit: `MeshTopicsTest`, `AnnounceDiscoverableV3Test`, `Migration19To20Test`, `MeshTopicsArchitectureTest`, `CreatorIdentityArchiveD10dTest`, `Migration18To19Test`). androidTest: `MigrationTest.migrate19To20_addsCreatorTopics`.
Checks 114–122 in `docs/testing/CHECKLIST.md`; the UI checks cover 114/115 (Settings → Content groups),
116 (the onboarding page) and 117 (saving and clearing); 121 (finding a creator's posts by its
topics) takes a second phone and a person.

## 17. Audit and Hardening Pass (2026-09-02)

Indexed from [PROJECT_STATUS.md](PROJECT_STATUS.md). This section is the
detail; the status doc is the summary.

### 17.1 Tor control interface — `NOSLOP_CONTROL_SOCKET_V1` / `_V2`

`writeTorrc` used to emit `ControlPort 9051` with `CookieAuthentication 0`, and
every control operation connected to `127.0.0.1:9051` with a bare
`AUTHENTICATE`. On Android, loopback is shared between all installed apps. Any
app holding `INTERNET` could therefore drive our Tor daemon.

Cookie authentication was considered and rejected. It is a global tor setting,
and `org.torproject.jni.TorService` maintains its own control connection that
authenticates with empty credentials; enabling it would very likely break the
library's connection and with it the `STATUS_ON` broadcast, so Tor would never
report READY. Trading a local attack surface for a non-booting app is a bad
trade.

`TorControlChannel` instead centralises every control operation and offers
three modes:

| Mode | torrc | Behaviour |
|---|---|---|
| `UNIX_ONLY` | `ControlSocket` only | Destination. File permissions on the app's private `filesDir` are the access control; no TCP port exists to attack. |
| `AUTO` | both | **Current.** Prefers the socket, falls back to TCP, logs which won plus a directory dump on failure. Leaves 9051 open — diagnostic, not a destination. |
| `TCP_ONLY` | `ControlPort` only | Exact pre-change behaviour, for isolating a startup failure. |

The first cut shipped `UNIX_ONLY` and the socket never appeared. tor-android
writes nothing to logcat, so the failure was invisible: no bootstrap-phase
lines, no hidden service, nine `NEWNYM: control channel unavailable` warnings,
and circuit rotation entirely inert. `AUTO` exists to answer, on the next run,
whether tor refuses the directory, places the socket elsewhere, or ignores our
torrc at all — the last being plausible given `ControlPort 9051` may have been
tor-android's default rather than ours.

Note `start()` returns early on `Tor already in state READY`, so `writeTorrc`
is skipped on a warm start. A torrc change needs a genuine tor restart to take
effect.

### 17.2 TLS trust — `NOSLOP_TLS_TRUST_V1`

`base-config` permitted cleartext for every domain and trusted user
certificates. System anchors only now, cleartext scoped to `.onion` and
loopback. Android's network security config matches hostnames and has no CIDR
syntax, so "any RFC1918 address" is inexpressible — the LAN Hub fast path is
consequently blocked and `invokeHubApi` falls back to the Hub's `.onion`. A
commented block pins one known LAN address if the fast path is wanted back.
Debug TLS interception belongs in a `app/src/debug/res/xml/` overlay, not here.

### 17.3 Release verification — `NOSLOP_RELEASE_CHECKSUM_V1`

The digest is computed while streaming, so the file is never read twice and
there is no window between hashing and installing. Compared in constant time
against the published checksum; the file is deleted on mismatch, on truncation
against `Content-Length`, and on a `text/html` response. With no published
checksum the install is refused unless `allowUnverified = true` is passed from
a UI path that has warned the user.

`UpdateChecker` resolves the expected digest from, in order: `hero.apkSha256`
in `content.json`, a `.sha256` release asset, a bare 64-hex in the release
notes, then a sibling `<apk-url>.sha256`.

This is integrity against whatever the update channel said, not authenticity.
See "Still open" item 2.

### 17.4 Media proxy — `NOSLOP_PROXY_TOKEN_V1`

Per-process token on `/stream`, compared in constant time; an untokenised
request gets 404 rather than 401 so a probing app cannot confirm what the port
is. The `onion=` parameter must match a well-formed v3 address. The token
rotates per process, so in-progress mesh streams do not survive an app restart
in Coil's cache; fully downloaded media is served from `file://` and is
unaffected.

### 17.5 Mesh framing — `NOSLOP_FRAME_CAP_V1`

Manual newline framing with a 4MB ceiling, generous enough for the largest
`MEDIA_CHUNK` and small enough that a peer cannot buffer the heap away.
Connections exceeding it are dropped. The parse-failure branch logs the frame
length rather than the frame.

### 17.6 Proxy credentials — `NOSLOP_PROXY_SECRET_V1`

`PROXY_URL`, `PROXY_SECRET` and `PROXY_SEND_LEGACY_SECRET` are BuildConfig
fields sourced from Gradle properties, with `PROXY_SEND_LEGACY_SECRET` defaulting
to `false`. `PROXY_URL` and `PROXY_SECRET` default to empty, and no official build
has set them (`NOSLOP_OPTIONAL_PROXY_V1`). The raw secret never crosses the wire:
requests carry an HMAC-SHA256 signature, and the Worker in `proxy/` no longer
accepts the raw-secret header at all.

### 17.7 Identity fallback — `NOSLOP_UNLOCK_FALLBACK_V1`

`unlock()` now reads through `secureFallbackRead` and normalises whitespace and
case before comparing. Burnable private keys go through `secureFallbackWrite`.
`clearAll()` removes the Room mirror as its docstring always claimed.

### 17.8 Backup — `NOSLOP_BACKUP_STREAMING_V1`

**NSG2 (review C07/C06, round E3, 2026-10-13).** The container is
`data/BackupArchiveFormat.kt` (integers big-endian):

- `header` = `"NSG2"` | version (1 byte, 1) | salt (16) | nonce prefix (7), 28 bytes.
- `key` = HKDF-SHA256(`MnemonicGenerator.deriveSeed`(canonical Word Cloud), salt,
  info `"noslop-backup-v2"`), 32 bytes. Each archive has its own salt, so no two
  archives share a key, and the key is never the raw seed (NSG1 used
  `seed[0:32]`, the seed the identity keys come from).
- `body` = the chunk records of the creator identity file (§3.7.2): last flag
  (1) | length (4) | AES-256-GCM of at most 1 MiB of the zip; nonce = nonce
  prefix | chunk number (4) | last flag; associated data = the header. The last
  chunk is always written and nothing may follow it.

`BackupManager` writes the zip straight into `BackupArchiveFormat`'s stream
and reads it straight out of the decrypting stream: no plaintext zip, and no
plaintext group-message file, is written on export or restore. Nothing taken
from the stream is used until it has been read to its end (`drain`), which is
where a truncated NSG2 file (and the NSG1 tag, or CBC padding) is checked, so a
truncated, reordered, modified or extended archive, or an export that failed
part way, changes nothing. `openForReading` returns `Opened.Readable`,
`ConfirmLegacy` (CBC, unauthenticated, until the user confirms), `NewerVersion`,
`WrongWordCloud`, `Damaged` or `TooSmall`. Still read: `"NSG1"` (header `"NSG1"` | IV (12), whole-file
GCM, key `seed[0:32]`) and pre-NSG1 CBC (header = IV (16), same key), each
decrypted as it is read with the tag or padding checked at the end. Tests:
`BackupArchiveFormatE3Test` (the container), `BackupNsg2E3Test` (export and
restore end to end); test helpers that open exports: `BackupArchiveTestSupport`.
Before E3, the archive was decrypted to a plaintext temp file, unzipped only
after `doFinal()`, and deleted in a `finally`.

Zip entry names are validated as plain file names and every destination is
confirmed inside its intended parent by canonical path.

`preferences.xml` in the archive is sealed by a non-exportable Keystore key.
`canOpenRestoredIdentity()` probes it after a restore. Since 2026-10-10
(review D09) `importBackup` returns an `ImportResult` (`Success`,
`SuccessIdentityRecoveryRequired`, `Failed(rolledBack, reason)`,
`ConfirmLegacy`); `importData` is the Boolean wrapper for older callers. For a
legacy archive (sealed prefs, no `identity_backup.json`) the Word Cloud rebuild
is planned while staging (`planLegacyRederivation`: handle and
`local_pub_ed25519` read from the staged database, read-only). If this device
can't open the restored prefs and the rebuild doesn't match (or can't be
sealed), `identity_quarantined` is set and the result is
`SuccessIdentityRecoveryRequired`: the app restarts into onboarding with the
"Identity Recovery Required" banner. `loadIdentity` / `getBurnableIdentity`
also re-derive the X25519 public key from its private key and repair a
diverged cache.

Since round R5 (2026-10-10) the archive key is derived from
`MnemonicGenerator.normalize(wordCloud)` (trimmed, lower case, single spaces).
Earlier builds used the phrase exactly as typed, so a restore tries
`MnemonicGenerator.restoreCandidates` (canonical first, then as-typed forms:
untrimmed, capitalised first word, trailing space or newline) and picks the one
whose key turns the first cipher block into `PK\x03\x04` (`firstBlockIsZip`;
GCM block 0 is CTR with counter `IV || 00000002`, CBC block 0 is
`AES⁻¹(C0) XOR IV`). The full authenticated decryption still decides.
`ImportResult.Failed.reason` is shown to the user. Onboarding handles
`ConfirmLegacy`. Before restarting after a restore the app stops Tor cleanly.

**Onion descriptor refresh (R5).** `GossipService.recordSendFailure` asks
`TorService.refreshOnionDescriptor` (control command `HSFETCH <id>`) for a
fresh descriptor on the second failed send to an onion in a row;
`recordSendSuccess` does the same when the peer reaches us after two or more
failed sends. At most once per `DESCRIPTOR_REFRESH_INTERVAL_MS` (60 s) per
onion; only while Tor is READY.

### 17.9 Player IP lock — `NOSLOP_PLAYER_IP_LOCK_V1`

`playerEndpoint()` is unconditionally direct. Confirm with `PLAYBACK_DIAG
resolved DIRECT` lines: `signedFor=` should always be a Tor exit, never
`104.23.x` or `172.71.x`. The Worker's player-response cache is now cold; if
player calls are ever routed back through it, remove that cache first, because
it stores URLs locked to Cloudflare's egress.

### 17.10 Bootstrap bail-out — `NOSLOP_BOOTSTRAP_BAILOUT_V1`

If no control connection has succeeded within 20 polls, `waitForBootstrap`
returns false immediately so the caller's end-to-end routing check runs. Worth
keeping independently of §17.1: an unreachable control interface is knowable in
seconds, and the fallback needs to run while the current bootstrap attempt is
still alive.

### 17.11 Category picker — `NOSLOP_MUSIC_SELECTABLE_V1`

`hiddenFromPicker` (plumbing categories) is now separate from
`alwaysIncludedCategories` (always fetched). `Music` is both always fetched and
a real user choice; filtering the picker by the latter removed it from the UI
and made `Step6Genres`' `interests.contains("Music")` permanently false.

### 17.12 Content Mix layout — `NOSLOP_CONTENT_MIX_SCROLL_V1`

`FeedMixSettingsSection` is a bare composable emitting siblings with no
container, and requires a scrolling column from its caller.
`ContentPreferencesScreen` supplies one; `Step8FeedMix` supplied a `Box`, which
stacked the header over the card and, being height-constrained without a
scroll, collapsed the lower sliders to zero height.

### 17.13 EXIF orientation — `NOSLOP_EXIF_ORIENTATION_V1`

`ui/ExifUtils.kt` decodes with the orientation applied and exposes
`needsRotation()` so small photos that carry a rotation are re-encoded too.
Rotation is baked into pixels rather than preserved as a tag, because the
receive path mixes Coil and raw `BitmapFactory` and peers may run a different
build. Applied at `ChatThreadScreen`, `GroupChatThreadScreen`, `AvatarCropper`
and `GroupSettingsModal`.

CameraX still has no `setTargetRotation()`; the decode-side fix covers both
camera and gallery sources, so it was left alone deliberately.

### 17.14 Comment media — `NOSLOP_COMMENT_MEDIA_RERESOLVE_V1`

`isDownloaded` is now a `remember` key on the resolved URL, so it re-resolves
from proxy URL to `file://` at the moment the file becomes usable. The
`AsyncImage` also gets a GIF-capable `ImageLoader`, matching the one
`ChatThreadScreen` already builds for DM GIFs.

### 17.15 Logging — `NOSLOP_LOG_HYGIENE_V1`

Rotates at 4MB keeping one generation, so worst-case disk use is bounded at
~8MB. Release drops DEBUG. Writes are serialised on a single daemon thread —
the previous implementation launched a coroutine per line onto the
multi-threaded IO dispatcher and called `File.appendText()`, opening and
closing the file per line with no ordering guarantee. Scrubbing covers long
Base64 blobs and 64-hex digests in addition to onion addresses.

Note the log export surfaces only the active file, not the rotated `.log.1`.

**User-chosen values (review C19/D11, rounds E1–E5s2, 2026-10-13).** Search
terms and video ids are logged through `Logger.redact(value)`: in release
builds an 8-hex tag and the length (`#1a2b3c4d(len 9)`), the same for the same
value within one run; builds that show sensitive logs keep the value
(`LoggerRedactTest`). HTTP request labels never carry them, Reddit logs no
URLs (they contain the query), YouTube logs no response bodies, and Jamendo
logs no terms. `CodeHygieneArchitectureTest` fails on a log or
request label that interpolates a search term or video id, on a coroutine
scope without `SupervisorJob` and a logging handler, on a silent `catch` not
on its per-file allow list, and on app code using Gson `TypeToken`.

### 17.16 R8-Safe Zero-Reflection Dynamic Localization (`NOSLOP_I18N_R8_SAFE_V1`)

In release builds (`assembleRelease`), R8 minification strips generic signatures from anonymous subclasses. `LanguageManager.loadLanguage()` constructed an anonymous `TypeToken<Map<String, String>>() {}`, causing a fatal `RuntimeException: Missing type parameter` on every non-English language load. The exception handler silently caught the error and fell back to reloading English, completely disabling language switching in production builds:
1. **Zero-Reflection Parsing**: Replaced `TypeToken` with direct `JsonParser.parseString(jsonString).asJsonObject` iteration into a `HashMap<String, String>`.
2. **State-Triggered Recomposition**: Added a `_languageUpdateTrigger: StateFlow<Long>` in `LanguageManager` observed by `String.tr`. Every language reload increments this counter, guaranteeing that all composables using `.tr` immediately re-evaluate and recompose.
3. **Synchronous Initialization & Discovery Fallback**: In `NoSlopApp.onCreate()`, `LanguageManager.init(this, "en")` is called synchronously on the main thread, ensuring `appContext` is ready before any UI composes. If `AssetManager.list("languages")` returns empty due to Android asset directory packaging quirks, `LanguageManager` automatically falls back to `WELL_KNOWN_LANGUAGES` so all 22 bundled languages are always present in the selector.

### 17.23 Review Round 2 Remediation & Git-History Regression Restoration (2026-10-07/08)

Changelog and test list: PROJECT_STATUS.md (2026-10-07 – 2026-10-08 entry).
Mechanism detail lives in the sections it changed:

- **Trust model (D01/D06)** — §10 "Peer trust invariant".
- **v2-only handshakes (D07) and the handshake reply path (A2)** — §4.1 and
  WIRE_PROTOCOL_REFERENCE.md §3 / §3.1.
- **Send policy, pools and cooldown (R1)** — §4.1, §15.4, §19.
- **Tor hidden-service re-registration, background start, offline
  `PROXY_READY` (R1)** — §9.2.
- **Chunk window cap and outbound limit** — §6.1.
- **Media ACL, `media_owner`, digests and sync of v2-signed media (R2)** —
  §6.1.1 and WIRE_PROTOCOL_REFERENCE.md §4.3.

Two UI fixes have no other home:

- **QR scanning (`QRScanScreen.kt`)**: CameraX hands over the Y plane with row
  padding (`rowStride > width`) and sometimes `pixelStride > 1`;
  `packLuminancePlane` repacks it into a tight `width × height` buffer before
  ZXing, and the camera use cases are bound once instead of on every
  recomposition. `QrFrameDecodeTest`.
- **Chat / comment input (`ui/components/AndroidGifTextField.kt`)**: the field
  is `internal class GifEditText : EditText` (platform class on purpose —
  annotated `@SuppressLint("AppCompatCustomView")`). Commit `6f6dffe` had made
  it an `AppCompatEditText`, which under the app's platform theme
  (`android:Theme.DeviceDefault.NoActionBar`) loses the EditText style and is
  not focusable in touch mode, so the keyboard never opened in DMs or
  comments. The view sets `focusable` / `focusableInTouchMode` / `clickable`
  explicitly, advertises `image/gif`, `image/png`, `image/jpeg`, `video/mp4`
  for keyboard content, refreshes its callbacks in the `AndroidView` `update`
  block (no stale lambdas after recomposition), and `applySendOnEnter`
  switches between IME *Send* and multi-line input. `GifEditTextTest`.
  **Do not change the base class back to `AppCompatEditText`** without also
  moving the theme to an AppCompat parent.

### 17.24 Round R3 — Groups & DM Outbox (2026-10-08)

Changelog: PROJECT_STATUS.md (2026-10-08 R3 entry). Mechanism:

- **Leaving a group** is signed with `NoSlopRepository.groupLeavePayload`, the
  same 13-field `canonicalGroupUpdatePayload` that
  `HandshakePacketHandler.resolveUpdateSigner` verifies. The previous 11-field
  form was rejected by every receiver (register R7a).
- **Member identity**: `NoSlopRepository.groupMemberIdentity(members,
  allowMemberInvites, main, burnable)` picks the key that is listed in the
  group. It is used by `leaveGroupChat`, non-admin `updateGroupChat` (signing,
  `senderId`, the invites it sends), `sendGroupMessage` ("friends only" still
  uses the main key when it is a member) and `reactToGroupChat`.
  `requestGroupCatchup` parses the member list instead of a substring match,
  and no longer sends a query to our own burnable identity.
- **Group catch-up** (register R7b): the admin's `GROUP_SYNC` answer is stamped
  with its signing time (`groupSyncTimestamp`). Receivers record the last
  applied admin sync in `group_admin_sync_ts_<groupId>` and set the stored
  revision to the state's revision. Detail: WIRE_PROTOCOL_REFERENCE.md §3
  GROUP_SYNC.
- **Group members vs the stranger-DM limit** (register R7c):
  `GossipService.isFromMemberOfStoredGroup` exempts a directed group `MESSAGE`
  whose sender is a member or the admin of that stored group.
- **DM outbox limits, forced flushes, group legs, queued group sender**: §19.2.
- Not changed, by decision: the `GROUP_UPDATE` freshness gate stays before the
  signer check (R7f). Accepting member updates older than the stored revision
  would let a replayed old leave remove a member who was re-added.

### 17.25 Review Round 2 Follow-up — Rounds E1–E5, E5s, E5s2 (2026-10-13)

Changelog, decisions and known gaps: PROJECT_STATUS.md (2026-10-13 entries).
Mechanism detail lives in the sections it changed:

- **Envelope signature (C09, E2)** — §4.1 and WIRE_PROTOCOL_REFERENCE.md §1.1.
- **`ANNOUNCE_PEER` v2 (S2) and `GROUP_QUERY` rules (G1), E2/E4** —
  WIRE_PROTOCOL_REFERENCE.md §3 and §5.1; the `GROUP_QUERY` sender rule in §4.2.
- **Reactions, votes and "Share Permanent Identity" (D04 leftovers, E4)** — §3.7.1.
- **NSG2 backups (C07/C06, E3)** — §17.8.
- **Release-build JSON reads (E2b).** In R8 full mode an anonymous
  `TypeToken` subclass loses its type argument. `PreferencesRepository` (saved
  categories, genres, keywords, banned nodes) and `GroupChat`
  (`parseGroupMemberHandles`, `parseGroupBannedMembers`) parse through array
  classes or `JsonObject`; unreadable values fall back to the defaults.
  `PreferencesRepositoryE2bTest`, `GroupChatParsingE2bTest`.
- **Logging, scopes, silent catches (C19/C25/D11, E1)** — §17.15.
- **Tor Browser detection (D11, E1).** `AndroidManifest.xml` `<queries>` lists
  `org.torproject.torbrowser` and `org.torproject.torbrowser_alpha`
  (package visibility, API 30+); the article dialog's button (`ui/MediaComponents.kt`) opens whichever is
  installed and never falls back to an unrestricted intent.
- **DM without an X25519 key (D11, E1).** `MeshSocialRepository.sendDirectMessage`
  returns false and stores nothing when the contact's `encPublicKeyB64` is
  blank; it used to seal to the Ed25519 key. `MeshSocialRepositoryTest`.
- **Media3 1.11.1 and the Bouncy Castle keep rule (C24, E5)** — §12. Release
  check: [BUILD.md §8](BUILD.md#8-releasing-an-update).
- **Search paging (E5s, E5s2).** A search from the search modal goes through
  `FeedRepository.searchCustomFeedPage(query, filterMode, cursor, firstPage)`,
  which calls `PublicApiService.fetchItemsForCategory` with the search's
  `SearchCursor` (`nextPagesOnly` after the first page). What it finds depends
  on the query and the modal's filter only, never on the user's categories,
  genres or keywords. `NoSlopViewModel.fetchNextSearchPage` asks for the next
  page of the same terms while the user is still swiping (a prefetch), or
  when the list has run out, instead of searching again with a random extra
  word. One page at a time per search.
  - `PublicApiService.SearchCursor` holds one search's place in each source
    (YouTube continuation token, Reddit `after`, and per-source
    pages from `feeds/api/SourcePage.kt`). A source is done when it reports the
    end, has no key, or failed 3 times in a row; a failed request keeps its
    place. A source page that has not arrived when the fetch's time is up is
    cancelled, and the same page is asked for next time.
  - Newest first where the source can sort by date (`SEARCH_NEWEST_FIRST`):
    YouTube (upload date), Reddit (`sort=new`), Hacker News, the Guardian, the
    Internet Archive. By relevance: Openverse, Wikimedia, Pexels, NASA, Wikipedia.
    Podcast Index and Pexels Videos fill the first page only.
  - Searches made outside the search window (background interest feeds) send
    the same requests as before; "All" searches have their own category
    (`userSearchCategory`).
  - `ui/SearchPaging.kt`: display order (page, then newest first, undated last
    in a page); paging stops after 3 pages in a row with nothing new
    (`MAX_EMPTY_PAGES`), after 50 pages (`MAX_PAGES`), or when every source is
    done; local-only filters (History, Liked, Saved, My Content, Mesh) don't page.
  - Hidden from search and the content tabs: blocked creators, banned channels,
    banned nodes' posts, and anything voted down since E5s (keys in the app
    setting `downvoted_items`, newest 3,000). Voted-down items still show in
    History, Liked, Saved and My Content. Already-seen items may appear in
    search. Downvotes made before E5s were stored only as swipes.
  - Tested (unit: `SearchPagingE5sTest`, `SearchPagingE5s2Test`).

### 17.22 Protocol Canonicalization, Atomic Post Persistence & Safe Staging (2026-10-04)

A comprehensive hardening pass addressed the fifth round of external audit findings (R01–R18):
1. **Post & Edit Wire Signature Canonicalization (`MeshSocialRepository.kt`, `Packets.kt`, `PostPacketHandler.kt`, `SyncPacketHandler.kt`, `MeshPacketVerifier.kt`)**:
   Unified post and edit signing to 8 canonical fields (`id, authorId, content, timestamp, authorAvatarB64, privacy, mediaId, clearnetUrl`), resolving R01 signature verification failures across historical inventory sync. Stored `authorAvatarB64` in `PostDao.updatePostDetails` and bound legacy signature fallbacks strictly to public posts without attachments (`mediaId == null && mediaMetadata == null && clearnetUrl == null`), closing R05 downgrade and unauthenticated attachment injection loopholes.
2. **Atomic Room Post Mutations (`Daos.kt`, `PostPacketHandler.kt`, `SyncPacketHandler.kt`)**:
   Introduced `@Transaction` methods in `PostDao` (`insertPostSafely`, `editPostSafely`, `deletePostSafely`), eliminating non-atomic check-then-insert race conditions between concurrent sync responses, deletions, and live broadcasts (R07).
3. **Canonical Group Updates, Invitations & Authority Enforcement (`NoSlopRepository.kt`, `HandshakePacketHandler.kt`, `MeshPacketVerifier.kt`)**:
   Aligned wire payload fields with canonical signing representations for group updates and leaves, eliminating R02 rejection caused by omitted permission strings. Signed new-member invitations independently with `canonicalGroupInvitePayload`, resolving R03 where group update signatures were reused for group invites. Restricted legacy 4-field group signatures strictly to non-mutating updates, preventing unauthorized member or permission changes with captured admin signatures (R04). Enforced that only verified admin signatures can alter metadata and permissions, and disallow member addition when invites are disabled, while requiring invite consent for unknown groups (R06).
4. **Synchronized Feed Task Lifecycle & WorkManager Outcomes (`FeedRepository.kt`, `FeedSyncWorker.kt`, `NoSlopRepository.kt`)**:
   Coalesced setup, ramp-up, and background passes into a unified `activeSyncDeferred: Deferred<FeedSyncResult>` guarded by `syncMutex`, preventing workers from returning early before sync completes and propagating typed `FeedSyncResult` to `FeedSyncWorker` for proper retry outcomes (R08).
5. **Safe Backup Validation, Staging Commit, Destination Secret Cleansing & Identity Recovery (`BackupManager.kt`, `IdentityRepository.kt`)**:
   Fixed group message restore SQL column omission (`isRead`) and wrapped portable message restore in transactional DB replacements with rollback (S01, S06). Validated complete identity schema, keypair consistency, and empty API key manifests (S10), while preserving quarantine recovery state (S11).
6. **Active Player Teardown on Route Change, MediaProxy Range Support & Deployer Path Hygiene (`VideoPlayer.kt`, `MediaProxyService.kt`, `GossipService.kt`, `SshDeployer.kt`)**:
   Tore down active players on Tor route transitions rather than early-returning, eliminating direct clearnet streaming leaks when enabling Tor (R14). Stripped `Range:` prefixes before evaluating `bytes=`, added support for prefix, suffix, and standard byte ranges with HTTP 416 responses for unsatisfiable ranges (R15). Enforced atomic connection admission (`incrementAndGet() > MAX_ACTIVE_CONNECTIONS`) and 5-second total header deadlines with strict CRLF-CRLF termination in `MediaProxyService` (R16). Removed unauthenticated liveness resets in `GossipService.processIncoming` (R17). Used absolute directory paths in SSH deployment cleanup traps and set `chmod 600` on secret files before writing (R18).
7. **Android Lint Gate Compliance & Opt-in API Safety (`TorService.kt`, `ChatThreadScreen.kt`, `AndroidGifTextField.kt`, `PreloadManager.kt`, `QRScanScreen.kt`, `VideoCompressor.kt`, `lint.xml`)**:
   Enforced Android 14+ broadcast safety in `TorService.kt` via `ContextCompat.registerReceiver(..., RECEIVER_EXPORTED)`. Corrected `SuspiciousIndentation` in `ChatThreadScreen.kt`, migrated custom text view to `AppCompatEditText` in `AndroidGifTextField.kt`, and provided Media3 `UnstableApi` and CameraX `ExperimentalGetImage` opt-in annotations along with `app/lint.xml`, clearing all lint errors for `:app:lintGithubDebug`.
8. **Audit Hardening Test Suite & Keystore Fallback (`MediaProxyServiceTest.kt`, `WireProtocolTest.kt`, `GroupMessageSecurityTest.kt`, `BackupManagerTest.kt`, `MediaManager.kt`, `GossipService.kt`)**:
   Implemented `MediaProxyServiceTest.kt` covering S13 range edge cases, expanded `WireProtocolTest.kt` with canonical group payload round-trips (S02/S07), added tamper tests in `GroupMessageSecurityTest.kt`, and verified `isRead` column and API key manifest restore in `BackupManagerTest.kt` (S01/S06/S10) with hardware Keystore fallback in `BackupManager.importData()`.
9. **Injective Group Codecs, Author-Scoped Tombstones, DH Keypair Probes & Strict Ingress (V01–V09)**:
   Addressed the eighth round of external audit findings (V01–V09):
   - **X25519 DH Consistency Probes (V01)**: Replaced self-shared secret derivation probes with independent ephemeral key agreements in `CryptoService.verifyX25519Keypair` (`X25519(ephPriv, pub) == X25519(priv, ephPub)`). Validated tripcodes and onion addresses against derived Ed25519 public keys.
   - **Whole-State Rollback & Snapshot Quiescence (V02)**: Closed Room DB before snapshotting DB/WAL/SHM; tracked pre-existing target DB state to delete created databases on rollback; snapshotted existing media files to backup directories and tracked created files; ensured preferences and API keys use verified synchronous `commit()`; and preserved recovery snapshots if rollback fails. Staged identity JSON is fully validated before any live store is mutated.
   - **Injective Directory Encodings (V03)**: Encoded directory maps with length-prefixed `encodeForSigning` to eliminate delimiter collisions with `:` and `;`. Bound member directory maps to `canonicalGroupUpdatePayload` and `canonicalGroupSyncPayload`, and added `memberHandles.isNullOrEmpty()` to the 7-field legacy invite restriction.
   - **Strict Canonical Ingress for EDIT_POST (V04)**: Eliminated legacy pipe signature fallback from `PostPacketHandler.handleEditPost` and `MeshPacketVerifier`, enforcing canonical 8-field signatures on all edits.
   - **Authoritative Admin Group Revision & Unbanning (V05)**: Restricted state `revision` advancement strictly to admin-signed packets; prevented ordinary member snapshots from unioning bans or overriding admin state; and stamped authoritative state revisions on `GROUP_QUERY` responses.
   - **Author-Scoped Tombstone Isolation (V06)**: Stored out-of-order delete-before-create tombstones in `app_settings` scoped by `(authorId, postId)`. Enforced that foreign authors can never overwrite a known post, active or orphaned, preventing post ID acquisition.
   - **Feed Failure Counting & Synchronous Cancellation (V07)**: Fetch helpers rethrow `CancellationException` and return `Boolean`, failure counters accurately reflect results, and `cancelSync()` is a suspending, synchronized function that cancels and joins `activeSyncDeferred`.
   - **Atomic Post Signature Re-issuance (V08)**: Updated `reissueLocalPostsWithCanonicalSignatures()` to perform transactional compare-and-update (`updateSignatureIfUnchanged`) on exact read snapshots, skipping orphaned posts, and allowed signature-only upgrades in `insertPostSafely` on matching timestamps and content.
   - **Quarantine Recovery Flow & Verified Marker Archival (V09)**: Exposed an explicit **Identity Recovery Required** banner on Step 1 of `OnboardingScreen`, providing "Restore from Word Cloud", "Restore from Backup Archive", and "Start Fresh" options. Gated quarantine marker archival on verified preference commits and reload probes.
10. **Authoritative Identity Restore, Whole-State Multi-Store Rollback & Protocol Hardening (U01–U12)**:
   Restored sovereign credentials authoritatively via `IdentityRepository.restoreAuthoritativeIdentity(...)` with Ed25519 signing and X25519 encryption keypair consistency probes (U01). Added multi-store snapshotting (`mesh.db`, `-wal`, `-shm`, `noslop_identity_secure.xml`, `noslop_identity_fallback.xml`, and API keys prefs) with atomic rollback across all stores on any commit failure (U02). Bound member directory and handles in `canonicalGroupInvitePayload` and restricted 7-field legacy invites to admin signers with blank unsigned fields (U03). Enforced canonical 8-field post and edit ingress signatures eliminating friends-to-public downgrade attacks (U04). Fixed unreachable admin group removal, added dedicated state `revision: Long` to `GroupChat` (Room schema v16, `MIGRATION_15_16`), and applied authoritative admin ban and clear operations (U05). Emitted complete attachment metadata on text edits and retained existing descriptors on receipt (U06). Scoped tombstones to matching authors so foreign signers cannot reserve post IDs (U07). Replaced racy deferred captures with immutable generation tokens and structured `NonCancellable` cleanup in `FeedRepository` (U08). Gated onboarding on `needsIdentityRecovery()` and archived `.corrupt_` markers to `.resolved_` (U09). Shut down prior Coil loaders and cancelled running clearnet requests on Tor route change (U10). Enforced remaining-budget socket timeouts and strict range syntax validation in `MediaProxyService` (U11). Aligned `FakePostDao` with Room SQL and implemented automated regression suites in `BackupManagerTest`, `GroupMessageSecurityTest`, `PostPacketHandlerTest`, and `MediaProxyServiceTest` (U12).

### 17.21 Contact Identity Authenticity, Tor Cooldown Balancing & Audit Hardening (2026-10-03)

A security, performance, and correctness pass addressed the second and third rounds of external audit findings:
1. **Dedicated Untrusted DM Rate Limiting (`GossipService.kt`)**: Decoupled unauthenticated directed DMs into `dmRateLimits` (10 per 60s per sender) and introduced a global rate limit (30 unauthenticated DMs per 60s window across all senders), protecting the node from rotating spoofed sender IDs and separating DM traffic from lifecycle announcements.
2. **Shared Privacy Predicate & Post Caching (`SyncPacketHandler.kt`, `MeshSocialRepository.kt`)**: Reused `SyncPacketHandler.canSharePost()` across `handleSyncRequest`, `handleInventorySyncRequest`, and `MeshSocialRepository.requestInventorySync()`. Fixed `postCache` to use `containsKey` so missing posts cached as null do not trigger repeated SQLite queries.
3. **PostContext Pass-Through & Dead Code Pruning (`GossipService.kt`)**: Passed `PostContext` directly through `processIncoming` into `forwardPacket`, eliminating redundant context re-resolutions per packet. Pruned uncalled `getTargetPostAuthor()`.
4. **Pre-Picker Backup Mnemonic Validation (`SettingsTab.kt`)**: Gated the system SAF `CreateDocument` file picker on validating typed recovery words against active mnemonic in both primary and advisory export dialogs, alerting immediately on typos.
5. **Media Cooldown Bypass & Client Uniformity (`MeshTransport.kt`, `YouTubeInternalClient.kt`, `scripts/test_yt.sh`)**: Allowed `isMediaPacket` to bypass cooldown in `MeshTransport.sendPacket()`, preventing single-seeder chunk downloads from stalling for 3 minutes on temporary network dips. Standardized `YouTubeInternalClient` to use `ProxyAuth.isConfigured` and scrubbed legacy proxy secret from `scripts/test_yt.sh`.
6. **Tor Video Streaming Stabilization & 800MB Ceiling (`YouTubeInternalClient.kt`, `VideoPlayer.kt`, `ClearnetTorMediaTest.kt`)**: Raised progressive format 18 (360p) size ceiling from 250MB to 800MB, allowing normal full-length videos (e.g. 314MB) to stream via byte-range requests without rejection. Raised `EXIT_BLOCKED_THRESHOLD` to 4 configs so token-free fallback clients (`ANDROID_VR`, embedded player) run on the active circuit before hopping nonces. Halved continuous buffering stall timeout from 50s to 24s on Tor with trickling-circuit protection.
1. **Authenticated Contact Identity Association (`DmPacketHandler.kt`, `GossipService.kt`)**: Previously, `DmPacketHandler.handleDirectMessage()` associated incoming senders with the burnable identity before decrypting payloads. An unauthenticated attacker could spoof a friend's public key as `senderId` to re-label legitimate contacts as "burnable". The database write is now strictly gated on successful ChaCha20-Poly1305 AEAD decryption. Incoming directed DMs from untrusted senders are rate-limited to 10 per 60s in `GossipService.processIncoming()`, and missing-key auto connection requests are throttled to 1 per 60s per sender.
2. **Balanced Peer Failure Tracking & Cooldown (`MeshTransport.kt`, `GossipService.kt`)**: Re-enabled failure tracking on all send attempts (excluding interactive typing/read receipts). DMs and handshakes bypass cooldown so direct user communications are never blocked, while broadcasts, forwards, sync requests, and background presence respect cooldown (30s to 3m backoff) to prevent Tor socket storms to offline hidden services.
3. **Unified Post Context Resolution (`GossipService.kt`)**: Replaced duplicate DB lookups across `isFriendsOnlyPacket` and `getTargetPostAuthor` with a single unified `resolvePostContext(packet): PostContext`. Removed the unsafe `hops == 1` heuristic that misclassified transit engagement packets.
4. **Sync N+1 Query Elimination (`SyncPacketHandler.kt`)**: Replaced repeated `postDao.getPostById()` calls inside comment and reaction `filter {}` loops with a cached `postCache` map and `canSharePost()` helper.
5. **Media ID & Traversal Hardening (`MediaManager.kt`, `GossipService.kt`)**: Pre-compiled `MEDIA_ID_REGEX = Regex("^[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}$")` rejecting leading dots and lone `.` / `..`. Sanitized public download filenames. Switched `handleRelayRequest()` to locate media via `MediaManager.getLocalFile(mediaId)`.
6. **Proxy Fallback Gating (`ProxyAuth.kt`, `RedditApiClient.kt`, `JamendoApiClient.kt`)**: Added `ProxyAuth.isConfigured` check so Reddit and Jamendo skip proxy round-trips when `PROXY_SECRET` is blank.
7. **Tor Service Lifecycle Safety (`TorService.kt`)**: Captured `applicationContext` instead of activity context for `ConnectivityManager.NetworkCallback`, unregistered the callback on `stopTor()`, and guarded `onAvailable()` against racing startup jobs.
8. **Mnemonic Validation on Backup (`SettingsTab.kt`)**: Validated typed recovery words against active mnemonic before triggering SAF export.

### 17.20 Friends-Only Broadcast Isolation & Severable Temporary Peer Exclusion (2026-10-01)

A security and privacy hardening pass restricted Friends Only broadcasts and sync to authentic direct personal contacts:
1. **Friends-Only Broadcast Isolation (`GossipService.kt`, `MeshSocialRepository.kt`)**: Previously, `GossipService.broadcast()` sent packets to all peers in `peerDao.getAllPeersList()` matching `isTrusted == true`. Because temporary contacts (follower pairing) and creator nodes could hold `isTrusted == true`, they were receiving Friends Only broadcasts. `GossipService.broadcast()` now evaluates `isFriendsOnlyPacket(packet)`. If true, `targetPeers` is strictly restricted to trusted direct personal connections (`peer.isTrusted && !peer.isTemporary && !peer.isCreator && contactSetting != "burnable"`).
2. **Primary Identity Authorship for Friends Content (`MeshSocialRepository.kt`)**: `composeAndBroadcastPost()` previously selected the burnable identity when `is_creator_enabled == true`. For Friends Only posts (`privacy == "friends"`), it now strictly authors and signs with the primary personal identity (`getLocalIdentity()`), ensuring friends verify the personal key and burnable follower identities are never stamped on private content.
3. **Historical & Inventory Sync Privacy Isolation (`SyncPacketHandler.kt`, `MeshSocialRepository.kt`)**: In `handleSyncRequest` and `handleInventorySyncRequest`, posts with `privacy == "friends"` and their comments/reactions are withheld from temporary contacts, creator nodes, and burnable connections. In `requestInventorySync`, outgoing inventory hashes omit friends-only posts when querying non-direct peers. In `handleSyncResponse`, incoming friends-only posts from non-direct peers are dropped.
4. **Firewall Inbound & Forwarding Isolation (`GossipService.kt`)**: Inbound Friends Only packets from non-direct peers are blocked at the gossip firewall. `forwardPacket` unconditionally drops friends-only packets.

### 17.20 Friends-Only Broadcast Isolation & Severable Temporary Peer Exclusion (2026-10-01)

A security and privacy hardening pass restricted Friends Only broadcasts and sync to authentic direct personal contacts:
1. **Friends-Only Broadcast Isolation (`GossipService.kt`, `MeshSocialRepository.kt`)**: Previously, `GossipService.broadcast()` sent packets to all peers in `peerDao.getAllPeersList()` matching `isTrusted == true`. Because temporary contacts (follower pairing) could hold `isTrusted == true`, they were receiving Friends Only broadcasts. `GossipService.broadcast()` now evaluates `isFriendsOnlyPacket(packet)`. If true, `targetPeers` is strictly restricted to trusted direct personal connections (`peer.isTrusted && !peer.isTemporary && contactSetting != "burnable"`), while guaranteeing that the post author (`targetPostAuthor`) always receives engagement on their post.
2. **Primary Identity Authorship for Friends Content (`MeshSocialRepository.kt`)**: `composeAndBroadcastPost()` previously selected the burnable identity when `is_creator_enabled == true`. For Friends Only posts (`privacy == "friends"`), it now strictly authors and signs with the primary personal identity (`getLocalIdentity()`), ensuring friends verify the personal key and burnable follower identities are never stamped on private content.
3. **Historical & Inventory Sync Privacy Isolation (`SyncPacketHandler.kt`, `MeshSocialRepository.kt`)**: In `handleSyncRequest` and `handleInventorySyncRequest`, posts with `privacy == "friends"` and their comments/reactions are withheld from temporary contacts and severable burnable connections. For trusted direct peers, comments and reactions on friends-only posts synchronize bi-directionally between the author and peer (`post.authorPublicKeyB64 == myPub || post.authorPublicKeyB64 == packet.senderId`). In `requestInventorySync`, outgoing inventory hashes omit friends-only posts when querying non-direct peers. In `handleSyncResponse`, incoming friends-only posts from non-direct peers are dropped unless authored by the sender.
4. **Firewall Inbound & Forwarding Isolation (`GossipService.kt`)**: Inbound Friends Only packets from non-direct peers are blocked at the gossip firewall unless originating from the post author. `forwardPacket` unconditionally drops friends-only packets.

### 17.19 Tor Bootstrap SOCKS Gating, Mesh Firewall DM Whitelisting & Network Auto-Recovery (2026-09-30)

A targeted remediation resolved mesh sync lockouts, Tor bootstrap freezes, and network reconnection failures:
1. **Tor Circuit Ready SOCKS Gating (`MeshTransport.kt`)**: Previously, `MeshTransport.sendPacket()` called `TorService.waitForProxy()`, which returned `true` as soon as the SOCKS5 port opened (`TorState.PROXY_READY`, bootstrap 0%). Outbound `.onion` connections attempted during bootstrap overwhelmed Tor's internal socket queue, causing directory authority certificate downloads to time out and freezing bootstrap at 40% (`Loading authority key certs`). `MeshTransport` now evaluates `TorService.torState == READY`. High-priority user packets (`isHandshake`, `isDmHighPriority`) wait up to 60s for circuits to complete bootstrap (`awaitReady(60_000L)`), while non-essential background packets (`ANNOUNCE_PEER`, sync) are safely dropped/deferred instead of bombarding Tor's SOCKS daemon during bootstrap.
2. **Network Connectivity Auto-Recovery (`TorService.kt`)**: Registered a `ConnectivityManager.NetworkCallback` on `startTor()` detecting `onAvailable()`. When the device reconnects to Wi-Fi or cellular data after a drop, it automatically restarts Tor if in `FAILED` or `IDLE` state, eliminating permanent Tor disconnections after transient network blips.
3. **Duplicate Bootstrap Polling Elimination (`TorService.kt`)**: Removed concurrent control port polling between `startTor()` and `confirmBootstrapThenPromote()`, preventing simultaneous `waitForBootstrap(120)` loops from contending for the unix control socket.
4. **Mesh Firewall Directed Message & Presence Whitelisting (`GossipService.kt`, `DmPacketHandler.kt`)**:
   - Directed `MESSAGE` packets addressed to our node (`targetUserId == localPublicKeyB64 || targetUserId == burnablePublicKeyB64`) now bypass the untrusted sender firewall check in `GossipService.processIncoming()`. This allows `DmPacketHandler.handleDirectMessage()` to decrypt the packet using ChaCha20-Poly1305 AEAD and automatically initiate mutual connection requests for un-cached senders.
   - Added `ANNOUNCE_PEER` to `isConnectionPacket` so Ed25519-signed presence heartbeats reach `HandshakePacketHandler` and update peer online/lastSeen states without being dropped as untrusted.
   - Added `DM_SYNC_REQUEST` to `isSyncPacket` so incoming DM sync requests bypass the untrusted sender gate.
5. **Cooldown De-Escalation & Scope Narrowing (`GossipService.kt`, `MeshTransport.kt`)**:
   - Lowered the maximum exponential cooldown backoff cap from 30 minutes (`1800_000L`) to 3 minutes (`180_000L`).
   - Cooldown throttling in `MeshTransport.kt` is restricted strictly to unsolicited background presence announcements (`ANNOUNCE_PEER`, `ANNOUNCE_DISCOVERABLE`). DMs, sync requests, posts, comments, and media transfers are never blocked by cooldown.
   - In `GossipService.broadcast()`, only presence announcements skip peers in cooldown; active user content (posts, comments, votes, reactions) always broadcast.
   - Removed duplicate `recordSendFailure()` calls in `GossipService.forwardPacket`, `GossipService.broadcast`, and `MeshSocialRepository.flushOutboxForPeer()`.
6. **Typing Signal Debouncing & Semaphore Isolation (`ChatThreadScreen.kt`, `MeshTransport.kt`)**: Debounced `onTyping(true)` in `ChatThreadScreen.kt` to transmit at most once every 6 seconds while typing, and `onTyping(false)` upon send or idle, reducing socket overhead by over 95%. Routed `isInteractive` packets in `MeshTransport.kt` to `bulkSemaphore`, keeping `dmSemaphore(4)` 100% open for real DMs.
7. **Thread-Safe DM Sync Deduplication (`MeshSocialRepository.kt`)**: Replaced non-atomic map checks with `lastDmSyncRequests.compute(peerPub)` for atomic 10-second deduplication in `requestDmSync`.

### 17.18 Codebase Audit, Dead Code Elimination, Firewall Whitelist & Concurrency Hardening (2026-09-29)

A comprehensive audit of the legacy Android application codebase (`app/`) addressed dead routines, wire protocol discrepancies, and race conditions:
1. **Wire Protocol Dual-Mode Verification (`MeshPacketVerifier.kt`, `CommentPacketHandler.kt`, `HandshakePacketHandler.kt`)**: Fixed critical signature verification traps where `DELETE_COMMENT`, `FOLLOW`/`UNFOLLOW`, `CONNECTION_REJECTED`, and `EDIT_COMMENT` packets were rejected due to mismatching length-prefixed `encodeForSigning` and legacy pipe string formats. Both `MeshPacketVerifier` and `CommentPacketHandler` now support dual-mode verification.
2. **Mesh Firewall Whitelisting (`GossipService.kt`)**: Added `CONNECTION_REJECTED`, `FOLLOW`/`UNFOLLOW`, and `ANNOUNCE_INVIDIOUS_INSTANCE` to the untrusted-sender firewall whitelist (with dedicated 5/60s rate-limiting), ensuring connection declines, creator follows, and public Invidious instances are not dropped as untrusted. Fixed `cleanupFailureTracking` to retain failed peer records for 2 hours rather than prematurely evicting them after 5.5 minutes.
3. **Structured Concurrency in Feed Sync (`FeedRepository.kt`)**: Detached Phase 2 and 3 background feed sync onto an independent supervisor scope rather than launching as child `async` coroutines of `withContext(Dispatchers.IO)`. This prevents `refreshFeeds()` from blocking indefinitely when video playback is active.
4. **Consolidated Hub Polling & Ghost Peer Cleanup (`NoSlopRepository.kt`, `NoSlopViewModel.kt`, `HandshakePacketHandler.kt`)**: Pruned the redundant 3-second repository `hubSyncJob` to eliminate dual-polling race conditions with `NoSlopViewModel`'s 5-second Smart Hub loop. Extracted `cleanupOrphanedGroupPeers` in `NoSlopRepository` to unify 4 duplicated ghost peer cleanup blocks.
5. **Creator Auto-Accept & Channel Cut-Off Fixes (`HandshakePacketHandler.kt`, `ChannelMetadataResolver.kt`)**: Keyed creator auto-accept rate limits per sender ID rather than using a single global bucket. Fixed `ChannelMetadataResolver` so video publication timestamps are only used as an upper bound when older than the cutoff date, preventing pre-2022 channels with recent uploads from being falsely marked as post-2022 AI channels.
6. **Dead Code & Magic Number Pruning (`MediaCaptureManager.kt`, `MediaManager.kt`, `YouTubeInternalClient.kt`, `NoSlopViewModel.kt`)**: Pruned dead `mediaRecorder` and `audioFile` fields, aligned chunk backoff to `MIN_CHUNK_SIZE`, pruned dead `usingProxy` player branches in `YouTubeInternalClient.kt`, and removed uncalled `takeDiverse` function.

### 17.17 R8-Safe Outbox Deserialization & Media Image Policy Routing (v0.6.1-alpha)

1. **R8-Safe Outbox Deserialization (`MeshSocialRepository.kt`)**: In release builds, `loadPersistedOutbox()` threw `RuntimeException: TypeToken must be created with a type argument: new TypeToken<...>() {}` due to R8 minification stripping anonymous generic type tokens. Replaced `TypeToken` with direct `JsonParser.parseString(json).asJsonObject` iteration into `NetworkPacket` instances, eliminating outbox restore crashes on startup.
2. **Image URL Clean Formatting (`MediaComponents.kt`)**: `sanitizeImageUrl()` previously called `Html.fromHtml(cleanUrl, ...).toString()`, which automatically appends `\n\n`. The trailing newlines were never stripped, causing OkHttp and Coil to reject all sanitized image URLs with `IllegalArgumentException`. Added `.trim()` and safe entity decoding.
3. **Wikimedia & Art Institute Image Headers (`MediaComponents.kt`, `NoSlopApp.kt`)**: Wikimedia Commons blocks generic browser User-Agents from Tor exit nodes with HTTP 403 Forbidden under its robot policy. Injected `NoSlop-Android/1.0 (https://github.com/DeveLooped-INC/NoSlop)` for `wikimedia.org` / `wikipedia.org`, and `AIC-User-Agent` for `artic.edu` across `BlurredImageBackground`, `ZoomableImageDialog`, and the app-wide Coil interceptor.
4. **Undated Feed Interleaving (`NoSlopViewModel.kt`)**: Filter modes for `Audio` and `Images` previously sorted feeds strictly by `publishedAt DESC`. Because Openverse, Wikimedia, and Art Institute use the undated sentinel `publishedAt = 0L`, they were pushed to the bottom beneath thousands of dated items. Sorted using `effectiveDate` (`now - 20 days` assumed age) so undated media items interleave with dated items.
5. **Jamendo Client ID Candidate Pool (`JamendoApiClient.kt`)**: Replaced suspended client ID `709fa152` with a rotating pool of candidate client IDs. On error code 11 or 4, the client advances `candidateIndex` and retries with the next candidate.

## 18. SOCKS5 Stream Isolation & Egress IP Affinity (2026-09-06)

### 18.1 The Exit Invalidation & Rotation Conundrum
YouTube's `googlevideo.com` CDN issues direct stream URLs bound strictly to the IP address that resolved the player response (`&ip=<address>`). When routing clearnet traffic through Tor on Android:
- Earlier attempts to pass `X-Tor-Stream-Id` HTTP headers failed because Google's CDN returns HTTP 403 Forbidden on unrecognized request headers, and Tor SOCKS5 does not inspect TLS-encrypted HTTP payloads.
- Process-wide `SIGNAL NEWNYM` rotations rotated all circuits simultaneously, terminating active ExoPlayer playback streams and invalidating all pre-warmed URLs.
- Disabling circuit rotation entirely caused the app to become trapped on exit nodes flagged by YouTube with `LOGIN_REQUIRED`.

### 18.2 SOCKS5 Stream Isolation (`TorSocksSocket` & `TorSocksSocketFactory`)
Implemented standard SOCKS5 Username/Password authentication (RFC 1928 / RFC 1929) via custom `Socket` and `SocketFactory` classes in `HttpClientProvider.kt`:
1. `TorSocksSocket` opens a loopback connection to `127.0.0.1:TOR_SOCKS_PORT` and presents auth method `0x02` (Username/Password).
2. It sends subnegotiation version 1 with `username = streamId` (e.g. `yt_${videoId}_${streamNonce}`) and empty password.
3. Tor's native `IsolateSOCKSAuth` flag on `SocksPort` automatically isolates connections by SOCKS credentials, assigning each unique `streamId` its own dedicated 3-hop circuit and exit node.
4. `TorDns` prevents local DNS resolution by handing dummy `InetAddress` records to OkHttp, ensuring all hostname lookups occur remotely at the Tor exit node via SOCKS5 `ATYP 0x03` (DOMAINNAME).

### 18.3 Nonce-Bumping Circuit Hopping
When YouTube returns `LOGIN_REQUIRED` (from one client for the first six attempts, §16.32), `YouTubeInternalClient` increments `streamNonce` in `videoStreamNonces[videoId]`. The subsequent attempt automatically opens a SOCKS connection under `yt_${videoId}_1`, causing Tor to assign a brand new exit node without invoking `SIGNAL NEWNYM`. Active streams and other preloaded players are completely unaffected.

### 18.4 Egress Region Parameter Retention
Removed obsolete code that discarded stream URLs carrying `gcr=` country tags over Tor. With SOCKS5 stream isolation, both the resolution request and the media chunk requests originate from the same exit node IP, making regional parameters (`gcr=ir`, `gcr=ro`, `gcr=us`) valid and preventing false `Unavailable` failures.

### 18.5 Micro-Seek Elimination
ExoPlayer range requests over Tor incur 10-15s latency round trips when seeking away from byte 0. `PlaybackPositionStore` now ignores offsets under 8,000ms, preserving preloaded initial frame buffers and allowing claimed preloaded players to render in 200-300ms on swipe.

## 19. Direct Message Fast-Lane & Missed Message Catch-up (2026-09-07)

### 19.1 Concurrency Pool Isolation (`dmSemaphore` vs `bulkSemaphore`)
Previously, `MeshTransport` funneled all outbound Tor sockets through a single `torSemaphore(4)`. When background inventory sync ran or peers exchanged broadcasts, bursts of `SYNC_RESPONSE` and media chunks exhausted all permits. Real-time DMs and typing signals were forced into an unconstrained FIFO queue behind 15-second Tor handshakes.
- `dmSemaphore` (4 permits): Strictly reserved for `MESSAGE`, `DELETE_MESSAGE`, `CONNECTION_REQUEST`, `USER_HANDSHAKE`, `DM_SYNC_REQUEST`, `DM_ACK`, `CHAT_REACTION` and `GROUP_*` packets. (Commit `439c83b` had moved the handshakes to the bulk pool, where they were dropped after 4 s; restored 2026-10-07.)
- `bulkSemaphore` (4 permits): Confines bulk inventory sync, media chunk transfers, and general gossip.
- Guarantees that feed and media activity can never monopolize circuits or delay direct messaging.

### 19.2 Persistent DM Outbox (`MeshSocialRepository`)
In-memory coroutine retry loops failed to survive app kills or system reboots. Undelivered DMs are now serialized to `app_settings["pending_dm_outbox"]`.
- When a direct send fails, the packet is placed into the persistent queue.
- Reconnect triggers (Tor reaching `READY`, peer `ANNOUNCE_PEER` receipts, or opening a chat thread) flush pending outbox DMs immediately to the target onion address.
- The outbox worker no longer pauses while a video player is mounted (the `PreloadManager.isVideoActive` / `currentlyPlayingUrl` gate from `679a5a1` was removed 2026-10-07; those flags were often never cleared, stalling DMs indefinitely). `VideoPlayer` now also clears `isVideoActive` for non-direct sources and off-screen slides.
- Receivers send `DM_ACK` fire-and-forget on `AppScopes.io`, never inline on the inbound handler.
- **Limits (2026-10-08, register R8 / review D05).** Each entry's queue time and its number of deliveries without a `DM_ACK` are kept in `outboxMeta`, persisted as `app_settings["pending_dm_outbox_meta"]` (`{packetId: [enqueuedAt, unackedDeliveries]}`, plain JSON so R8 cannot break it). `expireOutbox()` runs on every worker pass (every 10 s, even while Tor is down). It gives up on an entry older than `OUTBOX_MAX_AGE_MS` (7 days), or on a 1:1 DM delivered `OUTBOX_MAX_UNACKED_DELIVERIES` (50) times with no ACK. A DM it gives up on is marked `deliveryStatus = "FAILED"` unless an ACK already marked it `DELIVERED`. The chat shows a red error icon that calls `retryFailedDirectMessage`, which re-queues the identical packet (same id, nonce, ciphertext) with a fresh age. Failed connection attempts don't count toward the 50; an offline peer is covered by the age limit.
- **Only 1:1 DMs wait for an ACK** (`awaitsDmAck`): a group fan-out leg (`MESSAGE` with `group_id`) is removed after a successful send. Since `3c766cb` every `MESSAGE` had stayed queued until an ACK that never comes for groups, and was re-sent forever.
- **Event-triggered flushes** (`flushOutboxForPeer(..., force = true)`: an `ANNOUNCE_PEER` from the peer, opening the chat, Tor becoming ready) skip the exponential backoff but keep a 15 s spacing (`OUTBOX_EVENT_MIN_INTERVAL_MS`). The 10 s worker keeps the backoff (10 s doubling to 5 min).
- Saves take the snapshot under a mutex (`persistOutboxNow`), so two quick saves can't land out of order.
- **Queued group messages** (`pending_group_messages`) are flushed under the identity of the local echo's `senderPub` and as `v = 2` (`pendingGroupPacket`). Before, they always went out as the main identity, so the AAD check failed at the recipient for every burnable-identity sender.

### 19.3 Bi-directional Message Synchronization (`DM_SYNC_REQUEST`)
Upon establishing peer presence or application start, nodes query `MessageDao.getLatestReceivedTimestamp(peerPub)` and dispatch a `DM_SYNC_REQUEST(since: Long)`.
The recipient queries `MessageDao.getMessagesSentAfter(...)` and replays any missing `MESSAGE` packets directly over the fast-lane. The existing idempotency of `messageDao.insertMessage` (`OnConflictStrategy.REPLACE`) ensures zero duplicate message creation.

### 19.4 Peer Cooldown Dynamic Reset & Verification Alignment
- Peer failure cooldown is capped at 120s max (preventing 1-hour lockout traps). (Lost in later commits and restored 2026-10-07 — see §15.4.)
- Incoming authenticated packets from a peer immediately clear any failure cooldown on the peer's onion address. (Removed in `4579860`, restored 2026-10-07.)
- `ANNOUNCE_PEER` signature verification accepts both `CryptoService.encodeForSigning` and legacy pipe payloads, ensuring peers are accurately marked `isOnline = true`.
- Typing indicators feature a 6-second auto-expiration guard, immediate dismissal upon message delivery, and a 4-second client-side idle debounce.

## 20. Feed Engagement Tracking, Slide Position Persistence & Playback Hardening (2026-09-09)

### 20.1 Immediate Swipe-Away History & Multi-Key Exclusion
Previously, swiping away a slide only invoked `markItemViewed` if a 4-second dwell timer elapsed. If a user swiped away while the card was loading or within 3 seconds, the item remained unread (`isRead = false`), was never registered in `swipe_tracker`, and was omitted from `cachedExcludedIds`.
- `UnifiedFeedTab.kt` tracks page transitions: whenever the pager settles on a different item, the slides moved past are immediately marked read (`markItemReadState`), added to viewed history (`markItemViewed`), and recorded in the swipe tracker (`recordItemSwiped`).
- **By item, not by page (2026-10-09).** The settled item is tracked by id (`lastSettledItemId`), together with the ids of the list at that moment (`lastSettledListIds`). `itemsSwipedPast` works out what was passed:
  - over an unchanged list, every item between the previous and the current one (a fling passes several);
  - if the list changed in between, only a previous item directly next to the current one;
  - nothing after a jump to the top, a mode switch, or when the previous item has left the list.
- The old page-index range broke whenever the list changed under the pager. A mesh post arriving at the top moved the current post down a page, and the new post was marked viewed and swiped without being seen. A replaced list followed by a jump to the top marked every item between the top and the old page (seen in device logs as five posts "swiped away" within 10 ms). Text posts were lost from the Mesh view for good that way.
- The 4 s dwell effect is keyed on the settled item id as well. It no longer marks an item that was replaced at the same page, and a list shift that keeps the same item on screen isn't a new slide for `onSlideViewed`.
- Tested (unit: `FeedSwipeMarkingTest`).
- `EngagementRepository.recordSwipe()` writes the raw `itemId`, normalized ID (`normId`), and canonical key (`canonicalKey`) into `swipe_tracker`.
- `NoSlopViewModel.loadMoreFeedItems()` filters candidates against `cachedExcludedIds` across raw, normalized, and canonical keys, ensuring swiped items are permanently excluded from the Live Feed. Since 2026-11-03 that walk is in `computeFeedBatch`, off the main thread for appends (§16.29).

### 20.2 Cold-Start Slide Position Persistence & Race Condition Elimination
`UnifiedFeedTab.kt` previously initialized `hasRestoredInitialPosition = true` on the first frame if `savedTargetId` was null. Because `NoSlopViewModel` loads `saved_feed_active_id` asynchronously from Room on `Dispatchers.IO`, `savedTargetId` was momentarily null during early composition. Additionally, Room's initial empty emission on cold start caused `NoSlopViewModel` to fall into `else { loadMoreFeedItems() }`, discarding `saved_feed_list`.
- `isSavedPositionLoaded` StateFlow in `NoSlopViewModel` indicates when Room DB retrieval is complete.
- `NoSlopViewModel` ignores Room's initial empty emission (`feeds.isEmpty() && meshes.isEmpty()`), waiting for disk contents to emit before building `restoredFeed`.
- `UnifiedFeedTab.kt` gates position restoration on `isSavedPositionLoaded == true`, scrolling to the saved target via `pagerState.scrollToPage(index)` before permitting any position saves.
- `saveFeedPosition` centers `itemsToSave` around the active `itemId` rather than naive `takeLast(100)`, ensuring early slides are never dropped from `saved_feed_list`.
- The settled item (`lastSettledItemId`) is set to the restored item on cold start to avoid false swipe triggers on the initial scroll.

### 20.3 Fair Round-Robin Creator Variety for 40+ Channels
In `takeRoundRobin()`, sorting priority creator queues strictly by `effectiveDate` descending caused ~10 frequent daily uploaders to permanently occupy the top positions of `rawVideos`. Because each batch requested only 5 videos, the other 30+ creators were never reached until all 15 videos from the first 10 creators were consumed (~150 slides).
- `NoSlopViewModel.takeRoundRobin()` partitions and shuffles priority creator queues so every batch draws from 5 different creators across the user's entire list of 40+.
- `FeedRepository.kt` randomizes `rampUpCreators` and expands the background creator sample to 8 channels per sync.

### 20.4 Tor Stream Resolution, Age-Gate Fast-Fail & Circuit Hopping
- **Age-Gate Fast-Fail**: `YouTubeInternalClient.kt` inspects `playabilityStatus.reason` for *"age"*, *"inappropriate"*, or *"private"*, bailing out in 0.1s instead of wasting 40s hopping 6 circuits for videos that require Google account authentication.
- **Fast-fail Dead Circuits**: On `SocketTimeoutException` (`Read timed out`), `YouTubeInternalClient` immediately increments `streamNonce` to jump to a fresh Tor circuit.
- **Circuit Construction Timeouts**: Set 20s connect/read timeouts and 25s call timeout in `playerClient()`, providing Tor sufficient time (14–18s) to build fresh 3-hop circuits on mobile networks.
- **Dead Invidious Fallback Elimination**: Bypassed dead public Invidious and Piped instances over Tor, eliminating 50s socket exhaustion.
- **Bandwidth Contention Prevention**: When `VideoPlayer` mounts a fresh player, it immediately cancels any duplicate background `doWarmUp` download in `PreloadManager` for that URL.
- **Dedicated Visible Player Resolution**: Restricted `VideoPlayer` network resolution to `isVisible == true` so off-screen next slides do not steal bandwidth or lock resolve mutexes.
- **False-Alarm Banner Elimination**: Removed false-alarm `setTorStatusMessage` triggers from background offline-peer checks in `TorService.kt`, and auto-cleared `torBlockedMessage` on media progress (`noteMediaProgress()`) and playback readiness.

### 20.5 Background Feed Sync Throttling & Banner Auto-Dismissal
- `PreloadManager.kt` maintains `isVideoActive` while videos are resolving, buffering, or playing.
- `FeedRepository.kt` pauses Phase 2 and 3 background RSS, category, and creator sync while `isVideoActive || currentlyPlayingUrl != null`, giving foreground playback 100% of Tor's bandwidth.
- Phase 2 & 3 background sync executes asynchronously so `refreshFeeds()` returns immediately after Phase 1 Ramp-Up.
- Added a 5-second auto-dismiss timeout to `isResettingFeed` in `UnifiedFeedTab.kt` so the "Fetching fresh content..." banner never gets stuck on screen.

### 20.6 Search Relevance & Concurrency Unblocking
- `NoSlopViewModel.searchAndCreateCustomFeed()` runs even when background feed sync is active (`isRefreshingFeeds`).
- `syncFilterMode()` preserves `activeSearchQuery` during active searches.
- ~~Search feed sorting prioritizes videos at the top and preserves exact relevance order from the search API (`lastSearchResultIds`).~~ **Replaced in the search round (2026-10-13):** results are ordered page by page, newest first within a page, and paged as the user swipes (§17.25).
- Search results replace the active feed instead of appending to the live feed.

### 20.8 History Filter Chronological Ordering, 30-Slide Batches & Instant Return
Previously, using the History filter presented several severe defects:
1. `specificNeeded` evaluated to 3 on `isInitialLoad` when switching to History. Because `UnifiedFeedTab.kt` requires `unifiedItems.size >= 5` to trigger infinite scroll, History was permanently trapped at 3 slides.
2. `viewedHistoryDao.insertViewedItem` used `OnConflictStrategy.IGNORE`. Re-viewed content never had its `viewedAt` timestamp refreshed.
3. `sortedHistory` sorted items by `viewedIdsList.indexOf(it.id)`. When an item's ID did not exactly match the stored key representation, `indexOf` returned `-1`, sorting unviewed items to the front ahead of real history.
4. Dismissing the History filter called `syncFilterMode("Live Feed", forceRefresh = true)`. Passing `forceRefresh = true` bypassed `cachedDefaultFeed`, clobbered `savedFeedItemId`, and fired `refreshFeeds()` over Tor, causing a 20-second delay and returning a brand new feed.

**Implementations Applied:**
- `ViewedHistoryDao.insertViewedItem` uses `OnConflictStrategy.REPLACE` so every dwell or swipe updates `viewedAt = System.currentTimeMillis()`.
- `NoSlopViewModel.loadMoreFeedItems()` handles `"History"` with an instant in-memory O(1) map resolution against `viewedHistoryRecords.value` (sorted by `viewedAt DESC`), bypassing all heavy feed filtering, regexes, and network sync.
- History, Liked, and Saved batches default to 30 items, allowing smooth infinite scrolling past slide 27.
- Dismissing filter chips and clearing modal filters calls `syncFilterMode("Live Feed", forceRefresh = false)`, immediately restoring `cachedDefaultFeed` and scrolling to `savedFeedItemId` with zero delay.
- `LaunchedEffect(filterMode) { lastSettledItemId = null }` in `UnifiedFeedTab.kt` prevents filter switches from registering false swipe-away events against vacated slides.
- The "See Old Posts" button on the Mesh "Nothing New Here" card is conditionally rendered only when `viewModel.hasMeshPosts` is true.

### 20.7 Mesh Tab Instant Empty State & Position Restoration on Return
Previously, toggling to the Mesh tab checked `if (isRefreshing)` before checking for Mesh empty state. Because background clearnet feed sync was running over Tor, `isRefreshing` remained true for up to a minute, displaying "Curating your feed..." over the Mesh tab despite no clearnet feeds belonging to Mesh mode. Additionally, `loadMoreFeedItems()` in `NoSlopViewModel` triggered `refreshFeeds()` whenever `unseenFeeds.isEmpty()`, which was always true on the Mesh tab.
- `computeFeedBatch` starts a refresh only in feed modes (`isFeedMode`: Live Feed or Random) and only when nothing unseen is left, preventing Mesh switches from firing clearnet sync.
- `UnifiedFeedTab.kt` prioritizes `filterMode == "Mesh"` in the empty state container, instantly rendering the "Nothing New Here" card by default with zero delay.
- The "See Old Posts" button on the "Nothing New Here" card is conditionally rendered only when `viewModel.hasMeshPosts == true`.
- The tab-switching restore mechanism uses a dedicated `LaunchedEffect(restoreItemId, unifiedItems.size)` independent of the one-time cold-start flag, restoring the exact slide position when returning to "All".
- On tab clicks ("All" / "Mesh"), `lastSettledItemId` is cleared so tab switches do not trigger false swipe-away events against the vacated slide.
- **Mode switch from a pager load (2026-10-09).** `loadMoreFeedItems(mode)` for a mode other than the current one now switches the mode the way `syncFilterMode` does: it caches the Live Feed, empties the list, clears `sessionLoadedIds`, resets "See Old Posts" for Mesh and updates `currentFilterModeFlow`. The feed screen's `syncFilterMode(mode)` is a no-op once the mode matches, so when the pager's load ran first the All feed's session ids stayed behind. Mesh posts that had been loaded into the All feed but never reached were then hidden from Mesh.
- **Infinite scroll appends (2026-10-09).** In the specific-filter path (Mesh, My Content, Videos, Images, Audio, Articles, search) only the first batch of a mode fills the list and scrolls to the top. Later batches are appended. They used to replace the list and jump to the top, so with more than one batch of mesh posts the user lost the first batch, and the jump marked posts in between as seen.

### 20.8 History Filter Chronological Ordering, In-Memory Fast Path & Search Integration
Previously, using the History filter presented several severe defects:
1. `specificNeeded` evaluated to 3 on `isInitialLoad` when switching to History. Because `UnifiedFeedTab.kt` requires `unifiedItems.size >= 5` to trigger infinite scroll, History was permanently trapped at 3 slides.
2. `viewedHistoryDao.insertViewedItem` used `OnConflictStrategy.IGNORE`. Re-viewed content never had its `viewedAt` timestamp refreshed.
3. `sortedHistory` sorted items by `viewedIdsList.indexOf(it.id)`. When an item's ID did not exactly match the stored key representation, `indexOf` returned `-1`, sorting unviewed items to the front ahead of real history.
4. Dismissing the History filter called `syncFilterMode("Live Feed", forceRefresh = true)`. Passing `forceRefresh = true` bypassed `cachedDefaultFeed`, clobbered `savedFeedItemId`, and fired `refreshFeeds()` over Tor, causing a 20-second delay and returning a brand new feed.
5. In `UnifiedFeedTab.kt`, swiping past an item in History triggered `recordItemSwiped` and `markItemViewed`, re-inserting the slide at the current timestamp and displacing the active list.

**Implementations Applied:**
- `ViewedHistoryDao.insertViewedItem` uses `OnConflictStrategy.REPLACE` so every dwell or swipe updates `viewedAt = System.currentTimeMillis()`.
- `NoSlopViewModel.loadMoreFeedItems()` handles `"History"` with an instant in-memory O(1) map resolution against `viewedHistoryRecords.value` (sorted by `viewedAt DESC`), bypassing all heavy feed filtering, regexes, and network sync.
- `viewedHistoryRecords` uses `SharingStarted.Eagerly` in `NoSlopViewModel.kt`, guaranteeing that history records are immediately active and fresh in memory even without UI subscribers.
- Real-time search query filtering is integrated into `loadHistoryBatch`, allowing users to search their viewed history by keyword across titles, authors, excerpts, and content.
- `unconsumed` checks `com.noslop.app.data.getCanonicalItemKey(it) !in currentKeys` and performs a clean return when empty, preventing duplicate re-appending or loopback to slide 0 when scrolling past slide 30.
- Viewed items (`isRead = 1`) in `feed_items` are protected from deletion in `deleteYouTubeItems` and `clearUnsavedItems`. Retention has its own rules (§7.6): it keeps saved items and anything in `viewed_history`.
- `loadHistoryBatch` automatically reconstructs historical YouTube items on the fly from their `yt_VIDEO_ID` stored in `viewed_history` if their rows were purged in earlier versions, enabling continuous infinite scrolling through all historical content.
- In `UnifiedFeedTab.kt`, `recordItemSwiped` and dwell-time `markItemViewed` are guarded with `if (filterMode != "History" && filterMode != "Saved" && filterMode != "Liked")`. Merely browsing historical items does not mutate timestamps or displace active pager items.
- Dismissing filter chips and clearing modal filters calls `syncFilterMode("Live Feed", forceRefresh = false)`, immediately restoring `cachedDefaultFeed` and scrolling to `savedFeedItemId` with zero delay.

### 20.9 Content Mix Variety, Media Classification & Non-Blocking Background Sync
Previously, users experienced Live Feeds that quickly degraded into 100% video, with audio showing zero items and images/articles repeating stale content:
1. `FeedRepository.kt` wrapped background RSS and category sync in `while (currentlyPlayingUrl != null || isVideoActive) { delay(4000L) }`. Because the user is browsing the feed playing videos, this loop spun indefinitely, completely blocking background fetching of RSS articles, NASA images, and Music audio.
2. In `NoSlopViewModel.kt`, `specificFeeds` for Audio strictly checked `it.mediaType?.contains("audio") == true`. Audio items from the Internet Archive, Openverse, and podcast RSS feeds without explicit `mediaType` fields were rejected and misclassified as articles.
3. Swiping past audio, image, and article items in the Live Feed placed their IDs into `cachedExcludedIds`. In `NoSlopViewModel.kt`, content-type filter tabs (`Videos`, `Audio`, `Images`, `Articles`) were subjected to the aggressive `cachedViewedIds + cachedExcludedIds` purge, clearing out all available items and leaving tabs at 0 items or frozen at 3 items.

**Implementations Applied:**
- Replaced blocking while-loops in `FeedRepository.kt` with non-blocking Tor staggers (`delay(1000ms)`), allowing RSS articles, NASA images, and Music audio to fetch continuously in the background while videos play.
- Unified media detection helpers (`isAudioFeedItem`, `isVideoFeedItem`, `isImageFeedItem`, `isArticleFeedItem`) in `NoSlopViewModel.kt`, ensuring audio tracks (MP3/FLAC/AAC) and images are recognized consistently across the entire pipeline.
- Raised batch size for all specific filters (`Videos`, `Audio`, `Images`, `Articles`, `Mesh`, `History`, `Liked`, `Saved`) from 3 to 30, unblocking infinite scrolling past slide 27.
- *(Replaced 2026-11-11: these tabs skip what was seen again, and fetch more of their type when they run out, §16.41.)* Exempted specific content-type filter tabs (`Videos`, `Audio`, `Images`, `Articles`) from the aggressive `cachedViewedIds` purge, restoring full browsing capability in those tabs.
- *(Replaced: the Live Feed now never brings back items the user saw, swiped or reacted to.)* Added fallback bucket selection in `NoSlopViewModel.loadMoreFeedItems()` so that if all fresh audio, images, or articles in the database have been viewed, the Live Feed interleaver falls back to un-swiped items from the library instead of starving the bucket and backfilling with 100% video.

### 20.10 Tor Resolve Priority & Bandwidth De-Contention
- **Resolve Permit Priority**: In `YouTubeInternalClient.kt`, background preloads (`isPreload = true`) now use a 2-second timeout on `playerResolveGate` and yield immediately if permits are busy, preventing speculative preloads from locking out the active on-screen video.
- **Bandwidth Concentration**: Reduced `MAX_PRELOAD` from 4 to 2 in `PreloadManager.kt`, focusing Tor connection bandwidth on the active and immediate next slide for instant startup on swipe. *(It is back at 4, with lookahead paced as §16.30 describes.)*

## 21. Non-Admin Group Chat Parity, Tri-Channel Transport & Video Buffer Resilience (2026-09-09)

(See previous section for group chat, tri-channel transport isolation, and video buffering details.)

## 22. Peer Mesh Content Lists, Severable Creator Architecture & Tor Daemon Teardown (2026-09-10)

(See previous section for content modal lists, author feed fast-path, and creator mode architecture.)

## 23. Security & Cryptographic Audit Remediation (2026-09-11)


### 23.14 Follow System Rollback & DMs Node Info Modal Swipe-Down Parity (v0.6.0-alpha)
* **Sovereign Burnable ID Alignment & Follow Rollback**: The secondary burnable ID system (temporary contact pairing over Tor) already provides sovereign, privacy-preserving connections to discoverable creator nodes without exposing the user's primary identity. Removed redundant "Follow Creator" / "Unfollow Creator" UI toggles across `PeerItem.kt`, `FeedCard.kt`, and `ChannelPreferenceModal.kt`, removed the `Following` badge from `FeedCard.kt`, and reverted feed interleaver prioritization back to pure chronological sorting.
* **DMs Node Info Modal Bottom Sheet Architecture (`ContactCardDialog`, `DMsTab.kt`)**: Converted `ContactCardDialog` from a rigid centered `Dialog` to a Material 3 `ModalBottomSheet` with `skipPartiallyExpanded = true` and `BottomSheetDefaults.DragHandle`. Unified `selectedDiscoverableNode` in `DMsTab.kt` to share `ContactCardDialog`. Wrapped contents in `verticalScroll(rememberScrollState())` with `32.dp` bottom padding, ensuring all action buttons ("Connect", "Remove", "Ban Node 🚫", "Close") remain fully accessible and visible regardless of screen height, and enabling standard swipe-down-to-close gesture handling.

### 23.13 Decentralized Group Directory Sync, Node Blacklisting & ProGuard Hardening (v0.5.8-alpha)
* **Decentralized Group Member Directory Synchronization**: `GroupInvitePayload`, `GroupUpdatePayload`, and `GroupSyncPayload` carry `memberDetails: Map<String, GroupMemberInfo>` containing members' handles, onion addresses, and X25519 public keys (`encPublicKey`). Nodes store these as un-trusted group peers (`isTrusted = false`), enabling pairwise X25519 DM encryption for group messages without exposing peers as 1:1 DM contacts.
* **Group Catchup & Multi-Candidate Verification**: Nodes issue `GROUP_QUERY` packets to resolve missing keys. Responding nodes generate `GROUP_SYNC` packets signed by the admin or sender. `HandshakePacketHandler` verifies signatures against all current group members and admin candidates. Since 2026-11-06 the answer goes straight to the member who asked (WIRE_PROTOCOL_REFERENCE.md §3 GROUP_SYNC).
* **Mesh Node Firewall Blacklisting**: `PreferencesRepository.BannedNode` stores blacklisted node keys. `GossipService.processIncoming` evaluates `repo.isNodeBanned(senderId)` and discards all incoming packets before deduplication or routing.
* **ProGuard Reflection Safety**: Added `@Keep` across all `Packets.kt` payload models and configured `proguard-rules.pro` with `-keepattributes Signature,InnerClasses,EnclosingMethod` to safeguard Gson `TypeToken` generic types under R8 full minification.

### 23.12 Tiered Sovereign Backups, Media Exclusion & Identity Lifecycle Advisory Prompts (v0.5.7-alpha)
* **Tiered Backup Architecture**: `BackupManager.exportData` accepts `BackupMediaOption`:
  * `BackupMediaOption.NONE`: Restricts archive contents to `database.db`, `identity_backup.json`, `api_keys_backup.json`, and preference XMLs, generating a ~100 KB payload that transfers instantly.
  * `BackupMediaOption.OWNED_ONLY`: Queries `mesh_posts` and `chat_messages` for media IDs authored by local public keys (`myPubKeys`) and bundles only those files (plus `.mine` attachments) from `Pictures/NoSlop`, `Movies/NoSlop`, `Music/NoSlop`, and `Downloads/NoSlop`.
* **Identity Lifecycle Advisory Prompts**: `NoSlopViewModel.backupPromptReason` triggers a Material 3 advisory modal explaining serverless recovery and prompting for an immediate export when identity or creator keypairs change (`ONBOARDING_COMPLETED`, `DISCOVERABILITY_CHANGED`, `CREATOR_MODE_CHANGED`, `CREATOR_IDENTITY_BURNED`).

### 23.11 Mesh Video Transfer Stabilization & Loopback Proxy Isolation (v0.5.6-alpha)
* **Local Proxy Loopback Isolation**: `HttpClientProvider.loopbackClient` enforces `Proxy.NO_PROXY` for requests targeting `127.0.0.1` and `localhost`. Eliminates `Connection reset` and `Broken pipe` exceptions previously caused by `torClient` routing local ExoPlayer proxy connections through the Tor SOCKS daemon when "Route Clearnet via Tor" was enabled.
* **Unthrottled Background Chunk Pipeline**: Removed blocking `isVideoActive` checks in `MediaManager.requestNextChunks`. Downloads continue without interruption across background navigation and tab changes. Switched `MeshTransport` to suspending `mediaSemaphore.acquire()` (3 permits), preventing packet loss on high-latency Tor hidden service circuits.
* **Seen State Playback Gating**: `NoSlopViewModel.markItemViewed` and `recordItemSwiped` strictly verify that attached mesh media exists on disk and has commenced playback (`playedMeshPostIds`) before applying seen timestamps or swipe exclusions.
  * **2026-10-09:** the check is `isMeshMediaUnseen(post)`. It applies only to posts with a mesh media id in `mediaUrl`, and not to file attachments (the card is the whole post; downloading is optional). Posts without mesh media (text, clearnet shares) are never held back. A post with a media type but no media id used to be held back for good.
  * `markMeshMediaPlaybackStarted` is now called for every kind of mesh media: by `VideoPlayer` on playback, by `AudioPlayer` (new `onPlaybackStarted` parameter) when audio starts playing, and by `FullScreenMeshCardV2` when a downloaded image or GIF is on screen. Only video used to report, so image, GIF and audio posts were never marked seen and kept returning in Mesh as new.
  * Mesh posts without a clearnet or media URL are keyed by their id in `getCanonicalItemKey`. They used to be keyed by their first 80 characters (`mesh_title_…`), so two text posts that began alike hid each other in the feed, and viewing one marked the other as seen. Clearnet shares are still keyed by their URL, so one link shared by several peers shows once. Tested (unit: `MeshCanonicalKeyTest`).

### 23.10 Broadcast Slide Stability, Mesh Post Editing & Swipe-Down Bottom Sheets (v0.5.6-alpha)
* **Broadcast Recomposition Stability**: `NoSlopViewModel.kt` promotes `localKeys` and `burnableKeys` to `SharingStarted.Eagerly`. Eliminates transient `null` evaluation cycles in `UnifiedFeedTab.kt` that caused index-0 pager key oscillation and slide flickering. `allMeshes` filter accommodates both primary and burnable identities.
* **Mesh Post Editing Wire Protocol**: `EditPostPayload` transmits updated content, `media_id`, `media_metadata`, and `privacy`. `MeshSocialRepository.editMeshPost` signs with the corresponding identity and broadcasts with `hops = 6` (or 1 for friends-only). `PostPacketHandler.handleEditPost` validates Ed25519 signatures and applies SQLite updates via `postDao.updatePostDetails`.
* **Broadcast Editing UI**: `OverlayInteractions` renders an `Edit` action button for post authors. `UnifiedFeedTab` opens the broadcast modal in edit mode pre-filled with post content and media.
* **Bottom Sheet Gesture Navigation**: `ChannelPreferenceModal` and the feed User Profile modal migrate from `AlertDialog` to Material 3 `ModalBottomSheet` with nested scroll coordination for content lists.

### 23.9 Media Startup Masking, 60-Day Creator Depletion & Mindful Break Reminders (v0.5.6-alpha)
* **Splash Screen Media Readiness**: `MainActivity.kt` gates dismissal on `viewModel.isSavedPositionLoaded` and calls `PreloadManager.awaitPlayerReady()`, masking video buffering behind the splash curtain until ExoPlayer is in `STATE_READY`.
* **Wikipedia Thumbnail Extraction**: `WikipediaApiClient` queries `piprop=thumbnail|original&pilicense=any&pithumbsize=800` with Wikipedia REST summary API fallback; `ArticleMetadataResolver` handles inverted `og:image` meta tags.
* **Seen & Reacted Content Exclusion**: Room `mesh_reactions` and `mesh_votes` anchor IDs are cached (`cachedReactedAnchorIds`) and excluded alongside `cachedExcludedIds` and `cachedViewedIds` in `NoSlopViewModel`. Stale item resurrection in `unseenFeeds` and `saved_feed_list` is eliminated.
* **60-Day Freshness & All Creator Sourcing**: `FRESHNESS_MAX_AGE_MS` set to 60 days; `FeedRepository.kt` syncs all configured creators without sampling truncation.
* **Creator Depletion Milestone Card**: Injects `UnifiedItem.CreatorDepletion` when creator content is depleted, prompting discovery search before delivering fresh random content.
* **Mindful Break Reminders**: Enabled by default (time-based, 30-minute interval, with slide-counter mode). Scheduled directly into the Live Feed and rendered with 1-tap exit and continue options.
* **Instagram & TikTok Definitions**: Registered in `SourceLibrary` and `ApiKeyRepository.SERVICES` for key-configured social clearnet ingestion. (Removed on 2026-11-06: neither platform's rules allow an app like NoSlop to read its content.)

### 23.8 Fast Peer Pairing, Broadcast Alerts, Rubbish Dumping & Video Timeline (v0.5.5-alpha)
* **Tor v3 Handshake Pairing Latency**: Handshake connect timeout tuned to 28s with 2 attempts; removed spurious duplicate USER_HANDSHAKE broadcasts on directed delivery failure and decoupled inventory sync from initial handshake dispatch.
* **Direct Notification Deletion**: Connection request notifications are purged directly from `notifications` table by sender public key and notification ID upon popup resolution.
* **Broadcast Alerts & Rubbish Dump Cycle**: `PostPacketHandler` dispatches system notifications for verified non-self broadcasts; `purgeOrphanedPeerContent()` sweeps orphaned posts, comments, and media files from removed peers every 30m without affecting burnable identities.
* **Interactive Playhead & Back-Buffer**: ExoPlayer retains 60s back-buffer in RAM to prevent network rebuffering on backward seek; playhead scrubber features `MM:SS` duration timestamps, keyframe sync, and 3.5s auto-hide fade animations.
* **Clearnet Creator Modal Content List**: `ChannelPreferenceModal` renders a scrollable list of cached creator items with 52dp thumbnails, excerpts, and date metadata.

### 23.7 Bi-Directional Peer Disconnect, Media Purging & Sync Hardening (v0.5.4-alpha)
* **Bi-Directional Disconnect (`PEER_REMOVED`)**: When a contact is deleted, the node dispatches a signed `PEER_REMOVED` packet directly to the remote peer's onion address using the matching identity keypair (`getIdentityForPeer`). Receipt of `PEER_REMOVED` or a targeted `USER_EXIT` triggers local deletion of the peer without remote re-notification, guaranteeing symmetric removal across both accounts. The notice is repeated until the other phone confirms it, within limits (§16.100).
* **On-Disk Media Purging**: Peer deletion queries all posts, DMs, and comments by that author, collects all media identifiers, and calls `MediaManager.deleteMediaFiles()`, removing `.mp4`, `.jpg`, `.part`, and `.mine` files across external and internal media folders. Database deletions wipe by author public key and handle (`authorHandle = ?`), and `NoSlopViewModel` evicts deleted mesh items immediately from the active feed.
* **Total Factory Reset**: `NoSlopRepository.factoryReset()` purges all media files, drops all SQLite tables, deletes encrypted and fallback SharedPreferences, unregisters Tor hidden services, and cleanly restarts the application process via `android.os.Process.killProcess`.
* **Sync Response Firewall Bypass & Legacy Signatures**: `GossipService.processIncoming` permits `isSyncPacket` (`SYNC_RESPONSE`, `INVENTORY_SYNC_REQUEST`, `SYNC_REQUEST`) and `DELETE_POST` through the trust firewall. `MeshPacketVerifier`, `PostPacketHandler`, and `SyncPacketHandler` support both length-prefixed `encodeForSigning` and legacy pipe-delimited signatures. Connecting peers receive cached `ANNOUNCE_DISCOVERABLE` packets for all known discoverable creator nodes.
* **Export IO Streaming & Latency Tuning**: Backup export and import execute on `Dispatchers.IO`, write temp archives to `externalCacheDir`, and present a confirmation popup dialog upon completion. Handshake packets fail fast at 15s to the persistent outbox during Tor v3 directory publication, eliminating multi-minute pairing stalls.

### 23.6 Migration 13 → 14, Group Message Gate & Word Cloud Recovery (v0.5.3-alpha)
* **Migration 13 → 14**: Scans `chat_messages` for legacy `ENC:GCM:` group rows, decrypts via legacy unauthenticated GCM, re-encrypts under `ENC:GCM2:` with Additional Authenticated Data (`"$groupId|$msgId"`), and updates both ciphertext and IV.
* **GroupMessageGate Architecture**: `DmPacketHandler.handleGroupMessage` delegates acceptance decisions to a pure, stateless evaluation gate (`GroupMessageGate`), enabling comprehensive JVM test coverage over group membership, author verification, and signature validity without Robolectric or instrumentation overhead.
* **Word Cloud Restore**: Allows fresh devices to deterministically derive Ed25519 signing keys and X25519 encryption keys directly from the 12-word mnemonic phrase via HKDF-SHA512. Detects legacy pre-v0.5.1 identities (`identity_version < 2`) and protects them against loss.

### 23.5 Dual-Identity Deletion & Download UX Resilience (v0.5.2-alpha)
* **Dual-Identity Post Deletion**: Mesh post deletion resolves the active signing key from either the user's primary identity or burnable creator identity (`burnableKeys`). The `DELETE_POST` packet is stamped and signed with the matching author key, ensuring peer firewalls and tombstone checks validate the request.
* **Responsive Media Download Feedback**: The media download state machine distinguishes between un-started downloads and in-flight chunk requests. While awaiting the initial Tor circuit handshake (0 bytes received), the UI renders an animated indeterminate progress bar rather than a static zero-percent indicator.

### 23.1 Group Messaging E2EE Fan-out & At-Rest Encryption
* **Pairwise Fan-out**: Group message bodies are encrypted per-member using that member's X25519 key agreement and ChaCha20-Poly1305 AEAD. Cleartext gossip relaying has been completely eliminated.
* **Store-and-Forward Outbox**: Undelivered group messages for offline members are stored in `pending_group_messages` table and flushed on peer connect with automatic 7-day expiration.
* **At-Rest Encryption with AAD**: Group chat message bodies stored in Room are encrypted under Android Keystore AES-256-GCM via `GroupMessageCrypto.encrypt`/`decrypt` (Room version 13, `MIGRATION_12_13`). Encryption fails closed (never falls back to plaintext or ephemeral keys on Keystore failure in production), caches `SecretKey` in memory, uses prefix `ENC:GCM2:`, and cryptographically binds message ID and group ID via Additional Authenticated Data (AAD).

### 23.2 Hardened Tor Control & Address Derivation
* **UNIX_ONLY Sockets**: `TorControlChannel` uses `Mode.UNIX_ONLY` bound to app-private `filesDir/tor/ControlSocket`. The loopback TCP control port 9051 is closed, with post-bootstrap verification.
* **Collision Derivation**: On hidden service collision, `TorService` derives the `.onion` address using `CryptoService.getPublicKeyFromPrivateKey()`.

### 23.3 Deterministic HKDF Identity Derivation & Severable Teardown
* **HKDF Seed Derivation**: `CryptoService.deriveIdentityFromSeed()` derives Ed25519 and X25519 keypairs via domain-separated HKDF-SHA512 (`noslop-identity-ed25519-v1` and `noslop-identity-x25519-v1`).
* **Severable ID Burn**: `setCreatorEnabled(false)` unregisters secondary hidden services, broadcasts `USER_EXIT`, and removes keys from disk.

### 23.4 Schema Export & Consolidation
* **Room Schema Safety**: Schema export enabled (`exportSchema = true`), schema exported to `app/schemas/com.noslop.app.data.NoSlopDatabase/13.json`, and `room-testing` added.
* **Code Consolidation**: Extracted `ProxyAuth.kt` for proxy signing, `compressImageFile` in `MediaUtils.kt`, `JsonUtils.kt` for JSON/HTML processing, and unified deployment runners in `HubSetupScreen.kt`.

### 22.1 Peer Mesh Content List & Direct Filtered Feed Navigation
Previously, User Info modals in `FullScreenMeshCardV2` only displayed a minimal text list for temporary contacts, while `ContactCardDialog` in `PeerItem.kt` and the Discoverable Node modal in `DMsTab.kt` lacked mesh post listings entirely.
* **`PeerMeshContentList` Composable**: Renders a scrollable list of an author's mesh broadcasts with 52dp rounded media thumbnails (Base64 bitmaps, Coil web/clearnet URLs, or media icons), timestamps, and two-line body excerpts parsed with `MarkdownUtils.parseMarkdown(...)`.
* **Author Feed Fast-Path Loader**: In `NoSlopViewModel.kt`, added a dedicated `Author:$authorPub` fast-path at the top of `loadMoreFeedItems()` (matching `History` and `Saved`), populating all broadcasts by that author from `allMeshes` chronologically without being pruned by discovery deduplication or `cachedViewedIds`.
* **Scroll Positioning & Guarding**: Tapping any post in `PeerMeshContentList` switches `selectedTab = 0`, sets `filterMode = "Author:$authorPub"`, and immediately scrolls to the tapped post index via `_restoreScrollPositionEvent`. In `UnifiedFeedTab.kt`, `forceScrollToTop` is guarded against `filterMode.startsWith("Author:")` to prevent scroll collisions.

### 22.2 Creator Mode Severable Identity Architecture
To maintain sovereign identity separation between personal direct messages and public mesh broadcasts:
* **Creator ID Sharing in Studio (`CreatorStudioTab.kt`)**: Added a **Creator ID 🪪** action to Creator Studio. Tapping it opens `QRShareSheet` with the node's `burnableIdentity` (the severable secondary Tor `.onion` address) and `isCreator = true` in the QR JSON payload, ensuring followers connect to the secondary identity.
* **Decoupled Creator Controls & Disconnect Warning (`SettingsTab.kt`)**: Un-nested the Creator Node switch from Discoverability so it remains accessible at all times. Toggling Creator Mode OFF triggers an `AlertDialog` warning that all connections established via the Creator ID will be lost.
* **Discoverability Deactivation Guard**: `setDiscoverableEnabled(false)` in `NoSlopViewModel.kt` only sends `USER_EXIT` if Creator Mode is also disabled, keeping the Creator Identity active on Tor.
* **Dual-Identity Targeted Broadcast Routing (`MeshSocialRepository.kt`, `GossipService.kt`)**: When `is_creator_enabled == true`, `composeAndBroadcastPost` authors posts using `getBurnableIdentity()`. During `GossipService.broadcast()`, packets are dynamically stamped with `senderId = burnable.publicKeyB64` for followers (`contact_identity_$peerPub == "burnable"`) and `main.publicKeyB64` for personal friends, allowing both peer types to pass firewall validation. *(Superseded 2026-10-09: §4.2 `outboundFor` and §3.7.1.)*

### 22.3 Official NoSlop Creator Node Seeding & In-App Browser Reader
* In `NoSlopRepository.ensureDefaultDiscoverableNode()`, seeded the official NoSlop creator node into `PeerDao` using `OFFICIAL_CREATOR_PUBKEY` and `OFFICIAL_CREATOR_ONION`, with dynamic tripcode derivation. The node's identity changed on 2026-11-06 (`6bgaul...`). A former node's key goes in `NoSlopRepository.RETIRED_OFFICIAL_KEYS`: it is refused like a banned node, and its row and posts are removed on start.
* Excluded the creator's own device from rendering itself in "DISCOVERABLE NODES".
* Cleared hardcoded Stripe links (`fundMeLink = null`) so donation links are populated dynamically from live `ANNOUNCE_DISCOVERABLE` broadcasts.
* Added a clickable `$` coin badge and donation link across User Info modals opening `ArticleWebViewDialog`.

### 22.4 Tor Daemon Teardown & 40% (`loading_keys`) Hang Fix (`TorService.kt`)
* **Process Teardown (`stopTor`)**: Sends `SIGNAL HALT` to the Tor control channel, issues `ACTION_STOP` intent (`"org.torproject.android.intent.action.STOP"`) to the Android service, and polls `TOR_SOCKS_PORT` until closed before executing restarts.
* **Cache Purge on Force Restart**: Once the Tor process is terminated, safely purges `app_TorService/data/` (clearing corrupted `cached-consensus` and authority certs) so Tor performs a clean bootstrap.
* **IPv4 Directory Authority Preference**: Added `ClientPreferIPv6ORPort 0` to `torrc` to prevent authority certificate drops over IPv6.

### 22.5 Handshake Signature Verification Alignment & Creator Auto-Accept
* Updated `handleConnectionRequest` and `handleUserHandshake` in `HandshakePacketHandler.kt` with dual-mode signature verification, accepting length-prefixed `CryptoService.encodeForSigning` alongside legacy pipe payloads.
* Aligned creator setting lookup to `"is_creator_enabled"` so incoming connection requests are automatically accepted on creator nodes.
* Fixed `handleAnnounceDiscoverable` to preserve `isTemporary = peer.isTemporary`, preventing temporary contacts from flipping to permanent upon presence heartbeats.

## 24. P1 Security Fixes (2026-10-30)

Merged from `security/p1-fixes`. Nothing signed or sent on the wire changes. The
receiver rules are also in `WIRE_PROTOCOL_REFERENCE.md` §7.1.

### 24.1 Tor HTTP tunnel port
`tor-android`'s `setDefaultProxyPorts()` writes `HTTPTunnelPort 8118|auto` into
torrc-defaults. NoSlop overrode only `SocksPort`, which left an unauthenticated
HTTP CONNECT proxy into Tor on loopback for any local app. The torrc now sets
`HTTPTunnelPort 0`. Its content moved into the pure
`TorControlChannel.buildTorrc`, and bootstrap at 100% logs
`GETINFO net/listeners/{socks,httptunnel}`, so a device run can confirm the
listener is gone. Tests: `TorrcTest`.

### 24.2 SSH first-connect host keys
JSch under `StrictHostKeyChecking=yes` throws "reject HostKey", never
"UnknownHostKey", so the old probe never reached the confirmation dialog, and a
new host failed after three tries. Both passes now use `ask`: the probe captures
the fingerprint and answers no, and after the user confirms, the pinning pass
answers yes only for exactly that fingerprint, once. A changed key is refused, as
is a key swapped between the passes. A rejection without a fingerprint, or a
deploy with no confirmation callback, fails closed. Logic: `SshHostKeyPolicy`.
Tests: `SshHostKeyPolicyTest`.

### 24.3 Replay and origin
* **Comments.** `CommentDao.insertCommentSafely` (same author, not deleted, strictly
  newer wins), `editCommentSafely` and `deleteCommentWithTombstone` (an author-scoped
  tombstone in `app_settings`, which also covers a delete arriving before its create).
* **Reactions and votes.** `EngagementOrdering` applies an add or remove only if
  the signed timestamp is newer than the newest known one, a row or a removal
  tombstone. No schema change.
* **Discoverable.** `ANNOUNCE_DISCOVERABLE` is refused unless the onion derives from
  `authorId` (`CryptoService.isOnionOf`).
* **Origin.** An unsigned `origin_node` is used only if it is the author's own onion.

Tests: `ReplayAndOriginP1Test`.

### 24.4 Gossip
* `flushFirewallBuffer` replayed buffered `MESSAGE` packets through `processIncoming`,
  which never dispatches, so they were marked processed and lost. Replay now goes
  through `handleIncomingPacket`, with a single-use release token.
* Per-sender lists change only inside `ConcurrentHashMap` compute calls. Caps: 256
  buffered senders, 4,096 entries per rate-limit table (prune, then fail closed for
  new senders).
* The dedup key is `type|id|EnvelopeAuth.payloadDigest(payload)`, so a packet reusing
  a victim's id can't burn it. Relayed copies of one packet still dedup.

Tests: `GossipServiceTest`.

### 24.5 Media
* A public, friends or private `POST` or `COMMENT` `media_owner` row authorizes only if
  its author matches every restricted row (`DM`, `GROUP`, private) for that media id.
* `handleMediaChunk` drops a chunk unless it comes from the addressed sender, at a
  requested offset (`inflightLengths`), and is no longer than requested.
* `finishDownload` checks SHA-256 on the part file before renaming it. A mismatch
  deletes it and restarts from zero.

Tests: `MediaOwnershipAndChunkSecurityTest`.

---

---

**Related docs**: [WIRE_PROTOCOL_REFERENCE.md](WIRE_PROTOCOL_REFERENCE.md) for
the complete, authoritative wire-protocol detail (packet catalog, payload
JSON shapes, signed-string formats) that supersedes §4/§5 here ·
[GAP_ANALYSIS.md](archived/GAP_ANALYSIS.md) for the feature backlog vs. gChat/HAI-Net ·
[PROJECT_STATUS.md](PROJECT_STATUS.md) for current status, remaining work and
recent changes, [archived/PROJECT_STATUS_HISTORY.md](archived/PROJECT_STATUS_HISTORY.md)
for the older milestone log · [HUB_INTEGRATION_PLAN.md](archived/HUB_INTEGRATION_PLAN.md) for §13's planned
HUB-client transition in full detail.

