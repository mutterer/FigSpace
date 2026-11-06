package org.figspace;

import ij.macro.Interpreter;

/** Headless checks of command return types and actual ImageJ macro failure handling. */
public class FigScriptCommandTest {
    public static void main(String[] args) throws Exception {
        for (String name : new String[] { "adjustPanel", "setPanelLabel", "clearFigure", "exportFigure",
                "resetView", "setView", "assignImage", "setLabelFont" }) {
            for (java.lang.reflect.Method method : Fig_Space_.class.getMethods()) {
                if (method.getName().equals(name) && method.getReturnType() != void.class)
                    throw new AssertionError(name + " must return nothing");
            }
        }
        checkMacro("setLabelFont(\"SansSerif\", \"12\", \"plain\");", null);
        checkMacro("setLabelFont(\"SansSerif\", \"oops\", \"plain\");", "Font size");
        checkMacro("setPanelLabel(\"bad\", \"A\");", "Invalid panel ID");
        checkMacro("assignImage(\"bad\");", "Invalid panel ID");
        checkMacro("adjustPanel(\"-1\", 0, 0, 10, 10);", "No active figure");
        checkMacro("clearFigure();", "No active figure");
        checkMacro("resetView();", "No active figure");
        checkMacro("setView(\"bad\");", "Invalid panel ID");
        checkMacro("setView(\"-1\");", "No active figure");
        checkMacro("setView(\"-1\", true);", "No active figure");
        checkMacro("setView(\"-1\", false);", "No active figure");
        checkMacro("setView(\"-1\", \"invalid\");", "Easing must be true or false");
        checkMacro("exportFigure(\"/tmp/unused.svg\");", "No active figure");
        if (Fig_Space_.class.getMethod("addText", String.class, String.class, String.class).getReturnType()
                != String.class) throw new AssertionError("ID return changed");
        if (Fig_Space_.class.getMethod("getPanelBounds", String.class).getReturnType() != String.class)
            throw new AssertionError("Query return changed");
        if (Fig_Space_.class.getMethod("addPanel", String.class, String.class, String.class,
                String.class).getReturnType() != String.class) throw new AssertionError("addPanel ID return");
        String expanded = FigScript.expand("id = addPanel(0, 0, 60, 40);");
        if (!expanded.contains("call(\"org.figspace.Fig_Space_.addPanel\""))
            throw new AssertionError("addPanel expansion: " + expanded);
        System.out.println("FigScript command checks passed");
    }

    private static void checkMacro(String command, String expectedError) {
        Interpreter interpreter = new Interpreter();
        interpreter.setIgnoreErrors(true);
        interpreter.run(FigScript.expand("reached = 0; " + command + " reached = 1;"));
        String error = interpreter.getErrorMessage();
        if (expectedError == null) {
            if (error != null || interpreter.getVariable("reached") != 1)
                throw new AssertionError("Success did not continue: " + error);
        } else {
            if (error == null || !error.contains(expectedError))
                throw new AssertionError("Expected " + expectedError + ", got " + error);
            if (interpreter.getVariable("reached") != 0)
                throw new AssertionError("Macro continued after failure");
        }
    }
}
