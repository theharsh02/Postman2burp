package com.burpext.postmantoburp.logic;

import com.burpext.postmantoburp.model.RequestItem;

import java.util.Map;

/**
 * Renders a {@link RequestItem} back into a runnable cURL command — the inverse
 * of {@link CurlParser}. Values are emitted verbatim (variables like {{token}}
 * are left intact) so a copied command round-trips back into the importer.
 *
 * Authorization is emitted once: if the headers already carry an Authorization
 * header, the auth-type/value is not added again (mirrors buildHttpRequest).
 */
public class CurlExporter {

    /** BASH = single-quoted, multi-line with "\". CMD = double-quoted, single line. */
    public enum Flavor { BASH, CMD }

    public static String export(RequestItem item, Flavor flavor) {
        boolean cmd  = flavor == Flavor.CMD;
        String  cont = cmd ? " " : " \\\n  ";

        StringBuilder sb = new StringBuilder("curl");
        sb.append(" -X ").append(item.getMethod());
        sb.append(cont).append(quote(item.getFullUrl(), cmd));

        boolean hasAuthHeader = item.getHeaders().keySet().stream()
                .anyMatch(k -> "authorization".equalsIgnoreCase(k));

        for (Map.Entry<String, String> h : item.getHeaders().entrySet()) {
            sb.append(cont).append("-H ").append(quote(h.getKey() + ": " + h.getValue(), cmd));
        }

        if (!hasAuthHeader) {
            String type = item.getAuthType();
            if ("bearer".equalsIgnoreCase(type)) {
                sb.append(cont).append("-H ").append(quote("Authorization: Bearer " + item.getAuthValue(), cmd));
            } else if ("basic".equalsIgnoreCase(type)) {
                sb.append(cont).append("-H ").append(quote("Authorization: Basic " + item.getAuthValue(), cmd));
            }
        }

        String body = item.getBody();
        if (body != null && !body.isEmpty()) {
            sb.append(cont).append("--data-raw ").append(quote(body, cmd));
        }
        return sb.toString();
    }

    /** Shell-correct quoting for each flavor. */
    private static String quote(String s, boolean cmd) {
        if (s == null) s = "";
        if (cmd) {
            // cmd.exe single line: double quotes, escape inner ", drop newlines
            String oneLine = s.replace("\r", "").replace("\n", "");
            return "\"" + oneLine.replace("\"", "\\\"") + "\"";
        }
        // bash: single quotes are literal; close-escape-reopen for an inner '
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
