This version (0.8.9-alpha):
- Eight downloads, one for each kind of build. Most people want NoSlop-0.8.9-alpha-release-HUB-Clearnet.apk, the full app and the same kind as before. Without -HUB there is no HAI-Net HUB page, without -Clearnet no clearnet feed (only the mesh), and NoSlop-0.8.9-alpha-release.apk is the mesh only. The debug builds are for testing: a separate app with its own data, signed with another key. From now on the in-app updater downloads the build you have
- Creators can describe their node with a category, genres, a flair and tags (Studio), and you choose what you want to see (onboarding, Settings > Content > Mesh Preferences). Public posts from people who aren't your contacts and don't match are left out; your contacts' posts always come through. Your choices also filter Discoverable Nodes on the DMs tab, and a search finds posts by their creators' topics
- Phones still on 0.8.8-alpha or older don't see creators on this version among Discoverable Nodes until they update
- Settings > Content is regrouped: Mesh Content (Mesh Preferences, and Mesh Filters with the banned mesh nodes) and Clearnet Aggregator
- YouTube plays again with Route Clearnet via Tor off. YouTube now refuses every Tor connection, so while Route Clearnet via Tor is on, NoSlop doesn't contact YouTube and shows no YouTube videos; turn the setting off to get YouTube back (YouTube then sees your IP address). A YouTube link a contact shares says why it can't play over Tor
- Before playing a YouTube video, NoSlop now gets a YouTube visitor id, as YouTube's own apps do: a new one for each video, kept only in memory (see the privacy policy)
- A name change now reaches contacts that were offline when you made it
- A notification that arrives while the list is open now shows at the top
- On a new feed with nothing below the tutorial, its last slide ends with Start Exploring
- Everything NoSlop filters from the clearnet is now in Settings > Content > Filtering & Content Mix, and you can change all of it. Eight keywords used to be applied without being shown; now each keyword is listed and a tap removes it. The list also hides items your phone already stored
- New: religious content (scripture, sermons, worship and recitation, of every religion alike) is left out by default. If you want it, turn off Leave out religious content on that screen. News and history about religion stay
- New switches, all on by default: adult images and audio from Flickr and Openverse, uploads the Internet Archive itself plays down, and YouTube copies on the Internet Archive
- A public post, comment or reaction passed on for one of your contacts is sent again if that contact couldn't be reached the first time
- A new name, picture or bio is sent again to a contact that couldn't be reached when you changed it
- When you remove a contact, NoSlop now keeps telling their phone until it confirms, for up to 7 days. Before, if that one message didn't get through, you stayed in their contacts

If you are on 0.8.8-alpha or older, your app takes the first APK in this release, which is NoSlop-0.8.9-alpha-release-HUB-Clearnet.apk. If the in-app update fails or offers nothing, download that file from https://github.com/DeveLooped-INC/NoSlop/releases and install it by hand once.

If you are on 0.8.5-alpha or 0.8.6-alpha and the in-app update fails with "Download failed: … ENOENT", download this version from https://github.com/DeveLooped-INC/NoSlop/releases and install it by hand once; later updates use the fixed updater.

If you are on 0.8.2-alpha or older, your app can't find this update by itself: download it from https://github.com/DeveLooped-INC/NoSlop/releases and install it by hand once.

Once downloaded, open the file from your Files app to install the update.

The GitHub release APKs are signed with the certificate whose SHA-256 fingerprint is 12:19:FE:23:D8:B7:39:3F:48:28:49:31:CD:44:AA:B7:10:3E:2F:F9:88:53:B9:0B:5B:4C:98:5B:FA:BE:2B:C1 (the debug APKs with a debug key). How to check it: https://github.com/DeveLooped-INC/NoSlop/blob/main/docs/TESTER_GUIDE.md#install-the-github-apk
