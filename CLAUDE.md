# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Postman2Burp is a Burp Suite Java extension that imports API specifications (Postman collections, cURL commands, OpenAPI v3) into Burp's native tools (Repeater, Intruder, Scanner). It is loaded as a fat JAR into Burp Suite's extension system.

## Build

```bash
mvn clean package -DskipTests
```

Output: `target/postmantoburp-1.2.1.jar` — a fat JAR bundling all dependencies via Maven Shade Plugin.

The full build/branch/release workflow (including how to cut a `v*` release) lives in [CONTRIBUTING.md](CONTRIBUTING.md). Bump the `<version>` in `pom.xml` when releasing; the JAR is named from it (`postmantoburp-<version>.jar`), but the release asset is always copied to `Postman2Burp.jar` via a wildcard, so a filename/version mismatch never breaks the release.

Requires JDK 17+ and Maven. There is no `mvnw` wrapper in this project.

**If Maven is not in PATH**, verify compilation only with javac (dependencies are in `~/.m2`):

```powershell
$m2 = "$env:USERPROFILE\.m2\repository"
$cp = "$m2\com\fasterxml\jackson\core\jackson-databind\2.15.2\jackson-databind-2.15.2.jar;" +
      "$m2\com\fasterxml\jackson\core\jackson-core\2.15.2\jackson-core-2.15.2.jar;" +
      "$m2\com\fasterxml\jackson\core\jackson-annotations\2.15.2\jackson-annotations-2.15.2.jar;" +
      "$m2\com\fasterxml\jackson\dataformat\jackson-dataformat-yaml\2.15.2\jackson-dataformat-yaml-2.15.2.jar;" +
      "$m2\org\yaml\snakeyaml\2.0\snakeyaml-2.0.jar;" +
      "$m2\net\portswigger\burp\extensions\montoya-api\2024.7\montoya-api-2024.7.jar"
javac --release 17 -cp $cp -d target\classes-check (Get-ChildItem -Recurse src\main\java -Filter *.java).FullName
```

All five transitive Jackson jars (databind, core, annotations, dataformat-yaml, snakeyaml) must be on the classpath or `OpenApiParser`/`EnvironmentManager` fail to compile with "cannot access" errors.

The full JAR is built by GitHub Actions on every push; the release JAR is attached when a `v*` tag is pushed.

## Architecture

### Entry Point
[Postmantoburp.java](src/main/java/com/burpext/postmantoburp/Postmantoburp.java) — implements `BurpExtension`, registers the "Postman2Burp" tab in Burp Suite, initializes `EnvironmentManager` and `MainPanel`.

### Models (`model/`)
- `RequestItem` — unified HTTP request model (method, protocol, host, port, path, headers, body, authType/authValue, source). All parsers produce this. All send paths consume it.
- `CollectionNode` — extends `DefaultMutableTreeNode`; holds either a folder name or a leaf `RequestItem`.
- `Environment` — named container for key→value variable pairs.

### Parsers (`logic/`)
- **`PostmanParser`** — Postman Collection v2/v2.1 JSON. Recursively builds tree from nested `item` arrays. Handles all body modes: raw, urlencoded, formdata, graphql. Auto-registers `{{placeholders}}` and `{pathParams}` as empty env entries on import.
- **`CurlParser`** — Shell-like tokenizer + flag parser. Expands combined short flags (`-sSL` → `-s -S -L`). Supports: all data body modes (`-d`, `--data-raw`, `--data-binary`, `--data-urlencode`, `--json`), multipart (`-F`/`--form`), auth (`-u`, `--oauth2-bearer`, `-H Authorization:`), `$'...'` ANSI-C quoting, `-I`/`--head`, `-T`/`--upload-file`, `-e`/`--referer`, ~50 boolean and value-taking flags classified correctly.
- **`OpenApiParser`** — OpenAPI v3 JSON/YAML from file or URL. Groups endpoints by first path segment. Generates skeleton JSON request bodies from schemas when no examples exist.
- **`CurlExporter`** — the inverse of `CurlParser`: renders a `RequestItem` back into a runnable cURL command. `Flavor.BASH` (single-quoted, multi-line with `\`) and `Flavor.CMD` (double-quoted, single line) handle shell-correct quoting. Emits Authorization once (skips the auth-type/value if an Authorization header is already present, mirroring `buildHttpRequest`). Used by the inspector's "Copy ▾" button and the tree's "Copy as cURL" menu item.
- **`EnvironmentManager`** — holds the live variable map. Resolves `{{varName}}` and `{varName}` patterns. Auto-registers unknown placeholders encountered during parsing as empty strings.

### UI (`ui/`)
- **`MainPanel`** — 30/70 split: tree panel left, inspector right. Toolbar: Import dropdown, Environments, Clear All.
- **`CollectionTreePanel`** — JTree with colored HTTP method badges. Right-click context menu dispatches single request or entire folder to Repeater/Intruder/Scanner.
- **`RequestInspectorPanel`** — editable method combo + URL bar + 3 tabs (Headers table, Body, Auth form). All fields are editable; `syncFromUi()` writes them back into the `RequestItem` before sending and when navigating to another request. The method combo is **editable** (type uncommon verbs); read the live verb via `currentMethod()` (the editor text, not the stale combo selection), and color it via `colorMethodEditor()`/`MethodCellRenderer`. The Body tab auto-pretty-prints JSON on display (`prettyJson`, falls back to raw for non-JSON) and has Format/Minify buttons. The Headers table uses `StripeRenderer` for theme-aware row striping. "Copy ▾" / tree "Copy as cURL" call `CurlExporter`. Send buttons dispatch to Burp tools. `buildHttpRequest()` is the single place where env variables are resolved and the raw HTTP/1.1 byte string is assembled.
- **`ImportDialog`** — 3-tab modal: Postman file picker, cURL textarea, OpenAPI file/URL. Shows per-method import summary popup on success and logs to Burp Output tab.
- **`EnvironmentManagerPanel`** — non-modal table dialog for editing variables live; supports importing Postman `.postman_environment.json` files.

## Key Design Decisions

- **Variable resolution is deferred to send-time**: parsers register unknown placeholders as empty strings so imports never fail. `EnvironmentManager.resolve()` is called in `RequestInspectorPanel.buildHttpRequest()` only when a request is dispatched to a Burp tool.
- **Authorization deduplication**: if an `Authorization` header already exists in `RequestItem.headers`, the auth-injection block in `buildHttpRequest()` is skipped to prevent duplicate headers.
- **Content-Length uses UTF-8**: body bytes are measured with `getBytes(StandardCharsets.UTF_8)` in `buildHttpRequest()` to handle non-ASCII bodies correctly.
- **Fat JAR**: Both `montoya-api` and Jackson are bundled by Maven Shade into the output JAR. `dependency-reduced-pom.xml` in the root is auto-generated by Maven Shade and should not be edited.
- **CurlParser flag classification**: boolean flags (no value) and value-taking housekeeping flags (skip value) are in separate `switch` cases. When adding a new flag, it must go into exactly one of those cases, or the main parsing block. Never mix them — the original bug was `-s`/`-v`/`-i` being grouped with `-o`/`-w` and silently consuming the URL.
- **Multipart body generation**: `CurlParser` assembles a real MIME multipart body string with a fixed boundary (`----WebKitFormBoundary7MA4YWxkTrZu0gW`) so the request is immediately usable in Burp Repeater without further editing.
- **Double-protocol URL fix**: `buildHttpRequest()` strips a duplicated scheme prefix (e.g. `https://https://…`) that occurs when a `{{baseUrl}}` variable already contains the protocol.
- **`CurlParser.applyUrl` must never dump the raw token into `host`**: a strict `URI` parse is tried first, but it throws on any authority containing a space or a `{{variable}}`. On failure it falls back to a tolerant manual scheme/host/path split. The original bug was a catch-all `req.setHost(raw)` that put the whole `scheme://…/path` string into `host`; `getFullUrl()` then re-prepended the scheme, producing the corrupted `https://https:// /path`. An unparseable authority must yield an **empty host** (surfaced for the user to fill) or the bare `{{variable}}` host — never the full URL.
- **Placeholder registration vs. resolution**: `EnvironmentManager.registerPlaceholders()` auto-registers both `{{var}}` and `{var}` (path-style) placeholders as empty-string keys. However, `resolve()` only substitutes `{{var}}` at send-time; raw `{var}` tokens in paths are not substituted — they must be set as a `{{var}}`-keyed environment entry to be replaced.
- **Scanner sends a global audit, not a targeted request scan**: The Scanner path in `RequestInspectorPanel.sendRequest()` adds the target URL to Burp scope (if not already there) and then fires `LEGACY_ACTIVE_AUDIT_CHECKS` as a broad audit, not a per-request scan.
- **Editable inspector syncs UI → model**: `RequestInspectorPanel.syncFromUi()` is the inverse of `populate()` — it reads the editable widgets back into `currentRequest`. It runs at the top of `populate()` (to persist edits before switching requests) and in `sendActive()` (before building). `applyUrl()` re-splits the edited URL string into protocol/host/port/path **without** strict URI parsing so `{{variables}}` survive; the double-protocol fix in `buildHttpRequest()` cleans up the resolved result. Edits are not synced on plain focus-loss, so always go through `populate`/`sendActive`.

## CI/CD

[.github/workflows/build.yml](.github/workflows/build.yml) runs `mvn clean package -DskipTests` on every push/PR. When a `v*` tag is pushed, the release job creates a GitHub Release and attaches `dist/Postman2Burp.jar` as the downloadable asset.
