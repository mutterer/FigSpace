# Maven configuration

The project inherits `org.scijava:pom-scijava:45.1.0`, a pinned release rather
than the moving master/SNAPSHOT POM. The project still declares its direct
dependencies: dependency management supplies versions, not runtime libraries.

| Dependency | Version source |
| --- | --- |
| net.imagej:ij | Parent: 1.54p (previously 1.54f) |
| com.fifesoft:rsyntaxtextarea | Parent: 3.6.0 |
| org.apache.xmlgraphics:batik-svggen | Parent: 1.19 |
| org.apposed:appose | Project: 0.12.0 |
| com.vladsch.flexmark:flexmark and two extensions | Project: 0.64.8 |
| org.xhtmlrenderer:flying-saucer-core | Project: 9.1.22 |

Java 11 is the minimum: Flexmark 0.64.8 already contains Java 11 bytecode.
The previous Java 8 compiler target did not make those dependencies Java 8
compatible. The parent also manages build plugin versions and several transitive
dependencies; its bytecode and duplicate-class checks remain enabled.

Run `mvn clean test` to compile and validate dependencies. Existing tests are
standalone `main` programs; Surefire reports zero tests. Run them explicitly
until they are converted to a test framework.

## Remaining limitations

* Publication metadata (project URL, SCM, license, ownership, and other SciJava
  metadata) needs to be supplied by the maintainer. The inherited
  `requireElements` rule currently checks only name and description. No project
  license has been inferred from the parent's license.
* `scripts/build_and_deploy.sh` uses its own dependency selection and javac
  settings, so it does not inherit Maven's dependency management. Its legacy
  `imagej.version` fallback is separate from Maven's parent-managed ImageJ.
  Unifying the two build paths is separate work.
* `mvn package` retains the existing automatic copy to
  `${user.home}/ImageJ/plugins` (override `-Dimagej.plugins.dir=...`). This copies
  the plugin jar only, not its runtime dependencies. A plain ImageJ installation
  still needs those dependencies; SciJava inheritance does not install them.
* External providers under `src/external-providers` are built by the shell
  script, not by this Maven project.
