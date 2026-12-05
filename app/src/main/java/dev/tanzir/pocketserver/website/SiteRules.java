package dev.tanzir.pocketserver.website;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parses and evaluates Cloudflare Pages-compatible _headers and _redirects files.
 * Limits: up to 100 header rules, up to 2,000 static + 100 dynamic redirects.
 */
public final class SiteRules {
    public static final int MAX_HEADER_RULES = 100;
    public static final int MAX_STATIC_REDIRECTS = 2_000;
    public static final int MAX_DYNAMIC_REDIRECTS = 100;
    private static final Set<Integer> ALLOWED_CODES = Set.of(200, 301, 302, 303, 307, 308);

    public record HeaderRule(String pattern, Map<String, String> headers) {}
    public record RedirectRule(String from, String to, int status, boolean dynamic) {}
    public record RedirectMatch(String target, int status) {}

    public final List<HeaderRule> headerRules;
    public final List<RedirectRule> redirectRules;
    public final List<String> parseErrors;

    public SiteRules(List<HeaderRule> headerRules, List<RedirectRule> redirectRules, List<String> parseErrors) {
        this.headerRules = headerRules;
        this.redirectRules = redirectRules;
        this.parseErrors = parseErrors;
    }

    public static SiteRules empty() {
        return new SiteRules(List.of(), List.of(), List.of());
    }

    public static SiteRules parse(String headersText, String redirectsText) {
        List<HeaderRule> hRules = new ArrayList<>();
        List<RedirectRule> rRules = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        if (headersText != null && !headersText.isBlank()) {
            parseHeaders(headersText, hRules, errors);
        }
        if (redirectsText != null && !redirectsText.isBlank()) {
            parseRedirects(redirectsText, rRules, errors);
        }
        return new SiteRules(hRules, rRules, errors);
    }

    private static void parseHeaders(String text, List<HeaderRule> out, List<String> errors) {
        String[] lines = text.split("\r?\n");
        String currentPattern = null;
        Map<String, String> currentMap = null;
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;

            if (!Character.isWhitespace(raw.charAt(0))) {
                if (currentPattern != null && !currentMap.isEmpty() && out.size() < MAX_HEADER_RULES) {
                    out.add(new HeaderRule(currentPattern, currentMap));
                }
                if (!trimmed.startsWith("/")) {
                    errors.add("_headers line " + (i + 1) + ": path must start with /");
                    currentPattern = null;
                    currentMap = null;
                    continue;
                }
                if (out.size() >= MAX_HEADER_RULES) {
                    errors.add("_headers line " + (i + 1) + ": exceeded 100 header rules limit");
                    currentPattern = null;
                    currentMap = null;
                    continue;
                }
                currentPattern = trimmed;
                currentMap = new LinkedHashMap<>();
            } else {
                if (currentPattern == null || currentMap == null) {
                    errors.add("_headers line " + (i + 1) + ": header without path");
                    continue;
                }
                int colon = trimmed.indexOf(':');
                if (colon <= 0) {
                    errors.add("_headers line " + (i + 1) + ": invalid header line");
                    continue;
                }
                String name = trimmed.substring(0, colon).trim();
                String val = trimmed.substring(colon + 1).trim();
                if (name.isEmpty()) {
                    errors.add("_headers line " + (i + 1) + ": empty header name");
                    continue;
                }
                currentMap.put(name, val);
            }
        }
        if (currentPattern != null && currentMap != null && !currentMap.isEmpty() && out.size() < MAX_HEADER_RULES) {
            out.add(new HeaderRule(currentPattern, currentMap));
        }
    }

    private static void parseRedirects(String text, List<RedirectRule> out, List<String> errors) {
        String[] lines = text.split("\r?\n");
        int staticCount = 0;
        int dynamicCount = 0;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            String[] parts = trimmed.split("\\s+");
            if (parts.length < 2 || parts.length > 3) {
                errors.add("_redirects line " + (i + 1) + ": expected <from> <to> [status]");
                continue;
            }
            String from = parts[0];
            String to = parts[1];
            int status = 301;
            if (!from.startsWith("/")) {
                errors.add("_redirects line " + (i + 1) + ": source must start with /");
                continue;
            }
            if (parts.length == 3) {
                try {
                    status = Integer.parseInt(parts[2]);
                } catch (NumberFormatException e) {
                    errors.add("_redirects line " + (i + 1) + ": invalid status code");
                    continue;
                }
            }
            if (!ALLOWED_CODES.contains(status)) {
                errors.add("_redirects line " + (i + 1) + ": unsupported status " + status);
                continue;
            }
            boolean isDynamic = from.contains("*") || from.contains(":");
            if (isDynamic) {
                if (dynamicCount >= MAX_DYNAMIC_REDIRECTS) {
                    errors.add("_redirects line " + (i + 1) + ": exceeded 100 dynamic redirects limit");
                    continue;
                }
                dynamicCount++;
            } else {
                if (staticCount >= MAX_STATIC_REDIRECTS) {
                    errors.add("_redirects line " + (i + 1) + ": exceeded 2,000 static redirects limit");
                    continue;
                }
                staticCount++;
            }
            out.add(new RedirectRule(from, to, status, isDynamic));
        }
    }

    public RedirectMatch matchRedirect(String path) {
        for (RedirectRule rule : redirectRules) {
            Map<String, String> captures = matchPattern(rule.from(), path);
            if (captures != null) {
                String target = rule.to();
                for (Map.Entry<String, String> c : captures.entrySet()) {
                    target = target.replace(c.getKey(), c.getValue());
                }
                return new RedirectMatch(target, rule.status());
            }
        }
        return null;
    }

    public Map<String, String> matchHeaders(String path) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (HeaderRule rule : headerRules) {
            if (matchPattern(rule.pattern(), path) != null) {
                merged.putAll(rule.headers());
            }
        }
        return merged;
    }

    /**
     * Matches Cloudflare Pages path patterns with :placeholder and trailing * splats.
     * Returns capture map (e.g. ":id" -> "42", ":splat" -> "a/b") on match, or null on mismatch.
     */
    public static Map<String, String> matchPattern(String pattern, String path) {
        if (pattern == null || path == null) return null;
        if (!pattern.contains("*") && !pattern.contains(":")) {
            return pattern.equals(path) ? Map.of() : null;
        }
        String[] pSegs = splitClean(pattern);
        String[] sSegs = splitClean(path);
        Map<String, String> captures = new LinkedHashMap<>();

        int pi = 0;
        int si = 0;
        while (pi < pSegs.length) {
            String p = pSegs[pi];
            if ("*".equals(p)) {
                StringBuilder rest = new StringBuilder();
                for (int k = si; k < sSegs.length; k++) {
                    if (k > si) rest.append('/');
                    rest.append(sSegs[k]);
                }
                captures.put(":splat", rest.toString());
                return captures;
            }
            if (si >= sSegs.length) return null;
            String s = sSegs[si];
            if (p.startsWith(":") && p.length() > 1) {
                captures.put(p, s);
            } else if (!p.equals(s)) {
                return null;
            }
            pi++;
            si++;
        }
        return si == sSegs.length ? captures : null;
    }

    private static String[] splitClean(String path) {
        List<String> list = new ArrayList<>();
        for (String part : path.split("/")) {
            if (!part.isEmpty()) list.add(part);
        }
        return list.toArray(new String[0]);
    }
}
