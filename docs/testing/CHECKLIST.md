# NoSlop Manual Test Check List

The checks a NoSlop release goes through before it is published. For each release,
`scripts/checklist.py` copies this list into `docs/testing/runs/<version>.md` and fills in what
`scripts/device_checks.sh` and `scripts/ui_checks.sh` proved. It then asks a person for the rest, one
check at a time. The owner's `release.sh` runs it (NoSlop menu, 8, and step 9 of the step-through).

* **Needs:** what the check takes (a second phone, an API key, a release build…).
* **Automated:** which scripts test it. "Device" is `scripts/device_checks.sh`, "UI" is
  `scripts/ui_checks.sh`. With "part: …", the scripts test only the part named and a person checks
  the rest. Without it, a passing report marks the check passed.
* **Changed:** the cleanup batch of 2026-12-08 whose change the check tests again.
* **Numbers are fixed:** the scripts report results by them. Never reuse or renumber one; a new check
  takes the next free number and goes in its area. `ChecklistTest` checks the table.

| # | Area | Check | Needs | Automated | Changed |
| --- | --- | --- | --- | --- | --- |
| 1 | Install & update | Install the new GitHub APK over 0.8.7-alpha without uninstalling. Contacts, chats, groups, posts, Saved and settings are all still there. | GitHub APK | Device |  |
| 2 | Install & update | First start after the upgrade: no crash, no recovery screen. On the first Tor start, the log shows our old comments being re-signed ("Re-issued canonical signature"), if there were any. | GitHub APK | Device; part: lists any re-signing lines to look over | Batch 2 |
| 3 | Install & update | Fresh install on a second phone (or an emulator) goes through without errors. | 2nd phone | Device + UI |  |
| 4 | Install & update | The app icon looks right on the home screen and in the app drawer (the round icon variant was removed). | One phone |  | Batch 4 |
| 5 | Install & update | Settings > Automatic Update Checks: switch on and off; a manual check says whether an update is available. | GitHub APK |  |  |
| 6 | Install & update | Open Downloads opens the phone's Download folder. | GitHub APK |  |  |
| 7 | Install & update | Play build: there is no in-app update prompt or update notice at any point. | Play build |  | Batch 5 |
| 8 | Onboarding | Welcome screen: swipe through the three cards. | Fresh install | UI |  |
| 9 | Onboarding | Language step: pick a language; the next screens are in it. | Fresh install | UI; part: picks English only |  |
| 10 | Onboarding | Identity: choose a handle, Generate Word Cloud, copy the 12 words. You can't continue without them. | Fresh install | UI; part: generates and copies the words; continuing without them isn't tried |  |
| 11 | Onboarding | Build with the clearnet aggregator: Interests, Creators, Music/Video Genres, Feeds and Feed Mix steps: choices save and the feed opens at the end. | Fresh install | UI; part: goes through every step; the saved choices aren't checked |  |
| 12 | Onboarding | Feed tutorial slides show once; the text matches the build (no Hub wording in a build without the HUB); with nothing below the last slide (no posts yet) it ends with Start Exploring. | Fresh install | UI; part: swipes through the slides; their wording isn't checked |  |
| 116 | Onboarding | Mesh preferences page (after the identity, in every build): pick categories, genres and tags; they show in Settings > Content > Mesh Preferences. Choosing nothing continues and the mesh brings everything. | Fresh install | UI; part: continues with nothing chosen; saved choices aren't checked | 0.8.9-alpha |
| 13 | Onboarding | The backup prompt appears (Back Up First / Later). In a release build the Word Cloud field is NOT pre-filled. | Release build |  | Batch 1 |
| 14 | Tor & network | Tor connects at start. Settings > Tor Routing Status shows the active proxy. | One phone | Device + UI |  |
| 15 | Tor & network | Test Tor reports routing over Tor. Reconnect Tor recovers within a minute. | One phone | UI; part: Test Tor only; Reconnect Tor isn't tried |  |
| 16 | Tor & network | Disable Tor, then enable it again: the app recovers without a restart. | One phone |  |  |
| 17 | Tor & network | With Route Clearnet via Tor OFF and Tor failing, the main screen shows the Tor problem with Retry. | Optional |  |  |
| 18 | Tor & network | Turn Route Clearnet via Tor on and off: the feed loads both ways. | One phone |  |  |
| 19 | Feed | Live Feed loads with the Clearnet Aggregator on. Vertical swipes are smooth, with no freeze. | One phone | Device + UI |  |
| 20 | Feed | The next video starts quickly after a swipe (it was preloaded); sound is in sync. | One phone |  |  |
| 21 | Feed | All / Mesh switch at the top changes the feed. | One phone | UI; part: switches to Mesh and back; the change isn't checked |  |
| 22 | Feed | Type filters: Videos, Audio, Images and Articles each show items of that kind only, and load more when you reach the end. | One phone | UI; part: applies each filter; the items' kind and loading more aren't checked | Batch 5 |
| 23 | Feed | Search & Filter: a search returns live results; scrolling loads more pages. | One phone | UI; part: a search returns items; further pages aren't checked |  |
| 24 | Feed | Refresh Feed and Reset Feed both work. | One phone | UI; part: Refresh Feed only; Reset Feed isn't tried |  |
| 25 | Feed | Build with the clearnet aggregator, Aggregator switched OFF: the empty feed says so and offers Find people and Turn on Clearnet Aggregator. | One phone |  |  |
| 123 | Feed | Settings > Content > Filtering & Content Mix lists every negative keyword. Remove one and Save: items with it appear again. Add one: stored items with it disappear from the feed and searches, not from Saved or History. Turn Leave out religious content off and Save: a search for "sermon" finds items; on again, it finds none. Each of the other three switches keeps its state after a restart. Restore default filters brings everything back. | One phone | UI; part: the default list, the religion switch and the restore button are shown | 0.8.9-alpha |
| 26 | Feed | Leave the app while a video plays and come back: it keeps playing, no "Finding stream". Test with Background Playback on and off. | One phone |  |  |
| 27 | Feed | Foreground Service on: the mesh stays reachable with the app in the background. | One phone |  |  |
| 28 | Feed | Break & Exit Reminders (Wellbeing & Limits): by time and by slides viewed; the reminder appears. | One phone |  |  |
| 121 | Feed | Search & Filter: typing a creator's category, genre or tag finds its posts in the Mesh feed (and a post by its #tag). | 2 phones |  | 0.8.9-alpha |
| 29 | Sources | With Tor ON, YouTube is not a source: no YouTube videos in the feed or in searches; Settings › Route Clearnet via Tor says YouTube works only with it off; a YouTube link a contact shares says "YouTube refuses Tor connections…". Turn Tor OFF: YouTube videos come back. | One phone |  | 0.8.9-alpha |
| 30 | Sources | YouTube videos play with Tor OFF, and a video that can't play fails quickly instead of hanging (the Invidious fallback is gone). The log has no "Invidious" or "Piped" lines. | One phone | Device; part: no Invidious or Piped in the log; playback with Tor off isn't tried | Batch 5 |
| 31 | Sources | Vimeo (with your key): a video plays. | API key |  |  |
| 32 | Sources | Internet Archive: video, music and podcasts play. | One phone |  |  |
| 33 | Sources | Jamendo (with your key): music plays. | API key |  |  |
| 34 | Sources | Audio Quality: set Low, refresh the feed, play Jamendo / Internet Archive audio; set High and repeat. The quality differs (check the file or bitrate in the log). | API key |  | Batch 3 |
| 35 | Sources | Openverse images and audio, Wikimedia and Art Institute images load, with the source credit shown. | One phone |  |  |
| 36 | Sources | Pexels photos/videos and NASA images (APOD with your key over Tor). | API key |  |  |
| 37 | Sources | The Guardian articles (with your key) and RSS feeds show articles. | API key |  |  |
| 38 | Sources | Read Full Article opens the article view. With Tor off, third-party scripts and trackers are blocked; with Tor on, it offers the browser instead. | One phone |  |  |
| 39 | Sources | Settings > API Keys: add, change and remove a key; the source appears or disappears. | API key |  |  |
| 40 | Sources | Manage Sources: switch sources and feeds on and off; Self-Hosting feeds are there. | One phone |  |  |
| 41 | Sources | Ban a channel by name, check it's gone from the feed, then Unban it. | One phone |  |  |
| 42 | Sources | Content Languages, Month/Year Cut-Off filter and Content Ratio Mix change what the feed shows. | One phone |  |  |
| 43 | Sources | A failing source shows its status banner instead of an empty slot. | Optional |  |  |
| 44 | Engagement & lists | React to a clearnet item with each reaction; the emoji shows and stays after a restart. | One phone |  | Batch 5 |
| 45 | Engagement & lists | Save several items, restart the app: the Saved list keeps the order you saved them in. Unsave one: it goes. | One phone | UI | Batch 3 |
| 46 | Engagement & lists | History and Liked lists fill and open the right items. | One phone | UI; part: History only; Liked isn't opened |  |
| 47 | Engagement & lists | Share link opens Android's share sheet; Share to mesh posts it to the mesh. | One phone |  |  |
| 48 | Engagement & lists | Comments on a clearnet item (Mesh Comments) appear on a contact's phone for the same item. | 2 phones |  | Batch 5 |
| 49 | Contacts | Share your Contact Card QR; the other phone scans it and sends a request. | 2 phones | UI; part: the contact card is copied and pasted, not scanned as a QR |  |
| 50 | Contacts | Accept a request: both phones show each other as contacts and online. | 2 phones | UI |  |
| 51 | Contacts | Decline a request: the sender is told and the contact isn't added. | 2 phones |  | Batch 2 |
| 52 | Contacts | Sent Requests list shows a pending request; Cancel Request works. | 2 phones |  |  |
| 53 | Contacts | Connect to Unknown Node with an ID/onion address works. | 2 phones | UI |  |
| 54 | Contacts | Remove a contact: they disappear on both phones and stay removed after a restart. | 2 phones | UI; part: removed on one phone and gone on both, in the mixed rounds; the restart isn't tried | Batch 2 |
| 55 | Contacts | Edit your profile (name, avatar, bio): the contact sees the change. | 2 phones | UI; part: the display name only | Batch 2 |
| 56 | Contacts | A phone still on 0.8.7-alpha: its request is refused with "Older NoSlop Version", and its comments/reactions aren't accepted until it updates. | Old phone |  | Batch 2 |
| 57 | Direct messages | Send text both ways; ticks go to Delivered. | 2 phones | UI |  |
| 58 | Direct messages | Message a contact whose phone is off; turn it on: the message arrives and shows Delivered. | 2 phones |  |  |
| 59 | Direct messages | Attachments: photo, camera photo, recorded video, file and GIF; the receiver downloads and opens each. | 2 phones |  |  |
| 60 | Direct messages | Reply to a message and react to it; the other phone sees both. | 2 phones |  |  |
| 61 | Direct messages | Delete a message: it goes on both phones. Clear Chat: it stays cleared after a restart. | 2 phones | UI; part: deleting a message only; Clear Chat isn't tried | Batch 2 |
| 62 | Direct messages | Typing indicator shows on the other phone. | 2 phones |  |  |
| 63 | Direct messages | Settings > Notifications > Direct messages OFF: a new DM gives no alert. ON: it does. | 2 phones | UI; part: the switch is there; alerts aren't tested | Batch 3 |
| 64 | Direct messages | Send Chat on Enter on and off changes the Enter key. | One phone | UI; part: the switch is there; the Enter key isn't tested |  |
| 65 | Direct messages | A screenshot of a chat comes out black. | One phone | Device |  |
| 66 | Direct messages | Old chats from before the update still open and read normally. | One phone |  | Batch 2 |
| 67 | Group chats | Create a group with two members; messages reach everyone. | 3 phones | UI |  |
| 68 | Group chats | Group Settings: change title, avatar and description; members see it. | 3 phones | UI; part: the title only | Batch 2 |
| 69 | Group chats | Add and remove a member; the removed member can't post any more. | 3 phones | UI; part: removing a member only | Batch 2 |
| 70 | Group chats | Allow members to invite / to leave: switched off, a member can't invite or leave. | 3 phones |  |  |
| 71 | Group chats | Leave a group; delete a group as admin (it goes for everyone). Resend Invites works. | 3 phones | UI; part: leaving only | Batch 2 |
| 72 | Group chats | Delete a group message as its author and as admin. | 3 phones |  |  |
| 73 | Mesh posts | Compose a public post with text, then with a photo and with a video: it appears on the contact's phone. | 2 phones | UI; part: a text post only (also passed on beyond a contact) |  |
| 74 | Mesh posts | Friends-only post reaches contacts only. | 2 phones | UI |  |
| 75 | Mesh posts | Edit a post, then delete it: both show on the other phone. | 2 phones |  | Batch 2 |
| 76 | Mesh posts | Comment on a post (with and without a photo), edit the comment, delete it: each shows on the other phone. | 2 phones | UI; part: a text comment only; photo, edit and delete aren't tried | Batch 2 |
| 77 | Mesh posts | A comment you edited BEFORE this update still shows on the other phone after a fresh sync. | 2 phones |  | Batch 2 |
| 78 | Mesh posts | React, upvote and downvote posts and comments; the other phone sees them and the counts. | 2 phones |  | Batch 2 |
| 79 | Mesh posts | Write a post or comment while the contact is offline; it arrives once they're back (no need to post again). | 2 phones |  | Batch 2 |
| 80 | Mesh posts | Open comments on a post several times in a row: no slowdown, and the contact's phone isn't flooded with syncs (log: "Inventory sync: asking …"). | 2 phones |  | Batch 2 |
| 81 | Mesh posts | Mesh Filters: ban a key, filter, unban. | One phone |  |  |
| 117 | Mesh posts | Settings > Content > Mesh Preferences: choose categories, genres and tags, Save; they're kept after reopening and a restart. Clear Choices and Save brings everything again. | One phone | UI; part: saving, reopening and clearing; a restart isn't tried | 0.8.9-alpha |
| 118 | Mesh posts | With a mesh preference set (A - B - C chain, C prefers a category A doesn't announce): A's public post doesn't reach C and B doesn't pass on posts it drops itself; a post with a preferred #tag gets through; a contact's posts always arrive. | 3 phones |  | 0.8.9-alpha |
| 82 | Creators | Settings > Creator Node: enable Creator Mode; Discoverable Mode on. | One phone |  |  |
| 83 | Creators | A second phone sees the creator under Discoverable Nodes with handle, avatar, bio and donation link. | 2 phones |  | Batch 2 |
| 84 | Creators | Follow the discovered creator (Search & Add Creators): it connects from your secondary identity and the creator's posts arrive. | 2 phones |  | Batch 5 |
| 85 | Creators | Studio: edit the creator profile; post, edit and delete a broadcast. | One phone |  |  |
| 86 | Creators | Studio: Back Up Creator Identity to a file; Restore / Import Creator Identity from it. | One phone |  |  |
| 87 | Creators | Burn Creator Identity (last, on a test identity): a new one is generated. | Test identity |  |  |
| 88 | Creators | Disable Creator Mode works. | One phone |  |  |
| 119 | Creators | Studio > Edit Creator Profile: set a category, genres (at most 5), a flair and tags (at most 8). A second phone's Discoverable Nodes card shows the flair (or the category) and the contact card the whole line; after a Backup/Restore of the creator identity they're still set. | 2 phones |  | 0.8.9-alpha |
| 120 | Creators | DMs > Discoverable Nodes with mesh preferences set: nodes whose topics don't match are left out (never the official NoSlop node, nor nodes without topics); Show all lists them too, Matching only filters again. | 2 phones |  | 0.8.9-alpha |
| 122 | Creators | A phone on 0.8.8-alpha no longer lists a 0.8.9-alpha creator under Discoverable Nodes (its announce is signed form v3), while 0.8.9-alpha still lists creators on 0.8.8-alpha (form v2, without topics). | 2 phones |  | 0.8.9-alpha |
| 89 | Alerts | Alerts screen lists requests and messages; Mark all read and Clear all work. | 2 phones |  |  |
| 90 | Alerts | Phone notifications arrive for a DM and a contact request. | 2 phones |  |  |
| 91 | Backup & new phone | Export Profile (Zip) > Full Backup: the file saves. | One phone |  |  |
| 92 | Backup & new phone | Export Profile (Zip) > IDs & Keys Only: the file saves and is small. | One phone |  |  |
| 93 | Backup & new phone | Import Profile with a WRONG Word Cloud: refused with a clear message, nothing changed. | One phone |  |  |
| 94 | Backup & new phone | Move to a new phone: export on phone A, Restore from Backup Archive on phone B's welcome screen with the Word Cloud. Identity, contacts, chats, groups and posts are there; contacts can message phone B. | 2 phones |  | Batch 4 |
| 95 | Backup & new phone | Android 12+ phone-to-phone transfer (or adb backup) copies no NoSlop data: NoSlop on the new phone starts fresh. | Optional | Device | Batch 4 |
| 96 | Backup & new phone | Settings > General says database and media encryption are active. | One phone |  |  |
| 97 | Settings & app | App Language: switch to two other languages; no English or blank text left on the main screens. | One phone | UI; part: screenshots in each language to look over | Batch 4 |
| 124 | Settings & app | Popout Player: a feed video goes on in a small window after Home; play/pause there works; the same video goes on without a break; opening NoSlop brings it back to the same slide, and the slides after it are still there; closing the window pauses it. Paused, on another tab, or with the switch off: no window. | One phone |  |  |
| 125 | Settings & app | Use Bluetooth Microphone: with a headset connected, a recorded video has the headset's sound; without one, or with the switch off, the phone's. | Bluetooth headset |  |  |
| 126 | Settings & app | Google Play build: Filtering & Content Mix has no switches for adult and religious content and says that it always leaves them out. | Play build |  |  |
| 127 | Settings & app | Sound of recorded videos: record with the phone's microphone at Recording Sound Quality Low and High. High sounds at least as good, and the log says "Sound is recorded with at least 256 kbit/s". Also in a release APK. | One phone |  |  |
| 128 | Settings & app | Video react on a clearnet video and on a YouTube video (Route Clearnet via Tor off): record, pause and resume the original while talking, drag the camera picture, tap it. The finished video shows and sounds the same, picture and voice in step to the end. | Clearnet build, headphones |  |  |
| 129 | Settings & app | Video react on a sound (podcast or music), and on a downloaded mesh video. | One phone |  |  |
| 130 | Settings & app | Video react on a friends-only post: the post window allows Friends only, also when the reaction is edited later. On a friend's phone the reaction has no Video react button. | Two phones |  |  |
| 131 | Settings & app | Video react: leaving the app while recording ends the recording and makes the video; Cancel while it is being made returns to the feed; the feed goes on afterwards. | One phone |  |  |
| 132 | Settings & app | Google Play build: no YouTube in the feed, the sources or the search; a shared YouTube link says that it can't be played; no Opt-in Transparency switch. | Play build |  |  |
| 133 | Settings & app | Video react screen: every button is on the screen (play, record, flip, then play and stop while recording), also with three-button navigation and with the phone on its side. A tap on the original pauses and resumes it, before and while recording; at its end a tap starts it again; a tap or drag on your own picture still only moves that. | One phone | UI; part: the buttons before recording, and pausing with a tap |  |
| 134 | Mesh posts | With a mesh preference set, a public post from someone who isn't a contact and isn't a creator (or is a creator without topics) arrives and is passed on; one from a creator whose topics don't match doesn't. | 3 phones |  |  |
| 135 | Mesh posts | A video reaction posted to friends and one posted publicly play on the other phone, picture and voice in step to the end. | 2 phones |  |  |
| 136 | Feed | Your own video on the mesh, with reactions, on a small phone or with large text: all the buttons at the right edge, down to Edit and Delete, are on the screen. | Small phone |  |  |
| 137 | Install & update | The release's files on GitHub: the first APK the release lists is NoSlop-<version>-app-update.apk, a copy of the HUB + Clearnet release APK; noslop.me offers the four release builds and marks Mesh + HUB for creators. | After publishing |  |  |
| 138 | Settings & app | Full-screen windows show their bottom edge above the navigation bar: Save Creator Profile (Studio > Edit Creator Profile, also with the keyboard open), the last lines of an article in the in-app view, a chat video opened full screen. | One phone |  |  |
| 98 | Settings & app | Notifications settings: there is no Mentions switch any more. | One phone | Device + UI | Batch 3 |
| 99 | Settings & app | The app's dark theme and colours look unchanged on every screen. | One phone |  | Batch 4 |
| 100 | Settings & app | Structured Debug Logs: the logs viewer opens and copies logs. | One phone |  |  |
| 101 | Settings & app | File a Bug Report opens and sends (or shows what it would send). | One phone |  |  |
| 102 | Settings & app | About NoSlop: names the build (Mesh, Mesh + HUB, Mesh + Clearnet, Mesh + HUB + Clearnet; debug builds say so); source credits and the Privacy Policy link open. | One phone | UI; part: About opens; the credits and the Privacy Policy link aren't checked |  |
| 103 | Settings & app | FACTORY RESET (last, on a test phone): wipes everything and returns to onboarding. | Test phone |  |  |
| 104 | Home HUB | HUB build: Deploy HUB over SSH to a server; the HUBs tab shows it running. | HUB build | Device; part: the HUBs tab is there; deploying isn't tried | Batch 5 |
| 105 | Home HUB | HUB build: QR login on the Hub web UI works. A QR that isn't a Hub login is refused. | HUB build |  | Batch 1 |
| 106 | Home HUB | HUB build: DMs show in the Hub web UI and a DM typed there reaches the contact. | HUB build |  | Batch 2 |
| 107 | Home HUB | HUB build: with the phone off, the Hub keeps the creator online; on return the inbox clears quickly. | HUB build |  |  |
| 108 | Home HUB | HUB build: Disconnect HAI-Net Hub and Clear Pinned SSH Host Key work. | HUB build |  |  |
| 109 | Home HUB | Build without the HUB: no HUBs tab, Alerts in the bottom bar, no Hub section in Settings; scanning a Hub QR says HUB support isn't part of this build. Installed over a build linked to a Hub, it says at start that messages stay on the Hub. | No-HUB build | Device; part: no HUBs tab; Settings and a Hub QR aren't checked | Batch 5 |
| 114 | Clearnet build | Build without the clearnet aggregator (NOSLOP_ENABLE_CLEARNET=false): onboarding ends at the mesh preferences page, Settings > Content has MESH CONTENT only (no Clearnet Aggregator group, no API Keys), the empty feed says "No mesh posts yet" without a Turn on button, Search & Filter has no channel suggestions, and the log shows no feed sync. Clearnet links contacts share still show. | No-clearnet build | UI; part: the last onboarding page and Settings > Content; the feed, Search and the log aren't checked | 0.8.9-alpha |
| 115 | Clearnet build | Build with the clearnet aggregator: Settings > Content has MESH CONTENT (Mesh Preferences, Mesh Filters with the banned mesh nodes) and CLEARNET AGGREGATOR (the switch, Filtering & Content Mix, API Keys). | One phone | UI |  |
| 110 | Release build | Release build installs and runs through the main flows (R8 didn't strip anything needed): feed, DMs, posts, backup. | Release build | Device + UI; part: the UI checks on the release build (no backup), and random taps with --monkey | Batch 4 |
| 111 | Release build | Release build log has no JANK lines and no A/V diagnostic lines (AV_SYNC "<player> +<n>ms …"; the AV_SYNC resync lines stay in every build), and URLs in the log are redacted. | Release build | Device | Batch 5 |
| 112 | Release build | Release build without the HUB is about 224 KB smaller than with it. | Release build |  | Batch 5 |
| 113 | Release build | No crash in the whole session (check the log for FATAL / crash lines). | One phone | Device |  |
