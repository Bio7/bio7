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
package com.eco.bio7.util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.TextPresentation;
import org.eclipse.jface.text.contentassist.IContextInformation;
import org.eclipse.jface.text.contentassist.IContextInformationExtension;
import org.eclipse.jface.text.contentassist.IContextInformationPresenter;
import org.eclipse.jface.text.contentassist.IContextInformationValidator;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;

/**
 * The parameter preview of a function call in an editor (R, ImageJ macro): the
 * signature of the called function above the call, with the parameter of the
 * argument at the cursor in bold (a named argument by its name, else by its
 * position).
 */
public final class CallSignature {

	/** A call at an offset: the name of the function and the offset of its '('. */
	public record Call(String name, int open) {
	}

	private CallSignature() {
	}

	/**
	 * The call around the offset: the open '(' before the offset (closed brackets
	 * skipped) and the name in front of it.
	 *
	 * @param d      the document
	 * @param offset the offset
	 * @param chars  the characters of a name besides letters and digits (e.g.,
	 *               "._:" for R)
	 * @return the call or null
	 */
	public static Call callAt(IDocument d, int offset, String chars) {
		int open = openBracket(d, offset);
		if (open < 0) {
			return null;
		}
		try {
			int end = open;
			while (end > 0 && (d.getChar(end - 1) == ' ' || d.getChar(end - 1) == '\t')) {
				end--;
			}
			int start = end;
			while (start > 0) {
				char ch = d.getChar(start - 1);
				if (!Character.isLetterOrDigit(ch) && chars.indexOf(ch) < 0) {
					break;
				}
				start--;
			}
			String name = d.get(start, end - start);
			if (name.isEmpty() || Character.isDigit(name.charAt(0))) {
				return null;
			}
			return new Call(name, open);
		} catch (BadLocationException e) {
			return null;
		}
	}

	/**
	 * The context information of a signature for a call (shown above the call,
	 * one popup per call).
	 *
	 * @param signature the signature, e.g., "abline(a=NULL,b=NULL,...)"
	 * @param open      the offset of the '(' of the call
	 */
	public static IContextInformation info(String signature, int open) {
		String s = format(signature);
		return new Info(s, open + 1);
	}

	/** The signature with ", " between its parameters (e.g., from "f(a,b=1)"). */
	public static String format(String signature) {
		int open = signature.indexOf('('), close = signature.lastIndexOf(')');
		if (open < 0 || close < open) {
			return signature;
		}
		List<String> parts = new ArrayList<>();
		for (int[] p : params(signature)) {
			parts.add(signature.substring(p[0], p[1]).strip());
		}
		String inner = String.join(", ", parts);
		return signature.substring(0, open + 1) + inner + signature.substring(close);
	}

	/**
	 * Of overloaded signatures (e.g., close() and close(pattern) in ImageJ), the
	 * first with enough parameters for the arguments so far (else the longest).
	 */
	public static String best(List<String> signatures, IDocument d, int open, int offset) {
		if (signatures == null || signatures.isEmpty()) {
			return null;
		}
		int args = commas(d, open, offset) + 1;
		String longest = signatures.get(0);
		for (String s : signatures) {
			int n = params(s).size();
			if (n >= args) {
				return s;
			}
			if (n > params(longest).size()) {
				longest = s;
			}
		}
		return longest;
	}

	/**
	 * The parameter list of a function defined in the code (the content of the
	 * brackets after the match of the pattern, which ends with the '(').
	 *
	 * @param code       the code
	 * @param definition the definition, e.g., "name <- function(" with the name as
	 *                   group 1
	 * @param name       the name of the function
	 * @return the signature (name(params)) or null
	 */
	public static String defined(String code, Pattern definition, String name) {
		Matcher m = definition.matcher(code);
		while (m.find()) {
			if (!name.equals(m.group(1))) {
				continue;
			}
			int depth = 1;
			char quote = 0;
			for (int i = m.end(); i < code.length() && i < m.end() + 2000; i++) {
				char ch = code.charAt(i);
				if (quote != 0) {
					if (ch == '\\') {
						i++;
					} else if (ch == quote) {
						quote = 0;
					}
				} else if (ch == '"' || ch == '\'') {
					quote = ch;
				} else if (ch == '(') {
					depth++;
				} else if (ch == ')' && --depth == 0) {
					return name + "(" + code.substring(m.end(), i).replaceAll("\\s+", " ").strip() + ")";
				}
			}
		}
		return null;
	}

	private static boolean previewPending;

	/**
	 * Requests the parameter preview at the cursor of the viewer after the current
	 * event (e.g., after a proposal was inserted or '(' was typed while the proposal
	 * popup was open, which would close a preview shown before).
	 */
	public static void requestPreview(ITextViewer viewer) {
		if (previewPending || viewer == null || viewer.getTextWidget() == null || viewer.getTextWidget().isDisposed()
				|| !(viewer instanceof org.eclipse.jface.text.ITextOperationTarget target)) {
			return;
		}
		previewPending = true;
		viewer.getTextWidget().getDisplay().asyncExec(() -> {
			previewPending = false;
			if (!viewer.getTextWidget().isDisposed() && target.canDoOperation(org.eclipse.jface.text.source.ISourceViewer.CONTENTASSIST_CONTEXT_INFORMATION)) {
				target.doOperation(org.eclipse.jface.text.source.ISourceViewer.CONTENTASSIST_CONTEXT_INFORMATION);
			}
		});
	}

	/**
	 * Whether the text of a proposal typed so far (from the start of its region to
	 * the offset) has an open bracket: the proposal popup closes and the preview of
	 * the call follows.
	 */
	public static boolean bracketTyped(IDocument document, int start, int offset) {
		try {
			return offset > start && document.get(start, offset - start).indexOf('(') >= 0;
		} catch (BadLocationException e) {
			return false;
		}
	}

	/**
	 * Hides the parameter preview of a content assistant (when the proposals are
	 * shown instead): its context information popup (not public in JFace).
	 */
	public static void hidePreview(org.eclipse.jface.text.contentassist.ContentAssistant assistant) {
		if (assistant == null) {
			return;
		}
		try {
			java.lang.reflect.Field f = org.eclipse.jface.text.contentassist.ContentAssistant.class.getDeclaredField("fContextInfoPopup");
			f.setAccessible(true);
			Object popup = f.get(assistant);
			if (popup != null) {
				java.lang.reflect.Method hide = popup.getClass().getDeclaredMethod("hide");
				hide.setAccessible(true);
				hide.invoke(popup);
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			/* The preview stays */
		}
	}

	/**
	 * The switch of the code completion in the brackets of a call: the preview
	 * only, the proposals when invoked again at the same place (offset and text
	 * unchanged), the preview again, and so on.
	 */
	public static final class Cycle {
		private int offset = -1;
		private long stamp = -1;
		private boolean proposals;

		/** Whether this invocation shows the proposals (else only the preview). */
		public boolean showProposals(IDocument document, int offset) {
			long s = document instanceof org.eclipse.jface.text.IDocumentExtension4 d4 ? d4.getModificationStamp() : document.get().hashCode();
			boolean again = offset == this.offset && s == stamp;
			this.offset = offset;
			this.stamp = s;
			proposals = again && !proposals;
			return proposals;
		}
	}

	/** The validator and presenter of the preview (keyword arguments name=, a rest parameter "..."). */
	public static Validator validator(boolean keywords, String rest) {
		return new Validator(keywords, rest);
	}

	/* The context information with the position of the call (one popup per call, not one per ',') */
	private record Info(String signature, int position) implements IContextInformation, IContextInformationExtension {
		@Override
		public String getContextDisplayString() {
			return signature;
		}

		@Override
		public org.eclipse.swt.graphics.Image getImage() {
			return null;
		}

		@Override
		public String getInformationDisplayString() {
			return signature;
		}

		@Override
		public int getContextInformationPosition() {
			return position;
		}
	}

	/**
	 * Keeps the preview while the cursor is in the call and sets the parameter of
	 * the current argument in bold.
	 */
	public static final class Validator implements IContextInformationValidator, IContextInformationPresenter {
		private static final Pattern KEYWORD = Pattern.compile("^\\s*`?([A-Za-z_.][\\w.]*)`?\\s*=(?!=)");
		private final boolean keywords;
		private final String rest;
		private ITextViewer viewer;
		private int start;
		private IContextInformation info;

		private Validator(boolean keywords, String rest) {
			this.keywords = keywords;
			this.rest = rest;
		}

		@Override
		public void install(IContextInformation info, ITextViewer viewer, int offset) {
			this.info = info;
			this.viewer = viewer;
			this.start = openBracket(viewer.getDocument(), offset);
		}

		@Override
		public boolean isContextInformationValid(int offset) {
			return start >= 0 && offset > start && openBracket(viewer.getDocument(), offset) == start;
		}

		@Override
		public boolean updatePresentation(int offset, TextPresentation presentation) {
			presentation.clear();
			String sig = info.getInformationDisplayString();
			List<int[]> params = params(sig);
			List<String> names = new ArrayList<>();
			for (int[] p : params) {
				String t = sig.substring(p[0], p[1]).strip();
				int eq = t.indexOf('=');
				names.add((eq >= 0 ? t.substring(0, eq) : t).strip());
			}
			IDocument d = viewer.getDocument();
			List<String> args = arguments(d, start, offset);
			String current = args.get(args.size() - 1);
			int hit = -1;
			Matcher kw = KEYWORD.matcher(current);
			if (keywords && kw.find()) {
				/* A named argument: its parameter (or the rest parameter) */
				hit = names.indexOf(kw.group(1));
				if (hit < 0) {
					hit = names.indexOf(rest);
				}
			} else {
				/* A positional argument: the parameters not given by name, in their order */
				Set<String> named = new HashSet<>();
				int positional = 0;
				for (int i = 0; i < args.size() - 1; i++) {
					Matcher m = KEYWORD.matcher(args.get(i));
					if (keywords && m.find()) {
						named.add(m.group(1));
					} else {
						positional++;
					}
				}
				int n = 0;
				for (int i = 0; i < names.size(); i++) {
					String name = names.get(i);
					if (named.contains(name)) {
						continue;
					}
					if (name.equals(rest) || n == positional) {
						hit = i;
						break;
					}
					n++;
				}
			}
			if (hit >= 0) {
				int a = params.get(hit)[0], b = params.get(hit)[1];
				while (a < b && sig.charAt(a) == ' ') {
					a++;
				}
				presentation.addStyleRange(new StyleRange(a, b - a, null, null, SWT.BOLD));
			}
			return true;
		}
	}

	/* The parameters of a signature: [start, end] at its first level */
	private static List<int[]> params(String sig) {
		List<int[]> params = new ArrayList<>();
		int open = sig.indexOf('('), close = sig.lastIndexOf(')');
		if (open < 0 || close < open || sig.substring(open + 1, close).isBlank()) {
			return params;
		}
		int depth = 0, from = open + 1;
		char quote = 0;
		for (int i = open + 1; i <= close; i++) {
			char ch = sig.charAt(i);
			if (quote != 0) {
				if (ch == '\\') {
					i++;
				} else if (ch == quote) {
					quote = 0;
				}
			} else if (ch == '"' || ch == '\'') {
				quote = ch;
			} else if (ch == '(' || ch == '[' || ch == '{') {
				depth++;
			} else if ((ch == ')' || ch == ']' || ch == '}') && i < close) {
				depth--;
			} else if ((ch == ',' && depth == 0) || i == close) {
				params.add(new int[] { from, i });
				from = i + 1;
			}
		}
		return params;
	}

	/* The arguments of the call from its '(' to the offset (the last one is at the cursor) */
	private static List<String> arguments(IDocument d, int start, int offset) {
		List<String> args = new ArrayList<>();
		int depth = 0, from = start + 1;
		char quote = 0;
		try {
			for (int i = start + 1; i < offset; i++) {
				char ch = d.getChar(i);
				if (quote != 0) {
					if (ch == '\\') {
						i++;
					} else if (ch == quote) {
						quote = 0;
					}
				} else if (ch == '"' || ch == '\'') {
					quote = ch;
				} else if (ch == '(' || ch == '[' || ch == '{') {
					depth++;
				} else if (ch == ')' || ch == ']' || ch == '}') {
					depth--;
				} else if (ch == ',' && depth == 0) {
					args.add(d.get(from, i - from));
					from = i + 1;
				}
			}
			args.add(d.get(from, Math.max(0, offset - from)));
		} catch (BadLocationException e) {
			args.add("");
		}
		return args;
	}

	private static int commas(IDocument d, int start, int offset) {
		return arguments(d, start, offset).size() - 1;
	}

	/* The offset of the open '(' before the offset (closed brackets skipped), -1 if none */
	private static int openBracket(IDocument d, int offset) {
		try {
			int depth = 0;
			int limit = Math.max(0, offset - 5000);
			for (int i = Math.min(offset, d.getLength()) - 1; i >= limit; i--) {
				char ch = d.getChar(i);
				if (ch == ')' || ch == ']' || ch == '}') {
					depth++;
				} else if (ch == '(' || ch == '[' || ch == '{') {
					if (depth == 0) {
						return ch == '(' ? i : -1;
					}
					depth--;
				}
			}
		} catch (BadLocationException e) {
			/* None */
		}
		return -1;
	}
}
