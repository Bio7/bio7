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
package com.eco.bio7.editors.python;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentCommand;
import org.eclipse.jface.text.IAutoEditStrategy;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.TextUtilities;

/**
 * The typical editing aids of Python in the editor:
 * <ul>
 * <li>Return after a line ending with ':' (def, class, if, for, ...) indents
 * one level, after return, pass, break, continue and raise one level less, in
 * an open bracket the next line is indented (a hanging indent); else the
 * indentation of the line is kept.</li>
 * <li>else, elif, except and finally move to the level of their if, try, for or
 * while when the ':' is typed.</li>
 * <li>Brackets and quotes are closed ((), [], {}, "", ''); a typed closing
 * character overtypes the one after the cursor; a third quote gives a
 * docstring ("""|""").</li>
 * <li>'(' after 'def name' in a class inserts 'self'.</li>
 * </ul>
 * In strings and comments only the indentation of Return and the overtyping of
 * the closing quote work.
 */
public class PythonAutoEditStrategy implements IAutoEditStrategy {

	private static final Pattern DEDENT_AFTER = Pattern.compile("^\\s*(return|pass|break|continue|raise)\\b.*");
	private static final Pattern CONTINUATION = Pattern.compile("^\\s*(else|elif\\b.*|except\\b.*|finally)\\s*$");
	private static final Pattern DEF_NAME = Pattern.compile("^(\\s+)(async\\s+)?def\\s+\\w+$");
	private static final Pattern STRING_PREFIX = Pattern.compile("(?i)(^|[^\\w])(r|b|f|u|rb|br|fr|rf)$");

	private final String partitioning;

	/**
	 * @param partitioning the partitioning of the document (the code, the strings
	 *                     and the comments)
	 */
	public PythonAutoEditStrategy(String partitioning) {
		this.partitioning = partitioning;
	}

	@Override
	public void customizeDocumentCommand(IDocument d, DocumentCommand c) {
		try {
			if (c.length == 0 && c.text != null && TextUtilities.equals(d.getLegalLineDelimiters(), c.text) != -1) {
				newLine(d, c);
			} else if (c.length == 0 && c.text != null && c.text.length() == 1) {
				typed(d, c, c.text.charAt(0));
			}
		} catch (BadLocationException e) {
			/* The command as it is */
		}
	}

	/* ---------------- Return ---------------- */

	private void newLine(IDocument d, DocumentCommand c) throws BadLocationException {
		IRegion line = d.getLineInformationOfOffset(c.offset);
		String before = d.get(line.getOffset(), c.offset - line.getOffset());
		String indent = leading(before);
		String code = code(before).stripTrailing();
		String unit = unit(d);
		String next = indent;
		if (!isCode(d, c.offset)) {
			next = indent;
		} else if (code.endsWith(":")) {
			next = indent + unit;
		} else if (openBrackets(code) > 0) {
			/* A hanging indent in an open bracket */
			next = indent + unit;
		} else if (DEDENT_AFTER.matcher(code).matches()) {
			next = indent.length() >= unit.length() ? indent.substring(0, indent.length() - unit.length()) : "";
		}
		/* Return between brackets, e.g. (|): the closing bracket on its own line */
		if (c.offset < d.getLength() && isCode(d, c.offset) && code.length() > 0 && closes(code.charAt(code.length() - 1), d.getChar(c.offset))) {
			String delimiter = c.text;
			c.text = delimiter + next + delimiter + indent;
			c.caretOffset = c.offset + delimiter.length() + next.length();
			c.shiftsCaret = false;
			return;
		}
		c.text = c.text + next;
	}

	/* ---------------- Typed characters ---------------- */

	private void typed(IDocument d, DocumentCommand c, char ch) throws BadLocationException {
		int offset = c.offset;
		char next = offset < d.getLength() ? d.getChar(offset) : 0;
		char prev = offset > 0 ? d.getChar(offset - 1) : 0;
		boolean code = isCode(d, offset);
		switch (ch) {
		case ')', ']', '}' -> {
			/* Overtype the closing bracket after the cursor */
			if (code && next == ch) {
				skip(c);
			}
		}
		case '(', '[', '{' -> {
			if (!code || !freeAfter(next)) {
				return;
			}
			char closing = ch == '(' ? ')' : ch == '[' ? ']' : '}';
			if (ch == '(' && isMethodDef(d, offset)) {
				c.text = "(self)";
				c.caretOffset = offset + 5;
			} else {
				c.text = "" + ch + closing;
				c.caretOffset = offset + 1;
			}
			c.shiftsCaret = false;
		}
		case '"', '\'' -> quote(d, c, ch, offset, prev, next, code);
		case ':' -> {
			if (code) {
				dedentContinuation(d, c);
			}
		}
		default -> {
		}
		}
	}

	private void quote(IDocument d, DocumentCommand c, char ch, int offset, char prev, char next, boolean code) throws BadLocationException {
		if (!inPartitionCode(d, offset)) {
			return;
		}
		char state = lineState(d, offset);
		/* Overtype the closing quote of the string (also of "" closed by the strategy) */
		if (state == ch && next == ch) {
			skip(c);
			return;
		}
		if (state != 0) {
			/* In a comment or in a string with the other quote */
			return;
		}
		/* The third quote: a docstring """|""" */
		if (offset >= 2 && d.get(offset - 2, 2).equals("" + ch + ch) && (offset < 3 || d.getChar(offset - 3) != ch)) {
			c.text = "" + ch + ch + ch + ch;
			c.caretOffset = offset + 1;
			c.shiftsCaret = false;
			return;
		}
		if (!freeAfter(next)) {
			return;
		}
		/* Not in a word (e.g., don't), but after a string prefix (r"", f"") */
		IRegion line = d.getLineInformationOfOffset(offset);
		String before = d.get(line.getOffset(), offset - line.getOffset());
		if (Character.isLetterOrDigit(prev) && !STRING_PREFIX.matcher(before).find()) {
			return;
		}
		c.text = "" + ch + ch;
		c.caretOffset = offset + 1;
		c.shiftsCaret = false;
	}

	/* else, elif, except, finally: the indentation of their if, try, for or while */
	private void dedentContinuation(IDocument d, DocumentCommand c) throws BadLocationException {
		int lineNr = d.getLineOfOffset(c.offset);
		IRegion line = d.getLineInformation(lineNr);
		String before = d.get(line.getOffset(), c.offset - line.getOffset());
		Matcher m = CONTINUATION.matcher(before);
		if (!m.matches() || d.get(c.offset, line.getOffset() + line.getLength() - c.offset).strip().length() > 0) {
			return;
		}
		String word = before.strip().split("\\W", 2)[0];
		int indent = leading(before).length();
		for (int i = lineNr - 1; i >= 0; i--) {
			IRegion r = d.getLineInformation(i);
			String text = d.get(r.getOffset(), r.getLength());
			if (text.isBlank() || text.strip().startsWith("#")) {
				continue;
			}
			String lead = leading(text);
			if (lead.length() >= indent) {
				continue;
			}
			String first = text.strip().split("\\W", 2)[0];
			boolean matches = switch (word) {
			case "else" -> first.matches("if|elif|for|while|try|except");
			case "elif" -> first.matches("if|elif");
			case "except" -> first.matches("try|except");
			case "finally" -> first.matches("try|except|else");
			default -> false;
			};
			if (matches) {
				String newLine = lead + before.strip() + ":";
				c.offset = line.getOffset();
				c.length = before.length();
				c.text = newLine;
				c.caretOffset = line.getOffset() + newLine.length();
				c.shiftsCaret = false;
			}
			return;
		}
	}

	/* '(' after 'def name' in the body of a class: a method (not after @staticmethod) */
	private boolean isMethodDef(IDocument d, int offset) throws BadLocationException {
		int lineNr = d.getLineOfOffset(offset);
		IRegion line = d.getLineInformation(lineNr);
		String before = d.get(line.getOffset(), offset - line.getOffset());
		Matcher m = DEF_NAME.matcher(before);
		if (!m.matches()) {
			return false;
		}
		int indent = m.group(1).length();
		for (int i = lineNr - 1; i >= 0; i--) {
			IRegion r = d.getLineInformation(i);
			String text = d.get(r.getOffset(), r.getLength());
			if (text.isBlank()) {
				continue;
			}
			String stripped = text.strip();
			if (i == lineNr - 1 && stripped.startsWith("@staticmethod")) {
				return false;
			}
			if (leading(text).length() < indent) {
				return stripped.startsWith("class ");
			}
		}
		return false;
	}

	/* ---------------- Helpers ---------------- */

	private static void skip(DocumentCommand c) {
		c.text = "";
		c.caretOffset = c.offset + 1;
		c.shiftsCaret = false;
	}

	/* A closing pair is inserted only before a space, the end of the line or a closing character */
	private static boolean freeAfter(char next) {
		return next == 0 || Character.isWhitespace(next) || ")]},:;".indexOf(next) >= 0;
	}

	private static boolean closes(char open, char close) {
		return open == '(' && close == ')' || open == '[' && close == ']' || open == '{' && close == '}';
	}

	/* Code: not in a multiline string (a partition) and not in a string or comment of the line */
	private boolean isCode(IDocument d, int offset) throws BadLocationException {
		return inPartitionCode(d, offset) && lineState(d, offset) == 0;
	}

	private boolean inPartitionCode(IDocument d, int offset) throws BadLocationException {
		return IDocument.DEFAULT_CONTENT_TYPE.equals(TextUtilities.getContentType(d, partitioning, offset, false));
	}

	/* The state at the offset in its line: 0 code, '#' a comment, else the quote of the open string */
	private static char lineState(IDocument d, int offset) throws BadLocationException {
		IRegion line = d.getLineInformationOfOffset(offset);
		String before = d.get(line.getOffset(), offset - line.getOffset());
		char quote = 0;
		for (int i = 0; i < before.length(); i++) {
			char ch = before.charAt(i);
			if (quote != 0) {
				if (ch == '\\') {
					i++;
				} else if (ch == quote) {
					quote = 0;
				}
			} else if (ch == '"' || ch == '\'') {
				quote = ch;
			} else if (ch == '#') {
				return '#';
			}
		}
		return quote;
	}

	private static String leading(String text) {
		int i = 0;
		while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
			i++;
		}
		return text.substring(0, i);
	}

	/* The code of a line without a comment at the end (a # outside of strings) */
	private static String code(String line) {
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char ch = line.charAt(i);
			if (quote != 0) {
				if (ch == '\\') {
					i++;
				} else if (ch == quote) {
					quote = 0;
				}
			} else if (ch == '"' || ch == '\'') {
				quote = ch;
			} else if (ch == '#') {
				return line.substring(0, i);
			}
		}
		return line;
	}

	/* The number of brackets opened and not closed in the code of the line */
	private static int openBrackets(String code) {
		int open = 0;
		char quote = 0;
		for (int i = 0; i < code.length(); i++) {
			char ch = code.charAt(i);
			if (quote != 0) {
				if (ch == '\\') {
					i++;
				} else if (ch == quote) {
					quote = 0;
				}
			} else if (ch == '"' || ch == '\'') {
				quote = ch;
			} else if (ch == '(' || ch == '[' || ch == '{') {
				open++;
			} else if (ch == ')' || ch == ']' || ch == '}') {
				open = Math.max(0, open - 1);
			}
		}
		return open;
	}

	/* The indentation unit of the document: a tab if it is indented with tabs, else 4 spaces */
	private static String unit(IDocument d) {
		String text = d.get();
		int i = text.indexOf("\n\t");
		int j = text.indexOf("\n    ");
		return i >= 0 && (j < 0 || i < j) ? "\t" : "    ";
	}
}
