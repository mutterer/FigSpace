package org.figspace;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.ArrayDeque;
import java.util.Deque;

/** Expands Fig_Space macro shorthand without changing strings or comments. */
final class FigScript {
    private static final Set<String> FUNCTIONS = new HashSet<>(Arrays.asList(
            "addPanel", "addPage", "addText", "getPanelIds", "getPanelBounds", "adjustPanel",
            "setPanelLabel", "resetView", "setView", "clearFigure", "exportFigure", "assignImage", "setLabelFont"));

    private FigScript() {}

    static String prepare(String source, String runningVersion) {
        String firstLine = source.split("\\r?\\n", 2)[0];
        if (!firstLine.startsWith("//@FigScript v=")) return source;
        java.util.regex.Matcher header = java.util.regex.Pattern.compile(
                "//@FigScript v=([0-9]+(?:\\.[0-9]+)*)").matcher(firstLine);
        if (!header.matches()) {
            throw new IllegalArgumentException("Invalid FigScript header. Expected //@FigScript v=" + runningVersion);
        }
        String requiredVersion = header.group(1);
        String[] required = requiredVersion.split("\\.");
        String[] running = runningVersion.split("\\.");
        for (int i = 0; i < Math.max(required.length, running.length); i++) {
            java.math.BigInteger need = new java.math.BigInteger(i < required.length ? required[i] : "0");
            java.math.BigInteger have = new java.math.BigInteger(i < running.length ? running[i] : "0");
            int comparison = have.compareTo(need);
            if (comparison < 0) {
                throw new IllegalArgumentException("This script requires Fig_Space " + requiredVersion
                        + " or newer. Running version: " + runningVersion);
            }
            if (comparison > 0) break;
        }
        return expand(source);
    }

    static String expand(String source) {
        StringBuilder result = new StringBuilder();
        String boundsHelper = "_figSpaceNumericBounds";
        while (source.contains(boundsHelper)) boundsHelper += "_";
        boolean usesBoundsHelper = false;
        String previousToken = "";
        Deque<String> closingSuffixes = new ArrayDeque<>();
        int i = 0;
        while (i < source.length()) {
            int triviaEnd = skipTrivia(source, i);
            if (triviaEnd > i) {
                result.append(source, i, triviaEnd);
                i = triviaEnd;
                continue;
            }
            char c = source.charAt(i);
            if (c == '"' || c == '\'') {
                int start = i++;
                while (i < source.length()) {
                    char next = source.charAt(i++);
                    if (next == '\\' && i < source.length()) i++;
                    else if (next == c) break;
                }
                result.append(source, start, i);
                previousToken = "string";
            } else if (Character.isJavaIdentifierStart(c)) {
                int start = i++;
                while (i < source.length() && Character.isJavaIdentifierPart(source.charAt(i))) i++;
                String name = source.substring(start, i);
                int opening = skipTrivia(source, i);
                if (FUNCTIONS.contains(name) && !"function".equals(previousToken)
                        && !".".equals(previousToken)
                        && opening < source.length() && source.charAt(opening) == '(') {
                    int argument = skipTrivia(source, opening + 1);
                    if ("getPanelBounds".equals(name)) {
                        usesBoundsHelper = true;
                        result.append(boundsHelper).append('(');
                        closingSuffixes.push(")");
                    } else if ("getPanelIds".equals(name)) {
                        result.append("split(");
                        closingSuffixes.push(", \";\")");
                    } else {
                        closingSuffixes.push("");
                    }
                    result.append("call(\"org.figspace.Fig_Space_.").append(name).append('"');
                    if (argument < source.length() && source.charAt(argument) != ')') result.append(", ");
                    result.append(source, i, opening);
                    i = opening + 1;
                } else {
                    result.append(name);
                }
                previousToken = name;
            } else {
                result.append(c);
                if (c == '(') closingSuffixes.push("");
                else if (c == ')' && !closingSuffixes.isEmpty()) result.append(closingSuffixes.pop());
                previousToken = Character.toString(c);
                i++;
            }
        }
        if (usesBoundsHelper) {
            result.append("\nfunction ").append(boundsHelper).append("(serialized) {\n")
                    .append("  var values, i;\n")
                    .append("  values = split(serialized, \";\");\n")
                    .append("  for (i = 0; i < values.length; i++) values[i] = parseFloat(values[i]);\n")
                    .append("  return values;\n}\n");
        }
        return result.toString();
    }

    private static int skipTrivia(String source, int i) {
        while (i < source.length()) {
            if (Character.isWhitespace(source.charAt(i))) {
                i++;
            } else if (source.startsWith("//", i)) {
                int end = source.indexOf('\n', i + 2);
                i = end < 0 ? source.length() : end;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 2;
            } else {
                break;
            }
        }
        return i;
    }
}
