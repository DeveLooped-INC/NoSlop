This version (0.8.10-alpha):
- New: Video react. Record yourself on top of a video or sound from the feed, and pause and resume the original while you talk, with its button or a tap on it. A reaction to a friends-only post stays friends-only
- New: Popout Player. A feed video goes on in a small window when you leave NoSlop (Settings > Content, on by default)
- New: videos are recorded with your Bluetooth headset's microphone when one is connected (Settings > Content > Use Bluetooth Microphone, on by default). Video react always uses the phone's own microphone
- Better sound in recorded videos, with a new Recording Sound Quality setting (Settings > Content)
- Mesh Preferences no longer hide public posts from people who aren't creators, or from creators whose topics aren't known. Only creators whose topics don't match your choices are left out. Your contacts' posts always came through
- Full-screen windows no longer lose their bottom edge on newer phones: Save in Edit Creator Profile, the end of an article, and videos opened from a chat
- On short phones the buttons beside a video get smaller, so that Edit and Delete stay on the screen
- About NoSlop now names your build: Mesh, Mesh + HUB, Mesh + Clearnet or Mesh + HUB + Clearnet
- If your profile is linked to a Home HUB and you install a build without the HUB, NoSlop now warns you that your messages stay on the HUB

Which file: most people want NoSlop-0.8.10-alpha-release-HUB-Clearnet.apk, the full app and the same kind as before 0.8.9-alpha. For creators we recommend NoSlop-0.8.10-alpha-release-HUB.apk (Mesh + HUB). Without -HUB there is no HAI-Net HUB page, without -Clearnet no clearnet feed, and NoSlop-0.8.10-alpha-release.apk is the mesh only. The debug builds are for testing: a separate app with its own data. On 0.8.9-alpha the in-app updater downloads the build you have.

NoSlop-0.8.10-alpha-app-update.apk is the same file as NoSlop-0.8.10-alpha-release-HUB-Clearnet.apk. It is there for apps on 0.8.8-alpha or older, which take the first APK of a release. If their update to 0.8.9-alpha failed, this one should work; if not, download the file from https://github.com/DeveLooped-INC/NoSlop/releases and install it by hand once.

If you are on 0.8.5-alpha or 0.8.6-alpha and the in-app update fails with "Download failed: … ENOENT", download this version from https://github.com/DeveLooped-INC/NoSlop/releases and install it by hand once; later updates use the fixed updater.

If you are on 0.8.2-alpha or older, your app can't find this update by itself: download it from https://github.com/DeveLooped-INC/NoSlop/releases and install it by hand once.

Once downloaded, open the file from your Files app to install the update.

The GitHub release APKs are signed with the certificate whose SHA-256 fingerprint is 12:19:FE:23:D8:B7:39:3F:48:28:49:31:CD:44:AA:B7:10:3E:2F:F9:88:53:B9:0B:5B:4C:98:5B:FA:BE:2B:C1 (the debug APKs with a debug key). How to check it: https://github.com/DeveLooped-INC/NoSlop/blob/main/docs/TESTER_GUIDE.md#install-the-github-apk
