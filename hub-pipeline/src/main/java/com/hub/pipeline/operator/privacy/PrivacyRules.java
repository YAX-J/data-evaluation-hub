package com.hub.pipeline.operator.privacy;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import lombok.AllArgsConstructor;
import lombok.Value;

/** 离线 PII 模式与数值复核，输出仅是文本区间和规则名。 */
final class PrivacyRules {

    /** 候选文本识别规则，键值上下文只替换敏感值。 */
    private static final List<Rule> RULES =
            List.of(
                    rule(
                            "PRIVATE_KEY",
                            "(?s)-----BEGIN [A-Z ]{0,40}PRIVATE KEY-----.*?(?:-----END [A-Z ]{0,40}PRIVATE KEY-----|$)"),
                    rule(
                            "JWT",
                            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{4,4096}\\.[A-Za-z0-9_-]{4,4096}\\.[A-Za-z0-9_-]{4,4096}(?![A-Za-z0-9_-])"),
                    rule(
                            "API_KEY",
                            "(?<![A-Za-z0-9_-])(?:sk-(?:proj-)?[A-Za-z0-9_-]{12,4096}|gh[pousr]_[A-Za-z0-9]{20,4096}|github_pat_[A-Za-z0-9_]{20,4096}|xox[baprs]-[A-Za-z0-9-]{12,4096}|AIza[A-Za-z0-9_-]{35}|(?:AKIA|ASIA)[A-Z0-9]{16})(?![A-Za-z0-9_-])"),
                    new Rule(
                            "API_KEY",
                            Pattern.compile(
                                    "(?i)\\b(?:api[ _-]?key|access[ _-]?token|authorization|password|client[ _-]?secret|secret)\\s*[:=]\\s*(?:Bearer\\s+)?[\"']?([^\\s,;\"'<>\\[\\]{}]{1,4096})"),
                            1,
                            ignored -> true),
                    rule(
                            "EMAIL",
                            "(?i)(?<![a-z0-9._%+-])[a-z0-9._%+-]{1,64}@[a-z0-9-]{1,63}(?:\\.[a-z0-9-]{1,63}){1,8}(?![a-z0-9-])"),
                    rule(
                            "ID_CARD",
                            "(?<![0-9])[1-9][0-9]{5}(?:18|19|20)[0-9]{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])[0-9]{3}[0-9Xx](?![0-9Xx])"),
                    new Rule(
                            "BANK_CARD",
                            Pattern.compile(
                                    "(?<![A-Za-z0-9])(?:[0-9][ -]?){12,18}[0-9](?![ -]?[0-9])"),
                            0,
                            PrivacyRules::luhn),
                    rule(
                            "PHONE",
                            "(?<![0-9])(?:\\+?86[ -]?)?1[3-9][0-9][ -]?[0-9]{4}[ -]?[0-9]{4}(?![0-9])"),
                    new Rule(
                            "PRIVATE_IP",
                            Pattern.compile("(?<![0-9.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9.])"),
                            0,
                            PrivacyRules::privateIp),
                    rule(
                            "PRIVATE_IP",
                            "(?i)(?<![a-f0-9:])(?:f[cd][a-f0-9]{2}|fe[89ab][a-f0-9])(?::[a-f0-9]{0,4}){2,7}(?![a-f0-9:])"));

    /** 识别已经安全替换的完整占位符，保证重跑的输出稳定。 */
    private static final Pattern MARKER =
            Pattern.compile(
                    "\\[(PHONE|ID_CARD|EMAIL|BANK_CARD|PRIVATE_IP|JWT|API_KEY|PRIVATE_KEY)"
                            + "(?::(?:H1:[0-9a-f]{64}|E1:(?:[0-9a-f]{2}){28,}))?]");

    /** 结构化秘密字段，整值处理，覆盖无公开前缀的短密钥。 */
    private static final Set<String> SECRET_FIELDS =
            Set.of(
                    "apikey",
                    "password",
                    "authorization",
                    "token",
                    "accesstoken",
                    "refreshtoken",
                    "clientsecret",
                    "secret",
                    "secretkey",
                    "privatekey",
                    "cookie",
                    "setcookie");

    /** 不可见格式字符不影响受控规则匹配。 */
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200D\\u2060\\uFEFF]");

    /** 工具类不实例化。 */
    private PrivacyRules() {}

    /**
     * 规范化用于检测的半角字符和不可见分隔符。
     *
     * @param text 原文本。
     * @return 检测视图。
     */
    static String detectionText(String text) {
        return INVISIBLE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("");
    }

    /**
     * 判断字段名称是否声明值为秘密。
     *
     * @param name 字段名。
     * @return 是否强制脱敏值。
     */
    static boolean secretField(String name) {
        return SECRET_FIELDS.contains(name.toLowerCase(Locale.ROOT).replaceAll("[ _-]", ""));
    }

    /**
     * 检查整值是否为已经处理的正式占位符。
     *
     * @param text 当前字符串。
     * @return 是否为安全标记。
     */
    static boolean masked(String text) {
        return MARKER.matcher(text).matches();
    }

    /**
     * 识别原始敏感片段与既有占位符。重叠的原始片段全部覆盖。
     *
     * @param text 已规范化的检测视图。
     * @return 从左到右、不重叠的区间。
     */
    static List<Hit> hits(String text) {
        var hits = new ArrayList<Hit>();
        var markers = MARKER.matcher(text);
        int offset = 0;
        while (markers.find()) {
            hits.addAll(raw(text, offset, markers.start()));
            hits.add(new Hit(markers.start(), markers.end(), markers.group(1), true));
            offset = markers.end();
        }
        hits.addAll(raw(text, offset, text.length()));

        return hits;
    }

    /**
     * 匹配未被占位符覆盖的文本，合并重叠规则区间。
     *
     * @param text 检测视图。
     * @param start 起始偏移。
     * @param end 结束偏移。
     * @return 互斥敏感区间。
     */
    private static List<Hit> raw(
            String text,
            int start,
            int end) {
        var found = new ArrayList<Hit>();
        for (var rule : RULES) {
            var matcher = rule.pattern.matcher(text).region(start, end);
            while (matcher.find()) {
                if (rule.accept.test(matcher.group(rule.group))) {
                    found.add(
                            new Hit(
                                    matcher.start(rule.group),
                                    matcher.end(rule.group),
                                    rule.type,
                                    false));
                }
            }
        }
        found.sort(
                Comparator.comparingInt(Hit::getStart)
                        .thenComparing(Comparator.comparingInt(Hit::getEnd).reversed()));
        var merged = new ArrayList<Hit>();
        for (var hit : found) {
            if (!merged.isEmpty() && hit.start < merged.getLast().end) {
                var previous = merged.removeLast();
                merged.add(
                        new Hit(
                                previous.start,
                                Math.max(previous.end, hit.end),
                                previous.type,
                                false));
            } else {
                merged.add(hit);
            }
        }

        return merged;
    }

    /**
     * 构造无需额外判断的规则。
     *
     * @param type 规则名称。
     * @param pattern 固定表达式。
     * @return 设定规则。
     */
    private static Rule rule(String type, String pattern) {
        return new Rule(type, Pattern.compile(pattern), 0, ignored -> true);
    }

    /**
     * 用 Luhn 校验卡号，减少对普通长数字的误判。
     *
     * @param value 数字段。
     * @return 是否为可能的卡号。
     */
    private static boolean luhn(String value) {
        var digits = value.replace(" ", "").replace("-", "");

        if (digits.chars().distinct().count() < 2) {
            return false;
        }

        int sum = 0;
        for (int index = digits.length() - 1; index >= 0; index--) {
            int digit = digits.charAt(index) - '0';

            if ((digits.length() - index) % 2 == 0) {
                digit *= 2;
                digit -= digit > 9 ? 9 : 0;
            }
            sum += digit;
        }

        return sum % 10 == 0;
    }

    /**
     * 校验 IPv4 字节并识别私有、回环及链路本地地址。
     *
     * @param value IPv4 候选。
     * @return 是否属于内部范围。
     */
    private static boolean privateIp(String value) {
        var octets = value.split("\\.");
        for (var octet : octets) {
            if (Integer.parseInt(octet) > 255) {
                return false;
            }
        }
        int first = Integer.parseInt(octets[0]);
        int second = Integer.parseInt(octets[1]);

        return first == 10
                || first == 127
                || first == 192 && second == 168
                || first == 172 && second >= 16 && second <= 31
                || first == 169 && second == 254;
    }

    /** 已识别的字符区间。 */
    @Value
    static class Hit {

        /** 起始偏移。 */
        int start;

        /** 结束偏移。 */
        int end;

        /** 固定类型。 */
        String type;

        /** 是否为既有替换标记。 */
        boolean marker;
    }

    /** 预编译表达式与可选的数值校验。 */
    @AllArgsConstructor
    private static class Rule {

        /** 固定类型。 */
        private final String type;

        /** 部署可信模式。 */
        private final Pattern pattern;

        /** 返回的捕获组。 */
        private final int group;

        /** 候选复核。 */
        private final Predicate<String> accept;
    }
}
