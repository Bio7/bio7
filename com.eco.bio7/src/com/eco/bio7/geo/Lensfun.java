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
package com.eco.bio7.geo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the lens database of Lensfun (the XML files of an installed Lensfun,
 * e.g. by a package manager or darktable, or a chosen folder; the database is
 * licensed separately, CC BY-SA 3.0, and is not part of this program) and
 * converts a distortion calibration into the lens of the camera model.
 */
public final class Lensfun {

	/** A camera of the database. */
	public record Camera(List<String> makers, List<String> models, String mount, double crop) {
		public String name() {
			return joined(makers.get(0), models.get(0));
		}
	}

	/** A distortion calibration at a focal length (model poly3: k1; poly5: k1, k2; ptlens: a, b, c). */
	public record Distortion(String model, double focal, double realFocal, double a, double b, double c) {
	}

	/** A lens of the database. */
	public record Lens(List<String> makers, List<String> models, List<String> mounts, double crop, double aspect, String type, List<Distortion> distortions, String file) {
		public String name() {
			return joined(makers.get(0), models.get(0));
		}

		public double minFocal() {
			return distortions.stream().mapToDouble(Distortion::focal).min().orElse(Double.NaN);
		}

		public double maxFocal() {
			return distortions.stream().mapToDouble(Distortion::focal).max().orElse(Double.NaN);
		}

		/** The calibration at a focal length (a Hermite spline through the calibrated focal lengths of the same model, as Lensfun). */
		public Distortion at(double focal) {
			List<Distortion> d = new ArrayList<>(distortions);
			d.sort(Comparator.comparingDouble(Distortion::focal));
			if (d.isEmpty()) {
				return null;
			}
			if (Double.isNaN(focal) || d.size() == 1 || focal <= d.get(0).focal()) {
				return d.get(0);
			}
			for (int i = 1; i < d.size(); i++) {
				Distortion lo = d.get(i - 1), hi = d.get(i);
				if (focal <= hi.focal()) {
					if (!lo.model().equals(hi.model())) {
						return focal - lo.focal() < hi.focal() - focal ? lo : hi;
					}
					Distortion before = i >= 2 && d.get(i - 2).model().equals(lo.model()) ? d.get(i - 2) : null;
					Distortion after = i + 1 < d.size() && d.get(i + 1).model().equals(lo.model()) ? d.get(i + 1) : null;
					double t = (focal - lo.focal()) / (hi.focal() - lo.focal());
					return new Distortion(lo.model(), focal, lo.realFocal() + t * (hi.realFocal() - lo.realFocal()), spline(before, lo, hi, after, t, Distortion::a),
							spline(before, lo, hi, after, t, Distortion::b), spline(before, lo, hi, after, t, Distortion::c));
				}
			}
			return d.get(d.size() - 1);
		}

		/* The tangents from the neighbours or the secant (as Lensfun) */
		private static double spline(Distortion d1, Distortion d2, Distortion d3, Distortion d4, double t, java.util.function.ToDoubleFunction<Distortion> v) {
			/* The terms times the focal length are interpolated */
			double y2 = v.applyAsDouble(d2) * d2.focal(), y3 = v.applyAsDouble(d3) * d3.focal();
			double tg2 = d1 == null ? y3 - y2 : (y3 - v.applyAsDouble(d1) * d1.focal()) * 0.5;
			double tg3 = d4 == null ? y3 - y2 : (v.applyAsDouble(d4) * d4.focal() - y2) * 0.5;
			double t2 = t * t, t3 = t2 * t;
			double y = (2 * t3 - 3 * t2 + 1) * y2 + (t3 - 2 * t2 + t) * tg2 + (-2 * t3 + 3 * t2) * y3 + (t3 - t2) * tg3;
			return y / (d2.focal() + t * (d3.focal() - d2.focal()));
		}
	}

	/**
	 * The cameras and lenses of a database folder and the system mounts (of
	 * interchangeable lenses) with their compatible mounts; the mount of a camera
	 * with a fixed lens is no system mount.
	 */
	public record Database(Path folder, List<Camera> cameras, List<Lens> lenses, Map<String, List<String>> mounts) {

		/** True if the camera has a fixed lens (its mount is no system mount). */
		public boolean fixedLens(Camera camera) {
			return camera != null && !mounts.containsKey(camera.mount());
		}

		/* The mount and its compatible mounts */
		private Set<String> compatible(String mount) {
			Set<String> s = new LinkedHashSet<>();
			s.add(mount);
			s.addAll(mounts.getOrDefault(mount, List.of()));
			return s;
		}

		/** The camera of the EXIF make and model (null if unknown). */
		public Camera camera(String make, String model) {
			if (make == null || model == null) {
				return null;
			}
			String mk = norm(make), md = norm(model);
			Camera best = null;
			for (Camera c : cameras) {
				if (c.makers().stream().noneMatch(m -> mk.contains(norm(m)) || norm(m).contains(mk))) {
					continue;
				}
				for (String m : c.models()) {
					String n = norm(m);
					if (n.equals(md)) {
						return c;
					}
					if (best == null && (n.contains(md) || md.contains(n))) {
						best = c;
					}
				}
			}
			return best;
		}

		/** The fixed lens of a camera (empty for interchangeable lenses). */
		public List<Lens> fixed(Camera camera) {
			List<Lens> out = new ArrayList<>();
			if (fixedLens(camera)) {
				for (Lens l : lenses) {
					if (l.mounts().contains(camera.mount())) {
						out.add(l);
					}
				}
			}
			return out;
		}

		/**
		 * The lenses for a camera: the fixed lens first, then the lenses matching the
		 * text (all words, without spaces; the exact model first) of the mount of the
		 * camera and its compatible mounts (else of all mounts).
		 */
		public List<Lens> lenses(Camera camera, String text) {
			List<String> words = new ArrayList<>();
			/* Words at spaces ("10-22" is one word) */
			for (String w : (text == null ? "" : text).trim().split("\\s+")) {
				String c = compact(w).replace("|", "");
				if (!c.isEmpty()) {
					words.add(c);
				}
			}
			List<Lens> out = new ArrayList<>(fixed(camera));
			Set<String> fit = camera != null && !fixedLens(camera) ? compatible(camera.mount()) : null;
			List<Lens> found = new ArrayList<>();
			for (int pass = 0; pass < 2 && found.isEmpty(); pass++) {
				for (Lens l : lenses) {
					if (out.contains(l) || pass == 0 && fit != null && l.mounts().stream().noneMatch(fit::contains)) {
						continue;
					}
					if (pass == 1 && fit == null) {
						break;
					}
					String all = compact(String.join(" ", l.makers()) + " " + String.join(" ", l.models()) + " " + String.join(" ", l.mounts()));
					if ((!words.isEmpty() || fit != null) && words.stream().allMatch(all::contains)) {
						found.add(l);
					}
				}
				if (words.isEmpty()) {
					break;
				}
			}
			String exact = compact(text == null ? "" : text);
			if (!exact.isEmpty()) {
				found.sort(Comparator.comparingInt(l -> l.models().stream().anyMatch(m -> compact(m).endsWith(exact)) ? 0 : 1));
			}
			out.addAll(found);
			return out;
		}
	}

	private Lensfun() {
	}

	/** The folders where Lensfun installs its database (updates first). */
	public static List<Path> candidates() {
		String home = System.getProperty("user.home");
		List<Path> l = new ArrayList<>();
		for (String p : new String[] { home + "/.local/share/lensfun/updates/version_1", "/var/lib/lensfun-updates/version_1", "/opt/homebrew/share/lensfun/version_1",
				"/usr/local/share/lensfun/version_1", "/usr/share/lensfun/version_1", "/opt/local/share/lensfun/version_1",
				"/Applications/darktable.app/Contents/Resources/share/lensfun/version_1", "C:/Program Files/darktable/share/lensfun/version_1" }) {
			Path f = Path.of(p);
			if (Files.isDirectory(f)) {
				l.add(f);
			}
		}
		return l;
	}

	/** Reads the XML files of a folder. */
	public static Database read(Path folder) throws IOException {
		List<Camera> cameras = new ArrayList<>();
		List<Lens> lenses = new ArrayList<>();
		Map<String, List<String>> mounts = new HashMap<>();
		List<Path> files;
		try (Stream<Path> s = Files.list(folder)) {
			files = s.filter(p -> p.toString().endsWith(".xml")).sorted().toList();
		}
		for (Path f : files) {
			String xml = Files.readString(f, StandardCharsets.UTF_8).replaceAll("(?s)<!--.*?-->", "");
			for (String b : blocks(xml, "mount")) {
				List<String> name = texts(b, "name");
				if (!name.isEmpty()) {
					mounts.computeIfAbsent(name.get(0), k -> new ArrayList<>()).addAll(texts(b, "compat"));
				}
			}
			for (String b : blocks(xml, "camera")) {
				List<String> makers = texts(b, "maker"), models = texts(b, "model"), mount = texts(b, "mount");
				if (!makers.isEmpty() && !models.isEmpty() && !mount.isEmpty()) {
					cameras.add(new Camera(makers, models, mount.get(0), number(first(texts(b, "cropfactor")), 1)));
				}
			}
			for (String b : blocks(xml, "lens")) {
				List<Distortion> d = new ArrayList<>();
				Matcher m = Pattern.compile("<distortion\\s([^>]*)/?>").matcher(b);
				while (m.find()) {
					String a = m.group(1), model = attr(a, "model");
					double focal = number(attr(a, "focal"), Double.NaN);
					if (model == null || Double.isNaN(focal)) {
						continue;
					}
					switch (model) {
					case "poly3" -> d.add(new Distortion(model, focal, number(attr(a, "real-focal"), Double.NaN), number(attr(a, "k1"), 0), 0, 0));
					case "poly5" -> d.add(new Distortion(model, focal, number(attr(a, "real-focal"), Double.NaN), number(attr(a, "k1"), 0), number(attr(a, "k2"), 0), 0));
					case "ptlens" -> d.add(new Distortion(model, focal, number(attr(a, "real-focal"), Double.NaN), number(attr(a, "a"), 0), number(attr(a, "b"), 0), number(attr(a, "c"), 0)));
					default -> {
					}
					}
				}
				List<String> makers = texts(b, "maker"), models = texts(b, "model");
				if (!d.isEmpty() && !makers.isEmpty() && !models.isEmpty()) {
					lenses.add(new Lens(makers, models, texts(b, "mount"), number(first(texts(b, "cropfactor")), 1), aspect(first(texts(b, "aspect-ratio"))),
							first(texts(b, "type")) == null ? "rectilinear" : first(texts(b, "type")), d, f.getFileName().toString()));
				}
			}
		}
		return new Database(folder, cameras, lenses, mounts);
	}

	/**
	 * The lens of the camera model of a calibration for an image (the principal
	 * point in the center): the focal length in pixels and the radius unit of
	 * Lensfun in pixels (the half of the shorter side of the calibration images
	 * of the aspect ratio of the lens; scaled by the crop factors).
	 *
	 * @param focal      the focal length (mm) of the photo
	 * @param cameraCrop the crop factor of the camera (NaN: the one of the lens)
	 */
	public static CameraModel.Lens toLens(Lens lens, double focal, double cameraCrop, int w, int h) {
		Distortion d = lens.at(focal);
		double crop = Double.isNaN(cameraCrop) || cameraCrop <= 0 ? lens.crop() : cameraCrop;
		double halfDiagonal = Math.hypot(w, h) / 2;
		double unit = halfDiagonal * crop / lens.crop() / Math.sqrt(1 + lens.aspect() * lens.aspect());
		double f = !Double.isNaN(d.realFocal()) ? d.realFocal() : Double.isNaN(focal) ? d.focal() : focal;
		/* The focal length in pixels: the diagonal of the sensor is 43.27 mm / crop factor */
		double fpx = f * crop * Math.hypot(w, h) / 43.267;
		int model = switch (d.model()) {
		case "poly3" -> CameraModel.Lens.POLY3;
		case "poly5" -> CameraModel.Lens.POLY5;
		default -> CameraModel.Lens.PTLENS;
		};
		return new CameraModel.Lens(fpx, fpx, w / 2.0, h / 2.0, d.a(), d.b(), d.c(), 0, 0, model, unit);
	}

	/* ---------------------------------------------------------------- the XML */

	private static List<String> blocks(String xml, String tag) {
		List<String> l = new ArrayList<>();
		Matcher m = Pattern.compile("(?s)<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">").matcher(xml);
		while (m.find()) {
			l.add(m.group(1));
		}
		return l;
	}

	/* The texts of a tag (the first without a language first) */
	private static List<String> texts(String block, String tag) {
		List<String> plain = new ArrayList<>(), lang = new ArrayList<>();
		Matcher m = Pattern.compile("(?s)<" + tag + "(\\s[^>]*)?>(.*?)</" + tag + ">").matcher(block);
		while (m.find()) {
			String t = entities(m.group(2).trim());
			(m.group(1) != null && m.group(1).contains("lang") ? lang : plain).add(t);
		}
		plain.addAll(lang);
		return plain;
	}

	private static String attr(String attrs, String name) {
		Matcher m = Pattern.compile("(?:^|\\s)" + Pattern.quote(name) + "\\s*=\\s*\"([^\"]*)\"").matcher(attrs);
		return m.find() ? m.group(1) : null;
	}

	private static String first(List<String> l) {
		return l.isEmpty() ? null : l.get(0);
	}

	private static double number(String s, double def) {
		if (s == null) {
			return def;
		}
		try {
			return Double.parseDouble(s.trim());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	/* "3:2", "16:9" or "1.5" as the ratio of the long to the short side (default 3:2) */
	private static double aspect(String s) {
		if (s == null) {
			return 1.5;
		}
		String[] p = s.trim().split(":");
		double a = p.length == 2 ? number(p[0], 3) / number(p[1], 2) : number(p[0], 1.5);
		return a < 1 ? 1 / a : a;
	}

	private static String entities(String s) {
		return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
	}

	/* The maker and the model (the model often begins with the maker) */
	private static String joined(String maker, String model) {
		return model.toLowerCase(Locale.ROOT).startsWith(maker.toLowerCase(Locale.ROOT)) ? model : maker + " " + model;
	}

	/**
	 * The text in lower case without spaces and punctuation for comparisons
	 * ("EF24-105mm" = "EF 24-105mm"); "-", "/" and "." stay and numbers stay
	 * apart ("1:3.5 SN 22" is no "10-22").
	 */
	static String compact(String s) {
		String t = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9./\\-]+", " ").trim();
		return t.replaceAll("(?<=[0-9]) (?=[0-9])", "|").replace(" ", "");
	}

	static String norm(String s) {
		return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9.]+", " ").trim();
	}
}
