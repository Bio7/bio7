#!/bin/bash
# Downloads the JDKs bundled with Bio7 (Eclipse Temurin) and Nashorn (the
# JavaScript engine, as modules on the --module-path of Bio7.product) into the
# platform folders of this feature (<platform>/jdk, not in git). Used by the
# GitHub workflows before the Maven build (a release bundles the latest JDK),
# and locally to update the JDKs.
#
#   ./fetch_jdks.sh                  all platforms, the latest release of JDK 27
#   ./fetch_jdks.sh mac_aarch64      one or more platforms
#   BIO7_JDK_FEATURE=28 ./fetch_jdks.sh      the latest release of another JDK version
#   BIO7_JDK_FEATURE=latest ./fetch_jdks.sh  the latest release of the newest JDK version
#   BIO7_JDK_RELEASE=jdk-27+35 ./fetch_jdks.sh   a given Temurin release
#
# The latest release is the newest general availability release of Adoptium
# which is available for all platforms (a new release can come a few days later
# for some platforms). The release is written to the environment of a GitHub
# workflow as BIO7_JDK_RELEASE (e.g., for the release notes).
# BIO7_JDK_RESOLVE_ONLY=1 ./fetch_jdks.sh only prints the release (no download).
#
# Every download is checked: the JDK against the SHA-256 of Adoptium, the
# Nashorn jars against the SHA-256 below. A JDK of the same release already
# in place is kept.
set -euo pipefail

FEATURE="${BIO7_JDK_FEATURE:-27}"
# Without the API of Adoptium (offline): this release
FALLBACK_RELEASE=jdk-27.0.1.1+4
HERE="$(cd "$(dirname "$0")" && pwd)"
API=https://api.adoptium.net/v3
MAVEN=https://repo1.maven.org/maven2

# Nashorn 15.7 and the ASM version it declares (7.3.1), with their SHA-256
NASHORN="org/openjdk/nashorn/nashorn-core/15.7/nashorn-core-15.7.jar 3f2b62e55b5458ba2e8a0cc4599aa3abe81b1422e31c38bb8294a7096ceee6f2
org/ow2/asm/asm/7.3.1/asm-7.3.1.jar 2f67e11ceec819ebd88ddee5300aba699b1cbab2e20c22e97cf027d3be93959b
org/ow2/asm/asm-commons/7.3.1/asm-commons-7.3.1.jar 87cd8bb3c6bf6bcbb33fca48060c5065f66ebf6a3d7de9bf18bff51bcf156ebc
org/ow2/asm/asm-tree/7.3.1/asm-tree-7.3.1.jar f91a4a8aa868c5c4665bb4fd134019a91f9f8b9216527fba295e3c8b5422b78b
org/ow2/asm/asm-analysis/7.3.1/asm-analysis-7.3.1.jar 46b8a8efd4b94facb5ab4b35afe30ee0546ae7a43d2c64e6def56c2f168fefa5
org/ow2/asm/asm-util/7.3.1/asm-util-7.3.1.jar 182128592742ed4883ac82bf205f137b6bfbe1234c68e6feb13759e75a85b729"

sha256() { shasum -a 256 "$1" | cut -d' ' -f1; }

fetch() {   # <platform folder> <Adoptium os> <Adoptium arch> <archive type> <Java home inside jdk/>
	local platform="$1" os="$2" arch="$3" ext="$4" home="$5"
	local dir="$HERE/$platform/jdk" release_file
	release_file="$dir/${home:+$home/}release"
	local version="${RELEASE#jdk-}"
	if [ -f "$release_file" ] && grep -q "^JAVA_RUNTIME_VERSION=\"$version\"" "$release_file"; then
		echo "$platform: $RELEASE is in place"
	else
		local tmp url expected
		tmp="$(mktemp -d)"
		url="$API/binary/version/${RELEASE//+/%2B}/$os/$arch/jdk/hotspot/normal/eclipse"
		expected="$(curl -fsSL "$API/checksum/version/${RELEASE//+/%2B}/$os/$arch/jdk/hotspot/normal/eclipse" | cut -d' ' -f1)"
		echo "$platform: downloading $RELEASE ($os/$arch)"
		curl -fsSL -o "$tmp/jdk.$ext" "$url"
		if [ "$(sha256 "$tmp/jdk.$ext")" != "$expected" ]; then
			echo "$platform: the checksum of the JDK is wrong" >&2
			exit 1
		fi
		mkdir -p "$tmp/x"
		if [ "$ext" = zip ]; then unzip -q "$tmp/jdk.zip" -d "$tmp/x"; else tar -xzf "$tmp/jdk.tar.gz" -C "$tmp/x"; fi
		rm -rf "$dir"
		mkdir -p "$dir"
		cp -R "$tmp"/x/*/. "$dir"/          # the content of jdk-<version>/ (on macOS: Contents/Home)
		rm -rf "$tmp"
	fi
	# Nashorn (always checked: small)
	local nashorn="$dir/${home:+$home/}nashorn"
	mkdir -p "$nashorn"
	while read -r path sum; do
		local jar="$nashorn/$(basename "$path")"
		if [ ! -f "$jar" ] || [ "$(sha256 "$jar")" != "$sum" ]; then
			curl -fsSL -o "$jar" "$MAVEN/$path"
			if [ "$(sha256 "$jar")" != "$sum" ]; then
				echo "$platform: the checksum of $(basename "$path") is wrong" >&2
				exit 1
			fi
		fi
	done <<< "$NASHORN"
	find "$nashorn" -name "asm-*.jar" ! -name "asm*-7.3.1.jar" -delete   # ASM jars of other versions
	cp "$HERE/nashorn/LICENSE" "$nashorn/LICENSE"
}

# The Adoptium os and arch of a platform folder
target() {
	case "$1" in
	linux_x86_64)  echo "linux x64" ;;
	linux_aarch64) echo "linux aarch64" ;;
	win_x86_64)    echo "windows x64" ;;
	mac_aarch64)   echo "mac aarch64" ;;
	*) echo "Unknown platform: $1 (linux_x86_64, linux_aarch64, win_x86_64, mac_aarch64)" >&2; exit 1 ;;
	esac
}

# The newest release of the JDK version which is available for all platforms
latest_release() {
	local feature="$FEATURE" names name p os arch ok
	if [ "$feature" = latest ]; then
		feature="$(curl -fsSL "$API/info/available_releases" | sed -n 's/.*"most_recent_feature_release" *: *\([0-9]*\).*/\1/p')"
		[ -n "$feature" ] || return 1
	fi
	names="$(curl -fsSL "$API/info/release_names?version=%5B$feature%2C$((feature + 1))%29&image_type=jdk&vendor=eclipse&release_type=ga&sort_order=DESC&page_size=20" \
		| sed -n 's/^ *"\(jdk-[^"]*\)",\{0,1\} *$/\1/p')" || return 1
	for name in $names; do
		ok=1
		for p in "${platforms[@]}"; do
			read -r os arch <<< "$(target "$p")"
			if ! curl -fsSL -o /dev/null "$API/checksum/version/${name//+/%2B}/$os/$arch/jdk/hotspot/normal/eclipse"; then
				ok=0
				break
			fi
		done
		if [ "$ok" = 1 ]; then
			echo "$name"
			return 0
		fi
	done
	return 1
}

platforms=("$@")
[ ${#platforms[@]} -gt 0 ] || platforms=(linux_x86_64 linux_aarch64 win_x86_64 mac_aarch64)
for p in "${platforms[@]}"; do target "$p" > /dev/null; done

if [ -n "${BIO7_JDK_RELEASE:-}" ]; then
	RELEASE="$BIO7_JDK_RELEASE"
	echo "The given Temurin release: $RELEASE"
elif RELEASE="$(latest_release)" && [ -n "$RELEASE" ]; then
	if [ "$FEATURE" = latest ]; then
		echo "The latest Temurin release (newest JDK version) for the platforms: $RELEASE"
	else
		echo "The latest Temurin release of JDK $FEATURE for the platforms: $RELEASE"
	fi
else
	RELEASE="$FALLBACK_RELEASE"
	echo "The latest release could not be found (API of Adoptium): $RELEASE" >&2
fi
if [ -n "${BIO7_JDK_RESOLVE_ONLY:-}" ]; then
	exit 0
fi
if [ -n "${GITHUB_ENV:-}" ]; then
	echo "BIO7_JDK_RELEASE=$RELEASE" >> "$GITHUB_ENV"
fi

for p in "${platforms[@]}"; do
	read -r os arch <<< "$(target "$p")"
	case "$p" in
	win_x86_64)  fetch "$p" "$os" "$arch" zip    "" ;;
	mac_aarch64) fetch "$p" "$os" "$arch" tar.gz Contents/Home ;;
	*)           fetch "$p" "$os" "$arch" tar.gz "" ;;
	esac
done
