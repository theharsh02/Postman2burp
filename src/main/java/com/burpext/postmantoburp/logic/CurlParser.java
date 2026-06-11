package com.burpext.postmantoburp.logic;

import com.burpext.postmantoburp.model.RequestItem;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/**
 * Parses a raw cURL command string into a RequestItem.
 *
 * Supported flags:
 *   -X / --request                   HTTP method
 *   -I / --head                      HEAD method
 *   -G / --get                       Force GET (append body as query string)
 *   -H / --header                    Request header; "Name;" form sends empty value
 *   -d / --data / --data-raw / --data-ascii / --data-binary / --data-urlencode
 *   --json                           JSON body (curl 7.82+); sets Content-Type + Accept
 *   -F / --form / --form-string      Multipart form field; value=@file for file parts
 *   -u / --user                      Basic auth (user:pass → Base64, UTF-8)
 *   --oauth2-bearer                  Bearer token
 *   -b / --cookie                    Cookie header
 *   -A / --user-agent                User-Agent header
 *   -e / --referer                   Referer header
 *   -T / --upload-file               PUT file upload
 *   --compressed                     Accept-Encoding: gzip, deflate, br
 *   --url                            URL (alternate form)
 *   -k / -s / -v / -L / -i …        Boolean flags — safely ignored
 *   -o / -w / -m / --proxy …        Value-taking housekeeping flags — skipped
 *
 * Combined short flags (e.g. -sSL, -vkI) are expanded to individual flags.
 * $'...' ANSI-C quoting in the shell is handled in the tokenizer.
 * Multiple -d flags are concatenated with '&' as curl does.
 */
public class CurlParser {

    private static final String BOUNDARY = "----WebKitFormBoundary7MA4YWxkTrZu0gW";

    // Short flags that are purely boolean (take no value). Used by expandCombinedFlags.
    private static final Set<Character> BOOLEAN_SHORT_FLAGS = Set.of(
            's', 'S', 'v', 'i', 'I', 'k', 'L', 'f', 'n', 'N', 'g', 'G', '#'
    );

    public RequestItem parse(String curlCommand) throws IllegalArgumentException {
        if (curlCommand == null || curlCommand.isBlank()) {
            throw new IllegalArgumentException("Empty cURL command");
        }

        // Normalize: collapse whitespace variants, remove line continuations
        String normalized = curlCommand.trim()
                .replaceAll("(?m)\\\\[\\r\\n]+\\s*", " ")  // backslash line continuations
                .replaceAll("[\\r\\n]+", " ")               // bare newlines
                .replaceAll("\\s+", " ");                   // collapse tabs/multiple spaces

        // Strip leading "curl" token (case-insensitive)
        if (normalized.toLowerCase().startsWith("curl ")) {
            normalized = normalized.substring(5).trim();
        } else if (normalized.equalsIgnoreCase("curl")) {
            throw new IllegalArgumentException("cURL command has no arguments");
        }

        List<String> tokens = expandCombinedFlags(tokenize(normalized));

        RequestItem req = new RequestItem("Imported cURL Request");
        req.setSource("curl");

        String explicitMethod = null;
        boolean hasBody      = false;
        boolean forceGet     = false;
        boolean forceHead    = false;
        List<String[]> formParts = new ArrayList<>();

        for (int i = 0; i < tokens.size(); i++) {
            String t = tokens.get(i);

            // Non-flag token → URL
            if (!t.startsWith("-")) {
                applyUrl(t, req);
                continue;
            }

            switch (t) {

                // ── URL ──────────────────────────────────────────────────────────
                case "--url" -> {
                    if (i + 1 < tokens.size()) applyUrl(tokens.get(++i), req);
                }

                // ── Method ───────────────────────────────────────────────────────
                case "-X", "--request" -> {
                    if (i + 1 < tokens.size()) explicitMethod = tokens.get(++i).toUpperCase();
                }
                case "-G", "--get"   -> forceGet  = true;
                case "-I", "--head"  -> forceHead = true;

                // ── Headers ──────────────────────────────────────────────────────
                case "-H", "--header" -> {
                    if (i + 1 < tokens.size()) parseHeader(tokens.get(++i), req);
                }

                // ── Body: -d / --data / --data-ascii  (@ = file reference) ───────
                case "-d", "--data", "--data-ascii" -> {
                    if (i + 1 < tokens.size()) {
                        String val = tokens.get(++i);
                        if (val.startsWith("@")) val = "<file: " + val.substring(1) + ">";
                        appendBody(req, val, "&");
                        req.getHeaders().putIfAbsent("Content-Type", "application/x-www-form-urlencoded");
                        hasBody = true;
                    }
                }

                // ── Body: --data-raw  (@ is literal, not a file reference) ────────
                case "--data-raw" -> {
                    if (i + 1 < tokens.size()) {
                        appendBody(req, tokens.get(++i), "&");
                        req.getHeaders().putIfAbsent("Content-Type", "application/x-www-form-urlencoded");
                        hasBody = true;
                    }
                }

                // ── Body: --data-binary  (infers Content-Type from extension) ─────
                case "--data-binary" -> {
                    if (i + 1 < tokens.size()) {
                        String val = tokens.get(++i);
                        if (val.startsWith("@")) {
                            String file = val.substring(1);
                            req.getHeaders().putIfAbsent("Content-Type", inferContentType(file));
                            val = "<binary file: " + file + ">";
                        } else {
                            req.getHeaders().putIfAbsent("Content-Type", "application/octet-stream");
                        }
                        appendBody(req, val, "");
                        hasBody = true;
                    }
                }

                // ── Body: --data-urlencode  (URL-encodes the value portion) ───────
                case "--data-urlencode" -> {
                    if (i + 1 < tokens.size()) {
                        appendBody(req, urlEncodeData(tokens.get(++i)), "&");
                        req.getHeaders().putIfAbsent("Content-Type", "application/x-www-form-urlencoded");
                        hasBody = true;
                    }
                }

                // ── Body: --json  (curl 7.82+) ────────────────────────────────────
                case "--json" -> {
                    if (i + 1 < tokens.size()) {
                        req.setBody(tokens.get(++i));
                        req.getHeaders().put("Content-Type", "application/json");
                        req.getHeaders().putIfAbsent("Accept", "application/json");
                        hasBody = true;
                    }
                }

                // ── Multipart form ────────────────────────────────────────────────
                case "-F", "--form", "--form-string" -> {
                    if (i + 1 < tokens.size()) {
                        formParts.add(parseFormPart(tokens.get(++i)));
                        hasBody = true;
                    }
                }

                // ── Auth ─────────────────────────────────────────────────────────
                case "-u", "--user" -> {
                    if (i + 1 < tokens.size()) {
                        String creds = tokens.get(++i);
                        req.setAuthType("basic");
                        req.setAuthValue(Base64.getEncoder()
                                .encodeToString(creds.getBytes(StandardCharsets.UTF_8)));
                    }
                }
                case "--oauth2-bearer" -> {
                    if (i + 1 < tokens.size()) {
                        req.setAuthType("bearer");
                        req.setAuthValue(tokens.get(++i));
                    }
                }

                // ── Common headers ────────────────────────────────────────────────
                case "-b", "--cookie" -> {
                    if (i + 1 < tokens.size()) req.getHeaders().put("Cookie",      tokens.get(++i));
                }
                case "-A", "--user-agent" -> {
                    if (i + 1 < tokens.size()) req.getHeaders().put("User-Agent",  tokens.get(++i));
                }
                case "-e", "--referer" -> {
                    if (i + 1 < tokens.size()) req.getHeaders().put("Referer",     tokens.get(++i));
                }
                case "--compressed" -> {
                    req.getHeaders().putIfAbsent("Accept-Encoding", "gzip, deflate, br");
                }

                // ── File upload ───────────────────────────────────────────────────
                case "-T", "--upload-file" -> {
                    if (i + 1 < tokens.size()) {
                        String file = tokens.get(++i);
                        req.setBody("<upload file: " + file + ">");
                        req.getHeaders().putIfAbsent("Content-Type", inferContentType(file));
                        if (explicitMethod == null) explicitMethod = "PUT";
                        hasBody = true;
                    }
                }

                // ── Boolean flags — no value to consume ───────────────────────────
                case "-k", "--insecure",
                     "-L", "--location",
                     "-s", "--silent",
                     "-S", "--show-error",
                     "-v", "--verbose",
                     "-i", "--include",
                     "-f", "--fail",
                     "-n", "--netrc",
                     "-N", "--no-buffer",
                     "--http1.0", "--http1.1", "--http2", "--http2-prior-knowledge", "--http3",
                     "--no-keepalive", "--tcp-nodelay", "--tr-encoding",
                     "--ssl", "--ssl-reqd",
                     "--fail-early", "--fail-with-body",
                     "--path-as-is", "--no-progress-meter",
                     "--progress-bar", "-#",
                     "--digest", "--negotiate",
                     "--globoff", "-g" -> { /* boolean — nothing to consume */ }

                // ── Value-taking housekeeping flags — discard value ───────────────
                case "-o", "--output",
                     "-w", "--write-out",
                     "--max-time", "-m",
                     "--connect-timeout",
                     "--retry", "--retry-delay", "--retry-max-time",
                     "--cacert", "--capath", "--cert", "--key", "--key-type", "--cert-type",
                     "--resolve", "--connect-to",
                     "-x", "--proxy", "--proxy-user",
                     "--limit-rate", "--max-filesize",
                     "--interface", "--local-port",
                     "--dns-servers", "--dns-interface",
                     "--proxy-header", "--noproxy",
                     "--ciphers", "--tls-max",
                     "--tlsv1", "--tlsv1.0", "--tlsv1.1", "--tlsv1.2", "--tlsv1.3",
                     "--keepalive-time",
                     "-C", "--continue-at",
                     "-r", "--range",
                     "--pinnedpubkey", "--pubkey",
                     "-Y", "--speed-limit", "-y", "--speed-time",
                     "--stderr", "--trace", "--trace-ascii",
                     "--dump-header", "-D" -> {
                    if (i + 1 < tokens.size()) i++;  // unconditionally consume the value
                }

                default -> {
                    if (t.startsWith("-X") && t.length() > 2) {
                        // compact form: -XPOST
                        explicitMethod = t.substring(2).toUpperCase();
                    } else if (t.startsWith("-H") && t.length() > 2) {
                        // compact form: -H"Key: val"
                        parseHeader(t.substring(2), req);
                    } else if (t.startsWith("--no-")) {
                        // generic --no-X boolean negation, nothing to consume
                    }
                    // else: unknown flag, skip
                }
            }
        }

        // Apply multipart body if any -F flags were seen
        if (!formParts.isEmpty()) {
            req.setBody(buildMultipartBody(formParts));
            req.getHeaders().put("Content-Type", "multipart/form-data; boundary=" + BOUNDARY);
        }

        // Resolve method: -X wins over -I/-G; body implies POST
        if (explicitMethod != null) {
            req.setMethod(explicitMethod);
        } else if (forceHead) {
            req.setMethod("HEAD");
        } else if (forceGet) {
            req.setMethod("GET");
        } else if (hasBody) {
            req.setMethod("POST");
        } else {
            req.setMethod("GET");
        }

        // Build display name from last non-empty path segment (strip query string)
        String labelPath = req.getPath().contains("?")
                ? req.getPath().substring(0, req.getPath().indexOf('?'))
                : req.getPath();
        if (!labelPath.equals("/")) {
            String[] parts = labelPath.split("/");
            String last = "";
            for (int j = parts.length - 1; j >= 0; j--) {
                if (!parts[j].isEmpty()) { last = parts[j]; break; }
            }
            req.setName(req.getMethod() + " /" + (last.isEmpty() ? labelPath : last));
        } else {
            req.setName(req.getMethod() + " " + req.getHost());
        }

        return req;
    }

    // ─── Body helpers ─────────────────────────────────────────────────────────

    /** Appends value to the existing body, joined by separator (e.g. "&" or ""). */
    private void appendBody(RequestItem req, String value, String separator) {
        String existing = req.getBody();
        req.setBody(existing.isEmpty() ? value : existing + separator + value);
    }

    // ─── Multipart ────────────────────────────────────────────────────────────

    /** Splits "name=value" or "name=@file" into a two-element array. */
    private String[] parseFormPart(String raw) {
        int eq = raw.indexOf('=');
        if (eq == -1) return new String[]{raw, ""};
        return new String[]{raw.substring(0, eq), raw.substring(eq + 1)};
    }

    private String buildMultipartBody(List<String[]> parts) {
        StringBuilder sb = new StringBuilder();
        for (String[] part : parts) {
            String name  = part[0];
            String value = part[1];
            sb.append("--").append(BOUNDARY).append("\r\n");
            if (value.startsWith("@")) {
                String file     = value.substring(1);
                String basename = file.contains("/")  ? file.substring(file.lastIndexOf('/') + 1)
                                : file.contains("\\") ? file.substring(file.lastIndexOf('\\') + 1)
                                : file;
                sb.append("Content-Disposition: form-data; name=\"").append(name)
                  .append("\"; filename=\"").append(basename).append("\"\r\n");
                sb.append("Content-Type: ").append(inferContentType(file)).append("\r\n\r\n");
                sb.append("<file content: ").append(file).append(">\r\n");
            } else {
                sb.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n");
                sb.append(value).append("\r\n");
            }
        }
        sb.append("--").append(BOUNDARY).append("--");
        return sb.toString();
    }

    // ─── --data-urlencode ─────────────────────────────────────────────────────

    /**
     * Handles all curl --data-urlencode formats:
     *   content           → URL-encode the whole string
     *   =content          → URL-encode content (no name)
     *   name=content      → name= + URL-encoded content
     *   @file / name@file → file reference placeholder
     */
    private String urlEncodeData(String raw) {
        if (raw.startsWith("@")) return "<file: " + raw.substring(1) + ">";
        int at = raw.indexOf('@');
        if (at > 0) return raw.substring(0, at) + "=<file: " + raw.substring(at + 1) + ">";
        // Strip leading '=' if present (pure content form)
        if (raw.startsWith("=")) raw = raw.substring(1);
        int eq = raw.indexOf('=');
        if (eq <= 0) return URLEncoder.encode(raw, StandardCharsets.UTF_8);
        String name    = raw.substring(0, eq);
        String content = raw.substring(eq + 1);
        return name + "=" + URLEncoder.encode(content, StandardCharsets.UTF_8);
    }

    // ─── Content-Type inference ───────────────────────────────────────────────

    private String inferContentType(String filename) {
        String lower = filename.toLowerCase();
        if (lower.endsWith(".json"))              return "application/json";
        if (lower.endsWith(".xml"))               return "application/xml";
        if (lower.endsWith(".txt"))               return "text/plain";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".pdf"))               return "application/pdf";
        if (lower.endsWith(".zip"))               return "application/zip";
        if (lower.endsWith(".png"))               return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }

    // ─── Combined short-flag expansion ────────────────────────────────────────

    /**
     * Expands combined boolean short flags: -sSL → -s -S -L.
     * Only expands when every character in the cluster is a known boolean flag.
     * Preserves compact value forms like -XPOST and -H"..." as-is.
     */
    private List<String> expandCombinedFlags(List<String> tokens) {
        List<String> result = new ArrayList<>();
        for (String token : tokens) {
            if (token.startsWith("-") && !token.startsWith("--") && token.length() > 2
                    && !token.startsWith("-X") && !token.startsWith("-H")) {
                boolean allBoolean = true;
                for (int j = 1; j < token.length(); j++) {
                    if (!BOOLEAN_SHORT_FLAGS.contains(token.charAt(j))) {
                        allBoolean = false;
                        break;
                    }
                }
                if (allBoolean) {
                    for (int j = 1; j < token.length(); j++) result.add("-" + token.charAt(j));
                    continue;
                }
            }
            result.add(token);
        }
        return result;
    }

    // ─── URL parsing ──────────────────────────────────────────────────────────

    /**
     * Splits a URL token into protocol / host / port / path on the RequestItem.
     *
     * A strict {@link URI} parse is attempted first (it handles ports, IPv6, and
     * query strings precisely). If that fails — which it does for any token with a
     * space in the authority or a {{variable}} host (both illegal URI characters) —
     * we fall back to a tolerant manual split instead of dumping the whole raw
     * string into the host. The old catch-all {@code req.setHost(raw)} caused the
     * "https://https:// /path" corruption: an unparseable authority put the scheme
     * and path into the host, and getFullUrl() then prepended the scheme again.
     */
    private void applyUrl(String raw, RequestItem req) {
        if (raw == null) return;
        raw = raw.trim();
        if (raw.isEmpty()) return;

        // Separate an explicit scheme ("https://…") from the remainder.
        String scheme = null;
        String rest   = raw;
        int schemeIdx = raw.indexOf("://");
        if (schemeIdx >= 0) {
            scheme = raw.substring(0, schemeIdx).trim();
            rest   = raw.substring(schemeIdx + 3);
        }

        // Preferred path: a clean URI parse with a real host.
        if (scheme != null) {
            try {
                URI uri = URI.create(scheme + "://" + rest);
                if (uri.getHost() != null && !uri.getHost().isEmpty()) {
                    req.setProtocol(scheme);
                    req.setHost(uri.getHost());
                    int port = uri.getPort();
                    req.setPort(port == -1 ? ("https".equalsIgnoreCase(scheme) ? 443 : 80) : port);
                    String path  = uri.getRawPath();
                    String query = uri.getRawQuery();
                    req.setPath((path == null || path.isEmpty()) ? "/" : path + (query != null ? "?" + query : ""));
                    return;
                }
            } catch (Exception ignored) {
                // fall through to the tolerant manual split below
            }
        }

        // Tolerant fallback: never let the scheme/path leak into the host.
        if (scheme == null) scheme = "https";
        rest = rest.stripLeading();                 // " /path" (blank host) → "/path"

        String authority;
        String path;
        if (rest.startsWith("/")) {                 // authority omitted — path only
            authority = "";
            path      = rest;
        } else {
            int slash = rest.indexOf('/');
            authority = slash >= 0 ? rest.substring(0, slash) : rest;
            path      = slash >= 0 ? rest.substring(slash)    : "/";
        }
        authority = authority.trim();

        String host = authority;
        int    port = "http".equalsIgnoreCase(scheme) ? 80 : 443;
        int colon = authority.lastIndexOf(':');
        if (colon >= 0) {
            try {
                port = Integer.parseInt(authority.substring(colon + 1).trim());
                host = authority.substring(0, colon);
            } catch (NumberFormatException ignored) { /* keep full authority as host */ }
        }

        req.setProtocol(scheme);
        req.setHost(host);                          // may be "" — surfaced for the user to fill in
        req.setPort(port);
        req.setPath(path.isEmpty() ? "/" : path);
    }

    // ─── Header parsing ───────────────────────────────────────────────────────

    private void parseHeader(String raw, RequestItem req) {
        // curl "Name;" form — send the header with an empty value
        if (!raw.contains(":")) {
            if (raw.endsWith(";")) req.addHeader(raw.substring(0, raw.length() - 1).trim(), "");
            return;
        }
        int    colon = raw.indexOf(':');
        String key   = raw.substring(0, colon).trim();
        String value = raw.substring(colon + 1).trim();

        if ("authorization".equalsIgnoreCase(key)) {
            if (value.toLowerCase().startsWith("bearer ")) {
                req.setAuthType("bearer");
                req.setAuthValue(value.substring(7).trim());
            } else if (value.toLowerCase().startsWith("basic ")) {
                req.setAuthType("basic");
                req.setAuthValue(value.substring(6).trim());
            }
        }
        req.addHeader(key, value);
    }

    // ─── Tokenizer ────────────────────────────────────────────────────────────

    /**
     * Shell-like tokenizer supporting:
     *   - Single quotes (literal content)
     *   - Double quotes (backslash escapes for " \ $ ` n t)
     *   - $'...' ANSI-C quoting (\n \t \r \0 \\ \' \e and more)
     *   - Whitespace as delimiter
     */
    private List<String> tokenize(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (inSingle) {
                if (c == '\'') inSingle = false;
                else current.append(c);

            } else if (inDouble) {
                if (c == '\\' && i + 1 < input.length()) {
                    char next = input.charAt(i + 1);
                    switch (next) {
                        case '"', '\\', '$', '`' -> { current.append(next); i++; }
                        case 'n' -> { current.append('\n'); i++; }
                        case 't' -> { current.append('\t'); i++; }
                        default  -> current.append(c);
                    }
                } else if (c == '"') {
                    inDouble = false;
                } else {
                    current.append(c);
                }

            } else {
                if (c == '\'') {
                    // $'...' ANSI-C quoting: last char buffered was '$'
                    if (!current.isEmpty() && current.charAt(current.length() - 1) == '$') {
                        current.deleteCharAt(current.length() - 1);
                        i = consumeAnsiQuoted(input, i + 1, current);
                    } else {
                        inSingle = true;
                    }
                } else if (c == '"') {
                    inDouble = true;
                } else if (Character.isWhitespace(c)) {
                    if (!current.isEmpty()) {
                        tokens.add(current.toString());
                        current = new StringBuilder();
                    }
                } else {
                    current.append(c);
                }
            }
        }

        if (!current.isEmpty()) tokens.add(current.toString());
        return tokens;
    }

    /**
     * Reads an ANSI-C quoted string starting just after the opening "'".
     * Handles \n \t \r \0 \a \b \e \\ \' and falls back to literal for others.
     *
     * @param input  full input string
     * @param start  index of the first character inside the quotes
     * @param out    buffer to append decoded characters into
     * @return       index of the closing "'" (outer loop will advance past it)
     */
    private int consumeAnsiQuoted(String input, int start, StringBuilder out) {
        int i = start;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == '\'') return i;
            if (c == '\\' && i + 1 < input.length()) {
                char next = input.charAt(i + 1);
                switch (next) {
                    case '\'' -> { out.append('\'');   i += 2; continue; }
                    case '\\' -> { out.append('\\');   i += 2; continue; }
                    case 'n'  -> { out.append('\n');   i += 2; continue; }
                    case 't'  -> { out.append('\t');   i += 2; continue; }
                    case 'r'  -> { out.append('\r');   i += 2; continue; }
                    case '0'  -> { out.append('\0');   i += 2; continue; }
                    case 'a'  -> { out.append('\007'); i += 2; continue; }
                    case 'b'  -> { out.append('\b');   i += 2; continue; }
                    case 'e', 'E' -> { out.append('\033'); i += 2; continue; }
                    default   -> { out.append(c); i++; continue; }
                }
            }
            out.append(c);
            i++;
        }
        return i; // unterminated quote — return end of string
    }
}
