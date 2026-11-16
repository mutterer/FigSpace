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


## Text panels

Choose **Text** as the panel type. Enter Markdown in **Text (Markdown)** in
Item Properties, or click **Edit** to use the Editor. Click **Render** to update
the panel. The Editor's Update action saves the text; its Render action also
updates the canvas.

Text supports paragraphs, Markdown line breaks (two trailing spaces or a
backslash), H1–H6 headings, bold, italic, strikethrough (`~~text~~`), ordered and
unordered lists, nested lists, inline code, fenced code blocks, blockquotes,
hyperlinks, horizontal rules, and pipe tables. Raw HTML and embedded images are
not supported. Long text wraps to the rectangle width; overflow below its height
is clipped. Resize the panel and render again to reflow the text.

The panel captures the font family, base size, and bold/italic style from ImageJ's
Fonts dialog when Text is first selected. These settings are saved with the
panel. Clicking Render in Item Properties or the Editor captures the current
ImageJ font settings again. Font size is interpreted in points and scales with
the figure DPI.

SVG exports retain positioned, styled SVG text elements that can be edited with
Inkscape's Text tool. Wrapped lines and styled runs have fixed positions; editing
the exported SVG does not reflow the original Markdown paragraph. Exported
HTTP(S), mailto, and fragment links retain their targets.

## FigScripts

FigScripts are ImageJ macros that can call the Fig_Space methods listed above
directly by name. Standard ImageJ macro functions, variables, loops, and user-defined
functions remain available.

### Available functions

Positions and sizes are in millimetres. Pass numeric arguments as strings, using
quoted numbers or `d2s(...)`. Panel IDs are returned as strings. Commands return nothing on success; a failure
shows a macro error and stops the script. The two query functions below return
arrays in figscripts.

**`id = addPanel(x, y, w, h)`**

Creates and selects a panel and returns its ID.

**`id = addText(x, y, mdtext)`**

Creates and selects a Text panel at `(x, y)` in millimetres. Its width and height
fit the rendered Markdown content, using the current ImageJ font settings.
Paragraphs use their natural width without automatic wrapping; explicit Markdown
line breaks and paragraph breaks increase the height. The position is unchanged.
Returns the panel ID with the fitted bounds and rendered content already available.

```javascript
text = addText(10, 15, "# Results\n\n**Bold** and *italic* text.");
```

**`id = addText(x, y, w, h, mdtext)`**

Creates and selects a Text panel in the supplied rectangle (all dimensions in
millimetres), stores the Markdown, and starts rendering. Text wraps to `w` and
clips at `h`.

```javascript
text = addText(10, 15, 80, 35, "# Results\n\nText flows within this rectangle.");
```

Both forms capture the current ImageJ font settings and return the panel ID.
Java callers can use matching `double`-coordinate overloads returning an integer
ID, or the string-argument overloads used by ImageJ macros.

**`id = addPage(x, y, w, h)`**

Creates and selects a Page panel at the supplied position and size; returns its ID.

**`id = addPage()`**

Adds a page of the same size 5 mm right of the last-created remaining page, at the same Y position. Creates A4 at the origin if no page exists. Returns its ID.

**`ids = getPanelIds()`**

Returns an array of panel ID strings, including pages. Example: `ids = getPanelIds();`.

**`bounds = getPanelBounds(id)`**

Returns an array of floating-point numbers in millimetres, in the order `[x, y, width, height]`. Example: `bounds = getPanelBounds(ids[0]);`.

**`adjustPanel(id, x, y, w, h)`**

Changes a panel's position and size.

**`setPanelLabel(id, label)`**

Changes the panel label.

**`setLabelFont(fontName, fontSize, fontStyle)`**

Sets ImageJ's text font used for labels, for example `setLabelFont("SansSerif", 12, "bold");`.

**`assignImage(id)`**

Renders the current ImageJ image into the panel using Active Image.

**`assignImage(id, filepath)`**

Assigns an image file to the panel using FigureJ.

**`clearFigure()`**

Clears panels, guides, and figure settings without prompting and preserves macro tabs.

**`exportFigure(svgpath)`**

Exports the figure as SVG without prompting, adding `.svg` if needed and overwriting an existing file.

**`setView(id)`**

Fits the viewport to the specified panel or page, using the same 32-pixel margins
and zoom limits as Reset View. Example: `setView(ids[0]);`. Returns nothing;
Use `setView(0)` as shorthand for `resetView()`. An invalid ID or missing figure raises a macro error.

**`setView(id, easing_boolean)`**

With `true`, smoothly pans and zooms from the current view to the panel or page
in 350 ms, using the same margins as `setView(id)`. With `false`, fits immediately.
FigScripts wait for the transition to finish before continuing, so successive
calls animate in sequence. Example: `setView(ids[0], true);`. Use `setView(0, true)`
to smoothly return to the whole-figure overview.

**`resetView()`**

Fits the figure panels into the viewport.


### Running and editing scripts

1. Click **Editor** in the Fig_Space toolbar.
2. Click **New FigScript Macro** to create a macro tab starting with `//@FigScript v=0.2.7` (using the running Fig_Space version).
3. Write your macro, then click **Run** immediately beside the New button.

For example, open an image in ImageJ, then run:

```javascript
//@FigScript v=0.2.7
panel = addPanel(0, 0, 60, 40);
setPanelLabel(panel, "A");
assignImage(panel);
resetView();
```

Use `assignImage(panel, "/path/to/image.tif")` to assign an image file instead.
Pass arguments according to the String signatures above, using quoted numbers or
`d2s(...)` for numeric expressions.

**Run** checks the first line for `//@FigScript v=<version>`. FigScript runs only
when the running Fig_Space version is at least the requested version, comparing
numeric version components. A malformed version in a `//@FigScript v=` header
blocks execution with an error. Without a versioned FigScript header
on the first line, the text runs as a standard Fiji macro, without shorthand
expansion (including scripts with the old `//@FigScript` header). New tabs use the currently running version in their header.

For a compatible FigScript, **Run** uses ImageJ's `MacroRunner`. Before execution, it
expands direct Fig_Space calls into matching `call(...)` statements in a temporary
copy. For example, `assignImage(panel)` becomes
`call("org.figspace.Fig_Space_.assignImage", panel)`. The edited and saved
source stays unchanged. Strings, comments, and existing `call(...)` statements are
preserved.

In figscripts, `ids = getPanelIds();` returns an array of ID strings.
`bounds = getPanelBounds(id);` returns an array of floating-point numbers,
converting each element with `parseFloat` before returning it. Bounds contain
`[x, y, width, height]` in millimetres and can be used directly in arithmetic.
Regular ImageJ `call(...)` and Java callers still receive the original
semicolon-separated strings.

**Open** is always enabled and loads each script into a new macro tab. **Save** saves its current text,
asking for a file on the first save; **File > Save As...** saves to another file.
Run, Save, and Save As are enabled only when a FigScript macro tab is active.
They are disabled for figure-panel code and information tabs; panel code uses
**Update** and **Render**. Macro tabs remain open when the figure is cleared.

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
- Implement `org.figspace.FigureContentProvider`.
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
  - `META-INF/services/org.figspace.FigureContentProvider`
- Put the fully qualified class name of your provider on its own line.
- Example project locations in this repository:
  - `src/main/resources/META-INF/services/org.figspace.FigureContentProvider`
  - `src/external-providers/napari/resources/META-INF/services/org.figspace.FigureContentProvider`
  - `src/external-providers/omero/resources/META-INF/services/org.figspace.FigureContentProvider`
  - `src/external-providers/sine-wave/resources/META-INF/services/org.figspace.FigureContentProvider`
  - `src/external-providers/vizarr/resources/META-INF/services/org.figspace.FigureContentProvider`

The external provider examples are organized as independent source trees:

```text
src/external-providers/
├── napari/
│   ├── java/
│   └── resources/
├── omero/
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

## OMERO provider (proof of concept)

The `OMERO` panel type loads panel content directly from an OMERO server at
render time. It is a separate provider jar (`Fig_Space_OmeroProvider.jar`)
built by `scripts/build_and_deploy.sh`.

### What works
- **Load**: renders the OMERO image into the panel at the panel's resolution,
  honoring the image's saved rendering settings (channel colors and display
  windows read from the server rendering engine).
- **Double-click / Render opens the source in Fiji**: an interactive render
  downloads the selected Z/T plane stack (all channels) as a composite Fiji
  image with the stored LUTs and display windows, overlays a rotatable
  viewfinder rectangle, and lets the user adjust min/max and LUTs with the
  normal ImageJ tools (B&C, Channels dialog). **Double-clicking inside the
  viewfinder confirms** the crop and captures the adjusted display state into
  the panel.
- **Split channels** (panel right-click): creates one panel per active
  channel, re-rendered from OMERO with that channel's LUT and display window.
- **Copy/paste display settings and LUTs** (panel right-click): OMERO panels
  report their channel count, LUT tables, and per-channel display windows, so
  these can be copied from an OMERO panel — or from a FigureJ panel — and
  pasted onto other panels with a matching channel count. Headless re-renders
  apply the pasted state to fresh raw-plane reads.
- **Crop persistence**: after a viewfinder render, the source rectangle is
  stored with the panel; re-renders (paste settings, split, duplicate) crop
  the fresh OMERO data to the same rectangle.

### Requirements
- The **OMERO.imagej** plugin must be installed in Fiji (a jar named
  `omero_ij-*-all.jar` in `Fiji/plugins`). It bundles the OMERO Java gateway
  used by this provider. The build locates it automatically; override with
  `OMERO_IJ_JAR=/path/to/omero_ij-5.8.6-all.jar` if it lives elsewhere.

### Item Properties
| Property | Meaning |
| --- | --- |
| OMERO server | Host name, default `omero-server.epfl.ch` (prototyping default). |
| Port | OMERO port, default `4064`. |
| User name | OMERO user name, default `guiet` (prototyping default). |
| Image ID | Numeric OMERO image ID, default `199153` (prototyping default). |
| Mode | `Channels (rendering settings)` composites the active channels with their LUTs and display windows. `Single plane (grayscale)` renders one channel without LUTs. |
| Z slice / T frame | Plane to render; empty uses the image's default plane. |
| Channel (single plane mode) | Channel to render in single plane mode; empty means channel 1. |

Server, port, user name, and image ID default to the prototyping values
above; blank fields fall back to those defaults, and the values used by a
successful render are stored with the panel. When the panel is rendered and
the password is not yet known for this Fiji session, a small connection
dialog asks for it (the other fields are prefilled from the panel). The
password is kept in memory for the session only — never written to the
figure file or to disk — and is asked again after restarting Fiji or when
the server rejects it.

Notes and limitations:
- The interactive viewfinder downloads one plane per channel at the chosen
  Z/T; very large planes take a moment to download.
- Pasted LUTs are applied by FigSpace's Base64 LUT-table convention; OMERO
  lookup-table names configured on the server are approximated by their
  channel colors.
- Copying LUTs from an OMERO panel requires Channels mode (single plane mode
  stores no LUTs).

The rendered view is stretched to fill the panel rectangle, like the Active
Image provider. The panel datasource is recorded as
`omero://<host>:<port>/image=<id>`.

### OMERO.imagej vs ImageJ-OMERO
Two official ImageJ/OMERO integrations exist:

- **OMERO.imagej** (`omero_ij`, used by this POC): ImageJ1-based, maintained by
  the OMERO team, no update site. It bundles the OMERO Java gateway, so a
  provider only needs the single `omero_ij-*-all.jar` dependency, and its
  gateway API (`omero.gateway.*`) is a small synchronous client API.
- **ImageJ-OMERO** (`net.imagej:imagej-omero`): ImageJ2-based, maintained by the
  ImageJ team, distributed through the `OMERO-5.x` update sites. It downloads
  complete 5-D images as ImgLib2 `Dataset`s with pixels loaded on demand and
  supports ROI/table transfer. It is the better long-term foundation (lazy
  access to large 5-D data, update-site distribution) but requires installing
  the OMERO update site plus its Ice/OMERO dependencies in Fiji.

If the POC proves useful, migrating the provider to ImageJ-OMERO (or using the
OMERO.gateway thumbnail service through the update site) is the suggested
follow-up.
