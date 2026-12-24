export interface UncommonFeatureOption {
  id: string;
  titleBn: string;
  titleEn: string;
  category: 'Software IME' | 'Security & Stealth' | 'Hardware';
  descriptionBn: string;
  componentNeeded: string;
  estCostBdt: number;
  difficulty: 'Beginner' | 'Intermediate' | 'Advanced';
}

export const UNCOMMON_FEATURES: UncommonFeatureOption[] = [
  {
    id: 'zero-width-stego',
    titleBn: 'অদৃশ্য স্টিগানোগ্রাফি চ্যাট (Zero-Width Secret Mode)',
    titleEn: 'Invisible Unicode Steganography Engine',
    category: 'Security & Stealth',
    descriptionBn: 'সাধারণ মেসেজের ("আজকে মিটিং আছে") ভেতরে অদৃশ্য Zero-Width ক্যারেক্টারে আসল গোপন তথ্য বা পাসওয়ার্ড লুকিয়ে পাঠাতে পারবেন—প্লেস্টোরের কোনো সাধারণ কীবোর্ডে এটি নেই।',
    componentNeeded: 'UTF-8 Bit-Mapper + ZWSP/ZWJ Encoder inside IME',
    estCostBdt: 0,
    difficulty: 'Intermediate',
  },
  {
    id: 'inline-math-eval',
    titleBn: 'টাইপিং স্ট্রিমের ভেতরেই লাইভ ক্যালকুলেটর ও কারেন্সি কনভার্টার',
    titleEn: 'Inline Math & Currency Evaluator (=expr)',
    category: 'Software IME',
    descriptionBn: 'চ্যাট বা নোটের ভেতর "=450*3+120" বা "=100usd" লিখে স্পেস বা "=" চাপলেই অ্যাপ না বদলে সরাসরি উত্তর বসে যাবে।',
    componentNeeded: 'Recursive-Descent Parser + Offline Rate Cache',
    estCostBdt: 0,
    difficulty: 'Beginner',
  },
  {
    id: 'typing-dna',
    titleBn: 'টাইপিং রিদম বায়োমেট্রিক লক ও প্যানিক ডিকয় বাটন',
    titleEn: 'Keystroke Dynamics DNA & Panic Wipe Key',
    category: 'Security & Stealth',
    descriptionBn: 'কী চাপার মিলিসেকেন্ড গ্যাপ (Flight Time) মেপে কীবোর্ড চিনবে আসল মালিক টাইপ করছে কিনা, আর সিক্রেট কী চাপলে সাথে সাথে গোপন লেখা নিরাপদ টেক্সটে বদলে যাবে।',
    componentNeeded: 'Keystroke Timing Profiler + Secret Chord Listener',
    estCostBdt: 0,
    difficulty: 'Advanced',
  },
  {
    id: 'app-aware-layer',
    titleBn: 'অ্যাপ-অ্যাওয়্যার অটো লেয়ার (যে অ্যাপ খুলবেন, কীবোর্ড বদলে যাবে)',
    titleEn: 'App-Aware Context Morphing',
    category: 'Software IME',
    descriptionBn: 'WhatsApp খুললে বাংলা + ইমোজি, Termux/VS Code খুললে টার্মিনাল শর্টকাট, আর Chrome অ্যাড্রেসবারে গেলে অটোমেটিক .com/.bd ও URL স্লাইডার চলে আসবে।',
    componentNeeded: 'EditorInfo.packageName Hook in Android IME',
    estCostBdt: 0,
    difficulty: 'Intermediate',
  },
  {
    id: 'single-tap-morse',
    titleBn: 'এক আঙুলের মোর্স/কর্ড ইনপুট (পকেটে বা এক হাতে টাইপ)',
    titleEn: '1-Button Morse & 5-Finger Chorded Mode',
    category: 'Software IME',
    descriptionBn: 'শুধু শর্ট-ট্যাপ আর লং-প্রেস করে এক বাটনেই পুরো ইংরেজি/সংখ্যা টাইপ করা—স্ক্রিনের দিকে না তাকিয়েও টাইপ করা সম্ভব।',
    componentNeeded: 'Touch Duration Timer + Trie Morse Decoder',
    estCostBdt: 0,
    difficulty: 'Intermediate',
  },
  {
    id: 'eink-keycaps',
    titleBn: 'E-Ink ডাইনামিক কী-ক্যাপ ও ডুয়াল রোটারি নব (হার্ডওয়্যার)',
    titleEn: 'E-Ink Dynamic Key Legends + EC11 Encoders',
    category: 'Hardware',
    descriptionBn: 'ফিজিক্যাল কীবোর্ডের বাটনের লেখাগুলোই লেয়ার বদলানোর সাথে সাথে পাল্টে যাবে (যেমন Photoshop খুললে ব্রাশ আইকন দেখাবে)।',
    componentNeeded: 'Miniature E-Ink Matrix + RP2040 / ESP32-S3',
    estCostBdt: 5800,
    difficulty: 'Advanced',
  },
  {
    id: 'hall-effect',
    titleBn: 'ম্যাগনেটিক হল-ইফেক্ট সুইচ (অর্ধেক চাপলে ১ কাজ, পুরো চাপলে অন্য কাজ)',
    titleEn: 'Analog Dual-Actuation Magnetic Switches',
    category: 'Hardware',
    descriptionBn: 'একই বাটন ১.০ মিমি চাপলে ছোট হাতের অক্ষর, আর ৩.৫ মিমি পুরো চাপলে ম্যাক্রো বা বড় হাতের অক্ষর টাইপ করবে।',
    componentNeeded: 'KS-20 Magnetic Switches + Analog Mux',
    estCostBdt: 4200,
    difficulty: 'Advanced',
  },
  {
    id: 'slash-smart-cmd',
    titleBn: 'স্মার্ট স্ল্যাশ কমান্ড (/pass, /inv, /date অটো জেনারেটর)',
    titleEn: 'Dynamic Slash-Command Engine',
    category: 'Software IME',
    descriptionBn: 'স্ট্যাটিক ম্যাক্রো নয়—"/pass" লিখলেই র‍্যান্ডম শক্তিশালী পাসওয়ার্ড, "/inv" লিখলেই অটো সিরিয়াল ইনভয়েস নম্বর তৈরি হয়ে বসবে।',
    componentNeeded: 'Crypto RNG + Stateful Counter Engine',
    estCostBdt: 0,
    difficulty: 'Beginner',
  },
];

export interface BuildPhase {
  step: string;
  titleBn: string;
  subtitleEn: string;
  hardwareAction: string;
  softwareAction: string;
}

export const BUILD_ROADMAP: BuildPhase[] = [
  {
    step: '01',
    titleBn: 'ইউনিক আইডিয়া ফিক্স করুন (যেটা Play Store-এ নেই)',
    subtitleEn: 'Differentiation & Architecture',
    hardwareAction:
      'সাধারণ RGB কীবোর্ডের বদলে E-Ink কী-ক্যাপ, Dual-Actuation Hall-Effect সুইচ, অথবা স্প্লিট এরগোনমিক + ট্র্যাকবল ডিজাইন বেছে নিন।',
    softwareAction:
      'Android-এ Kotlin InputMethodService তৈরি করে তার ভেতর Inline Math Parser, Zero-Width Steganography এবং App-Package অনুযায়ী ডায়নামিক লেয়ার সেট করুন।',
  },
  {
    step: '02',
    titleBn: 'ইন্টারসেপ্টর ও প্রসেসিং পাইপলাইন তৈরি',
    subtitleEn: 'Input Stream Interceptor',
    hardwareAction:
      'RP2040 / ESP32-S3 চিপে QMK বা ZMK দিয়ে Raw HID + Matrix Scan কোড লিখুন যাতে কম্পিউটারে ড্রাইভার ছাড়াই কাস্টম কমান্ড যায়।',
    softwareAction:
      'onKey / commitText পাইপলাইনে রোলিং বাফার রাখুন যাতে ব্যবহারকারী "=250*4" বা "/pass" লিখলেই কীবোর্ড স্পেসের আগেই সেটা ধরে প্রসেস করে।',
  },
  {
    step: '03',
    titleBn: 'সিকিউরিটি, স্টিগানোগ্রাফি ও বায়োমেট্রিক লজিক',
    subtitleEn: 'Stealth & Typing DNA',
    hardwareAction:
      'হার্ডওয়্যার লেভেলে ক্রিপ্টো প্রোফাইল (FIDO2 / TOTP) বা আলাদা Panic Switch রাখুন যা চাপলেই সেন্সিটিভ বাফার রিসেট হবে।',
    softwareAction:
      'মিলিসেকেন্ড কী-স্ট্রোক টাইমিং (Dwell & Flight Time) এবং Zero-Width Unicode (U+200B..U+2060) এনকোডার যোগ করুন যেন কোনো ইন্টারনেট পারমিশন ছাড়াই প্রাইভেসি থাকে।',
  },
  {
    step: '04',
    titleBn: 'এরগোনমিক মর্ফিং ও জিরো-ল্যাটেন্সি টিউনিং',
    subtitleEn: 'Morph Layout & Performance',
    hardwareAction:
      '3D প্রিন্টেড Gasket Case ও Poron Foam দিয়ে সাউন্ড টিউন করুন এবং VIAL দিয়ে রিয়াল-টাইম কী-ম্যাপ টেস্ট করুন।',
    softwareAction:
      'Standard, Split Thumb-Wing, এবং 1-Button Morse মোডের মধ্যে সুইচিং যোগ করুন এবং অফলাইন (No Internet Permission) হিসেবে রিলিজ করুন যেন ইউজাররা আপনার সিকিউরিটি ফিচারে ভরসা পায়।',
  },
];

export const QMK_SNIPPET = `// Android Kotlin IME: Detect App Context + Inline "=expr" Hook
override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
  val pkg = info?.packageName ?: return
  when {
    pkg.contains("termux") || pkg.contains("vscode") -> switchLayer(Layer.DEV_TERMINAL)
    pkg.contains("whatsapp") -> switchLayer(Layer.BANGLA_STEGO)
    else -> switchLayer(Layer.SMART_QWERTY)
  }
}`;
