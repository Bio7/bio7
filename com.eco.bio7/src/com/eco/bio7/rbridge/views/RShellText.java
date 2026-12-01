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

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Composite;

/**
 * The input of the R-Shell: a StyledText (single line) with the methods of the
 * SWT Text which the R-Shell uses ({@link #getCaretPosition()},
 * {@link #getText(int, int)} and {@link #insert(String)} as for a Text), the
 * highlighting of the matching (or enclosing) brackets as in the R editor and
 * the selection of the enclosing brackets ({@link #selectEnclosing()}).
 * <p>
 * Brackets in strings and comments are ignored.
 */
public class RShellText extends StyledText {

	/* The offsets of the highlighted brackets or null */
	private int[] highlighted;
	/* The language of the syntax colors ("r", "python") or null (none) */
	private String language;
	/* The text of the last styles (the styles are set again if it changed) */
	private String styledText;
	/* The maximal number of lines of a growing input (0: the height is not changed) */
	private int maxLines;
	/* An update of the brackets is scheduled (see scheduleBrackets) */
	private boolean scheduled;

	public RShellText(Composite parent, int style) {
		super(parent, style);
		/* A scrollbar only if the text has more lines than are visible (see setGrowing) */
		setAlwaysShowScrollBars(false);
		/*
		 * A light theme: white like the text fields (no CSS rule of Text or StyledText
		 * matches this subclass, it had the grey background of the view). The CSS of a
		 * dark or custom theme sets its colors later (see CustomTheme and e4-dark_bio7.css).
		 */
		if (!com.eco.bio7.util.Util.isDarkTheme()) {
			setBackground(getDisplay().getSystemColor(SWT.COLOR_LIST_BACKGROUND));
			setForeground(getDisplay().getSystemColor(SWT.COLOR_LIST_FOREGROUND));
		}
		addCaretListener(e -> scheduleBrackets());
		/* After an edit the styles moved with the text: set again */
		addModifyListener(e -> {
			highlighted = null;
			scheduleBrackets();
		});
		/*
		 * Return doesn't traverse (to a default button), the key event reaches the
		 * listeners (evaluation of the input)
		 */
		addListener(SWT.Traverse, e -> {
			if (e.detail == SWT.TRAVERSE_RETURN) {
				e.doit = false;
			}
		});
		/*
		 * StyledText doesn't insert a line break for Return itself (before the key
		 * listeners): the shells evaluate with Return and insert one line break with
		 * Shift+Return (else Shift+Return gave two line breaks and Return a line break
		 * at the caret before the evaluation)
		 */
		addVerifyKeyListener(e -> {
			if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
				e.doit = false;
			}
		});
	}

	/**
	 * Colors keywords, strings, numbers and comments of the language.
	 *
	 * @param language "r", "python" or null (no colors)
	 */
	public void setSyntax(String language) {
		this.language = language;
		styledText = null;
		scheduleBrackets();
	}

	/**
	 * The input grows with its lines (e.g., Shift+Return) up to maxLines (then it
	 * scrolls) and is one line high again when it has one line (e.g., after the
	 * evaluation). The input must be in a GridLayout and have the style SWT.MULTI.
	 *
	 * @param maxLines the maximal number of visible lines
	 */
	public void setGrowing(int maxLines) {
		if (this.maxLines <= 0) {
			addModifyListener(e -> updateHeight());
		}
		setMaxLines(maxLines);
	}

	/**
	 * Changes the maximal number of visible lines of a growing input (e.g., after
	 * a change of the preference).
	 *
	 * @param maxLines the maximal number of visible lines (at least 1)
	 */
	public void setMaxLines(int maxLines) {
		this.maxLines = Math.max(1, maxLines);
		updateHeight();
	}

	/** Adapts the height to the lines (see setGrowing), e.g., after a change of the font. */
	public void updateHeight() {
		if (maxLines <= 0 || isDisposed() || !(getLayoutData() instanceof org.eclipse.swt.layout.GridData data)) {
			return;
		}
		int lines = Math.max(1, Math.min(getLineCount(), maxLines));
		/* The height of one line of a field (also the minimal height of the system) and more lines */
		org.eclipse.swt.graphics.Rectangle trim = computeTrim(0, 0, 0, 0);
		int oneLine = Math.max(getLineHeight() + trim.height + getTopMargin() + getBottomMargin(), singleLineHeight());
		int height = oneLine + (lines - 1) * getLineHeight();
		if (data.heightHint != height) {
			data.heightHint = height;
			getParent().layout(true);
		}
		/* The caret stays visible (scrolling after maxLines) */
		showSelection();
	}

	private int singleLineHeight = -1;

	/* The height of a text field of the system (the minimum, as Util.updateTextHeight) */
	private int singleLineHeight() {
		if (singleLineHeight < 0) {
			org.eclipse.swt.widgets.Text temp = new org.eclipse.swt.widgets.Text(getParent(), SWT.BORDER);
			temp.setFont(getFont());
			singleLineHeight = temp.computeSize(SWT.DEFAULT, SWT.DEFAULT).y;
			temp.dispose();
		}
		return singleLineHeight;
	}

	@Override
	public void setFont(org.eclipse.swt.graphics.Font font) {
		super.setFont(font);
		singleLineHeight = -1;
		updateHeight();
	}

	/** The line of the caret is the first line (e.g., the history with the Up key). */
	public boolean isCaretOnFirstLine() {
		return getLineAtOffset(getCaretOffset()) == 0;
	}

	/** The line of the caret is the last line (e.g., the history with the Down key). */
	public boolean isCaretOnLastLine() {
		return getLineAtOffset(getCaretOffset()) == getLineCount() - 1;
	}

	@Override
	protected void checkSubclass() {
		/* Subclassing of StyledText is allowed here */
	}

	/* ---------------- The methods of Text ---------------- */

	/** The caret offset (as Text.getCaretPosition()). */
	public int getCaretPosition() {
		return getCaretOffset();
	}

	/**
	 * The text from start to end (inclusive) as Text.getText(int, int): the range is
	 * clamped to the text, an empty range gives "" (no exception).
	 */
	@Override
	public String getText(int start, int end) {
		int length = getCharCount();
		int s = Math.max(0, start);
		int e = Math.min(length - 1, end);
		if (s > e) {
			return "";
		}
		return super.getText(s, e);
	}

	/** Replaces the selection with the string; the caret is behind it (as Text.insert(String)). */
	@Override
	public void insert(String string) {
		int start = getSelection().x;
		super.insert(string);
		setSelection(start + string.length());
	}

	/* ---------------- Brackets ---------------- */

	/**
	 * The offsets of the brackets at the caret: the bracket before (or after) the
	 * caret and its partner, else the innermost brackets which enclose the caret;
	 * null if there are none.
	 */
	public int[] getBracketPair() {
		return bracketsAt(getText(), getCaretOffset());
	}

	/**
	 * Selects the content of the innermost brackets which enclose the selection; if
	 * the content is already selected, the brackets too (repeated: the next outer
	 * ones).
	 *
	 * @return false if there are no enclosing brackets
	 */
	public boolean selectEnclosing() {
		String s = getText();
		int[] partner = partners(s);
		Point sel = getSelection();
		int bestStart = -1;
		int bestEnd = -1;
		for (int open = 0; open < s.length(); open++) {
			int close = partner[open];
			if (close <= open) {
				continue;
			}
			/* The content and the brackets with the content */
			int[][] regions = { { open + 1, close }, { open, close + 1 } };
			for (int[] r : regions) {
				boolean contains = r[0] <= sel.x && sel.y <= r[1];
				boolean larger = r[1] - r[0] > sel.y - sel.x;
				if (contains && larger && (bestStart < 0 || r[1] - r[0] < bestEnd - bestStart)) {
					bestStart = r[0];
					bestEnd = r[1];
				}
			}
		}
		if (bestStart < 0) {
			return false;
		}
		setSelection(bestStart, bestEnd);
		return true;
	}

	/*
	 * After the event: the caret event is also sent during setText() (in
	 * StyledText.reset(), before the layout and the styles are reset), then
	 * setStyleRanges() uses the old layout with the new content (e.g.,
	 * IllegalArgumentException in StyledTextRenderer.hasLink: an offset of the old
	 * text). Several events give one update.
	 */
	private void scheduleBrackets() {
		if (scheduled || isDisposed()) {
			return;
		}
		scheduled = true;
		getDisplay().asyncExec(() -> {
			scheduled = false;
			updateBrackets();
		});
	}

	/*
	 * The brackets get a soft background (no frame on the characters: readable,
	 * also for an empty pair like '()'), the tokens the colors of the language
	 * (see setSyntax)
	 */
	private void updateBrackets() {
		if (isDisposed()) {
			return;
		}
		int[] old = highlighted;
		int[] now = getBracketPair();
		String text = getText();
		if (Arrays.equals(old, now) && text.equals(styledText)) {
			return;
		}
		highlighted = now;
		styledText = text;
		int n = text.length();
		Color[] foreground = new Color[n];
		boolean[] bold = new boolean[n];
		boolean[] italic = new boolean[n];
		if (language != null) {
			boolean dark = isDark();
			for (ShellSyntax.Token t : ShellSyntax.tokens(text, language)) {
				Color color = color(t.kind(), dark);
				for (int k = t.start(); k < t.start() + t.length() && k < n; k++) {
					foreground[k] = color;
					bold[k] = t.kind() == ShellSyntax.Kind.KEYWORD;
					italic[k] = t.kind() == ShellSyntax.Kind.COMMENT;
				}
			}
		}
		Color[] background = new Color[n];
		if (now != null) {
			Color b = bracketBackground();
			for (int k : now) {
				if (k >= 0 && k < n) {
					background[k] = b;
				}
			}
		}
		/* The runs of equal styles */
		java.util.List<StyleRange> ranges = new java.util.ArrayList<>();
		int k = 0;
		while (k < n) {
			if (foreground[k] == null && background[k] == null) {
				k++;
				continue;
			}
			int start = k;
			while (k < n && foreground[k] == foreground[start] && background[k] == background[start] && bold[k] == bold[start]
					&& italic[k] == italic[start]) {
				k++;
			}
			StyleRange r = new StyleRange(start, k - start, foreground[start], background[start]);
			r.fontStyle = (bold[start] ? SWT.BOLD : 0) | (italic[start] ? SWT.ITALIC : 0);
			ranges.add(r);
		}
		setStyleRanges(ranges.toArray(new StyleRange[0]));
	}

	private boolean isDark() {
		RGB bg = getBackground().getRGB();
		return (bg.red * 299 + bg.green * 587 + bg.blue * 114) / 1000 < 128;
	}

	/* The colors of the tokens (as the editors: light and dark theme) */
	private static Color color(ShellSyntax.Kind kind, boolean dark) {
		return switch (kind) {
		case KEYWORD -> dark ? new Color(0xCC, 0x78, 0x32) : new Color(0x7F, 0x00, 0x55);
		case STRING -> dark ? new Color(0x6A, 0xAB, 0x73) : new Color(0x2A, 0x00, 0xFF);
		case NUMBER -> dark ? new Color(0x68, 0x97, 0xBB) : new Color(0x09, 0x86, 0x58);
		case COMMENT -> dark ? new Color(0x80, 0x80, 0x80) : new Color(0x3F, 0x7F, 0x5F);
		};
	}

	/* The background of the field, a bit lighter (dark theme) or darker (light theme) */
	private Color bracketBackground() {
		RGB bg = getBackground().getRGB();
		if (isDark()) {
			return new Color(blend(bg.red, 255, 0.22), blend(bg.green, 255, 0.22), blend(bg.blue, 255, 0.22));
		}
		return new Color(blend(bg.red, 0, 0.14), blend(bg.green, 0, 0.14), blend(bg.blue, 0, 0.14));
	}

	private static int blend(int from, int to, double amount) {
		return (int) Math.round(from + (to - from) * amount);
	}

	/* The bracket pair at the caret (see getBracketPair()) */
	static int[] bracketsAt(String s, int caret) {
		int[] partner = partners(s);
		if (caret > 0 && caret <= s.length() && partner[caret - 1] >= 0) {
			return sorted(caret - 1, partner[caret - 1]);
		}
		if (caret >= 0 && caret < s.length() && partner[caret] >= 0) {
			return sorted(caret, partner[caret]);
		}
		/* The innermost brackets around the caret */
		for (int i = Math.min(caret, s.length()) - 1; i >= 0; i--) {
			char c = s.charAt(i);
			if ((c == '(' || c == '[' || c == '{') && partner[i] >= caret) {
				return sorted(i, partner[i]);
			}
		}
		return null;
	}

	private static int[] sorted(int a, int b) {
		return a < b ? new int[] { a, b } : new int[] { b, a };
	}

	/* For each bracket the offset of its partner (-1: none, or in a string or comment) */
	static int[] partners(String s) {
		int n = s.length();
		int[] partner = new int[n];
		Arrays.fill(partner, -1);
		Deque<Integer> open = new ArrayDeque<>();
		int i = 0;
		while (i < n) {
			char c = s.charAt(i);
			if (c == '#') {
				while (i < n && s.charAt(i) != '\n' && s.charAt(i) != '\r') {
					i++;
				}
				continue;
			}
			if (c == '"' || c == '\'' || c == '`') {
				i++;
				while (i < n) {
					char d = s.charAt(i);
					if (d == '\\' && c != '`') {
						i += 2;
						continue;
					}
					i++;
					if (d == c) {
						break;
					}
				}
				continue;
			}
			if (c == '(' || c == '[' || c == '{') {
				open.push(i);
			} else if (c == ')' || c == ']' || c == '}') {
				if (!open.isEmpty() && matches(s.charAt(open.peek()), c)) {
					int o = open.pop();
					partner[o] = i;
					partner[i] = o;
				}
			}
			i++;
		}
		return partner;
	}

	private static boolean matches(char open, char close) {
		return (open == '(' && close == ')') || (open == '[' && close == ']') || (open == '{' && close == '}');
	}
}
