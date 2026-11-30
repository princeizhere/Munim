package com.server.util;

import java.util.HashMap;
import java.util.Map;

public class HindiNumberMap {

    private static final Map<String, Integer> HINDI_NUMBERS = new HashMap<>();

    static {
        // 1-10 Hindi
        HINDI_NUMBERS.put("ek", 1);
        HINDI_NUMBERS.put("do", 2);
        HINDI_NUMBERS.put("teen", 3);
        HINDI_NUMBERS.put("char", 4);
        HINDI_NUMBERS.put("chaar", 4);
        HINDI_NUMBERS.put("paanch", 5);
        HINDI_NUMBERS.put("panch", 5);
        HINDI_NUMBERS.put("punch", 5);
        HINDI_NUMBERS.put("chhe", 6);
        HINDI_NUMBERS.put("che", 6);
        HINDI_NUMBERS.put("cheh", 6);
        HINDI_NUMBERS.put("saat", 7);
        HINDI_NUMBERS.put("sat", 7);
        HINDI_NUMBERS.put("aath", 8);
        HINDI_NUMBERS.put("aat", 8);
        HINDI_NUMBERS.put("aath", 8);
        HINDI_NUMBERS.put("nau", 9);
        HINDI_NUMBERS.put("das", 10);
        HINDI_NUMBERS.put("dus", 10);

        // 11-20
        HINDI_NUMBERS.put("gyarah", 11);
        HINDI_NUMBERS.put("gyara", 11);
        HINDI_NUMBERS.put("barah", 12);
        HINDI_NUMBERS.put("bara", 12);
        HINDI_NUMBERS.put("terah", 13);
        HINDI_NUMBERS.put("tera", 13);
        HINDI_NUMBERS.put("chaudah", 14);
        HINDI_NUMBERS.put("chauda", 14);
        HINDI_NUMBERS.put("pandrah", 15);
        HINDI_NUMBERS.put("pandra", 15);
        HINDI_NUMBERS.put("solah", 16);
        HINDI_NUMBERS.put("sola", 16);
        HINDI_NUMBERS.put("satrah", 17);
        HINDI_NUMBERS.put("satra", 17);
        HINDI_NUMBERS.put("athrah", 18);
        HINDI_NUMBERS.put("athra", 18);
        HINDI_NUMBERS.put("unnis", 19);
        HINDI_NUMBERS.put("unis", 19);
        HINDI_NUMBERS.put("bees", 20);
        HINDI_NUMBERS.put("bis", 20);

        // 21-30
        HINDI_NUMBERS.put("ikkis", 21);
        HINDI_NUMBERS.put("bais", 22);
        HINDI_NUMBERS.put("teis", 23);
        HINDI_NUMBERS.put("chaubis", 24);
        HINDI_NUMBERS.put("pachis", 25);
        HINDI_NUMBERS.put("pachhis", 25);
        HINDI_NUMBERS.put("pachees", 25);
        HINDI_NUMBERS.put("chhabbis", 26);
        HINDI_NUMBERS.put("chabbis", 26);
        HINDI_NUMBERS.put("sattais", 27);
        HINDI_NUMBERS.put("attais", 28);
        HINDI_NUMBERS.put("untees", 29);
        HINDI_NUMBERS.put("tees", 30);

        // 31-40
        HINDI_NUMBERS.put("ikattees", 31);
        HINDI_NUMBERS.put("battees", 32);
        HINDI_NUMBERS.put("taintees", 33);
        HINDI_NUMBERS.put("chauntees", 34);
        HINDI_NUMBERS.put("paintees", 35);
        HINDI_NUMBERS.put("chhattees", 36);
        HINDI_NUMBERS.put("saintees", 37);
        HINDI_NUMBERS.put("artees", 38);
        HINDI_NUMBERS.put("untalis", 39);
        HINDI_NUMBERS.put("chalis", 40);
        HINDI_NUMBERS.put("chalees", 40);

        // 41-50
        HINDI_NUMBERS.put("iktalis", 41);
        HINDI_NUMBERS.put("bayalis", 42);
        HINDI_NUMBERS.put("taintalis", 43);
        HINDI_NUMBERS.put("chauwalis", 44);
        HINDI_NUMBERS.put("paintalis", 45);
        HINDI_NUMBERS.put("chhiyalis", 46);
        HINDI_NUMBERS.put("saintalis", 47);
        HINDI_NUMBERS.put("artalis", 48);
        HINDI_NUMBERS.put("unchas", 49);
        HINDI_NUMBERS.put("pachas", 50);
        HINDI_NUMBERS.put("pachass", 50);

        // 60, 70, 80, 90 (common in billing)
        HINDI_NUMBERS.put("saath", 60);
        HINDI_NUMBERS.put("sattar", 70);
        HINDI_NUMBERS.put("assi", 80);
        HINDI_NUMBERS.put("nabbe", 90);
        HINDI_NUMBERS.put("nabe", 90);

        // 100, 150, 200, 500, 1000
        HINDI_NUMBERS.put("sau", 100);
        HINDI_NUMBERS.put("dedh sau", 150);
        HINDI_NUMBERS.put("do sau", 200);
        HINDI_NUMBERS.put("paanch sau", 500);
        HINDI_NUMBERS.put("hazaar", 1000);
        HINDI_NUMBERS.put("hazar", 1000);
        HINDI_NUMBERS.put("hajaar", 1000);

        // English number words
        HINDI_NUMBERS.put("one", 1);
        HINDI_NUMBERS.put("two", 2);
        HINDI_NUMBERS.put("three", 3);
        HINDI_NUMBERS.put("four", 4);
        HINDI_NUMBERS.put("five", 5);
        HINDI_NUMBERS.put("six", 6);
        HINDI_NUMBERS.put("seven", 7);
        HINDI_NUMBERS.put("eight", 8);
        HINDI_NUMBERS.put("nine", 9);
        HINDI_NUMBERS.put("ten", 10);
        HINDI_NUMBERS.put("eleven", 11);
        HINDI_NUMBERS.put("twelve", 12);
        HINDI_NUMBERS.put("thirteen", 13);
        HINDI_NUMBERS.put("fourteen", 14);
        HINDI_NUMBERS.put("fifteen", 15);
        HINDI_NUMBERS.put("sixteen", 16);
        HINDI_NUMBERS.put("seventeen", 17);
        HINDI_NUMBERS.put("eighteen", 18);
        HINDI_NUMBERS.put("nineteen", 19);
        HINDI_NUMBERS.put("twenty", 20);
        HINDI_NUMBERS.put("thirty", 30);
        HINDI_NUMBERS.put("forty", 40);
        HINDI_NUMBERS.put("fifty", 50);
        HINDI_NUMBERS.put("sixty", 60);
        HINDI_NUMBERS.put("seventy", 70);
        HINDI_NUMBERS.put("eighty", 80);
        HINDI_NUMBERS.put("ninety", 90);
        HINDI_NUMBERS.put("hundred", 100);

        // Half/quarter
        HINDI_NUMBERS.put("aadha", 0); // special handling
        HINDI_NUMBERS.put("dedh", 0);  // 1.5 — special
    }

    public static Integer getNumber(String word) {
        return HINDI_NUMBERS.get(word.toLowerCase().trim());
    }

    public static boolean isNumber(String word) {
        return HINDI_NUMBERS.containsKey(word.toLowerCase().trim());
    }

    public static Map<String, Integer> getAll() {
        return HINDI_NUMBERS;
    }
}
