package dev.tanzir.pocketserver.functions;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves a request path to a Workers-style JS file under <releaseRoot>/functions/.
 * Supports exact paths (functions/api/hello.js), single-segment params ([id].js),
 * and catch-all routes ([[path]].js).
 */
public final class FunctionRouter {
    public record RouteMatch(File scriptFile, Map<String, String> params) {}

    private FunctionRouter() {}

    public static RouteMatch resolve(File releaseRoot, String normalizedPath) {
        if (releaseRoot == null || normalizedPath == null) return null;
        File fnRoot = new File(releaseRoot, "functions");
        if (!fnRoot.isDirectory()) return null;

        List<String> segs = splitSegments(normalizedPath);
        if (segs.isEmpty()) {
            File rootIdx = new File(fnRoot, "index.js");
            return rootIdx.isFile() ? new RouteMatch(rootIdx, Map.of()) : null;
        }
        Map<String, String> params = new LinkedHashMap<>();
        File matched = matchRecursive(fnRoot, segs, 0, params);
        return matched != null ? new RouteMatch(matched, params) : null;
    }

    private static File matchRecursive(File dir, List<String> segs, int idx, Map<String, String> params) {
        String seg = segs.get(idx);
        boolean isLast = (idx == segs.size() - 1);

        // 1. Exact file match on last segment
        if (isLast) {
            File exactJs = new File(dir, seg + ".js");
            if (exactJs.isFile()) return exactJs;
            File subIndex = new File(new File(dir, seg), "index.js");
            if (subIndex.isFile()) return subIndex;
        } else {
            File exactDir = new File(dir, seg);
            if (exactDir.isDirectory()) {
                File m = matchRecursive(exactDir, segs, idx + 1, params);
                if (m != null) return m;
            }
        }

        // 2. Single-segment dynamic parameter: [name].js or [name]/
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                String n = child.getName();
                if (isLast && n.startsWith("[") && !n.startsWith("[[") && n.endsWith("].js") && child.isFile()) {
                    String paramName = n.substring(1, n.length() - 4);
                    params.put(paramName, seg);
                    return child;
                }
                if (!isLast && n.startsWith("[") && !n.startsWith("[[") && n.endsWith("]") && child.isDirectory()) {
                    String paramName = n.substring(1, n.length() - 1);
                    params.put(paramName, seg);
                    File m = matchRecursive(child, segs, idx + 1, params);
                    if (m != null) return m;
                    params.remove(paramName);
                }
            }

            // 3. Catch-all route: [[name]].js
            for (File child : children) {
                String n = child.getName();
                if (n.startsWith("[[") && n.endsWith("]].js") && child.isFile()) {
                    String paramName = n.substring(2, n.length() - 5);
                    StringBuilder rest = new StringBuilder();
                    for (int k = idx; k < segs.size(); k++) {
                        if (k > idx) rest.append('/');
                        rest.append(segs.get(k));
                    }
                    params.put(paramName, rest.toString());
                    return child;
                }
            }
        }
        return null;
    }

    private static List<String> splitSegments(String path) {
        List<String> out = new ArrayList<>();
        for (String s : path.split("/")) {
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }
}
