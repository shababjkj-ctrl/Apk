# FTC GLORY PRO — Android Cloud WebView APK

গোপন GitHub সোর্স (APK-তে XOR এনক্রিপ্টেড): `shababjkj-ctrl/FTC GLORY PRO`
প্যাকেজ আইডি: `com.ftc-glory-pro.webapp`
মোড: `railway-cloud-setup`

## কীভাবে কাজ করে (Connect Railway Cloud API ফ্লো)

১. ব্যবহারকারী APK ওপেন করলে **Connect Railway Cloud API** স্ক্রিন দেখতে পাবে (যেখানে আপনার GitHub লিংক কোথাও লেখা থাকবে না)।
২. ব্যবহারকারী **Create API** বাটনে ট্যাপ করে Railway থেকে নিজস্ব টোকেন এনে পেস্ট করে **Verify & Setup Server** (Confirm) বাটনে ট্যাপ করবে।
৩. সাথে সাথে **Processing** স্ক্রিন চালু হবে এবং `RailwayCloudClient.kt` ভেতরে ভেতরে `projectCreate → serviceCreate (ConfigVault.resolveHiddenRepo()) → serviceDomainCreate → deployment polling` চালিয়ে ওয়েবসাইটটি ডিপ্লয় করবে।
৪. ডিপ্লয়মেন্ট `SUCCESS` হলে কোনো URL বার বা লিংক না দেখিয়ে সরাসরি APK-এর ভেতরে ওয়েবসাইটটি ওপেন হয়ে যাবে।

## GitHub দিয়ে APK বিল্ড করার নিয়ম

১. এই ZIP ফাইলটি আনজিপ করে আপনার GitHub রিপোজিটরিতে পুশ করুন (`.github/workflows/build-apk.yml` সহ)।
২. রিপোজিটরির **Actions** ট্যাবে গিয়ে **Build Android APK** ওয়ার্কফ্লো চালু হলে `app-release-signed.apk` ডাউনলোড করুন।


## Floating full website dashboard

After the website deploys, tap **Dashboard Overlay** once and grant Android's **Display over other apps** permission. FTC GLORY PRO then places a draggable FTC bubble over other apps. Tap the bubble to open the complete deployed website in a floating WebView panel; use − to collapse back to the bubble or × to close it. This is a floating website dashboard, not just a log viewer. Android may stop background services under battery restrictions, so allow background activity for reliable availability.


## Firebase Realtime Database appConfig control

The APK reads the public `appConfig` node from the Firebase Realtime Database URL encoded in `ConfigVault.kt` (`https://ftc-glory-default-rtdb.firebaseio.com`). It performs a read-only GET of `/appConfig.json` at app startup.

Expected fields:

- `enabled` (Boolean): `true` displays the remote update notice; `false` skips it and continues to the dashboard/setup screen.
- `title` (String): notice title.
- `message` (String): notice message.
- `channelUrl` (HTTPS URL): optional Telegram/channel button.
- `updateUrl` (HTTPS URL or empty string): optional Update Now button.

The APK does not write to `appConfig`. Keep the Realtime Database rules read-only for public clients as configured. If Firebase is unreachable or the node is missing/invalid, the APK continues normally without blocking startup.
