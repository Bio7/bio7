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


package com.eco.bio7.rbridge;

/*The class is shared by the PrintExpression and PrintR actions.*/
public class RFunctions {
	private static RFunctions propsHistInstance;
	
	
	/*
	 * The R recipes (r_recipes.tsv, see the R Snippets view) by category, e.g.,
	 * for the lists of the completion shell
	 */
	private final java.util.List<com.eco.bio7.snippets.RecipeBook.Recipe> recipes = com.eco.bio7.snippets.RecipeBook.load("r");
	public String[] variables = com.eco.bio7.snippets.RecipeBook.commands(recipes, "Variables");
	public String[] variablesContext = com.eco.bio7.snippets.RecipeBook.descriptions(recipes, "Variables");
	public String[] data = com.eco.bio7.snippets.RecipeBook.commands(recipes, "Data");
	public String[] dataContext = com.eco.bio7.snippets.RecipeBook.descriptions(recipes, "Data");
	public String[] math = com.eco.bio7.snippets.RecipeBook.commands(recipes, "Math");
	public String[] mathContext = com.eco.bio7.snippets.RecipeBook.descriptions(recipes, "Math");
	public String[] statistics = com.eco.bio7.snippets.RecipeBook.commands(recipes, "Statistics");
	public String[] statisticsContext = com.eco.bio7.snippets.RecipeBook.descriptions(recipes, "Statistics");
	public String[] spatialStats = com.eco.bio7.snippets.RecipeBook.commands(recipes, "Spatial Statistics");
	public String[] spatialStatsContext = com.eco.bio7.snippets.RecipeBook.descriptions(recipes, "Spatial Statistics");
	public String[] matrix = com.eco.bio7.snippets.RecipeBook.commands(recipes, "Matrix");
	public String[] matrixContext = com.eco.bio7.snippets.RecipeBook.descriptions(recipes, "Matrix");
	public String[] imageAnalysis = com.eco.bio7.snippets.RecipeBook.commands(recipes, "Image Analysis");
	public String[] imageAnalysisContext = com.eco.bio7.snippets.RecipeBook.descriptions(recipes, "Image Analysis");

	private String[] history = new String[200];
	private String[] temphistory = new String[200];

	public RFunctions() {
		propsHistInstance = this;
		initHistory();

	}

	private void initHistory() {
		for (int i = 0; i < history.length; i++) {
			history[i] = "";
			temphistory[i] = "";
		}
	}

	public static RFunctions getPropsHistInstance() {
		return propsHistInstance;
	}

	public String[] getHistory() {
		return history;
	}

	public String[] getTemphistory() {
		return temphistory;
	}

}
