# Fig_Space Help

Fig_Space is the next version of FigureJ.

[Frequently asked questions](Figspace%20FAQ.md)

## Citation
If Fig_Space or related FigureJ workflows support your work, please cite:
Quick-and-clean article figures with FigureJ,
J. Mutterer and Edda Zinck.

Reference link:
[https://onlinelibrary.wiley.com/doi/full/10.1111/jmi.12069](https://onlinelibrary.wiley.com/doi/full/10.1111/jmi.12069)

## Quick start
- Draw a panel on the canvas.
- Select panel Type in Item Properties.
- For FigureJ panels, pick Source Image File and click Render.
- Move or resize selected items with mouse drag.

## Using from macros
- `public static String createPanel(String x, String y, String w, String h)`
- `public static String getPanelIds()`
- `public static String getPanelBounds(String id)`
- `public static String adjustPanel(String id, String x, String y, String w, String h)`
- `public static String setPanelLabel(String id, String label)`
- `public static String resetView()`
- `public static String assignImage(String id, String filepath)`
- `public static String setLabelFont(String fontName, String fontSize, String fontStyle)`

## Main controls
- Figure:
  - DPI: export resolution metadata.
  - Nudge: movement step for keyboard nudging and scalebar thickness baseline.
  - Preview: toggles lightweight preview mode while adjusting.
  - Open/Save: load or save figure layout XML.
  - Export SVG: writes layered SVG output.
  - Reset View: centers canvas and resets zoom.
- Nested Rects:
  - Num: number of children when splitting.
  - Horizontal/Vertical split: split selected panel.
  - remove: remove selected nested panel.
- Item Properties:
  - Type, X, Y, Width, Height, Label.
  - Provider-specific fields appear below.
  - FigureJ scalebar slider:
    - 0 hides scalebar.
    - more than zero shows scalebar.
    - Color is captured from ImageJ foreground when shown.
    - Color persists for that scalebar until hidden or removed.

## Panel right-click menu
Right-click a panel to open actions relevant to that panel and the current selection.

- **about panel**: opens a script-editor tab containing the panel metadata and provider properties.
- **copy label style**: copies the panel label's font family, style, size, and color.
- **paste label style**: applies the copied label style to the panel, or to every panel in the current multi-selection.
- **link**: creates a numbered link group from the selected FigureJ panels. At least two FigureJ panels must be selected. ViewFinder geometry changes made to one member are applied headlessly to the other members.
- **unlink**: removes the panel, or all panels in the current multi-selection, from their link groups. Groups left with only one member are dissolved.
- **copy display settings**: copies the panel's channel display minima, channel display maxima, and display range.
- **paste display settings**: applies copied display settings and rerenders headlessly. With a multi-selection, every compatible panel is updated; panels with a different channel count are ignored.
- **copy LUTs**: copies the panel's channel LUTs when LUT metadata is available.
- **paste LUTs**: applies copied LUTs and rerenders headlessly. With a multi-selection, every compatible panel is updated; panels with a different channel count are ignored.
- **uncrop**: restores a FigureJ panel's source selection to the full source image and rerenders it. This item appears only when uncropping is available.
- **split channels**: creates and renders a separate panel for each channel, positioned to the right of the source panel. This item appears only for panels with multiple channels.

## Tips
- Use ImageJ foreground color to set label/scalebar colors before creating them.
- If a panel is resized and scalebar disappears, set scalebar again to recreate it.
- Exported SVG contains separate layers for panel content, borders, scalebars, and labels.

## Developer Notes: Custom Figure Content Providers
You can add your own panel content source by implementing a `FigureContentProvider` and exposing it through Java ServiceLoader.

### 1) Implement the provider class
- Add a Java class under your source tree (for example under `src/main/java` or an external provider module).
- Implement `org.mutterer.imagej1.FigureContentProvider`.
- Required methods:
  - `getTypeName()`: display name shown in the Item `Type` combo.
  - `getCustomProperties()`: list of `ProviderProperty` entries that drive the dynamic UI controls.
  - `provide(Object[] panelProperties)`: returns rendered content for the selected panel.

### 2) Declare provider properties
- Use `ProviderProperty` to define UI controls and defaults.
- Common property types:
  - text field
  - file chooser
  - select/dropdown
  - checkbox
  - slider
  - textarea/editor
  - color picker
- Keep keys stable over time because keys are used for persisted panel state.

### 3) Register the provider with ServiceLoader
- Add a service file at:
  - `META-INF/services/org.mutterer.imagej1.FigureContentProvider`
- Put the fully qualified class name of your provider on its own line.
- Example project locations in this repository:
  - `src/main/resources/META-INF/services/org.mutterer.imagej1.FigureContentProvider`
  - `src/external-providers/napari/resources/META-INF/services/org.mutterer.imagej1.FigureContentProvider`
  - `src/external-providers/sine-wave/resources/META-INF/services/org.mutterer.imagej1.FigureContentProvider`
  - `src/external-providers/vizarr/resources/META-INF/services/org.mutterer.imagej1.FigureContentProvider`

The external provider examples are organized as independent source trees:

```text
src/external-providers/
├── napari/
│   ├── java/
│   └── resources/
├── sine-wave/
│   ├── java/
│   └── resources/
└── vizarr/
    ├── java/
    └── resources/
```

### 4) Build and deploy
- Build the plugin JAR(s) and deploy to Fiji plugins folder.
- In this repository, use the provided script:
  - `scripts/build_and_deploy.sh`

### 5) Verify in Fig_Space
- Open Fig_Space.
- Select a panel and check Item `Type` for your provider name.
- Set your custom properties and click `Render`.

### 6) Compatibility recommendations
- Return deterministic output for identical inputs.
- Validate inputs and fail gracefully (avoid throwing uncaught exceptions into UI flow).
- Preserve backward compatibility for serialized custom property keys where possible.
