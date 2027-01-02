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
package com.eco.bio7.geo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * A small dialog of options (choices, texts, files, checkboxes) for the geo
 * tools; the values are remembered (per dialog and option). The fields are
 * added before the dialog is opened, the values read after OK.
 */
final class GeoOptionsDialog extends Dialog {

	private enum Kind {
		CHOICE, TEXT, FILE, CHECK
	}

	private record Field(Kind kind, String label, String[] items, String value, String tip) {
	}

	private final String title, message, okLabel;
	private final Preferences prefs;
	private final List<Field> fields = new ArrayList<>();
	private final List<Control> controls = new ArrayList<>();
	private final List<String> values = new ArrayList<>();
	/* Fields with the given value instead of the remembered one */
	private final java.util.Set<Integer> fixed = new java.util.HashSet<>();
	private Consumer<GeoOptionsDialog> onChange;
	private Label status;
	/* An area right of the fields (e.g., a map preview), null without */
	private Consumer<Composite> side;

	GeoOptionsDialog(Shell shell, String title, String message, String okLabel) {
		super(shell);
		this.title = title;
		this.message = message;
		this.okLabel = okLabel;
		this.prefs = Preferences.userNodeForPackage(GeoOptionsDialog.class).node("tools").node(title.replaceAll("[^A-Za-z0-9]", ""));
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	/** A choice; returns the index of the field. */
	int choice(String label, String[] items, int selected, String tip) {
		return add(new Field(Kind.CHOICE, label, items, items[Math.max(0, Math.min(items.length - 1, selected))], tip));
	}

	/** A text (e.g., a number); returns the index of the field. */
	int text(String label, String value, String tip) {
		return add(new Field(Kind.TEXT, label, null, value, tip));
	}

	/** A file (with a button to choose it); returns the index of the field. */
	int file(String label, String tip) {
		return add(new Field(Kind.FILE, label, null, "", tip));
	}

	/** A checkbox; returns the index of the field. */
	int check(String label, boolean value, String tip) {
		return add(new Field(Kind.CHECK, label, null, String.valueOf(value), tip));
	}

	/* Buttons right of text fields: the label, the tooltip and the new text of the field from its text (null: unchanged) */
	private record TextButton(String label, String tip, java.util.function.UnaryOperator<String> action) {
	}

	private final java.util.Map<Integer, TextButton> buttons = new java.util.HashMap<>();

	/** A button right of a text field: the action gets the text and returns the new text (null: unchanged). */
	void button(int field, String label, String tip, java.util.function.UnaryOperator<String> action) {
		buttons.put(field, new TextButton(label, tip, action));
	}

	/* Choices with a button to search their items (long lists, e.g., the web maps) */
	private final java.util.Set<Integer> searchable = new java.util.HashSet<>();

	/** A "Search..." button right of a choice: filters its items by the typed words and selects the chosen one. */
	void searchable(int field) {
		searchable.add(field);
	}

	/* The fields which start a new column (a dialog with many options) */
	private final java.util.Set<Integer> columns = new java.util.HashSet<>();

	/** The next fields in a new column right of the previous ones. */
	void column() {
		columns.add(fields.size());
	}

	/** The field opens with its given value, not the remembered one (the value is still remembered). */
	void fix(int field) {
		fixed.add(field);
	}

	/** Called when a value changes (e.g., to enable fields). */
	/** An area right of the fields, built when the dialog opens (e.g., a map preview). */
	void side(Consumer<Composite> builder) {
		side = builder;
	}

	/** Sets the value of a text field or the item of a choice while the dialog is open. */
	void set(int field, String value) {
		Control c = controls.get(field);
		if (c instanceof Text t && !t.getText().equals(value)) {
			t.setText(value);
		} else if (c instanceof Combo combo) {
			int i = combo.indexOf(value);
			if (i >= 0 && i != combo.getSelectionIndex()) {
				combo.select(i);
				changed();
			}
		}
	}

	void onChange(Consumer<GeoOptionsDialog> c) {
		onChange = c;
	}

	private int add(Field f) {
		fields.add(f);
		return fields.size() - 1;
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText(title);
	}

	/**
	 * macOS: the list of a read-only combo (a native pop-up menu) with the colors
	 * of the system. A theme color of the combo (e.g., the light gray text of a
	 * dark theme) would be used for the items of the menu, which dims them (they
	 * look disabled). The color is removed after the theme styled the widget.
	 */
	static void systemListColors(Combo combo) {
		if (!"cocoa".equals(SWT.getPlatform()) || (combo.getStyle() & SWT.READ_ONLY) == 0) {
			return;
		}
		Runnable reset = () -> {
			if (!combo.isDisposed()) {
				combo.setForeground(null);
			}
		};
		/* After the styling (the theme is applied before the asynchronous runnables of the event loop) */
		combo.getDisplay().asyncExec(reset);
		org.eclipse.swt.widgets.Shell shell = combo.getShell();
		org.eclipse.swt.widgets.Listener shown = e -> combo.getDisplay().asyncExec(reset);
		shell.addListener(SWT.Show, shown);
		combo.addListener(SWT.Dispose, e -> {
			if (!shell.isDisposed()) {
				shell.removeListener(SWT.Show, shown);
			}
		});
		/* Before the menu opens (a later styling, e.g., a theme change) */
		combo.addListener(SWT.MouseDown, e -> reset.run());
		combo.addListener(SWT.FocusIn, e -> reset.run());
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite area = (Composite) super.createDialogArea(parent);
		Composite c = area;
		if (side != null) {
			/* The fields left, the area right */
			area.setLayout(new GridLayout(2, false));
			c = new Composite(area, SWT.NONE);
			c.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, true));
			Composite right = new Composite(area, SWT.NONE);
			right.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
			side.accept(right);
		}
		c.setLayout(new GridLayout(3, false));
		if (message != null) {
			Label m = new Label(c, SWT.WRAP);
			m.setText(message);
			GridData d = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
			d.widthHint = 440;
			m.setLayoutData(d);
		}
		Composite outer = c;
		Composite row = null;
		if (!columns.isEmpty()) {
			/* The columns of fields side by side */
			row = new Composite(c, SWT.NONE);
			GridLayout l = new GridLayout(columns.size() + 1, false);
			l.marginWidth = 0;
			l.marginHeight = 0;
			l.horizontalSpacing = 24;
			row.setLayout(l);
			row.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
			c = column(row);
		}
		for (int n = 0; n < fields.size(); n++) {
			Field f = fields.get(n);
			if (row != null && n > 0 && columns.contains(n)) {
				c = column(row);
			}
			String key = f.label().replaceAll("[^A-Za-z0-9]", "");
			String stored = fixed.contains(n) ? f.value() : prefs.get(key, f.value());
			Control control;
			switch (f.kind()) {
			case CHOICE -> {
				new Label(c, SWT.NONE).setText(f.label());
				Combo combo = new Combo(c, SWT.READ_ONLY);
				systemListColors(combo);
				combo.setItems(f.items());
				int i = combo.indexOf(stored);
				combo.select(i >= 0 ? i : combo.indexOf(f.value()));
				boolean search = searchable.contains(n);
				combo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, search ? 1 : 2, 1));
				combo.addListener(SWT.Selection, e -> changed());
				if (search) {
					Button b = new Button(c, SWT.PUSH);
					b.setText("Search...");
					b.setToolTipText("Search the items by words of their names (e.g., a region or a kind of map)");
					b.addListener(SWT.Selection, e -> searchItems(combo, b));
					combo.setData("browse", b);
					/* Not wider than the other fields with a long list */
					((GridData) combo.getLayoutData()).widthHint = 260;
				}
				control = combo;
			}
			case TEXT -> {
				new Label(c, SWT.NONE).setText(f.label());
				Text t = new Text(c, SWT.BORDER);
				t.setText(stored);
				TextButton tb = buttons.get(n);
				t.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, tb == null ? 2 : 1, 1));
				t.addListener(SWT.Modify, e -> changed());
				if (tb != null) {
					Button b = new Button(c, SWT.PUSH);
					b.setText(tb.label());
					b.setToolTipText(tb.tip());
					b.addListener(SWT.Selection, e -> {
						String v = tb.action().apply(t.getText());
						if (v != null) {
							t.setText(v);
						}
					});
					t.setData("browse", b);
				}
				control = t;
			}
			case FILE -> {
				new Label(c, SWT.NONE).setText(f.label());
				Text t = new Text(c, SWT.BORDER);
				t.setText(stored);
				GridData d = new GridData(SWT.FILL, SWT.CENTER, true, false);
				d.widthHint = 260;
				t.setLayoutData(d);
				t.addListener(SWT.Modify, e -> changed());
				Button b = new Button(c, SWT.PUSH);
				b.setText("Browse...");
				b.addListener(SWT.Selection, e -> {
					FileDialog fd = new FileDialog(getShell(), SWT.OPEN);
					String file = fd.open();
					if (file != null) {
						t.setText(file);
					}
				});
				t.setData("browse", b);
				control = t;
			}
			default -> {
				Button b = new Button(c, SWT.CHECK);
				b.setText(f.label());
				b.setSelection(Boolean.parseBoolean(stored));
				b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
				b.addListener(SWT.Selection, e -> changed());
				control = b;
			}
			}
			if (f.tip() != null) {
				control.setToolTipText(f.tip());
			}
			controls.add(control);
		}
		c = outer;
		status = new Label(c, SWT.WRAP);
		GridData d = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		d.widthHint = 440;
		status.setLayoutData(d);
		getShell().getDisplay().asyncExec(this::changed);
		return area;
	}

	/* A small window below the button: a search field and the items which contain all typed words; Enter, a double click or OK selects */
	private void searchItems(Combo combo, Button button) {
		Shell shell = new Shell(getShell(), SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
		shell.setText("Search");
		shell.setLayout(new GridLayout(2, false));
		Text text = new Text(shell, SWT.BORDER | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
		text.setMessage("Words of the name");
		text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		org.eclipse.swt.widgets.List list = new org.eclipse.swt.widgets.List(shell, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
		GridData ld = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
		ld.heightHint = list.getItemHeight() * 14;
		ld.widthHint = 420;
		list.setLayoutData(ld);
		Label count = new Label(shell, SWT.NONE);
		count.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button ok = new Button(shell, SWT.PUSH);
		ok.setText("Select");
		String[] items = combo.getItems();
		Runnable filter = () -> {
			String[] words = text.getText().strip().toLowerCase(java.util.Locale.ROOT).split("\\s+");
			list.removeAll();
			for (String item : items) {
				String low = item.toLowerCase(java.util.Locale.ROOT);
				boolean all = true;
				for (String w : words) {
					if (!w.isEmpty() && !low.contains(w)) {
						all = false;
						break;
					}
				}
				if (all) {
					list.add(item);
				}
			}
			int i = list.indexOf(combo.getText());
			list.select(i >= 0 ? i : 0);
			list.showSelection();
			count.setText(list.getItemCount() + " of " + items.length);
			ok.setEnabled(list.getItemCount() > 0);
			count.getParent().layout(true);
		};
		Runnable choose = () -> {
			int i = list.getSelectionIndex();
			if (i >= 0) {
				int k = combo.indexOf(list.getItem(i));
				if (k >= 0 && k != combo.getSelectionIndex()) {
					combo.select(k);
					changed();
				}
				shell.close();
			}
		};
		text.addListener(SWT.Modify, e -> filter.run());
		text.addListener(SWT.DefaultSelection, e -> choose.run());
		text.addListener(SWT.KeyDown, e -> {
			/* The arrow keys move in the list while typing */
			int i = list.getSelectionIndex();
			if (e.keyCode == SWT.ARROW_DOWN && i < list.getItemCount() - 1) {
				list.select(i + 1);
				list.showSelection();
				e.doit = false;
			} else if (e.keyCode == SWT.ARROW_UP && i > 0) {
				list.select(i - 1);
				list.showSelection();
				e.doit = false;
			}
		});
		list.addListener(SWT.DefaultSelection, e -> choose.run());
		ok.addListener(SWT.Selection, e -> choose.run());
		shell.setDefaultButton(ok);
		filter.run();
		shell.pack();
		org.eclipse.swt.graphics.Point p = button.toDisplay(0, button.getSize().y);
		org.eclipse.swt.graphics.Rectangle screen = button.getMonitor().getClientArea();
		org.eclipse.swt.graphics.Point size = shell.getSize();
		shell.setLocation(Math.max(screen.x, Math.min(p.x + button.getSize().x - size.x, screen.x + screen.width - size.x)),
				Math.max(screen.y, Math.min(p.y, screen.y + screen.height - size.y)));
		shell.open();
		text.setFocus();
	}

	/* A column of fields (label, field, button) */
	private static Composite column(Composite row) {
		Composite col = new Composite(row, SWT.NONE);
		GridLayout l = new GridLayout(3, false);
		l.marginWidth = 0;
		l.marginHeight = 0;
		col.setLayout(l);
		col.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		return col;
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		super.createButtonsForButtonBar(parent);
		if (okLabel != null) {
			getButton(IDialogConstants.OK_ID).setText(okLabel);
		}
	}

	private void changed() {
		if (onChange != null && !getShell().isDisposed()) {
			onChange.accept(this);
		}
	}

	/** The current value of a field while the dialog is open. */
	String live(int field) {
		Control c = controls.get(field);
		return c instanceof Combo combo ? combo.getText() : c instanceof Text t ? t.getText() : String.valueOf(((Button) c).getSelection());
	}

	/** Enables a field while the dialog is open. */
	void enable(int field, boolean enabled) {
		Control c = controls.get(field);
		c.setEnabled(enabled);
		if (c.getData("browse") instanceof Button b) {
			b.setEnabled(enabled);
		}
	}

	/** A message below the fields (e.g., an error) while the dialog is open. */
	void setStatus(String text) {
		status.setText(text == null ? "" : text);
		status.getParent().layout(true);
	}

	@Override
	protected void okPressed() {
		values.clear();
		for (int i = 0; i < fields.size(); i++) {
			String v = live(i);
			values.add(v);
			prefs.put(fields.get(i).label().replaceAll("[^A-Za-z0-9]", ""), v);
		}
		super.okPressed();
	}

	/** The value of a field after OK. */
	String get(int field) {
		return values.get(field).trim();
	}

	boolean bool(int field) {
		return Boolean.parseBoolean(values.get(field));
	}

	/** The index of a choice after OK. */
	int index(int field) {
		String[] items = fields.get(field).items();
		for (int i = 0; i < items.length; i++) {
			if (items[i].equals(values.get(field))) {
				return i;
			}
		}
		return 0;
	}

	/** A number after OK, the default if empty or invalid. */
	double number(int field, double def) {
		try {
			return Double.parseDouble(get(field).replace(',', '.'));
		} catch (NumberFormatException e) {
			return def;
		}
	}
}
