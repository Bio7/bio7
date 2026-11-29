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
package com.eco.bio7.snippets;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The recipes of the snippets views (R, Python) and of their reference cards:
 * the recipes of Bio7 (r_recipes.tsv, python_recipes.tsv in this package) and
 * the own recipes of the user (~/.bio7/snippets/&lt;language&gt;_recipes.tsv).
 * A line: category TAB command TAB description; lines with # are comments; a ⏎
 * in a command is a line break (e.g., the lines of a loop with their indentation).
 */
public final class RecipeBook {

	/** A recipe: its category, the code and what it does (own: of the user). */
	public record Recipe(String category, String command, String description, boolean own) {
	}

	private RecipeBook() {
	}

	/** The recipes of a language ("r", "python"): of Bio7, then the own ones. */
	public static List<Recipe> load(String language) {
		List<Recipe> recipes = new ArrayList<>();
		try (InputStream in = RecipeBook.class.getResourceAsStream(language + "_recipes.tsv")) {
			if (in != null) {
				read(new InputStreamReader(in, StandardCharsets.UTF_8), false, recipes);
			}
		} catch (IOException e) {
			/* No recipes of Bio7 */
		}
		File own = userFile(language);
		if (own.isFile()) {
			try (Reader r = Files.newBufferedReader(own.toPath(), StandardCharsets.UTF_8)) {
				read(r, true, recipes);
			} catch (IOException e) {
				/* No own recipes */
			}
		}
		return recipes;
	}

	/** The file of the own recipes of a language. */
	public static File userFile(String language) {
		return new File(System.getProperty("user.home"), ".bio7" + File.separator + "snippets" + File.separator + language + "_recipes.tsv");
	}

	/** The categories in the order of their first recipe. */
	public static List<String> categories(List<Recipe> recipes) {
		Set<String> names = new LinkedHashSet<>();
		for (Recipe r : recipes) {
			names.add(r.category());
		}
		return new ArrayList<>(names);
	}

	/** The commands of a category (e.g., for the completion of the R-Shell). */
	public static String[] commands(List<Recipe> recipes, String category) {
		return recipes.stream().filter(r -> r.category().equals(category)).map(Recipe::command).toArray(String[]::new);
	}

	/** The descriptions of a category (in the order of the commands). */
	public static String[] descriptions(List<Recipe> recipes, String category) {
		return recipes.stream().filter(r -> r.category().equals(category)).map(Recipe::description).toArray(String[]::new);
	}

	private static void read(Reader reader, boolean own, List<Recipe> out) throws IOException {
		BufferedReader in = new BufferedReader(reader);
		String line;
		while ((line = in.readLine()) != null) {
			if (line.isBlank() || line.startsWith("#")) {
				continue;
			}
			String[] parts = line.split("\t", 3);
			if (parts.length >= 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
				/* ⏎ in a command: a line break (e.g., the lines of a loop) */
				out.add(new Recipe(parts[0].strip(), parts[1].strip().replace("\u23CE", "\n"), parts.length > 2 ? parts[2].strip() : "", own));
			}
		}
	}
}
