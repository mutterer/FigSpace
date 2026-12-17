#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PLUGIN_CONFIG="$PROJECT_DIR/scripts/plugin.env"

if [[ -f "$PLUGIN_CONFIG" ]]; then
  # shellcheck disable=SC1090
  source "$PLUGIN_CONFIG"
fi

PLUGIN_CLASS="${PLUGIN_CLASS:-$(grep -oPm1 '(?<=<plugin.class>)[^<]+' "$PROJECT_DIR/pom.xml" 2>/dev/null || true)}"
PLUGIN_JAR_BASENAME="${PLUGIN_JAR_BASENAME:-$(grep -oPm1 '(?<=<plugin.jar.basename>)[^<]+' "$PROJECT_DIR/pom.xml" 2>/dev/null || true)}"
DEFAULT_PLUGIN_BASENAME="${PLUGIN_JAR_BASENAME:-${PLUGIN_CLASS:-DoomJ_}}"
PLUGIN_JAR_NAME="${PLUGIN_JAR_NAME:-${DEFAULT_PLUGIN_BASENAME}.jar}"
SINE_WAVE_PROVIDER_SRC_DIR="${SINE_WAVE_PROVIDER_SRC_DIR:-$PROJECT_DIR/src/external-providers/sine-wave/java}"
SINE_WAVE_PROVIDER_RES_DIR="${SINE_WAVE_PROVIDER_RES_DIR:-$PROJECT_DIR/src/external-providers/sine-wave/resources}"
SINE_WAVE_PROVIDER_CLASSES_DIR="${SINE_WAVE_PROVIDER_CLASSES_DIR:-$PROJECT_DIR/target/sine-wave-provider-classes}"
SINE_WAVE_PROVIDER_JAR_NAME="${SINE_WAVE_PROVIDER_JAR_NAME:-Fig_Space_SineWaveProvider.jar}"
VIZARR_PROVIDER_SRC_DIR="${VIZARR_PROVIDER_SRC_DIR:-$PROJECT_DIR/src/external-providers/vizarr/java}"
VIZARR_PROVIDER_RES_DIR="${VIZARR_PROVIDER_RES_DIR:-$PROJECT_DIR/src/external-providers/vizarr/resources}"
VIZARR_PROVIDER_CLASSES_DIR="${VIZARR_PROVIDER_CLASSES_DIR:-$PROJECT_DIR/target/vizarr-provider-classes}"
VIZARR_PROVIDER_JAR_NAME="${VIZARR_PROVIDER_JAR_NAME:-Fig_Space_VizarrProvider.jar}"
NAPARI_PROVIDER_SRC_DIR="${NAPARI_PROVIDER_SRC_DIR:-$PROJECT_DIR/src/external-providers/napari/java}"
NAPARI_PROVIDER_RES_DIR="${NAPARI_PROVIDER_RES_DIR:-$PROJECT_DIR/src/external-providers/napari/resources}"
NAPARI_PROVIDER_CLASSES_DIR="${NAPARI_PROVIDER_CLASSES_DIR:-$PROJECT_DIR/target/napari-provider-classes}"
NAPARI_PROVIDER_JAR_NAME="${NAPARI_PROVIDER_JAR_NAME:-Fig_Space_NapariProvider.jar}"
BVB_PROVIDER_SRC_DIR="${BVB_PROVIDER_SRC_DIR:-$PROJECT_DIR/src/external-providers/big-volume-browser/java}"
BVB_PROVIDER_RES_DIR="${BVB_PROVIDER_RES_DIR:-$PROJECT_DIR/src/external-providers/big-volume-browser/resources}"
BVB_PROVIDER_CLASSES_DIR="${BVB_PROVIDER_CLASSES_DIR:-$PROJECT_DIR/target/big-volume-browser-provider-classes}"
BVB_PROVIDER_JAR_NAME="${BVB_PROVIDER_JAR_NAME:-Fig_Space_BigVolumeBrowserProvider.jar}"
THREEDSCRIPT_PROVIDER_SRC_DIR="${THREEDSCRIPT_PROVIDER_SRC_DIR:-$PROJECT_DIR/src/external-providers/3dscript-interactive/java}"
THREEDSCRIPT_PROVIDER_RES_DIR="${THREEDSCRIPT_PROVIDER_RES_DIR:-$PROJECT_DIR/src/external-providers/3dscript-interactive/resources}"
THREEDSCRIPT_PROVIDER_CLASSES_DIR="${THREEDSCRIPT_PROVIDER_CLASSES_DIR:-$PROJECT_DIR/target/3dscript-interactive-provider-classes}"
THREEDSCRIPT_PROVIDER_JAR_NAME="${THREEDSCRIPT_PROVIDER_JAR_NAME:-Fig_Space_3DScriptInteractiveProvider.jar}"
OMERO_PROVIDER_SRC_DIR="${OMERO_PROVIDER_SRC_DIR:-$PROJECT_DIR/src/external-providers/omero/java}"
OMERO_PROVIDER_RES_DIR="${OMERO_PROVIDER_RES_DIR:-$PROJECT_DIR/src/external-providers/omero/resources}"
OMERO_PROVIDER_CLASSES_DIR="${OMERO_PROVIDER_CLASSES_DIR:-$PROJECT_DIR/target/omero-provider-classes}"
OMERO_PROVIDER_JAR_NAME="${OMERO_PROVIDER_JAR_NAME:-Fig_Space_OmeroProvider.jar}"
IMAGEJ_PLUGINS_DIR="${IMAGEJ_PLUGINS_DIR:-$HOME/ImageJ/plugins}"
FIJI_DIR="$(cd "$IMAGEJ_PLUGINS_DIR/.." 2>/dev/null && pwd || true)"
FIJI_JARS_DIR="${FIJI_JARS_DIR:-${FIJI_DIR:+$FIJI_DIR/jars}}"
IMAGEJ_VERSION="${IMAGEJ_VERSION:-$(grep -oPm1 '(?<=<imagej.version>)[^<]+' "$PROJECT_DIR/pom.xml" 2>/dev/null || true)}"
ALLOW_HOME_JAR_SCAN="${ALLOW_HOME_JAR_SCAN:-0}"

scan_known_installs_for_ij_jar() {
  local dir
  local candidate
  local search_dirs=(
    "$HOME/ImageJ.app"
    "$HOME/Fiji.app"
    "$HOME/Documents/ImageJ.app"
    "$HOME/Documents/Fiji.app"
    "$HOME/Applications/ImageJ.app"
    "$HOME/Applications/Fiji.app"
  )

  for dir in "${search_dirs[@]}"; do
    [[ -d "$dir" ]] || continue
    candidate="$(find "$dir" -type f -name 'ij-*.jar' 2>/dev/null | head -n 1 || true)"
    if [[ -n "$candidate" && -f "$candidate" ]]; then
      printf "%s" "$candidate"
      return 0
    fi
  done

  return 1
}

resolve_ij_jar() {
  local candidate

  candidate="$(find "$FIJI_JARS_DIR" -maxdepth 1 -type f -name 'ij-*.jar' 2>/dev/null | sort -V | tail -n 1)"
  if [[ -n "$candidate" && -f "$candidate" ]]; then
    printf "%s" "$candidate"
    return 0
  fi

  candidate="$(ls -1 "$PROJECT_DIR"/build/lib/ij-*.jar 2>/dev/null | head -n 1 || true)"
  if [[ -n "$candidate" && -f "$candidate" ]]; then
    printf "%s" "$candidate"
    return 0
  fi

  if [[ -n "$IMAGEJ_VERSION" ]]; then
    candidate="$HOME/.m2/repository/net/imagej/ij/$IMAGEJ_VERSION/ij-$IMAGEJ_VERSION.jar"
    if [[ -f "$candidate" ]]; then
      mkdir -p "$PROJECT_DIR/build/lib"
      cp -f "$candidate" "$PROJECT_DIR/build/lib/"
      printf "%s" "$PROJECT_DIR/build/lib/$(basename "$candidate")"
      return 0
    fi
  fi

  candidate="$(scan_known_installs_for_ij_jar || true)"
  if [[ -n "$candidate" && -f "$candidate" ]]; then
    mkdir -p "$PROJECT_DIR/build/lib"
    cp -f "$candidate" "$PROJECT_DIR/build/lib/"
    printf "%s" "$PROJECT_DIR/build/lib/$(basename "$candidate")"
    return 0
  fi

  if [[ "$ALLOW_HOME_JAR_SCAN" == "1" ]]; then
    candidate="$(find "$HOME" -type f -name 'ij-*.jar' \
      \( -path '*/Fiji.app/*' -o -path '*/ImageJ.app/*' -o -path '*/ImageJ/*' -o -path '*/QuPath*/*' \) \
      2>/dev/null | head -n 1 || true)"
    if [[ -n "$candidate" && -f "$candidate" ]]; then
      mkdir -p "$PROJECT_DIR/build/lib"
      cp -f "$candidate" "$PROJECT_DIR/build/lib/"
      printf "%s" "$PROJECT_DIR/build/lib/$(basename "$candidate")"
      return 0
    fi
  fi

  return 1
}

# Match the artifact name, not a broad prefix (e.g. flexmark vs flexmark-util).
resolve_fiji_dependency() {
  local filename="$1" artifact candidate
  artifact="$(printf '%s' "$filename" | sed -E 's/-[0-9].*//')"
  [[ -n "$FIJI_JARS_DIR" && -d "$FIJI_JARS_DIR" ]] || return 1
  candidate="$(find "$FIJI_JARS_DIR" -maxdepth 1 -type f -name "$artifact-[0-9]*.jar" | sort -V | tail -n 1)"
  [[ -n "$candidate" ]] || return 1
  printf '%s' "$candidate"
}

FIJI_DEPENDENCY_CP=""

ensure_jar() {
  local url="$1"
  local destination="$2" installed

  installed="$(resolve_fiji_dependency "$(basename "$destination")" || true)"
  if [[ -n "$installed" ]]; then
    FIJI_DEPENDENCY_CP+="${FIJI_DEPENDENCY_CP:+:}$installed"
    echo "Using Fiji dependency: $installed"
    return 0
  fi

  if [[ -f "$destination" ]]; then
    return 0
  fi

  mkdir -p "$(dirname "$destination")"
  if ! curl -fsSL "$url" -o "$destination"; then
    echo "ERROR: Failed to download required dependency jar:" >&2
    echo "  $url" >&2
    return 1
  fi
}

ensure_appose_runtime_jars() {
  local dep_dir="$PROJECT_DIR/build/lib"

  ensure_jar "https://repo1.maven.org/maven2/org/apposed/appose/0.12.0/appose-0.12.0.jar" "$dep_dir/appose-0.12.0.jar"
  ensure_jar "https://repo1.maven.org/maven2/org/apache/groovy/groovy/4.0.28/groovy-4.0.28.jar" "$dep_dir/groovy-4.0.28.jar"
  ensure_jar "https://repo1.maven.org/maven2/org/apache/groovy/groovy-json/4.0.28/groovy-json-4.0.28.jar" "$dep_dir/groovy-json-4.0.28.jar"
  ensure_jar "https://repo1.maven.org/maven2/org/apache/ivy/ivy/2.5.2/ivy-2.5.2.jar" "$dep_dir/ivy-2.5.2.jar"
  ensure_jar "https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.14.0/jna-5.14.0.jar" "$dep_dir/jna-5.14.0.jar"
  ensure_jar "https://repo1.maven.org/maven2/net/java/dev/jna/jna-platform/5.14.0/jna-platform-5.14.0.jar" "$dep_dir/jna-platform-5.14.0.jar"
  ensure_jar "https://repo1.maven.org/maven2/org/apache/commons/commons-compress/1.28.0/commons-compress-1.28.0.jar" "$dep_dir/commons-compress-1.28.0.jar"
  ensure_jar "https://repo1.maven.org/maven2/commons-codec/commons-codec/1.19.0/commons-codec-1.19.0.jar" "$dep_dir/commons-codec-1.19.0.jar"
  ensure_jar "https://repo1.maven.org/maven2/commons-io/commons-io/2.20.0/commons-io-2.20.0.jar" "$dep_dir/commons-io-2.20.0.jar"
  ensure_jar "https://repo1.maven.org/maven2/org/apache/commons/commons-lang3/3.18.0/commons-lang3-3.18.0.jar" "$dep_dir/commons-lang3-3.18.0.jar"
}

ensure_text_runtime_jars() {
  local dep_dir="$PROJECT_DIR/build/lib"
  ensure_jar "https://repo.maven.apache.org/maven2/commons-io/commons-io/2.20.0/commons-io-2.20.0.jar" "$dep_dir/commons-io-2.20.0.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-ext-gfm-strikethrough/0.64.8/flexmark-ext-gfm-strikethrough-0.64.8.jar" "$dep_dir/flexmark-ext-gfm-strikethrough-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-ext-tables/0.64.8/flexmark-ext-tables-0.64.8.jar" "$dep_dir/flexmark-ext-tables-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-ast/0.64.8/flexmark-util-ast-0.64.8.jar" "$dep_dir/flexmark-util-ast-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-builder/0.64.8/flexmark-util-builder-0.64.8.jar" "$dep_dir/flexmark-util-builder-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-collection/0.64.8/flexmark-util-collection-0.64.8.jar" "$dep_dir/flexmark-util-collection-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-data/0.64.8/flexmark-util-data-0.64.8.jar" "$dep_dir/flexmark-util-data-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-dependency/0.64.8/flexmark-util-dependency-0.64.8.jar" "$dep_dir/flexmark-util-dependency-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-format/0.64.8/flexmark-util-format-0.64.8.jar" "$dep_dir/flexmark-util-format-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-html/0.64.8/flexmark-util-html-0.64.8.jar" "$dep_dir/flexmark-util-html-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-misc/0.64.8/flexmark-util-misc-0.64.8.jar" "$dep_dir/flexmark-util-misc-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-options/0.64.8/flexmark-util-options-0.64.8.jar" "$dep_dir/flexmark-util-options-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-sequence/0.64.8/flexmark-util-sequence-0.64.8.jar" "$dep_dir/flexmark-util-sequence-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util-visitor/0.64.8/flexmark-util-visitor-0.64.8.jar" "$dep_dir/flexmark-util-visitor-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark-util/0.64.8/flexmark-util-0.64.8.jar" "$dep_dir/flexmark-util-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/com/vladsch/flexmark/flexmark/0.64.8/flexmark-0.64.8.jar" "$dep_dir/flexmark-0.64.8.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/commons-logging/commons-logging/1.0.4/commons-logging-1.0.4.jar" "$dep_dir/commons-logging-1.0.4.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/apache/xmlgraphics/batik-awt-util/1.19/batik-awt-util-1.19.jar" "$dep_dir/batik-awt-util-1.19.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/apache/xmlgraphics/batik-constants/1.19/batik-constants-1.19.jar" "$dep_dir/batik-constants-1.19.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/apache/xmlgraphics/batik-i18n/1.19/batik-i18n-1.19.jar" "$dep_dir/batik-i18n-1.19.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/apache/xmlgraphics/batik-shared-resources/1.19/batik-shared-resources-1.19.jar" "$dep_dir/batik-shared-resources-1.19.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/apache/xmlgraphics/batik-svggen/1.19/batik-svggen-1.19.jar" "$dep_dir/batik-svggen-1.19.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/apache/xmlgraphics/batik-util/1.19/batik-util-1.19.jar" "$dep_dir/batik-util-1.19.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/apache/xmlgraphics/xmlgraphics-commons/2.11/xmlgraphics-commons-2.11.jar" "$dep_dir/xmlgraphics-commons-2.11.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/jetbrains/annotations/24.0.1/annotations-24.0.1.jar" "$dep_dir/annotations-24.0.1.jar"
  ensure_jar "https://repo.maven.apache.org/maven2/org/xhtmlrenderer/flying-saucer-core/9.1.22/flying-saucer-core-9.1.22.jar" "$dep_dir/flying-saucer-core-9.1.22.jar"
}

is_appose_runtime_jar() {
  case "$1" in
    appose-*.jar|groovy-*.jar|ivy-*.jar|jna-*.jar|commons-compress-*.jar|commons-codec-*.jar|commons-io-*.jar|commons-lang3-*.jar)
      return 0
      ;;
    *)
      return 1
      ;;
  esac
}

resolve_fiji_appose_jar() {
  local candidate

  [[ -n "$FIJI_JARS_DIR" && -d "$FIJI_JARS_DIR" ]] || return 1

  candidate="$(find "$FIJI_JARS_DIR" -maxdepth 1 -type f -name 'appose-*.jar' \
    | sort -V | tail -n 1)"
  [[ -n "$candidate" && -f "$candidate" ]] || return 1
  printf "%s" "$candidate"
}

resolve_fiji_rsyntax_jar() {
  local candidate
  [[ -n "$FIJI_JARS_DIR" && -d "$FIJI_JARS_DIR" ]] || return 1
  candidate="$(find "$FIJI_JARS_DIR" -maxdepth 1 -type f -name 'rsyntaxtextarea-*.jar' \
    | sort -V | tail -n 1)"
  [[ -n "$candidate" && -f "$candidate" ]] || return 1
  printf "%s" "$candidate"
}

IJ_JAR="$(resolve_ij_jar || true)"

if [[ -z "$IJ_JAR" ]]; then
  echo "ERROR: Could not find ImageJ jar (ij-*.jar)." >&2
  echo "Checked project cache: $PROJECT_DIR/build/lib" >&2
  echo "Checked Maven cache: $HOME/.m2/repository/net/imagej/ij/<version>/" >&2
  echo "Checked common local installs: ~/ImageJ.app, ~/Fiji.app, ~/Documents/*, ~/Applications/*" >&2
  echo "Set ALLOW_HOME_JAR_SCAN=1 to enable full home-directory scan (can be slow)." >&2
  echo "Hint: place ij-*.jar in $PROJECT_DIR/build/lib or install Fiji/ImageJ locally." >&2
  exit 1
fi

FIJI_APPOSE_JAR="$(resolve_fiji_appose_jar || true)"
FIJI_RSYNTAX_JAR="$(resolve_fiji_rsyntax_jar || true)"
echo "Using ImageJ API: $IJ_JAR"
if [[ -n "$FIJI_APPOSE_JAR" ]]; then
  echo "Using Fiji Appose runtime: $FIJI_APPOSE_JAR"
else
  ensure_appose_runtime_jars
fi
if [[ -n "$FIJI_RSYNTAX_JAR" ]]; then
  echo "Using Fiji RSyntaxTextArea: $FIJI_RSYNTAX_JAR"
fi

ensure_text_runtime_jars

EXTRA_CP="$FIJI_DEPENDENCY_CP"
while IFS= read -r jar_path; do
  [[ -n "$jar_path" ]] || continue
  if [[ "$(basename "$jar_path")" == ij-*.jar ]]; then
    continue
  fi
  installed="$(resolve_fiji_dependency "$(basename "$jar_path")" || true)"
  if [[ -n "$installed" ]]; then
    EXTRA_CP+="${EXTRA_CP:+:}$installed"
    continue
  fi
  # Ignore superseded rendering jars left in the local build cache.
  case "$(basename "$jar_path")" in
    batik-*-1.18.jar|xmlgraphics-commons-2.10.jar|commons-logging-1.2.jar) continue ;;
  esac
  if [[ -n "$FIJI_APPOSE_JAR" ]] && is_appose_runtime_jar "$(basename "$jar_path")"; then
    continue
  fi
  if [[ -n "$FIJI_RSYNTAX_JAR" && "$(basename "$jar_path")" == rsyntaxtextarea-*.jar ]]; then
    continue
  fi
  EXTRA_CP+="${EXTRA_CP:+:}$jar_path"
done < <(find "$PROJECT_DIR/build/lib" -maxdepth 1 -type f -name '*.jar' ! -name "$(basename "$IJ_JAR")" 2>/dev/null | sort)

if [[ -n "$FIJI_APPOSE_JAR" ]]; then
  # Compile against Fiji's Appose jar. Its transitive runtime is already in
  # Fiji's jars/ directory, so cached copies must not shadow those versions.
  EXTRA_CP+="${EXTRA_CP:+:}$FIJI_APPOSE_JAR"
fi
if [[ -n "$FIJI_RSYNTAX_JAR" ]]; then
  EXTRA_CP+="${EXTRA_CP:+:}$FIJI_RSYNTAX_JAR"
fi

COMPILE_CP="$IJ_JAR"
if [[ -n "$EXTRA_CP" ]]; then
  COMPILE_CP="$COMPILE_CP:$EXTRA_CP"
fi

mkdir -p "$PROJECT_DIR/target/classes" "$PROJECT_DIR/dist" "$IMAGEJ_PLUGINS_DIR"

find "$PROJECT_DIR/target/classes" -mindepth 1 -delete

# Use null-delimited source discovery so paths with spaces are safe.
find "$PROJECT_DIR/src/main/java" -name "*.java" -type f -print0 \
  | xargs -0 javac -encoding UTF-8 --release 11 -cp "$COMPILE_CP" -d "$PROJECT_DIR/target/classes"

if [[ -d "$PROJECT_DIR/src/main/resources" ]]; then
  cp -R "$PROJECT_DIR/src/main/resources"/* "$PROJECT_DIR/target/classes"/ 2>/dev/null || true
fi

mkdir -p "$PROJECT_DIR/target/classes/_sources"
(
  cd "$PROJECT_DIR/src/main/java"
  find . -name "*.java" -type f -print0 | while IFS= read -r -d '' src; do
    mkdir -p "$PROJECT_DIR/target/classes/_sources/$(dirname "$src")"
    cp "$src" "$PROJECT_DIR/target/classes/_sources/$src"
  done
)

jar cf "$PROJECT_DIR/dist/$PLUGIN_JAR_NAME" -C "$PROJECT_DIR/target/classes" .
tmp_plugin_target="$IMAGEJ_PLUGINS_DIR/.${PLUGIN_JAR_NAME}.tmp.$$"
cp -f "$PROJECT_DIR/dist/$PLUGIN_JAR_NAME" "$tmp_plugin_target"
mv -f "$tmp_plugin_target" "$IMAGEJ_PLUGINS_DIR/$PLUGIN_JAR_NAME"

echo "Deployed: $IMAGEJ_PLUGINS_DIR/$PLUGIN_JAR_NAME"

if [[ -d "$SINE_WAVE_PROVIDER_SRC_DIR" ]] \
  && find "$SINE_WAVE_PROVIDER_SRC_DIR" -name "*.java" -type f | grep -q .; then
  rm -rf "$SINE_WAVE_PROVIDER_CLASSES_DIR"
  mkdir -p "$SINE_WAVE_PROVIDER_CLASSES_DIR"

  find "$SINE_WAVE_PROVIDER_SRC_DIR" -name "*.java" -type f -print0 \
    | xargs -0 javac -encoding UTF-8 --release 11 -cp "$COMPILE_CP:$PROJECT_DIR/target/classes" -d "$SINE_WAVE_PROVIDER_CLASSES_DIR"

  if [[ -d "$SINE_WAVE_PROVIDER_RES_DIR" ]]; then
    cp -R "$SINE_WAVE_PROVIDER_RES_DIR"/* "$SINE_WAVE_PROVIDER_CLASSES_DIR"/ 2>/dev/null || true
  fi

  jar cf "$PROJECT_DIR/dist/$SINE_WAVE_PROVIDER_JAR_NAME" -C "$SINE_WAVE_PROVIDER_CLASSES_DIR" .
  tmp_sine_wave_target="$IMAGEJ_PLUGINS_DIR/.${SINE_WAVE_PROVIDER_JAR_NAME}.tmp.$$"
  cp -f "$PROJECT_DIR/dist/$SINE_WAVE_PROVIDER_JAR_NAME" "$tmp_sine_wave_target"
  mv -f "$tmp_sine_wave_target" "$IMAGEJ_PLUGINS_DIR/$SINE_WAVE_PROVIDER_JAR_NAME"
  echo "Deployed: $IMAGEJ_PLUGINS_DIR/$SINE_WAVE_PROVIDER_JAR_NAME"
fi

if [[ -d "$VIZARR_PROVIDER_SRC_DIR" ]] \
  && find "$VIZARR_PROVIDER_SRC_DIR" -name "*.java" -type f | grep -q .; then
  rm -rf "$VIZARR_PROVIDER_CLASSES_DIR"
  mkdir -p "$VIZARR_PROVIDER_CLASSES_DIR"

  find "$VIZARR_PROVIDER_SRC_DIR" -name "*.java" -type f -print0 \
    | xargs -0 javac -encoding UTF-8 --release 11 -cp "$COMPILE_CP:$PROJECT_DIR/target/classes" -d "$VIZARR_PROVIDER_CLASSES_DIR"

  if [[ -d "$VIZARR_PROVIDER_RES_DIR" ]]; then
    cp -R "$VIZARR_PROVIDER_RES_DIR"/* "$VIZARR_PROVIDER_CLASSES_DIR"/ 2>/dev/null || true
  fi

  jar cf "$PROJECT_DIR/dist/$VIZARR_PROVIDER_JAR_NAME" -C "$VIZARR_PROVIDER_CLASSES_DIR" .
  tmp_vizarr_target="$IMAGEJ_PLUGINS_DIR/.${VIZARR_PROVIDER_JAR_NAME}.tmp.$$"
  cp -f "$PROJECT_DIR/dist/$VIZARR_PROVIDER_JAR_NAME" "$tmp_vizarr_target"
  mv -f "$tmp_vizarr_target" "$IMAGEJ_PLUGINS_DIR/$VIZARR_PROVIDER_JAR_NAME"
  echo "Deployed: $IMAGEJ_PLUGINS_DIR/$VIZARR_PROVIDER_JAR_NAME"
fi

if [[ -d "$NAPARI_PROVIDER_SRC_DIR" ]] \
  && find "$NAPARI_PROVIDER_SRC_DIR" -name "*.java" -type f | grep -q .; then
  rm -rf "$NAPARI_PROVIDER_CLASSES_DIR"
  mkdir -p "$NAPARI_PROVIDER_CLASSES_DIR"

  find "$NAPARI_PROVIDER_SRC_DIR" -name "*.java" -type f -print0 \
    | xargs -0 javac -encoding UTF-8 --release 11 -cp "$COMPILE_CP:$PROJECT_DIR/target/classes" -d "$NAPARI_PROVIDER_CLASSES_DIR"

  if [[ -d "$NAPARI_PROVIDER_RES_DIR" ]]; then
    cp -R "$NAPARI_PROVIDER_RES_DIR"/* "$NAPARI_PROVIDER_CLASSES_DIR"/ 2>/dev/null || true
  fi

  jar cf "$PROJECT_DIR/dist/$NAPARI_PROVIDER_JAR_NAME" -C "$NAPARI_PROVIDER_CLASSES_DIR" .
  tmp_napari_target="$IMAGEJ_PLUGINS_DIR/.${NAPARI_PROVIDER_JAR_NAME}.tmp.$$"
  cp -f "$PROJECT_DIR/dist/$NAPARI_PROVIDER_JAR_NAME" "$tmp_napari_target"
  mv -f "$tmp_napari_target" "$IMAGEJ_PLUGINS_DIR/$NAPARI_PROVIDER_JAR_NAME"
  echo "Deployed: $IMAGEJ_PLUGINS_DIR/$NAPARI_PROVIDER_JAR_NAME"
fi

if [[ -d "$BVB_PROVIDER_SRC_DIR" ]] \
  && find "$BVB_PROVIDER_SRC_DIR" -name "*.java" -type f | grep -q .; then
  bvb_fiji_dir="$(cd "$IMAGEJ_PLUGINS_DIR/.." 2>/dev/null && pwd || true)"
  bvb_jar="${BVB_JAR:-$bvb_fiji_dir/jars/bigvolumebrowser-0.1.3.jar}"
  if [[ ! -f "$bvb_jar" ]]; then
    bvb_jar="$(find "$bvb_fiji_dir/jars" -maxdepth 1 -type f -name 'bigvolumebrowser-*.jar' 2>/dev/null | sort -V | tail -n 1)"
  fi
  if [[ -z "$bvb_jar" || ! -f "$bvb_jar" ]]; then
    echo "Skipping BigVolumeBrowser provider: no BigVolumeBrowser jar found under $bvb_fiji_dir/jars." >&2
    echo "Install the BigVolumeBrowser Fiji update site or set BVB_JAR to build it." >&2
  else
  rm -rf "$BVB_PROVIDER_CLASSES_DIR"
  mkdir -p "$BVB_PROVIDER_CLASSES_DIR"

  bvb_compile_cp="$COMPILE_CP:$PROJECT_DIR/target/classes:$bvb_fiji_dir/jars/*:$bvb_fiji_dir/plugins/*"
  find "$BVB_PROVIDER_SRC_DIR" -name "*.java" -type f -print0 \
    | xargs -0 javac -encoding UTF-8 --release 11 -cp "$bvb_compile_cp" -d "$BVB_PROVIDER_CLASSES_DIR"

  if [[ -d "$BVB_PROVIDER_RES_DIR" ]]; then
    cp -R "$BVB_PROVIDER_RES_DIR"/* "$BVB_PROVIDER_CLASSES_DIR"/ 2>/dev/null || true
  fi

  jar cf "$PROJECT_DIR/dist/$BVB_PROVIDER_JAR_NAME" -C "$BVB_PROVIDER_CLASSES_DIR" .
  tmp_bvb_target="$IMAGEJ_PLUGINS_DIR/.${BVB_PROVIDER_JAR_NAME}.tmp.$$"
  cp -f "$PROJECT_DIR/dist/$BVB_PROVIDER_JAR_NAME" "$tmp_bvb_target"
  mv -f "$tmp_bvb_target" "$IMAGEJ_PLUGINS_DIR/$BVB_PROVIDER_JAR_NAME"
  echo "Deployed: $IMAGEJ_PLUGINS_DIR/$BVB_PROVIDER_JAR_NAME"
  fi
fi

if [[ -d "$THREEDSCRIPT_PROVIDER_SRC_DIR" ]] \
  && find "$THREEDSCRIPT_PROVIDER_SRC_DIR" -name "*.java" -type f | grep -q .; then
  rm -rf "$THREEDSCRIPT_PROVIDER_CLASSES_DIR"
  mkdir -p "$THREEDSCRIPT_PROVIDER_CLASSES_DIR"

  find "$THREEDSCRIPT_PROVIDER_SRC_DIR" -name "*.java" -type f -print0 \
    | xargs -0 javac -encoding UTF-8 --release 11 -cp "$COMPILE_CP:$PROJECT_DIR/target/classes" -d "$THREEDSCRIPT_PROVIDER_CLASSES_DIR"

  if [[ -d "$THREEDSCRIPT_PROVIDER_RES_DIR" ]]; then
    cp -R "$THREEDSCRIPT_PROVIDER_RES_DIR"/* "$THREEDSCRIPT_PROVIDER_CLASSES_DIR"/ 2>/dev/null || true
  fi

  jar cf "$PROJECT_DIR/dist/$THREEDSCRIPT_PROVIDER_JAR_NAME" -C "$THREEDSCRIPT_PROVIDER_CLASSES_DIR" .
  tmp_3dscript_target="$IMAGEJ_PLUGINS_DIR/.${THREEDSCRIPT_PROVIDER_JAR_NAME}.tmp.$$"
  cp -f "$PROJECT_DIR/dist/$THREEDSCRIPT_PROVIDER_JAR_NAME" "$tmp_3dscript_target"
  mv -f "$tmp_3dscript_target" "$IMAGEJ_PLUGINS_DIR/$THREEDSCRIPT_PROVIDER_JAR_NAME"
  echo "Deployed: $IMAGEJ_PLUGINS_DIR/$THREEDSCRIPT_PROVIDER_JAR_NAME"
fi

# The OMERO provider compiles against the OMERO Java gateway, provided by the
# **OMERO-5.5-5.6** Fiji update site (jars/omero-gateway*.jar and friends,
# installed next to the other Fiji jars). The legacy OMERO.imagej plugin jar
# (omero_ij-*-all.jar in the plugins directory) is only used as a fallback for
# setups without the update site; override its location with OMERO_IJ_JAR.
if [[ -d "$OMERO_PROVIDER_SRC_DIR" ]] \
  && find "$OMERO_PROVIDER_SRC_DIR" -name "*.java" -type f | grep -q .; then
  omero_gateway_jar=""
  if [[ -n "$FIJI_JARS_DIR" && -d "$FIJI_JARS_DIR" ]]; then
    omero_gateway_jar="$(find "$FIJI_JARS_DIR" -maxdepth 1 -type f -name 'omero-gateway*.jar' 2>/dev/null | sort -V | tail -n 1 || true)"
  fi
  if [[ -z "$omero_gateway_jar" ]]; then
    # Fallback: the gateway bundled with the legacy OMERO.imagej plugin jar.
    omero_ij_jar="${OMERO_IJ_JAR:-}"
    if [[ -z "$omero_ij_jar" || ! -f "$omero_ij_jar" ]]; then
      omero_ij_jar="$(find "$IMAGEJ_PLUGINS_DIR" -maxdepth 1 -type f -name 'omero_ij-*-all.jar' 2>/dev/null | sort -V | tail -n 1 || true)"
    fi
    if [[ -n "$omero_ij_jar" && -f "$omero_ij_jar" ]]; then
      omero_gateway_jar="$omero_ij_jar"
    fi
  fi
  if [[ -z "$omero_gateway_jar" ]]; then
    echo "Skipping OMERO provider: no OMERO Java gateway found." >&2
    echo "Install the OMERO-5.5-5.6 update site in Fiji (provides jars/omero-gateway*.jar)," >&2
    echo "or install the legacy OMERO.imagej plugin (omero_ij-*-all.jar) / set OMERO_IJ_JAR." >&2
  else
    echo "Using OMERO gateway: $(basename "$omero_gateway_jar")"
    rm -rf "$OMERO_PROVIDER_CLASSES_DIR"
    mkdir -p "$OMERO_PROVIDER_CLASSES_DIR"

    # BigDataViewer / imglib2 come from the Fiji jars directory (the OMERO BDV
    # panel mode compiles against them the same way the BVB provider does).
    omero_compile_cp="$COMPILE_CP:$PROJECT_DIR/target/classes:$omero_gateway_jar"
    if [[ -n "$FIJI_JARS_DIR" && -d "$FIJI_JARS_DIR" ]]; then
      omero_compile_cp="$omero_compile_cp:$FIJI_JARS_DIR/*"
    fi
    find "$OMERO_PROVIDER_SRC_DIR" -name "*.java" -type f -print0 \
      | xargs -0 javac -encoding UTF-8 --release 11 -cp "$omero_compile_cp" -d "$OMERO_PROVIDER_CLASSES_DIR"

    if [[ -d "$OMERO_PROVIDER_RES_DIR" ]]; then
      cp -R "$OMERO_PROVIDER_RES_DIR"/* "$OMERO_PROVIDER_CLASSES_DIR"/ 2>/dev/null || true
    fi

    jar cf "$PROJECT_DIR/dist/$OMERO_PROVIDER_JAR_NAME" -C "$OMERO_PROVIDER_CLASSES_DIR" .
    tmp_omero_target="$IMAGEJ_PLUGINS_DIR/.${OMERO_PROVIDER_JAR_NAME}.tmp.$$"
    cp -f "$PROJECT_DIR/dist/$OMERO_PROVIDER_JAR_NAME" "$tmp_omero_target"
    mv -f "$tmp_omero_target" "$IMAGEJ_PLUGINS_DIR/$OMERO_PROVIDER_JAR_NAME"
    echo "Deployed: $IMAGEJ_PLUGINS_DIR/$OMERO_PROVIDER_JAR_NAME"
  fi
fi

while IFS= read -r dep_jar; do
  [[ -n "$dep_jar" ]] || continue
  dep_name="$(basename "$dep_jar")"
  installed="$(resolve_fiji_dependency "$dep_name" || true)"
  if [[ -n "$installed" ]]; then
    # Only remove exact copies of dependencies managed by this build script.
    # Keep backups in the workspace, outside Fiji's plugin classpath.
    if [[ -f "$IMAGEJ_PLUGINS_DIR/$dep_name" ]]; then
      backup_dir="$PROJECT_DIR/target/redundant-plugin-dependencies"
      mkdir -p "$backup_dir"
      mv -f "$IMAGEJ_PLUGINS_DIR/$dep_name" "$backup_dir/$dep_name"
      echo "Removed redundant plugin dependency: $dep_name (using $(basename "$installed"))"
    fi
    continue
  fi
  case "$dep_name" in
    batik-*-1.18.jar|xmlgraphics-commons-2.10.jar|commons-logging-1.2.jar) continue ;;
  esac
  if [[ -n "$FIJI_APPOSE_JAR" ]] && is_appose_runtime_jar "$dep_name"; then
    continue
  fi
  tmp_dep_target="$IMAGEJ_PLUGINS_DIR/.${dep_name}.tmp.$$"
  cp -f "$dep_jar" "$tmp_dep_target"
  mv -f "$tmp_dep_target" "$IMAGEJ_PLUGINS_DIR/$dep_name"
  echo "Deployed dependency: $IMAGEJ_PLUGINS_DIR/$dep_name"
done < <(find "$PROJECT_DIR/build/lib" -maxdepth 1 -type f \( -name 'flexmark*.jar' -o -name 'batik-*.jar' -o -name 'flying-saucer-*.jar' -o -name 'xmlgraphics-*.jar' -o -name 'commons-logging-*.jar' -o -name 'annotations-*.jar' -o -name 'appose-*.jar' -o -name 'groovy-*.jar' -o -name 'ivy-*.jar' -o -name 'jna-*.jar' -o -name 'commons-compress-*.jar' -o -name 'commons-codec-*.jar' -o -name 'commons-io-*.jar' -o -name 'commons-lang3-*.jar' \) 2>/dev/null | sort)
