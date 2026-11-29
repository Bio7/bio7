package com.eco.bio7.ijmacro.editor.actions.color;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * The named colors of ImageJ (setColor("orange"), setForegroundColor, the
 * overlays): the chosen name replaces the color of the string in the editor.
 */
public class OpenColorNameDialog extends Action {

	/** The color names of ImageJ (ij.plugin.Colors) with their values. */
	public static final String[][] COLORS = { { "black", "#000000" }, { "white", "#FFFFFF" }, { "red", "#FF0000" }, { "green", "#00FF00" },
			{ "blue", "#0000FF" }, { "yellow", "#FFFF00" }, { "cyan", "#00FFFF" }, { "magenta", "#FF00FF" }, { "orange", "#FFC800" },
			{ "pink", "#FFAFAF" }, { "gray", "#808080" }, { "lightgray", "#C0C0C0" }, { "darkgray", "#404040" } };

	private final int offset;
	private final int length;
	private final String current;

	public OpenColorNameDialog(String text, int offset, int length, String current) {
		super(text);
		this.offset = offset;
		this.length = length;
		this.current = current;
		setToolTipText("The named colors of ImageJ");
	}

	/** The value (#RRGGBB) of a color name of ImageJ or null. */
	public static String hexOf(String name) {
		for (String[] c : COLORS) {
			if (c[0].equalsIgnoreCase(name)) {
				return c[1];
			}
		}
		return null;
	}

	@Override
	public void run() {
		IEditorPart part = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().getActiveEditor();
		if (!(part instanceof ITextEditor editor)) {
			return;
		}
		IDocument doc = editor.getDocumentProvider().getDocument(editor.getEditorInput());
		Shell shell = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
		Map<String, Image> images = new HashMap<>();
		LabelProvider labels = new LabelProvider() {
			@Override
			public Image getImage(Object element) {
				return images.computeIfAbsent((String) element, name -> {
					String h = hexOf(name);
					Image image = new Image(shell.getDisplay(), 16, 16);
					GC gc = new GC(image);
					Color fill = new Color(Integer.parseInt(h.substring(1, 3), 16), Integer.parseInt(h.substring(3, 5), 16), Integer.parseInt(h.substring(5, 7), 16));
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
				return element + "   " + hexOf((String) element);
			}
		};
		String[] names = new String[COLORS.length];
		for (int i = 0; i < COLORS.length; i++) {
			names[i] = COLORS[i][0];
		}
		ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, labels);
		dialog.setTitle("ImageJ Colors");
		dialog.setMessage("A named color of ImageJ (type to filter):");
		dialog.setElements(names);
		dialog.setMultipleSelection(false);
		if (current != null && hexOf(current) != null) {
			dialog.setInitialSelections(current.toLowerCase(java.util.Locale.ROOT));
		}
		try {
			if (dialog.open() == Window.OK && dialog.getFirstResult() instanceof String name) {
				doc.replace(offset, length, name);
			}
		} catch (BadLocationException e) {
			/* The document has changed */
		} finally {
			images.values().forEach(Image::dispose);
		}
	}
}
