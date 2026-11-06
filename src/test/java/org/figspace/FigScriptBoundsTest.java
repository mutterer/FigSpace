package org.figspace;

import ij.macro.Interpreter;

/** Test the actual numeric conversion in ImageJ's macro interpreter without a figure UI. */
public class FigScriptBoundsTest {
    public static void main(String[] args) {
        String expanded = FigScript.expand("bounds = getPanelBounds(\"-1\");\n"
                + "sum = bounds[0] + bounds[1]; scaled = bounds[2] * bounds[3];");
        // Substitute only the Java data source; execute the generated conversion unchanged.
        expanded = expanded.replace("call(\"org.figspace.Fig_Space_.getPanelBounds\", \"-1\")",
                "\"-1.25;2.5;3.0;4.5\"");
        Interpreter interpreter = new Interpreter();
        interpreter.setIgnoreErrors(true);
        interpreter.run(expanded);
        if (interpreter.getErrorMessage() != null) throw new AssertionError(interpreter.getErrorMessage());
        if (interpreter.getVariable("sum") != 1.25 || interpreter.getVariable("scaled") != 13.5)
            throw new AssertionError("Bounds elements must support numeric addition and multiplication");
        String collision = FigScript.expand("_figSpaceNumericBounds = 3; b = getPanelBounds(\"-1\");");
        if (!collision.contains("function _figSpaceNumericBounds_(")) throw new AssertionError("Helper name collision");
        String ids = FigScript.expand("ids = getPanelIds();");
        if (!ids.contains("split(call(")) throw new AssertionError("ID array behavior changed");
        System.out.println("Numeric FigScript bounds checks passed");
    }
}
