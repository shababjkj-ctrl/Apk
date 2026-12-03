# FTC GAMER GLORY — Runtime Fix Notes

## মূল সমস্যা
`app/src/main/python/br_engine.py`-এর obfuscated decoder seed-টি পরিবেশ/ইন্টেগ্রিটি চেক ব্যর্থ হলে XOR করে পরিবর্তন করা হচ্ছিল। Android/Chaquopy পরিবেশে এই চেক false-positive হলে পরবর্তী obfuscated builtin-name decoding-এ `chr()`-এর জন্য অবৈধ code point তৈরি হচ্ছিল। ফলে `app.py`-এর `import br_engine` ধাপেই initialization বন্ধ হয়ে যেত।

## পরিবর্তন
- `br_engine.py`: integrity/environment check-এর ফলাফল আর decoder seed নষ্ট করে না। mismatch হলে warning log হয়, কিন্তু decoding key স্থিতিশীল থাকে। মূল engine ও এর বাকি ফিচার অপরিবর্তিত।
- `android_runner.py`: `app`/`br_engine` import ব্যর্থ হলে সম্পূর্ণ Python traceback stderr-এ পাঠায়, যা বিদ্যমান Android log forwarder দিয়ে LogStore-এ যায়।

## যাচাই
- সব Python source `py_compile` দিয়ে syntax-check করা হয়েছে।
- `br_engine.py` import smoke-test-এ আগের `chr()` ValueError আর আসে না; পরবর্তী পর্যায়ে স্থানীয় পরিবেশে `Crypto` (PyCryptodome) অনুপস্থিত থাকার কারণে import থামে। এটি ZIP-এর dependency তালিকায় আছে এবং Chaquopy build-এ ইনস্টল হওয়ার কথা।
- Android Gradle build চালানো যায়নি: এই পরিবেশে Gradle/Android SDK নেই।
- Android APK-তে runtime verification এখনও প্রয়োজন।
