package com.vinay.mynotch.phone;

import java.util.regex.Pattern;

/** Spots one-time codes (OTPs, login and bank codes), so they never leave the phone. No Android classes: tested on a desktop JVM. */
final class Codes {
    private static final int ANY_CASE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final String FREE = "(?<![\\p{L}\\p{N}])", END = "(?![\\p{L}\\p{N}])";

    private static final Pattern WORD = Pattern.compile(
            FREE + "(?:otps?|o\\.t\\.p|totp|2fa|one[- ]?time[- ]?(?:pass(?:word|code)?|pin|code)|pass ?code|m-?pin"
            + "|(?:verification|verify|security|authentication|authori[sz]ation|confirmation|login|log-?in|sign-?in|access|activation|registration|transaction|whatsapp|google|upi|your)[- ]?(?:code|pin|password)"
            + "|c[oó]digo|codice|kode|(?:best[äa]tigungs|sicherheits|anmelde)code|code (?:de|d'|d’)[ ]?(?:v[ée]rification|s[ée]curit[ée]|connexion|acc[èe]s))" + END
            + "|ओ\\.?\\s?टी\\.?\\s?पी|वन[- ]?टाइम[- ]?(?:पासवर्ड|पिन|कोड)|(?:सत्यापन|वेरिफिकेशन|सुरक्षा|लॉगिन)\\s?(?:कोड|पिन)"
            + "|ওটিপি|ஓடிபி|ఓటీపీ|ఓటిపి|ಒಟಿಪಿ|ഒടിപി|ઓટીપી|ਓਟੀਪੀ|код|验证码|驗證碼|認証コード|인증번호", ANY_CASE);

    /** Money, masked accounts, dates, times and phone numbers: digits that aren't codes. */
    private static final Pattern NOISE = Pattern.compile(
            "(?:rs\\.?|inr|usd|eur|[₹$€£]|रु\\.?|रुपये)\\s*[\\d,]+(?:\\.\\d+)?|(?:a/?c|acct|account|card|खाता|खाते|कार्ड)[^\\d\\n]{0,14}[x*•.]*\\d{3,6}|[x*•]+\\d{3,6}"
            + "|\\d{1,2}[-/.](?:\\d{1,2}|[a-z]{3})[-/.]\\d{2,4}|\\d{1,2}:\\d{2}(?::\\d{2})?|\\+?\\d[\\d -]{8,}\\d", ANY_CASE);

    private static final Pattern CODE = Pattern.compile(
            FREE + "(?:\\p{Nd}{4,8}|\\p{Nd}{3}[- ]\\p{Nd}{3,4}|[A-Z]-\\p{Nd}{4,8}|(?=[A-Z]*[0-9])(?=[0-9]*[A-Z])[A-Z0-9]{6,8})" + END);

    private static final Pattern BARE = Pattern.compile("\\W*(?:\\p{Nd}{4,8}|\\p{Nd}{3}[- ]\\p{Nd}{3,4}|[A-Z]-\\p{Nd}{4,8})\\W*");

    private Codes() { }

    /** shown: what would be sent. around: everything else the notification says, for context only. */
    static boolean in(String shown, String around) {
        if (BARE.matcher(shown).matches()) return true;
        return CODE.matcher(NOISE.matcher(shown).replaceAll(" ")).find() && WORD.matcher(shown + "\n" + around).find();
    }
}
