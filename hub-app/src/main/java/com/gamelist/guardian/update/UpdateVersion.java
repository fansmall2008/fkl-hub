package com.gamelist.guardian.update;

/**
 * 版本号比较工具：
 * - 支持 "v"/"V" 前缀与空白；
 * - 按 "." 分段的数字段比较（缺段补 0，每段取前导数字）；
 * - "-预发布" 后缀（如 1.4.0-PREVIEW）低于同号正式版（1.4.0）；
 * - "+build" 元数据忽略。
 */
public final class UpdateVersion {

    private UpdateVersion() {
    }

    /** 规范化版本号：去空白与 v/V 前缀；null 返回空串 */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        return s;
    }

    /** 比较两个版本：a > b 返回正数，相等返回 0，a < b 返回负数；空版本视为最低 */
    public static int compare(String a, String b) {
        String va = normalize(a);
        String vb = normalize(b);
        if (va.isEmpty() && vb.isEmpty()) {
            return 0;
        }
        if (va.isEmpty()) {
            return -1;
        }
        if (vb.isEmpty()) {
            return 1;
        }

        String[] numPreA = splitPrerelease(stripBuild(va));
        String[] numPreB = splitPrerelease(stripBuild(vb));

        String[] numsA = numPreA[0].split("\\.");
        String[] numsB = numPreB[0].split("\\.");
        int len = Math.max(numsA.length, numsB.length);
        for (int i = 0; i < len; i++) {
            long na = i < numsA.length ? leadingNumber(numsA[i]) : 0L;
            long nb = i < numsB.length ? leadingNumber(numsB[i]) : 0L;
            if (na != nb) {
                return Long.compare(na, nb);
            }
        }

        String preA = numPreA[1];
        String preB = numPreB[1];
        boolean hasPreA = !preA.isEmpty();
        boolean hasPreB = !preB.isEmpty();
        if (!hasPreA && !hasPreB) {
            return 0;
        }
        if (hasPreA && !hasPreB) {
            return -1;
        }
        if (!hasPreA) {
            return 1;
        }
        return comparePrerelease(preA, preB);
    }

    /** candidate 是否比 current 新；candidate 为空或无法解析时返回 false */
    public static boolean isNewer(String candidate, String current) {
        if (normalize(candidate).isEmpty()) {
            return false;
        }
        return compare(candidate, current) > 0;
    }

    private static String stripBuild(String v) {
        int plus = v.indexOf('+');
        return plus >= 0 ? v.substring(0, plus) : v;
    }

    /** 返回 [数字主体, 预发布后缀]；后缀不含前导 '-' */
    private static String[] splitPrerelease(String v) {
        int dash = v.indexOf('-');
        if (dash < 0) {
            return new String[]{v, ""};
        }
        return new String[]{v.substring(0, dash), v.substring(dash + 1)};
    }

    private static long leadingNumber(String segment) {
        int end = 0;
        while (end < segment.length() && Character.isDigit(segment.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return 0L;
        }
        try {
            return Long.parseLong(segment.substring(0, end));
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    private static int comparePrerelease(String preA, String preB) {
        String[] pa = preA.split("\\.");
        String[] pb = preB.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            if (i >= pa.length) {
                return -1;
            }
            if (i >= pb.length) {
                return 1;
            }
            String ia = pa[i];
            String ib = pb[i];
            boolean na = isNumeric(ia);
            boolean nb = isNumeric(ib);
            int cmp;
            if (na && nb) {
                cmp = Long.compare(parseLong(ia), parseLong(ib));
            } else if (na != nb) {
                cmp = na ? -1 : 1;
            } else {
                cmp = ia.compareToIgnoreCase(ib);
            }
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    private static boolean isNumeric(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }
}
