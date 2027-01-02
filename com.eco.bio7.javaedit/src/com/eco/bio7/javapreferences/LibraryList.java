/*******************************************************************************
 * Copyright (c) 2007-2027 M. Austenfeld
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.javapreferences;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;

/**
 * The libraries of the catalogs as a list grouped by category: per row an icon
 * colored by state, the name with version and status, a description, and round
 * action buttons (download, update, remove, details). The look of the Plugin
 * Manager of SWTImageJ (PluginList).
 */
final class LibraryList {

	/** A library of the list with its state. */
	static final class Row {
		final LibraryCatalog.Entry entry;
		/** The version in the library list of the preferences, else null. */
		String listed;
		/** The paths of the list with this library. */
		final List<String> paths = new ArrayList<>();
		/** The latest (or pinned) version, else null (not yet known or an error). */
		String latest;
		/** The version included in Bio7, else null. */
		String bundled;
		String error;

		Row(LibraryCatalog.Entry entry) {
			this.entry = entry;
		}

		boolean canUpdate() {
			return listed != null && latest != null && LibraryCatalog.Versions.isNewer(latest, listed);
		}

		String icon() {
			if (canUpdate()) {
				return "library-update";
			}
			if (listed != null) {
				return "library-listed";
			}
			if (bundled != null) {
				return "library-bundled";
			}
			return error != null ? "library-unavailable" : "library";
		}

		String version() {
			return listed != null ? listed : bundled != null ? bundled : latest != null ? latest : "";
		}
	}

	interface Actions {
		void download(Row row);

		void update(Row row);

		void remove(Row row);

		void selected(Row row);
	}

	/** The icons (SVG in the folder "icons" of this package, sharp at every zoom). */
	static final class Icons {
		private final Display display;
		private final Map<String, Image> images = new HashMap<>();

		Icons(Display display) {
			this.display = display;
		}

		Image get(String name) {
			if (images.containsKey(name)) {
				return images.get(name);
			}
			Image image = null;
			try (InputStream in = LibraryList.class.getResourceAsStream("icons/" + name + ".svg")) {
				if (in != null) {
					image = new Image(display, in);
				}
			} catch (IOException | SWTException e) {
				image = null;
			}
			images.put(name, image);
			return image;
		}

		void dispose() {
			for (Image image : images.values()) {
				if (image != null) {
					image.dispose();
				}
			}
			images.clear();
		}
	}

	private final ScrolledComposite scroll;
	private final Composite content;
	private final Icons icons;
	private final Actions actions;
	private final Font bold;
	private Color background, alternate, selection, header, line, muted, green, orange, violet, foreground;
	private RGB paletteBase;
	private final Map<Row, Composite> rowWidgets = new LinkedHashMap<>();
	private final List<Button> actionButtons = new ArrayList<>();
	private final Set<String> collapsed = new HashSet<>();
	private Map<String, List<Row>> groups = new LinkedHashMap<>();
	private Row selected;
	private boolean enabled = true;

	LibraryList(Composite parent, Icons icons, Actions actions) {
		this.icons = icons;
		this.actions = actions;
		palette(parent.getShell());
		FontData[] fd = parent.getFont().getFontData();
		for (FontData f : fd) {
			f.setStyle(SWT.BOLD);
		}
		bold = new Font(parent.getDisplay(), fd);
		scroll = new ScrolledComposite(parent, SWT.V_SCROLL | SWT.BORDER);
		scroll.setExpandHorizontal(true);
		scroll.setExpandVertical(true);
		scroll.getVerticalBar().setIncrement(24);
		content = new Composite(scroll, SWT.NONE);
		content.setBackground(background);
		content.setBackgroundMode(SWT.INHERIT_FORCE);
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = layout.marginHeight = 0;
		layout.verticalSpacing = 0;
		content.setLayout(layout);
		scroll.setContent(content);
		scroll.addListener(SWT.Resize, e -> updateSize());
		scroll.addDisposeListener(e -> bold.dispose());
	}

	/*
	 * Light: the colors of a list of the system. Dark: from the background of the
	 * window (a dark theme), with a light text.
	 */
	private void palette(Shell shell) {
		Display display = shell.getDisplay();
		RGB window = shell.getBackground().getRGB();
		boolean dark = brightness(window) < 128;
		RGB bg = dark ? mix(window, new RGB(0, 0, 0), 0.25) : display.getSystemColor(SWT.COLOR_LIST_BACKGROUND).getRGB();
		if (bg.equals(paletteBase)) {
			return;
		}
		paletteBase = bg;
		RGB fg = dark ? new RGB(0xE6, 0xE6, 0xE6) : display.getSystemColor(SWT.COLOR_LIST_FOREGROUND).getRGB();
		background = new Color(bg);
		alternate = new Color(mix(bg, fg, 0.03));
		header = new Color(mix(bg, fg, 0.07));
		line = new Color(mix(bg, fg, 0.14));
		muted = new Color(mix(bg, fg, 0.55));
		selection = new Color(mix(bg, display.getSystemColor(SWT.COLOR_LIST_SELECTION).getRGB(), dark ? 0.45 : 0.18));
		green = new Color(dark ? new RGB(0x6C, 0xC6, 0x7D) : new RGB(0x23, 0x80, 0x36));
		orange = new Color(dark ? new RGB(0xF0, 0xA8, 0x4B) : new RGB(0xB8, 0x62, 0x00));
		violet = new Color(dark ? new RGB(0xB9, 0x9C, 0xF0) : new RGB(0x6A, 0x40, 0xB4));
		foreground = new Color(fg);
		if (content != null && !content.isDisposed()) {
			content.setBackground(background);
		}
	}

	Control control() {
		return scroll;
	}

	/** Shows the rows (already filtered), grouped by category in the given order. */
	void show(List<Row> rows, String emptyText) {
		groups = new LinkedHashMap<>();
		for (Row row : rows) {
			groups.computeIfAbsent(row.entry.category(), g -> new ArrayList<>()).add(row);
		}
		rebuild(emptyText);
	}

	void setEnabled(boolean value) {
		enabled = value;
		for (Button b : actionButtons) {
			if (!b.isDisposed()) {
				b.setEnabled(value && !Boolean.FALSE.equals(b.getData("possible")));
			}
		}
	}

	Row selected() {
		return selected;
	}

	private void rebuild(String emptyText) {
		palette(content.getShell());
		String selectedId = selected != null ? selected.entry.id() : null;
		selected = null;
		content.setRedraw(false);
		for (Control c : content.getChildren()) {
			c.dispose();
		}
		rowWidgets.clear();
		actionButtons.clear();
		if (groups.isEmpty()) {
			Label empty = new Label(content, SWT.CENTER | SWT.WRAP);
			empty.setText(emptyText);
			empty.setForeground(muted);
			GridData gd = new GridData(SWT.FILL, SWT.TOP, true, false);
			gd.verticalIndent = 40;
			empty.setLayoutData(gd);
		}
		for (Map.Entry<String, List<Row>> group : groups.entrySet()) {
			heading(group.getKey(), group.getValue().size(), emptyText);
			if (collapsed.contains(group.getKey())) {
				continue;
			}
			int index = 0;
			for (Row row : group.getValue()) {
				createRow(row, index++);
				if (row.entry.id().equals(selectedId)) {
					selected = row;
				}
			}
		}
		paintSelection();
		content.setRedraw(true);
		updateSize();
		actions.selected(selected);
	}

	private void heading(String title, int count, String emptyText) {
		Composite h = new Composite(content, SWT.NONE);
		h.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		h.setBackground(header);
		GridLayout layout = new GridLayout(2, false);
		layout.marginWidth = 10;
		layout.marginHeight = 5;
		h.setLayout(layout);
		Label name = new Label(h, SWT.NONE);
		name.setForeground(foreground);
		name.setText((collapsed.contains(title) ? "\u25B8  " : "\u25BE  ") + title);
		name.setFont(bold);
		Label number = new Label(h, SWT.NONE);
		number.setText(count + (count == 1 ? " library" : " libraries"));
		number.setForeground(muted);
		number.setLayoutData(new GridData(SWT.END, SWT.CENTER, true, false));
		h.addPaintListener(e -> {
			e.gc.setForeground(line);
			e.gc.drawLine(0, h.getSize().y - 1, h.getSize().x, h.getSize().y - 1);
		});
		Listener toggle = e -> {
			if (!collapsed.remove(title)) {
				collapsed.add(title);
			}
			rebuild(emptyText);
		};
		for (Control c : new Control[] { h, name, number }) {
			c.addListener(SWT.MouseUp, toggle);
			c.setCursor(h.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
		}
		h.setToolTipText("Click to show or hide these libraries");
	}

	private void createRow(Row row, int index) {
		Composite c = new Composite(content, SWT.NONE);
		c.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		c.setBackground(index % 2 == 0 ? background : alternate);
		c.setData("background", c.getBackground());
		GridLayout layout = new GridLayout(3, false);
		layout.marginWidth = 12;
		layout.marginHeight = 7;
		layout.horizontalSpacing = 12;
		c.setLayout(layout);
		c.addPaintListener(e -> {
			e.gc.setForeground(line);
			e.gc.drawLine(0, c.getSize().y - 1, c.getSize().x, c.getSize().y - 1);
		});
		Label icon = new Label(c, SWT.NONE);
		icon.setImage(icons.get(row.icon()));
		icon.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
		Composite text = new Composite(c, SWT.NONE);
		text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		GridLayout tl = new GridLayout(1, false);
		tl.marginWidth = tl.marginHeight = 0;
		tl.verticalSpacing = 2;
		text.setLayout(tl);
		Composite title = new Composite(text, SWT.NONE);
		GridLayout ll = new GridLayout(3, false);
		ll.marginWidth = ll.marginHeight = 0;
		ll.horizontalSpacing = 8;
		title.setLayout(ll);
		Label name = new Label(title, SWT.NONE);
		name.setForeground(foreground);
		name.setText(row.entry.name());
		name.setFont(bold);
		Label version = new Label(title, SWT.NONE);
		version.setText(row.version());
		version.setForeground(muted);
		Label status = new Label(title, SWT.NONE);
		status.setText(statusText(row));
		status.setForeground(row.canUpdate() ? orange : row.listed != null ? green : row.bundled != null ? violet : muted);
		if (row.canUpdate()) {
			status.setFont(bold);
		}
		Label description = new Label(text, SWT.NONE);
		String d = row.entry.description().isEmpty() ? row.entry.coordinates() : row.entry.description();
		description.setText(firstSentence(d));
		description.setToolTipText(d);
		description.setForeground(muted);
		GridData dd = new GridData(SWT.FILL, SWT.CENTER, true, false);
		dd.widthHint = 120; // grows with the window, never forces it wider
		description.setLayoutData(dd);
		Composite buttons = new Composite(c, SWT.NONE);
		buttons.setLayoutData(new GridData(SWT.END, SWT.CENTER, false, false));
		RowLayout bl = new RowLayout(SWT.HORIZONTAL);
		bl.marginWidth = bl.marginHeight = 0;
		bl.marginLeft = bl.marginRight = bl.marginTop = bl.marginBottom = 0;
		bl.spacing = 4;
		bl.center = true;
		buttons.setLayout(bl);
		if (row.listed == null) {
			action(buttons, row, "install", "Download " + row.entry.name() + (row.latest != null ? " " + row.latest : "") + " and add it to the list", row.latest != null,
					() -> actions.download(row));
		}
		if (row.canUpdate()) {
			action(buttons, row, "update", "Update to " + row.latest, true, () -> actions.update(row));
		}
		if (row.listed != null) {
			action(buttons, row, "remove", "Remove " + row.entry.name() + " from the list", true, () -> actions.remove(row));
		}
		action(buttons, row, "info", "Details", true, () -> select(row));
		Listener select = e -> select(row);
		for (Control part : new Control[] { c, icon, text, title, name, version, status, description, buttons }) {
			part.addListener(SWT.MouseDown, select);
		}
		rowWidgets.put(row, c);
	}

	private void action(Composite parent, Row row, String kind, String tooltip, boolean possible, Runnable run) {
		Button b = new Button(parent, SWT.PUSH | SWT.FLAT);
		if (icons.get(kind) != null) {
			b.setImage(icons.get(kind));
		} else {
			b.setText(Character.toUpperCase(kind.charAt(0)) + kind.substring(1));
		}
		b.setToolTipText(tooltip);
		b.setData("possible", possible);
		b.setEnabled(enabled && possible);
		b.addListener(SWT.Selection, e -> {
			select(row);
			run.run();
		});
		actionButtons.add(b);
	}

	private static String statusText(Row row) {
		if (row.listed != null) {
			return row.canUpdate() ? "update available: " + row.latest : "in the list";
		}
		if (row.bundled != null) {
			return "included in Bio7";
		}
		if (row.error != null) {
			return "not available";
		}
		return row.latest == null ? "checking..." : "";
	}

	private static String firstSentence(String s) {
		int dot = s.indexOf(". ");
		return dot > 0 && dot < 140 ? s.substring(0, dot + 1) : s;
	}

	private void select(Row row) {
		selected = row;
		paintSelection();
		actions.selected(row);
	}

	private void paintSelection() {
		for (Map.Entry<Row, Composite> e : rowWidgets.entrySet()) {
			Composite c = e.getValue();
			c.setBackground(e.getKey() == selected ? selection : (Color) c.getData("background"));
		}
	}

	private void updateSize() {
		if (scroll.isDisposed()) {
			return;
		}
		int width = scroll.getClientArea().width;
		scroll.setMinSize(content.computeSize(width, SWT.DEFAULT));
		content.layout(true, true);
	}

	private static RGB mix(RGB a, RGB b, double t) {
		return new RGB((int) Math.round(a.red + (b.red - a.red) * t), (int) Math.round(a.green + (b.green - a.green) * t), (int) Math.round(a.blue + (b.blue - a.blue) * t));
	}

	private static int brightness(RGB c) {
		return (c.red * 299 + c.green * 587 + c.blue * 114) / 1000;
	}
}
