// Avro-inspired smart Bangla phonetic converter (greedy longest-match)
// Handles common vowels, vowel signs (kars), consonants, and frequent conjuncts.

interface TokenRule {
  latin: string;
  bangla: string;
  kar?: string;
  isVowel?: boolean;
}

const RULES: TokenRule[] = [
  // Multi-letter conjuncts & special clusters (longest first)
  { latin: 'chh', bangla: 'ছ' },
  { latin: 'kSh', bangla: 'ক্ষ' },
  { latin: 'ngk', bangla: 'ঙ্ক' },
  { latin: 'ngg', bangla: 'ঙ্গ' },
  { latin: 'shch', bangla: 'শ্চ' },
  { latin: 'shr', bangla: 'শ্র' },
  { latin: 'ndh', bangla: 'ন্ধ' },
  { latin: 'sth', bangla: 'স্থ' },
  { latin: 'jjh', bangla: 'জ্ঝ' },
  { latin: 'kkh', bangla: 'ক্ষ' },
  { latin: 'ng', bangla: 'ং' },
  { latin: 'Ng', bangla: 'ঙ' },
  { latin: 'kh', bangla: 'খ' },
  { latin: 'gh', bangla: 'ঘ' },
  { latin: 'ch', bangla: 'চ' },
  { latin: 'jh', bangla: 'ঝ' },
  { latin: 'Th', bangla: 'ঠ' },
  { latin: 'Dh', bangla: 'ঢ' },
  { latin: 'th', bangla: 'থ' },
  { latin: 'dh', bangla: 'ধ' },
  { latin: 'ph', bangla: 'ফ' },
  { latin: 'bh', bangla: 'ভ' },
  { latin: 'sh', bangla: 'শ' },
  { latin: 'Sh', bangla: 'ষ' },
  { latin: 'Rh', bangla: 'ঢ়' },
  { latin: 'kk', bangla: 'ক্ক' },
  { latin: 'kt', bangla: 'ক্ত' },
  { latin: 'kr', bangla: 'ক্র' },
  { latin: 'kl', bangla: 'ক্ল' },
  { latin: 'ks', bangla: 'ক্স' },
  { latin: 'gr', bangla: 'গ্র' },
  { latin: 'gl', bangla: 'গ্ল' },
  { latin: 'tr', bangla: 'ত্র' },
  { latin: 'dr', bangla: 'দ্র' },
  { latin: 'pr', bangla: 'প্র' },
  { latin: 'pl', bangla: 'প্ল' },
  { latin: 'pt', bangla: 'প্ত' },
  { latin: 'br', bangla: 'ব্র' },
  { latin: 'bl', bangla: 'ব্ল' },
  { latin: 'bd', bangla: 'ব্দ' },
  { latin: 'nt', bangla: 'ন্ত' },
  { latin: 'nd', bangla: 'ন্দ' },
  { latin: 'nn', bangla: 'ন্ন' },
  { latin: 'nm', bangla: 'ন্ম' },
  { latin: 'mp', bangla: 'ম্প' },
  { latin: 'mb', bangla: 'ম্ব' },
  { latin: 'mm', bangla: 'ম্ম' },
  { latin: 'st', bangla: 'স্ত' },
  { latin: 'sn', bangla: 'স্ন' },
  { latin: 'sp', bangla: 'স্প' },
  { latin: 'sm', bangla: 'স্ম' },
  { latin: 'sr', bangla: 'স্র' },
  { latin: 'sk', bangla: 'স্ক' },
  { latin: 'll', bangla: 'ল্ল' },
  { latin: 'tt', bangla: 'ত্ত' },
  { latin: 'dd', bangla: 'দ্দ' },
  { latin: 'jj', bangla: 'জ্জ' },
  { latin: 'nj', bangla: 'ঞ্জ' },
  { latin: 'nch', bangla: 'ঞ্চ' },
  { latin: ',,', bangla: '্' },

  // Two-letter vowels
  { latin: 'ee', bangla: 'ঈ', kar: 'ী', isVowel: true },
  { latin: 'oo', bangla: 'ঊ', kar: 'ূ', isVowel: true },
  { latin: 'oi', bangla: 'ঐ', kar: 'ৈ', isVowel: true },
  { latin: 'ou', bangla: 'ঔ', kar: 'ৌ', isVowel: true },
  { latin: 'ri', bangla: 'ঋ', kar: 'ৃ', isVowel: true },

  // Single-letter vowels
  { latin: 'a', bangla: 'আ', kar: 'া', isVowel: true },
  { latin: 'i', bangla: 'ই', kar: 'ি', isVowel: true },
  { latin: 'I', bangla: 'ঈ', kar: 'ী', isVowel: true },
  { latin: 'u', bangla: 'উ', kar: 'ু', isVowel: true },
  { latin: 'U', bangla: 'ঊ', kar: 'ূ', isVowel: true },
  { latin: 'e', bangla: 'এ', kar: 'ে', isVowel: true },
  { latin: 'O', bangla: 'ও', kar: 'ো', isVowel: true },
  { latin: 'o', bangla: 'অ', kar: '', isVowel: true },

  // Single-letter consonants & signs
  { latin: 'k', bangla: 'ক' },
  { latin: 'g', bangla: 'গ' },
  { latin: 'c', bangla: 'চ' },
  { latin: 'j', bangla: 'জ' },
  { latin: 'T', bangla: 'ট' },
  { latin: 'D', bangla: 'ড' },
  { latin: 'N', bangla: 'ণ' },
  { latin: 't', bangla: 'ত' },
  { latin: 'd', bangla: 'দ' },
  { latin: 'n', bangla: 'ন' },
  { latin: 'p', bangla: 'প' },
  { latin: 'f', bangla: 'ফ' },
  { latin: 'b', bangla: 'ব' },
  { latin: 'v', bangla: 'ভ' },
  { latin: 'm', bangla: 'ম' },
  { latin: 'z', bangla: 'য' },
  { latin: 'y', bangla: 'য়' },
  { latin: 'Y', bangla: 'য' },
  { latin: 'r', bangla: 'র' },
  { latin: 'l', bangla: 'ল' },
  { latin: 'S', bangla: 'শ' },
  { latin: 's', bangla: 'স' },
  { latin: 'h', bangla: 'হ' },
  { latin: 'R', bangla: 'ড়' },
  { latin: 'q', bangla: 'ক' },
  { latin: 'w', bangla: 'ও' },
  { latin: 'x', bangla: 'ক্স' },
  { latin: '^', bangla: 'ঁ' },
  { latin: ':', bangla: 'ঃ' },
  { latin: '+', bangla: '্' },

  // Digits
  { latin: '0', bangla: '০' },
  { latin: '1', bangla: '১' },
  { latin: '2', bangla: '২' },
  { latin: '3', bangla: '৩' },
  { latin: '4', bangla: '৪' },
  { latin: '5', bangla: '৫' },
  { latin: '6', bangla: '৬' },
  { latin: '7', bangla: '৭' },
  { latin: '8', bangla: '৮' },
  { latin: '9', bangla: '৯' },
  { latin: '.', bangla: '।' },
];

export function convertPhoneticToBangla(input: string): string {
  if (!input) return '';
  let result = '';
  let i = 0;
  let lastWasConsonant = false;

  while (i < input.length) {
    let matched: TokenRule | null = null;
    for (const rule of RULES) {
      if (input.startsWith(rule.latin, i)) {
        matched = rule;
        break;
      }
    }

    if (!matched) {
      result += input[i];
      lastWasConsonant = false;
      i += 1;
      continue;
    }

    if (matched.isVowel) {
      if (lastWasConsonant) {
        result += matched.kar ?? '';
      } else {
        result += matched.bangla;
      }
      lastWasConsonant = false;
    } else {
      result += matched.bangla;
      // Signs like ং, ঃ, ঁ, ্ don't take kars afterwards
      lastWasConsonant = !['ং', 'ঃ', 'ঁ', '্', '।', '০', '১', '২', '৩', '৪', '৫', '৬', '৭', '৮', '৯'].includes(
        matched.bangla
      );
    }

    i += matched.latin.length;
  }

  return result;
}

export const BANGLA_QUICK_SUGGESTIONS: Array<{ latin: string; bangla: string }> = [
  { latin: 'ami', bangla: 'আমি' },
  { latin: 'bangla', bangla: 'বাংলা' },
  { latin: 'kemon', bangla: 'কেমন' },
  { latin: 'bhalo', bangla: 'ভালো' },
  { latin: 'dhonnobad', bangla: 'ধন্যবাদ' },
  { latin: 'amar', bangla: 'আমার' },
  { latin: 'sundor', bangla: 'সুন্দর' },
];
