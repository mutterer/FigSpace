package org.figspace;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apposed.appose.Appose;
import org.apposed.appose.BuildException;
import org.apposed.appose.Environment;

/** Resolves the optional, preinstalled Python environment for Appose providers. */
public final class ApposeEnvironment {
    private static final String ENV_KEY = "env";
    public static final ProviderProperty ENV_PROPERTY =
            new ProviderProperty(ENV_KEY, "Environment path", ProviderProperty.Type.DIRECTORY, "");

    private ApposeEnvironment() {
    }

    public static Environment openExisting(Map<String, String> properties) throws BuildException {
        String path = properties.get(ENV_KEY);
        if (path == null || path.isBlank()) {
            return null;
        }

        File directory = new File(path.trim()).getAbsoluteFile();
        if (!directory.isDirectory()) {
            throw new IllegalArgumentException("Appose environment directory does not exist: " + directory);
        }

        List<String> binPaths = new ArrayList<>();
        binPaths.add(new File(directory, "bin").getPath());
        if (File.separatorChar == '\\') {
            binPaths.add(directory.getPath());
            binPaths.add(new File(directory, "Scripts").getPath());
            binPaths.add(new File(directory, "Library/bin").getPath());
        }
        String workerPath = String.join(File.pathSeparator, binPaths);
        String systemPath = System.getenv("PATH");
        if (systemPath != null && !systemPath.isEmpty()) {
            workerPath += File.pathSeparator + systemPath;
        }

        // Appose.wrap can invoke a package manager for Conda and other prefixes.
        // The custom environment launches the existing Python without managing packages.
        return Appose.custom().base(directory).binPaths(binPaths)
                .env("PATH", workerPath)
                .env("PYTHONDONTWRITEBYTECODE", "1")
                .build();
    }
}
