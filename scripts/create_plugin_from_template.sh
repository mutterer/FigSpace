#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'USAGE'
Usage:
  scripts/create_plugin_from_template.sh [--allow-existing-empty] <PluginName> <DestinationFolder>

Example:
  scripts/create_plugin_from_template.sh MyPlugin ../my-plugin
  scripts/create_plugin_from_template.sh --allow-existing-empty DoomJ_ .
USAGE
}

ALLOW_EXISTING_EMPTY=0

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
  usage
  exit 0
fi

if [[ "${1:-}" == "--allow-existing-empty" ]]; then
  ALLOW_EXISTING_EMPTY=1
  shift
fi

if [[ $# -ne 2 ]]; then
  usage
  exit 1
fi

PLUGIN_NAME_RAW="$1"
DEST_DIR_RAW="$2"

if [[ ! "$PLUGIN_NAME_RAW" =~ ^[A-Za-z][A-Za-z0-9_]*$ ]]; then
  echo "ERROR: PluginName must be a valid Java identifier (letters, numbers, underscore; no spaces)." >&2
  exit 1
fi

CLASS_NAME="$PLUGIN_NAME_RAW"
if [[ "$CLASS_NAME" != *_ ]]; then
  CLASS_NAME="${CLASS_NAME}_"
fi

MENU_LABEL="${CLASS_NAME%_}"
ARTIFACT_ID="$(echo "$MENU_LABEL" | sed -E 's/([a-z0-9])([A-Z])/\1-\2/g' | tr '[:upper:]' '[:lower:]')"
JAR_NAME="${CLASS_NAME}.jar"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TEMPLATE_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
DEST_DIR="$(cd "$(dirname "$DEST_DIR_RAW")" && pwd)/$(basename "$DEST_DIR_RAW")"

if [[ -e "$DEST_DIR" ]]; then
  if [[ ! -d "$DEST_DIR" ]]; then
    echo "ERROR: Destination exists and is not a directory: $DEST_DIR" >&2
    exit 1
  fi

  if [[ "$ALLOW_EXISTING_EMPTY" -ne 1 ]]; then
    echo "ERROR: Destination already exists: $DEST_DIR" >&2
    echo "Hint: use --allow-existing-empty when targeting an existing empty directory." >&2
    exit 1
  fi

  if find "$DEST_DIR" -mindepth 1 -maxdepth 1 | read -r _; then
    echo "ERROR: Destination is not empty: $DEST_DIR" >&2
    exit 1
  fi
else
  mkdir -p "$DEST_DIR"
fi

if command -v rsync >/dev/null 2>&1; then
  rsync -a \
    --exclude '.git/' \
    --exclude 'target/' \
    --exclude 'build/' \
    --exclude 'dist/' \
    --exclude '.DS_Store' \
    "$TEMPLATE_ROOT/" "$DEST_DIR/"
else
  cp -R "$TEMPLATE_ROOT/." "$DEST_DIR/"
  rm -rf "$DEST_DIR/.git" "$DEST_DIR/target" "$DEST_DIR/build" "$DEST_DIR/dist"
fi

ASTEROIDS_JAVA_REL="src/main/java/org/mutterer/imagej1/Asteroids_.java"
NEW_JAVA_REL="src/main/java/org/mutterer/imagej1/${CLASS_NAME}.java"

if [[ ! -f "$DEST_DIR/$ASTEROIDS_JAVA_REL" ]]; then
  echo "ERROR: Expected template java file missing: $ASTEROIDS_JAVA_REL" >&2
  exit 1
fi

mv "$DEST_DIR/$ASTEROIDS_JAVA_REL" "$DEST_DIR/$NEW_JAVA_REL"

sed -i "s/class Asteroids_ /class ${CLASS_NAME} /" "$DEST_DIR/$NEW_JAVA_REL"
sed -i "s/Asteroids_\.class/${CLASS_NAME}.class/g" "$DEST_DIR/$NEW_JAVA_REL"

cat > "$DEST_DIR/scripts/plugin.env" <<EOF
# Shared plugin metadata for build/deploy scripts.
# Override IMAGEJ_PLUGINS_DIR from your shell if needed.
PROJECT_DISPLAY_NAME="$ARTIFACT_ID"
PLUGIN_PACKAGE="org.mutterer.imagej1"
PLUGIN_CLASS="$CLASS_NAME"
PLUGIN_MENU_PATH="Plugins>Games"
PLUGIN_MENU_LABEL="$MENU_LABEL"
PLUGIN_JAR_NAME="$JAR_NAME"
IMAGEJ_PLUGINS_DIR="\${IMAGEJ_PLUGINS_DIR:-\$HOME/ImageJ/plugins}"
EOF

cat > "$DEST_DIR/src/main/resources/plugins.config" <<EOF
Plugins>Games, "$MENU_LABEL", org.mutterer.imagej1.$CLASS_NAME
EOF

sed -i "s/<artifactId>asteroids-game<\//<artifactId>${ARTIFACT_ID}<\//" "$DEST_DIR/pom.xml"
sed -i "s/<name>asteroids-game<\//<name>${ARTIFACT_ID}<\//" "$DEST_DIR/pom.xml"
sed -i "s/<plugin.class>Asteroids_<\//<plugin.class>${CLASS_NAME}<\//" "$DEST_DIR/pom.xml"
sed -i "s/<plugin.jar.basename>Asteroids_<\//<plugin.jar.basename>${CLASS_NAME}<\//" "$DEST_DIR/pom.xml"

cat > "$DEST_DIR/README.md" <<EOF
# ${ARTIFACT_ID} (ImageJ1 plugin)

Generated from the overlay_tricks template.

## Quick start

- Edit plugin code in ${NEW_JAVA_REL}
- Build and deploy once: ./scripts/build_and_deploy.sh
- Watch + auto-deploy: ./scripts/watch_and_deploy.sh

## Metadata

- Menu: Plugins>Games > ${MENU_LABEL}
- Class: org.mutterer.imagej1.${CLASS_NAME}
- Jar: ${JAR_NAME}
EOF

chmod +x "$DEST_DIR/scripts/build_and_deploy.sh" "$DEST_DIR/scripts/watch_and_deploy.sh" "$DEST_DIR/scripts/create_plugin_from_template.sh"

echo "Created new plugin project: $DEST_DIR"
echo "Next steps:"
echo "  cd $DEST_DIR"
echo "  ./scripts/build_and_deploy.sh"
