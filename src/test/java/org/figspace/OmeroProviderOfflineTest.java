package org.figspace;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * Network-free checks for the OMERO content provider (standalone main, like
 * the other tests in this package).
 *
 * Run with the provider classes on the classpath, for example after
 * scripts/build_and_deploy.sh:
 *
 * <pre>
 * java -Djava.awt.headless=true \
 *   -cp target/classes:target/omero-provider-classes:$FIJI/jars/* \
 *   org.figspace.OmeroProviderOfflineTest
 * </pre>
 *
 * The provider is looked up reflectively so this test also compiles in a plain
 * Maven build that does not carry the OMERO gateway dependency; without the
 * provider on the classpath the test reports SKIP and succeeds.
 */
public class OmeroProviderOfflineTest {

    public static void main(String[] args) throws Exception {
        Class<?> providerType;
        try {
            providerType = Class.forName("org.figspace.OmeroContentProvider");
        } catch (ClassNotFoundException missing) {
            System.out.println("SKIP: org.figspace.OmeroContentProvider is not on the classpath.");
            return;
        }

        int failures = 0;

        // 1. ServiceLoader discovers the provider exactly like FigSpace does.
        ServiceLoader<FigureContentProvider> loader = ServiceLoader.load(FigureContentProvider.class,
                OmeroProviderOfflineTest.class.getClassLoader());
        Object provider = null;
        int discovered = 0;
        // Step through the iterator defensively: a single broken provider jar
        // on the classpath must not abort the whole discovery.
        java.util.Iterator<FigureContentProvider> it = loader.iterator();
        while (true) {
            try {
                if (!it.hasNext()) {
                    break;
                }
                FigureContentProvider candidate = it.next();
                discovered++;
                if (providerType.isInstance(candidate)) {
                    provider = candidate;
                }
            } catch (Throwable broken) {
                System.out.println("  (skipped a broken provider on the classpath: " + broken + ")");
            }
        }
        System.out.println("service loader providers: " + discovered
                + ", omero found: " + (provider != null));
        if (provider == null) {
            System.out.println("FAIL: provider not registered via ServiceLoader");
            System.exit(1);
        }

        // 3. The connection property defaults must mirror the ImageJ
        //    preferences (remembered values) rather than baked-in constants.
        //    The password must never be a panel property because panel
        //    properties are persisted inside the figure file.
        String typeName = (String) providerType.getMethod("getTypeName").invoke(provider);
        System.out.println("type name: " + typeName);
        if (!"OMERO".equals(typeName)) {
            failures++;
        }
        @SuppressWarnings("unchecked")
        List<ProviderProperty> properties =
                (List<ProviderProperty>) providerType.getMethod("getCustomProperties").invoke(provider);
        System.out.println("custom properties: " + properties.size());
        Map<String, String> defaults = new LinkedHashMap<>();
        for (ProviderProperty property : properties) {
            System.out.println("  - " + property.getKey() + " [" + property.getType() + "] default='"
                    + property.getDefaultValue() + "' options=" + property.getOptions());
            defaults.put(property.getKey(), property.getDefaultValue());
            if (property.getKey().toLowerCase(Locale.ROOT).contains("password")) {
                System.out.println("FAIL: password must not be a persisted panel property");
                failures++;
            }
        }
        // server, port, username, imageId, scalebar, use_bdv (BigDataViewer mode).
        if (properties.size() != 6) {
            failures++;
        }
        boolean defaultsTrackPrefs;
        try {
            Class<?> prefsClass = Class.forName("ij.Prefs");
            java.lang.reflect.Method prefsGet = prefsClass.getMethod("get", String.class, String.class);
            defaultsTrackPrefs =
                    defaults.get("server").equals(prefsGet.invoke(null, "figspace.omero.server", ""))
                    && defaults.get("username").equals(prefsGet.invoke(null, "figspace.omero.username", ""))
                    && defaults.get("imageId").equals(prefsGet.invoke(null, "figspace.omero.imageId", ""));
        } catch (Throwable prefsUnavailable) {
            System.out.println("SKIP: ImageJ preferences not on the classpath.");
            defaultsTrackPrefs = true;
        }
        System.out.println("property defaults track the ImageJ preferences: " + defaultsTrackPrefs);
        if (!defaultsTrackPrefs) {
            failures++;
        }
        boolean noBakedInConnection = "".equals(defaults.get("server"))
                && "".equals(defaults.get("username"))
                && "".equals(defaults.get("imageId"));
        System.out.println("no baked-in connection defaults: " + noBakedInConnection);
        if (!noBakedInConnection) {
            failures++;
        }

        // 4. Missing credentials headless (no dialog possible) must fail gracefully.
        Object[] panel = { 0.0, 0.0, 60.0, 40.0, 300.0, 709, 472, "OMERO", null, null,
                new LinkedHashMap<String, String>(), null, Boolean.FALSE };
        Object[] output = (Object[]) providerType.getMethod("provide", Object[].class).invoke(provider, (Object) panel);
        boolean graceful = output != null && output.length >= 1 && output[0] == null;
        System.out.println("missing credentials (headless) -> graceful null: " + graceful);
        if (!graceful) {
            failures++;
        }

        // 5. Malformed image ID with otherwise complete credentials must also
        //    return a null image without throwing (connection attempt to an
        //    unreachable port is skipped because the ID is invalid).
        Map<String, String> custom = new LinkedHashMap<>();
        custom.put("server", "127.0.0.1");
        custom.put("port", "1");
        custom.put("username", "user");
        custom.put("password", "pass");
        custom.put("imageId", "not-a-number");
        Object[] panel2 = { 0.0, 0.0, 60.0, 40.0, 300.0, 709, 472, "OMERO", null, null, custom, null, Boolean.FALSE };
        Object[] output2 = (Object[]) providerType.getMethod("provide", Object[].class).invoke(provider,
                (Object) panel2);
        boolean graceful2 = output2 != null && output2.length >= 1 && output2[0] == null;
        System.out.println("malformed image id -> graceful null: " + graceful2);
        if (!graceful2) {
            failures++;
        }

        System.out.println(failures == 0 ? "ALL OFFLINE OMERO PROVIDER TESTS PASSED" : "FAILURES: " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }
}
