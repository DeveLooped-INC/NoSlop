This version gets NoSlop ready for wider testing:
- Messages with a creator you followed in the same session no longer show as scrambled text
- If another app holds NoSlop's message port, or Tor fails, the main screen now says so, and NoSlop keeps retrying the port by itself
- With a Home HUB linked: new contacts are accepted within seconds even after a long time away, a contact you remove stays removed, and their old messages don't come back
- Chats stay in the order they were written when a contact's phone clock is a few minutes off
- With Route Clearnet via Tor off, the in-app article view blocks third-party scripts, iframes and known trackers
- Checked on Android's 16 KB memory pages
- The Home HUB is part of the GitHub APK; the Hub itself is HAI-Net: https://github.com/DeveLooped-INC/hai

If you are on 0.8.2-alpha or older, your app can't find this update by itself: download it from https://github.com/DeveLooped-INC/NoSlop/releases and install it by hand once.

Once downloaded, open the file from your Files app to install the update.

The GitHub APK is signed with the certificate whose SHA-256 fingerprint is 12:19:FE:23:D8:B7:39:3F:48:28:49:31:CD:44:AA:B7:10:3E:2F:F9:88:53:B9:0B:5B:4C:98:5B:FA:BE:2B:C1. How to check it: https://github.com/DeveLooped-INC/NoSlop/blob/main/docs/TESTER_GUIDE.md#install-the-github-apk
