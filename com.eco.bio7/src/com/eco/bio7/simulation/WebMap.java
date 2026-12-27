package com.eco.bio7.simulation;

import java.io.File;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.SpatialReference;

/**
 * A web map opened with GDAL for an extent: tiles of 256 pixels in Web Mercator
 * (XYZ, {-y}: TMS), a WMS (an address with SERVICE=WMS and LAYERS=...) or a
 * WMTS (the address of its WMTSCapabilities.xml, with ",layer=..." if it has
 * several layers). The levels of the map (0: the finest) are the dataset and
 * its overviews; a WMS gets levels down to the finest zoom level given
 * (requests of 1024 x 1024 pixels).
 */
public final class WebMap implements AutoCloseable {

	/** The kinds of web maps. */
	public enum Kind {
		XYZ, WMS, WMTS
	}

	/* The pixels of a request of a WMS */
	private static final int WMS_BLOCK = 1024;

	private final GdalDataset dataset;
	private final Kind kind;
	private final String attribution;
	private final double[] gt;
	private final int width, height, blockW, blockH;
	private final int[][] levelSizes;

	private WebMap(GdalDataset dataset, Kind kind, String attribution) {
		this.dataset = dataset;
		this.kind = kind;
		this.attribution = attribution;
		if (dataset.bandCount() == 0) {
			String layers = String.join(", ", dataset.metadata("SUBDATASETS").entrySet().stream().filter(e -> e.getKey().endsWith("_DESC")).map(Map.Entry::getValue).limit(12).toList());
			dataset.close();
			throw new IllegalArgumentException("The web map has several layers: add \",layer=<name>\" to the address of the WMTS" + (layers.isEmpty() ? "." : " (" + layers + ")."));
		}
		gt = dataset.geoTransform();
		width = dataset.width();
		height = dataset.height();
		int[] b = dataset.band(1).blockSize();
		/* A WMTS of GDAL shows blocks of 128 pixels; its requests are the tiles of the service (256 pixels) */
		int least = kind == Kind.WMTS ? 256 : 1;
		blockW = Math.max(least, b[0]);
		blockH = Math.max(least, b[1]);
		int n = dataset.band(1).overviewCount();
		levelSizes = new int[n + 1][];
		levelSizes[0] = new int[] { width, height };
		for (int i = 0; i < n; i++) {
			levelSizes[i + 1] = dataset.band(1).overviewSize(i);
		}
	}

	/** The kind of a web map address. */
	public static Kind kind(String address) {
		String u = address.strip().toUpperCase(Locale.ROOT);
		if (u.startsWith("WMTS:") || u.contains("WMTSCAPABILITIES") || u.contains("SERVICE=WMTS")) {
			return Kind.WMTS;
		}
		if (u.startsWith("WMS:") || u.contains("SERVICE=WMS")) {
			return Kind.WMS;
		}
		return Kind.XYZ;
	}

	/**
	 * Opens a web map (a known name, the name of a web map of the preferences or an
	 * address) for an extent of a coordinate system (needed for a WMS).
	 *
	 * @param attribution the attribution of an address (null: the one of the map)
	 */
	public static WebMap open(String source, String attribution, String crs, double minX, double minY, double maxX, double maxY) {
		return open(source, attribution, -1, crs, minX, minY, maxX, maxY);
	}

	/**
	 * Opens a web map (see open(source, attribution, crs, ...)) with the finest
	 * zoom level of an address (-1: the one of the map, 18 for an address).
	 */
	public static WebMap open(String source, String attribution, int finestZoom, String crs, double minX, double minY, double maxX, double maxY) {
		String[] r = MapBackgrounds.resolve(source);
		String url = r[0], text = attribution != null ? attribution : r[1];
		int zoom = finestZoom >= 0 ? finestZoom : Integer.parseInt(r[2]);
		Kind kind = kind(url);
		GdalDataset d = switch (kind) {
		case XYZ -> Gdal.open(MapBackgrounds.xyzDataset(url, zoom));
		case WMTS -> Gdal.open(url.regionMatches(true, 0, "WMTS:", 0, 5) ? url : "WMTS:" + url);
		case WMS -> Gdal.open(wmsDataset(url.regionMatches(true, 0, "WMS:", 0, 4) ? url.substring(4) : url, zoom, crs, minX, minY, maxX, maxY));
		};
		return new WebMap(d, kind, text);
	}

	public Kind kind() {
		return kind;
	}

	/** The attribution of the map (null if unknown). */
	public String attribution() {
		return attribution;
	}

	/** The dataset of GDAL (closed with the map). */
	public GdalDataset dataset() {
		return dataset;
	}

	/** The number of levels (0: the finest). */
	public int levels() {
		return levelSizes.length;
	}

	/** The pixel size of a level in the units of the map: {x, y}. */
	private double[] resolution(int level) {
		return new double[] { Math.abs(gt[1]) * width / levelSizes[level][0], Math.abs(gt[5]) * height / levelSizes[level][1] };
	}

	/**
	 * The coarsest level at least as fine as an image of width x height pixels
	 * over an extent (1 % tolerance; the finest level if none) and its number of
	 * tiles (requests): {level, tiles}.
	 */
	public int[] plan(String crs, double minX, double minY, double maxX, double maxY, int w, int h) {
		double[] e = extentInMap(crs, minX, minY, maxX, maxY);
		double tx = (e[2] - e[0]) / w * 1.01, ty = (e[3] - e[1]) / h * 1.01;
		int level = 0;
		for (int k = levelSizes.length - 1; k >= 0; k--) {
			double[] r = resolution(k);
			if (r[0] <= tx && r[1] <= ty) {
				level = k;
				break;
			}
		}
		return new int[] { level, tiles(level, e) };
	}

	/* The blocks (tiles, requests) of a level over an extent in the units of the map */
	private int tiles(int level, double[] e) {
		double[] r = resolution(level);
		int lw = levelSizes[level][0], lh = levelSizes[level][1];
		double x0 = (e[0] - gt[0]) / r[0], x1 = (e[2] - gt[0]) / r[0];
		/* The rows from the top (a negative pixel height) */
		double y0 = (gt[3] - e[3]) / r[1], y1 = (gt[3] - e[1]) / r[1];
		if (gt[5] > 0) {
			y0 = (e[1] - gt[3]) / r[1];
			y1 = (e[3] - gt[3]) / r[1];
		}
		long bx0 = clamp((long) Math.floor(x0 / blockW), lw, blockW), bx1 = clamp((long) Math.floor((x1 - 1e-6) / blockW), lw, blockW);
		long by0 = clamp((long) Math.floor(y0 / blockH), lh, blockH), by1 = clamp((long) Math.floor((y1 - 1e-6) / blockH), lh, blockH);
		return (int) Math.min(Integer.MAX_VALUE, (bx1 - bx0 + 1) * (by1 - by0 + 1));
	}

	private static long clamp(long b, int size, int block) {
		return Math.max(0, Math.min((size - 1) / block, b));
	}

	/**
	 * The pixel size in the units of a coordinate system of a level over an extent
	 * (not finer than the level in both axes).
	 */
	public double pixelSize(int level, String crs, double minX, double minY, double maxX, double maxY) {
		double[] e = extentInMap(crs, minX, minY, maxX, maxY), r = resolution(level);
		return Math.max(r[0] * (maxX - minX) / (e[2] - e[0]), r[1] * (maxY - minY) / (e[3] - e[1]));
	}

	/** The size of a pixel of a level on the ground (meters, in the center of an extent). */
	public double groundSize(int level, String crs, double minX, double minY, double maxX, double maxY) {
		double[] e = extentInMap(crs, minX, minY, maxX, maxY), r = resolution(level);
		double cx = (e[0] + e[2]) / 2, cy = (e[1] + e[3]) / 2;
		try (SpatialReference src = SpatialReference.fromWkt(dataset.projection()); SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform t = src.transformTo(wgs)) {
			double[] a = t.transform(cx, cy), b = t.transform(cx + r[0] * 100, cy);
			return distance(a[0], a[1], b[0], b[1]) / 100;
		}
	}

	/* The distance of two points (longitude/latitude) in meters */
	static double distance(double lon1, double lat1, double lon2, double lat2) {
		double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
		double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
		return 6371008.8 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
	}

	/**
	 * The map warped to an extent: the packed RGB pixels row by row from the top,
	 * read in strips (3 bytes per pixel besides the result).
	 *
	 * @param level the level of the map (see plan), -1: chosen by GDAL
	 */
	public int[] rgb(String crs, double minX, double minY, double maxX, double maxY, int w, int h, int level) {
		String ovr = level < 0 ? "AUTO" : level == 0 ? "NONE" : String.valueOf(level - 1);
		try (GdalDataset out = Gdal.warp(dataset, "", "-of", "MEM", "-t_srs", crs, "-te", MapBackgrounds.num(minX), MapBackgrounds.num(minY), MapBackgrounds.num(maxX), MapBackgrounds.num(maxY), "-ts",
				String.valueOf(w), String.valueOf(h), "-r", "bilinear", "-ovr", ovr, "-ot", "Byte", "-wo", "NUM_THREADS=ALL_CPUS")) {
			int bands = Math.min(3, out.bandCount());
			int[] rgb = new int[w * h];
			boolean empty = true;
			int strip = Math.max(1, (1 << 22) / w);
			for (int y = 0; y < h; y += strip) {
				int rows = Math.min(strip, h - y);
				byte[] r = out.band(1).readBytes(0, y, w, rows);
				byte[] g = bands > 1 ? out.band(2).readBytes(0, y, w, rows) : r;
				byte[] b = bands > 2 ? out.band(3).readBytes(0, y, w, rows) : r;
				int o = y * w;
				for (int i = 0; i < r.length; i++) {
					int v = (r[i] & 255) << 16 | (g[i] & 255) << 8 | (b[i] & 255);
					rgb[o + i] = v;
					if (v != 0) {
						empty = false;
					}
				}
			}
			if (empty) {
				throw new IllegalStateException("The web map could not be loaded (an internet connection is needed, or the area is outside of the map): no data");
			}
			return rgb;
		}
	}

	/** The extent in the units of the map (minX, minY, maxX, maxY) of an extent of a coordinate system: its edges transformed. */
	public double[] extentInMap(String crs, double minX, double minY, double maxX, double maxY) {
		double[] e = transformExtent(crs, dataset.projection(), minX, minY, maxX, maxY);
		/* Within the map */
		double mx0 = gt[0], mx1 = gt[0] + gt[1] * width, my0 = gt[3] + gt[5] * height, my1 = gt[3];
		double ax = Math.min(mx0, mx1), bx = Math.max(mx0, mx1), ay = Math.min(my0, my1), by = Math.max(my0, my1);
		double[] c = { Math.max(ax, e[0]), Math.max(ay, e[1]), Math.min(bx, e[2]), Math.min(by, e[3]) };
		if (!(c[2] > c[0]) || !(c[3] > c[1])) {
			throw new IllegalArgumentException("The extent is outside of the web map.");
		}
		return c;
	}

	/* An extent of one coordinate system in another one: its edges (33 points each) transformed */
	static double[] transformExtent(String from, String to, double minX, double minY, double maxX, double maxY) {
		try (SpatialReference src = SpatialReference.fromUserInput(from); SpatialReference dst = SpatialReference.fromUserInput(to); CoordinateTransform t = src.transformTo(dst)) {
			int n = 33;
			double[] x = new double[4 * n], y = new double[4 * n];
			for (int i = 0; i < n; i++) {
				double f = i / (double) (n - 1), px = minX + (maxX - minX) * f, py = minY + (maxY - minY) * f;
				x[i] = px;
				y[i] = minY;
				x[n + i] = px;
				y[n + i] = maxY;
				x[2 * n + i] = minX;
				y[2 * n + i] = py;
				x[3 * n + i] = maxX;
				y[3 * n + i] = py;
			}
			t.transform(x, y);
			double[] e = { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
			for (int i = 0; i < x.length; i++) {
				if (Double.isFinite(x[i]) && Double.isFinite(y[i])) {
					e[0] = Math.min(e[0], x[i]);
					e[1] = Math.min(e[1], y[i]);
					e[2] = Math.max(e[2], x[i]);
					e[3] = Math.max(e[3], y[i]);
				}
			}
			if (!(e[2] > e[0]) || !(e[3] > e[1])) {
				throw new IllegalArgumentException("The extent can't be transformed into the coordinate system of the web map.");
			}
			return e;
		}
	}

	/** The parameters of a WMS address (the keys in upper case) and its address without them: {address, parameters}. */
	public static Map<String, String> wmsParameters(String url, StringBuilder base) {
		Map<String, String> p = new LinkedHashMap<>();
		int q = url.indexOf('?');
		base.append(q < 0 ? url : url.substring(0, q));
		StringBuilder rest = new StringBuilder();
		if (q >= 0) {
			for (String kv : url.substring(q + 1).split("&")) {
				if (kv.isEmpty()) {
					continue;
				}
				int i = kv.indexOf('=');
				String k = (i < 0 ? kv : kv.substring(0, i)), v = i < 0 ? "" : kv.substring(i + 1);
				String ku = k.toUpperCase(Locale.ROOT);
				switch (ku) {
				case "SERVICE", "REQUEST", "VERSION", "LAYERS", "STYLES", "CRS", "SRS", "FORMAT", "TRANSPARENT", "BBOX", "WIDTH", "HEIGHT" -> p.put(ku, URLDecoder.decode(v, StandardCharsets.UTF_8));
				default -> rest.append(rest.isEmpty() ? "" : "&").append(kv);
				}
			}
		}
		if (!rest.isEmpty()) {
			base.append('?').append(rest);
		}
		return p;
	}

	/*
	 * The description of GDAL of a WMS for an extent: the extent in the
	 * coordinate system of the WMS (CRS or SRS of the address, EPSG:3857 if none),
	 * the finest pixel size of a zoom level of Web Mercator, requests of 1024 x 1024
	 * pixels and the levels down to one request.
	 */
	static String wmsDataset(String url, int zoom, String crs, double minX, double minY, double maxX, double maxY) {
		StringBuilder base = new StringBuilder();
		Map<String, String> p = wmsParameters(url, base);
		String layers = p.get("LAYERS");
		if (layers == null || layers.isBlank()) {
			throw new IllegalArgumentException("The address of the WMS needs LAYERS=<name> (see its GetCapabilities): " + url);
		}
		String version = p.getOrDefault("VERSION", "1.3.0");
		String wmsCrs = p.containsKey("CRS") ? p.get("CRS") : p.getOrDefault("SRS", "EPSG:3857");
		/* The image directly in the coordinate system of the target if the WMS offers it for the layers (no reprojection) */
		String target = epsg(crs);
		if (target != null && !target.equalsIgnoreCase(wmsCrs) && wmsOffers(base.toString(), version, layers, target)) {
			wmsCrs = target;
		}
		String format = p.getOrDefault("FORMAT", "image/png");
		double[] e = transformExtent(crs, wmsCrs, minX, minY, maxX, maxY);
		/* A margin of 1 % */
		double mx = (e[2] - e[0]) * 0.01, my = (e[3] - e[1]) * 0.01;
		e = new double[] { e[0] - mx, e[1] - my, e[2] + mx, e[3] + my };
		/* The finest pixel size: the one of the zoom level on the ground in the units of the WMS */
		double metersPerUnit;
		double[] center;
		try (SpatialReference src = SpatialReference.fromUserInput(wmsCrs); SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform t = src.transformTo(wgs)) {
			double cx = (e[0] + e[2]) / 2, cy = (e[1] + e[3]) / 2, step = (e[2] - e[0]) / 100;
			center = t.transform(cx, cy);
			double[] b = t.transform(cx + step, cy);
			metersPerUnit = distance(center[0], center[1], b[0], b[1]) / step;
		}
		double ground = MapBackgrounds.tileResolution(zoom) * Math.cos(Math.toRadians(center[1]));
		double res = ground / metersPerUnit;
		long sx = Math.max(1, (long) Math.ceil((e[2] - e[0]) / res)), sy = Math.max(1, (long) Math.ceil((e[3] - e[1]) / res));
		int overviews = (int) Math.max(0, Math.ceil(Math.log(Math.max(sx, sy) / (double) WMS_BLOCK) / Math.log(2)));
		boolean v13 = version.startsWith("1.3");
		/* WMS 1.3.0: the BBOX in the axis order of the CRS (e.g., EPSG:4326 and EPSG:3035 north first) */
		boolean northFirst = v13 && northFirst(wmsCrs);
		File cache = new File(System.getProperty("java.io.tmpdir"), "bio7_map_tiles");
		return "<GDAL_WMS><Service name=\"WMS\"><Version>" + xml(version) + "</Version><ServerUrl>" + xml(base.toString()) + "</ServerUrl>" //
				+ "<Layers>" + xml(layers) + "</Layers><Styles>" + xml(p.getOrDefault("STYLES", "")) + "</Styles>" //
				+ (v13 ? "<CRS>" + xml(wmsCrs) + "</CRS>" : "<SRS>" + xml(wmsCrs) + "</SRS>") + "<ImageFormat>" + xml(format) + "</ImageFormat><Transparent>FALSE</Transparent>"
				+ (northFirst ? "<BBoxOrder>yxYX</BBoxOrder>" : "") + "</Service>" //
				+ "<DataWindow><UpperLeftX>" + MapBackgrounds.num(e[0]) + "</UpperLeftX><UpperLeftY>" + MapBackgrounds.num(e[3]) + "</UpperLeftY><LowerRightX>" + MapBackgrounds.num(e[2])
				+ "</LowerRightX><LowerRightY>" + MapBackgrounds.num(e[1]) + "</LowerRightY><SizeX>" + sx + "</SizeX><SizeY>" + sy + "</SizeY></DataWindow>" //
				+ "<Projection>" + xml(wmsCrs) + "</Projection><BandsCount>3</BandsCount><BlockSizeX>" + WMS_BLOCK + "</BlockSizeX><BlockSizeY>" + WMS_BLOCK + "</BlockSizeY>" //
				+ "<OverviewCount>" + overviews + "</OverviewCount><MaxConnections>2</MaxConnections><UserAgent>Bio7 map</UserAgent><ZeroBlockHttpCodes>204,404</ZeroBlockHttpCodes>" //
				+ "<Cache><Path>" + xml(cache.getAbsolutePath()) + "</Path></Cache></GDAL_WMS>";
	}

	/* The EPSG code of a coordinate system ("EPSG:25832"), null if it has none */
	static String epsg(String crs) {
		try (SpatialReference s = SpatialReference.fromUserInput(crs)) {
			String a = s.authority();
			return a != null && a.toUpperCase(Locale.ROOT).startsWith("EPSG:") ? a.toUpperCase(Locale.ROOT) : null;
		} catch (RuntimeException e) {
			return null;
		}
	}

	/* The coordinate systems of the layers of a WMS (its capabilities, read once per address) */
	private static final Map<String, Map<String, Set<String>>> CAPABILITIES = new java.util.concurrent.ConcurrentHashMap<>();

	/*
	 * True if the WMS offers a coordinate system for all the layers (the CRS or SRS
	 * of a layer and of its parents); false if unknown (the capabilities could not
	 * be read).
	 */
	static boolean wmsOffers(String base, String version, String layers, String crs) {
		Map<String, Set<String>> caps = CAPABILITIES.computeIfAbsent(base + "|" + version, k -> readCapabilities(base, version));
		if (caps.isEmpty()) {
			return false;
		}
		for (String layer : layers.split(",")) {
			Set<String> systems = caps.get(layer.trim());
			if (systems == null || !systems.contains(crs.toUpperCase(Locale.ROOT))) {
				return false;
			}
		}
		return true;
	}

	/* The named layers of the capabilities with their coordinate systems (inherited from the parents), empty on failure */
	private static Map<String, Set<String>> readCapabilities(String base, String version) {
		Map<String, Set<String>> out = new java.util.HashMap<>();
		try {
			String url = base + (base.contains("?") ? (base.endsWith("?") || base.endsWith("&") ? "" : "&") : "?") + "SERVICE=WMS&REQUEST=GetCapabilities&VERSION=" + version;
			java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
					.connectTimeout(java.time.Duration.ofSeconds(10)).build();
			java.net.http.HttpResponse<java.io.InputStream> r = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(java.time.Duration.ofSeconds(20))
					.header("User-Agent", "Bio7 map").GET().build(), java.net.http.HttpResponse.BodyHandlers.ofInputStream());
			if (r.statusCode() != 200) {
				return out;
			}
			javax.xml.parsers.DocumentBuilderFactory f = javax.xml.parsers.DocumentBuilderFactory.newInstance();
			f.setNamespaceAware(true);
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
			f.setFeature("http://xml.org/sax/features/external-general-entities", false);
			f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
			f.setExpandEntityReferences(false);
			org.w3c.dom.Document doc;
			try (java.io.InputStream in = r.body()) {
				doc = f.newDocumentBuilder().parse(in);
			}
			org.w3c.dom.NodeList all = doc.getElementsByTagNameNS("*", "Layer");
			for (int i = 0; i < all.getLength(); i++) {
				org.w3c.dom.Element layer = (org.w3c.dom.Element) all.item(i);
				String name = child(layer, "Name");
				if (name == null) {
					continue;
				}
				Set<String> systems = new java.util.HashSet<>();
				/* The systems of the layer and of its parents */
				for (org.w3c.dom.Node n = layer; n instanceof org.w3c.dom.Element e && "Layer".equals(e.getLocalName()); n = n.getParentNode()) {
					for (org.w3c.dom.Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
						if (c instanceof org.w3c.dom.Element ce && ("CRS".equals(ce.getLocalName()) || "SRS".equals(ce.getLocalName()))) {
							/* WMS 1.1.1 may list several systems separated by spaces */
							for (String code : ce.getTextContent().trim().split("\\s+")) {
								systems.add(code.toUpperCase(Locale.ROOT));
							}
						}
					}
				}
				out.put(name.trim(), systems);
			}
		} catch (Exception e) {
			out.clear();
		}
		return out;
	}

	private static String child(org.w3c.dom.Element e, String name) {
		for (org.w3c.dom.Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
			if (c instanceof org.w3c.dom.Element ce && name.equals(ce.getLocalName())) {
				return ce.getTextContent();
			}
		}
		return null;
	}

	/* True if the first axis of a coordinate system points north (its definition, not the order of GIS) */
	static boolean northFirst(String crs) {
		try (SpatialReference s = SpatialReference.fromUserInput(crs)) {
			String w = s.toWkt();
			/* The axes of the system: the last two AXIS (those of a projected system follow the geographic ones) */
			int last = w.lastIndexOf("AXIS["), first = last > 0 ? w.lastIndexOf("AXIS[", last - 1) : -1;
			if (first < 0) {
				return false;
			}
			String axis = w.substring(first, last);
			return axis.contains("NORTH") || axis.contains("SOUTH");
		}
	}

	private static String xml(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	@Override
	public void close() {
		dataset.close();
	}
}
