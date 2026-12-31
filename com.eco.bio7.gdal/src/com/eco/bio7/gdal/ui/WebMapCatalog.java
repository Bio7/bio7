/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.gdal.ui;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Year;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;

/**
 * The catalog of free web maps (a JSON file, by default of the GitHub
 * repository Bio7/webmaps): the maps are listed with their region and
 * license, the chosen ones are added to the additional web maps of the
 * preferences. New maps of the catalog are available without an update of the
 * application.
 */
final class WebMapCatalog {

	/** The default address of the catalog. */
	static final String DEFAULT_URL = "https://raw.githubusercontent.com/Bio7/webmaps/main/catalog.json";

	/** A map of the catalog. */
	record Entry(String id, String name, String region, String category, String address, String attribution, String license, String licenseUrl, int zoom,
			String homepage) {

		/** The web map of the preferences: {name, address, attribution ({year}: the current year), finest zoom level}. */
		String[] webMap() {
			return new String[] { name, address, attribution.replace("{year}", String.valueOf(Year.now().getValue())), String.valueOf(zoom) };
		}
	}

	private WebMapCatalog() {
	}

	/** Reads a catalog from an address (https://...) or a file. */
	static List<Entry> read(String location) throws IOException, InterruptedException {
		String text;
		String l = location.strip();
		if (l.regionMatches(true, 0, "http://", 0, 7) || l.regionMatches(true, 0, "https://", 0, 8)) {
			HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();
			HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(l)).timeout(Duration.ofSeconds(60)).header("User-Agent", "Bio7 web map catalog").build(),
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (r.statusCode() != 200) {
				throw new IOException("HTTP " + r.statusCode() + " for " + l);
			}
			text = r.body();
		} else {
			text = Files.readString(Path.of(l.replaceFirst("^file:(//)?", "")), StandardCharsets.UTF_8);
		}
		Object root = new Json(text).value();
		if (!(root instanceof Map<?, ?> m) || !(m.get("maps") instanceof List<?> maps)) {
			throw new IOException("Not a web map catalog (no list \"maps\")");
		}
		List<Entry> entries = new ArrayList<>();
		for (Object o : maps) {
			if (o instanceof Map<?, ?> e && e.get("name") instanceof String name && e.get("address") instanceof String address && !name.isBlank() && !address.isBlank()) {
				int zoom = e.get("zoom") instanceof Number n ? Math.max(0, Math.min(24, n.intValue())) : 18;
				entries.add(new Entry(str(e, "id"), name.strip(), str(e, "region"), str(e, "category"), address.strip(), str(e, "attribution"), str(e, "license"),
						str(e, "licenseUrl"), zoom, str(e, "homepage")));
			}
		}
		return entries;
	}

	private static String str(Map<?, ?> m, String key) {
		return m.get(key) instanceof String s ? s.strip() : "";
	}

	/**
	 * Shows the catalog (UI thread): the chosen maps are given to add (in the UI
	 * thread); existing: the names of the maps of the preferences (marked as
	 * added).
	 */
	static void open(Shell parent, List<String> existing, Consumer<List<String[]>> add) {
		Shell shell = new Shell(parent, SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
		shell.setText("Web Map Catalog");
		shell.setLayout(new GridLayout(3, false));

		new Label(shell, SWT.NONE).setText("Catalog:");
		Text location = new Text(shell, SWT.BORDER);
		location.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		String stored = GdalPreferences.store().getString(GdalPreferences.WEBMAP_CATALOG);
		location.setText(stored.isBlank() ? DEFAULT_URL : stored);
		location.setToolTipText("The address of the catalog (JSON, by default of the GitHub repository Bio7/webmaps) or a file with the same format");
		Button reload = new Button(shell, SWT.PUSH);
		reload.setText("Load");

		Label info = new Label(shell, SWT.WRAP);
		GridData ig = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		ig.widthHint = 760;
		info.setLayoutData(ig);

		new Label(shell, SWT.NONE).setText("Filter:");
		Text filter = new Text(shell, SWT.BORDER | SWT.SEARCH | SWT.ICON_CANCEL);
		filter.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		filter.setMessage("Name, region, category or license");

		Table table = new Table(shell, SWT.BORDER | SWT.FULL_SELECTION | SWT.CHECK | SWT.MULTI);
		table.setHeaderVisible(true);
		table.setLinesVisible(true);
		GridData tg = new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1);
		tg.heightHint = table.getItemHeight() * 16;
		table.setLayoutData(tg);
		for (String c : new String[] { "Name", "Region", "Category", "License", "Zoom" }) {
			new TableColumn(table, SWT.NONE).setText(c);
		}

		Label details = new Label(shell, SWT.WRAP);
		GridData dg = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		dg.widthHint = 760;
		dg.heightHint = details.computeSize(SWT.DEFAULT, SWT.DEFAULT).y * 3;
		details.setLayoutData(dg);

		org.eclipse.swt.widgets.Composite bar = new org.eclipse.swt.widgets.Composite(shell, SWT.NONE);
		bar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		GridLayout bl = new GridLayout(4, false);
		bl.marginWidth = 0;
		bar.setLayout(bl);
		Button license = new Button(bar, SWT.PUSH);
		license.setText("License...");
		license.setToolTipText("Opens the license of the selected map in the browser");
		Button home = new Button(bar, SWT.PUSH);
		home.setText("Provider...");
		home.setToolTipText("Opens the page of the provider of the selected map in the browser");
		Label space = new Label(bar, SWT.NONE);
		space.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		org.eclipse.swt.widgets.Composite right = new org.eclipse.swt.widgets.Composite(bar, SWT.NONE);
		right.setLayout(new GridLayout(2, true));
		Button addButton = new Button(right, SWT.PUSH);
		addButton.setText("Add Checked Maps");
		addButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button close = new Button(right, SWT.PUSH);
		close.setText("Close");
		close.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

		List<Entry> all = new ArrayList<>();
		java.util.Set<String> names = new java.util.HashSet<>();
		for (String n : existing) {
			names.add(n.toLowerCase(Locale.ROOT));
		}

		Runnable fill = () -> {
			table.removeAll();
			String f = filter.getText().strip().toLowerCase(Locale.ROOT);
			for (Entry e : all) {
				String hay = (e.name() + " " + e.region() + " " + e.category() + " " + e.license()).toLowerCase(Locale.ROOT);
				if (!f.isEmpty() && !hay.contains(f)) {
					continue;
				}
				TableItem it = new TableItem(table, SWT.NONE);
				boolean added = names.contains(e.name().toLowerCase(Locale.ROOT));
				it.setText(new String[] { e.name() + (added ? " (added)" : ""), e.region(), e.category(), e.license(), String.valueOf(e.zoom()) });
				it.setData(e);
				if (added) {
					it.setGrayed(true);
					it.setForeground(shell.getDisplay().getSystemColor(SWT.COLOR_DARK_GRAY));
				}
			}
			for (TableColumn c : table.getColumns()) {
				c.pack();
				c.setWidth(Math.min(c.getWidth() + 8, 320));
			}
		};

		Runnable load = () -> {
			String where = location.getText().strip();
			info.setText("Reading the catalog " + where + " ...");
			all.clear();
			table.removeAll();
			Thread t = new Thread(() -> {
				String message;
				List<Entry> read = null;
				try {
					read = read(where);
					message = null;
				} catch (Exception ex) {
					message = "The catalog could not be read (an internet connection is needed): " + ex.getMessage();
				}
				List<Entry> r = read;
				String m = message;
				shell.getDisplay().asyncExec(() -> {
					if (shell.isDisposed()) {
						return;
					}
					if (r != null) {
						all.addAll(r);
						GdalPreferences.store().setValue(GdalPreferences.WEBMAP_CATALOG, where.equals(DEFAULT_URL) ? "" : where);
						info.setText(r.size() + " maps. Check the maps to add them to the additional web maps (with their attribution). "
								+ "Use a map only by the terms of its license; the attribution is shown on the images and maps.");
					} else {
						info.setText(m);
					}
					fill.run();
					shell.layout(true, true);
				});
			}, "Web map catalog");
			t.setDaemon(true);
			t.start();
		};

		java.util.function.Supplier<Entry> selected = () -> {
			int k = table.getSelectionIndex();
			return k >= 0 && table.getItem(k).getData() instanceof Entry e ? e : null;
		};
		table.addListener(SWT.Selection, ev -> {
			if (ev.detail == SWT.CHECK && ev.item instanceof TableItem it && it.getGrayed()) {
				/* Already added */
				it.setChecked(false);
			}
			Entry e = selected.get();
			details.setText(e == null ? ""
					: "Address: " + e.address() + "\nAttribution: " + e.webMap()[2] + "\nLicense: " + e.license() + (e.licenseUrl().isEmpty() ? "" : " (" + e.licenseUrl() + ")"));
		});
		filter.addListener(SWT.Modify, _ -> fill.run());
		reload.addListener(SWT.Selection, _ -> load.run());
		location.addListener(SWT.DefaultSelection, _ -> load.run());
		license.addListener(SWT.Selection, _ -> {
			Entry e = selected.get();
			if (e != null && !e.licenseUrl().isEmpty()) {
				Program.launch(e.licenseUrl());
			}
		});
		home.addListener(SWT.Selection, _ -> {
			Entry e = selected.get();
			if (e != null && !e.homepage().isEmpty()) {
				Program.launch(e.homepage());
			}
		});
		addButton.addListener(SWT.Selection, _ -> {
			List<String[]> chosen = new ArrayList<>();
			for (TableItem it : table.getItems()) {
				if (it.getChecked() && !it.getGrayed() && it.getData() instanceof Entry e) {
					chosen.add(e.webMap());
					names.add(e.name().toLowerCase(Locale.ROOT));
				}
			}
			if (!chosen.isEmpty()) {
				add.accept(chosen);
				info.setText(chosen.size() + (chosen.size() == 1 ? " map was" : " maps were") + " added to the additional web maps (applied with OK or Apply of the preferences).");
				fill.run();
			}
		});
		close.addListener(SWT.Selection, _ -> shell.close());
		shell.setDefaultButton(addButton);
		shell.pack();
		shell.setSize(Math.max(shell.getSize().x, 820), Math.max(shell.getSize().y, 560));
		shell.open();
		load.run();
	}

	/* A small reader of JSON (objects as maps, arrays as lists, numbers as doubles) */
	static final class Json {
		private final String s;
		private int i;

		Json(String s) {
			this.s = s;
		}

		Object value() throws IOException {
			Object v = parse();
			skip();
			if (i < s.length()) {
				throw error("unexpected text");
			}
			return v;
		}

		private Object parse() throws IOException {
			skip();
			if (i >= s.length()) {
				throw error("unexpected end");
			}
			char c = s.charAt(i);
			switch (c) {
			case '{': {
				i++;
				Map<String, Object> m = new LinkedHashMap<>();
				skip();
				if (peek('}')) {
					return m;
				}
				do {
					skip();
					if (i >= s.length() || s.charAt(i) != '"') {
						throw error("a name expected");
					}
					String k = string();
					skip();
					expect(':');
					m.put(k, parse());
					skip();
				} while (peek(','));
				expect('}');
				return m;
			}
			case '[': {
				i++;
				List<Object> l = new ArrayList<>();
				skip();
				if (peek(']')) {
					return l;
				}
				do {
					l.add(parse());
					skip();
				} while (peek(','));
				expect(']');
				return l;
			}
			case '"':
				return string();
			case 't':
				word("true");
				return Boolean.TRUE;
			case 'f':
				word("false");
				return Boolean.FALSE;
			case 'n':
				word("null");
				return null;
			default:
				int start = i;
				while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
					i++;
				}
				try {
					return Double.parseDouble(s.substring(start, i));
				} catch (NumberFormatException e) {
					throw error("a value expected");
				}
			}
		}

		private String string() throws IOException {
			i++;
			StringBuilder b = new StringBuilder();
			while (i < s.length()) {
				char c = s.charAt(i++);
				if (c == '"') {
					return b.toString();
				}
				if (c == '\\') {
					if (i >= s.length()) {
						break;
					}
					char e = s.charAt(i++);
					switch (e) {
					case 'n' -> b.append('\n');
					case 't' -> b.append('\t');
					case 'r' -> b.append('\r');
					case 'b' -> b.append('\b');
					case 'f' -> b.append('\f');
					case 'u' -> {
						if (i + 4 > s.length()) {
							throw error("a broken \\u escape");
						}
						b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
						i += 4;
					}
					default -> b.append(e);
					}
				} else {
					b.append(c);
				}
			}
			throw error("an unterminated string");
		}

		private void word(String w) throws IOException {
			if (!s.startsWith(w, i)) {
				throw error("a value expected");
			}
			i += w.length();
		}

		private boolean peek(char c) {
			if (i < s.length() && s.charAt(i) == c) {
				i++;
				return true;
			}
			return false;
		}

		private void expect(char c) throws IOException {
			if (!peek(c)) {
				throw error("'" + c + "' expected");
			}
		}

		private void skip() {
			while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
				i++;
			}
		}

		private IOException error(String what) {
			return new IOException("Not valid JSON: " + what + " at position " + i);
		}
	}
}
