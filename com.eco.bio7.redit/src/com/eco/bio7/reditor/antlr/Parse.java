/*******************************************************************************
 * Copyright (c) 2007-2025 M. Austenfeld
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
package com.eco.bio7.reditor.antlr;

import java.util.ArrayList;
import java.util.Map;
import java.util.Vector;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.Position;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.texteditor.IDocumentProvider;
import com.eco.bio7.reditor.antlr.ref.RRefPhaseListen;
import com.eco.bio7.reditor.antlr.refactor.ExtractInterfaceListener;
import com.eco.bio7.reditor.antlr.refactor.ParseErrorListener;
import com.eco.bio7.reditor.outline.REditorOutlineNode;
import com.eco.bio7.reditors.REditor;

/**
 * This class is the main parsing class for the R editor source.
 * 
 * @author M. Austenfeld
 *
 */
public class Parse {
	/** holds the calculated positions */
	protected final ArrayList<Position> fPositions = new ArrayList<Position>();
	private REditor editor;
	private CommonTokenStream tokens;
	private int numberOfMainParseErrors;
	private boolean isInFunctionCall = false;
	private String funcName = "";
	private boolean isInMatrixBracketCall;
	private boolean isInMatrixDoubleBracketCall;
	private String bracketMatrixName;
	private int matrixArgState;
	private int bracketCommaCount;
	private Map<String, String> currentPackageImports;
	private Map<String, String> shellCurrentPackageImports;
	private boolean isInPipeFunction;
	private String currentPipeData;
	/* The packages of the script were passed to the code completion (once, when it was opened) */
	private volatile boolean packagesForCompletionRequested;
	/* The number of the latest marker job: older ones are skipped (their markers are outdated) */
	private final java.util.concurrent.atomic.AtomicLong markerGeneration = new java.util.concurrent.atomic.AtomicLong();

	public Map<String, String> getShellCurrentPackageImports() {
		return shellCurrentPackageImports;
	}

	public boolean isInPipeFunction() {
		return isInPipeFunction;
	}

	public String getCurrentPipeData() {
		return currentPipeData;
	}

	/* For the use in the Quickfix package import! */
	public Map<String, String> getCurrentPackageImports() {
		return currentPackageImports;
	}

	public int getBracketCommaCount() {
		return bracketCommaCount;
	}

	public int getMatrixArgState() {
		return matrixArgState;
	}

	public boolean isInMatrixBracketCall() {
		return isInMatrixBracketCall;
	}

	public boolean isInMatrixDoubleBracketCall() {
		return isInMatrixDoubleBracketCall;
	}

	public String getBracketMatrixName() {
		return bracketMatrixName;
	}

	public Parse(REditor editor) {

		this.editor = editor;

	}

	/** Returns true if the editor of this parser is open (not closed and disposed). */
	public boolean isEditorOpen() {
		return editor != null && editor.getDocumentProvider() != null && editor.getEditorInput() != null;
	}

	public boolean isInFunctionCall() {
		return isInFunctionCall;
	}

	public String getFuncName() {
		return funcName;
	}

	public CommonTokenStream getTokens() {
		return tokens;
	}

	/**
	 * A method to return the number of parse errors of the main parse process.
	 * 
	 * @return the number of errors of the main parsing process when the editor
	 *         source is changed!
	 */
	public int getNumberOfMainParseErrors() {
		return numberOfMainParseErrors;
	}

	/**
	 * A method to parse the editor code with an ANTLR generated R parser. Called,
	 * e.g., from the editor reconciler.
	 */

	/*
	 * Synchronized: the reconciler and jobs (e.g., after reloading the code
	 * completion) don't parse the same editor at the same time (all callers run in
	 * background threads)
	 */
	public synchronized void parse() {

		IDocumentProvider dp = editor.getDocumentProvider();
		if (dp==null) {
			return;
		}
		IEditorInput inp = editor.getEditorInput();
		if (inp == null) {
			return;
		}
		
		if (dp.getDocument(inp) == null) {
			return;
		}
		Vector<REditorOutlineNode> editorOldNodes = editor.nodes;
		/* Create the category base node for the outline! */
		editor.createNodes();
		/* Create all collected markers in a job! */
		/*
		 * ErrorWarnMarkerDeletion deleteMarkerJob = new
		 * ErrorWarnMarkerDeletion("Delete Markers", editor);
		 * 
		 * deleteMarkerJob.addJobChangeListener(new JobChangeAdapter() { public void
		 * done(IJobChangeEvent event) { if (event.getResult().isOK()) {
		 * 
		 * } else {
		 * 
		 * } } }); deleteMarkerJob.setUser(true); deleteMarkerJob.schedule();
		 */
		
		IDocument doc = dp.getDocument(inp);

		CodePointCharStream input =  CharStreams.fromString(doc.get());
		RLexer lexer = new RLexer(input);

		CommonTokenStream tokens = new CommonTokenStream(lexer);

		UnderlineListener li = new UnderlineListener();
		RFilter filter = new RFilter(tokens);
		/*
		 * We have to remove the filter, too! Else we get error messages on the console!
		 */
		filter.removeErrorListeners();
		// filter.addErrorListener(li);

		filter.stream(); // call start rule: stream
		tokens.seek(0);

		RParser parser = new RParser(tokens);
		parser.removeErrorListeners();
		/*
		 * Add some modified error messages by implementing a custom error strategy!
		 */
		parser.setErrorHandler(new RErrorStrategy());
		parser.setBuildParseTree(true);

		lexer.removeErrorListeners();
		// lexer.addErrorListener(li);
		parser.removeErrorListeners();
		// parser.getInterpreter().setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		parser.addErrorListener(li);

		ParseTreeWalker walker = new ParseTreeWalker();

		/* Fast SLL parse first, the full LL parse only if needed */
		RuleContext tree = TwoStageParse.prog(parser, tokens, li);
		/* Create the listener to create the outline, etc. */
		RBaseListen list = new RBaseListen(tokens, editor, parser);

		list.startStop.clear();
		walker.walk(list, tree);

		RRefPhaseListen ref = new RRefPhaseListen(tokens, list, parser);
		walker.walk(ref, tree);
		/* For the use in the Quickfix package import! */
		currentPackageImports = ref.getCurrentPackageImports();
		/* The first parse (the script was opened): its packages for the code completion (in a job, if enabled) */
		if (!packagesForCompletionRequested) {
			packagesForCompletionRequested = true;
			com.eco.bio7.reditor.actions.PackageCompletionOnOpen.scriptOpened(new java.util.ArrayList<>(currentPackageImports.keySet()), this);
		}
		/*
		 * long startTime = System.currentTimeMillis();
		 * 
		 * long stopTime = System.currentTimeMillis(); long elapsedTime = stopTime -
		 * startTime; System.out.println(elapsedTime);
		 */

		fPositions.clear();

		for (int i = 0; i < list.startStop.size(); i++) {

			String pos = (String) list.startStop.get(i);
			String[] val = pos.split(",");

			fPositions.add(new Position(Integer.parseInt(val[0]), Integer.parseInt(val[1])));

		}

		/* The outline also with syntax errors (the parser recovers from them), the folding only without errors */
		numberOfMainParseErrors = li.getNumberOfListenSyntaxErrors();
		final boolean noErrors = numberOfMainParseErrors == 0;
		Display.getDefault().asyncExec(new Runnable() {
			public void run() {
				if (noErrors) {
					editor.updateFoldingStructure(fPositions);
				}
				editor.outlineInputChanged(editorOldNodes, editor.nodes);
			}
		});
		/* Unclosed brackets are marked where they are (not at the next token) */
		BracketCheck.apply(tokens.getTokens(), li.getErrWarn());
		/* Missing commas, unclosed strings, return x, 1:length(x), %>% (with quick fixes) */
		CodeChecks.apply(tokens.getTokens(), li.getErrWarn(), currentPackageImports == null ? null : currentPackageImports.keySet());
		/* Create all collected markers in a job! (skipped if a newer parse already scheduled its markers) */
		long generation = markerGeneration.incrementAndGet();
		ErrorWarnMarkerCreation markerJob = new ErrorWarnMarkerCreation("Create Markers", editor, li.getErrWarn(),
				() -> generation == markerGeneration.get());

		/*
		 * markerJob.addJobChangeListener(new JobChangeAdapter() { public void
		 * done(IJobChangeEvent event) { if (event.getResult().isOK()) {
		 * 
		 * } else {
		 * 
		 * } } });
		 */
		markerJob.setUser(true);
		markerJob.schedule();

	}

	/**
	 * A method to parse the code at a specific offset to calculate completion
	 * proposals in scope, roxygen comments and the refactor rename scope.
	 * 
	 * @param offset
	 *            the offset in the document
	 * @return the RefBaseListen class which holds the scope vars, etc.
	 */
	public RRefPhaseListen parseFromOffset(int offset) {
		Vector<REditorOutlineNode> editorOldNodes = editor.nodes;
		/* Create the category base node for the outline! */
		editor.createNodes();

		IDocumentProvider dp = editor.getDocumentProvider();
		IDocument doc = dp.getDocument(editor.getEditorInput());

		CodePointCharStream input =  CharStreams.fromString(doc.get());
		RLexer lexer = new RLexer(input);

		tokens = new CommonTokenStream(lexer);

		UnderlineListener li = new UnderlineListener();
		RFilter filter = new RFilter(tokens);
		/*
		 * We have to remove the filter, too! Else we get error messages on the console!
		 */
		filter.removeErrorListeners();
		// filter.addErrorListener(li);

		filter.stream(); // call start rule: stream
		tokens.seek(0);

		RParser parser = new RParser(tokens);
		parser.removeErrorListeners();
		/*
		 * Add some modified error messages by implementing a custom error strategy!
		 */
		parser.setErrorHandler(new RErrorStrategy());
		parser.setBuildParseTree(true);

		lexer.removeErrorListeners();
		// lexer.addErrorListener(li);
		parser.removeErrorListeners();
		// parser.getInterpreter().setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		parser.addErrorListener(li);

		ParseTreeWalker walker = new ParseTreeWalker();

		/* Fast SLL parse first, the full LL parse only if needed */
		RuleContext tree = TwoStageParse.prog(parser, tokens, li);
		/* Create the listener to create the outline, etc. */
		RBaseListen list = new RBaseListen(tokens, editor, parser);

		list.startStop.clear();
		walker.walk(list, tree);

		RRefPhaseListen ref = new RRefPhaseListen(tokens, list, parser, offset);
		walker.walk(ref, tree);
		/* For the use in the Quickfix package import! */
		currentPackageImports = ref.getCurrentPackageImports();
		/* Important to update the code folding positions! */
		fPositions.clear();

		for (int i = 0; i < list.startStop.size(); i++) {

			String pos = (String) list.startStop.get(i);
			String[] val = pos.split(",");

			fPositions.add(new Position(Integer.parseInt(val[0]), Integer.parseInt(val[1])));

		}

		/* The outline also with syntax errors (the parser recovers from them), the folding only without errors */
		numberOfMainParseErrors = li.getNumberOfListenSyntaxErrors();
		final boolean noErrors = numberOfMainParseErrors == 0;
		Display.getDefault().asyncExec(new Runnable() {
			public void run() {
				if (noErrors) {
					editor.updateFoldingStructure(fPositions);
				}
				editor.outlineInputChanged(editorOldNodes, editor.nodes);
			}
		});
		/* We don't need error marker creation here! */

		return ref;
	}

	/* Here we parse the text and test for possible errors! */
	/**
	 * A special parse process for the R-Shell!
	 * 
	 * @param fullText
	 *            the shell evaluate text.
	 * @return a boolean indicating errors.
	 */
	public boolean parseShellSource(String fullText, int offset) {
		boolean errors;
		shellError = null;
		CodePointCharStream input =  CharStreams.fromString(fullText);
		RLexer lexer = new RLexer(input);
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		// bufferTokenStream = new BufferedTokenStream(lexer);
		RFilter filter = new RFilter(tokens);
		filter.removeErrorListeners();
		filter.stream(); // call start rule: stream
		tokens.seek(0);
		ParseErrorListener parseErrorListener = new ParseErrorListener();
		RParser parser = new RParser(tokens);

		lexer.removeErrorListeners();
		// lexer.addErrorListener(li);
		parser.removeErrorListeners();
		/*
		 * Here we add a custom error listener instead of the default Underline listener
		 * because we only want to capture the standard ANTLR errors for the console!
		 */
		parser.addErrorListener(parseErrorListener);
		/* The first error as a message for the error indicator of the R-Shell */
		org.antlr.v4.runtime.BaseErrorListener recorder = new org.antlr.v4.runtime.BaseErrorListener() {
			@Override
			public void syntaxError(org.antlr.v4.runtime.Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine, String msg,
					org.antlr.v4.runtime.RecognitionException e) {
				if (shellError == null) {
					shellError = shellMessage(fullText, offendingSymbol, charPositionInLine, msg);
				}
			}
		};
		parser.addErrorListener(recorder);
		lexer.addErrorListener(recorder);

		RuleContext tree = parser.prog();
		ParseTreeWalker walker = new ParseTreeWalker(); // create standard
														// walker
		/*
		 * In this case the offset is only used for the R-Shell to calculate if we are
		 * in a method call!
		 */
		ExtractInterfaceListener extractor = new ExtractInterfaceListener(tokens, parser, false, offset);
		walker.walk(extractor, tree);
		isInFunctionCall = extractor.isInVarCall();
		isInMatrixBracketCall = extractor.isInMatrixBracketCall();
		isInMatrixDoubleBracketCall = extractor.isInMatrixDoubleBracketCall();
		bracketMatrixName = extractor.getBracketMatrixName();
		funcName = extractor.getFuncName();
		matrixArgState = extractor.getMatrixArgState();
		bracketCommaCount = extractor.getBracketCommaCount();
		isInPipeFunction = extractor.isInPipeFunction();
		currentPipeData = extractor.getCurrentPipeData();
		shellCurrentPackageImports = extractor.getCurrentPackageImports();

		// System.out.println(funcName);
		if (parser.getNumberOfSyntaxErrors() == 0 && shellError == null) {
			errors = false;
		} else {
			errors = true;
			if (shellError == null) {
				shellError = "Parse error! Please enter valid R commands!";
			}
		}

		return errors;
	}

	/* The message of the first syntax error of the R-Shell (null: no error) */
	private String shellError;

	/**
	 * The message of the first syntax error of the last parse of the R-Shell (e.g.,
	 * "Column 7: unexpected ')'"), null if the input has no error.
	 */
	public String getShellError() {
		return shellError;
	}

	/*
	 * A short message for an error of ANTLR (its messages list all expected tokens,
	 * e.g., "mismatched input ')' expecting {'function', NUM, ...}")
	 */
	static String shellMessage(String text, Object offendingSymbol, int column, String msg) {
		org.antlr.v4.runtime.Token token = offendingSymbol instanceof org.antlr.v4.runtime.Token t ? t : null;
		String unclosed = unclosed(text);
		String at = "Column " + (column + 1) + ": ";
		boolean end = token != null && token.getType() == org.antlr.v4.runtime.Token.EOF || msg.contains("<EOF>");
		if (end) {
			if (unclosed != null) {
				return unclosed;
			}
			/* The code ends with an operator (e.g., "x <- 3 +", "if (a) b else") or two values follow each other */
			java.util.regex.Matcher op = java.util.regex.Pattern
					.compile("(<<-|<-|->|%[^%]*%|\\|>|&&|\\|\\||[-+*/^=<>!&|$@~:,?]|\\belse|\\bfunction|\\bin)\\s*$")
					.matcher(text);
			if (op.find()) {
				return "Incomplete expression: the code ends with '" + op.group(1).strip() + "'";
			}
			return "Invalid syntax (e.g., two values without an operator or a missing ';')";
		}
		/* The messages of the checks of the grammar (e.g., "Err3:Too many parentheses ...") */
		if (msg.matches("^(Err|Warn)\\d+:.*")) {
			String text2 = msg.replaceFirst("^(Err|Warn)\\d+:", "").replaceFirst("!$", "");
			return at + Character.toLowerCase(text2.charAt(0)) + text2.substring(1);
		}
		if (msg.startsWith("token recognition error")) {
			if (unclosed != null) {
				return unclosed;
			}
			String bad = msg.replaceFirst("^token recognition error at: ", "");
			return at + "invalid character " + bad;
		}
		java.util.regex.Matcher missing = java.util.regex.Pattern.compile("^missing (.+?) at '(.*)'$").matcher(msg);
		if (missing.matches()) {
			return at + "missing " + missing.group(1) + " before '" + missing.group(2) + "'";
		}
		if (token != null && (msg.startsWith("mismatched input") || msg.startsWith("extraneous input") || msg.startsWith("no viable alternative"))) {
			String expecting = "";
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("expecting (.+)$").matcher(msg);
			/* Only a short list of the expected tokens (e.g., ')' or ']') */
			if (m.find() && !m.group(1).startsWith("{")) {
				expecting = ", expected " + m.group(1);
			}
			return at + "unexpected '" + token.getText() + "'" + expecting;
		}
		return at + msg;
	}

	/* An unclosed string or bracket of R code (comments and strings skipped), null if none */
	static String unclosed(String text) {
		java.util.ArrayDeque<Character> open = new java.util.ArrayDeque<>();
		char quote = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (quote != 0) {
				if (c == '\\') {
					i++;
				} else if (c == quote) {
					quote = 0;
				}
			} else if (c == '#') {
				while (i < text.length() && text.charAt(i) != '\n') {
					i++;
				}
			} else if (c == '"' || c == '\'' || c == '`') {
				quote = c;
			} else if (c == '(' || c == '[' || c == '{') {
				open.push(c);
			} else if ((c == ')' || c == ']' || c == '}') && !open.isEmpty()) {
				open.pop();
			}
		}
		if (quote != 0) {
			return "The string is not closed (missing " + quote + ")";
		}
		if (!open.isEmpty()) {
			char c = open.peek();
			char close = c == '(' ? ')' : c == '[' ? ']' : '}';
			return "'" + c + "' is not closed (missing '" + close + "')";
		}
		return null;
	}

}
