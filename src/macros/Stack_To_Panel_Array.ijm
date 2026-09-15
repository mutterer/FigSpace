// Create a Fig_Space panel for every nth slice of the currently open stack.
// Uses only the existing public static API; positions and sizes are in mm.
// Slice TIFFs are saved automatically in a temporary folder for assignImage.
// Panels reference these files, so retain them while using the figure.
// Expects an ordinary stack (one channel, one time point).

requires("1.54f");
if (nImages == 0)
    exit("Open an image stack first.");

sourceId = getImageID();
getDimensions(imageWidth, imageHeight, channels, slices, frames);
if (channels > 1 || frames > 1)
    exit("Convert the hyperstack to an ordinary stack first (Image > Hyperstacks > Hyperstack to Stack). ");
planeCount = slices;
originalSlice = getSliceNumber();

Dialog.create("Stack to Fig_Space panel array");
Dialog.addNumber("Columns", ceil(sqrt(planeCount)));
Dialog.addNumber("Slice step (1 = every slice)", 1);
Dialog.addNumber("Panel width (mm)", 40);
Dialog.addNumber("Gap (mm)", 2);
Dialog.show();
columns = Dialog.getNumber();
sliceStep = Dialog.getNumber();
panelWidth = Dialog.getNumber();
gap = Dialog.getNumber();
if (isNaN(sliceStep) || sliceStep < 1 || sliceStep != floor(sliceStep))
    exit("Slice step must be a positive integer.");
if (isNaN(columns) || columns < 1 || columns != floor(columns)
    || isNaN(panelWidth) || panelWidth <= 0 || isNaN(gap) || gap < 0)
    exit("Enter a positive integer column count, positive width, and nonnegative gap.");
panelHeight = panelWidth * imageHeight / imageWidth;
outputDirectory = getDirectory("temp");
// A unique subdirectory prevents overwriting sources from previous runs.
outputDirectory = outputDirectory + "Fig_Space_" + d2s(getTime(), 0) + "/";
File.makeDirectory(outputDirectory);

className = "org.mutterer.imagej1.Fig_Space_";
panelCount = ceil(planeCount / sliceStep);
panelIds = newArray(panelCount);
filepaths = newArray(panelCount);
// Finish all ImageJ image operations before asynchronous panel rendering starts.
for (index = 0; index < panelCount; index++) {
    i = 1 + index * sliceStep;
    selectImage(sourceId);
    setSlice(i);
    // Duplicate the full plane even when the source has an active selection.
    hadSelection = selectionType() != -1;
    if (hadSelection)
        run("Select None");
    run("Duplicate...", "title=Fig_Space_slice_" + i);
    planeId = getImageID();
    selectImage(sourceId);
    if (hadSelection)
        run("Restore Selection");
    selectImage(planeId);
    filepath = outputDirectory + "slice_" + d2s(i, 0) + ".tif";
    saveAs("Tiff", filepath);
    close();
    filepaths[index] = filepath;
}
selectImage(sourceId);
setSlice(originalSlice);

for (index = 0; index < panelCount; index++) {
    i = 1 + index * sliceStep;
    x = (index % columns) * (panelWidth + gap);
    y = floor(index / columns) * (panelHeight + gap);
    panelId = call(className + ".createPanel", d2s(x, 6), d2s(y, 6),
        d2s(panelWidth, 6), d2s(panelHeight, 6));
    panelIds[index] = panelId;
    result = call(className + ".assignImage", panelId, filepaths[index]);
    if (result != "true")
        exit("Could not assign slice " + i + " to panel " + panelId);
    result = call(className + ".setPanelLabel", panelId, d2s(i, 0));
}

result = call(className + ".resetView");
print("Created " + panelCount + " panels from " + planeCount + " slices (step " + sliceStep + ") in " + columns + " columns.");
print("Panel source images: " + outputDirectory);
