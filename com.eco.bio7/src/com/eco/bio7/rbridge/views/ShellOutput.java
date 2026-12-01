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
package com.eco.bio7.rbridge.views;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.filesystem.EFS;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Cursor;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * The output of the R-Shell and the Python-Shell: colors for the echoed code
 * (>>> and ... lines), errors and warnings (also the error stream of Python),
 * the run time; file references of errors (e.g., File "script.py", line 12 or
 * script.R:12:5) are links which open the file at the line.
 */
public final class ShellOutput {

	/* File references: the file (group 1) and the line (group 2) */
	private static final Pattern[] LINKS = { Pattern.compile("File \"([^\"<>]+)\", line (\\d+)"),
			Pattern.compile("at ([^\\s#\"']+\\.[Rr])#(\\d+)"),
			Pattern.compile("((?:[A-Za-z]:)?[^\\s:\"'()<>]+\\.(?:[Rr]|py|ijm|java|groovy|js)):(\\d+)(?::\\d+)?") };
	private static final Pattern ERROR = Pattern.compile("^(Traceback \\(most recent call last\\):|\\s*File \".*\", line \\d+.*"
			+ "|[A-Za-z_][\\w.]*(Error|Exception|Exit|Interrupt)(:.*)?$|Error\\b.*|Fehler\\b.*|Erreur\\b.*).*");
	private static final Pattern WARNING = Pattern.compile("^([A-Za-z_][\\w.]*Warning(:.*)?|Warning\\b.*|Warnmeldung.*|Warnung\\b.*|Warnings?:.*)$");
	private static final Pattern TIME = Pattern.compile("^\\(\\d+(\\.\\d+)? s\\)$");

	private final StyledText output;
	/* The ranges of the error stream (offset, length) */
	private final List<int[]> errorRanges = new ArrayList<>();
	/* Whether a referenced file exists (paths are tested once) */
	private final Map<String, File> files = new HashMap<>();

	private ShellOutput(StyledText output) {
		this.output = output;
	}

	/**
	 * Installs the colors and links in the output of a shell.
	 *
	 * @param output the output (read only)
	 * @return the styles of the output (e.g., for the error stream)
	 */
	public static ShellOutput install(StyledText output) {
		ShellOutput o = new ShellOutput(output);
		output.addLineStyleListener(e -> e.styles = o.styles(e.lineOffset, e.lineText));
		/* A cleared output (setText): the ranges of the errors are removed */
		output.addExtendedModifyListener(e -> {
			if (e.start == 0 && e.replacedText.length() > 0) {
				o.errorRanges.clear();
			}
		});
		Cursor hand = output.getDisplay().getSystemCursor(SWT.CURSOR_HAND);
		output.addListener(SWT.MouseMove, e -> {
			Link link = o.linkAt(e.x, e.y);
			output.setCursor(link != null ? hand : null);
		});
		output.addListener(SWT.MouseUp, e -> {
			if (e.button != 1 || output.getSelectionCount() > 0) {
				return;
			}
			Link link = o.linkAt(e.x, e.y);
			if (link != null) {
				open(link.file(), link.line());
			}
		});
		return o;
	}

	/**
	 * Appends text of the error stream (shown in the color of errors).
	 *
	 * @param text the text
	 */
	public void appendError(String text) {
		int start = output.getCharCount();
		output.append(text);
		errorRanges.add(new int[] { start, text.length() });
		output.redrawRange(start, text.length(), false);
	}

	/** Appends the run time of an evaluation if it took at least half a second (e.g., "(1.25 s)"). */
	public void appendTime(long nanos) {
		double seconds = nanos / 1e9;
		if (seconds < 0.5 || output.isDisposed()) {
			return;
		}
		String text = output.getCharCount() > 0 && !output.getText().endsWith("\n") ? "\n" : "";
		output.append(text + String.format(java.util.Locale.ROOT, "(%.2f s)", seconds) + "\n");
		output.setTopIndex(output.getLineCount() - 1);
	}

	private record Link(int start, int length, File file, int line) {
	}

	/* The links of a line (only files which exist) */
	private List<Link> links(int lineOffset, String line) {
		List<Link> links = new ArrayList<>();
		for (Pattern p : LINKS) {
			Matcher m = p.matcher(line);
			while (m.find()) {
				File f = file(m.group(1));
				if (f != null) {
					boolean overlaps = false;
					for (Link l : links) {
						overlaps |= m.start() < l.start() - lineOffset + l.length() && l.start() - lineOffset < m.end();
					}
					if (!overlaps) {
						links.add(new Link(lineOffset + m.start(), m.end() - m.start(), f, Integer.parseInt(m.group(2))));
					}
				}
			}
		}
		return links;
	}

	private File file(String path) {
		return files.computeIfAbsent(path, p -> {
			File f = new File(p.startsWith("~") ? System.getProperty("user.home") + p.substring(1) : p);
			if (!f.isAbsolute()) {
				f = new File(System.getProperty("user.dir"), p);
			}
			return f.isFile() ? f : null;
		});
	}

	private Link linkAt(int x, int y) {
		int offset;
		try {
			offset = output.getOffsetAtPoint(new Point(x, y));
		} catch (IllegalArgumentException e) {
			return null;
		}
		if (offset < 0) {
			return null;
		}
		int lineIndex = output.getLineAtOffset(offset);
		int lineOffset = output.getOffsetAtLine(lineIndex);
		for (Link l : links(lineOffset, output.getLine(lineIndex))) {
			if (offset >= l.start() && offset < l.start() + l.length()) {
				return l;
			}
		}
		return null;
	}

	/* The styles of a line: code, errors, warnings, the time, the error stream and links */
	private StyleRange[] styles(int lineOffset, String line) {
		int n = line.length();
		if (n == 0) {
			return new StyleRange[0];
		}
		boolean dark = isDark();
		Color[] fg = new Color[n];
		boolean[] underline = new boolean[n];
		Color lineColor = null;
		if (line.startsWith(">>> ") || line.startsWith("... ")) {
			lineColor = dark ? new Color(0x6C, 0xB6, 0xFF) : new Color(0x00, 0x33, 0xB3);
		} else if (ERROR.matcher(line).matches()) {
			lineColor = errorColor(dark);
		} else if (WARNING.matcher(line).matches()) {
			lineColor = dark ? new Color(0xE0, 0xA0, 0x40) : new Color(0xB2, 0x6A, 0x00);
		} else if (TIME.matcher(line).matches()) {
			lineColor = dark ? new Color(0x90, 0x90, 0x90) : new Color(0x80, 0x80, 0x80);
		}
		if (lineColor != null) {
			java.util.Arrays.fill(fg, lineColor);
		}
		Color streamError = errorColor(dark);
		for (int[] r : errorRanges) {
			int from = Math.max(r[0], lineOffset) - lineOffset;
			int to = Math.min(r[0] + r[1], lineOffset + n) - lineOffset;
			for (int k = from; k < to; k++) {
				fg[k] = streamError;
			}
		}
		Color linkColor = dark ? new Color(0x58, 0xA6, 0xFF) : new Color(0x1A, 0x55, 0xC9);
		for (Link l : links(lineOffset, line)) {
			for (int k = l.start() - lineOffset; k < l.start() - lineOffset + l.length() && k < n; k++) {
				fg[k] = linkColor;
				underline[k] = true;
			}
		}
		List<StyleRange> ranges = new ArrayList<>();
		int k = 0;
		while (k < n) {
			if (fg[k] == null && !underline[k]) {
				k++;
				continue;
			}
			int start = k;
			while (k < n && fg[k] == fg[start] && underline[k] == underline[start]) {
				k++;
			}
			StyleRange r = new StyleRange(lineOffset + start, k - start, fg[start], null);
			r.underline = underline[start];
			ranges.add(r);
		}
		return ranges.toArray(new StyleRange[0]);
	}

	private static Color errorColor(boolean dark) {
		return dark ? new Color(0xF4, 0x70, 0x67) : new Color(0xC6, 0x28, 0x28);
	}

	private boolean isDark() {
		RGB bg = output.getBackground().getRGB();
		return (bg.red * 299 + bg.green * 587 + bg.blue * 114) / 1000 < 128;
	}

	/* Opens a file in an editor of Bio7 at a line */
	private static void open(File file, int line) {
		try {
			IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
			IEditorPart part = IDE.openEditorOnFileStore(page, EFS.getLocalFileSystem().getStore(file.toURI()));
			if (part instanceof ITextEditor editor && line > 0) {
				IDocument doc = editor.getDocumentProvider().getDocument(editor.getEditorInput());
				if (doc != null && line <= doc.getNumberOfLines()) {
					editor.selectAndReveal(doc.getLineOffset(line - 1), doc.getLineLength(line - 1));
				}
			}
		} catch (org.eclipse.ui.PartInitException | BadLocationException e) {
			/* The file cannot be opened */
		}
	}
}
