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
package com.eco.bio7.pythonedit.analysis;

import org.eclipse.core.resources.IMarker;
import org.eclipse.jface.text.AbstractInformationControl;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IInformationControlCreator;
import org.eclipse.jface.text.IInformationControlExtension2;
import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

/**
 * The hover of a marker: the message and the quick fixes as links (a click
 * applies the fix). The hover becomes sticky after a moment.
 */
public class FixesInformationControl extends AbstractInformationControl implements IInformationControlExtension2 {

	/** The input: the marker and the document of the fixes. */
	public record Input(PythonFixes.MarkerFixes fixes, IDocument document) {
	}

	/** The input of the debugger: the expression and its description (the first line: type and size). */
	public record DebugValue(String expression, String value) {
	}

	private Composite content;
	private Object input;

	public FixesInformationControl(Shell parent, boolean sticky) {
		super(parent, sticky);
		create();
	}

	@Override
	protected void createContent(Composite parent) {
		content = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(2, false);
		layout.marginWidth = 8;
		layout.marginHeight = 6;
		content.setLayout(layout);
		content.setForeground(parent.getForeground());
		content.setBackground(parent.getBackground());
	}

	@Override
	public void setInput(Object value) {
		input = value instanceof Input || value instanceof DebugValue || value instanceof PythonColors.Color || value instanceof com.eco.bio7.util.PathHover.PathString
				|| value instanceof String s && !s.isBlank() ? value : null;
		for (Control c : content.getChildren()) {
			c.dispose();
		}
		if (input == null) {
			return;
		}
		if (input instanceof String text) {
			/* The help and the values (a text) */
			org.eclipse.swt.widgets.Text t = new org.eclipse.swt.widgets.Text(content, SWT.MULTI | SWT.READ_ONLY | SWT.WRAP);
			t.setText(text);
			t.setFont(org.eclipse.jface.resource.JFaceResources.getTextFont());
			GridData gd = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
			gd.widthHint = Math.min(620, Math.max(200, text.lines().mapToInt(String::length).max().orElse(40) * 8));
			t.setLayoutData(gd);
			t.setForeground(content.getForeground());
			t.setBackground(content.getBackground());
			content.layout(true, true);
			return;
		}
		if (input instanceof DebugValue dv) {
			debugValue(dv);
			return;
		}
		if (input instanceof PythonColors.Color c) {
			color(c);
			return;
		}
		if (input instanceof com.eco.bio7.util.PathHover.PathString p) {
			/* A path: the file and directory dialogs, open */
			com.eco.bio7.util.PathInformationControl.render(content, p, this::dispose);
			return;
		}
		Input in = (Input) input;
		PythonFixes.MarkerFixes fixes = in.fixes();
		Label icon = new Label(content, SWT.NONE);
		String image = fixes.severity() == IMarker.SEVERITY_ERROR ? ISharedImages.IMG_OBJS_ERROR_TSK
				: fixes.severity() == IMarker.SEVERITY_WARNING ? ISharedImages.IMG_OBJS_WARN_TSK : ISharedImages.IMG_OBJS_INFO_TSK;
		icon.setImage(PlatformUI.getWorkbench().getSharedImages().getImage(image));
		Label message = new Label(content, SWT.WRAP);
		message.setText(fixes.message());
		message.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		if (!fixes.proposals().isEmpty()) {
			Label header = new Label(content, SWT.NONE);
			header.setText(fixes.proposals().size() == 1 ? "Quick fix:" : fixes.proposals().size() + " quick fixes:");
			header.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
			for (ICompletionProposal p : fixes.proposals()) {
				new Label(content, SWT.NONE);
				Link link = new Link(content, SWT.NONE);
				link.setText("<a>" + p.getDisplayString().replace("&", "&&").replace("<", "&lt;") + "</a>");
				link.addListener(SWT.Selection, _ -> {
					IDocument doc = in.document();
					dispose();
					p.apply(doc);
				});
			}
		}
		for (Control c : content.getChildren()) {
			c.setForeground(content.getForeground());
			c.setBackground(content.getBackground());
		}
		content.layout(true, true);
	}

	/* The value of the debugger: the expression with type and size, the value, the actions (in the enriched hover) */
	private void debugValue(DebugValue dv) {
		String v = dv.value();
		int nl = v.indexOf('\n');
		String head = nl < 0 ? v : v.substring(0, nl);
		String body = nl < 0 ? "" : v.substring(nl + 1);
		Label title = new Label(content, SWT.NONE);
		title.setText(dv.expression() + " : " + head);
		title.setFont(org.eclipse.jface.resource.JFaceResources.getFontRegistry().getBold(org.eclipse.jface.resource.JFaceResources.DIALOG_FONT));
		title.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		if (!body.isEmpty()) {
			org.eclipse.swt.widgets.Text t = new org.eclipse.swt.widgets.Text(content, SWT.MULTI | SWT.READ_ONLY);
			t.setText(body);
			t.setFont(org.eclipse.jface.resource.JFaceResources.getTextFont());
			t.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));
		}
		Composite links = new Composite(content, SWT.NONE);
		org.eclipse.swt.layout.RowLayout row = new org.eclipse.swt.layout.RowLayout();
		row.spacing = 14;
		row.marginLeft = row.marginRight = row.marginTop = 0;
		links.setLayout(row);
		links.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
		for (String[] a : new String[][] { { "workspace", "Copy to Python Workspace" }, { "table", "Open in Table" }, { "imagej", "Open in ImageJ" } }) {
			Link link = new Link(links, SWT.NONE);
			link.setText("<a>" + a[1] + "</a>");
			link.setToolTipText(dv.expression().matches("[A-Za-z_][A-Za-z0-9_]*") ? "As '" + dv.expression() + "' in the workspace of Python"
					: "As 'debug_value' in the workspace of Python");
			link.addListener(SWT.Selection, _ -> {
				java.util.function.BiConsumer<String, String> action = PythonEditorSupport.debugAction;
				dispose();
				if (action != null) {
					action.accept(a[0], dv.expression());
				}
			});
		}
		colors(content);
		colors(links);
		content.layout(true, true);
	}

	/* A color: a field with the color, the hex value and the RGB values */
	private void color(PythonColors.Color c) {
		int r = Integer.parseInt(c.hex().substring(1, 3), 16), g = Integer.parseInt(c.hex().substring(3, 5), 16), b = Integer.parseInt(c.hex().substring(5, 7), 16);
		/* A canvas which paints the color (the theme replaces the background of a label) */
		org.eclipse.swt.widgets.Canvas field = new org.eclipse.swt.widgets.Canvas(content, SWT.BORDER);
		org.eclipse.swt.graphics.Color swatch = new org.eclipse.swt.graphics.Color(r, g, b);
		field.addPaintListener(e -> {
			e.gc.setBackground(swatch);
			e.gc.fillRectangle(field.getClientArea());
		});
		GridData gd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
		gd.widthHint = 56;
		gd.heightHint = 32;
		field.setLayoutData(gd);
		Label text = new Label(content, SWT.NONE);
		text.setText(c.text() + "\n" + c.hex() + "   RGB " + r + ", " + g + ", " + b + (c.alpha() < 255 ? "   alpha " + c.alpha() : ""));
		/* The color dialogs (as in the R editor): the chosen color replaces the color in the string */
		if (c.document() != null && c.offset() >= 0) {
			Composite links = new Composite(content, SWT.NONE);
			org.eclipse.swt.layout.RowLayout row = new org.eclipse.swt.layout.RowLayout();
			row.spacing = 14;
			row.marginLeft = row.marginRight = row.marginTop = 0;
			links.setLayout(row);
			links.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
			Link choose = new Link(links, SWT.NONE);
			choose.setText("<a>Choose a Color...</a>");
			choose.setToolTipText("The color dialog: the color as hex value");
			choose.addListener(SWT.Selection, _ -> {
				org.eclipse.swt.widgets.Display display = choose.getDisplay();
				dispose();
				com.eco.bio7.util.PathInformationControl.runActivated(display, () -> chooseColor(c, r, g, b));
			});
			Link named = new Link(links, SWT.NONE);
			named.setText("<a>Matplotlib Colors...</a>");
			named.setToolTipText("The named colors of matplotlib");
			named.addListener(SWT.Selection, _ -> {
				org.eclipse.swt.widgets.Display display = named.getDisplay();
				dispose();
				com.eco.bio7.util.PathInformationControl.runActivated(display, () -> chooseNamedColor(c));
			});
			colors(links);
		}
		colors(content);
		field.redraw();
		content.layout(true, true);
	}

	/* The color dialog: the chosen color as hex value (#RRGGBB, the alpha of #RRGGBBAA kept, the case of the text) */
	private static void chooseColor(PythonColors.Color c, int r, int g, int b) {
		Shell shell = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
		com.eco.bio7.util.ThemedColorDialog dialog = new com.eco.bio7.util.ThemedColorDialog(shell);
		dialog.setRGB(new org.eclipse.swt.graphics.RGB(r, g, b));
		dialog.setText("Choose a Color");
		org.eclipse.swt.graphics.RGB rgb = dialog.open();
		if (rgb == null) {
			return;
		}
		String hex = String.format("#%02X%02X%02X", rgb.red, rgb.green, rgb.blue);
		if (c.alpha() < 255 || c.text().length() == 5 || c.text().length() == 9) {
			hex += String.format("%02X", c.alpha());
		}
		boolean lower = c.text().startsWith("#") && c.text().equals(c.text().toLowerCase(java.util.Locale.ROOT));
		replace(c, lower ? hex.toLowerCase(java.util.Locale.ROOT) : hex);
	}

	/* The named colors of matplotlib with their color: the chosen name */
	private static void chooseNamedColor(PythonColors.Color c) {
		Shell shell = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
		String[] names = PythonColors.names();
		java.util.Map<String, org.eclipse.swt.graphics.Image> images = new java.util.HashMap<>();
		java.util.List<String> items = new java.util.ArrayList<>();
		for (int i = 0; i < names.length; i += 2) {
			items.add(names[i]);
		}
		org.eclipse.jface.viewers.LabelProvider labels = new org.eclipse.jface.viewers.LabelProvider() {
			@Override
			public org.eclipse.swt.graphics.Image getImage(Object element) {
				return images.computeIfAbsent((String) element, name -> {
					PythonColors.Color color = PythonColors.of(name);
					org.eclipse.swt.graphics.Image image = new org.eclipse.swt.graphics.Image(shell.getDisplay(), 16, 16);
					org.eclipse.swt.graphics.GC gc = new org.eclipse.swt.graphics.GC(image);
					String h = color != null ? color.hex() : "#000000";
					org.eclipse.swt.graphics.Color fill = new org.eclipse.swt.graphics.Color(Integer.parseInt(h.substring(1, 3), 16), Integer.parseInt(h.substring(3, 5), 16),
							Integer.parseInt(h.substring(5, 7), 16));
					gc.setBackground(fill);
					gc.fillRectangle(0, 0, 16, 16);
					gc.setForeground(shell.getDisplay().getSystemColor(SWT.COLOR_GRAY));
					gc.drawRectangle(0, 0, 15, 15);
					gc.dispose();
					return image;
				});
			}

			@Override
			public String getText(Object element) {
				PythonColors.Color color = PythonColors.of((String) element);
				return element + (color != null ? "   " + color.hex() : "");
			}
		};
		org.eclipse.ui.dialogs.ElementListSelectionDialog dialog = new org.eclipse.ui.dialogs.ElementListSelectionDialog(shell, labels);
		dialog.setTitle("Matplotlib Colors");
		dialog.setMessage("A named color of matplotlib (type to filter):");
		dialog.setElements(items.toArray());
		dialog.setMultipleSelection(false);
		if (items.contains(c.text().toLowerCase(java.util.Locale.ROOT))) {
			dialog.setInitialSelections(c.text().toLowerCase(java.util.Locale.ROOT));
		}
		try {
			if (dialog.open() == org.eclipse.jface.window.Window.OK && dialog.getFirstResult() instanceof String name) {
				replace(c, name);
			}
		} finally {
			for (org.eclipse.swt.graphics.Image image : images.values()) {
				image.dispose();
			}
		}
	}

	/* Replaces the color text in the document (if it is still there) */
	private static void replace(PythonColors.Color c, String value) {
		try {
			if (c.document().get(c.offset(), c.length()).equals(c.text())) {
				c.document().replace(c.offset(), c.length(), value);
			}
		} catch (org.eclipse.jface.text.BadLocationException e) {
			/* The document has changed */
		}
	}

	private void colors(Composite parent) {
		for (Control c : parent.getChildren()) {
			c.setForeground(content.getForeground());
			c.setBackground(content.getBackground());
		}
	}

	@Override
	public void setInformation(String information) {
		setInput(information);
	}

	@Override
	public boolean hasContents() {
		return input != null;
	}

	@Override
	public Point computeSizeHint() {
		Point size = content.computeSize(SWT.DEFAULT, SWT.DEFAULT, true);
		Rectangle trim = computeTrim();
		return new Point(Math.min(size.x + trim.width, input instanceof DebugValue ? 900 : 640), size.y + trim.height);
	}

	@Override
	public void setForegroundColor(org.eclipse.swt.graphics.Color foreground) {
		super.setForegroundColor(foreground);
		content.setForeground(foreground);
	}

	@Override
	public void setBackgroundColor(org.eclipse.swt.graphics.Color background) {
		super.setBackgroundColor(background);
		content.setBackground(background);
	}

	@Override
	public IInformationControlCreator getInformationPresenterControlCreator() {
		return parent -> new FixesInformationControl(parent, true);
	}
}
