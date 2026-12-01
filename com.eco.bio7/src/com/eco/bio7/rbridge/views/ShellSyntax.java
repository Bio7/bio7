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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The tokens of the input of the R-Shell and the Python-Shell for the syntax
 * colors: keywords, strings, numbers and comments (a simple scanner, no
 * parser: the input is short).
 */
public final class ShellSyntax {

	/** The kind of a token. */
	public enum Kind {
		KEYWORD, STRING, NUMBER, COMMENT
	}

	/** A token: its offset, length and kind. */
	public record Token(int start, int length, Kind kind) {
	}

	private static final Set<String> R_KEYWORDS = Set.of("if", "else", "repeat", "while", "function", "for", "in", "next", "break", "return",
			"TRUE", "FALSE", "NULL", "Inf", "NaN", "NA", "NA_integer_", "NA_real_", "NA_character_", "T", "F", "library", "require");

	private static final Set<String> PYTHON_KEYWORDS = Set.of("False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
			"continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda",
			"nonlocal", "not", "or", "pass", "raise", "return", "try", "while", "with", "yield", "match", "case", "self");

	private ShellSyntax() {
	}

	/**
	 * The tokens of code.
	 *
	 * @param text     the code
	 * @param language "r" or "python"
	 * @return the tokens in their order
	 */
	public static List<Token> tokens(String text, String language) {
		boolean python = "python".equals(language);
		Set<String> keywords = python ? PYTHON_KEYWORDS : R_KEYWORDS;
		List<Token> tokens = new ArrayList<>();
		int n = text.length();
		int i = 0;
		while (i < n) {
			char c = text.charAt(i);
			if (c == '#') {
				int end = text.indexOf('\n', i);
				end = end < 0 ? n : end;
				tokens.add(new Token(i, end - i, Kind.COMMENT));
				i = end;
			} else if (c == '"' || c == '\'' || (c == '`' && !python)) {
				int end = stringEnd(text, i, python);
				if (c != '`') {
					tokens.add(new Token(i, end - i, Kind.STRING));
				}
				i = end;
			} else if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(text.charAt(i + 1)) && !identifierBefore(text, i))) {
				if (identifierBefore(text, i)) {
					i++;
					continue;
				}
				int end = i + 1;
				while (end < n && (Character.isLetterOrDigit(text.charAt(end)) || text.charAt(end) == '.' || text.charAt(end) == '_'
						|| ((text.charAt(end) == '+' || text.charAt(end) == '-') && (text.charAt(end - 1) == 'e' || text.charAt(end - 1) == 'E')))) {
					end++;
				}
				tokens.add(new Token(i, end - i, Kind.NUMBER));
				i = end;
			} else if (Character.isLetter(c) || c == '_' || (c == '.' && !python)) {
				int end = i + 1;
				while (end < n && (Character.isLetterOrDigit(text.charAt(end)) || text.charAt(end) == '_' || (text.charAt(end) == '.' && !python))) {
					end++;
				}
				String word = text.substring(i, end);
				/* A string prefix of Python (r"...", f'...', b"...") */
				if (python && end < n && (text.charAt(end) == '"' || text.charAt(end) == '\'') && word.matches("(?i)[rbuf]{1,2}")) {
					int stop = stringEnd(text, end, true);
					tokens.add(new Token(i, stop - i, Kind.STRING));
					i = stop;
					continue;
				}
				/* A raw string of R (r"(...)") */
				if (!python && end < n && (text.charAt(end) == '"' || text.charAt(end) == '\'') && word.equalsIgnoreCase("r")) {
					int stop = stringEnd(text, end, false);
					tokens.add(new Token(i, stop - i, Kind.STRING));
					i = stop;
					continue;
				}
				if (keywords.contains(word)) {
					tokens.add(new Token(i, end - i, Kind.KEYWORD));
				}
				i = end;
			} else {
				i++;
			}
		}
		return tokens;
	}

	/* A digit after a letter belongs to a name (e.g., x1, log10) */
	private static boolean identifierBefore(String text, int i) {
		return i > 0 && (Character.isLetterOrDigit(text.charAt(i - 1)) || text.charAt(i - 1) == '_' || text.charAt(i - 1) == '.');
	}

	/* The offset after a string (also an unclosed one: to the end of the line or the text) */
	private static int stringEnd(String text, int start, boolean python) {
		int n = text.length();
		char quote = text.charAt(start);
		/* A triple quoted string of Python */
		if (python && start + 2 < n && text.charAt(start + 1) == quote && text.charAt(start + 2) == quote) {
			String triple = String.valueOf(quote).repeat(3);
			int end = text.indexOf(triple, start + 3);
			return end < 0 ? n : end + 3;
		}
		int i = start + 1;
		while (i < n) {
			char c = text.charAt(i);
			if (c == '\\' && quote != '`') {
				i += 2;
				continue;
			}
			if (c == quote) {
				return i + 1;
			}
			if (c == '\n' && python) {
				return i;
			}
			i++;
		}
		return n;
	}
}
