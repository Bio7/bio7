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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.contentassist.CompletionProposal;
import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.eclipse.jface.text.contentassist.IContentAssistProcessor;
import org.eclipse.jface.text.contentassist.IContextInformation;
import org.eclipse.jface.text.contentassist.IContextInformationValidator;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * The code completion of the Python editor: the names of the code analysis
 * (jedi or the standard library), the attributes of the variables of the running
 * Python and the templates.
 */
public class PythonCodeCompletion implements IContentAssistProcessor {

	/* The code for the analysis (null: the document) and the path of the file (null: none) */
	private final java.util.function.Supplier<String> code;
	private final java.util.function.Supplier<String> path;
	private final IContentAssistProcessor templates;
	private String error;

	/* Ctrl+Space in the brackets of a call: the signature or the proposals */
	private final com.eco.bio7.util.CallSignature.Cycle cycle = new com.eco.bio7.util.CallSignature.Cycle();

	/* The content assistant (to hide the signature when the proposals are shown) */
	private org.eclipse.jface.text.contentassist.ContentAssistant contentAssistant;

	/** Sets the content assistant of the processor (to hide the signature when the proposals are shown). */
	public void setContentAssistant(org.eclipse.jface.text.contentassist.ContentAssistant assistant) {
		this.contentAssistant = assistant;
	}

	public PythonCodeCompletion(ITextEditor editor, IContentAssistProcessor templates) {
		this(null, () -> editor.getEditorInput() instanceof IFileEditorInput fi && fi.getFile().getLocation() != null ? fi.getFile().getLocation().toOSString() : null,
				templates);
	}

	/**
	 * The completion for code in another document (e.g., the Python chunks of a
	 * markdown document): the code of the analysis has the lines and columns of
	 * the document (the other lines empty), the path is the one of the file (for the
	 * modules of its folder).
	 */
	public PythonCodeCompletion(java.util.function.Supplier<String> code, java.util.function.Supplier<String> path, IContentAssistProcessor templates) {
		this.code = code;
		this.path = path;
		this.templates = templates;
	}

	@Override
	@SuppressWarnings("unchecked")
	public ICompletionProposal[] computeCompletionProposals(ITextViewer viewer, int offset) {
		List<ICompletionProposal> result = new ArrayList<>();
		/* The proposals of the running Python and of the analysis, sorted by their kind below */
		List<Sorted> sorted = new ArrayList<>();
		IDocument doc = viewer.getDocument();
		error = null;
		try {
			int line = doc.getLineOfOffset(offset);
			int lineStart = doc.getLineOffset(line);
			String before = doc.get(lineStart, offset - lineStart);
			String expr = expression(before);
			String prefix = expr.contains(".") ? expr.substring(expr.lastIndexOf('.') + 1) : expr;
			int start = offset - prefix.length();
			/* Parentheses after a function or class: not before a '(', not in an import or a decorator */
			char after = offset < doc.getLength() ? doc.getChar(offset) : 0;
			boolean parens = after != '(' && !before.matches("^\\s*(from|import)\\b.*") && !before.stripLeading().startsWith("@");
			/*
			 * In the brackets of a call without a typed name, Ctrl+Space switches: only
			 * the signature (first), the proposals (again at the same place), the
			 * signature (once more), ...
			 */
			if (expr.isEmpty() && com.eco.bio7.util.CallSignature.callAt(doc, offset, "._") != null) {
				if (!cycle.showProposals(doc, offset)) {
					IContextInformation[] info = computeContextInformation(viewer, offset);
					if (info != null && info.length > 0) {
						com.eco.bio7.util.CallSignature.requestPreview(viewer);
						return new ICompletionProposal[0];
					}
				} else {
					com.eco.bio7.util.CallSignature.hidePreview(contentAssistant);
					ICompletionProposal[] names = callNames(viewer, offset, line, lineStart, parens);
					if (names != null) {
						return names;
					}
				}
			}
			Set<String> seen = new LinkedHashSet<>();
			/* The attributes of a variable of the running Python (e.g., the columns of a DataFrame) */
			Function<String, List<String[]>> live = PythonPreferences.store().getBoolean(PythonPreferences.LIVE_COMPLETION) ? PythonEditorSupport.liveCompletion : null;
			if (live != null) {
				String base = expr.contains(".") ? expr.substring(0, expr.lastIndexOf('.')) : "";
				List<String[]> names = live.apply(base);
				if (names != null) {
					for (String[] n : names) {
						if (n[0].startsWith(prefix) && seen.add(n[0]) && (!n[0].startsWith("_") || prefix.startsWith("_"))) {
							/* The full name (e.g., df.columns) as first line of the information (for the help actions) */
							String full = base.isEmpty() ? n[0] : base + "." + n[0];
							String about = n.length > 2 && n[2] != null && !n[2].isEmpty() ? full + "\n\n" + n[2] : full;
							sorted.add(new Sorted(n[0], n[1], true, proposal(n[0], start, offset - start, n[0] + "  -  " + n[1] + " (running Python)", about, n[1], null, parens)));
						}
					}
				}
			}
			/* The code analysis */
			Map<String, Object> args = new LinkedHashMap<>();
			args.put("source", code != null ? code.get() : doc.get());
			args.put("path", path != null ? path.get() : null);
			args.put("line", line + 1);
			args.put("col", offset - lineStart);
			Map<String, Object> r = AnalysisClient.get().request("complete", args, 6000);
			if (r != null && r.get("items") instanceof List<?> items) {
				for (Object o : items) {
					Map<String, Object> it = (Map<String, Object>) o;
					String name = String.valueOf(it.get("name"));
					if (!seen.add(name)) {
						continue;
					}
					String kind = String.valueOf(it.getOrDefault("kind", ""));
					boolean builtin = Boolean.TRUE.equals(it.get("builtin"));
					String signature = it.get("signature") instanceof String s && !s.isEmpty() ? s : null;
					/* The signature as label only if it is the one of the name (e.g., not NoneType() of a variable with None) */
					String display = "param".equals(kind) && name.endsWith("=") ? name
							: (signature != null && signature.startsWith(name + "(") ? shorten(signature) : name) + "  -  " + label(kind) + (builtin ? " (builtin)" : "");
					String doc2 = it.get("doc") instanceof String d && !d.isEmpty() ? d : null;
					String info = signature != null ? signature + (doc2 != null ? "\n\n" + doc2 : "") : doc2;
					/* The full name (e.g., numpy.mean) as first line of the information (for the help actions) */
					String full = it.get("full_name") instanceof String f && !f.isEmpty() ? f : name;
					info = info != null ? full + "\n\n" + info : full;
					if (signature == null && doc2 == null && it.get("full_name") == null) {
						/* Without documentation (beyond the first proposals): asked for when the proposal is selected */
						Map<String, Object> docArgs = new LinkedHashMap<>(args);
						docArgs.put("name", name);
						sorted.add(new Sorted(name, kind, false, builtin, new LazyProposal(proposal(name, start, offset - start, display, null, kind, signature, parens), docArgs, name)));
					} else {
						sorted.add(new Sorted(name, kind, false, builtin, proposal(name, start, offset - start, display, info, kind, signature, parens)));
					}
				}
			}
		} catch (BadLocationException e) {
			/* No proposals of the analysis */
		}
		/* Grouped by their kind (as the R editor): data, functions, classes, modules, keywords, the rest */
		sorted.sort(Sorted.ORDER);
		for (Sorted p : sorted) {
			result.add(p.proposal);
		}
		/* The templates (not after a dot) */
		if (templates != null) {
			try {
				String before = doc.get(Math.max(0, offset - 1), Math.min(1, offset));
				if (!before.equals(".")) {
					ICompletionProposal[] t = templates.computeCompletionProposals(viewer, offset);
					if (t != null) {
						result.addAll(List.of(t));
					}
				}
			} catch (BadLocationException e) {
				/* No templates */
			}
		}
		return result.toArray(new ICompletionProposal[0]);
	}

	/*
	 * The proposals for an argument of a call (as in the R editor): the keyword
	 * parameters of the function, the names of the code visible at the cursor and
	 * the variables of the running Python; null if the analysis has no answer.
	 */
	@SuppressWarnings("unchecked")
	private ICompletionProposal[] callNames(ITextViewer viewer, int offset, int line, int lineStart, boolean parens) {
		IDocument doc = viewer.getDocument();
		Map<String, Object> args = new LinkedHashMap<>();
		args.put("source", code != null ? code.get() : doc.get());
		args.put("path", path != null ? path.get() : null);
		args.put("line", line + 1);
		args.put("col", offset - lineStart);
		Map<String, Object> r = AnalysisClient.get().request("call_names", args, 4000);
		if (r == null || !(r.get("items") instanceof List<?> items)) {
			return null;
		}
		String signature = r.get("signature") instanceof String s && !s.isEmpty() ? s : null;
		List<Sorted> sorted = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		for (Object o : items) {
			Map<String, Object> it = (Map<String, Object>) o;
			String name = String.valueOf(it.get("name"));
			String kind = String.valueOf(it.getOrDefault("kind", ""));
			if (seen.add(name)) {
				/* A keyword parameter with its icon only (as in the R editor) */
				String display = "param".equals(kind) && name.endsWith("=") ? name : name + "  -  " + label(kind);
				String info = "param".equals(kind) && name.endsWith("=") && signature != null ? signature : name;
				sorted.add(new Sorted(name, kind, false, proposal(name, offset, 0, display, info, kind, null, parens && !name.endsWith("="))));
			}
		}
		/* The variables of the running Python */
		Function<String, List<String[]>> live = PythonPreferences.store().getBoolean(PythonPreferences.LIVE_COMPLETION) ? PythonEditorSupport.liveCompletion : null;
		if (live != null) {
			List<String[]> names = live.apply("");
			if (names != null) {
				for (String[] n : names) {
					if (!n[0].startsWith("_") && seen.add(n[0])) {
						sorted.add(new Sorted(n[0], n[1], true, proposal(n[0], offset, 0, n[0] + "  -  " + n[1] + " (running Python)", n[0], n[1], null, parens)));
					}
				}
			}
		}
		sorted.sort(Sorted.ORDER);
		List<ICompletionProposal> result = new ArrayList<>();
		for (Sorted p : sorted) {
			result.add(p.proposal);
		}
		return result.toArray(new ICompletionProposal[0]);
	}

	/*
	 * A proposal with its name and kind for the order: the kind (data, functions,
	 * classes, modules, keywords, the rest), in a kind the names of the running
	 * Python first, then by name (names with _ at the end)
	 */
	private record Sorted(String name, String kind, boolean live, boolean builtin, ICompletionProposal proposal) {
		Sorted(String name, String kind, boolean live, ICompletionProposal proposal) {
			this(name, kind, live, false, proposal);
		}

		/* The names of the code first, the builtins (e.g., copyright, Ellipsis, print) after them */
		static final java.util.Comparator<Sorted> ORDER = java.util.Comparator.comparing((Sorted s) -> s.builtin).thenComparingInt((Sorted s) -> rank("param".equals(s.kind) && s.name.endsWith("=") ? "param=" : s.kind)).thenComparing(s -> !s.live)
				.thenComparing(s -> s.name.startsWith("_")).thenComparing(s -> s.name.toLowerCase(java.util.Locale.ROOT));

		static int rank(String kind) {
			return switch (kind) {
			case "param=" -> -1;
			case "variable", "instance", "statement", "param" -> 0;
			case "function", "method" -> 1;
			case "class" -> 2;
			case "module" -> 3;
			case "keyword" -> 4;
			default -> 5;
			};
		}
	}

	/*
	 * A proposal whose documentation is asked from the analysis when it is selected
	 * (the content assistant asks in a background thread, see
	 * ICompletionProposalExtension5)
	 */
	private static final class LazyProposal implements ICompletionProposal, org.eclipse.jface.text.contentassist.ICompletionProposalExtension5 {
		private final ICompletionProposal delegate;
		private final Map<String, Object> args;
		private final String name;
		private volatile String info;

		LazyProposal(ICompletionProposal delegate, Map<String, Object> args, String name) {
			this.delegate = delegate;
			this.args = args;
			this.name = name;
		}

		@Override
		public Object getAdditionalProposalInfo(org.eclipse.core.runtime.IProgressMonitor monitor) {
			if (info == null) {
				String text = "";
				Map<String, Object> r = AnalysisClient.get().request("complete_doc", args, 4000);
				if (r != null) {
					String full = r.get("full_name") instanceof String f && !f.isEmpty() ? f : name;
					String signature = r.get("signature") instanceof String sg && !sg.isEmpty() ? sg : null;
					String doc = r.get("doc") instanceof String d && !d.isEmpty() ? d : null;
					if (signature != null || doc != null) {
						text = full + "\n\n" + (signature != null ? signature + (doc != null ? "\n\n" + doc : "") : doc);
					}
				}
				info = text;
			}
			return info.isEmpty() ? null : info;
		}

		@Override
		public String getAdditionalProposalInfo() {
			return (String) getAdditionalProposalInfo(null);
		}

		@Override
		public void apply(IDocument document) {
			delegate.apply(document);
		}

		@Override
		public org.eclipse.swt.graphics.Point getSelection(IDocument document) {
			return delegate.getSelection(document);
		}

		@Override
		public String getDisplayString() {
			return delegate.getDisplayString();
		}

		@Override
		public Image getImage() {
			return delegate.getImage();
		}

		@Override
		public org.eclipse.jface.text.contentassist.IContextInformation getContextInformation() {
			return delegate.getContextInformation();
		}
	}

	private static String shorten(String signature) {
		String r = readable(signature);
		return r.length() > 80 ? r.substring(0, 77) + "..." : r;
	}

	/**
	 * A readable signature: without the types of the parameters and of the result
	 * (e.g., "max(arg1: SupportsRichComparisonT, /, key: None=None) -> T" becomes
	 * "max(arg1, /, key=None)"), long default values shortened.
	 */
	static String readable(String signature) {
		int open = signature.indexOf('(');
		if (open < 0) {
			return signature;
		}
		/* The closing bracket of the parameters (at the level of the call) */
		int depth = 0, close = -1;
		char quote = 0;
		for (int i = open; i < signature.length(); i++) {
			char ch = signature.charAt(i);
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
			} else if ((ch == ')' || ch == ']' || ch == '}') && --depth == 0) {
				close = i;
				break;
			}
		}
		if (close < 0) {
			return signature;
		}
		List<String> params = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		depth = 0;
		quote = 0;
		for (int i = open + 1; i < close; i++) {
			char ch = signature.charAt(i);
			if (quote != 0) {
				if (ch == quote) {
					quote = 0;
				}
			} else if (ch == '"' || ch == '\'') {
				quote = ch;
			} else if (ch == '(' || ch == '[' || ch == '{') {
				depth++;
			} else if (ch == ')' || ch == ']' || ch == '}') {
				depth--;
			} else if (ch == ',' && depth == 0) {
				params.add(cur.toString());
				cur.setLength(0);
				continue;
			}
			cur.append(ch);
		}
		if (!cur.toString().isBlank()) {
			params.add(cur.toString());
		}
		List<String> out = new ArrayList<>();
		for (String p : params) {
			String t = p.strip();
			int colon = topLevel(t, ':'), eq = topLevel(t, '=');
			String name = colon >= 0 && (eq < 0 || colon < eq) ? t.substring(0, colon).strip() : (eq >= 0 ? t.substring(0, eq).strip() : t);
			if (eq >= 0) {
				String value = t.substring(eq + 1).strip();
				if (value.length() > 24) {
					value = value.substring(0, 21) + "...";
				}
				out.add(name + "=" + value);
			} else {
				out.add(name);
			}
		}
		return signature.substring(0, open + 1) + String.join(", ", out) + ")";
	}

	/* The index of a character at the first level of a parameter (not in brackets or strings), -1 if none */
	private static int topLevel(String t, char c) {
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < t.length(); i++) {
			char ch = t.charAt(i);
			if (quote != 0) {
				if (ch == quote) {
					quote = 0;
				}
			} else if (ch == '"' || ch == '\'') {
				quote = ch;
			} else if (ch == '(' || ch == '[' || ch == '{') {
				depth++;
			} else if (ch == ')' || ch == ']' || ch == '}') {
				depth--;
			} else if (ch == c && depth == 0) {
				return i;
			}
		}
		return -1;
	}

	/*
	 * A proposal; a function or class with parentheses (parens): the cursor in
	 * them, after them if the signature has no parameters (e.g., keys())
	 */
	private static ICompletionProposal proposal(String name, int start, int length, String display, String info, String kind, String signature, boolean parens) {
		boolean call = parens && ("function".equals(kind) || "class".equals(kind) || "method".equals(kind));
		String text = call ? name + "()" : name;
		int cursor = !call ? name.length() : signature != null && signature.matches("\\s*[\\w.]+\\(\\s*\\)") ? text.length() : name.length() + 1;
		boolean parameter = "param".equals(kind) && name.endsWith("=");
		return new CompletionProposal(text, start, length, cursor, parameter ? parameterImage() : image(kind), display, null, info);
	}

	/* The kind for the label: a statement (a name assigned in the code) is a variable */
	private static String label(String kind) {
		return "statement".equals(kind) ? "variable" : kind;
	}

	/* The image of a keyword parameter (name=), as in the R editor */
	private static Image parameterImage() {
		org.eclipse.jface.resource.ImageRegistry registry = com.eco.bio7.pythonedit.PythonEditorPlugin.getDefault().getImageRegistry();
		Image image = registry.get("parameter");
		if (image == null) {
			registry.put("parameter", com.eco.bio7.pythonedit.PythonEditorPlugin.getImageDescriptor("/icons/varfunccall.svg"));
			image = registry.get("parameter");
		}
		return image;
	}

	private static Image image(String kind) {
		String key = switch (kind) {
		case "module" -> ISharedImages.IMG_OBJ_FOLDER;
		case "class" -> ISharedImages.IMG_OBJ_ELEMENT;
		case "function" -> ISharedImages.IMG_OBJ_FILE;
		default -> null;
		};
		return key == null ? null : PlatformUI.getWorkbench().getSharedImages().getImage(key);
	}

	/* The dotted expression before the cursor (e.g., "np.li") */
	static String expression(String before) {
		int i = before.length();
		while (i > 0) {
			char c = before.charAt(i - 1);
			if (Character.isLetterOrDigit(c) || c == '_' || c == '.') {
				i--;
			} else {
				break;
			}
		}
		String e = before.substring(i);
		return e.startsWith(".") ? e.substring(1) : e;
	}

	/* The signature of the call at the cursor (typed '(' or ','): shown above the line, the current parameter bold */
	@Override
	@SuppressWarnings("unchecked")
	public IContextInformation[] computeContextInformation(ITextViewer viewer, int offset) {
		IDocument doc = viewer.getDocument();
		try {
			int line = doc.getLineOfOffset(offset);
			int lineStart = doc.getLineOffset(line);
			Map<String, Object> args = new LinkedHashMap<>();
			args.put("source", code != null ? code.get() : doc.get());
			args.put("path", path != null ? path.get() : null);
			args.put("line", line + 1);
			args.put("col", offset - lineStart);
			Map<String, Object> r = AnalysisClient.get().request("signature", args, 4000);
			if (r != null && r.get("signature") instanceof String sig && !sig.isEmpty()) {
				/* Without the types (readable; the documentation of the proposal has them) */
				String shown = readable(sig);
				return new IContextInformation[] { new org.eclipse.jface.text.contentassist.ContextInformation(shown, shown) };
			}
		} catch (BadLocationException e) {
			/* No signature */
		}
		return null;
	}

	@Override
	public char[] getCompletionProposalAutoActivationCharacters() {
		/* The preferences (Preferences Python Editor Code) */
		String chars = PythonPreferences.store().getString(PythonPreferences.ACTIVATION_CHARS);
		return chars.isEmpty() ? null : chars.toCharArray();
	}

	@Override
	public char[] getContextInformationAutoActivationCharacters() {
		/* The signature after '(' and ',' (if the typed code completion is on) */
		return PythonPreferences.store().getBoolean(PythonPreferences.TYPED_COMPLETION) ? new char[] { '(', ',' } : null;
	}

	@Override
	public String getErrorMessage() {
		return error;
	}

	@Override
	public IContextInformationValidator getContextInformationValidator() {
		return new SignatureValidator();
	}

	/*
	 * Keeps the signature while the cursor is in the call (until its ')') and
	 * shows the parameter at the cursor bold (the commas at the level of the call)
	 */
	private static final class SignatureValidator implements IContextInformationValidator, org.eclipse.jface.text.contentassist.IContextInformationPresenter {
		private ITextViewer viewer;
		private int start;
		private IContextInformation info;

		@Override
		public void install(IContextInformation info, ITextViewer viewer, int offset) {
			this.info = info;
			this.viewer = viewer;
			/* The '(' of the call: the open bracket before the offset */
			this.start = openBracket(viewer.getDocument(), offset);
		}

		@Override
		public boolean isContextInformationValid(int offset) {
			return start >= 0 && offset > start && openBracket(viewer.getDocument(), offset) == start;
		}

		@Override
		public boolean updatePresentation(int offset, org.eclipse.jface.text.TextPresentation presentation) {
			presentation.clear();
			String sig = info.getInformationDisplayString();
			int open = sig.indexOf('('), close = sig.lastIndexOf(')');
			if (open < 0 || close < open) {
				return true;
			}
			/* The parameters of the signature: [start, end] at its first level */
			java.util.List<int[]> params = new ArrayList<>();
			int depth = 0, from = open + 1;
			for (int i = open + 1; i <= close; i++) {
				char ch = sig.charAt(i);
				if (ch == '(' || ch == '[' || ch == '{') {
					depth++;
				} else if ((ch == ')' || ch == ']' || ch == '}') && i < close) {
					depth--;
				} else if ((ch == ',' && depth == 0) || i == close) {
					params.add(new int[] { from, i });
					from = i + 1;
				}
			}
			int[] hit = null;
			String arg = currentArgument(viewer.getDocument(), start, offset);
			java.util.regex.Matcher kw = java.util.regex.Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*=(?!=)").matcher(arg);
			if (kw.find()) {
				/* A keyword argument: the parameter with its name */
				for (int[] p : params) {
					if (sig.substring(p[0], p[1]).strip().matches("\\*{0,2}" + kw.group(1) + "\\b.*")) {
						hit = p;
					}
				}
			} else {
				/* A positional argument: the parameters in their order (not * and /, *args for the rest) */
				int index = commas(viewer.getDocument(), start, offset), n = 0;
				for (int[] p : params) {
					String t = sig.substring(p[0], p[1]).strip();
					if (t.equals("*") || t.equals("/")) {
						if (t.equals("*")) {
							break;
						}
						continue;
					}
					if (t.startsWith("**")) {
						break;
					}
					if (t.startsWith("*") || n == index) {
						hit = p;
						break;
					}
					n++;
				}
			}
			if (hit != null) {
				int a = hit[0];
				while (a < hit[1] && sig.charAt(a) == ' ') {
					a++;
				}
				presentation.addStyleRange(new org.eclipse.swt.custom.StyleRange(a, hit[1] - a, null, null, org.eclipse.swt.SWT.BOLD));
			}
			return true;
		}

		/* The text of the argument at the cursor (after the last comma at the level of the call) */
		private static String currentArgument(IDocument d, int start, int offset) {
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
						from = i + 1;
					}
				}
				return d.get(from, offset - from);
			} catch (BadLocationException e) {
				return "";
			}
		}

		/* The offset of the open '(' before the offset (strings ignored on the way), -1 if none */
		private static int openBracket(IDocument d, int offset) {
			try {
				int depth = 0;
				int limit = Math.max(0, offset - 5000);
				for (int i = offset - 1; i >= limit; i--) {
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

		/* The number of commas at the level of the call between its '(' and the offset (not in strings or brackets) */
		private static int commas(IDocument d, int start, int offset) {
			int n = 0, depth = 0;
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
						n++;
					}
				}
			} catch (BadLocationException e) {
				/* The count so far */
			}
			return n;
		}
	}
}
