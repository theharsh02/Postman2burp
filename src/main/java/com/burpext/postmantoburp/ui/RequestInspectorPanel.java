package com.burpext.postmantoburp.ui;

import com.burpext.postmantoburp.logic.CurlExporter;
import com.burpext.postmantoburp.logic.EnvironmentManager;
import com.burpext.postmantoburp.model.RequestItem;
import burp.api.montoya.MontoyaApi;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.scanner.AuditConfiguration;
import burp.api.montoya.scanner.BuiltInAuditConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Right panel — shows the selected request across 3 tabs (Headers · Body · Auth)
 * and dispatches it to Burp tools.
 *
 * Every field (method, URL, headers, body, auth) is editable. Edits are written
 * back into the underlying {@link RequestItem} by {@link #syncFromUi()} — both
 * when a request is sent and when the user navigates to another request — so the
 * tweaks survive and are what Burp actually receives.
 */
public class RequestInspectorPanel extends JPanel {

    private final MontoyaApi api;
    private final EnvironmentManager envManager;

    // ─── Shared styling ───────────────────────────────────────────────────────
    private static final Font  MONO       = new Font("Monospaced", Font.PLAIN, 12);
    private static final Font  MONO_BOLD  = new Font("Monospaced", Font.BOLD, 12);
    private static final Font  SANS       = new Font("SansSerif",  Font.PLAIN, 12);
    private static final int   PAD        = 8;

    private static final String[] METHODS =
            {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"};
    private static final String[] AUTH_TYPES = {"none", "bearer", "basic"};

    private static final ObjectMapper JSON = new ObjectMapper();

    // ─── URL bar ─────────────────────────────────────────────────────────────
    private final JComboBox<String> methodCombo = new JComboBox<>(METHODS);
    private final JTextField        urlField    = new JTextField();

    // ─── Headers tab ─────────────────────────────────────────────────────────
    private final DefaultTableModel headersModel =
            new DefaultTableModel(new String[]{"Header", "Value"}, 0);
    private final JTable headersTable = new JTable(headersModel);

    // ─── Body tab ────────────────────────────────────────────────────────────
    private final JTextArea bodyArea = new JTextArea();

    // ─── Auth tab ────────────────────────────────────────────────────────────
    private final JComboBox<String> authTypeCombo  = new JComboBox<>(AUTH_TYPES);
    private final JTextField        authValueField = new JTextField();
    private final JLabel            authHint       = new JLabel();
    private final JTextArea         authPreview    = new JTextArea();

    // ─── Status ──────────────────────────────────────────────────────────────
    private final JLabel statusLabel = new JLabel(" ");

    private RequestItem currentRequest;

    // ─── HTTP method colors ───────────────────────────────────────────────────
    private static final Map<String, Color> METHOD_COLORS = Map.of(
            "GET",     new Color(97,  175, 254),
            "POST",    new Color(73,  204, 144),
            "PUT",     new Color(252, 161, 48),
            "DELETE",  new Color(249, 62,  62),
            "PATCH",   new Color(80,  227, 194),
            "HEAD",    new Color(144, 18,  254),
            "OPTIONS", new Color(144, 18,  254)
    );

    public RequestInspectorPanel(MontoyaApi api, EnvironmentManager envManager) {
        this.api = api;
        this.envManager = envManager;
        setLayout(new BorderLayout(0, 0));
        setBorder(new EmptyBorder(0, 0, 0, 0));
        add(buildUrlBar(),    BorderLayout.NORTH);
        add(buildTabPane(),   BorderLayout.CENTER);
        add(buildActionBar(), BorderLayout.SOUTH);
        showEmpty();
    }

    // ─── Sub-panels ──────────────────────────────────────────────────────────

    private JPanel buildUrlBar() {
        JPanel bar = new JPanel(new BorderLayout(6, 0));
        bar.setBorder(new EmptyBorder(PAD, 10, PAD, 10));

        methodCombo.setFont(MONO_BOLD);
        methodCombo.setEditable(true);                       // type uncommon verbs (PROPFIND, …)
        methodCombo.setPreferredSize(new Dimension(120, 28));
        methodCombo.setRenderer(new MethodCellRenderer());   // colors the popup rows
        Component methodEditor = methodCombo.getEditor().getEditorComponent();
        if (methodEditor instanceof JTextField mtf) mtf.setFont(MONO_BOLD);
        methodCombo.addActionListener(e -> colorMethodEditor());
        if (methodEditor instanceof JTextField mtf) {
            mtf.getDocument().addDocumentListener(simpleListener(this::colorMethodEditor));
        }

        urlField.setFont(new Font("Monospaced", Font.PLAIN, 13));
        urlField.setToolTipText("Editable — supports {{variables}} resolved at send-time");
        urlField.setMargin(new Insets(4, 6, 4, 6));

        bar.add(methodCombo, BorderLayout.WEST);
        bar.add(urlField,    BorderLayout.CENTER);
        return bar;
    }

    private JTabbedPane buildTabPane() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(SANS);
        tabs.addTab("Headers", buildHeadersTab());
        tabs.addTab("Body",    buildBodyTab());
        tabs.addTab("Auth",    buildAuthTab());
        return tabs;
    }

    /** Headers — an editable key/value table with Add / Remove controls. */
    private JPanel buildHeadersTab() {
        JPanel panel = tabPanel();

        headersTable.setFont(MONO);
        headersTable.setRowHeight(24);
        headersTable.getTableHeader().setFont(SANS);
        headersTable.getTableHeader().setReorderingAllowed(false);
        headersTable.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);  // drag-resizable columns
        headersTable.setShowGrid(false);
        headersTable.getColumnModel().getColumn(0).setPreferredWidth(220);
        headersTable.getColumnModel().getColumn(1).setPreferredWidth(420);
        headersTable.setDefaultRenderer(Object.class, new StripeRenderer());
        headersTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        panel.add(new JScrollPane(headersTable), BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        JButton add    = miniButton("＋ Add",    "Add a header row");
        JButton remove = miniButton("－ Remove", "Delete the selected header");
        add.addActionListener(e -> {
            headersModel.addRow(new Object[]{"", ""});
            int last = headersModel.getRowCount() - 1;
            headersTable.editCellAt(last, 0);
            headersTable.changeSelection(last, 0, false, false);
            headersTable.requestFocusInWindow();
        });
        remove.addActionListener(e -> {
            stopHeaderEdit();
            int row = headersTable.getSelectedRow();
            if (row >= 0) headersModel.removeRow(row);
        });
        actions.add(add);
        actions.add(remove);
        panel.add(actions, BorderLayout.SOUTH);
        return panel;
    }

    /** Body — an editable monospace area with JSON format/minify helpers. */
    private JPanel buildBodyTab() {
        JPanel panel = tabPanel();
        bodyArea.setFont(MONO);
        bodyArea.setLineWrap(true);
        bodyArea.setWrapStyleWord(false);
        bodyArea.setTabSize(2);
        panel.add(new JScrollPane(bodyArea), BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        JButton format = miniButton("{ }  Format", "Pretty-print the JSON body");
        JButton minify = miniButton("Minify",       "Collapse the JSON body to one line");
        format.addActionListener(e -> bodyArea.setText(prettyJson(bodyArea.getText())));
        minify.addActionListener(e -> bodyArea.setText(minifyJson(bodyArea.getText())));
        actions.add(format);
        actions.add(minify);
        panel.add(actions, BorderLayout.SOUTH);
        return panel;
    }

    /** Auth — a compact form plus a live preview of the header that will be sent. */
    private JPanel buildAuthTab() {
        JPanel panel = tabPanel();

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);
        c.anchor = GridBagConstraints.WEST;

        authTypeCombo.setFont(SANS);
        authValueField.setFont(MONO);
        authValueField.setMargin(new Insets(3, 6, 3, 6));
        authHint.setFont(new Font("SansSerif", Font.ITALIC, 11));
        authHint.setForeground(dimColor());

        c.gridx = 0; c.gridy = 0;
        form.add(label("Type"), c);
        c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        form.add(authTypeCombo, c);

        c.gridx = 0; c.gridy = 1; c.fill = GridBagConstraints.NONE; c.weightx = 0;
        form.add(label("Value"), c);
        c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        form.add(authValueField, c);

        c.gridx = 1; c.gridy = 2;
        form.add(authHint, c);

        panel.add(form, BorderLayout.NORTH);

        authPreview.setFont(MONO);
        authPreview.setEditable(false);
        authPreview.setLineWrap(true);
        // No hardcoded background — follow the active Look & Feel (Burp's dark theme).
        authPreview.setOpaque(false);
        authPreview.setBorder(BorderFactory.createTitledBorder("Will be sent as"));
        panel.add(authPreview, BorderLayout.CENTER);

        authTypeCombo.addActionListener(e -> updateAuthUi());
        authValueField.getDocument().addDocumentListener(simpleListener(this::updateAuthPreview));
        return panel;
    }

    private JPanel buildActionBar() {
        JPanel outer = new JPanel(new BorderLayout());
        outer.setBorder(new EmptyBorder(4, 0, 4, 0));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        JButton toRepeater = styledButton("▶  Send to Repeater", new Color(73,  204, 144));
        JButton toIntruder = styledButton("⚡  Send to Intruder", new Color(252, 161, 48));
        JButton toScanner  = styledButton("🔍  Active Scan",      new Color(97,  175, 254));
        JButton copyBtn    = styledButton("⧉  Copy ▾",           null);
        toRepeater.addActionListener(e -> sendActive(BurpTool.REPEATER));
        toIntruder.addActionListener(e -> sendActive(BurpTool.INTRUDER));
        toScanner .addActionListener(e -> sendActive(BurpTool.SCANNER));
        copyBtn.addActionListener(e -> showCopyMenu(copyBtn));
        buttons.add(toRepeater);
        buttons.add(toIntruder);
        buttons.add(toScanner);
        buttons.add(copyBtn);

        statusLabel.setFont(new Font("SansSerif", Font.ITALIC, 11));
        statusLabel.setForeground(dimColor());
        statusLabel.setBorder(new EmptyBorder(0, 10, 0, 0));

        outer.add(buttons, BorderLayout.WEST);
        outer.add(statusLabel, BorderLayout.CENTER);
        return outer;
    }

    // ─── Populate ─────────────────────────────────────────────────────────────

    /** Called by CollectionTreePanel when the user clicks a request node. */
    public void populate(RequestItem item) {
        // Persist any edits made to the previously shown request before switching.
        syncFromUi();
        this.currentRequest = item;

        // Method (add uncommon verbs to the list so they remain selectable)
        String method = item.getMethod();
        if (!comboContains(methodCombo, method)) methodCombo.addItem(method);
        methodCombo.setSelectedItem(method);
        colorMethodEditor();

        urlField.setText(item.getFullUrl());
        urlField.setCaretPosition(0);

        // Headers
        headersModel.setRowCount(0);
        for (Map.Entry<String, String> h : item.getHeaders().entrySet()) {
            headersModel.addRow(new Object[]{h.getKey(), h.getValue()});
        }

        // Body — auto pretty-print JSON so imported one-line bodies are readable
        bodyArea.setText(prettyJson(item.getBody()));
        bodyArea.setCaretPosition(0);

        // Auth
        String authType = item.getAuthType() != null ? item.getAuthType().toLowerCase() : "none";
        if (!comboContains(authTypeCombo, authType)) authType = "none";
        authTypeCombo.setSelectedItem(authType);
        authValueField.setText(item.getAuthValue());
        updateAuthUi();

        setFieldsEnabled(true);
        statusLabel.setText(" ");
    }

    private void showEmpty() {
        currentRequest = null;
        methodCombo.setSelectedItem("GET");
        colorMethodEditor();
        urlField.setText("");
        headersModel.setRowCount(0);
        bodyArea.setText("");
        authTypeCombo.setSelectedItem("none");
        authValueField.setText("");
        updateAuthUi();
        statusLabel.setText("Select a request from the collection tree.");
        setFieldsEnabled(false);
    }

    private void setFieldsEnabled(boolean on) {
        methodCombo.setEnabled(on);
        urlField.setEnabled(on);
        headersTable.setEnabled(on);
        bodyArea.setEnabled(on);
        authTypeCombo.setEnabled(on);
        authValueField.setEnabled(on && !"none".equals(authTypeCombo.getSelectedItem()));
    }

    // ─── UI → model sync ───────────────────────────────────────────────────────

    /** Writes the current editable field values back into {@link #currentRequest}. */
    private void syncFromUi() {
        if (currentRequest == null) return;
        stopHeaderEdit();

        currentRequest.setMethod(currentMethod());
        applyUrl(urlField.getText().trim());

        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        for (int r = 0; r < headersModel.getRowCount(); r++) {
            Object k = headersModel.getValueAt(r, 0);
            Object v = headersModel.getValueAt(r, 1);
            String key = k == null ? "" : k.toString().trim();
            if (!key.isEmpty()) headers.put(key, v == null ? "" : v.toString());
        }
        currentRequest.setHeaders(headers);

        currentRequest.setBody(bodyArea.getText());
        currentRequest.setAuthType(String.valueOf(authTypeCombo.getSelectedItem()));
        currentRequest.setAuthValue(authValueField.getText());
    }

    /**
     * Splits an edited URL string back into protocol / host / port / path on the
     * RequestItem. Intentionally tolerant of {{variables}} (which would break a
     * strict URI parse) — the double-protocol fix in buildHttpRequest() cleans up
     * the rest at send-time.
     */
    private void applyUrl(String url) {
        if (url.isEmpty()) return;
        String scheme = "https";
        String rest   = url;
        int schemeIdx = url.indexOf("://");
        if (schemeIdx >= 0) {
            scheme = url.substring(0, schemeIdx);
            rest   = url.substring(schemeIdx + 3);
        }
        int slash = rest.indexOf('/');
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        String path      = slash >= 0 ? rest.substring(slash)    : "/";

        String host = authority;
        int    port = "http".equalsIgnoreCase(scheme) ? 80 : 443;
        int colon = authority.lastIndexOf(':');
        if (colon >= 0) {
            try {
                port = Integer.parseInt(authority.substring(colon + 1).trim());
                host = authority.substring(0, colon);
            } catch (NumberFormatException ignored) { /* keep authority as host */ }
        }

        currentRequest.setProtocol(scheme);
        currentRequest.setHost(host);
        currentRequest.setPort(port);
        currentRequest.setPath(path);
    }

    // ─── Auth helpers ──────────────────────────────────────────────────────────

    private void updateAuthUi() {
        String type = String.valueOf(authTypeCombo.getSelectedItem());
        boolean none = "none".equals(type);
        authValueField.setEnabled(!none);
        switch (type) {
            case "bearer" -> authHint.setText("Token only — \"Bearer \" is added automatically.");
            case "basic"  -> authHint.setText("Base64 of user:pass — \"Basic \" is added automatically.");
            default        -> authHint.setText("No Authorization header will be sent.");
        }
        updateAuthPreview();
    }

    private void updateAuthPreview() {
        String type = String.valueOf(authTypeCombo.getSelectedItem());
        String val  = authValueField.getText().trim();
        switch (type) {
            case "bearer" -> authPreview.setText(val.isEmpty() ? "Authorization: Bearer …" : "Authorization: Bearer " + val);
            case "basic"  -> authPreview.setText(val.isEmpty() ? "Authorization: Basic …"  : "Authorization: Basic " + val);
            default        -> authPreview.setText("(none)");
        }
        authPreview.setCaretPosition(0);
    }

    // ─── Send actions ─────────────────────────────────────────────────────────

    public void sendActive(BurpTool tool) {
        if (currentRequest == null) {
            statusLabel.setText("Select a request first.");
            return;
        }
        syncFromUi();
        sendRequest(currentRequest, tool);
    }

    public void sendRequest(RequestItem item, BurpTool tool) {
        new Thread(() -> {
            try {
                HttpRequest httpRequest = buildHttpRequest(item);

                switch (tool) {
                    case REPEATER -> {
                        api.repeater().sendToRepeater(httpRequest, item.getName());
                        SwingUtilities.invokeLater(() ->
                                statusLabel.setText("✔ Sent to Repeater: " + item.getName()));
                    }
                    case INTRUDER -> {
                        api.intruder().sendToIntruder(httpRequest);
                        SwingUtilities.invokeLater(() ->
                                statusLabel.setText("✔ Sent to Intruder: " + item.getName()));
                    }
                    case SCANNER -> {
                        // Resolve and scope the target URL — startAudit operates on in-scope URLs
                        String targetUrl = envManager.resolve(item.getFullUrl());
                        if (!api.scope().isInScope(targetUrl)) {
                            api.scope().includeInScope(targetUrl);
                        }
                        // Fire the actual Burp active scan
                        api.scanner().startAudit(
                            AuditConfiguration.auditConfiguration(BuiltInAuditConfiguration.LEGACY_ACTIVE_AUDIT_CHECKS)
                        );
                        SwingUtilities.invokeLater(() ->
                                statusLabel.setText("✔ Active Scan started: " + item.getName()));
                        api.logging().logToOutput("[Active Scan] Scan queued for: " + item.getFullUrl());
                    }
                }
            } catch (Exception ex) {
                api.logging().logToError("Send failed for [" + item.getName() + "]: " + ex.getMessage());
                SwingUtilities.invokeLater(() ->
                        statusLabel.setText("✖ Error: " + ex.getMessage()));
            }
        }).start();
    }

    /**
     * Builds a Burp HttpRequest from a RequestItem, resolving all env variables.
     *
     * Strategy:
     *   1. Resolve the complete fullUrl string first (handles {{baseUrl}} etc.)
     *   2. Parse it with java.net.URI to cleanly extract host / port / path
     *   3. If any {{variable}} is still present after resolution → clear user error
     *   4. Fall back to item fields only if the URL is not parseable
     */
    public HttpRequest buildHttpRequest(RequestItem item) throws Exception {
        String method = item.getMethod();

        // ── Step 1: resolve the full URL ─────────────────────────────────────
        String resolvedUrl = envManager.resolve(item.getFullUrl());

        // ── Step 2: check for any remaining unresolved {{placeholders}} ──────
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\{\\{([^}]+)\\}\\}").matcher(resolvedUrl);
        if (m.find()) {
            throw new IllegalArgumentException(
                    "Unresolved variable: {{" + m.group(1) + "}}. "
                    + "Set it in the Environments panel before sending.");
        }

        // ── Step 2b: fix double-protocol (happens when {{baseUrl}} = "https://...")
        //    e.g. "https://https://api.example.com" → "https://api.example.com"
        resolvedUrl = resolvedUrl.replaceAll("^(https?://)https?://", "$1");

        // ── Step 3: parse the resolved URL ───────────────────────────────────
        java.net.URI uri;
        try {
            uri = new java.net.URI(resolvedUrl);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid URL after resolution: " + resolvedUrl);
        }

        String host     = uri.getHost();
        String protocol = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "https";
        boolean secure  = "https".equals(protocol);
        int port        = uri.getPort();
        if (port <= 0) port = secure ? 443 : 80;

        // Path + query string (Burp wants the full request path including query)
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";
        if (uri.getRawQuery() != null) path = path + "?" + uri.getRawQuery();

        if (host == null || host.isEmpty()) {
            throw new IllegalArgumentException(
                    "Could not determine host from URL: " + resolvedUrl);
        }

        // ── Step 4: build the raw HTTP request ──────────────────────────────
        HttpService service = HttpService.httpService(host, port, secure);

        StringBuilder raw = new StringBuilder();
        raw.append(method).append(" ").append(path).append(" HTTP/1.1\r\n");
        raw.append("Host: ").append(host).append("\r\n");

        // Headers (skip Host, it's already added above)
        // Track whether an Authorization header is already present in the headers map
        boolean hasAuthHeader = item.getHeaders().keySet().stream()
                .anyMatch(k -> "authorization".equalsIgnoreCase(k));

        for (Map.Entry<String, String> h : item.getHeaders().entrySet()) {
            if ("host".equalsIgnoreCase(h.getKey())) continue;
            raw.append(h.getKey()).append(": ")
               .append(envManager.resolve(h.getValue())).append("\r\n");
        }

        // Auth injection — only inject when no Authorization header already exists in the
        // headers map (prevents duplicate Authorization headers).
        if (!hasAuthHeader) {
            String authType = item.getAuthType();
            if ("bearer".equalsIgnoreCase(authType)) {
                raw.append("Authorization: Bearer ")
                   .append(envManager.resolve(item.getAuthValue())).append("\r\n");
            } else if ("basic".equalsIgnoreCase(authType)) {
                raw.append("Authorization: Basic ")
                   .append(envManager.resolve(item.getAuthValue())).append("\r\n");
            }
        }

        String body = envManager.resolve(item.getBody());
        if (body != null && !body.isEmpty()) {
            raw.append("Content-Length: ").append(body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).append("\r\n");
            raw.append("\r\n").append(body);
        } else {
            raw.append("\r\n");
        }

        return HttpRequest.httpRequest(service, raw.toString());
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    /** A tab content panel with uniform padding and layout. */
    private JPanel tabPanel() {
        JPanel p = new JPanel(new BorderLayout(0, PAD));
        p.setBorder(new EmptyBorder(PAD, PAD, PAD, PAD));
        return p;
    }

    private JLabel label(String text) {
        JLabel l = new JLabel(text);
        l.setFont(SANS);
        return l;
    }

    /** Colors each method (GET/POST/…) by METHOD_COLORS in the combo box and its popup. */
    private static class MethodCellRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
            setFont(MONO_BOLD);
            // Color only the closed box / unhighlighted rows; keep default on the
            // highlighted popup row so the text stays readable on the selection bar.
            if (!isSelected || index == -1) {
                Color c = METHOD_COLORS.get(value == null ? "" : value.toString().toUpperCase());
                if (c != null) setForeground(c);
            }
            return this;
        }
    }

    /** Colors the editable method box's text field to match the current verb. */
    private void colorMethodEditor() {
        Component ed = methodCombo.getEditor().getEditorComponent();
        if (ed instanceof JTextField tf) {
            Color c = METHOD_COLORS.getOrDefault(tf.getText().trim().toUpperCase(), Color.GRAY);
            tf.setForeground(c);
        }
    }

    /** Current verb from the editable method box (live editor text, not the stale selection). */
    private String currentMethod() {
        Component ed = methodCombo.getEditor().getEditorComponent();
        String m = (ed instanceof JTextField tf)
                ? tf.getText().trim()
                : String.valueOf(methodCombo.getSelectedItem()).trim();
        return m.isEmpty() ? "GET" : m;
    }

    /** Pretty-prints JSON; returns the input unchanged if it isn't valid JSON. */
    private String prettyJson(String s) {
        if (s == null || s.isBlank()) return s == null ? "" : s;
        try {
            Object o = JSON.readValue(s, Object.class);
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(o);
        } catch (Exception e) {
            return s;
        }
    }

    /** Collapses JSON onto one line; returns the input unchanged if it isn't valid JSON. */
    private String minifyJson(String s) {
        if (s == null || s.isBlank()) return s == null ? "" : s;
        try {
            Object o = JSON.readValue(s, Object.class);
            return JSON.writeValueAsString(o);
        } catch (Exception e) {
            return s;
        }
    }

    /** A subtle theme-aware shade for striped table rows (lighter on dark, darker on light). */
    private static Color stripe(Color base) {
        int avg = (base.getRed() + base.getGreen() + base.getBlue()) / 3;
        int d   = avg < 128 ? 18 : -12;
        return new Color(clamp(base.getRed() + d), clamp(base.getGreen() + d), clamp(base.getBlue() + d));
    }

    private static int clamp(int v) { return Math.max(0, Math.min(255, v)); }

    private void copyToClipboard(String text, String what) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        statusLabel.setText("✔ Copied " + what + " to clipboard");
    }

    private void showCopyMenu(Component anchor) {
        if (currentRequest == null) { statusLabel.setText("Select a request first."); return; }
        syncFromUi();
        JPopupMenu menu = new JPopupMenu();
        JMenuItem bash = new JMenuItem("Copy as cURL (bash)");
        JMenuItem cmd  = new JMenuItem("Copy as cURL (Windows cmd)");
        JMenuItem url  = new JMenuItem("Copy URL");
        bash.addActionListener(a -> copyToClipboard(CurlExporter.export(currentRequest, CurlExporter.Flavor.BASH), "cURL (bash)"));
        cmd .addActionListener(a -> copyToClipboard(CurlExporter.export(currentRequest, CurlExporter.Flavor.CMD),  "cURL (cmd)"));
        url .addActionListener(a -> copyToClipboard(currentRequest.getFullUrl(), "URL"));
        menu.add(bash);
        menu.add(cmd);
        menu.addSeparator();
        menu.add(url);
        menu.show(anchor, 0, -menu.getPreferredSize().height);   // pop above the button
    }

    private void stopHeaderEdit() {
        if (headersTable.isEditing()) headersTable.getCellEditor().stopCellEditing();
    }

    /** Editable key/value table renderer with theme-aware row striping. */
    private static class StripeRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int col) {
            super.getTableCellRendererComponent(t, value, isSelected, hasFocus, row, col);
            if (!isSelected) {
                Color base = t.getBackground();
                setBackground(row % 2 == 0 ? base : stripe(base));
            }
            return this;
        }
    }

    private static boolean comboContains(JComboBox<String> combo, String value) {
        if (value == null) return false;
        for (int i = 0; i < combo.getItemCount(); i++) {
            if (value.equals(combo.getItemAt(i))) return true;
        }
        return false;
    }

    private static DocumentListener simpleListener(Runnable r) {
        return new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { r.run(); }
            public void removeUpdate(DocumentEvent e)  { r.run(); }
            public void changedUpdate(DocumentEvent e) { r.run(); }
        };
    }

    private JButton miniButton(String text, String tooltip) {
        JButton b = new JButton(text);
        b.setToolTipText(tooltip);
        b.setFont(new Font("SansSerif", Font.PLAIN, 11));
        b.setFocusPainted(false);
        b.setMargin(new Insets(2, 8, 2, 8));
        return b;
    }

    private JButton styledButton(String text, Color color) {
        JButton b = new JButton(text);
        b.setFont(new Font("SansSerif", Font.BOLD, 12));
        if (color != null) b.setForeground(color);
        b.setFocusPainted(false);
        return b;
    }

    /** Returns the LaF's secondary/hint text color — adapts to Burp's dark or light theme. */
    private static Color dimColor() {
        Color c = UIManager.getColor("Label.disabledForeground");
        return c != null ? c : new Color(120, 120, 120);
    }

    public enum BurpTool { REPEATER, INTRUDER, SCANNER }
}
