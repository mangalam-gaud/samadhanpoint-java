package com.samadhanpoint.triage;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Deterministic, server-authoritative multilingual triage rule engine for
 * English, Hindi, and Marathi civic grievances.
 */
public final class TriageEngine {
    public static final Map<String, String> DEPARTMENT = Map.of(
        "WATER_SUPPLY", "Department of Hydraulic Engineering & Water Supply",
        "ROADS_POTHOLES", "Department of Roads & Traffic Infrastructure",
        "WASTE_MANAGEMENT", "Department of Solid Waste Management",
        "ELECTRICITY_STREETLIGHTS", "Department of Electrical & Public Lighting",
        "PUBLIC_HEALTH", "Department of Public Health & Sanitation",
        "PUBLIC_TRANSPORT", "Department of Municipal Transport & Undertakings",
        "URBAN_SANITATION", "Department of Sewerage & Drainage Operations",
        "OTHER", "General Citizen Grievance Cell"
    );

    public static final Map<String, Integer> CATEGORY_SLA = Map.of(
        "WATER_SUPPLY", 48, "ROADS_POTHOLES", 72, "WASTE_MANAGEMENT", 24,
        "ELECTRICITY_STREETLIGHTS", 72, "PUBLIC_HEALTH", 48, "PUBLIC_TRANSPORT", 96,
        "URBAN_SANITATION", 36, "OTHER", 72
    );

    public static final Map<String, String> LANGUAGE_NAMES = Map.of(
        "en", "English", "hi", "Hindi", "mr", "Marathi"
    );

    public static final Set<String> VALID_CATEGORIES = Set.of(
        "ROADS_POTHOLES", "WATER_SUPPLY", "WASTE_MANAGEMENT", "ELECTRICITY_STREETLIGHTS",
        "PUBLIC_HEALTH", "PUBLIC_TRANSPORT", "URBAN_SANITATION", "OTHER"
    );

    private static final Pattern DEVANAGARI = Pattern.compile("[\\u0900-\\u097F]");
    private static final Pattern ASCII_ONLY = Pattern.compile("^[\\p{ASCII}\\p{Punct}\\p{Space}]+$");

    private TriageEngine() {}

    public static boolean isAsciiOnly(String text) {
        return text != null && ASCII_ONLY.matcher(text).matches();
    }

    public static String detectLanguage(String text) {
        if (text == null || text.isBlank()) return "en";
        String l = text.toLowerCase(Locale.ROOT);
        if (DEVANAGARI.matcher(text).find()) {
            if (has(l, "आमच्या", "आम्ही", "आम्हाला", "माझ्या", "माझं", "आहे", "तक्रार", "कृपया", "करा", "होत आहे", "कुठे", "मुळे", "झाले", "झालं")) return "mr";
            if (has(l, "मुझे", "मेरी", "मेरे", "पिछले", "पिछली", "है", "हैं", "नहीं", "कृपया", "समस्या", "समाधान", "सड़क", "पानी", "कचरा", "शिकायत", "करना", "करें", "बहुत")) return "hi";
            return "hi";
        }
        int mr = 0, hi = 0;
        if (has(l, "aamchya", "aamhi", "aamhala", "majhya", "majha", "maza", "mala", "aahe", "takrar", "krupaya", "kara", "kuthe", "mule", "zale", "zali", "hot aahe")) mr += 3;
        if (has(l, "mujhe", "meri", "mere", "mein", "pichhle", "pichli", "din se", "raha hai", "rahi hai", "gaya hai", "bahut", "badbu", "kripya", "shikayat", "samadhan", "karein", "karna", "jaldi", "ho gaya", "ho rahi")) hi += 3;
        if (has(l, "hai", "hain", "nahi", "paani", "pani", "sadak", "kachra", "gaddha", "gaddhe", "mujhe", "kripya")) hi++;
        if (mr > hi && mr >= 3) return "mr";
        if (hi > 0) return "hi";
        return "en";
    }

    public static double detectLanguageConfidence(String text, String language) {
        if (text == null || text.isBlank()) return 0.50;
        int totalLetters = 0, latinLetters = 0, devanagari = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetter(c)) {
                totalLetters++;
                if (c >= '\u0900' && c <= '\u097F') devanagari++;
                else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) latinLetters++;
            }
        }
        String l = text.toLowerCase(Locale.ROOT);
        if ("en".equals(language)) {
            double ratio = totalLetters == 0 ? 0 : (double) latinLetters / totalLetters;
            int common = 0;
            for (String w : new String[]{"the","there","is","are","please","road","water","garbage","street","light","complaint","near","from","with"}) {
                if (has(l, w)) common++;
            }
            return round4(Math.min(0.99, 0.70 + ratio * 0.20 + Math.min(0.09, common * 0.015)));
        }
        int hiSignals = 0, mrSignals = 0;
        if (has(l, "मुझे","मेरी","मेरे","पिछले","पिछली","है","हैं","नहीं","समस्या","समाधान","सड़क","पानी","कचरा","शिकायत","करना","करें","बहुत")) hiSignals += 2;
        if (has(l, "आमच्या","आम्ही","आम्हाला","माझ्या","माझं","तक्रार","कृपया","करा","कुठे","मुळे","झाले","झालं","आहे")) mrSignals += 2;
        if (has(l, "mujhe","meri","mere","mein","pichhle","pichli","raha hai","rahi hai","gaya hai","bahut","badbu","kripya","shikayat","samadhan","karein","karna")) hiSignals++;
        if (has(l, "aamchya","aamhi","aamhala","majhya","majha","mala","aahe","takrar","krupaya","kara","kuthe","mule","zale","zali")) mrSignals++;
        int marker = Math.max("mr".equals(language) ? mrSignals : hiSignals, 0);
        double base = devanagari > 0 ? 0.72 : 0.65;
        double confidence = base + Math.min(0.25, marker * 0.035);
        if ("mr".equals(language) && mrSignals > hiSignals) confidence += 0.02;
        if ("hi".equals(language) && hiSignals > mrSignals) confidence += 0.02;
        return round4(Math.min(0.98, confidence));
    }

    public static String detectCategory(String lower) {
        if (lower == null) return "OTHER";
        if (has(lower, "water leakage", "water leak", "pipeline leakage", "pipe leakage", "burst pipe",
                "water supply", "water shortage", "no water", "water connection", "water tank",
                "paani supply", "paani leakage", "paani leak", "paani nahi", "पानी की सप्लाई", "पाणीपुरवठा", "पाणी गळती")) {
            return "WATER_SUPPLY";
        }
        if (has(lower, "street light", "streetlight", "street lights", "light pole", "lamp post",
                "lights not working", "light not working", "lights are off", "light is off",
                "electric pole", "electric wire", "power line", "पथदिवे", "पथदिवा",
                "स्ट्रीट लाईट", "स्ट्रीट लाइट", "दिवे बंद", "दिवा बंद", "लाईट बंद",
                "लाइट बंद", "प्रकाश नाही", "अंधार", "बिजली", "लाइट", "लाईट", "वीज")) {
            return "ELECTRICITY_STREETLIGHTS";
        }
        if (has(lower, "garbage collection", "garbage", "waste", "trash", "kooda", "kachra",
                "कचरा", "कूड़ा", "dustbin", "uncollected waste", "कचरा नहीं उठाया", "कचरा जमा")) {
            return "WASTE_MANAGEMENT";
        }
        if (has(lower, "deep pothole", "pothole", "road damage", "damaged road", "broken road",
                "road repair", "footpath", "pavement", "gaddha", "gaddhe", "sadak", "रस्ता",
                "सड़क", "खड्डा", "गड्ढा")) {
            return "ROADS_POTHOLES";
        }
        if (has(lower, "no water", "water supply", "water shortage", "water leakage", "pipeline",
                "pipe leakage", "tap not working", "paani supply", "पानी की सप्लाई", "पाणीपुरवठा")) {
            return "WATER_SUPPLY";
        }
        if (has(lower, "public toilet", "public washroom", "toilet", "washroom", "sanitation", "cleanliness",
                "cleaning", "bad smell", "foul smell", "mosquito", "dengue", "malaria", "health risk",
                "शौचालय", "सार्वजनिक शौचालय", "सफाई", "स्वच्छता", "गंदगी", "गंदा", "दुर्गंध", "बदबू",
                "मच्छर", "डेंगू", "आरोग्य", "रुग्णालय")) {
            return "PUBLIC_HEALTH";
        }
        if (has(lower, "drainage", "drain", "sewer", "manhole", "gutter", "nala", "नाला", "गटार",
                "waterlogging", "flooded", "sewage", "सीवेज")) {
            return "URBAN_SANITATION";
        }
        if (has(lower, "bus", "transport", "traffic", "parking", "bus stop", "बस", "वाहतूक", "ट्रैफिक")) {
            return "PUBLIC_TRANSPORT";
        }
        return "OTHER";
    }

    public static String detectUrgency(String lower) {
        if (lower == null) return "MEDIUM";
        if (has(lower, "emergency", "critical", "life threat", "open manhole", "sparking", "fire", "collapse", "accident", "danger", "खतरा", "तुरंत", "आणीबाणी", "धोका")) return "CRITICAL";
        if (has(lower, "urgent", "broken", "overflow", "deep pothole", "school", "dengue", "contamination", "dark street", "खराब", "लीकेज", "गंदगी", "दुर्घटना")) return "HIGH";
        if (has(lower, "minor", "inquiry", "feedback", "painting", "pruning", "माहिती", "चौकशी")) return "LOW";
        return "MEDIUM";
    }

    public static int categorySignalCount(String text, String category) {
        return switch (category) {
            case "ROADS_POTHOLES" -> score(text, 1, "pothole", "road", "gaddha", "sadak", "रस्ता", "सड़क", "खड्डा", "गड्ढा");
            case "WATER_SUPPLY" -> score(text, 1, "water", "paani", "पानी", "पाणी", "pipeline", "leakage");
            case "WASTE_MANAGEMENT" -> score(text, 1, "garbage", "waste", "trash", "kachra", "कचरा");
            case "ELECTRICITY_STREETLIGHTS" -> score(text, 1, "light", "electric", "wire", "बिजली", "लाइट", "वीज");
            case "PUBLIC_HEALTH" -> score(text, 1, "hospital", "health", "public toilet", "public washroom", "toilet", "washroom", "sanitation", "cleanliness", "cleaning", "bad smell", "foul smell", "dengue", "malaria", "mosquito", "शौचालय", "सफाई", "स्वच्छता", "गंदगी", "दुर्गंध", "बदबू", "मच्छर", "आरोग्य");
            case "URBAN_SANITATION" -> score(text, 1, "drain", "sewer", "manhole", "nala", "नाला", "गटार", "sewage");
            case "PUBLIC_TRANSPORT" -> score(text, 1, "bus", "transport", "traffic", "parking", "बस", "वाहतूक", "ट्रैफिक");
            default -> 0;
        };
    }

    public static int priorityRank(String priority) {
        if (priority == null) return 0;
        return switch (priority.toUpperCase(Locale.ROOT)) {
            case "CRITICAL" -> 4;
            case "HIGH" -> 3;
            case "MEDIUM" -> 2;
            case "LOW" -> 1;
            default -> 0;
        };
    }

    public static double similarity(String a, String b) {
        Set<String> setA = tokenSet(a), setB = tokenSet(b);
        if (setA.isEmpty() || setB.isEmpty()) return 0;
        Set<String> intersection = new HashSet<>(setA);
        intersection.retainAll(setB);
        Set<String> union = new HashSet<>(setA);
        union.addAll(setB);
        double jaccard = (double) intersection.size() / union.size();
        double dice = bigramDice(a, b);
        return Math.round((0.7 * jaccard + 0.3 * dice) * 10000.0) / 10000.0;
    }

    private static double bigramDice(String a, String b) {
        String s1 = normalizeForBigrams(a);
        String s2 = normalizeForBigrams(b);
        if (s1.length() < 2 || s2.length() < 2) return s1.equals(s2) ? 1.0 : 0.0;
        Set<String> b1 = new HashSet<>(), b2 = new HashSet<>();
        for (int i = 0; i < s1.length() - 1; i++) b1.add(s1.substring(i, i + 2));
        for (int i = 0; i < s2.length() - 1; i++) b2.add(s2.substring(i, i + 2));
        int overlap = 0;
        for (String bg : b1) if (b2.contains(bg)) overlap++;
        return (2.0 * overlap) / (b1.size() + b2.size());
    }

    private static String normalizeForBigrams(String s) {
        return (s == null ? "" : s).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    public static String fallbackEnglishTranslation(String text, String language) {
        if ("en".equals(language) || text == null || text.isBlank()) return text;
        String t = text;
        String[][] mr = {
            {"आमच्या परिसरातील","in our area"},{"मुख्य रस्त्यावरील","on the main road"},{"अनेक पथदिवे","many street lights"},
            {"गेल्या काही दिवसांपासून बंद आहेत","have been out of service for the past few days"},{"रात्रीच्या वेळी","at night"},
            {"रस्ता पूर्णपणे अंधारात राहतो","the road remains completely dark"},
            {"नागरिकांना ये-जा करताना मोठ्या अडचणींचा सामना करावा लागतो","citizens face great difficulty while travelling"},
            {"कृपया बंद असलेले पथदिवे तातडीने दुरुस्त करून","please repair the non-working street lights immediately and"},
            {"परिसरात योग्य प्रकाशाची व्यवस्था करावी","ensure proper lighting in the area"},
            {"आमच्या परिसरात","in our area"},{"गेल्या चार दिवसांपासून","for the past four days"},
            {"कचरा उचललेला नाही","garbage has not been collected"},{"दुर्गंधी येत आहे","there is a foul smell"},
            {"कृपया लवकरात लवकर","please as soon as possible"}
        };
        String[][] hi = {
            {"हमारे इलाके में","in our area"},{"कई दिनों से","for several days"},{"सफाई नहीं हुई है","cleaning has not been done"},
            {"कृपया जल्द से जल्द","please as soon as possible"},{"कचरा नहीं उठाया गया है","garbage has not been collected"},
            {"बहुत गंदगी है","there is a lot of dirt"},{"पानी की उचित व्यवस्था नहीं है","there is no proper water arrangement"}
        };
        for (String[] pair : "mr".equals(language) ? mr : hi) t = t.replace(pair[0], pair[1]);
        return t;
    }

    private static final Set<String> STOPWORDS = Set.copyOf(Arrays.asList(
        "the", "is", "are", "was", "were", "in", "on", "at", "to", "for", "of", "and", "or", "a", "an",
        "please", "there", "this", "that", "from", "with", "near", "my", "our", "has", "have", "been",
        "है", "हैं", "में", "से", "को", "का", "की", "के", "और", "कृपया", "हमारे", "नहीं",
        "आहे", "आणि", "च्या", "मध्ये", "वर", "ते", "आमच्या", "नाही"
    ));

    private static Set<String> tokenSet(String value) {
        String s = value == null ? "" : value.toLowerCase(Locale.ROOT);
        Set<String> set = new HashSet<>(Arrays.asList(s.split("[^\\p{L}\\p{N}]+")));
        set.remove("");
        Set<String> filtered = new HashSet<>(set);
        filtered.removeAll(STOPWORDS);
        return filtered.isEmpty() ? set : filtered;
    }

    private static int score(String text, int phraseWeight, String... phrases) {
        int n = 0;
        for (String p : phrases) {
            if (text.contains(p)) n += p.contains(" ") ? phraseWeight : Math.max(1, phraseWeight - 2);
        }
        return n;
    }

    private static boolean has(String text, String... words) {
        for (String word : words) if (text.contains(word)) return true;
        return false;
    }

    private static double round4(double x) {
        return Math.round(x * 10000.0) / 10000.0;
    }
}
