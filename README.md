# PacketShield VPN — Android 15 (Redmi A5) Pure VPN Capture & Protocol Decoder

## কিভাবে সহজেই .APK তৈরি করবেন? (How to Build the .APK)

### পদ্ধতি ১: GitHub Actions (কোনো পিসি বা Android Studio ছাড়াই, ফোনেই ২ মিনিটে!)
1. এই ZIP ফাইলটি Extract করুন এবং GitHub-এ একটি নতুন Repository খুলে সব ফাইল Upload করুন।
2. Repository-এর **Actions** ট্যাবে যান -> **Build Non-Root VPN APK** -> **Run workflow** এ ক্লিক করুন।
3. ২-৩ মিনিটের মধ্যে build শেষ হলে **Artifacts** সেকশন থেকে `PacketShieldVPN-debug-apk` ডাউনলোড করে মোবাইলে Install করুন!

### পদ্ধতি ২: Android Studio (PC)
1. Extract করা ফোল্ডারটি Android Studio দিয়ে Open করুন।
2. Gradle Sync শেষ হলে **Build -> Build Bundle(s) / APK(s) -> Build APK(s)** ক্লিক করুন।

## Android 15 ও Redmi A5 (HyperOS) সেটআপ টিপস
- গেমে ঢোকার আগে অ্যাপের ভেতরে থাকা **Battery** বাটনে ট্যাপ করে **No restrictions / Ignore battery optimization** দিন—তাহলে গেম খেলার সময় HyperOS ব্যাকগ্রাউন্ড VPN নেটওয়ার্ক স্লো বা কিল করবে না।
- `localconfig.json` ছাড়াই **Start VPN** চাপলে `Selector` ভিত্তিক Zero-Lag UDP + Sequence-Safe TCP (MSS=1400, TCP_NODELAY) ইঞ্জিন দিয়ে গেমের নেটওয়ার্ক ল্যাগ বা ডিসকানেক্ট ছাড়াই ক্যাপচার হবে।
- সব ডিকোডেড ফাইল `Android/data/com.packetshield.vpncapture/files/captures/` এ সেভ হবে এবং **Export** বাটনে `Downloads/PacketShield/` এ ZIP সেভ হবে।
